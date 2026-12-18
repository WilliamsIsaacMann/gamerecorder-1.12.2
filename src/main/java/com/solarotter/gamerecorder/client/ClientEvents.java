package com.solarotter.gamerecorder.client;

import com.solarotter.gamerecorder.gui.GuiRecorder;
import com.solarotter.gamerecorder.recording.RecorderController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.lwjgl.input.Keyboard;

public final class ClientEvents {

    private final KeyBinding openMenu;
    private final KeyBinding toggleRecording;

    public ClientEvents() {
        openMenu = new KeyBinding("key.gamerecorder.open", Keyboard.KEY_F9,
                "key.categories.gamerecorder");
        toggleRecording = new KeyBinding("key.gamerecorder.toggle", Keyboard.KEY_F10,
                "key.categories.gamerecorder");
        ClientRegistry.registerKeyBinding(openMenu);
        ClientRegistry.registerKeyBinding(toggleRecording);
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            // First-person only for screen recordings: reset a third-person
            // camera before the frame is rendered, so F5 never sneaks in.
            if (RecorderController.get().isScreenRecording()) {
                Minecraft.getMinecraft().gameSettings.thirdPersonView = 0;
            }
            return;
        }
        // END fires after the world, HUD and any open GuiScreen have rendered,
        // but before the framebuffer is blitted and swapped.
        RecorderController.get().onRenderFrame();
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        if (openMenu.isPressed() && minecraft.currentScreen == null) {
            minecraft.displayGuiScreen(new GuiRecorder());
        }
        if (toggleRecording.isPressed()) {
            RecorderController.get().toggle();
        }
    }

    @SubscribeEvent
    public void onConnect(net.minecraftforge.fml.common.network.FMLNetworkEvent.ClientConnectedToServerEvent event) {
        RecorderController.get().onConnected(event.getManager());
    }

    @SubscribeEvent
    public void onDisconnect(net.minecraftforge.fml.common.network.FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        // Leaving the world must finalize an active recording instead of
        // leaking the packet handler or an open replay file.
        RecorderController.get().stop();
    }

    @SubscribeEvent
    public void onOverlay(RenderGameOverlayEvent.Post event) {
        if (event.getType() != RenderGameOverlayEvent.ElementType.ALL) {
            return;
        }
        String text = RecorderController.get().hudText();
        if (text == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        int color = RecorderController.get().isRecording() ? 0xFF5555 : 0xFFFF55;
        minecraft.fontRenderer.drawStringWithShadow(text, 6, 6, color);
    }
}
