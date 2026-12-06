package com.ytbetafish.catjamnetmusic.client;

import com.shmove.cat_jam.discs.Disc;
import com.shmove.cat_jam.discs.DiscSegment;
import com.shmove.cat_jam.discs.NodPattern;
import com.ytbetafish.catjamnetmusic.Config;

import java.util.List;

/**
 * 把「当前估计出来的 BPM」翻译成 cat_jam 的 Disc。
 *
 * <p>cat_jam 的 Disc 是「一段段 BPM + 点头图案」，网络歌曲没有这种人工编好的谱子，
 * 所以我们只给一段无限长的节拍，靠 {@link TempoEstimator} 把 BPM 修正对。</p>
 */
public final class DiscFactory {
    /** 主线程 / 音频线程都会调用，缓存字段用 volatile，避免读到半更新的组合。 */
    private static volatile NodPattern cachedPattern;
    private static volatile String cachedPatternSource = "";

    private DiscFactory() {
    }

    public static Disc create(String id, double bpm, double offsetSeconds) {
        double safeBpm = bpm;
        if (!(safeBpm > 0.0)) {
            safeBpm = 100.0;
        }
        safeBpm = Math.min(400.0, Math.max(20.0, safeBpm));
        double safeOffset = Math.max(0.0, offsetSeconds);
        return new Disc(id, List.of(new DiscSegment(safeBpm, -1, pattern())), safeOffset);
    }

    private static NodPattern pattern() {
        String source = Config.nodPattern();
        if (cachedPattern != null && source.equals(cachedPatternSource)) {
            return cachedPattern;
        }
        NodPattern parsed;
        try {
            parsed = new NodPattern(source);
        } catch (RuntimeException e) {
            parsed = new NodPattern("xX");
        }
        cachedPattern = parsed;
        cachedPatternSource = source;
        return parsed;
    }
}
