package com.ytbetafish.catjamnetmusic.client;

import java.nio.ByteBuffer;

/**
 * 从 NetMusic 解码出来的 PCM 里估一首歌的 BPM。
 *
 * <p>做法很朴素，但足够稳：</p>
 * <ol>
 *   <li>每 10 ms 算一次短时能量（RMS），取对数后做差分，得到「起音强度（onset）」；</li>
 *   <li>减掉最近 1 秒的均值，抑制持续音和音量渐变；</li>
 *   <li>对最近 6 秒的 onset 序列做归一化自相关，在 60–200 BPM 的 lag 区间里找峰；</li>
 *   <li>用对数域的 115 BPM 先验加权，避免把 2 拍/半拍选成主拍；</li>
 *   <li>连续两次分析都落在同一个值（±3%）才「锁定」，避免猫抖个不停；</li>
 *   <li>锁定之后每秒用 4 秒滑动窗口再算一次：如果新节拍连续 3 次都对上、且和当前值
 *       差得够远（&gt;6% 或 4 BPM），才平滑地换过去。广播／连播这种 BPM 会变的音源
 *       因此能跟上，而普通单曲不会因为一句广告就乱跳。</li>
 * </ol>
 *
 * <p>输入固定是 {@code PCM_SIGNED 16bit little-endian}——NetMusic 的
 * {@code NetMusicAudioStream} 在交给声音引擎之前已经转成了这个格式。</p>
 *
 * <p>这个类不碰任何 Minecraft 类型，所以可以直接跑单元测试。</p>
 */
public final class TempoEstimator {
    /** 分析帧率：每帧 10 ms。 */
    public static final int FRAMES_PER_SECOND = 100;

    private static final int HISTORY = 800;          // 8 秒环形缓冲
    private static final int MIN_FRAMES = 260;       // 攒够 2.6 秒才开始分析
    private static final int ANALYSIS_INTERVAL = 40; // 每 0.4 秒分析一次
    /** 默认允许相信的节拍区间；超出的一律丢掉，不让一次爆点污染后面一段时间。 */
    public static final double DEFAULT_MIN_BPM = 60.0;
    public static final double DEFAULT_MAX_BPM = 200.0;
    private static final double LOCK_CONFIDENCE = 0.22;
    private static final double PRIOR_CENTER = 115.0;
    private static final double PRIOR_SIGMA = 0.40;
    /** 锁定之后隔多久再看一次节奏：100 帧 = 1 秒。广播的 BPM 会变，必须持续跟。 */
    private static final int TRACK_INTERVAL = 100;
    /** 跟踪模式下用更短的窗口，跟得快一点（4 秒）。 */
    private static final int TRACK_WINDOW = 400;
    private static final int TRACK_MIN_WINDOW = 300;
    /** 换节拍要连续命中几次，避免广播里一句话就抖一次。 */
    private static final int DRIFT_HITS_REQUIRED = 3;
    private static final double DRIFT_CONFIDENCE = 0.25;
    /** 两次换速之间至少隔 2 秒。 */
    private static final int DRIFT_COOLDOWN = 200;

    private final float sampleRate;
    private final int channels;
    private final int hopSamples;
    private final boolean trackChanges;
    private final double minBpm;
    private final double maxBpm;

    /** 诊断开关：默认读系统属性，模组在运行时会按配置再设置一次。 */
    private static volatile boolean debug = Boolean.getBoolean("catjam.tempo.debug");

    public static void setDebug(boolean enabled) {
        debug = enabled;
    }

    private final float[] rawOnset = new float[HISTORY];
    private final float[] flux = new float[HISTORY];
    private int writeIndex;
    private int frameCount;

    private double energyAccumulator;
    private int sampleAccumulator;
    private float previousLogEnergy;
    private float recentOnsetSum;

    private volatile double lockedBpm;
    private volatile double lockedConfidence;
    private double candidateBpm;
    private int candidateHits;
    /** 锁定之后用来追踪「新节拍」的候选，和首次锁定分开计数。 */
    private double driftBpm;
    private int driftHits;
    private int lastDriftFrame = Integer.MIN_VALUE / 2;

