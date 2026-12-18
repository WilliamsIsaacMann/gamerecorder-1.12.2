package com.solarotter.gamerecorder.replay;

import com.solarotter.gamerecorder.audio.AudioCapture;
import com.solarotter.gamerecorder.config.RecorderConfig;
import com.solarotter.gamerecorder.recording.RecordingsManager;
import com.solarotter.gamerecorder.util.Util;
import io.netty.channel.Channel;
import net.minecraft.client.Minecraft;
import net.minecraft.network.NetworkManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Event-based recording: hooks the client's network pipeline and writes a
 * ReplayMod-compatible .mcpr packet log, plus a WAV audio sidecar (same base
 * name) so the rendered replay can be muxed with the real game audio.
 */
public final class ReplayRecorder {

    private static final String HANDLER_NAME = "gamerecorder_replay";

    private final NetworkManager manager;
    private final McprWriter writer;
    private final File file;
    private final AudioCapture audio;
    private final File audioFile;

    private ReplayRecorder(NetworkManager manager, McprWriter writer, File file,
                           AudioCapture audio, File audioFile) {
        this.manager = manager;
        this.writer = writer;
        this.file = file;
        this.audio = audio;
        this.audioFile = audioFile;
    }

    /**
     * @param manager the client NetworkManager - must be passed before the world
     *                is joined so the replay starts with the Join Game packet
     */
    public static ReplayRecorder start(Minecraft minecraft, NetworkManager manager,
                                       boolean withAudio) throws IOException {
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
        String base = "replay_" + Util.timestamp();
        File file = Util.uniqueFile(dir, base, ".mcpr");
        String name = file.getName();
        name = name.substring(0, name.length() - ".mcpr".length());
        File audioFile = new File(dir, name + ".wav");
        AudioCapture audio = withAudio
                ? AudioCapture.tryStart(audioFile, RecorderConfig.audioDevice) : null;

        boolean singleplayer = manager.isLocalChannel();
        String serverName;
        if (singleplayer) {
            serverName = Minecraft.getMinecraft().world != null
                    ? Minecraft.getMinecraft().world.getWorldInfo().getWorldName()
                    : "Singleplayer";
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
            if (audio != null) {
                audio.stop();
            }
            throw new IOException("Could not hook the network pipeline: " + t.getMessage(), t);
        }
        return new ReplayRecorder(manager, writer, file, audio, audioFile);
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
        long joinNanos = writer.getJoinNanos();
        long audioStart = audio != null ? audio.getStartNanos() : 0L;
        if (audio != null) {
            audio.stop();
        }
        boolean wasActive = writer.isActive();
        writer.close();
        if (!wasActive) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            //noinspection ResultOfMethodCallIgnored
            audioFile.delete();
            throw new IOException("No world join was captured - replay discarded");
        }
        if (audio != null && audioFile.isFile() && audioFile.length() > 44L
                && joinNanos > 0L && audioStart > 0L) {
            long offsetMs = Math.max(0L, (joinNanos - audioStart) / 1_000_000L);
            File offsetFile = new File(audioFile.getParentFile(),
                    audioFile.getName().replaceAll("\\.wav$", ".offset"));
            try (FileOutputStream out = new FileOutputStream(offsetFile)) {
                out.write(Long.toString(offsetMs).getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
        }
    }

    public File getFile() {
        return file;
    }

    public File getAudioFile() {
        return audioFile;
    }

    public boolean hasAudio() {
        return audio != null;
    }
}
