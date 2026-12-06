package com.ytbetafish.catjamnetmusic;

import com.ytbetafish.catjamnetmusic.client.TempoEstimator;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * 客户端配置。全部是「猫怎么跳」的开关，没有服务端同步的东西。
 *
 * <p>读取走一层 1 秒的缓存：{@link #current()} 把整份配置拍成一个不可变快照，
 * 调用方（每 tick 的 {@code SoundWatcher}、每次登记的 {@code DiscFactory}）拿同一个对象，
 * 不再每个 tick 反复碰 {@code ModConfigSpec}。代价是改完配置最多 1 秒才生效。</p>
 */
public final class Config {
    public static final ModConfigSpec SPEC;

    private static final ModConfigSpec.BooleanValue ENABLE_MUSIC_PLAYER;
    private static final ModConfigSpec.BooleanValue ENABLE_ENTITY_SOURCES;
    private static final ModConfigSpec.BooleanValue ENABLE_PORTABLE_PLAYER;
    private static final ModConfigSpec.BooleanValue AUTO_BPM;
    private static final ModConfigSpec.BooleanValue TRACK_LIVE_TEMPO;
    private static final ModConfigSpec.IntValue FALLBACK_BPM;
    private static final ModConfigSpec.IntValue MIN_BPM;
    private static final ModConfigSpec.IntValue MAX_BPM;
    private static final ModConfigSpec.ConfigValue<String> NOD_PATTERN;
    private static final ModConfigSpec.BooleanValue DEBUG_LOG;

    /** 缓存有效期：1 秒。配置界面改完基本感觉不到延迟，又省掉了每 tick 的 spec 读取。 */
    private static final long CACHE_NANOS = 1_000_000_000L;

    private static volatile Snapshot cached;
    private static volatile long cachedAtNanos;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        builder.comment("Which Net Music devices should make cats dance.").push("sources");
        ENABLE_MUSIC_PLAYER = builder
                .comment("Music Player block (音乐机) playing a CD.")
                .define("enable_music_player", true);
        ENABLE_ENTITY_SOURCES = builder
                .comment("Music played by an entity: maid music backpack (女仆音乐背包),",
                        "Sophisticated Backpacks' music player, and any future Net Music entity source.")
                .define("enable_entity_sources", true);
        ENABLE_PORTABLE_PLAYER = builder
                .comment("Portable music player from the 'Net Music: Play List' add-on (播放列表的便携式播放器),",
                        "i.e. carrying a playlist around and playing it on the move.",
                        "Also covers its 'play for entity' and ender-music-player sounds.")
                .define("enable_portable_player", true);
        builder.pop();

        builder.comment("How the beat is chosen.").push("rhythm");
        AUTO_BPM = builder
                .comment("Analyse the decoded audio and lock onto the real tempo.",
                        "Disable this if you only want a constant, predictable bob.")
                .define("auto_bpm", true);
        TRACK_LIVE_TEMPO = builder
                .comment("Keep re-checking the tempo after it locks, so a non-stop playlist",
                        "that changes BPM makes the cats speed up / slow down.",
                        "Costs a tiny bit of CPU every second; disable for fixed-tempo songs.")
                .define("track_live_tempo", true);
        FALLBACK_BPM = builder
                .comment("Tempo used before auto-detection locks, or when auto_bpm is off.")
                .defineInRange("fallback_bpm", 100, 30, 300);
        MIN_BPM = builder
                .comment("Lowest tempo the analyser is allowed to believe.",
                        "Sound effects / noise can produce a silly value for a moment;",
                        "anything outside [min_bpm, max_bpm] is thrown away instead of being used.")
                .defineInRange("min_bpm", 60, 30, 150);
        MAX_BPM = builder
                .comment("Highest tempo the analyser is allowed to believe.")
                .defineInRange("max_bpm", 200, 90, 400);
        NOD_PATTERN = builder
                .comment("cat_jam nod pattern: 'X' normal nod, 'x' slight nod, '_' pause.",
                        "Length defines the loop, e.g. 'xX' alternates slight/normal.")
                .define("nod_pattern", "xX");
        builder.pop();

        builder.comment("Troubleshooting. Turn this on if the cats don't dance and you want to know why.").push("debug");
        DEBUG_LOG = builder
                .comment("Log every detected Net Music sound, the anchor it resolved to,",
                        "and each tempo lock / change to logs/latest.log.",
                        "Off by default; only meant for diagnosing.")
                .define("log_sound_detection", false);
        builder.pop();

        SPEC = builder.build();
    }

    private Config() {
    }

    /** 一份不可变的配置快照。字段就是调用方真正需要的全部值，区间已经整理过。 */
    public record Snapshot(boolean musicPlayer, boolean entitySources, boolean portablePlayer,
                           boolean autoBpm, boolean trackLiveTempo,
                           double minBpm, double maxBpm, int fallbackBpm,
                           String nodPattern, boolean debugLog) {
    }

    /** 当前配置快照；最多缓存 1 秒。 */
    public static Snapshot current() {
        Snapshot snapshot = cached;
        if (snapshot != null && System.nanoTime() - cachedAtNanos < CACHE_NANOS) {
            return snapshot;
        }
        synchronized (Config.class) {
            long now = System.nanoTime();
            if (cached != null && now - cachedAtNanos < CACHE_NANOS) {
                return cached;
            }
            cached = read();
            cachedAtNanos = now;
            return cached;
        }
    }

    /** 强制下次读取重新拍快照（例如配置界面保存之后想立刻生效）。 */
    public static void invalidate() {
        cached = null;
    }

    private static Snapshot read() {
        int rawMin;
        int rawMax;
        try {
            rawMin = MIN_BPM.get();
            rawMax = MAX_BPM.get();
        } catch (IllegalStateException e) {
            rawMin = 60;
            rawMax = 200;
        }
        // min/max 是各自独立定义的，玩家可能写出 min_bpm=150, max_bpm=90 这种自相矛盾的组合；
        // 分析器（TempoEstimator）和登记逻辑（SoundWatcher）共用这一份整理后的区间。
        double[] range = TempoEstimator.normaliseRange(rawMin, rawMax);

        int fallback;
        try {
            fallback = FALLBACK_BPM.get();
        } catch (IllegalStateException e) {
            fallback = 100;
        }
        int clampedFallback = (int) Math.round(Math.max(range[0], Math.min(range[1], fallback)));

        String pattern;
        try {
            pattern = NOD_PATTERN.get();
        } catch (IllegalStateException e) {
            pattern = "xX";
        }

        return new Snapshot(
                bool(ENABLE_MUSIC_PLAYER, true),
                bool(ENABLE_ENTITY_SOURCES, true),
                bool(ENABLE_PORTABLE_PLAYER, true),
                bool(AUTO_BPM, true),
                bool(TRACK_LIVE_TEMPO, true),
                range[0], range[1], clampedFallback,
                pattern,
                bool(DEBUG_LOG, false));
    }

    public static boolean enableMusicPlayer() {
        return current().musicPlayer();
    }

    public static boolean enableEntitySources() {
        return current().entitySources();
    }

    public static boolean enablePortablePlayer() {
        return current().portablePlayer();
    }

    public static boolean autoBpm() {
        return current().autoBpm();
    }

    /** 锁定后是否继续追踪节拍变化（连播歌单换歌时会变）。 */
    public static boolean trackLiveTempo() {
        return current().trackLiveTempo();
    }

    public static int fallbackBpm() {
        return current().fallbackBpm();
    }

    /** 允许相信的节拍区间，已做过交叉校验。 */
    public static double[] bpmRange() {
        Snapshot snapshot = current();
        return new double[]{snapshot.minBpm(), snapshot.maxBpm()};
    }

    public static int minBpm() {
        return (int) Math.round(current().minBpm());
    }

    public static int maxBpm() {
        return (int) Math.round(current().maxBpm());
    }

    public static String nodPattern() {
        return current().nodPattern();
    }

    public static boolean debugLog() {
        return current().debugLog();
    }

    private static boolean bool(ModConfigSpec.BooleanValue value, boolean fallback) {
        try {
            return value.get();
        } catch (IllegalStateException e) {
            return fallback;
        }
    }
}
