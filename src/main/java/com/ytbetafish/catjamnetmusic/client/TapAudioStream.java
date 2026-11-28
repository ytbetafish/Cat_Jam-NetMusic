package com.ytbetafish.catjamnetmusic.client;

import net.minecraft.client.sounds.AudioStream;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * 只做一件事：把 NetMusic 解码后的 PCM 抄一份给 {@link TempoEstimator}，原样把 buffer 交回去。
 * 不改变读取语义（包括「数据不够时返回 null」这个约定）。
 */
public final class TapAudioStream implements AudioStream {
    private final AudioStream delegate;
    private final TempoEstimator estimator;

    public TapAudioStream(AudioStream delegate, TempoEstimator estimator) {
        this.delegate = delegate;
        this.estimator = estimator;
    }

    @Override
    public AudioFormat getFormat() {
        return delegate.getFormat();
    }

    @Override
    public ByteBuffer read(int size) throws IOException {
        ByteBuffer buffer = delegate.read(size);
        if (buffer != null) {
            // 用 duplicate 读：不动真实播放用的 position/limit。
            estimator.accept(buffer.duplicate());
        }
        return buffer;
    }

    @Override
    public void close() throws IOException {
        delegate.close();
    }
}
