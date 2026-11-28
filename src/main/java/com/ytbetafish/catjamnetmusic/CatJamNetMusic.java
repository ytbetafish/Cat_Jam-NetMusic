package com.ytbetafish.catjamnetmusic;

import com.mojang.logging.LogUtils;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import org.slf4j.Logger;

/**
 * Cat Jam × Net Music.
 *
 * <p>纯客户端模组：把「网络音乐机」正在放的音乐登记成 cat_jam 的音乐源，
 * 于是附近的猫会跟着点头。服务端不需要装任何东西。</p>
 *
 * <p>配置放在 {@code config/catjam_netmusic-client.toml}，也可以在 Mod 列表里点「配置」
 * 直接调（这里注册了 NeoForge 的配置界面工厂）。</p>
 */
@Mod(CatJamNetMusic.MOD_ID)
public final class CatJamNetMusic {
    public static final String MOD_ID = "catjam_netmusic";
    public static final Logger LOGGER = LogUtils.getLogger();

    public CatJamNetMusic(IEventBus modBus, ModContainer container) {
        if (FMLEnvironment.dist == Dist.CLIENT) {
            container.registerConfig(ModConfig.Type.CLIENT, Config.SPEC);
            // Mod 列表 →「配置」按钮：NeoForge 会根据 ModConfigSpec 自动生成界面，
            // 用户不用去改 toml 也能调。
            container.registerExtensionPoint(IConfigScreenFactory.class,
                    (IConfigScreenFactory) (modContainer, parent) -> new ConfigurationScreen(modContainer, parent));
        }
        LOGGER.info("Cat Jam x Net Music loaded: cats will dance to whatever Net Music plays.");
    }
}
