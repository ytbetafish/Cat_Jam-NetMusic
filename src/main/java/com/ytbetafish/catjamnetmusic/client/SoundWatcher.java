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
 * 声音引擎层面的「网络音乐机监测」，只认**音乐**。
 *
 * <p>不再给 {@code NetMusicSound} 一个个写 mixin，而是像 Extreme Sound Muffler 那样盯住
 * {@code SoundEngine.play(SoundInstance)}：凡是网络音乐机包
 * （{@code com.github.tartaricacid.netmusic.*}）里出来的流式声音，都算音乐源。
 * 「网络音乐机：播放列表」附属模组（{@code com.gly091020.netMusicListNeoforge.sounds.*}）
 * 的便携式播放器、播放器实体、末影音乐机也一并接住。
 * 于是音乐机、女仆的音乐背包、精妙背包、便携式播放器都会被覆盖。</p>
 *
 * <p><b>大喇叭不在支持范围内</b>：它放的是网络电台，BPM 一直在变、还夹着人声和音效，
 * 识别出来经常是错的；类名里带 {@code Megaphone} 的声音一律不登记。</p>
 *
 * <p>生命周期用官方的 {@link SoundManager#isActive(SoundInstance)} 判断，不依赖具体类。</p>
 */
public final class SoundWatcher {
    private static final String NETMUSIC_PACKAGE = "com.github.tartaricacid.netmusic.";
    /** 「网络音乐机：播放列表」附属模组的声音都在这个子包里（便携式播放器、播放器实体、末影音乐机）。 */
    private static final String MUSIC_LIST_SOUNDS = "com.gly091020.netmusiclistneoforge.sounds.";
    /**
     * 手持播放列表（便携式播放器）用过的声音类名。上游 4.0（2026-08-13 发布）起，
     * 发布包的 sounds 包里已没有 {@code PlayerNetMusicSound}，只剩 {@code RingerSound}；
     * 具体是哪个提交删的没有核实（上游仓库当时访问不通），这里按「已知名单 + 名字特征」
     * 两层匹配，不依赖单一类名，老版本装回来也照样认。
     */
    private static final String[] PORTABLE_PLAYER_SOUNDS = {
            "PlayerNetMusicSound", "RingerSound", "PortablePlayerSound", "PortableNetMusicSound"
    };
    /** 大喇叭类的流式声音一律不接（网络电台不适合按 BPM 点头）。 */
    private static final String MEGAPHONE_SOUND = "Megaphone";
    private static final CopyOnWriteArrayList<Tracked> TRACKED = new CopyOnWriteArrayList<>();
    /** 同一个锚点上一首歌锁定的 BPM，换歌时先顶着用，避免每首歌开头都退回 fallback。 */
    private static final Map<String, Double> LAST_BPM = new ConcurrentHashMap<>();

    private SoundWatcher() {
    }

    /** 由 SoundEngine.play 的 HEAD 调用。 */
    public static void onPlay(SoundInstance sound) {
        Config.Snapshot config = Config.current();
        if (!isNetMusicSound(sound) || isMegaphoneSound(sound) || find(sound) != null) {
            return;
        }
        SoundAnchor anchor = SoundAnchor.of(sound);
        if (anchor == null) {
            if (config.debugLog()) {
                CatJamNetMusic.LOGGER.info("[catjam_netmusic] skipped {}: no BlockPos / Entity field found",
                        sound.getClass().getName());
            }
            return;
        }
        SourceKind kind = classify(sound, anchor);
        if (!kind.isEnabled(config)) {
            return;
        }
        if (config.debugLog()) {
            CatJamNetMusic.LOGGER.info("[catjam_netmusic] detected {} -> {} @ {}",
                    sound.getClass().getSimpleName(), kind,
                    anchor.isEntity() ? "entity#" + anchor.entityId() : "block " + anchor.blockPos().toShortString());
        }
        TRACKED.add(new Tracked(sound, anchor, kind, LAST_BPM.getOrDefault(keyOf(anchor), 0.0), config.debugLog()));
    }

    /** 由 SoundEngine.getStream 的返回值调用：给这条音频流挂上节拍分析。 */
    public static AudioStream wrap(SoundInstance sound, AudioStream stream) {
        if (stream == null) {
            // future 可能「正常完成」但值是 null（音源没解出来 / 加载失败）。
            // 没有流就没有可分析的 PCM，更不能去 getFormat()，否则直接 NPE。
            return null;
        }
        Tracked tracked = find(sound);
        if (tracked == null) {
            return stream;
        }
        TempoEstimator estimator = tracked.estimator;
        if (estimator == null) {
            AudioFormat format = stream.getFormat();
            float sampleRate = format == null ? 44100.0f : format.getSampleRate();
            int channels = format == null ? 1 : format.getChannels();
            // 位深沿用源编码：16bit 常见，8/24/32bit 也按格式走，估计器内部统一缩放。
            int bytesPerSample = format == null ? 2 : format.getSampleSizeInBits() / 8;
            Config.Snapshot config = Config.current();
            if (config.debugLog()) {
                CatJamNetMusic.LOGGER.info("[catjam_netmusic] audio stream {} Hz / {} ch / {} bit",
                        sampleRate, channels, format == null ? 16 : format.getSampleSizeInBits());
            }
            // 只要开着自动识别，就让估计器持续追踪节拍变化：连播歌单会换歌
            // 换 BPM，猫得跟着变速。区间外的「爆点 BPM」会在估计器里被直接丢掉。
            estimator = new TempoEstimator(sampleRate, channels, config.trackLiveTempo(),
                    config.minBpm(), config.maxBpm(), bytesPerSample);
            estimator.setDebugEnabled(config.debugLog());
            tracked.estimator = estimator;
        }
        return new TapAudioStream(stream, estimator);
    }

    /** 客户端每 tick 调一次。 */
    public static void tick() {
        if (Minecraft.getInstance().level == null) {
            clearAll();
            return;
        }
        SoundManager soundManager = Minecraft.getInstance().getSoundManager();
        for (Tracked tracked : TRACKED) {
            if (!soundManager.isActive(tracked.sound)) {
                drop(tracked);
                continue;
            }
            tracked.update();
        }
    }

    private static void drop(Tracked tracked) {
        // 同一首歌循环播放时，旧实例可能比新实例晚一步被回收。只有没有别的实例
        // 还挂在这个锚点上时才注销，否则会把新歌的音乐源一起删掉。
        if (!sharesAnchor(tracked)) {
            tracked.removeSource();
        }
        if (tracked.registeredBpm > 0.0) {
            // 只留最近一批锚点的种子值：长时间游戏里坐标/实体 id 会一直累积，
            // 不清的话这张表只会越长越大。
            if (LAST_BPM.size() > 256) {
                LAST_BPM.clear();
            }
            LAST_BPM.put(keyOf(tracked.anchor), tracked.registeredBpm);
        }
        TRACKED.remove(tracked);
    }

    private static boolean sharesAnchor(Tracked tracked) {
        String key = keyOf(tracked.anchor);
        for (Tracked other : TRACKED) {
            if (other != tracked && key.equals(keyOf(other.anchor))) {
                return true;
            }
        }
        return false;
    }

    private static void clearAll() {
        for (Tracked tracked : TRACKED) {
            tracked.removeSource();
        }
        TRACKED.clear();
        // 离开世界时把「上一个世界同一锚点用过的 BPM」一起清掉，
        // 否则新存档里同坐标的方块会拿旧世界的速度当种子。
        LAST_BPM.clear();
    }

    private static Tracked find(SoundInstance sound) {
        for (Tracked tracked : TRACKED) {
            if (tracked.sound == sound) {
                return tracked;
            }
        }
        return null;
    }

    private static boolean isNetMusicSound(SoundInstance sound) {
        String name = sound.getClass().getName().toLowerCase(Locale.ROOT);
        return name.startsWith(NETMUSIC_PACKAGE) || name.startsWith(MUSIC_LIST_SOUNDS);
    }

    /** 大喇叭（{@code BigMegaphoneSound} 等一系列带 Megaphone 的类）不参与点头。 */
    private static boolean isMegaphoneSound(SoundInstance sound) {
        return sound.getClass().getSimpleName().contains(MEGAPHONE_SOUND);
    }

    private static SourceKind classify(SoundInstance sound, SoundAnchor anchor) {
        if (!anchor.isEntity()) {
            return SourceKind.MUSIC_PLAYER;
        }
        String simpleName = sound.getClass().getSimpleName();
        String lower = simpleName.toLowerCase(Locale.ROOT);
        // 便携式播放器挂在玩家身上，和女仆/背包的实体音源区分开，方便单独开关。
        // 不写死单一类名：上游 4.x 已把 PlayerNetMusicSound 改名为 RingerSound。
        for (String known : PORTABLE_PLAYER_SOUNDS) {
            if (known.equals(simpleName)) {
                return SourceKind.PORTABLE_PLAYER;
            }
        }
        if (lower.contains("portable")) {
            return SourceKind.PORTABLE_PLAYER;
        }
        // 兜底：附属模组里「手持播放列表」那一族类名都以 RingerSound 结尾；
        // 带 entity 的是「播放器实体」，仍按普通实体音源处理。
        if (lower.contains("ringer") && !lower.contains("entity")) {
            return SourceKind.PORTABLE_PLAYER;
        }
        return SourceKind.ENTITY_SOURCE;
    }

    private static String keyOf(SoundAnchor anchor) {
        return anchor.isEntity() ? "e:" + anchor.entityId() : "b:" + anchor.blockPos().asLong();
    }

    private static final class Tracked {
        private final SoundInstance sound;
        private final SoundAnchor anchor;
        private final SourceKind kind;
        private final double seedBpm;
        /** 登记那一刻配置里有没有开调试日志，避免每次登记都重新读配置。 */
        private final boolean debugLog;
        private volatile TempoEstimator estimator;
        private boolean registered;
        private double registeredBpm;

        private Tracked(SoundInstance sound, SoundAnchor anchor, SourceKind kind, double seedBpm,
                        boolean debugLog) {
            this.sound = sound;
            this.anchor = anchor;
            this.kind = kind;
            this.seedBpm = seedBpm;
            this.debugLog = debugLog;
        }

        private void update() {
            TempoEstimator tempo = this.estimator;
            if (tempo == null || !tempo.hasAudio()) {
                return;
            }

            // 每 tick 只取一次配置快照，下面全用这一份，不再逐项读 ModConfigSpec。
            Config.Snapshot config = Config.current();
            double detected = config.autoBpm() ? tempo.lockedBpm() : 0.0;
            double bpm = detected > 0.0 ? detected : (this.seedBpm > 0.0 ? this.seedBpm : config.fallbackBpm());
            if (bpm <= 0.0) {
                bpm = 100.0;
            }
            // 兜底：不管是上次残留的 BPM 还是 fallback，都不许越过配置的区间。
            // 快照里的 min/max 已经由 normaliseRange 整理过，和分析器是同一套口径。
            bpm = Math.max(config.minBpm(), Math.min(config.maxBpm(), bpm));

            // 重登记要带滞回：估计值抖动 1 BPM 就重建音乐源会让猫的动作一顿一顿。
            // 只有偏离超过 max(2 BPM, 3%)，或者还没登记过，才真正重建。
            double tolerance = Math.max(2.0, this.registeredBpm * 0.03);
            if (!this.registered || Math.abs(bpm - this.registeredBpm) >= tolerance) {
                double offset = detected > 0.0 ? tempo.secondsUntilNextBeat() : 0.0;
                this.addSource(DiscFactory.create(this.kind.discId(), bpm, offset), bpm, detected > 0.0);
                this.registered = true;
                this.registeredBpm = bpm;
            }
        }

        private void addSource(Disc disc, double bpm, boolean detected) {
            if (this.debugLog) {
                CatJamNetMusic.LOGGER.info("[catjam_netmusic] registered {} for {} at {} BPM ({})",
                        this.kind, this.anchor.isEntity() ? "entity#" + this.anchor.entityId()
                                : "block " + this.anchor.blockPos().toShortString(),
                        bpm, detected ? "detected" : "seed/fallback");
            }
            if (this.anchor.isEntity()) {
                cat_jam.addMusicSource(this.anchor.entityId(), disc);
            } else {
                cat_jam.addMusicSource(this.anchor.blockPos(), disc);
            }
        }

        private void removeSource() {
            if (this.anchor.isEntity()) {
                cat_jam.removeMusicSource(this.anchor.entityId());
            } else {
                cat_jam.removeMusicSource(this.anchor.blockPos());
            }
        }
    }
}