    public TempoEstimator(float sampleRate, int channels) {
        this(sampleRate, channels, true, DEFAULT_MIN_BPM, DEFAULT_MAX_BPM);
    }

    public TempoEstimator(float sampleRate, int channels, boolean trackChanges) {
        this(sampleRate, channels, trackChanges, DEFAULT_MIN_BPM, DEFAULT_MAX_BPM);
    }

    public TempoEstimator(float sampleRate, int channels, boolean trackChanges, double minBpm, double maxBpm) {
        this.sampleRate = sampleRate > 1000.0f ? sampleRate : 44100.0f;
        this.channels = Math.max(1, channels);
        this.hopSamples = Math.max(64, Math.round(this.sampleRate / FRAMES_PER_SECOND));
        this.trackChanges = trackChanges;
        double low = minBpm > 20.0 ? minBpm : DEFAULT_MIN_BPM;
        double high = maxBpm > low ? maxBpm : DEFAULT_MAX_BPM;
        this.minBpm = low;
        this.maxBpm = high;
    }

    /**
     * 喂一段 PCM。允许分片、允许任意字节长度：内部按 hop 边界自己切。
     * 传入的 buffer 会被读完（调用方应当传 duplicate()）。
     */
    public synchronized void accept(ByteBuffer pcm) {
        if (pcm == null) {
            return;
        }
        while (pcm.remaining() >= 2) {
            int lo = pcm.get() & 0xFF;
            int hi = pcm.get() & 0xFF;
            short sample = (short) (lo | (hi << 8));
            energyAccumulator += (double) sample * sample;
            sampleAccumulator++;
            if (sampleAccumulator >= hopSamples * channels) {
                finishHop();
            }
        }
    }

    private void finishHop() {
        double rms = Math.sqrt(energyAccumulator / Math.max(1, sampleAccumulator));
        float logEnergy = (float) Math.log10(rms * rms + 1e-10);
        float onset = Math.max(0.0f, logEnergy - previousLogEnergy);
        previousLogEnergy = logEnergy;

        int index = writeIndex;
        if (frameCount >= FRAMES_PER_SECOND) {
            recentOnsetSum -= rawOnset[(index - FRAMES_PER_SECOND + HISTORY) % HISTORY];
        }
        float localMean = recentOnsetSum / (float) Math.max(1, Math.min(frameCount, FRAMES_PER_SECOND));

        rawOnset[index] = onset;
        flux[index] = Math.max(0.0f, onset - 0.85f * localMean);
        recentOnsetSum += onset;

        writeIndex = (index + 1) % HISTORY;
        frameCount++;

        energyAccumulator = 0.0;
        sampleAccumulator = 0;

        if (frameCount >= MIN_FRAMES) {
            if (lockedBpm <= 0.0) {
                if (frameCount % ANALYSIS_INTERVAL == 0) {
                    analyse(false);
                }
            } else if (trackChanges && frameCount % TRACK_INTERVAL == 0) {
                analyse(true);
            }
        }
    }

