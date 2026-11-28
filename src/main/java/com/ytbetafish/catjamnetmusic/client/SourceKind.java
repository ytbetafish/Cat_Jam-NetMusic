package com.ytbetafish.catjamnetmusic.client;

import com.ytbetafish.catjamnetmusic.Config;

import java.util.Locale;

/** 我们能听见的两类「网络音乐机声源」。 */
public enum SourceKind {
    MUSIC_PLAYER,
    BIG_MEGAPHONE;

    public boolean isEnabled() {
        return switch (this) {
            case MUSIC_PLAYER -> Config.enableMusicPlayer();
            case BIG_MEGAPHONE -> Config.enableBigMegaphone();
        };
    }

    /** cat_jam 只拿它写日志，但保留一点可读性总归是好的。 */
    public String discId() {
        return "catjam_netmusic:" + name().toLowerCase(Locale.ROOT);
    }
}
