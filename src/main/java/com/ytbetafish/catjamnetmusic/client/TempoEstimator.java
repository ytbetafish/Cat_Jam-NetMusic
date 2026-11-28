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
 *   <li>连续两次分析都落在同一个值（±3%）才「锁定」，锁定后不再改，避免猫抖个不停。</li>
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
    private static final double MIN_BPM = 60.0;
    private static final double MAX_BPM = 200.0;
    private static final double LOCK_CONFIDENCE = 0.22;
    private static final double PRIOR_CENTER = 115.0;
    private static final double PRIOR_SIGMA = 0.40;

    private final float sampleRate;
    private final int channels;
    private final int hopSamples;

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

    public TempoEstimator(float sampleRate, int channels) {
        this.sampleRate = sampleRate > 1000.0f ? sampleRate : 44100.0f;
        this.channels = Math.max(1, channels);
        this.hopSamples = Math.max(64, Math.round(this.sampleRate / FRAMES_PER_SECOND));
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

        if (lockedBpm <= 0.0 && frameCount >= MIN_FRAMES && frameCount % ANALYSIS_INTERVAL == 0) {
            analyse();
        }
    }

    private void analyse() {
        int length = Math.min(frameCount, 600);
        if (length < MIN_FRAMES) {
            return;
        }
        double[] series = new double[length];
        for (int i = 0; i < length; i++) {
            int source = (writeIndex - length + i + HISTORY * 2) % HISTORY;
            series[i] = flux[source];
        }

        int lagMin = (int) Math.floor(FRAMES_PER_SECOND * 60.0 / MAX_BPM) + 1;
        int lagMax = (int) Math.ceil(FRAMES_PER_SECOND * 60.0 / MIN_BPM);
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

        double bpm = FRAMES_PER_SECOND * 60.0 / refinedLag;
        // 半拍/双拍是这类估计器最常见的错误，往 70–160 的常用区间拉一把。
        if (bpm > 160.0 && bpm / 2.0 >= 70.0) {
            bpm /= 2.0;
        } else if (bpm < 70.0 && bpm * 2.0 <= 190.0) {
            bpm *= 2.0;
        }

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
