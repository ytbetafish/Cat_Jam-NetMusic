package com.ytbetafish.catjamnetmusic.client;

import com.shmove.cat_jam.cat_jam;
import com.shmove.cat_jam.discs.Disc;
import com.ytbetafish.catjamnetmusic.CatJamNetMusic;
import com.ytbetafish.catjamnetmusic.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundManager;

import javax.sound.sampled.AudioFormat;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 声音引擎层面的「网络音乐机监测」。
 *
 * <p>不再给 {@code NetMusicSound} / {@code BigMegaphoneSound} 一个个写 mixin，而是像
 * Extreme Sound Muffler 那样盯住 {@code SoundEngine.play(SoundInstance)}：凡是网络音乐机
 * 包（{@code com.github.tartaricacid.netmusic.*}）里出来的流式声音，都算音乐源。
 * 「网络音乐机：播放列表」附属模组（{@code com.gly091020.netMusicListNeoforge.sounds.*}）
 * 的便携式播放器、播放器实体、末影音乐机也一并接住。</p>
 *
 * <p>登记是按「锚点」而不是按「声音实例」做的。大喇叭在 GUI 里换台时，旧的
 * {@code BigMegaphoneSound} 被 {@code stop()}、新的立刻 {@code play()}，而新流的
 * HLS 连接往往要几秒才吐 PCM。所以：</p>
 * <ol>
 *   <li>声音一 play 就先按上一次的 BPM 登记，不等音频分析；</li>
 *   <li>音频分析出结果后再平滑地换成真实 BPM；</li>
 *   <li>一个锚点上的所有声音都消失后，还保留音乐源 {@code switch_grace_seconds} 秒，
 *       期间新声音进来就直接接管，不会出现「换台 → 猫立正」的空档。</li>
 * </ol>
 */
public final class SoundWatcher {
    private static final String NETMUSIC_PACKAGE = "com.github.tartaricacid.netmusic.";
    /** 「网络音乐机：播放列表」附属模组的声音都在这个子包里（便携式播放器、播放器实体、末影音乐机）。 */
    private static final String MUSIC_LIST_SOUNDS = "com.gly091020.netmusiclistneoforge.sounds.";
    /** 附属模组里手持播放列表播放的那一个：声音挂在玩家身上。 */
    private static final String PORTABLE_PLAYER_SOUND = "PlayerNetMusicSound";
    /** 每个锚点一份状态：谁在响、现在用多少 BPM、最后一次有声音是什么时候。 */
    private static final Map<String, Anchor> ANCHORS = new ConcurrentHashMap<>();

    private SoundWatcher() {
    }

    /** 由 SoundEngine.play 的 HEAD 调用。 */
    public static void onPlay(SoundInstance sound) {
        TempoEstimator.setDebug(Config.debugLog());
        if (!isNetMusicSound(sound)) {
            return;
        }
        SoundAnchor anchor = SoundAnchor.of(sound);
        if (anchor == null) {
            if (Config.debugLog()) {
                CatJamNetMusic.LOGGER.info("[catjam_netmusic] skipped {}: no BlockPos / Entity field found",
                        sound.getClass().getName());
            }
            return;
        }
        SourceKind kind = classify(sound, anchor);
        if (!kind.isEnabled()) {
            return;
        }
        Anchor state = ANCHORS.computeIfAbsent(keyOf(anchor), key -> new Anchor(key, anchor, kind));
        if (Config.debugLog()) {
            CatJamNetMusic.LOGGER.info("[catjam_netmusic] detected {} -> {} @ {}",
                    sound.getClass().getSimpleName(), kind,
                    anchor.isEntity() ? "entity#" + anchor.entityId() : "block " + anchor.blockPos().toShortString());
        }
        state.add(sound);
        // 不等音频：先按已知的 BPM 登记，换台/开播的瞬间猫就开始点头。
        state.publish(false);
    }

