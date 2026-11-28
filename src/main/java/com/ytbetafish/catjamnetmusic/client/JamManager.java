package com.ytbetafish.catjamnetmusic.client;

import com.shmove.cat_jam.cat_jam;
import com.ytbetafish.catjamnetmusic.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.core.BlockPos;

import javax.sound.sampled.AudioFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 把 NetMusic 的「正在播放的方块声音」翻译成 cat_jam 的「音乐源」。
 *
 * <p>生命周期：</p>
 * <ul>
 *   <li>NetMusic 每首歌都会新建一个 {@code NetMusicSound} / {@code BigMegaphoneSound}，
 *       mixin 在构造时把它连同方块坐标交给我们；</li>
 *   <li>它会向声音引擎要一条 {@code AudioStream}，mixin 顺手包一层 {@link TapAudioStream}，
 *       于是我们能听到和玩家完全一样的 PCM；</li>
 *   <li>第一次真的读到音频数据时，才 {@code cat_jam.addMusicSource(pos, disc)}——
 *       太早注册会让猫对着还没开始响的方块提前点头（NetMusic 会先缓冲约 4 秒）；</li>
 *   <li>声音实例 stop 了、或方块被拆了、或玩家退出世界，就注销。</li>
 * </ul>
 */
public final class JamManager {
    private static final Map<Long, Source> SOURCES = new ConcurrentHashMap<>();

    private JamManager() {
    }

    /** 由声音实例的构造函数调用。 */
    public static void onSoundCreated(AbstractTickableSoundInstance sound, BlockPos pos, SourceKind kind) {
        Source previous = SOURCES.get(pos.asLong());
        if (previous != null && previous.sound != sound) {
            cat_jam.removeMusicSource(previous.pos);
        }
        SOURCES.put(pos.asLong(), new Source(pos, sound, kind));
    }

    /** 由 getStream 的返回值调用：给这条音频流挂上节拍分析。 */
    public static AudioStream wrapStream(BlockPos pos, AudioStream stream) {
        Source source = SOURCES.get(pos.asLong());
        if (source == null) {
            return stream;
        }
        TempoEstimator estimator = source.estimator;
        if (estimator == null) {
            AudioFormat format = stream.getFormat();
            float sampleRate = format == null ? 44100.0f : format.getSampleRate();
            int channels = format == null ? 1 : format.getChannels();
            estimator = new TempoEstimator(sampleRate, channels);
            source.estimator = estimator;
        }
        return new TapAudioStream(stream, estimator);
    }

    /** 客户端每 tick 调一次。 */
    public static void tick() {
        if (Minecraft.getInstance().level == null) {
            clearAll();
            return;
        }
        Iterator<Map.Entry<Long, Source>> iterator = SOURCES.entrySet().iterator();
        while (iterator.hasNext()) {
            Source source = iterator.next().getValue();
            if (source.sound.isStopped() || !source.kind.isEnabled()) {
                cat_jam.removeMusicSource(source.pos);
                iterator.remove();
                continue;
            }
            source.update();
        }
    }

    private static void clearAll() {
        for (Source source : SOURCES.values()) {
            cat_jam.removeMusicSource(source.pos);
        }
        SOURCES.clear();
    }

    private static final class Source {
        private final BlockPos pos;
        private final AbstractTickableSoundInstance sound;
        private final SourceKind kind;
        private volatile TempoEstimator estimator;
        private boolean registered;
        private double registeredBpm;

        private Source(BlockPos pos, AbstractTickableSoundInstance sound, SourceKind kind) {
            this.pos = pos;
            this.sound = sound;
            this.kind = kind;
        }

        private void update() {
            TempoEstimator tempo = this.estimator;
            if (tempo == null || !tempo.hasAudio()) {
                return;
            }

            double detected = Config.autoBpm() ? tempo.lockedBpm() : 0.0;
            double bpm = detected > 0.0 ? detected : Config.fallbackBpm();

            if (!this.registered || Math.abs(bpm - this.registeredBpm) >= 1.0) {
                double offset = detected > 0.0 ? tempo.secondsUntilNextBeat() : 0.0;
                cat_jam.addMusicSource(this.pos, DiscFactory.create(this.kind.discId(), bpm, offset));
                this.registered = true;
                this.registeredBpm = bpm;
            }
        }
    }
}
