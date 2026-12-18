package com.solarotter.gamerecorder.encode;

import com.solarotter.gamerecorder.config.RecorderConfig;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Everything that talks to the external ffmpeg binary: discovery, encoder
 * probing and command construction. No shell is ever involved - arguments are
 * passed as a list so paths with spaces are safe.
 */
public final class Ffmpeg {

    public static final class Result {
        public final int exitCode;
        public final String output;

        Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    private static String executable;
    private static boolean executableResolved;
    private static Set<String> encoders;

    private Ffmpeg() {
    }

    /** Resolved ffmpeg path, or null when ffmpeg cannot be found. */
    public static synchronized String executable() {
        if (executableResolved) {
            return executable;
        }
        executableResolved = true;
        List<String> candidates = new ArrayList<>();
        String configured = RecorderConfig.ffmpegPath;
        if (configured != null && !configured.trim().isEmpty()) {
            candidates.add(configured.trim());
        }
        candidates.add("ffmpeg");
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("mac")) {
            candidates.add("/opt/homebrew/bin/ffmpeg");
            candidates.add("/usr/local/bin/ffmpeg");
            candidates.add("/usr/bin/ffmpeg");
        } else if (os.contains("win")) {
            candidates.add("ffmpeg.exe");
            candidates.add("C:\\ffmpeg\\bin\\ffmpeg.exe");
        } else {
            candidates.add("/usr/bin/ffmpeg");
            candidates.add("/usr/local/bin/ffmpeg");
        }
        for (String candidate : candidates) {
            if (works(candidate)) {
                executable = candidate;
                return executable;
            }
        }
        executable = null;
        return null;
    }

