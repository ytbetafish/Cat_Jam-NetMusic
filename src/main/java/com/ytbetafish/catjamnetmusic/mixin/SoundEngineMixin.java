package com.ytbetafish.catjamnetmusic.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.ytbetafish.catjamnetmusic.client.SoundWatcher;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.CompletableFuture;

/**
 * 声音引擎级别的通用挂点（思路来自 Extreme Sound Muffler）：
 * 不关心是哪个类在放歌，只看它是不是网络音乐机的声音。
 *
 * <ul>
 *   <li>{@code play} 的 HEAD：登记这个声音实例和它的锚点（方块 / 实体）；</li>
 *   <li>{@code play} 里唯一一次 {@code SoundInstance#getStream}：把返回的流包一层，
 *       顺手抄 PCM 算 BPM。用 {@code @WrapOperation} 而不是 {@code @Redirect}，
 *       是为了跟别的同样动这里的声音模组共存。</li>
 * </ul>
 */
@Mixin(SoundEngine.class)
public abstract class SoundEngineMixin {
    /**
     * 注入目标签名，来源是 Minecraft 1.21.1 的官方映射（NeoForge 21.1.x）：
     * {@code net.minecraft.client.sounds.SoundEngine#play(SoundInstance)}。
     *
     * <p>Mixin 的 {@code method} 只能是字符串，映射一变编译期查不出来，所以统一放在常量里，
     * 改版本时只需要改这两处，并用 {@code gradlew build} 确认 mixin 应用成功。</p>
     */
    private static final String PLAY = "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)V";
    /**
     * 被包装的调用：{@code SoundInstance#getStream(SoundBufferLibrary, Sound, boolean)}，
     * 返回 {@code CompletableFuture<AudioStream>}。签名同样来自 1.21.1 官方映射。
     */
    private static final String GET_STREAM = "Lnet/minecraft/client/resources/sounds/SoundInstance;getStream("
            + "Lnet/minecraft/client/sounds/SoundBufferLibrary;"
            + "Lnet/minecraft/client/resources/sounds/Sound;Z)"
            + "Ljava/util/concurrent/CompletableFuture;";

    @Inject(method = PLAY, at = @At("HEAD"))
    private void catjamnetmusic$trackPlayingSound(SoundInstance sound, CallbackInfo ci) {
        SoundWatcher.onPlay(sound);
    }

    @WrapOperation(
            method = PLAY,
            at = @At(value = "INVOKE", target = GET_STREAM)
    )
    private CompletableFuture<AudioStream> catjamnetmusic$wrapStream(SoundInstance sound,
                                                                     SoundBufferLibrary buffers,
                                                                     Sound minecraftSound,
                                                                     boolean looping,
                                                                     Operation<CompletableFuture<AudioStream>> original) {
        CompletableFuture<AudioStream> future = original.call(sound, buffers, minecraftSound, looping);
        if (future == null) {
            return null;
        }
        return future.thenApply(stream -> SoundWatcher.wrap(sound, stream));
    }
}
