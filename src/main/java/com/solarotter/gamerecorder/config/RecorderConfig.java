package com.solarotter.gamerecorder.config;

import net.minecraftforge.common.config.Configuration;

import java.io.File;

/**
 * Thin static wrapper over Forge's Configuration file. Values are read from
 * multiple threads (render thread, encoder thread, GUI), hence volatile.
 */
public final class RecorderConfig {

    public static volatile int width = 1280;
    public static volatile int height = 720;
    public static volatile int fps = 60;
    public static volatile int videoBitrateKbps = 8000;
    public static volatile String encoder = "auto";
    public static volatile String recordMode = "events";
    public static volatile String audioDevice = "auto";
    public static volatile String audioSource = "events";
    public static volatile String chatFilter = "player";
    public static volatile String ffmpegPath = "ffmpeg";
    public static volatile boolean keepIntermediate = false;
    public static volatile boolean autoRecord = true;

    private static Configuration config;

    private RecorderConfig() {
    }

    public static void init(File file) {
        config = new Configuration(file);
        config.load();
        load();
        if (config.hasChanged()) {
            config.save();
        }
    }

    private static void load() {
        width = config.getInt("width", "video", 1280, 320, 3840,
                "Recording width in pixels");
        height = config.getInt("height", "video", 720, 240, 2160,
                "Recording height in pixels");
        fps = config.getInt("fps", "video", 60, 15, 120,
                "Recording frame rate (CFR)");
        videoBitrateKbps = config.getInt("bitrateKbps", "video", 8000, 1000, 50000,
                "Video bitrate in kbps (hardware encoders; libx264 uses CRF 23)");
        encoder = config.getString("encoder", "video", "auto",
                "auto, libx264, h264_videotoolbox, h264_nvenc or h264_qsv");
        recordMode = config.getString("recordMode", "video", "events",
                "events = ReplayMod-style .mcpr packet recording, screen = MP4 screen capture with audio, both = MP4 + replay at the same time");
        audioDevice = config.getString("audioDevice", "audio", "auto",
                "auto = first loopback device, none = no audio, or a device name substring");
        audioSource = config.getString("audioSource", "audio", "events",
                "events = rebuild the mix from Minecraft sound events, device = capture a loopback device");
        chatFilter = config.getString("chatFilter", "video", "player",
                "Chat shown in recordings: all, player, mine or none");
        ffmpegPath = config.getString("ffmpegPath", "advanced", "ffmpeg",
                "Path to the ffmpeg executable (absolute path recommended)");
        keepIntermediate = config.getBoolean("keepIntermediate", "advanced", false,
                "Keep the temporary video/audio files after export");
        autoRecord = config.getBoolean("autoRecord", "video", true,
                "In screen mode, start recording automatically when a world is joined");
    }

    /** Writes the current in-memory values back to disk. */
    public static synchronized void save() {
        if (config == null) {
            return;
        }
        config.get("video", "width", 1280).set(width);
        config.get("video", "height", 720).set(height);
        config.get("video", "fps", 60).set(fps);
        config.get("video", "bitrateKbps", 8000).set(videoBitrateKbps);
        config.get("video", "encoder", "auto").set(encoder);
        config.get("video", "recordMode", "events").set(recordMode);
        config.get("audio", "audioDevice", "auto").set(audioDevice);
        config.get("audio", "audioSource", "events").set(audioSource);
        config.get("video", "chatFilter", "player").set(chatFilter);
        config.get("advanced", "ffmpegPath", "ffmpeg").set(ffmpegPath);
        config.get("advanced", "keepIntermediate", false).set(keepIntermediate);
        config.get("video", "autoRecord", true).set(autoRecord);
        config.save();
    }

    public static String resolutionLabel() {
        return width + "x" + height + " @ " + fps + "fps";
    }
}
