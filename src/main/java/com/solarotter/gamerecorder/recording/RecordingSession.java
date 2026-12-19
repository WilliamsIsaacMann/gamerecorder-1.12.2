package com.solarotter.gamerecorder.recording;

import com.solarotter.gamerecorder.audio.AudioCapture;
import com.solarotter.gamerecorder.audio.EventAudioRecorder;
import com.solarotter.gamerecorder.capture.FrameCapture;
import com.solarotter.gamerecorder.capture.FramePool;
import com.solarotter.gamerecorder.capture.PooledFrame;
import com.solarotter.gamerecorder.config.RecorderConfig;
import com.solarotter.gamerecorder.encode.Ffmpeg;
import com.solarotter.gamerecorder.encode.VideoEncoder;
import com.solarotter.gamerecorder.util.Util;
import net.minecraft.client.Minecraft;

import java.io.File;
import java.io.IOException;

/**
 * One recording: captures frames on the render thread at a fixed 60 Hz
 * timeline, feeds the encoder on a worker thread, records audio separately,
 * and muxes everything into an MP4 when stopped.
 */
public final class RecordingSession {

    private final Minecraft minecraft;
    private final File tempDir;
    private final File videoTemp;
    private final File audioWav;
    private final File outputFile;
    private final int fps;
    private final long frameNanos;

    private final FrameCapture capture = new FrameCapture();
    private final FramePool pool;
    private final VideoEncoder encoder;
    private final AudioCapture audio;
    private final EventAudioRecorder eventAudio;
    private final String encoderName;

    private volatile boolean recording = true;

    private boolean captureInitialized;
    private volatile long firstFrameNanos;
    private long nextFrameNanos;
    private volatile long submittedFrames;
    private volatile long droppedFrames;

    private final Object tailLock = new Object();
    private PooledFrame tailFrame;

    /** Stop barrier: finish() waits for an in-progress captureFrame(). */
    private final Object lifecycle = new Object();
    private boolean stopped;
    private boolean inFlight;
    private int consecutiveCaptureFailures;
    private volatile boolean audioWasSilent;

    private RecordingSession(Minecraft minecraft, File tempDir, File videoTemp,
                             File audioWav, File outputFile, int fps,
                             FramePool pool, VideoEncoder encoder,
                             AudioCapture audio, EventAudioRecorder eventAudio,
                             String encoderName) {
        this.minecraft = minecraft;
        this.tempDir = tempDir;
        this.videoTemp = videoTemp;
        this.audioWav = audioWav;
        this.outputFile = outputFile;
        this.fps = fps;
        this.frameNanos = 1_000_000_000L / fps;
        this.pool = pool;
        this.encoder = encoder;
        this.audio = audio;
        this.eventAudio = eventAudio;
        this.encoderName = encoderName;
    }

    public static RecordingSession start(Minecraft minecraft) throws IOException {
        if (Ffmpeg.executable() == null) {
            throw new IOException("ffmpeg was not found. Install ffmpeg or set its path "
                    + "in config/gamerecorder.cfg");
        }
        int width = RecorderConfig.width;
        int height = RecorderConfig.height;
        int fps = RecorderConfig.fps;

        File base = RecordingsManager.recordingsDir();
        if (!base.exists() && !base.mkdirs()) {
            throw new IOException("Could not create " + base);
        }
        String stamp = Util.timestamp();
        File temp = new File(base, ".tmp-" + stamp);
        if (!temp.exists() && !temp.mkdirs()) {
            throw new IOException("Could not create " + temp);
        }
        File video = new File(temp, "video.mp4");
        File wav = new File(temp, "audio.wav");
        File output = Util.uniqueFile(base, "recording_" + stamp, ".mp4");

        String encoderName = Ffmpeg.pickVideoEncoder(width, height);
        AudioCapture audio = null;
        EventAudioRecorder eventAudio = null;
        if ("device".equalsIgnoreCase(RecorderConfig.audioSource)) {
            audio = AudioCapture.tryStart(wav, RecorderConfig.audioDevice);
        } else {
            eventAudio = EventAudioRecorder.start();
        }
        VideoEncoder encoder;
        try {
            encoder = new VideoEncoder(video, width, height, fps, encoderName,
                    RecorderConfig.videoBitrateKbps);
        } catch (IOException e) {
            Util.deleteRecursively(temp);
            if (audio != null) {
                audio.stop();
            }
            if (eventAudio != null) {
                eventAudio.stop();
            }
            throw e;
        }
        FramePool pool = new FramePool(6, width * height * 4);
        return new RecordingSession(minecraft, temp, video, wav, output, fps, pool,
                encoder, audio, eventAudio, encoderName);
    }

    /**
     * Called on the render thread once per rendered frame (RenderTickEvent.END).
     * Reads the framebuffer only when at least one 60 Hz slot is due.
     */
    public void captureFrame() {
        synchronized (lifecycle) {
            if (stopped || !recording) {
                return;
            }
            inFlight = true;
        }
        try {
            captureFrameInternal();
        } finally {
            synchronized (lifecycle) {
                inFlight = false;
                lifecycle.notifyAll();
            }
        }
    }

