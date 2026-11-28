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
 */
public final class TempoCheck {
    public static void main(String[] args) {
        check(128.0);
        check(90.0);
        check(150.0);
        checkOffset();
        checkLiveTempo();
        checkOutOfRangeIgnored();
        System.out.println("ALL CHECKS PASSED");
    }

    private static void check(double bpm) {
        TempoEstimator estimator = new TempoEstimator(44100.0f, 1);
        feed(estimator, bpm, 10.0);
        double detected = estimator.lockedBpm();
        if (detected <= 0.0) {
            throw new AssertionError("no tempo lock for " + bpm + " BPM");
        }
        if (Math.abs(detected - bpm) > 4.0) {
            throw new AssertionError("expected ~" + bpm + " BPM, detected " + detected);
        }
        System.out.printf("OK  target %.0f BPM -> detected %.1f BPM (confidence %.2f)%n",
                bpm, detected, estimator.lockedConfidence());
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

    private static void feed(TempoEstimator estimator, double bpm, double seconds) {
        int sampleRate = 44100;
        double beatSeconds = 60.0 / bpm;
        int sampleCount = (int) (seconds * sampleRate);
        byte[] pcm = new byte[sampleCount * 2];

        for (int i = 0; i < sampleCount; i++) {
            double time = (double) i / sampleRate;
            double phase = time % beatSeconds;
            short value = phase < 0.035 ? (short) 9000 : 0;
            pcm[i * 2] = (byte) (value & 0xFF);
            pcm[i * 2 + 1] = (byte) ((value >> 8) & 0xFF);
        }

        // 用不规整的块大小喂，模拟声音引擎的读取节奏。
        for (int offset = 0; offset < pcm.length; offset += 4096) {
            int length = Math.min(4096, pcm.length - offset);
            ByteBuffer buffer = ByteBuffer.allocate(length);
            buffer.put(pcm, offset, length);
            buffer.flip();
            estimator.accept(buffer);
        }
    }
}
