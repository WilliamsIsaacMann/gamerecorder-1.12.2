package com.solarotter.gamerecorder.audio;

import javax.sound.sampled.AudioFormat;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Streaming WAV (RIFF/PCM) writer. The header is re-patched about once per
 * second so a crashed recording is still playable.
 */
public final class WavWriter implements Closeable {

    private static final int HEADER_SIZE = 44;

    private final RandomAccessFile file;
    private final AudioFormat format;
    private final int channels;
    private final int sampleRate;
    private final int bitsPerSample;
    private final boolean bigEndian;

    private long dataLength;
    private long lastPatch;
    private boolean closed;

    public WavWriter(File target, AudioFormat format) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create " + parent);
        }
        this.file = new RandomAccessFile(target, "rw");
        this.format = format;
        this.channels = format.getChannels();
        this.sampleRate = (int) format.getSampleRate();
        this.bitsPerSample = format.getSampleSizeInBits();
        this.bigEndian = format.isBigEndian();
        this.file.setLength(0);
        this.file.seek(0);
        writeHeader(0);
        this.file.seek(HEADER_SIZE);
    }

    public synchronized void write(byte[] data, int offset, int length) throws IOException {
        if (closed || length <= 0) {
            return;
        }
        if (bigEndian && bitsPerSample == 16) {
            // WAV PCM is little-endian; swap 16-bit samples if needed.
            for (int i = offset; i + 1 < offset + length; i += 2) {
                byte b = data[i];
                data[i] = data[i + 1];
                data[i + 1] = b;
            }
        }
        file.write(data, offset, length);
        dataLength += length;
        long now = System.currentTimeMillis();
        if (now - lastPatch > 1000L) {
            patchHeader();
            lastPatch = now;
        }
    }

    public synchronized long dataLength() {
        return dataLength;
    }

    private void patchHeader() throws IOException {
        long position = file.getFilePointer();
        file.seek(0);
        writeHeader(dataLength);
        file.seek(Math.max(position, HEADER_SIZE + dataLength));
    }

    private void writeHeader(long payloadLength) throws IOException {
        long dataSize = Math.min(payloadLength, 0xFFFFFFFFL);
        long riffSize = Math.min(36L + payloadLength, 0xFFFFFFFFL);
        int blockAlign = channels * bitsPerSample / 8;
        long byteRate = (long) sampleRate * blockAlign;

        writeAscii("RIFF");
        writeIntLE(riffSize);
        writeAscii("WAVE");
        writeAscii("fmt ");
        writeIntLE(16);
        writeShortLE(1); // PCM
        writeShortLE(channels);
        writeIntLE(sampleRate);
        writeIntLE(byteRate);
        writeShortLE(blockAlign);
        writeShortLE(bitsPerSample);
        writeAscii("data");
        writeIntLE(dataSize);
    }

    private void writeAscii(String text) throws IOException {
        for (int i = 0; i < text.length(); i++) {
            file.write(text.charAt(i));
        }
    }

    private void writeIntLE(long value) throws IOException {
        file.write((int) (value & 0xFF));
        file.write((int) ((value >> 8) & 0xFF));
        file.write((int) ((value >> 16) & 0xFF));
        file.write((int) ((value >> 24) & 0xFF));
    }

    private void writeShortLE(int value) throws IOException {
        file.write(value & 0xFF);
        file.write((value >> 8) & 0xFF);
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            patchHeader();
        } catch (IOException ignored) {
            // Best effort - the periodic patch already wrote a usable header.
        }
        try {
            file.close();
        } catch (IOException ignored) {
            // Nothing useful to do.
        }
    }

    public AudioFormat getFormat() {
        return format;
    }
}