    private void analyse(boolean tracking) {
        int length = Math.min(frameCount, tracking ? TRACK_WINDOW : 600);
        if (length < (tracking ? TRACK_MIN_WINDOW : MIN_FRAMES)) {
            return;
        }
        double[] series = new double[length];
        for (int i = 0; i < length; i++) {
            int source = (writeIndex - length + i + HISTORY * 2) % HISTORY;
            series[i] = flux[source];
        }

        int lagMin = (int) Math.floor(FRAMES_PER_SECOND * 60.0 / maxBpm) + 1;
        int lagMax = (int) Math.ceil(FRAMES_PER_SECOND * 60.0 / minBpm);
        lagMax = Math.min(lagMax, length / 2);
        if (lagMax <= lagMin + 2) {
            return;
        }

        double[] scores = new double[lagMax + 2];
        double bestWeighted = -1.0;
        int bestLag = 0;
        for (int lag = lagMin; lag <= lagMax; lag++) {
            double numerator = 0.0;
            double energyA = 0.0;
            double energyB = 0.0;
            int count = length - lag;
            for (int i = 0; i < count; i++) {
                double a = series[i];
                double b = series[i + lag];
                numerator += a * b;
                energyA += a * a;
                energyB += b * b;
            }
            double correlation = numerator / Math.sqrt(energyA * energyB + 1e-12);
            scores[lag] = correlation;

            double bpm = FRAMES_PER_SECOND * 60.0 / lag;
            double prior = Math.exp(-0.5 * Math.pow(Math.log(bpm / PRIOR_CENTER) / PRIOR_SIGMA, 2));
            double weighted = correlation * prior;
            if (weighted > bestWeighted) {
                bestWeighted = weighted;
                bestLag = lag;
            }
        }
        if (bestLag == 0) {
            return;
        }

        double refinedLag = bestLag;
        if (bestLag > lagMin && bestLag < lagMax) {
            double left = scores[bestLag - 1];
            double middle = scores[bestLag];
            double right = scores[bestLag + 1];
            double denominator = left - 2.0 * middle + right;
            if (Math.abs(denominator) > 1e-9) {
                double delta = 0.5 * (left - right) / denominator;
                if (Math.abs(delta) < 1.0) {
                    refinedLag = bestLag + delta;
                }
            }
        }

        // 双击混淆：均匀的节拍序列在两倍、四倍周期的 lag 上相关性一样高，光看加权峰值
        // 容易把 160 BPM 锁成 80 甚至 40。只要「一半 lag」处也有足够的相关性，说明真正
        // 的基本周期是它的一半，一直折半到不能再折为止。
        for (int guard = 0; guard < 3; guard++) {
            int currentLag = (int) Math.round(refinedLag);
            int halfLag = (int) Math.round(refinedLag / 2.0);
            if (halfLag < lagMin || halfLag > lagMax || currentLag < lagMin || currentLag > lagMax) {
                break;
            }
            // 10 ms 的帧网格会把 37.5 这样的 lag 量化成 37/38 交替，单点比较会漏判，
            // 所以取半个 lag 附近三个点里最好的那个。
            double halfScore = Math.max(scores[Math.max(lagMin, halfLag - 1)],
                    Math.max(scores[halfLag], scores[Math.min(lagMax, halfLag + 1)]));
            if (Math.max(0.3, halfScore) < 0.35 * scores[currentLag]) {
                break;
            }
            refinedLag = refinedLag / 2.0;
        }
        double bpm = FRAMES_PER_SECOND * 60.0 / refinedLag;
        if (debug) {
            int c = (int) Math.round(refinedLag);
            int h = (int) Math.round(refinedLag / 2.0);
            System.out.printf("[tempo] tracking=%s frame=%d bestLag=%d refined=%.2f bpm=%.1f w=%.3f s(best)=%.3f s(half)=%.3f/%.3f/%.3f%n",
                    tracking, frameCount, bestLag, refinedLag, bpm, bestWeighted,
                    c >= lagMin && c <= lagMax ? scores[c] : -1.0,
                    h - 1 >= lagMin && h + 1 <= lagMax ? scores[h - 1] : -1.0,
                    h >= lagMin && h <= lagMax ? scores[h] : -1.0,
                    h - 1 >= lagMin && h + 1 <= lagMax ? scores[h + 1] : -1.0);
        }

        // 半拍/双拍是这类估计器最常见的错误，往 70–160 的常用区间拉一把。
        if (bpm > 160.0 && bpm / 2.0 >= 70.0) {
            bpm /= 2.0;
        } else if (bpm < 70.0 && bpm * 2.0 <= 190.0) {
            bpm *= 2.0;
        }

        // 一次爆点（电台里的一句人声、一声音效）经常算出荒谬的速度。区间外的值直接丢，
        // 既不参与首次锁定，也不参与「换速」计数，免得一次误差污染后面一段时间。
        if (bpm < minBpm || bpm > maxBpm) {
            if (debug) {
                System.out.printf("[tempo] rejected %.1f BPM (allowed %.0f-%.0f)%n", bpm, minBpm, maxBpm);
            }
            return;
        }

        if (!tracking) {
            if (bestWeighted < LOCK_CONFIDENCE) {
                return;
            }
            if (candidateBpm > 0.0 && Math.abs(bpm - candidateBpm) <= Math.max(2.0, candidateBpm * 0.03)) {
                candidateHits++;
            } else {
                candidateBpm = bpm;
                candidateHits = 1;
            }
            if (candidateHits >= 2) {
                lockedBpm = Math.round(bpm * 10.0) / 10.0;
                lockedConfidence = bestWeighted;
            }
            return;
        }

        track(bpm, bestWeighted);
    }

