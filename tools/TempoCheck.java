import com.ytbetafish.catjamnetmusic.client.TempoEstimator;

import java.nio.ByteBuffer;

/**
 * 零依赖的算法自检：用合成「节拍器」PCM 验证 BPM 估计。
 *
 * <p>之所以不做成 JUnit：这个模组的前置 jar 只能放在 libs/ 本地，构建环境经常是离线的，
 * 为了一个自检再拉一整套测试框架不划算。这里 javac + java 就能跑。</p>
 *
 * <pre>
 * javac -encoding UTF-8 -d tools/out tools/TempoCheck.java \
 *       src/main/java/com/ytbetafish/catjamnetmusic/client/TempoEstimator.java
 * java -cp tools/out TempoCheck
 * </pre>
 *
 * <p>覆盖面：60–200 BPM 每 5 BPM 一档；同区间再跑一遍叠加 10% 幅度随机噪声；
 * 24bit 采样（3 字节、奇数分片）、奇数长度分片、相位、换速、区间外爆点、
 * 以及配置区间的交叉校验。</p>
 */
public final class TempoCheck {
    private static final int SAMPLE_RATE = 44100;

    public static void main(String[] args) {
        int checked = 0;
        for (double bpm = 60.0; bpm <= 200.0 + 1e-9; bpm += 5.0) {
            check(bpm);
            checked++;
        }
        System.out.printf("OK  %d tempos in 60-200 BPM all within tolerance%n", checked);

        checkNoisy();
        checkWideSamples();
        checkOddLengthChunks();
        checkOffset();
        checkLiveTempo();
        checkOutOfRangeIgnored();
        checkRangeNormalisation();
        System.out.println("ALL CHECKS PASSED");
    }

    private static void check(double bpm) {
        TempoEstimator estimator = new TempoEstimator(44100.0f, 1);
        feed(estimator, bpm, 12.0);
        double detected = estimator.lockedBpm();
        if (detected <= 0.0) {
            throw new AssertionError("no tempo lock for " + bpm + " BPM");
        }
        double tolerance = Math.max(4.0, bpm * 0.05);
        if (Math.abs(detected - bpm) > tolerance) {
            throw new AssertionError("expected ~" + bpm + " BPM (+-" + tolerance + "), detected " + detected);
        }
    }

    /**
     * 含噪扫描：在节拍器脉冲上叠加 +-10% 幅度的随机噪声（同档位固定种子，结果可复现）。
     */
    private static void checkNoisy() {
        int checked = 0;
        for (double bpm = 60.0; bpm <= 200.0 + 1e-9; bpm += 10.0) {
            TempoEstimator estimator = new TempoEstimator(44100.0f, 1);
            feed(estimator, bpm, 12.0, 0.10);
            double detected = estimator.lockedBpm();
            if (detected <= 0.0) {
                throw new AssertionError("noisy: no tempo lock for " + bpm + " BPM");
            }
            double tolerance = Math.max(5.0, bpm * 0.06);
            if (Math.abs(detected - bpm) > tolerance) {
                throw new AssertionError("noisy: expected ~" + bpm + " BPM (+-" + tolerance
                        + "), detected " + detected);
            }
            checked++;
        }
        System.out.printf("OK  %d tempos in 60-200 BPM with 10%% noise all within tolerance%n", checked);
    }

    /**
     * 24bit（3 字节 little-endian）采样：位深沿用源编码，估计器要按格式解析，
     * 不能假定恒为 2 字节。用奇数分片顺便验证「不足一个采样」的尾巴也接对了。
     */
    private static void checkWideSamples() {
        TempoEstimator estimator = new TempoEstimator(44100.0f, 1, true, 60.0, 200.0, 3);
        feedInChunks(estimator, 90.0, 12.0, new int[]{4097, 8191, 3, 16381}, 0.0, 3);
        double detected = estimator.lockedBpm();
        if (Math.abs(detected - 90.0) > 5.0) {
            throw new AssertionError("24-bit samples broke the estimate: " + detected);
        }
        System.out.printf("OK  24-bit samples (3-byte, odd chunks) -> %.1f BPM%n", detected);
    }

