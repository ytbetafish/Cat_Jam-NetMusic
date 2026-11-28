package com.ytbetafish.catjamnetmusic.client;

import com.shmove.cat_jam.cat_jam;
import com.shmove.cat_jam.discs.Disc;
import com.ytbetafish.catjamnetmusic.CatJamNetMusic;
import com.ytbetafish.catjamnetmusic.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;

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
 * 的便携式播放器、播放器实体、末影音乐机也一并接住。
 * 于是音乐机、大喇叭、女仆的音乐背包、精妙背包、便携式播放器会一起被覆盖。</p>
 *
 * <p>生命周期用官方的 {@link SoundManager#isActive(SoundInstance)} 判断，不依赖具体类。</p>
 */
public final class SoundWatcher {
    private static final String NETMUSIC_PACKAGE = "com.github.tartaricacid.netmusic.";
    /** 「网络音乐机：播放列表」附属模组的声音都在这个子包里（便携式播放器、播放器实体、末影音乐机）。 */
    private static final String MUSIC_LIST_SOUNDS = "com.gly091020.netmusiclistneoforge.sounds.";
    /** 附属模组里手持播放列表播放的那一个：声音挂在玩家身上。 */
    private static final String PORTABLE_PLAYER_SOUND = "PlayerNetMusicSound";

    private static final CopyOnWriteArrayList<Tracked> TRACKED = new CopyOnWriteArrayList<>();
    /**
     * 同一个锚点最近一次播放的 BPM。两件用处：
     * <ul>
     *   <li>换歌时先顶着用，避免每首歌开头都退回 fallback；</li>
     *   <li>大喇叭在 GUI 里直接换电台时，旧声音被停掉、新声音的节拍还没算出来，
     *       这段时间猫会完全断拍——用这条「接力」立刻补一次注册，猫就无缝续上。</li>
     * </ul>
     */
    private static final Map<String, Seed> LAST_BPM = new ConcurrentHashMap<>();
    /** 接力只在「这个锚点刚响过」时有效，隔太久的老 BPM 不该再拿来顶。 */
    private static final long SEED_MEMORY_MS = 30_000L;
    /** 流一直不给音频数据时，最多等这么久（约 6 秒）就用备用 BPM 先让猫动起来。 */
    private static final int NO_AUDIO_SEED_TICKS = 120;

    private SoundWatcher() {
    }

    /** 由 SoundEngine.play 的 HEAD 调用。 */
    public static void onPlay(SoundInstance sound) {
        TempoEstimator.setDebug(Config.debugLog());
        if (!isNetMusicSound(sound) || find(sound) != null) {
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
        String key = keyOf(anchor);
        Seed seed = LAST_BPM.get(key);
        double seedBpm = seed != null && System.currentTimeMillis() - seed.atMillis() <= SEED_MEMORY_MS
                ? seed.bpm()
                : 0.0;
        if (Config.debugLog()) {
            CatJamNetMusic.LOGGER.info("[catjam_netmusic] detected {} -> {} @ {} (seed={})",
                    sound.getClass().getSimpleName(), kind, describe(anchor), seedBpm);
        }
        TRACKED.add(new Tracked(sound, anchor, kind, seedBpm));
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
                CatJamNetMusic.LOGGER.info("[catjam_netmusic] audio stream for {}: {} Hz / {} ch",
                        describe(tracked.anchor), sampleRate, channels);
            }
            // 只要开着自动识别，就让估计器持续追踪节拍变化：大喇叭的广播、连播歌单
            // 都会换 BPM，猫得跟着变速。区间外的「爆点 BPM」会在估计器里被直接丢掉。
            estimator = new TempoEstimator(sampleRate, channels, Config.trackLiveTempo(),
                    Config.minBpm(), Config.maxBpm());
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
            tracked.ensureRegistered();
        }
    }

    private static void drop(Tracked tracked) {
        // 同一首歌循环播放时，旧实例可能比新实例晚一步被回收。只有没有别的实例
        // 还挂在这个锚点上时才注销，否则会把新歌的音乐源一起删掉。
        if (!sharesAnchor(tracked)) {
            tracked.removeSource();
        }
        if (tracked.registeredBpm > 0.0) {
            LAST_BPM.put(keyOf(tracked.anchor), new Seed(tracked.registeredBpm, System.currentTimeMillis()));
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

    private static String describe(SoundAnchor anchor) {
        return anchor.isEntity() ? "entity#" + anchor.entityId()
                : "block " + anchor.blockPos().toShortString();
    }

    /** 分析结果与接力值都要落在配置的区间里，越界就夹回来。 */
    private static double clampBpm(double bpm) {
        double low = Config.minBpm();
        double high = Config.maxBpm();
        double clamped = Math.max(low, Math.min(high, bpm));
        return clamped > 0.0 ? clamped : 100.0;
    }

    private record Seed(double bpm, long atMillis) {
    }

    private static final class Tracked {
        private final SoundInstance sound;
        private final SoundAnchor anchor;
        private final SourceKind kind;
        private final double seedBpm;
        private volatile TempoEstimator estimator;
        private boolean registered;
        private double registeredBpm;
        private int ticks;

        private Tracked(SoundInstance sound, SoundAnchor anchor, SourceKind kind, double seedBpm) {
            this.sound = sound;
            this.anchor = anchor;
            this.kind = kind;
            this.seedBpm = seedBpm;
        }

        private void update() {
            this.ticks++;

            // 接线：这个锚点刚刚还在放（换歌 / 大喇叭换电台），旧声音已经停了、新的还在
            // 缓冲，就先拿上一次的 BPM 顶上，猫不会在换台那几秒里集体停住。
            if (!this.registered && this.seedBpm > 0.0) {
                this.register(this.seedBpm, 0.0, "handover");
                return;
            }

            TempoEstimator tempo = this.estimator;
            if (tempo == null || !tempo.hasAudio()) {
                // 音频流迟迟不给数据（换台时旧流关掉、新流打不开），也不能让猫一直傻站着。
                if (!this.registered && this.ticks >= NO_AUDIO_SEED_TICKS) {
                    this.register(clampBpm(this.seedBpm > 0.0 ? this.seedBpm : Config.fallbackBpm()),
                            0.0, "no-audio seed");
                }
                return;
            }

            double detected = Config.autoBpm() ? tempo.lockedBpm() : 0.0;
            double bpm = detected > 0.0 ? detected : (this.seedBpm > 0.0 ? this.seedBpm : Config.fallbackBpm());

            if (!this.registered || Math.abs(bpm - this.registeredBpm) >= 1.0) {
                double offset = detected > 0.0 ? tempo.secondsUntilNextBeat() : 0.0;
                this.register(bpm, offset, detected > 0.0 ? "detected" : "seed/fallback");
            }
        }

        /**
         * 自查：我们已经登记过音源，cat_jam 那边却没有（比如换台瞬间被别的实例的
         * {@code removeMusicSource} 顺手删掉），就直接补登记一次，不用等下一次节拍变化。
         */
        private void ensureRegistered() {
            if (!this.registered || this.registeredBpm <= 0.0) {
                return;
            }
            boolean alive;
            var level = Minecraft.getInstance().level;
            if (this.anchor.isEntity()) {
                // 实体已经不在客户端世界里时，cat_jam 会主动清掉音源，这时不该跟它对着干。
                boolean present = level != null && level.getEntity(this.anchor.entityId()) != null;
                alive = !present || cat_jam.isSourcePlayingFromEntity(this.anchor.entityId());
            } else {
                BlockPos pos = this.anchor.blockPos();
                // 区块没加载时同理。
                boolean loaded = level != null && level.isLoaded(pos);
                alive = !loaded || cat_jam.isSourcePlayingAtPos(pos);
            }
            if (!alive) {
                if (Config.debugLog()) {
                    CatJamNetMusic.LOGGER.info("[catjam_netmusic] source lost for {}, re-registering at {} BPM",
                            describe(this.anchor), this.registeredBpm);
                }
                this.addSource(DiscFactory.create(this.kind.discId(), this.registeredBpm, 0.0),
                        this.registeredBpm, "watchdog");
            }
        }

        private void register(double bpm, double offset, String reason) {
            double clamped = clampBpm(bpm);
            this.addSource(DiscFactory.create(this.kind.discId(), clamped, offset), clamped, reason);
            this.registered = true;
            this.registeredBpm = clamped;
        }

        private void addSource(Disc disc, double bpm, String reason) {
            if (Config.debugLog()) {
                CatJamNetMusic.LOGGER.info("[catjam_netmusic] registered {} for {} at {} BPM ({})",
                        this.kind, describe(this.anchor), bpm, reason);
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
