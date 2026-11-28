package com.ytbetafish.catjamnetmusic.mixin;

import com.github.tartaricacid.netmusic.client.audio.BigMegaphoneSound;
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
 * 大喇叭是持续的长连接广播，同样按方块坐标注册；BPM 靠音频流自己估。
 */
@Mixin(BigMegaphoneSound.class)
public abstract class BigMegaphoneSoundMixin {
    @Shadow
    @Final
    private BlockPos pos;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void catjamnetmusic$onConstruct(BlockPos pos, long sessionId, URL streamUrl, float volume, CallbackInfo ci) {
        JamManager.onSoundCreated((AbstractTickableSoundInstance) (Object) this, this.pos, SourceKind.BIG_MEGAPHONE);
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