    /** 奇数长度的分片：不能让一个字节被静默丢掉，否则之后采样全部错位。 */
    private static void checkOddLengthChunks() {
        TempoEstimator odd = new TempoEstimator(44100.0f, 1);
        feedInChunks(odd, 90.0, 12.0, new int[]{4097, 8191, 3, 16381});
        double oddBpm = odd.lockedBpm();
        if (oddBpm <= 0.0) {
            throw new AssertionError("odd-length chunks: no tempo lock");
        }
        if (Math.abs(oddBpm - 90.0) > 5.0) {
            throw new AssertionError("odd-length chunks broke the estimate: " + oddBpm);
        }
        System.out.printf("OK  odd-length chunks -> %.1f BPM%n", oddBpm);
    }

    private static void checkOffset() {
        TempoEstimator estimator = new TempoEstimator(44100.0f, 1);
        feed(estimator, 120.0, 8.0);
        double offset = estimator.secondsUntilNextBeat();
        double beat = 60.0 / 120.0;
        if (offset < 0.0 || offset > beat + 1e-6) {
            throw new AssertionError("offset " + offset + " outside one beat " + beat);
        }
        System.out.printf("OK  phase offset %.3fs (beat = %.3fs)%n", offset, beat);
    }

    /** 锁 128 之后把音源换成 160 BPM，验证「广播换节拍」能跟上，且不会自己乱变。 */
    private static void checkLiveTempo() {
        TempoEstimator estimator = new TempoEstimator(44100.0f, 1, true);
        feed(estimator, 128.0, 8.0);
        double first = estimator.lockedBpm();
        if (Math.abs(first - 128.0) > 5.0) {
            throw new AssertionError("tracking mode broke the initial lock: " + first);
        }

        feed(estimator, 160.0, 12.0);
        double after = estimator.lockedBpm();
        if (Math.abs(after - 160.0) > 6.0) {
            throw new AssertionError("tempo change not tracked: stuck at " + after + ", expected ~160");
        }
        System.out.printf("OK  live tempo 128 -> %.1f BPM after source changed to 160 BPM%n", after);

        // 再来一段更慢的，确认不是只会在两个值之间跳。
        feed(estimator, 96.0, 12.0);
        double slow = estimator.lockedBpm();
        if (Math.abs(slow - 96.0) > 6.0) {
            throw new AssertionError("second tempo change not tracked: " + slow);
        }
        System.out.printf("OK  live tempo -> %.1f BPM after source changed to 96 BPM%n", slow);
    }

    /** 超出 [min,max] 的「爆点」不许改掉已锁定的节拍，但区间内的真实变速仍然要跟。 */
    private static void checkOutOfRangeIgnored() {
        TempoEstimator estimator = new TempoEstimator(44100.0f, 1, true, 60.0, 150.0);
        feed(estimator, 128.0, 8.0);
        double base = estimator.lockedBpm();
        if (Math.abs(base - 128.0) > 5.0) {
            throw new AssertionError("initial lock failed: " + base);
        }

        // 瞬时 175 BPM：已经超过 max_bpm=150，持续 2 秒足够走完换速判定。
        feed(estimator, 175.0, 2.0);
        double afterSpike = estimator.lockedBpm();
        if (Math.abs(afterSpike - base) > 3.0) {
            throw new AssertionError("out-of-range spike polluted the tempo: " + base + " -> " + afterSpike);
        }
        System.out.printf("OK  175 BPM spike ignored, still %.1f BPM%n", afterSpike);

        // 真正的慢歌照样能跟上。
        feed(estimator, 96.0, 12.0);
        double slower = estimator.lockedBpm();
        if (Math.abs(slower - 96.0) > 6.0) {
            throw new AssertionError("in-range tempo change lost: " + slower);
        }
        System.out.printf("OK  in-range change still tracked -> %.1f BPM%n", slower);
    }

