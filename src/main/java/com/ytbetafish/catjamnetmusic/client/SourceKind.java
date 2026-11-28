package com.ytbetafish.catjamnetmusic.client;

import com.ytbetafish.catjamnetmusic.Config;

import java.util.Locale;

/** 我们能听见的三类「网络音乐机声源」。 */
public enum SourceKind {
    /** 音乐机（方块）。 */
    MUSIC_PLAYER,
    /** 大喇叭（方块，长连接广播）。 */
    BIG_MEGAPHONE,
    /** 挂在实体身上的播放：女仆音乐背包、精妙背包等。 */
    ENTITY_SOURCE;

    public boolean isEnabled() {
        return switch (this) {
            case MUSIC_PLAYER -> Config.enableMusicPlayer();
            case BIG_MEGAPHONE -> Config.enableBigMegaphone();
            case ENTITY_SOURCE -> Config.enableEntitySources();
        };
    }

    /** cat_jam 只拿它写日志，但保留一点可读性总归是好的。 */
    public String discId() {
        return "catjam_netmusic:" + name().toLowerCase(Locale.ROOT);
    }
}
