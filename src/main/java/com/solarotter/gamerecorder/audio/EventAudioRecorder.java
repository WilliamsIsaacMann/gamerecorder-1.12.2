package com.solarotter.gamerecorder.audio;

import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.ISound;
import net.minecraft.client.audio.Sound;
import net.minecraft.client.audio.SoundEventAccessor;
import net.minecraft.client.audio.SoundHandler;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.SoundCategory;
import net.minecraftforge.client.event.sound.PlaySoundEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import paulscode.sound.SoundBuffer;
import paulscode.sound.codecs.CodecJOrbis;

import javax.sound.sampled.AudioFormat;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Game-event audio source. While recording it only snapshots the sound events
 * Minecraft plays (sound, volume, pitch, position, category); when the
 * recording is saved it decodes the OGG assets and re-mixes the whole track
 * offline at 48 kHz stereo. No audio device or loopback routing is needed.
 *
 * This is an approximation of OpenAL's mix (no HRTF/reverb/doppler), but it is
 * entirely Minecraft audio - never microphone or other applications.
 */
public final class EventAudioRecorder {

    private static final Logger LOGGER = LogManager.getLogger("GameRecorder");
    private static final int SAMPLE_RATE = 48000;

    private static final class Event {
        final long timeNanos;
        final ResourceLocation sound;
        final float left;
        final float right;
        final float pitch;

        Event(long timeNanos, ResourceLocation sound, float left, float right, float pitch) {
            this.timeNanos = timeNanos;
            this.sound = sound;
            this.left = left;
            this.right = right;
            this.pitch = pitch;
        }
    }

    private static final class DecodedSound {
        final short[] samples;
        final int channels;
        final int frames;
        final float sampleRate;

        DecodedSound(short[] samples, int channels, float sampleRate) {
            this.samples = samples;
            this.channels = channels;
            this.frames = channels > 0 ? samples.length / channels : 0;
            this.sampleRate = sampleRate;
        }
    }

    private static final class Scheduled {
        final int startFrame;
        final int endFrame;
        final double step;
        final float left;
        final float right;
        final DecodedSound sound;

        Scheduled(int startFrame, int endFrame, double step, float left, float right,
                  DecodedSound sound) {
            this.startFrame = startFrame;
            this.endFrame = endFrame;
            this.step = step;
            this.left = left;
            this.right = right;
            this.sound = sound;
        }
    }

    private final List<Event> events = new ArrayList<>();
    private final AtomicLong received = new AtomicLong();
    private final long startNanos;
    private volatile boolean recording = true;
    private volatile boolean sawEvent;
    private volatile long lastEventNanos;
    private boolean registered;

    private EventAudioRecorder() {
        this.startNanos = System.nanoTime();
    }

    public static EventAudioRecorder start() {
        EventAudioRecorder recorder = new EventAudioRecorder();
        MinecraftForge.EVENT_BUS.register(recorder);
        recorder.registered = true;
        return recorder;
    }

    public long getStartNanos() {
        return startNanos;
    }

    public boolean sawEvent() {
        return sawEvent;
    }

    public boolean isSilentFor(long millis) {
        long last = sawEvent ? lastEventNanos : startNanos;
        return System.nanoTime() - last > millis * 1_000_000L;
    }

    @SubscribeEvent
    public void onPlaySound(PlaySoundEvent event) {
        if (!recording) {
            return;
        }
        received.incrementAndGet();
        try {
            snapshot(event.getSound());
        } catch (Throwable ignored) {
            // Audio recording must never disturb gameplay.
        }
    }

