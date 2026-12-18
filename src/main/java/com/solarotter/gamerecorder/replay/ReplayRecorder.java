package com.solarotter.gamerecorder.replay;

import com.solarotter.gamerecorder.recording.RecordingsManager;
import com.solarotter.gamerecorder.util.Util;
import io.netty.channel.Channel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.NetworkManager;

import java.io.File;
import java.io.IOException;

/**
 * Event-based recording: hooks the client's network pipeline and writes a
 * ReplayMod-compatible .mcpr packet log. Playback/rendering is done by
 * ReplayMod (or a future in-mod replay engine) - this class only records.
 */
public final class ReplayRecorder {

    private static final String HANDLER_NAME = "gamerecorder_replay";

    private final NetworkManager manager;
    private final McprWriter writer;
    private final File file;

    private ReplayRecorder(NetworkManager manager, McprWriter writer, File file) {
        this.manager = manager;
        this.writer = writer;
        this.file = file;
    }

    public static ReplayRecorder start(Minecraft minecraft) throws IOException {
        NetHandlerPlayClient connection = minecraft.getConnection();
        if (connection == null) {
            throw new IOException("Join a world before recording");
        }
        NetworkManager manager = connection.getNetworkManager();
        if (manager == null || manager.channel() == null || !manager.channel().isOpen()) {
            throw new IOException("No open connection");
        }
        if (manager.channel().pipeline().get(HANDLER_NAME) != null) {
            throw new IOException("Event recording is already active");
        }

        File dir = RecordingsManager.recordingsDir();
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Could not create " + dir);
        }
        File file = Util.uniqueFile(dir, "replay_" + Util.timestamp(), ".mcpr");

        boolean singleplayer = manager.isLocalChannel();
        String serverName;
        if (singleplayer) {
            serverName = minecraft.world != null
                    ? minecraft.world.getWorldInfo().getWorldName() : "Singleplayer";
        } else if (minecraft.getCurrentServerData() != null) {
            serverName = minecraft.getCurrentServerData().serverIP;
        } else {
            serverName = "Multiplayer";
        }
        String selfName = minecraft.player != null ? minecraft.player.getName() : "";

        McprWriter writer = new McprWriter(file, singleplayer, serverName);
        try {
            manager.channel().pipeline().addBefore("packet_handler", HANDLER_NAME,
                    new PacketCaptureHandler(writer, selfName));
        } catch (Throwable t) {
            writer.close();
            throw new IOException("Could not hook the network pipeline: " + t.getMessage(), t);
        }
        return new ReplayRecorder(manager, writer, file);
    }

    public void stop() throws IOException {
        try {
            Channel channel = manager.channel();
            if (channel != null && channel.pipeline().get(HANDLER_NAME) != null) {
                channel.pipeline().remove(HANDLER_NAME);
            }
        } catch (Throwable ignored) {
            // Channel already closed - the writer can still finalize.
        }
        boolean wasActive = writer.isActive();
        writer.close();
        if (!wasActive) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            throw new IOException("No world join was captured - replay discarded");
        }
    }

    public File getFile() {
        return file;
    }
}