    /** min/max 写反或越界时，统一退回默认区间；合法区间不许被改。 */
    private static void checkRangeNormalisation() {
        double[] inverted = TempoEstimator.normaliseRange(150.0, 90.0);
        if (inverted[0] != TempoEstimator.DEFAULT_MIN_BPM || inverted[1] != TempoEstimator.DEFAULT_MAX_BPM) {
            throw new AssertionError("inverted range should fall back to default: " + inverted[0] + "-" + inverted[1]);
        }
        double[] extreme = TempoEstimator.normaliseRange(10.0, 900.0);
        if (extreme[0] != TempoEstimator.DEFAULT_MIN_BPM || extreme[1] != TempoEstimator.DEFAULT_MAX_BPM) {
            throw new AssertionError("out-of-bounds range should fall back to default: " + extreme[0] + "-" + extreme[1]);
        }
        double[] ok = TempoEstimator.normaliseRange(60.0, 200.0);
        if (Math.abs(ok[0] - 60.0) > 1e-9 || Math.abs(ok[1] - 200.0) > 1e-9) {
            throw new AssertionError("valid range changed: " + ok[0] + "-" + ok[1]);
        }
        // 两端都在 30-400 里、顺序也对的组合是合法的（配置允许 min=150、max=300），不许被改动。
        double[] partial = TempoEstimator.normaliseRange(150.0, 300.0);
        if (Math.abs(partial[0] - 150.0) > 1e-9 || Math.abs(partial[1] - 300.0) > 1e-9) {
            throw new AssertionError("valid narrow range changed: " + partial[0] + "-" + partial[1]);
        }
        System.out.printf("OK  range normalisation: 150/90 -> %.0f-%.0f, 10/900 -> %.0f-%.0f, 150/300 -> %.0f-%.0f%n",
                inverted[0], inverted[1], extreme[0], extreme[1], partial[0], partial[1]);
    }

    private static void feed(TempoEstimator estimator, double bpm, double seconds) {
        feed(estimator, bpm, seconds, 0.0);
    }

    private static void feed(TempoEstimator estimator, double bpm, double seconds, double noiseFraction) {
        feedInChunks(estimator, bpm, seconds, new int[]{4096}, noiseFraction, 2);
    }

    private static void feedInChunks(TempoEstimator estimator, double bpm, double seconds, int[] chunkSizes) {
        feedInChunks(estimator, bpm, seconds, chunkSizes, 0.0, 2);
    }

    private static void feedInChunks(TempoEstimator estimator, double bpm, double seconds, int[] chunkSizes,
                                     double noiseFraction, int bytesPerSample) {
        double beatSeconds = 60.0 / bpm;
        int sampleCount = (int) (seconds * SAMPLE_RATE);
        byte[] pcm = new byte[sampleCount * bytesPerSample];
        // 固定种子：同一档位的噪声序列每次都一样，失败能直接复现。
        java.util.Random random = new java.util.Random(Math.round(bpm * 1000.0));
        double noiseAmplitude = 9000.0 * noiseFraction;

        for (int i = 0; i < sampleCount; i++) {
            double time = (double) i / SAMPLE_RATE;
            double phase = time % beatSeconds;
            double value = phase < 0.035 ? 9000.0 : 0.0;
            if (noiseAmplitude > 0.0) {
                value += (random.nextDouble() * 2.0 - 1.0) * noiseAmplitude;
            }
            short sample = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, value));
            writeSample(pcm, i * bytesPerSample, bytesPerSample, sample);
        }

        // 用不规整的块大小喂，模拟声音引擎的读取节奏（奇数长度用来测尾字节残留）。
        int offset = 0;
        int chunkIndex = 0;
        while (offset < pcm.length) {
            int size = chunkSizes[chunkIndex % chunkSizes.length];
            chunkIndex++;
            int length = Math.min(size, pcm.length - offset);
            ByteBuffer buffer = ByteBuffer.allocate(length);
            buffer.put(pcm, offset, length);
            buffer.flip();
            estimator.accept(buffer);
            offset += length;
        }
    }

    /** 把 16bit 幅度值写成 N 字节 little-endian（24bit = 低两字节 + 符号扩展一字节）。 */
    private static void writeSample(byte[] pcm, int offset, int bytes, int value16) {
        int shifted = value16 << (8 * (bytes - 2));
        for (int b = 0; b < bytes; b++) {
            pcm[offset + b] = (byte) (shifted >> (8 * b));
        }
    }
}