    private void snapshot(ISound sound) {
        if (sound == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        Sound entry = sound.getSound();
        if (entry == null) {
            // Most ISounds resolve their Sound lazily through the accessor.
            try {
                SoundEventAccessor accessor = sound.createAccessor(
                        minecraft.getSoundHandler());
                if (accessor != null) {
                    entry = accessor.cloneEntry();
                }
            } catch (Throwable ignored) {
            }
        }
        if (entry == null) {
            return;
        }
        ResourceLocation ogg = entry.getSoundAsOggLocation();
        if (ogg == null) {
            return;
        }
        float gain = sound.getVolume()
                * minecraft.gameSettings.getSoundLevel(sound.getCategory())
                * minecraft.gameSettings.getSoundLevel(SoundCategory.MASTER);
        if (gain <= 0.001f) {
            return;
        }
        float pan = 0.0f;
        if (sound.getAttenuationType() == ISound.AttenuationType.LINEAR
                && minecraft.player != null) {
            double dx = sound.getXPosF() - minecraft.player.posX;
            double dy = sound.getYPosF() - (minecraft.player.posY + 1.62);
            double dz = sound.getZPosF() - minecraft.player.posZ;
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            gain *= (float) Math.max(0.0, 1.0 - distance / 16.0);
            if (gain <= 0.001f) {
                return;
            }
            double yaw = Math.toRadians(minecraft.player.rotationYaw);
            double right = dx * Math.cos(yaw) + dz * Math.sin(yaw);
            pan = (float) Math.max(-1.0, Math.min(1.0, right / 8.0));
        }
        float left = gain * (float) Math.sqrt((1.0 - pan) / 2.0);
        float right = gain * (float) Math.sqrt((1.0 + pan) / 2.0);
        float pitch = Math.max(0.5f, Math.min(2.0f, sound.getPitch()));
        long now = System.nanoTime();
        synchronized (events) {
            events.add(new Event(now - startNanos, ogg, left, right, pitch));
        }
        sawEvent = true;
        lastEventNanos = now;
    }

    public void stop() {
        recording = false;
        if (registered) {
            MinecraftForge.EVENT_BUS.unregister(this);
            registered = false;
        }
    }

    /**
     * Decodes and mixes all captured events into a 48 kHz stereo WAV.
     *
     * @param durationSeconds exact length (the video duration)
     * @param trimSeconds     audio before the first video frame to skip
     */
    public void synthesize(File wavFile, double durationSeconds, double trimSeconds)
            throws IOException {
        stop();
        List<Event> snapshot;
        synchronized (events) {
            snapshot = new ArrayList<>(events);
            events.clear();
        }
        LOGGER.info("GameRecorder: event audio - {} sound events received, {} recorded",
                received.get(), snapshot.size());
        if (snapshot.isEmpty() || durationSeconds <= 0.05) {
            return;
        }
        snapshot.sort(Comparator.comparingLong(e -> e.timeNanos));

        int totalFrames = (int) Math.round(durationSeconds * SAMPLE_RATE);
        long trimNanos = (long) (trimSeconds * 1_000_000_000.0);
        Map<ResourceLocation, DecodedSound> decoded = new HashMap<>();
        Set<ResourceLocation> failed = new HashSet<>();
        List<Scheduled> scheduled = new ArrayList<>();
        for (Event event : snapshot) {
            DecodedSound sound = decoded.get(event.sound);
            if (sound == null && !failed.contains(event.sound)) {
                sound = decode(event.sound);
                if (sound == null) {
                    failed.add(event.sound);
                } else {
                    decoded.put(event.sound, sound);
                }
            }
            if (sound == null) {
                continue;
            }
            int startFrame = (int) Math.round(
                    (event.timeNanos - trimNanos) * SAMPLE_RATE / 1_000_000_000.0);
            double step = sound.sampleRate / (double) SAMPLE_RATE * event.pitch;
            int endFrame = startFrame + (int) Math.ceil(sound.frames / step);
            if (endFrame <= 0 || startFrame >= totalFrames) {
                continue;
            }
            scheduled.add(new Scheduled(startFrame, endFrame, step,
                    event.left, event.right, sound));
        }
        if (scheduled.isEmpty()) {
            LOGGER.warn("GameRecorder: event audio - no playable sounds after decoding");
            return;
        }
        LOGGER.info("GameRecorder: event audio - mixing {} sound instances into {}",
                scheduled.size(), wavFile.getName());

        AudioFormat format = new AudioFormat(SAMPLE_RATE, 16, 2, true, false);
        WavWriter writer = new WavWriter(wavFile, format);
        try {
            int blockFrames = SAMPLE_RATE;
            short[] block = new short[blockFrames * 2];
            byte[] bytes = new byte[blockFrames * 4];
            List<Scheduled> active = new ArrayList<>();
            int next = 0;
            for (int blockStart = 0; blockStart < totalFrames; blockStart += blockFrames) {
                int frames = Math.min(blockFrames, totalFrames - blockStart);
                int blockEnd = blockStart + frames;
                while (next < scheduled.size()
                        && scheduled.get(next).startFrame < blockEnd) {
                    active.add(scheduled.get(next));
                    next++;
                }
                for (int i = active.size() - 1; i >= 0; i--) {
                    if (active.get(i).endFrame <= blockStart) {
                        active.remove(i);
                    }
                }
                Arrays.fill(block, 0, frames * 2, (short) 0);
                for (Scheduled item : active) {
                    mix(item, block, blockStart, frames);
                }
                for (int f = 0; f < frames; f++) {
                    int left = block[f * 2];
                    int right = block[f * 2 + 1];
                    bytes[f * 4] = (byte) left;
                    bytes[f * 4 + 1] = (byte) (left >> 8);
                    bytes[f * 4 + 2] = (byte) right;
                    bytes[f * 4 + 3] = (byte) (right >> 8);
                }
                writer.write(bytes, 0, frames * 4);
            }
        } finally {
            writer.close();
        }
    }

    private static void mix(Scheduled item, short[] block, int blockStart, int frames) {
        int from = Math.max(blockStart, item.startFrame);
        int to = Math.min(blockStart + frames, item.endFrame);
        DecodedSound sound = item.sound;
        for (int f = from; f < to; f++) {
            double position = (f - item.startFrame) * item.step;
            int i0 = (int) position;
            if (i0 >= sound.frames) {
                break;
            }
            int i1 = Math.min(i0 + 1, sound.frames - 1);
            float fraction = (float) (position - i0);
            float left0;
            float right0;
            float left1;
            float right1;
            if (sound.channels == 1) {
                left0 = right0 = sound.samples[i0] / 32768.0f;
                left1 = right1 = sound.samples[i1] / 32768.0f;
            } else {
                left0 = sound.samples[i0 * sound.channels] / 32768.0f;
                right0 = sound.samples[i0 * sound.channels + 1] / 32768.0f;
                left1 = sound.samples[i1 * sound.channels] / 32768.0f;
                right1 = sound.samples[i1 * sound.channels + 1] / 32768.0f;
            }
            float left = (left0 + (left1 - left0) * fraction) * item.left;
            float right = (right0 + (right1 - right0) * fraction) * item.right;
            int offset = (f - blockStart) * 2;
            block[offset] = clamp(block[offset] + (int) (left * 32767.0f));
            block[offset + 1] = clamp(block[offset + 1] + (int) (right * 32767.0f));
        }
    }

    private static short clamp(int sample) {
        return (short) Math.max(-32768, Math.min(32767, sample));
    }

    private static DecodedSound decode(ResourceLocation ogg) {
        try {
            URL url = SoundHandler.class.getResource("/assets/" + ogg.getNamespace()
                    + "/" + ogg.getPath());
            if (url == null) {
                return null;
            }
            CodecJOrbis codec = new CodecJOrbis();
            if (!codec.initialize(url)) {
                return null;
            }
            AudioFormat format = codec.getAudioFormat();
            SoundBuffer buffer = codec.readAll();
            codec.cleanup();
            if (buffer == null || buffer.audioData == null || format == null) {
                return null;
            }
            byte[] data = buffer.audioData;
            boolean bigEndian = format.isBigEndian();
            short[] samples = new short[data.length / 2];
            for (int i = 0; i + 1 < data.length; i += 2) {
                int lo = data[i] & 0xFF;
                int hi = data[i + 1] & 0xFF;
                samples[i / 2] = bigEndian ? (short) ((lo << 8) | hi)
                        : (short) ((hi << 8) | lo);
            }
            int channels = Math.max(1, format.getChannels());
            return new DecodedSound(samples, channels, format.getSampleRate());
        } catch (Throwable t) {
            LOGGER.warn("GameRecorder: could not decode sound {} for event audio", ogg, t);
            return null;
        }
    }
}
