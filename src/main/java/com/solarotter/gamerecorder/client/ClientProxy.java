package com.solarotter.gamerecorder.client;

import com.solarotter.gamerecorder.CommonProxy;
import com.solarotter.gamerecorder.recording.RecorderController;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;

public class ClientProxy extends CommonProxy {

    @Override
    public void preInit(FMLPreInitializationEvent event) {
        // Client-side pre-init is intentionally empty: the recorder is lazy
        // and only touches OpenGL / ffmpeg when the player starts recording.
    }

    @Override
    public void init(FMLInitializationEvent event) {
        // In 1.12.2 the FML event bus IS the Forge event bus, so one
        // registration covers RenderTickEvent, ClientTickEvent and overlays.
        MinecraftForge.EVENT_BUS.register(new ClientEvents());
        MinecraftForge.EVENT_BUS.register(new ChatFilter());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> RecorderController.get().shutdown(),
                "GameRecorder-Shutdown"));
    }
}
