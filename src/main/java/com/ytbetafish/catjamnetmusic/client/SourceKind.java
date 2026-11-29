package com.ytbetafish.catjamnetmusic.client;

import com.ytbetafish.catjamnetmusic.Config;

import java.util.Locale;

/** 我们能听见的三类「网络音乐机音乐源」。大喇叭（网络电台）刻意不在其中。 */
public enum SourceKind {
    /** 音乐机（方块）。 */
    MUSIC_PLAYER,
    /** 挂在实体身上的播放：女仆音乐背包、精妙背包等。 */
    ENTITY_SOURCE,
    /** 「网络音乐机：播放列表」附属模组的便携式播放器（跟着玩家走）。 */
    PORTABLE_PLAYER;

    public boolean isEnabled() {
        return switch (this) {
            case MUSIC_PLAYER -> Config.enableMusicPlayer();
            case ENTITY_SOURCE -> Config.enableEntitySources();
            case PORTABLE_PLAYER -> Config.enablePortablePlayer();
        };
    }

    /** cat_jam 只拿它写日志，但保留一点可读性总归是好的。 */
    public String discId() {
        return "catjam_netmusic:" + name().toLowerCase(Locale.ROOT);
    }
}