    /**
     * 锁定之后的跟随逻辑：和当前值差不多就什么都不做；差得明显才当成「换速」候选，
     * 连续命中若干次、且确实偏得够远（&gt;6% 或 4 BPM）才真的换，中间有冷却时间。
     */
    private void track(double bpm, double confidence) {
        double current = lockedBpm;
        if (current <= 0.0) {
            return;
        }

        // 还在当前节拍上：清掉换速候选，顺便刷新置信度。
        if (Math.abs(bpm - current) <= Math.max(2.0, current * 0.03)) {
            driftBpm = 0.0;
            driftHits = 0;
            lockedConfidence = confidence;
            return;
        }
        if (confidence < DRIFT_CONFIDENCE) {
            return;
        }

        if (driftBpm > 0.0 && Math.abs(bpm - driftBpm) <= Math.max(2.5, driftBpm * 0.04)) {
            driftHits++;
        } else {
            driftBpm = bpm;
            driftHits = 1;
        }
        driftBpm = bpm;

        boolean clearlyDifferent = Math.abs(bpm - current) > Math.max(4.0, current * 0.06);
        if (driftHits >= DRIFT_HITS_REQUIRED
                && clearlyDifferent
                && frameCount - lastDriftFrame >= DRIFT_COOLDOWN) {
            lockedBpm = Math.round(bpm * 10.0) / 10.0;
            lockedConfidence = confidence;
            lastDriftFrame = frameCount;
            driftBpm = 0.0;
            driftHits = 0;
            candidateBpm = 0.0;
            candidateHits = 0;
        }
    }

    /**
     * 距离下一个「拍点」还有多少秒。用来给 cat_jam 的 Disc 填 offset，
     * 让猫的点头落在拍子上，而不是随便找个相位。
     */
    public synchronized double secondsUntilNextBeat() {
        double bpm = lockedBpm;
        if (bpm <= 0.0 || frameCount <= 0) {
            return 0.0;
        }
        double period = FRAMES_PER_SECOND * 60.0 / bpm;
        int length = Math.min(frameCount, FRAMES_PER_SECOND * 4);
        int phases = (int) Math.ceil(period);
        if (phases <= 0) {
            return 0.0;
        }

        double bestPhase = 0.0;
        double bestValue = -1.0;
        for (int phase = 0; phase < phases; phase++) {
            double sum = 0.0;
            int count = 0;
            for (double back = phase; back < length; back += period) {
                int index = (writeIndex - 1 - (int) Math.round(back) + HISTORY * 2) % HISTORY;
                sum += flux[index];
                count++;
            }
            if (count > 0) {
                double average = sum / count;
                if (average > bestValue) {
                    bestValue = average;
                    bestPhase = phase;
                }
            }
        }

        double remaining = period - (bestPhase % period);
        if (remaining <= 0.0) {
            remaining = period;
        }
        return remaining / FRAMES_PER_SECOND;
    }

    public boolean hasAudio() {
        return frameCount > 0;
    }

    /** 0 表示还没锁定。 */
    public double lockedBpm() {
        return lockedBpm;
    }

    public double lockedConfidence() {
        return lockedConfidence;
    }

    public int framesProcessed() {
        return frameCount;
    }
}
