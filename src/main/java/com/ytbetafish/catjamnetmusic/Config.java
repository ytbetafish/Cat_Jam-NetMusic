package com.ytbetafish.catjamnetmusic;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * 客户端配置。全部是「猫怎么跳」的开关，没有服务端同步的东西。
 */
public final class Config {
    public static final ModConfigSpec SPEC;

    private static final ModConfigSpec.BooleanValue ENABLE_MUSIC_PLAYER;
    private static final ModConfigSpec.BooleanValue ENABLE_BIG_MEGAPHONE;
    private static final ModConfigSpec.BooleanValue ENABLE_ENTITY_SOURCES;
    private static final ModConfigSpec.BooleanValue ENABLE_PORTABLE_PLAYER;
    private static final ModConfigSpec.BooleanValue AUTO_BPM;
    private static final ModConfigSpec.BooleanValue TRACK_LIVE_TEMPO;
    private static final ModConfigSpec.IntValue FALLBACK_BPM;
    private static final ModConfigSpec.IntValue MIN_BPM;
    private static final ModConfigSpec.IntValue MAX_BPM;
    private static final ModConfigSpec.IntValue SWITCH_GRACE_SECONDS;
    private static final ModConfigSpec.ConfigValue<String> NOD_PATTERN;
    private static final ModConfigSpec.BooleanValue DEBUG_LOG;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        builder.comment("Which Net Music devices should make cats dance.").push("sources");
        ENABLE_MUSIC_PLAYER = builder
                .comment("Music Player block (音乐机) playing a CD.")
                .define("enable_music_player", true);
        ENABLE_BIG_MEGAPHONE = builder
                .comment("Big Megaphone block (大喇叭) broadcasting a stream.")
                .define("enable_big_megaphone", true);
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
                .comment("Keep re-checking the tempo after it locks, so a Big Megaphone broadcast",
                        "or a non-stop playlist that changes BPM will make the cats speed up / slow down.",
                        "Costs a tiny bit of CPU every second; disable for fixed-tempo songs.")
                .define("track_live_tempo", true);
        FALLBACK_BPM = builder
                .comment("Tempo used before auto-detection locks, or when auto_bpm is off.")
                .defineInRange("fallback_bpm", 100, 30, 300);
        MIN_BPM = builder
                .comment("Lowest tempo the analyser is allowed to believe.",
                        "Radio shows / sound effects can produce a silly value for a moment;",
                        "anything outside [min_bpm, max_bpm] is thrown away instead of being used.")
                .defineInRange("min_bpm", 60, 30, 150);
        MAX_BPM = builder
                .comment("Highest tempo the analyser is allowed to believe.")
                .defineInRange("max_bpm", 200, 90, 400);
        SWITCH_GRACE_SECONDS = builder
                .comment("How long the cats keep dancing after a Net Music sound stops without a replacement.",
                        "Big Megaphone re-opens its stream when you switch stations in its GUI; while the new",
                        "stream is still connecting nothing is playing, and without this grace the cats",
                        "would stand still the moment you switch. Raise it if your radio takes long to start.")
                .defineInRange("switch_grace_seconds", 12, 0, 60);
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

    public static boolean enableMusicPlayer() {
        return bool(ENABLE_MUSIC_PLAYER, true);
    }

    public static boolean enableBigMegaphone() {
        return bool(ENABLE_BIG_MEGAPHONE, true);
    }

    public static boolean enableEntitySources() {
        return bool(ENABLE_ENTITY_SOURCES, true);
    }

    public static boolean enablePortablePlayer() {
        return bool(ENABLE_PORTABLE_PLAYER, true);
    }

    public static boolean autoBpm() {
        return bool(AUTO_BPM, true);
    }

    /** 锁定后是否继续追踪节拍变化（大喇叭广播、连播歌单）。 */
    public static boolean trackLiveTempo() {
        return bool(TRACK_LIVE_TEMPO, true);
    }

    public static int fallbackBpm() {
        try {
            return FALLBACK_BPM.get();
        } catch (IllegalStateException e) {
            return 100;
        }
    }

    public static int minBpm() {
        try {
            return MIN_BPM.get();
        } catch (IllegalStateException e) {
            return 60;
        }
    }

    public static int maxBpm() {
        try {
            return MAX_BPM.get();
        } catch (IllegalStateException e) {
            return 200;
        }
    }

    /** 声音停了以后还让猫继续跳多久（秒）。大喇叭换台时新流要重新连接，这段空档靠它兜住。 */
    public static int switchGraceSeconds() {
        try {
            return SWITCH_GRACE_SECONDS.get();
        } catch (IllegalStateException e) {
            return 12;
        }
    }

    public static String nodPattern() {        try {
            return NOD_PATTERN.get();
        } catch (IllegalStateException e) {
            return "xX";
        }
    }

    public static boolean debugLog() {
        return bool(DEBUG_LOG, false);
    }

    private static boolean bool(ModConfigSpec.BooleanValue value, boolean fallback) {
        try {
            return value.get();
        } catch (IllegalStateException e) {
            return fallback;
        }
    }
}