    private static boolean works(String candidate) {
        try {
            Process process = new ProcessBuilder(candidate, "-version")
                    .redirectErrorStream(true).start();
            drain(process.getInputStream());
            return process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean available() {
        return executable() != null;
    }

    public static synchronized Set<String> availableEncoders() {
        if (encoders != null) {
            return encoders;
        }
        Set<String> found = new HashSet<>();
        String exe = executable();
        if (exe != null) {
            Result result = run(Arrays.asList(exe, "-hide_banner", "-encoders"), 60);
            for (String name : new String[]{"libx264", "h264_videotoolbox", "h264_nvenc",
                    "h264_qsv", "aac"}) {
                if (result.output.contains(" " + name + " ")) {
                    found.add(name);
                }
            }
        }
        encoders = found;
        return found;
    }

    private static String cachedKey;
    private static String cachedEncoder;

    /**
     * Picks the fastest H.264 encoder that actually works on this machine by
     * encoding one test frame with each candidate. Falls back to libx264.
     */
    public static synchronized String pickVideoEncoder(int width, int height)
            throws IOException {
        String key = RecorderConfig.encoder + "|" + width + "x" + height;
        if (key.equals(cachedKey) && cachedEncoder != null) {
            return cachedEncoder;
        }
        String preferred = RecorderConfig.encoder;
        List<String> order = new ArrayList<>();
        if (preferred != null && !preferred.equalsIgnoreCase("auto")) {
            order.add(preferred);
            order.add("libx264");
        } else {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("mac")) {
                order.add("h264_videotoolbox");
            } else if (os.contains("win")) {
                order.add("h264_nvenc");
                order.add("h264_qsv");
            }
            order.add("libx264");
        }
        Set<String> available = availableEncoders();
        List<String> tried = new ArrayList<>();
        for (String encoder : order) {
            if (tried.contains(encoder)) {
                continue;
            }
            tried.add(encoder);
            if (!available.contains(encoder)) {
                continue;
            }
            if (probe(encoder, width, height)) {
                cachedKey = key;
                cachedEncoder = encoder;
                return encoder;
            }
        }
        throw new IOException("No working H.264 encoder found (tried " + tried + ")");
    }

    /** Encodes one black frame to /dev/null to prove the encoder + options work. */
    public static boolean probe(String encoder, int width, int height) {
        String exe = executable();
        if (exe == null) {
            return false;
        }
        int probeW = Math.max(64, width & ~1);
        int probeH = Math.max(64, height & ~1);
        List<String> command = new ArrayList<>();
        command.add(exe);
        command.addAll(Arrays.asList("-hide_banner", "-loglevel", "error",
                "-f", "lavfi", "-i", "color=c=black:s=" + probeW + "x" + probeH + ":r=60",
                "-frames:v", "1", "-c:v", encoder));
        command.addAll(encoderArgs(encoder, 2000));
        command.addAll(Arrays.asList("-f", "null", "-"));
        Result result = run(command, 60);
        return result.exitCode == 0;
    }

    public static List<String> encoderArgs(String encoder, int bitrateKbps) {
        List<String> args = new ArrayList<>();
        String bitrate = bitrateKbps + "k";
        switch (encoder) {
            case "h264_videotoolbox":
                args.addAll(Arrays.asList("-b:v", bitrate, "-allow_sw", "1",
                        "-realtime", "true", "-g", "120", "-pix_fmt", "yuv420p"));
                break;
            case "h264_nvenc":
                args.addAll(Arrays.asList("-preset", "p1", "-tune", "ull",
                        "-rc", "constqp", "-qp", "23", "-g", "120", "-pix_fmt", "yuv420p"));
                break;
            case "h264_qsv":
                args.addAll(Arrays.asList("-preset", "veryfast", "-global_quality", "23",
                        "-b:v", bitrate, "-g", "120", "-pix_fmt", "yuv420p"));
                break;
            default:
                args.addAll(Arrays.asList("-preset", "ultrafast", "-tune", "zerolatency",
                        "-crf", "23", "-g", "120", "-pix_fmt", "yuv420p"));
                break;
        }
        return args;
    }

    /**
     * Command for the live encoder: raw RGBA frames on stdin, bottom-up (vflip),
     * H.264 into a temporary MP4.
     */
    public static List<String> videoEncodeCommand(File output, int width, int height,
                                                  int fps, String encoder,
                                                  int bitrateKbps) throws IOException {
        String exe = executable();
        if (exe == null) {
            throw new IOException("ffmpeg was not found. Install ffmpeg or set its path in "
                    + "config/gamerecorder.cfg");
        }
        List<String> command = new ArrayList<>();
        command.add(exe);
        command.addAll(Arrays.asList("-y", "-hide_banner", "-loglevel", "warning",
                "-f", "rawvideo", "-pixel_format", "rgba",
                "-video_size", width + "x" + height,
                "-framerate", String.valueOf(fps),
                "-i", "pipe:0",
                "-an", "-vf", "vflip",
                "-c:v", encoder));
        command.addAll(encoderArgs(encoder, bitrateKbps));
        command.add(output.getAbsolutePath());
        return command;
    }

    /**
     * Muxes the encoded video with the recorded WAV into the final MP4.
     *
     * @param durationSeconds  exact video duration; audio is padded/trimmed to it
     * @param audioTrimSeconds silence at the start of the WAV to skip
     * @return ffmpeg exit code
     */
    public static int mux(File video, File audio, File output, double durationSeconds,
                          double audioTrimSeconds) {
        String exe = executable();
        if (exe == null) {
            return -1;
        }
        List<String> command = new ArrayList<>();
        command.add(exe);
        command.addAll(Arrays.asList("-y", "-hide_banner", "-loglevel", "error"));
        if (audio != null && audio.isFile() && audio.length() > 44L) {
            if (audioTrimSeconds > 0.03) {
                command.add("-ss");
                command.add(String.format(Locale.ROOT, "%.3f", audioTrimSeconds));
            }
            command.add("-i");
            command.add(audio.getAbsolutePath());
            command.add("-i");
            command.add(video.getAbsolutePath());
            command.addAll(Arrays.asList("-map", "0:a:0", "-map", "1:v:0",
                    "-c:v", "copy",
                    "-c:a", "aac", "-b:a", "192k",
                    "-af", "aresample=async=1,apad",
                    "-t", String.format(Locale.ROOT, "%.3f", Math.max(0.1, durationSeconds)),
                    "-movflags", "+faststart"));
        } else {
            command.add("-i");
            command.add(video.getAbsolutePath());
            command.addAll(Arrays.asList("-map", "0:v:0", "-c", "copy",
                    "-movflags", "+faststart"));
        }
        command.add(output.getAbsolutePath());
        return run(command, 900).exitCode;
    }

    /**
     * Muxes a rendered replay MP4 with the recorded WAV sidecar.
     * {@code apad + shortest} makes the audio exactly as long as the video.
     */
    public static int muxAudio(File video, File audio, File output,
                               double audioOffsetSeconds) {
        String exe = executable();
        if (exe == null) {
            return -1;
        }
        List<String> command = new ArrayList<>();
        command.add(exe);
        command.addAll(Arrays.asList("-y", "-hide_banner", "-loglevel", "error",
                "-i", video.getAbsolutePath()));
        if (audioOffsetSeconds > 0.03) {
            command.add("-ss");
            command.add(String.format(Locale.ROOT, "%.3f", audioOffsetSeconds));
        }
        command.add("-i");
        command.add(audio.getAbsolutePath());
        command.addAll(Arrays.asList("-map", "0:v:0", "-map", "1:a:0",
                "-c:v", "copy", "-c:a", "aac", "-b:a", "192k",
                "-af", "aresample=async=1,apad",
                "-shortest", "-movflags", "+faststart"));
        command.add(output.getAbsolutePath());
        return run(command, 900).exitCode;
    }

    /** Runs a short-lived ffmpeg command, capturing merged stdout/stderr. */
    public static Result run(List<String> command, int timeoutSeconds) {
        StringBuilder output = new StringBuilder();
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (output.length() < 32768) {
                        output.append(line).append('\n');
                    }
                }
            }
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return new Result(-2, output + "\n[timed out after " + timeoutSeconds + "s]");
            }
            return new Result(process.exitValue(), output.toString());
        } catch (Throwable t) {
            if (process != null) {
                process.destroyForcibly();
            }
            return new Result(-1, output + "\n" + t);
        }
    }

    private static void drain(java.io.InputStream stream) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                stream, StandardCharsets.UTF_8))) {
            while (reader.readLine() != null) {
                // discard
            }
        } catch (IOException ignored) {
        }
    }

    public static String prettyCommand(List<String> command) {
        StringBuilder builder = new StringBuilder();
        for (String part : command) {
            if (builder.length() > 0) {
                builder.append(' ');
            }
            builder.append(part.contains(" ") ? '"' + part + '"' : part);
        }
        return builder.toString();
    }
}
