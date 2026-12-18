package com.solarotter.gamerecorder.client;

import com.solarotter.gamerecorder.config.RecorderConfig;
import com.solarotter.gamerecorder.recording.RecorderController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.GuiNewChat;
import net.minecraft.util.text.ChatType;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TextComponentString;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Keeps chat out of recordings according to {@code chatFilter}:
 * all = record everything, player = only player chat (ChatType.CHAT),
 * mine = only the local player's own lines, none = no chat at all.
 * Hidden messages are reprinted when the recording ends, so nothing is lost.
 */
public final class ChatFilter {

    private static final List<ITextComponent> hidden =
            Collections.synchronizedList(new ArrayList<ITextComponent>());
    private static final int MAX_HIDDEN = 500;

    @SubscribeEvent
    public void onChatReceived(ClientChatReceivedEvent event) {
        if (!RecorderController.get().isScreenRecording()) {
            return;
        }
        String mode = RecorderConfig.chatFilter;
        if (mode == null || mode.isEmpty() || "all".equalsIgnoreCase(mode)) {
            return;
        }
        if (shouldRender(event, mode)) {
            return;
        }
        if (hidden.size() < MAX_HIDDEN) {
            hidden.add(event.getMessage());
        }
        event.setCanceled(true);
    }

    private static boolean shouldRender(ClientChatReceivedEvent event, String mode) {
        if ("none".equalsIgnoreCase(mode)) {
            return false;
        }
        boolean playerChat = event.getType() == ChatType.CHAT;
        if ("player".equalsIgnoreCase(mode)) {
            return playerChat;
        }
        if ("mine".equalsIgnoreCase(mode)) {
            if (!playerChat) {
                return false;
            }
            EntityPlayerSP player = Minecraft.getMinecraft().player;
            if (player == null) {
                return false;
            }
            String text = event.getMessage().getUnformattedText();
            return text.startsWith("<" + player.getName() + ">");
        }
        return true;
    }

    /** Reprints hidden chat - must run on the client thread. */
    public static void flush() {
        if (hidden.isEmpty()) {
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.ingameGUI != null) {
            GuiNewChat chat = minecraft.ingameGUI.getChatGUI();
            synchronized (hidden) {
                for (ITextComponent message : hidden) {
                    chat.printChatMessage(new TextComponentString("[delayed] ")
                            .appendSibling(message));
                }
                hidden.clear();
            }
        } else {
            hidden.clear();
        }
    }
}
