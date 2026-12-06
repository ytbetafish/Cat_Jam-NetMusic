package com.ytbetafish.catjamnetmusic.client;

import java.nio.ByteBuffer;

/**
 * 从 NetMusic 解码出来的 PCM 里估一首歌的 BPM。
 *
 * <p>做法很朴素，但足够稳：</p>
 * <ol>
 *   <li>每 10 ms 算一次短时能量（RMS），取对数后做差分，得到「起音强度（onset）」；</li>
 *   <li>减掉最近 1 秒的均值，抑制持续音和音量渐变；</li>
 *   <li>对最近 6 秒的 onset 序列做归一化自相关，在配置的 BPM 区间对应 lag 里找峰；</li>
 *   <li>用对数域的 115 BPM 先验加权，避免把 2 拍/半拍选成主拍；</li>
 *   <li>连续两次分析都落在同一个值（±3%）才「锁定」，避免猫抖个不停；</li>
 *   <li>锁定之后每秒用 4 秒滑动窗口再算一次：如果新节拍连续 3 次都对上、且和当前值
 *       差得够远（&gt;6% 或 4 BPM），才平滑地换过去。广播／连播这种 BPM 会变的音源
 *       因此能跟上，而普通单曲不会因为一句广告就乱跳。</li>
 * </ol>
 *
 * <p>输入假设：NetMusic 的 {@code NetMusicAudioStream} 会把解码结果统一转成
 * {@code PCM_SIGNED}（little-endian），位深沿用源编码、未知时才按 16bit。这里按格式里的
 * 位深解析 1/2/3/4 字节采样（8bit 按带符号字节，24/32bit 取最高两字节，只用于能量与
 * 自相关），所以 16bit 之外也不用再改代码。</p>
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
    /** 折半守卫：半个周期的相关性至少要到当前峰的 35%，才认为「半拍才是真周期」。 */
    private static final double HALF_PERIOD_RATIO = 0.35;

    private final float sampleRate;
    private final int channels;
    private final int hopSamples;
    private final boolean trackChanges;
    private final double minBpm;
    private final double maxBpm;
    /** 每个采样的字节数：1/2/3/4，来自音频格式；未知时按 2（16bit）。 */
    private final int bytesPerSample;

    /** 诊断开关的默认值；每个实例可以单独覆盖（同一个进程里可能有多个音源）。 */
    private static volatile boolean debugDefault = Boolean.getBoolean("catjam.tempo.debug");
    private volatile boolean debug = debugDefault;

    /** 全局默认（系统属性 / 没有配置时的行为）；新实例创建时继承这个值。 */
    public static void setDebug(boolean enabled) {
        debugDefault = enabled;
    }

    public static boolean debug() {
        return debugDefault;
    }

    /** 单个估计器的诊断开关：{@code SoundWatcher} 建实例时按配置打一次。 */
    public void setDebugEnabled(boolean enabled) {
        this.debug = enabled;
    }

    /** 环形缓冲及其索引只在音频线程写，读取时用 {@link #ringLock} 保护，保证相位计算看到完整帧。 */
    private final Object ringLock = new Object();
    private final float[] rawOnset = new float[HISTORY];
    private final float[] flux = new float[HISTORY];
    private int writeIndex;
    /**
     * 音频线程写、主线程读（{@code hasAudio()} 与调试打印），没有放进 {@link #ringLock}，
     * 所以必须 volatile 保证可见性，否则主线程可能一直看到 0，识别晚一拍。
     */
    private volatile int frameCount;

    /** 预分配的临时数组：分析路径不再每次 new，减少 GC 和锁内耗时。 */
    private final double[] seriesBuffer = new double[HISTORY];
    private final double[] scoreBuffer = new double[HISTORY / 2 + 4];
    /** 相位扫描用的快照：锁内只拷贝，计算放到锁外（最长 4 秒）。 */
    private final float[] phaseBuffer = new float[FRAMES_PER_SECOND * 4];

    private double energyAccumulator;
    private int sampleAccumulator;
    /**
     * 不足一个采样（1/2/3/4 字节）时留下的尾巴，下一段 PCM 接上，避免采样错位。
     * 原来是单个 byte，只能处理「奇数长度丢 1 字节」；改成按位深累积更通用。
     */
    private final byte[] pendingSample = new byte[4];
    private int pendingBytes;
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
        this(sampleRate, channels, trackChanges, minBpm, maxBpm, 2);
    }

    /**
     * @param bytesPerSample 每个采样的字节数（1/2/3/4），由音频格式的位深决定；
     *                       Net Music 常见是 16bit（2 字节），未知时也按 2 处理
     */
    public TempoEstimator(float sampleRate, int channels, boolean trackChanges, double minBpm, double maxBpm,
                          int bytesPerSample) {
        this.sampleRate = sampleRate > 1000.0f ? sampleRate : 44100.0f;
        this.channels = Math.max(1, channels);
        this.hopSamples = Math.max(64, Math.round(this.sampleRate / FRAMES_PER_SECOND));
        this.trackChanges = trackChanges;
        this.bytesPerSample = bytesPerSample >= 1 && bytesPerSample <= 4 ? bytesPerSample : 2;
        double[] range = normaliseRange(minBpm, maxBpm);
        this.minBpm = range[0];
        this.maxBpm = range[1];
    }

    /**
     * 把配置来的区间整理成可用的 [min, max]。
     *
     * <p>规则（与实现一致）：某一端越出 30–400 时，<b>该端</b>退回默认值
     * （min → 60、max → 200），另一端保持原值；顺序写反或两端贴在一起时整体退回默认
     * 60–200。这里不做「夹到 30/400 边界」——那会让 150/90 这种写反的组合被夹成 150/150，
     * 反而更难用。调用方（配置读取、声音监视）都用这一个口径，避免「分析器按 150–200 算、
     * 登记时却按 150–90 夹」这种不一致。</p>
     */
    public static double[] normaliseRange(double minBpm, double maxBpm) {
        double low = minBpm >= 30.0 && minBpm <= 400.0 ? minBpm : DEFAULT_MIN_BPM;
        double high = maxBpm >= 30.0 && maxBpm <= 400.0 ? maxBpm : DEFAULT_MAX_BPM;
        if (high <= low) {
            low = DEFAULT_MIN_BPM;
            high = DEFAULT_MAX_BPM;
        }
        return new double[]{low, high};
    }

    /**
     * 喂一段 PCM。允许分片、允许任意字节长度：内部按 hop 边界自己切。
     * 传入的 buffer 会被读完（调用方应当传 duplicate()）。
     *
     * <p>这里不再整体加锁：解析只由音频线程做，分析结果通过 volatile 字段发布，
     * 只有环形缓冲的拷贝用 {@link #ringLock} 短暂同步，分析本身在锁外跑。</p>
     */
    public void accept(ByteBuffer pcm) {
        if (pcm == null) {
            return;
        }
        while (pcm.hasRemaining()) {
            pendingSample[pendingBytes++] = pcm.get();
            if (pendingBytes == bytesPerSample) {
                pushSample(decodeSample());
                pendingBytes = 0;
            }
        }
    }

    /**
     * 按位深把累积好的字节解成一个采样值（统一缩放到 16bit 幅度，只用于能量/自相关）。
     *
     * <p>Net Music 输出的是 little-endian PCM：8bit 是带符号字节，16bit 取低两字节，
     * 24/32bit 取最高的两字节——对 BPM 分析来说保留高位的动态范围就够了。</p>
     */
    private short decodeSample() {
        if (bytesPerSample == 1) {
            return (short) (pendingSample[0] << 8);
        }
        int hi = bytesPerSample - 2;
        int low8 = pendingSample[hi] & 0xFF;
        int high8 = pendingSample[hi + 1] & 0xFF;
        return (short) (low8 | (high8 << 8));
    }

    private void pushSample(short sample) {
        energyAccumulator += (double) sample * sample;
        sampleAccumulator++;
        if (sampleAccumulator >= hopSamples * channels) {
            finishHop();
        }
    }

    private void finishHop() {
        double rms = Math.sqrt(energyAccumulator / Math.max(1, sampleAccumulator));
        float logEnergy = (float) Math.log10(rms * rms + 1e-10);
        float onset = Math.max(0.0f, logEnergy - previousLogEnergy);
        previousLogEnergy = logEnergy;

        boolean analyseNow;
        boolean tracking;
        synchronized (ringLock) {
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

            tracking = lockedBpm > 0.0;
            analyseNow = frameCount >= MIN_FRAMES
                    && ((!tracking && frameCount % ANALYSIS_INTERVAL == 0)
                    || (tracking && trackChanges && frameCount % TRACK_INTERVAL == 0));
        }

        energyAccumulator = 0.0;
        sampleAccumulator = 0;

        if (analyseNow) {
            analyse(tracking);
        }
    }

    private void analyse(boolean tracking) {
        int length = Math.min(frameCount, tracking ? TRACK_WINDOW : 600);
        if (length < (tracking ? TRACK_MIN_WINDOW : MIN_FRAMES)) {
            return;
        }
        synchronized (ringLock) {
            for (int i = 0; i < length; i++) {
                int source = (writeIndex - length + i + HISTORY * 2) % HISTORY;
                seriesBuffer[i] = flux[source];
            }
        }

        // lag 区间要能真正覆盖配置的 BPM 两端：200 BPM 的 lag 正好是 30 帧，
        // 用 floor(...)+1 会把上界砍到 193 BPM，导致 200 只能被当成 100。
        int lagMin = Math.max(2, (int) Math.floor(FRAMES_PER_SECOND * 60.0 / maxBpm));
        int lagMax = (int) Math.ceil(FRAMES_PER_SECOND * 60.0 / minBpm);
        lagMax = Math.min(lagMax, length / 2);
        if (lagMax <= lagMin + 2 || lagMax + 1 >= scoreBuffer.length) {
            return;
        }

        double bestWeighted = -1.0;
        int bestLag = 0;
        for (int lag = lagMin; lag <= lagMax; lag++) {
            double numerator = 0.0;
            double energyA = 0.0;
            double energyB = 0.0;
            int count = length - lag;
            for (int i = 0; i < count; i++) {
                double a = seriesBuffer[i];
                double b = seriesBuffer[i + lag];
                numerator += a * b;
                energyA += a * a;
                energyB += b * b;
            }
            double correlation = numerator / Math.sqrt(energyA * energyB + 1e-12);
            scoreBuffer[lag] = correlation;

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
            double left = scoreBuffer[bestLag - 1];
            double middle = scoreBuffer[bestLag];
            double right = scoreBuffer[bestLag + 1];
            double denominator = left - 2.0 * middle + right;
            if (Math.abs(denominator) > 1e-9) {
                double delta = 0.5 * (left - right) / denominator;
                if (Math.abs(delta) < 1.0) {
                    refinedLag = bestLag + delta;
                }
            }
        }

        if (debug) {
            int c = bestLag;
            int h = (int) Math.round(refinedLag / 2.0);
            System.out.printf("[tempo] tracking=%s frame=%d bestLag=%d refined=%.2f w=%.3f s(best)=%.3f s(half)=%.3f/%.3f/%.3f%n",
                    tracking, frameCount, bestLag, refinedLag, bestWeighted,
                    scoreBuffer[c],
                    h - 1 >= lagMin ? scoreBuffer[h - 1] : -1.0,
                    h >= lagMin && h <= lagMax ? scoreBuffer[h] : -1.0,
                    h + 1 <= lagMax ? scoreBuffer[h + 1] : -1.0);
        }

        // 双击混淆：均匀的节拍序列在两倍、四倍周期的 lag 上相关性一样高，光看加权峰值
        // 容易把 160 BPM 锁成 80 甚至 40。只有当「一半 lag」处也有足够的相关性
        // （≥ 当前峰的 HALF_PERIOD_RATIO），才说明真正的基本周期是它的一半。
        for (int guard = 0; guard < 3; guard++) {
            int currentLag = (int) Math.round(refinedLag);
            int halfLag = (int) Math.round(refinedLag / 2.0);
            if (halfLag < lagMin || halfLag > lagMax || currentLag < lagMin || currentLag > lagMax) {
                break;
            }
            // 10 ms 的帧网格会把 37.5 这样的 lag 量化成 37/38 交替，单点比较会漏判，
            // 所以取半个 lag 附近三个点里最好的那个。
            double halfScore = Math.max(scoreBuffer[Math.max(lagMin, halfLag - 1)],
                    Math.max(scoreBuffer[halfLag], scoreBuffer[Math.min(lagMax, halfLag + 1)]));
            if (halfScore < HALF_PERIOD_RATIO * scoreBuffer[currentLag]) {
                break;
            }
            refinedLag = refinedLag / 2.0;
        }
        double bpm = FRAMES_PER_SECOND * 60.0 / refinedLag;

        // 半拍/双拍的另一半修正：不再用写死的 70–160，而是按配置区间判断，
        // 只有当「快一倍/慢一倍」刚好落进允许区间时才采纳。
        if (bpm < minBpm) {
            double doubled = bpm * 2.0;
            if (doubled <= maxBpm) {
                bpm = doubled;
            }
        } else if (bpm > maxBpm) {
            double halved = bpm / 2.0;
            if (halved >= minBpm) {
                bpm = halved;
            }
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

        // 候选值只在「换了候选」时更新；命中已有候选时保持原值，
        // 否则这次赋值会把上面分支的判断结果直接抹掉。
        if (driftBpm > 0.0 && Math.abs(bpm - driftBpm) <= Math.max(2.5, driftBpm * 0.04)) {
            driftHits++;
        } else {
            driftBpm = bpm;
            driftHits = 1;
        }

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
     *
     * <p>锁内只把最近 4 秒的 flux 拷进 {@link #phaseBuffer}，相位对齐的循环放到锁外算，
     * 主线程取 offset 时不会和音频线程的分析抢 {@link #ringLock}。</p>
     */
    public double secondsUntilNextBeat() {
        double bpm = lockedBpm;
        if (bpm <= 0.0) {
            return 0.0;
        }
        double period = FRAMES_PER_SECOND * 60.0 / bpm;
        int phases = (int) Math.ceil(period);
        if (phases <= 0 || !Double.isFinite(period) || period < 1.0) {
            return 0.0;
        }

        int length;
        synchronized (ringLock) {
            if (frameCount <= 0) {
                return 0.0;
            }
            length = Math.min(frameCount, phaseBuffer.length);
            // 约定 phaseBuffer[length - 1] 是最新一帧。
            for (int i = 0; i < length; i++) {
                int source = (writeIndex - length + i + HISTORY * 2) % HISTORY;
                phaseBuffer[i] = flux[source];
            }
        }

        double bestPhase = 0.0;
        double bestValue = -1.0;
        for (int phase = 0; phase < phases; phase++) {
            double sum = 0.0;
            int count = 0;
            for (double back = phase; back < length; back += period) {
                int index = length - 1 - (int) Math.round(back);
                if (index < 0 || index >= length) {
                    continue;
                }
                sum += phaseBuffer[index];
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
