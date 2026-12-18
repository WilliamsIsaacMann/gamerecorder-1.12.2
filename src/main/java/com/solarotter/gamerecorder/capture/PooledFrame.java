package com.solarotter.gamerecorder.capture;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A pooled direct pixel buffer with reference counting. The capture thread
 * owns one reference, the encoder packet owns another while queued, and the
 * "tail" reference keeps the last frame alive so the final timeline can be
 * padded after Stop. The buffer returns to the pool only when every owner has
 * released it.
 */
public final class PooledFrame {

    public final ByteBuffer buffer;
    private final FramePool pool;
    private final AtomicInteger references = new AtomicInteger(1);

    PooledFrame(FramePool pool, ByteBuffer buffer) {
        this.pool = pool;
        this.buffer = buffer;
    }

    public void retain() {
        references.incrementAndGet();
    }

    public void release() {
        int left = references.decrementAndGet();
        if (left == 0) {
            pool.recycle(this);
        }
    }

    void resetReferences() {
        references.set(1);
    }
}
