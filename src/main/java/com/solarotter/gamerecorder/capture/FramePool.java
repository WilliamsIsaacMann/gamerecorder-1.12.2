package com.solarotter.gamerecorder.capture;

import org.lwjgl.BufferUtils;

import java.util.ArrayDeque;

/** Fixed-size pool of direct pixel buffers. Never blocks the render thread. */
public final class FramePool {

    private final ArrayDeque<PooledFrame> free = new ArrayDeque<>();

    public FramePool(int count, int frameBytes) {
        for (int i = 0; i < count; i++) {
            free.add(new PooledFrame(this, BufferUtils.createByteBuffer(frameBytes)));
        }
    }

    /** Returns a frame or null when all frames are still owned downstream. */
    public synchronized PooledFrame acquire() {
        PooledFrame frame = free.poll();
        if (frame != null) {
            frame.resetReferences();
        }
        return frame;
    }

    synchronized void recycle(PooledFrame frame) {
        free.add(frame);
    }

    public synchronized int available() {
        return free.size();
    }
}
