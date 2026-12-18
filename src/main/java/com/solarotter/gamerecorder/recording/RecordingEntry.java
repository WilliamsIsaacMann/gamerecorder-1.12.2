package com.solarotter.gamerecorder.recording;

import java.io.File;

public final class RecordingEntry {

    public final File file;
    public final String name;
    public final long size;
    public final long modified;

    public RecordingEntry(File file) {
        this.file = file;
        this.name = file.getName();
        this.size = file.length();
        this.modified = file.lastModified();
    }
}
