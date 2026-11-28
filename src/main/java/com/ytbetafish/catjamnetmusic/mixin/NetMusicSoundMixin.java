package com.ytbetafish.catjamnetmusic.mixin;

import com.github.tartaricacid.netmusic.api.lyric.LyricRecord;
import com.github.tartaricacid.netmusic.client.audio.NetMusicSound;
import com.ytbetafish.catjamnetmusic.client.JamManager;
import com.ytbetafish.catjamnetmusic.client.SourceKind;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.net.URL;
import java.util.concurrent.CompletableFuture;

/**
 * 音乐机（方块）播放的每一首歌都是一个 {@code NetMusicSound}。
 * 这里拿到它的方块坐标，并把它的音频流借来算 BPM。
 */
@Mixin(NetMusicSound.class)
public abstract class NetMusicSoundMixin {
    @Shadow
    @Final
    private BlockPos pos;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void catjamnetmusic$onConstruct(BlockPos pos, URL songUrl, int timeSecond, LyricRecord lyric, CallbackInfo ci) {
        JamManager.onSoundCreated((AbstractTickableSoundInstance) (Object) this, this.pos, SourceKind.MUSIC_PLAYER);
    }

    @Inject(method = "getStream", at = @At("RETURN"), cancellable = true)
    private void catjamnetmusic$onGetStream(SoundBufferLibrary buffers, Sound sound, boolean looping,
                                            CallbackInfoReturnable<CompletableFuture<AudioStream>> cir) {
        CompletableFuture<AudioStream> original = cir.getReturnValue();
        if (original == null) {
            return;
        }
        cir.setReturnValue(original.thenApply(stream -> JamManager.wrapStream(this.pos, stream)));
    }
}
