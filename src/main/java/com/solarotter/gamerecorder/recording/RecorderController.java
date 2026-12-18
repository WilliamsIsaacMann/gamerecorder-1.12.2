package com.solarotter.gamerecorder.recording;

import com.solarotter.gamerecorder.capture.FrameCapture;
import com.solarotter.gamerecorder.client.ChatFilter;
import com.solarotter.gamerecorder.config.RecorderConfig;
import com.solarotter.gamerecorder.replay.ReplayRecorder;
import com.solarotter.gamerecorder.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.network.NetworkManager;
import net.minecraft.util.text.TextComponentString;

import java.io.File;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Single entry point for starting/stopping a recording. Start and stop run on
 * background threads; the render thread only ever calls {@link #onRenderFrame()}.
 */
public final class RecorderController {

    public enum State {
        IDLE, STARTING, RECORDING, FINALIZING
    }

    private static final RecorderController INSTANCE = new RecorderController();

    private volatile State state = State.IDLE;
    private volatile RecordingSession session;
    private volatile ReplayRecorder replayRecorder;
    private volatile long recordingStartNanos;
    private volatile long recordingStopNanos;
    private volatile String lastStatus = "";
    private volatile boolean audioWarningShown;
    private volatile boolean autoRecordArmed;

    private final Queue<FrameCapture> glCleanup = new ConcurrentLinkedQueue<>();

    private RecorderController() {
    }

    public static RecorderController get() {
        return INSTANCE;
    }

    public State getState() {
        return state;
    }

    public boolean isRecording() {
        return state == State.RECORDING;
    }

    public boolean isBusy() {
        return state != State.IDLE;
    }

    /** True while the screen-capture (MP4 + audio) recorder owns the session. */
    public boolean isScreenRecording() {
        return state != State.IDLE && session != null;
    }

    public String statusLine() {
        switch (state) {
            case STARTING:
                return "Starting...";
            case RECORDING:
                return "REC " + Util.formatDuration(elapsedMillis());
            case FINALIZING:
                return "Saving... (" + Util.formatDuration(elapsedMillis()) + ")";
            default:
                return lastStatus.isEmpty() ? "Idle" : lastStatus;
        }
    }

    public String hudText() {
        if (state == State.RECORDING) {
            return "REC " + Util.formatDuration(elapsedMillis());
        }
        if (state == State.FINALIZING) {
            return "SAVING";
        }
        return null;
    }

    public long elapsedMillis() {
        long start = recordingStartNanos;
        if (start == 0L) {
            return 0L;
        }
        long end = state == State.RECORDING ? System.nanoTime()
                : (recordingStopNanos > 0L ? recordingStopNanos : System.nanoTime());
        return (end - start) / 1_000_000L;
    }

    public void toggle() {
        if (state == State.RECORDING) {
            stop();
        } else if (state == State.IDLE) {
            start();
        }
    }

    public void start() {
        if (state == State.FINALIZING || session != null) {
            return;
        }
        if ("events".equalsIgnoreCase(RecorderConfig.recordMode)) {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (minecraft.getConnection() == null || minecraft.world == null) {
                message("Event recording starts automatically when you connect to a world.");
            } else {
                message("Event recording can only start before joining a world - "
                        + "reconnect, or press Stop to save the running capture.");
            }
            return;
        }
        autoRecordArmed = false;
        beginScreenRecording();
    }

    private void beginScreenRecording() {
        state = State.STARTING;
        audioWarningShown = false;
        final Minecraft minecraft = Minecraft.getMinecraft();
        Thread thread = new Thread(() -> {
            try {
                RecordingSession started = RecordingSession.start(minecraft);
                if (state != State.STARTING) {
                    // Stop was pressed while the encoder was starting - finalize
                    // instead of resurrecting the session.
                    try {
                        started.finish();
                    } catch (Throwable t) {
                        t.printStackTrace();
                    }
                    return;
                }
                session = started;
                recordingStartNanos = System.nanoTime();
                recordingStopNanos = 0L;
                state = State.RECORDING;
                message("Recording at " + RecorderConfig.resolutionLabel()
                        + " (" + started.getEncoderName() + "). "
                        + started.getAudioDescription());
            } catch (Throwable t) {
                session = null;
                state = replayRecorder != null ? State.RECORDING : State.IDLE;
                lastStatus = "Could not start: " + t.getMessage();
                message("Could not start recording: " + t.getMessage());
                t.printStackTrace();
                minecraft.addScheduledTask(ChatFilter::flush);
            }
        }, "GameRecorder-Starter");
        thread.setDaemon(true);
        thread.start();
    }

    /** Starts the packet capture on connect, before the world join packets arrive. */
    public void onConnected(NetworkManager manager) {
        autoRecordArmed = RecorderConfig.autoRecord;
        String mode = RecorderConfig.recordMode;
        if (!"events".equalsIgnoreCase(mode) && !"both".equalsIgnoreCase(mode)) {
            return;
        }
        if (replayRecorder != null || state == State.FINALIZING) {
            return;
        }
        startEventRecording(manager, !"both".equalsIgnoreCase(mode));
    }

    private void startEventRecording(NetworkManager manager, boolean withAudio) {
        state = State.STARTING;
        Minecraft minecraft = Minecraft.getMinecraft();
        try {
            ReplayRecorder recorder = ReplayRecorder.start(minecraft, manager, withAudio);
            replayRecorder = recorder;
            recordingStartNanos = System.nanoTime();
            recordingStopNanos = 0L;
            state = State.RECORDING;
            message("Recording in-game events to " + recorder.getFile().getName()
                    + (withAudio && recorder.hasAudio() ? " (+ audio sidecar)" : "")
                    + ". Play/render it with ReplayMod.");
        } catch (Throwable t) {
            replayRecorder = null;
            state = session != null ? State.RECORDING : State.IDLE;
            lastStatus = "Could not start: " + t.getMessage();
            message("Could not start event recording: " + t.getMessage());
            t.printStackTrace();
        }
    }

    public void stop() {
        final ReplayRecorder replay = replayRecorder;
        final RecordingSession current = session;
        if ((replay == null && current == null) || state == State.FINALIZING) {
            return;
        }
        recordingStopNanos = System.nanoTime();
        state = State.FINALIZING;
        Thread thread = new Thread(() -> {
            try {
                if (replay != null) {
                    try {
                        replay.stop();
                        String audio = replay.getAudioFile().isFile()
                                ? " (+ audio: " + replay.getAudioFile().getName() + ")" : "";
                        lastStatus = "Saved " + replay.getFile().getName();
                        message("Replay saved: " + replay.getFile().getName() + audio
                                + " (" + Util.formatBytes(replay.getFile().length()) + ")");
                    } catch (Throwable t) {
                        lastStatus = "Replay failed: " + t.getMessage();
                        message("Replay failed: " + t.getMessage());
                        t.printStackTrace();
                    }
                }
                if (current != null) {
                    try {
                        File result = current.finish();
                        lastStatus = "Saved " + result.getName();
                        message("Recording saved: " + result.getName()
                                + " (" + Util.formatBytes(result.length()) + ")");
                        if (current.audioWasSilent()) {
                            message("Warning: the audio track is silent. Route Minecraft's "
                                    + "output to BlackHole/Stereo Mix (see README).");
                        }
                    } catch (Throwable t) {
                        lastStatus = "Failed: " + t.getMessage();
                        message("Recording failed: " + t.getMessage());
                        t.printStackTrace();
                    } finally {
                        glCleanup.add(current.getCapture());
                    }
                }
            } finally {
                replayRecorder = null;
                session = null;
                state = State.IDLE;
                Minecraft.getMinecraft().addScheduledTask(ChatFilter::flush);
            }
        }, "GameRecorder-Finalize");
        thread.setDaemon(true);
        thread.start();
    }

    /** Called by a session when its encoder died mid-recording. */
    public void failSession(RecordingSession failed, String reason) {
        if (session != failed || state != State.RECORDING) {
            return;
        }
        message("Recording stopped: " + reason);
        stop();
    }

    /** Called every rendered frame; also releases GL objects on the right thread. */
    public void onRenderFrame() {
        String mode = RecorderConfig.recordMode;
        if (autoRecordArmed && session == null
                && ("screen".equalsIgnoreCase(mode) || "both".equalsIgnoreCase(mode))) {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (minecraft.player != null && minecraft.world != null
                    && minecraft.currentScreen == null) {
                autoRecordArmed = false;
                beginScreenRecording();
            }
        }
        FrameCapture cleanup;
        while ((cleanup = glCleanup.poll()) != null) {
            try {
                cleanup.destroy();
            } catch (Throwable ignored) {
            }
        }
        RecordingSession current = session;
        if (current != null && state == State.RECORDING) {
            current.captureFrame();
            if (!audioWarningShown && current.isAudioSilentFor(10000L)) {
                audioWarningShown = true;
                message("Audio is silent - route Minecraft's output to the loopback "
                        + "device (BlackHole / Stereo Mix) or pick another device in Settings.");
            }
        }
    }

    public void shutdown() {
        ReplayRecorder replay = replayRecorder;
        if (replay != null) {
            try {
                replay.stop();
            } catch (Throwable ignored) {
            }
            replayRecorder = null;
        }
        RecordingSession current = session;
        if (current != null) {
            current.abort();
        }
    }

    private void message(String text) {
        lastStatus = text;
        Minecraft minecraft = Minecraft.getMinecraft();
        minecraft.addScheduledTask(() -> {
            if (minecraft.player != null) {
                minecraft.player.sendMessage(new TextComponentString("[GameRecorder] " + text));
            }
        });
    }
}
