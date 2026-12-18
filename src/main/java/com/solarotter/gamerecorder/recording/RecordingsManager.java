package com.solarotter.gamerecorder.recording;

import com.solarotter.gamerecorder.encode.Ffmpeg;
import com.solarotter.gamerecorder.util.Util;
import net.minecraft.client.Minecraft;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

public final class RecordingsManager {

    private RecordingsManager() {
    }

    public static File recordingsDir() {
        return new File(Minecraft.getMinecraft().gameDir, "recordings");
    }

    public static List<RecordingEntry> list() {
        File dir = recordingsDir();
        List<RecordingEntry> entries = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files != null) {
            Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
            for (File file : files) {
                String name = file.getName().toLowerCase();
                if (file.isFile() && (name.endsWith(".mp4") || name.endsWith(".mcpr"))) {
                    entries.add(new RecordingEntry(file));
                }
            }
        }
        return entries;
    }

    public static boolean delete(RecordingEntry entry) {
        // Only files inside the recordings folder may be deleted.
        try {
            File canonical = entry.file.getCanonicalFile();
            if (!canonical.toPath().startsWith(recordingsDir().getCanonicalFile().toPath())) {
                return false;
            }
            return canonical.delete();
        } catch (IOException e) {
            return false;
        }
    }

    /** Copies the recording into recordings/exported/ (no re-encoding). */
    public static File export(RecordingEntry entry) throws IOException {
        File exported = exportedDir();
        String name = entry.name;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        File target = Util.uniqueFile(exported, base, extension);
        Files.copy(entry.file.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
        if (name.toLowerCase().endsWith(".mcpr")) {
            for (String suffix : new String[]{".wav", ".offset"}) {
                File sidecar = new File(entry.file.getParentFile(), base + suffix);
                if (sidecar.isFile()) {
                    Files.copy(sidecar.toPath(), new File(exported, base + suffix).toPath(),
                            StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        return target;
    }

    public static File exportedDir() throws IOException {
        File exported = new File(recordingsDir(), "exported");
        if (!exported.exists() && !exported.mkdirs()) {
            throw new IOException("Could not create " + exported);
        }
        return exported;
    }

    private static String baseName(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** The WAV recorded next to a .mcpr (or a rendered mp4 with the same base). */
    public static File audioSidecar(RecordingEntry entry) {
        File wav = new File(entry.file.getParentFile(), baseName(entry.name) + ".wav");
        return wav.isFile() && wav.length() > 44L ? wav : null;
    }

    /** Seconds of audio to skip so it starts with the replay's first packet. */
    public static double audioOffsetSeconds(RecordingEntry entry) {
        File offset = new File(entry.file.getParentFile(), baseName(entry.name) + ".offset");
        if (!offset.isFile()) {
            return 0.0;
        }
        try {
            String text = new String(Files.readAllBytes(offset.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            return Long.parseLong(text) / 1000.0;
        } catch (Exception e) {
            return 0.0;
        }
    }

    /**
     * Muxes a rendered replay MP4 with its WAV sidecar into
     * recordings/exported/<name>_audio.mp4 (video stream is copied).
     */
    public static File muxAudio(RecordingEntry entry) throws IOException {
        if (!entry.name.toLowerCase().endsWith(".mp4")) {
            throw new IOException("Select the rendered .mp4 first");
        }
        File audio = audioSidecar(entry);
        if (audio == null) {
            throw new IOException("No matching .wav next to " + entry.name);
        }
        File output = Util.uniqueFile(exportedDir(), baseName(entry.name) + "_audio", ".mp4");
        int exit = Ffmpeg.muxAudio(entry.file, audio, output, audioOffsetSeconds(entry));
        if (exit != 0) {
            throw new IOException("ffmpeg mux failed (exit " + exit + ")");
        }
        return output;
    }
}
