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
