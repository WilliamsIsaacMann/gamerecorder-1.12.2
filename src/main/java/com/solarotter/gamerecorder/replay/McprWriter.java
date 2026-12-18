package com.solarotter.gamerecorder.replay;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.solarotter.gamerecorder.GameRecorder;
import io.netty.buffer.Unpooled;
import net.minecraft.network.EnumConnectionState;
import net.minecraft.network.EnumPacketDirection;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.server.SPacketJoinGame;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes a ReplayMod-compatible .mcpr file:
 * a zip with recording.tmcpr ([int32 timestamp][int32 length][packet id + payload])
 * and metaData.json. Packets are queued and written on a background thread so
 * the Netty thread is never blocked by disk I/O.
 */
public final class McprWriter {

    private static final Logger LOGGER = LogManager.getLogger("GameRecorder");

    private final File file;
    private final ZipOutputStream zip;
    private final BlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(8192);
    private final Thread writerThread;
    private final AtomicLong dropped = new AtomicLong();
    private final boolean singleplayer;
    private final String serverName;

    private volatile boolean closing;
    private volatile boolean active;
    private volatile Throwable failure;
    private volatile long startNanos;
    private long startWallTime;
    private volatile long lastTimestampMs;
    private int selfId = -1;
    private boolean closed;

    public McprWriter(File file, boolean singleplayer, String serverName) throws IOException {
        this.file = file;
        this.singleplayer = singleplayer;
        this.serverName = serverName;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create " + parent);
        }
        this.zip = new ZipOutputStream(new BufferedOutputStream(
                new FileOutputStream(file), 1 << 16));
        this.zip.putNextEntry(new ZipEntry("recording.tmcpr"));
        this.writerThread = new Thread(this::writeLoop, "GameRecorder-ReplayWriter");
        this.writerThread.setDaemon(true);
        this.writerThread.start();
    }

    /** Called from the Netty thread when the world join packet arrives. */
    public void onJoin(SPacketJoinGame packet) {
        if (active) {
            return;
        }
        selfId = packet.getPlayerId();
        startWallTime = System.currentTimeMillis();
        startNanos = System.nanoTime();
        active = true;
    }

    public boolean isActive() {
        return active;
    }

    /** Nano timestamp of the Join Game packet (0 when never joined). */
    public long getJoinNanos() {
        return startNanos;
    }

    public File getFile() {
        return file;
    }

    /** Called from the Netty thread; serializes and queues one packet. */
    public void append(byte[] packetData) {
        if (!active || closing || packetData == null) {
            return;
        }
        int timestamp = (int) ((System.nanoTime() - startNanos) / 1_000_000L);
        lastTimestampMs = timestamp;
        byte[] entry = new byte[8 + packetData.length];
        ByteBuffer.wrap(entry).putInt(timestamp).putInt(packetData.length).put(packetData);
        if (!queue.offer(entry)) {
            dropped.incrementAndGet();
        }
    }

    private void writeLoop() {
        try {
            while (!closing || !queue.isEmpty()) {
                byte[] entry = queue.poll(50L, TimeUnit.MILLISECONDS);
                if (entry != null) {
                    zip.write(entry);
                }
            }
        } catch (Throwable t) {
            failure = t;
        }
    }

    /** Finalizes the zip and metadata. Called after the capture handler is removed. */
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        closing = true;
        try {
            writerThread.join(30000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        long duration = lastTimestampMs;
        if (active) {
            duration = Math.max(duration, (System.nanoTime() - startNanos) / 1_000_000L);
        }
        try {
            zip.closeEntry();
            JsonObject metadata = buildMetadata(duration);
            zip.putNextEntry(new ZipEntry("metaData.json"));
            zip.write(metadata.toString().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.close();
        } catch (IOException e) {
            if (failure == null) {
                failure = e;
            }
        }
        if (dropped.get() > 0L) {
            LOGGER.warn("GameRecorder: dropped {} replay packets (disk too slow)", dropped.get());
        }
        if (failure != null) {
            throw new IOException("Replay writer failed: " + failure, failure);
        }
    }

    private JsonObject buildMetadata(long duration) {
        JsonObject meta = new JsonObject();
        meta.addProperty("singleplayer", singleplayer);
        meta.addProperty("serverName", serverName);
        meta.addProperty("duration", duration);
        meta.addProperty("date", startWallTime);
        meta.addProperty("mcversion", "1.12.2");
        meta.addProperty("fileFormat", "MCPR");
        // Version 9 is the 1.12.2-era format; ReplayStudio maps it to protocol 340.
        meta.addProperty("fileFormatVersion", 9);
        meta.addProperty("generator", "GameRecorder " + GameRecorder.VERSION);
        meta.addProperty("selfId", selfId);
        meta.add("players", new JsonArray());
        return meta;
    }

    /** Serializes a packet into [varint packet id][payload]. */
    public static byte[] serialize(Packet<?> packet) {
        try {
            Integer id = EnumConnectionState.PLAY.getPacketId(
                    EnumPacketDirection.CLIENTBOUND, packet);
            if (id == null) {
                return null;
            }
            PacketBuffer buffer = new PacketBuffer(Unpooled.buffer());
            buffer.writeVarInt(id);
            packet.writePacketData(buffer);
            byte[] data = new byte[buffer.readableBytes()];
            buffer.readBytes(data);
            return data;
        } catch (Throwable t) {
            return null;
        }
    }
}
