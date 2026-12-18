package com.solarotter.gamerecorder.audio;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Records the audio that a loopback capture device receives. Java Sound cannot
 * isolate a single process; the user is expected to route Minecraft's output
 * into a loopback device (BlackHole / Soundflower on macOS, Stereo Mix on
 * Windows). Automatic selection only ever picks a loopback-looking device -
 * never a microphone.
 */
public final class AudioCapture {

    private static final String[] LOOPBACK_HINTS = {
            "blackhole", "soundflower", "stereo mix", "loopback", "virtual-audio",
            "vb-audio", "cable output", "voicemeeter", "voice meeter", "monitor"
    };

    private static volatile String lastMessage = "";

    private final TargetDataLine line;
    private final WavWriter wav;
    private final Thread thread;
    private final String deviceName;

    private volatile boolean running = true;
    private volatile long startNanos;
    private volatile boolean sawSound;
    private volatile long lastSoundNanos;

    private AudioCapture(TargetDataLine line, WavWriter wav, String deviceName) {
        this.line = line;
        this.wav = wav;
        this.deviceName = deviceName;
        this.thread = new Thread(this::runCapture, "GameRecorder-Audio");
        this.thread.setDaemon(true);
    }

    /** Returns null when audio is unavailable; see {@link #lastMessage()}. */
    public static AudioCapture tryStart(File wavFile, String setting) {
        lastMessage = "";
        try {
            List<Mixer.Info> mixers = captureMixers();
            if (mixers.isEmpty()) {
                lastMessage = "No audio capture device found - recording video only.";
                return null;
            }
            Mixer.Info chosen = null;
            if (setting == null || setting.trim().isEmpty() || "auto".equalsIgnoreCase(setting)) {
                for (Mixer.Info info : mixers) {
                    if (looksLikeLoopback(info.getName())) {
                        chosen = info;
                        break;
                    }
                }
                if (chosen == null) {
                    lastMessage = "No loopback audio device found - recording video only. "
                            + "Install BlackHole (macOS) or enable Stereo Mix (Windows), "
                            + "or pick a device in Settings.";
                    return null;
                }
            } else if ("none".equalsIgnoreCase(setting)) {
                lastMessage = "Audio disabled in settings - recording video only.";
                return null;
            } else {
                for (Mixer.Info info : mixers) {
                    if (info.getName().toLowerCase().contains(setting.toLowerCase())) {
                        chosen = info;
                        break;
                    }
                }
                if (chosen == null) {
                    lastMessage = "Audio device not found: " + setting + " - recording video only.";
                    return null;
                }
            }

            AudioFormat format = pickFormat(chosen);
            if (format == null) {
                lastMessage = "Audio device does not support 48k/44.1k 16-bit stereo - recording video only.";
                return null;
            }
            TargetDataLine line = AudioSystem.getTargetDataLine(format, chosen);
            int buffer = (int) (format.getFrameRate() * format.getFrameSize() / 5); // ~200ms
            line.open(format, Math.max(buffer, 4096));
            WavWriter wav = new WavWriter(wavFile, format);
            AudioCapture capture = new AudioCapture(line, wav, chosen.getName());
            capture.thread.start();
            return capture;
        } catch (Throwable t) {
            lastMessage = "Audio capture failed (" + t.getMessage() + ") - recording video only.";
            return null;
        }
    }

    private void runCapture() {
        byte[] buffer = new byte[8192];
        try {
            line.start();
            startNanos = System.nanoTime();
            while (running) {
                int read = line.read(buffer, 0, buffer.length);
                if (read > 0) {
                    wav.write(buffer, 0, read);
                    if (containsSound(buffer, read)) {
                        sawSound = true;
                        lastSoundNanos = System.nanoTime();
                    }
                }
            }
        } catch (Throwable ignored) {
            // Line closed or device lost - the WAV header stays consistent.
        } finally {
            try {
                line.stop();
            } catch (Throwable ignored) {
            }
            try {
                line.close();
            } catch (Throwable ignored) {
            }
            wav.close();
        }
    }

    public void stop() {
        running = false;
        try {
            line.stop();
        } catch (Throwable ignored) {
        }
        try {
            line.close();
        } catch (Throwable ignored) {
        }
        try {
            thread.join(3000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        wav.close();
    }

    public long getStartNanos() {
        return startNanos;
    }

    /** True when at least one non-zero sample has been captured. */
    public boolean sawSound() {
        return sawSound;
    }

    /** True when no non-zero sample arrived for {@code millis} milliseconds. */
    public boolean isSilentFor(long millis) {
        long threshold = millis * 1_000_000L;
        long now = System.nanoTime();
        if (sawSound) {
            return now - lastSoundNanos > threshold;
        }
        return startNanos > 0L && now - startNanos > threshold;
    }

    private static boolean containsSound(byte[] data, int length) {
        for (int i = 0; i + 1 < length; i += 2) {
            if (data[i] != 0 || data[i + 1] != 0) {
                return true;
            }
        }
        return false;
    }

    public String getDeviceName() {
        return deviceName;
    }

    public static String lastMessage() {
        return lastMessage;
    }

    /** Device names that can actually capture audio, for the settings GUI. */
    public static List<String> listCaptureDevices() {
        List<String> names = new ArrayList<>();
        for (Mixer.Info info : captureMixers()) {
            names.add(info.getName());
        }
        return names;
    }

    private static List<Mixer.Info> captureMixers() {
        List<Mixer.Info> result = new ArrayList<>();
        AudioFormat format = new AudioFormat(48000f, 16, 2, true, false);
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            try {
                Mixer mixer = AudioSystem.getMixer(info);
                if (mixer.isLineSupported(new DataLine.Info(TargetDataLine.class, format))
                        || mixer.isLineSupported(new DataLine.Info(TargetDataLine.class,
                        new AudioFormat(44100f, 16, 2, true, false)))) {
                    result.add(info);
                }
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    private static AudioFormat pickFormat(Mixer.Info info) {
        AudioFormat[] candidates = {
                new AudioFormat(48000f, 16, 2, true, false),
                new AudioFormat(44100f, 16, 2, true, false),
                new AudioFormat(48000f, 16, 1, true, false)
        };
        Mixer mixer = AudioSystem.getMixer(info);
        for (AudioFormat format : candidates) {
            if (mixer.isLineSupported(new DataLine.Info(TargetDataLine.class, format))) {
                return format;
            }
        }
        return null;
    }

    private static boolean looksLikeLoopback(String name) {
        String lower = name.toLowerCase();
        for (String hint : LOOPBACK_HINTS) {
            if (lower.contains(hint)) {
                return true;
            }
        }
        return false;
    }
}
