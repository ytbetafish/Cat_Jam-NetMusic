package com.ytbetafish.catjamnetmusic.client;

import com.ytbetafish.catjamnetmusic.CatJamNetMusic;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * 每客户端 tick 维护一次「哪些音乐源还在响」。
 * 注册/注销必须发生在客户端主线程，所以统一收在这里。
 */
@EventBusSubscriber(modid = CatJamNetMusic.MOD_ID, value = Dist.CLIENT)
public final class ClientEvents {
    private ClientEvents() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        SoundWatcher.tick();
    }
}