    /** 由 SoundEngine.getStream 的返回值调用：给这条音频流挂上节拍分析。 */
    public static AudioStream wrap(SoundInstance sound, AudioStream stream) {
        Tracked tracked = find(sound);
        if (tracked == null) {
            return stream;
        }
        TempoEstimator estimator = tracked.estimator;
        if (estimator == null) {
            AudioFormat format = stream.getFormat();
            float sampleRate = format == null ? 44100.0f : format.getSampleRate();
            int channels = format == null ? 1 : format.getChannels();
            if (Config.debugLog()) {
                CatJamNetMusic.LOGGER.info("[catjam_netmusic] audio stream {} Hz / {} ch", sampleRate, channels);
            }
            // 只要开着自动识别，就让估计器持续追踪节拍变化：大喇叭的广播、连播歌单
            // 都会换 BPM，猫得跟着变速。区间外的「爆点 BPM」会在估计器里直接被丢掉。
            estimator = new TempoEstimator(sampleRate, channels, Config.trackLiveTempo(),
                    Config.minBpm(), Config.maxBpm());
            tracked.estimator = estimator;
        }
        return new TapAudioStream(stream, estimator);
    }

    /** 客户端每 tick 调一次。 */
    public static void tick() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            clearAll();
            return;
        }
        SoundManager soundManager = minecraft.getSoundManager();
        long now = minecraft.level.getGameTime();
        syncMegaphones(minecraft, now);
        for (Anchor state : ANCHORS.values()) {
            state.prune(soundManager, now);
        }
    }

    /**
     * 大喇叭不能只靠声音实例。换台时旧声音先停、新流可能还在连、甚至一直没 play 起来，
     * 但 NetMusic 自己知道「这个大喇叭还在广播」。只要它在广播且玩家在范围内，就保证
     * 这个坐标上有一份音乐源，猫不会因为你换了台就立正。
     */
    private static void syncMegaphones(Minecraft minecraft, long now) {
        if (minecraft.player == null || !Config.enableBigMegaphone()) {
            return;
        }
        for (MegaphoneProbe.Entry entry : MegaphoneProbe.entries()) {
            double range = Math.max(1, entry.range());
            if (minecraft.player.position().distanceToSqr(entry.pos().getX() + 0.5,
                    entry.pos().getY() + 0.5, entry.pos().getZ() + 0.5) > range * range) {
                continue;
            }
            SoundAnchor anchor = SoundAnchor.ofBlockPos(entry.pos());
            Anchor state = ANCHORS.computeIfAbsent(keyOf(anchor), key -> new Anchor(key, anchor, SourceKind.BIG_MEGAPHONE));
            state.lastSeenTick = now;
            state.publish(false);
        }
    }

    private static void clearAll() {
        for (Anchor state : ANCHORS.values()) {
            state.removeSource();
        }
        ANCHORS.clear();
    }

    private static Tracked find(SoundInstance sound) {
        for (Anchor state : ANCHORS.values()) {
            Tracked tracked = state.find(sound);
            if (tracked != null) {
                return tracked;
            }
        }
        return null;
    }

    private static boolean isNetMusicSound(SoundInstance sound) {
        String name = sound.getClass().getName().toLowerCase(Locale.ROOT);
        return name.startsWith(NETMUSIC_PACKAGE) || name.startsWith(MUSIC_LIST_SOUNDS);
    }

    private static SourceKind classify(SoundInstance sound, SoundAnchor anchor) {
        String simpleName = sound.getClass().getSimpleName();
        if (anchor.isEntity()) {
            // 便携式播放器挂在玩家身上，和女仆/背包的实体音源区分开，方便单独开关。
            return PORTABLE_PLAYER_SOUND.equals(simpleName)
                    ? SourceKind.PORTABLE_PLAYER
                    : SourceKind.ENTITY_SOURCE;
        }
        return simpleName.contains("Megaphone")
                ? SourceKind.BIG_MEGAPHONE
                : SourceKind.MUSIC_PLAYER;
    }

    private static String keyOf(SoundAnchor anchor) {
        return anchor.isEntity() ? "e:" + anchor.entityId() : "b:" + anchor.blockPos().asLong();
    }

    /** 一个锚点（一个方块 / 一个实体）上的音乐源状态。 */
    private static final class Anchor {
        private final String key;
        private final SoundAnchor anchor;
        private final SourceKind kind;
        private final CopyOnWriteArrayList<Tracked> sounds = new CopyOnWriteArrayList<>();
        private long lastSeenTick;
        private double lastDetected;
        private boolean registered;
        private double registeredBpm;

        private Anchor(String key, SoundAnchor anchor, SourceKind kind) {
            this.key = key;
            this.anchor = anchor;
            this.kind = kind;
        }

        private void add(SoundInstance sound) {
            this.sounds.add(new Tracked(sound));
            this.lastSeenTick = currentTick();
        }

        private Tracked find(SoundInstance sound) {
            for (Tracked tracked : this.sounds) {
                if (tracked.sound == sound) {
                    return tracked;
                }
            }
            return null;
        }

        /** 清掉已经不在播放的声音；一个锚点上的声音全没了就进入宽限期。 */
        private void prune(SoundManager soundManager, long now) {
            for (Tracked tracked : this.sounds) {
                if (!soundManager.isActive(tracked.sound)) {
                    this.sounds.remove(tracked);
                }
            }

            if (this.sounds.isEmpty()) {
                // 大喇叭换台后，NetMusic 自己也可能在重连/重试，声音实例一个都没有。
                // 只要它还登记着这条广播，就继续按上一次的速度跳，别让猫中途站住。
                boolean broadcasting = !this.anchor.isEntity() && MegaphoneProbe.isBroadcasting(this.anchor.blockPos());
                if (broadcasting) {
                    this.lastSeenTick = now;
                    return;
                }
                if (now - this.lastSeenTick > Config.switchGraceSeconds() * 20L) {
                    this.removeSource();
                    ANCHORS.remove(this.key);
                }
                return;
            }

            this.lastSeenTick = now;
            this.refreshTempo();
        }

        /** 用当前所有声音里最可信的那个估计值；期间没识别出来就继续沿用上一次的。 */
        private void refreshTempo() {
            double detected = 0.0;
            double bestConfidence = -1.0;
            for (Tracked tracked : this.sounds) {
                TempoEstimator estimator = tracked.estimator;
                if (estimator == null || !estimator.hasAudio()) {
                    continue;
                }
                double value = Config.autoBpm() ? estimator.lockedBpm() : 0.0;
                if (value <= 0.0) {
                    continue;
                }
                double confidence = estimator.lockedConfidence();
                if (confidence > bestConfidence) {
                    bestConfidence = confidence;
                    detected = value;
                }
            }
            if (detected > 0.0) {
                this.lastDetected = detected;
            }
            this.publish(detected > 0.0);
        }

        /**
         * 把当前 BPM 写进 cat_jam。
         *
         * @param detected 本次是不是真的从音频里识别出来的；不是的话不给相位偏移，
         *                 免得拿着旧歌曲的相位让猫踩错拍
         */
        private void publish(boolean detected) {
            double bpm = this.lastDetected > 0.0 ? this.lastDetected : Config.fallbackBpm();
            if (bpm <= 0.0) {
                bpm = 100.0;
            }
            // 兜底：不管是上次残留的 BPM 还是 fallback，都不许越过配置的区间。
            double low = Config.minBpm();
            double high = Config.maxBpm();
            bpm = Math.max(low, Math.min(high, bpm));

            if (this.registered && Math.abs(bpm - this.registeredBpm) < 1.0) {
                return;
            }

            double offset = 0.0;
            if (detected) {
                for (Tracked tracked : this.sounds) {
                    TempoEstimator estimator = tracked.estimator;
                    if (estimator != null && estimator.hasAudio() && estimator.lockedBpm() > 0.0) {
                        offset = estimator.secondsUntilNextBeat();
                        break;
                    }
                }
            }

            if (Config.debugLog()) {
                CatJamNetMusic.LOGGER.info("[catjam_netmusic] registered {} for {} at {} BPM ({})",
                        this.kind,
                        this.anchor.isEntity() ? "entity#" + this.anchor.entityId()
                                : "block " + this.anchor.blockPos().toShortString(),
                        bpm, detected ? "detected" : "last/fallback");
            }
            Disc disc = DiscFactory.create(this.kind.discId(), bpm, offset);
            if (this.anchor.isEntity()) {
                cat_jam.addMusicSource(this.anchor.entityId(), disc);
            } else {
                cat_jam.addMusicSource(this.anchor.blockPos(), disc);
            }
            this.registered = true;
            this.registeredBpm = bpm;
        }

        private void removeSource() {
            if (!this.registered) {
                return;
            }
            if (this.anchor.isEntity()) {
                cat_jam.removeMusicSource(this.anchor.entityId());
            } else {
                cat_jam.removeMusicSource(this.anchor.blockPos());
            }
            this.registered = false;
        }
    }

    private static long currentTick() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.level == null ? 0L : minecraft.level.getGameTime();
    }

    /** 一条具体的流式声音实例，以及挂在它音频流上的节拍估计器。 */
    private static final class Tracked {
        private final SoundInstance sound;
        private volatile TempoEstimator estimator;

        private Tracked(SoundInstance sound) {
            this.sound = sound;
        }
    }
}
