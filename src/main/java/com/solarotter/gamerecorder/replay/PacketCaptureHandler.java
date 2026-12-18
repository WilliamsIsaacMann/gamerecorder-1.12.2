package com.solarotter.gamerecorder.replay;

import com.solarotter.gamerecorder.config.RecorderConfig;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.SPacketChat;
import net.minecraft.network.play.server.SPacketJoinGame;
import net.minecraft.util.text.ChatType;

/**
 * Sits right before packet_handler and copies every clientbound packet into
 * the .mcpr writer, starting with the Join Game packet. The packet is always
 * forwarded to the real handler; failures here never break the connection.
 */
public final class PacketCaptureHandler extends ChannelInboundHandlerAdapter {

    private final McprWriter writer;
    private final String selfName;

    public PacketCaptureHandler(McprWriter writer, String selfName) {
        this.writer = writer;
        this.selfName = selfName == null ? "" : selfName;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        try {
            if (msg instanceof Packet) {
                Packet<?> packet = (Packet<?>) msg;
                if (packet instanceof SPacketJoinGame) {
                    writer.onJoin((SPacketJoinGame) packet);
                }
                if (writer.isActive() && keepInReplay(packet)) {
                    writer.append(McprWriter.serialize(packet));
                }
            }
        } catch (Throwable ignored) {
            // Recording must never disturb the network pipeline.
        }
        ctx.fireChannelRead(msg);
    }

    private boolean keepInReplay(Packet<?> packet) {
        if (!(packet instanceof SPacketChat)) {
            return true;
        }
        SPacketChat chat = (SPacketChat) packet;
        String mode = RecorderConfig.chatFilter;
        if (mode == null || mode.isEmpty() || "all".equalsIgnoreCase(mode)) {
            return true;
        }
        if ("none".equalsIgnoreCase(mode)) {
            return false;
        }
        boolean playerChat = chat.getType() == ChatType.CHAT;
        if ("player".equalsIgnoreCase(mode)) {
            return playerChat;
        }
        if ("mine".equalsIgnoreCase(mode)) {
            return playerChat && !selfName.isEmpty()
                    && chat.getChatComponent().getUnformattedText()
                    .startsWith("<" + selfName + ">");
        }
        return true;
    }
}
