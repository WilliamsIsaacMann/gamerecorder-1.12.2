package com.solarotter.gamerecorder;

import com.solarotter.gamerecorder.config.RecorderConfig;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.SidedProxy;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

@Mod(modid = GameRecorder.MODID, name = GameRecorder.NAME, version = GameRecorder.VERSION,
        acceptedMinecraftVersions = "[1.12.2]", clientSideOnly = true)
public class GameRecorder {

    public static final String MODID = "gamerecorder";
    public static final String NAME = "Game Recorder";
    public static final String VERSION = "1.0.0";

    @SidedProxy(clientSide = "com.solarotter.gamerecorder.client.ClientProxy",
            serverSide = "com.solarotter.gamerecorder.CommonProxy")
    public static CommonProxy proxy;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        RecorderConfig.init(event.getSuggestedConfigurationFile());
        proxy.preInit(event);
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        proxy.init(event);
    }
}
