package com.solarotter.gamerecorder.encode;

import com.solarotter.gamerecorder.capture.PooledFrame;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.WritableByteChannel;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Owns the live ffmpeg encoder process. Frames are handed over through a
 * bounded queue; a dedicated writer thread feeds ffmpeg's stdin so the render
 * thread never blocks on the encoder. A packet may repeat the same frame N
 * times (CFR duplication) while holding the buffer until the last repeat has
 * been written.
 */
public final class VideoEncoder {

    private static final int QUEUE_CAPACITY = 120;

    private static final class Packet {
        final PooledFrame frame;
        final int repeats;

        Packet(PooledFrame frame, int repeats) {
            this.frame = frame;
            this.repeats = repeats;
        }
    }

    private final Process process;
    private final WritableByteChannel stdin;
    private final BlockingQueue<Packet> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final Thread writer;
    private final Thread stderrDrain;
    private final StringBuilder stderr = new StringBuilder();
    private final AtomicLong framesWritten = new AtomicLong();

    private volatile boolean closing;
    private volatile String failure;

    public VideoEncoder(File output, int width, int height, int fps, String encoder,
                        int bitrateKbps) throws IOException {
        List<String> command = Ffmpeg.videoEncodeCommand(output, width, height, fps,
                encoder, bitrateKbps);
        this.process = new ProcessBuilder(command).start();
        this.stdin = Channels.newChannel(new BufferedOutputStream(
                process.getOutputStream(), 1 << 20));

        this.writer = new Thread(this::writeLoop, "GameRecorder-Encoder");
        this.writer.setDaemon(true);
        this.writer.start();

        this.stderrDrain = new Thread(this::drainStderr, "GameRecorder-EncoderErr");
        this.stderrDrain.setDaemon(true);
        this.stderrDrain.start();
    }

    /**
     * Takes ownership of one reference to {@code frame}. On failure the
     * reference is released immediately.
     */
    public boolean submit(PooledFrame frame, int repeats) {
        if (repeats <= 0) {
            frame.release();
            return false;
        }
        if (closing || failure != null) {
            frame.release();
            return false;
        }
        if (!queue.offer(new Packet(frame, repeats))) {
            frame.release();
            return false;
        }
        return true;
    }

    private void writeLoop() {
        try {
            while (!closing || !queue.isEmpty()) {
                Packet packet = queue.poll(50L, TimeUnit.MILLISECONDS);
                if (packet == null) {
                    continue;
                }
                try {
                    ByteBuffer buffer = packet.frame.buffer;
                    for (int i = 0; i < packet.repeats; i++) {
                        buffer.rewind();
                        while (buffer.hasRemaining()) {
                            stdin.write(buffer);
                        }
                        framesWritten.incrementAndGet();
                    }
                } finally {
                    packet.frame.release();
                }
            }
        } catch (Throwable t) {
            failure = "Video encoder failed: " + t;
            Packet leftover;
            while ((leftover = queue.poll()) != null) {
                leftover.frame.release();
            }
        } finally {
            try {
                stdin.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void drainStderr() {
        try {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = process.getErrorStream().read(buffer)) > 0) {
                synchronized (stderr) {
                    if (stderr.length() < 16384) {
                        stderr.append(new String(buffer, 0, read, java.nio.charset.StandardCharsets.UTF_8));
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    public long framesWritten() {
        return framesWritten.get();
    }

    public String failure() {
        return failure;
    }

    public String stderrTail() {
        synchronized (stderr) {
            String text = stderr.toString();
            return text.length() > 4000 ? text.substring(text.length() - 4000) : text;
        }
    }

    /**
     * Stops accepting frames, drains the queue, closes stdin and waits for
     * ffmpeg. Returns the process exit code (or -1 when it had to be killed).
     */
    public int close() {
        closing = true;
        try {
            writer.join(60000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            if (!process.waitFor(30L, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(5L, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        try {
            return process.exitValue();
        } catch (IllegalThreadStateException e) {
            return -1;
        }
    }

    /** Kills the encoder immediately (used on game shutdown). */
    public void abort() {
        closing = true;
        process.destroyForcibly();
        Packet packet;
        while ((packet = queue.poll()) != null) {
            packet.frame.release();
        }
    }
}
