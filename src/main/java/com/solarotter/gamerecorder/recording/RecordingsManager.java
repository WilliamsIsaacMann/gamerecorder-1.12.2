package com.solarotter.gamerecorder.recording;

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
                if (file.isFile() && file.getName().toLowerCase().endsWith(".mp4")) {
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
        File exported = new File(recordingsDir(), "exported");
        if (!exported.exists() && !exported.mkdirs()) {
            throw new IOException("Could not create " + exported);
        }
        String base = entry.name.toLowerCase().endsWith(".mp4")
                ? entry.name.substring(0, entry.name.length() - 4) : entry.name;
        File target = Util.uniqueFile(exported, base, ".mp4");
        Files.copy(entry.file.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
        return target;
    }
}