    /** Blocks the finalize thread until the render thread is out of captureFrame(). */
    private void awaitStopped() {
        synchronized (lifecycle) {
            stopped = true;
            long deadline = System.currentTimeMillis() + 5000L;
            while (inFlight && System.currentTimeMillis() < deadline) {
                try {
                    lifecycle.wait(200L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void captureFrameInternal() {
        if (!recording) {
            return;
        }
        if (encoder.failure() != null) {
            RecorderController.get().failSession(this, encoder.failure());
            return;
        }
        if (!captureInitialized) {
            try {
                capture.init();
                captureInitialized = true;
            } catch (Exception t) {
                RecorderController.get().failSession(this,
                        "OpenGL capture failed: " + t.getMessage());
                return;
            }
        }

        long now = System.nanoTime();
        if (firstFrameNanos == 0L) {
            firstFrameNanos = now;
            nextFrameNanos = now;
        }
        if (now < nextFrameNanos) {
            return;
        }
        int due = 0;
        while (now >= nextFrameNanos && due < 8) {
            due++;
            nextFrameNanos += frameNanos;
        }

        PooledFrame frame = pool.acquire();
        if (frame == null) {
            droppedFrames += due;
            return;
        }
        boolean captured;
        try {
            captured = capture.capture(minecraft, frame.buffer);
        } catch (Exception t) {
            captured = false;
        }
        if (!captured) {
            frame.release();
            droppedFrames += due;
            if (++consecutiveCaptureFailures > 30) {
                String detail = capture.lastError();
                RecorderController.get().failSession(this,
                        "OpenGL frame capture keeps failing"
                                + (detail == null || detail.isEmpty() ? ""
                                : " (" + Util.truncate(detail, 120) + ")"));
            }
            return;
        }
        consecutiveCaptureFailures = 0;
        frame.buffer.position(0);
        frame.buffer.limit(frame.buffer.capacity());

        synchronized (tailLock) {
            if (tailFrame != null) {
                tailFrame.release();
            }
            tailFrame = frame;
            tailFrame.retain();
        }

        if (!encoder.submit(frame, due)) {
            droppedFrames += due;
        } else {
            submittedFrames += due;
        }
    }

    /**
     * Stops capture, pads the timeline to the wall-clock duration, drains the
     * encoder and muxes the final MP4. Runs on the finalize thread.
     */
    public File finish() throws IOException {
        awaitStopped();
        recording = false;
        if (audio != null) {
            audio.stop();
            audioWasSilent = !audio.sawSound();
        }

        long now = System.nanoTime();
        long missing = 0L;
        if (firstFrameNanos > 0L) {
            long expected = (now - firstFrameNanos) / frameNanos;
            missing = expected - submittedFrames;
            // Never write more than 2 seconds of repeated frames to ffmpeg -
            // a long freeze must not turn into gigabytes on stdin.
            missing = Math.max(0L, Math.min(missing, 2L * fps));
        }
        synchronized (tailLock) {
            if (tailFrame != null && missing > 0L) {
                tailFrame.retain();
                if (encoder.submit(tailFrame, (int) missing)) {
                    submittedFrames += missing;
                }
            }
            if (tailFrame != null) {
                tailFrame.release();
                tailFrame = null;
            }
        }

        int exitCode = encoder.close();
        double duration = encoder.framesWritten() / (double) fps;
        if (exitCode != 0) {
            throw new IOException("The video encoder exited with code " + exitCode
                    + ". " + encoder.stderrTail());
        }

        double audioTrim = 0.0;
        if (eventAudio != null) {
            double trim = 0.0;
            if (firstFrameNanos > 0L && eventAudio.getStartNanos() > 0L) {
                trim = Math.max(0.0,
                        (firstFrameNanos - eventAudio.getStartNanos()) / 1_000_000_000.0);
            }
            eventAudio.synthesize(audioWav, duration, trim);
            audioWasSilent = !eventAudio.sawEvent();
        } else if (audio != null && audio.getStartNanos() > 0L && firstFrameNanos > 0L) {
            audioTrim = Math.max(0.0,
                    (firstFrameNanos - audio.getStartNanos()) / 1_000_000_000.0);
        }
        File audioFile = audioWav.isFile() && audioWav.length() > 44L ? audioWav : null;

        int muxExit = Ffmpeg.mux(videoTemp, audioFile, outputFile, duration, audioTrim);
        if (muxExit != 0) {
            throw new IOException("Muxing failed (ffmpeg exit " + muxExit + ")");
        }
        if (!outputFile.isFile() || outputFile.length() == 0L) {
            throw new IOException("The output file is empty");
        }
        if (!RecorderConfig.keepIntermediate) {
            Util.deleteRecursively(tempDir);
        }
        return outputFile;
    }

    /** Immediate cleanup for game shutdown - never used during normal play. */
    public void abort() {
        recording = false;
        encoder.abort();
        if (audio != null) {
            audio.stop();
        }
        if (eventAudio != null) {
            eventAudio.stop();
        }
    }

    public FrameCapture getCapture() {
        return capture;
    }

    public String getEncoderName() {
        return encoderName;
    }

    public String getAudioDescription() {
        if (eventAudio != null) {
            return "Audio: Minecraft sound events.";
        }
        if (audio != null) {
            return "Audio: " + audio.getDeviceName() + ".";
        }
        String message = AudioCapture.lastMessage();
        return message.isEmpty() ? "Audio: off." : message;
    }

    public long getDroppedFrames() {
        return droppedFrames;
    }

    /** True when the audio source delivered only silence for a while. */
    public boolean isAudioSilentFor(long millis) {
        if (eventAudio != null) {
            return eventAudio.isSilentFor(millis);
        }
        return audio != null && audio.isSilentFor(millis);
    }

    /** Human-readable reason shown when the audio source stays silent. */
    public String audioSilenceHint() {
        if (eventAudio != null) {
            return "no Minecraft sound events were captured (quiet scene?) - "
                    + "see logs/latest.log for the event counts.";
        }
        return "route Minecraft's output to the loopback device (BlackHole / Stereo Mix) "
                + "or pick another device in Settings.";
    }

    /** Valid after finish(): the WAV had no non-zero samples at all. */
    public boolean audioWasSilent() {
        return audioWasSilent;
    }
}
