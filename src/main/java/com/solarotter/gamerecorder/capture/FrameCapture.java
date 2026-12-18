package com.solarotter.gamerecorder.capture;

import com.solarotter.gamerecorder.config.RecorderConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.EXTFramebufferBlit;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/**
 * Reads the completed Minecraft frame from the main framebuffer.
 *
 * Fast path: GPU-blit the game framebuffer into a fixed 720p RGBA FBO (keeping
 * the aspect ratio and letterboxing), then read only 1280x720x4 bytes back.
 * If blitting fails at runtime it permanently falls back to a direct native
 * readback + CPU downscale, so a driver quirk can never kill the recording.
 */
public final class FrameCapture {

    private static final Logger LOGGER = LogManager.getLogger("GameRecorder");

    private final int outWidth;
    private final int outHeight;

    private boolean initialized;
    private boolean canBlit;
    private boolean blitUsable;
    private boolean useGl30;
    private int fbo;
    private int texture;

    private ByteBuffer nativeScratch;
    private int scratchWidth;
    private int scratchHeight;

    private volatile String lastError = "";

    public FrameCapture() {
        this.outWidth = RecorderConfig.width;
        this.outHeight = RecorderConfig.height;
    }

    /** Must be called on the render thread with the GL context current. */
    public void init() throws IllegalStateException {
        if (initialized) {
            return;
        }
        ContextCapabilities caps = GLContext.getCapabilities();
        useGl30 = caps.OpenGL30;
        boolean extBlit = !useGl30 && caps.GL_EXT_framebuffer_object && caps.GL_EXT_framebuffer_blit;
        canBlit = useGl30 || extBlit;
        blitUsable = canBlit;
        if (canBlit) {
            createFramebuffer();
        }
        initialized = true;
    }

    private void createFramebuffer() throws IllegalStateException {
        texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, outWidth, outHeight, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

        int status;
        if (useGl30) {
            fbo = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, texture, 0);
            status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("Capture framebuffer incomplete: " + status);
            }
        } else {
            fbo = EXTFramebufferObject.glGenFramebuffersEXT();
            EXTFramebufferObject.glBindFramebufferEXT(
                    EXTFramebufferObject.GL_FRAMEBUFFER_EXT, fbo);
            EXTFramebufferObject.glFramebufferTexture2DEXT(
                    EXTFramebufferObject.GL_FRAMEBUFFER_EXT,
                    EXTFramebufferObject.GL_COLOR_ATTACHMENT0_EXT,
                    GL11.GL_TEXTURE_2D, texture, 0);
            status = EXTFramebufferObject.glCheckFramebufferStatusEXT(
                    EXTFramebufferObject.GL_FRAMEBUFFER_EXT);
            EXTFramebufferObject.glBindFramebufferEXT(
                    EXTFramebufferObject.GL_FRAMEBUFFER_EXT, 0);
            if (status != EXTFramebufferObject.GL_FRAMEBUFFER_COMPLETE_EXT) {
                throw new IllegalStateException("Capture framebuffer incomplete: " + status);
            }
        }
    }

    /**
     * Fills {@code destination} with one RGBA frame (bottom-up rows, exactly
     * {@link #frameBytes()} bytes). Render thread only.
     *
     * @return false when the frame could not be read at all
     */
    public boolean capture(Minecraft minecraft, ByteBuffer destination) {
        Framebuffer framebuffer = minecraft.getFramebuffer();
        if (framebuffer == null) {
            return false;
        }
        int sourceWidth = framebuffer.framebufferWidth;
        int sourceHeight = framebuffer.framebufferHeight;
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return false;
        }
        int sourceFbo = framebuffer.framebufferObject;

        if (blitUsable) {
            try {
                return captureBlit(sourceFbo, sourceWidth, sourceHeight, destination);
            } catch (Throwable t) {
                blitUsable = false;
                lastError = "blit disabled: " + t;
                LOGGER.error("GameRecorder: framebuffer blit failed, switching to direct "
                        + "readback (slower but safe)", t);
            }
        }
        try {
            return captureNative(sourceFbo, sourceWidth, sourceHeight, destination);
        } catch (Throwable t) {
            lastError = "readback failed: " + t;
            LOGGER.error("GameRecorder: framebuffer readback failed", t);
            return false;
        }
    }

    private boolean captureBlit(int sourceFbo, int sourceWidth, int sourceHeight,
                                ByteBuffer destination) {
        int previousReadFbo = currentReadBinding();
        int previousDrawFbo = currentDrawBinding();
        int previousReadBuffer = GL11.glGetInteger(GL11.GL_READ_BUFFER);
        int previousAlignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        FloatBuffer previousClear = BufferUtils.createFloatBuffer(16);
        GL11.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, previousClear);
        boolean scissorWasEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        // LWJGL2 requires the maximum size any GL query can return (16), not 4.
        ByteBuffer previousMask = BufferUtils.createByteBuffer(16);
        GL11.glGetBoolean(GL11.GL_COLOR_WRITEMASK, previousMask);

        double scale = Math.min(outWidth / (double) sourceWidth,
                outHeight / (double) sourceHeight);
        int destWidth = (int) Math.round(sourceWidth * scale);
        int destHeight = (int) Math.round(sourceHeight * scale);
        int destX = (outWidth - destWidth) / 2;
        int destY = (outHeight - destHeight) / 2;

        clearGlErrors();
        try {
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            if (scissorWasEnabled) {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
            }
            GL11.glColorMask(true, true, true, true);
            GL11.glClearColor(0.0f, 0.0f, 0.0f, 1.0f);

            bindFramebuffer(fbo);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            bindReadFramebuffer(sourceFbo);
            bindDrawFramebuffer(fbo);
            if (useGl30) {
                GL30.glBlitFramebuffer(0, 0, sourceWidth, sourceHeight,
                        destX, destY, destX + destWidth, destY + destHeight,
                        GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
            } else {
                EXTFramebufferBlit.glBlitFramebufferEXT(0, 0, sourceWidth, sourceHeight,
                        destX, destY, destX + destWidth, destY + destHeight,
                        GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
            }

            // Read from OUR framebuffer, not the game's.
            bindFramebuffer(fbo);
            GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
            destination.clear();
            GL11.glReadPixels(0, 0, outWidth, outHeight, GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, destination);

            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) {
                throw new IllegalStateException("glReadPixels GL error 0x"
                        + Integer.toHexString(error));
            }
            return true;
        } finally {
            bindReadFramebuffer(previousReadFbo);
            bindDrawFramebuffer(previousDrawFbo);
            GL11.glReadBuffer(previousReadBuffer);
            GL11.glClearColor(previousClear.get(0), previousClear.get(1),
                    previousClear.get(2), previousClear.get(3));
            GL11.glColorMask(previousMask.get(0) != 0, previousMask.get(1) != 0,
                    previousMask.get(2) != 0, previousMask.get(3) != 0);
            if (scissorWasEnabled) {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
            }
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, previousAlignment);
        }
    }

    private boolean captureNative(int sourceFbo, int sourceWidth, int sourceHeight,
                                  ByteBuffer destination) {
        if (nativeScratch == null || scratchWidth != sourceWidth
                || scratchHeight != sourceHeight) {
            nativeScratch = BufferUtils.createByteBuffer(sourceWidth * sourceHeight * 4);
            scratchWidth = sourceWidth;
            scratchHeight = sourceHeight;
        }
        boolean canBind = useGl30 || canBlit;
        int previousReadFbo = canBind ? currentReadBinding() : 0;
        int previousDrawFbo = canBind ? currentDrawBinding() : 0;
        int previousReadBuffer = GL11.glGetInteger(GL11.GL_READ_BUFFER);
        int previousAlignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        clearGlErrors();
        try {
            if (canBind) {
                bindReadFramebuffer(sourceFbo);
                bindDrawFramebuffer(sourceFbo);
            }
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            nativeScratch.clear();
            GL11.glReadPixels(0, 0, sourceWidth, sourceHeight, GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, nativeScratch);
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) {
                throw new IllegalStateException("glReadPixels GL error 0x"
                        + Integer.toHexString(error));
            }
        } finally {
            if (canBind) {
                bindReadFramebuffer(previousReadFbo);
                bindDrawFramebuffer(previousDrawFbo);
                GL11.glReadBuffer(previousReadBuffer);
            }
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, previousAlignment);
        }
        scaleNearest(nativeScratch, sourceWidth, sourceHeight, destination,
                outWidth, outHeight);
        return true;
    }

    private void bindFramebuffer(int framebuffer) {
        if (useGl30) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        } else {
            EXTFramebufferObject.glBindFramebufferEXT(
                    EXTFramebufferObject.GL_FRAMEBUFFER_EXT, framebuffer);
        }
    }

    private void bindReadFramebuffer(int framebuffer) {
        if (useGl30) {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
        } else {
            EXTFramebufferObject.glBindFramebufferEXT(
                    EXTFramebufferBlit.GL_READ_FRAMEBUFFER_EXT, framebuffer);
        }
    }

    private void bindDrawFramebuffer(int framebuffer) {
        if (useGl30) {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
        } else {
            EXTFramebufferObject.glBindFramebufferEXT(
                    EXTFramebufferBlit.GL_DRAW_FRAMEBUFFER_EXT, framebuffer);
        }
    }

    private int currentReadBinding() {
        if (useGl30) {
            return GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        }
        if (canBlit) {
            return GL11.glGetInteger(EXTFramebufferBlit.GL_READ_FRAMEBUFFER_BINDING_EXT);
        }
        return 0;
    }

    private int currentDrawBinding() {
        if (useGl30) {
            return GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        }
        if (canBlit) {
            return GL11.glGetInteger(EXTFramebufferBlit.GL_DRAW_FRAMEBUFFER_BINDING_EXT);
        }
        return 0;
    }

    private static void clearGlErrors() {
        //noinspection StatementWithEmptyBody
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // drain stale errors so we only see our own
        }
    }

    /** Nearest-neighbour aspect-preserving scale with black letterbox bars. */
    private static void scaleNearest(ByteBuffer source, int sourceWidth, int sourceHeight,
                                     ByteBuffer destination, int destWidth, int destHeight) {
        double scale = Math.min(destWidth / (double) sourceWidth,
                destHeight / (double) sourceHeight);
        int scaledWidth = (int) Math.round(sourceWidth * scale);
        int scaledHeight = (int) Math.round(sourceHeight * scale);
        int offsetX = (destWidth - scaledWidth) / 2;
        int offsetY = (destHeight - scaledHeight) / 2;
        destination.clear();
        for (int y = 0; y < destHeight; y++) {
            for (int x = 0; x < destWidth; x++) {
                int destIndex = (y * destWidth + x) * 4;
                int localX = x - offsetX;
                int localY = y - offsetY;
                if (localX >= 0 && localX < scaledWidth && localY >= 0 && localY < scaledHeight) {
                    int sourceX = localX * sourceWidth / scaledWidth;
                    int sourceY = localY * sourceHeight / scaledHeight;
                    int sourceIndex = (sourceY * sourceWidth + sourceX) * 4;
                    destination.put(destIndex, source.get(sourceIndex));
                    destination.put(destIndex + 1, source.get(sourceIndex + 1));
                    destination.put(destIndex + 2, source.get(sourceIndex + 2));
                    destination.put(destIndex + 3, (byte) 0xFF);
                } else {
                    destination.put(destIndex, (byte) 0);
                    destination.put(destIndex + 1, (byte) 0);
                    destination.put(destIndex + 2, (byte) 0);
                    destination.put(destIndex + 3, (byte) 0xFF);
                }
            }
        }
        destination.position(0);
        destination.limit(destWidth * destHeight * 4);
    }

    public int frameBytes() {
        return outWidth * outHeight * 4;
    }

    public int getWidth() {
        return outWidth;
    }

    public int getHeight() {
        return outHeight;
    }

    public boolean isBlit() {
        return canBlit;
    }

    public String lastError() {
        return lastError;
    }

    /** Render thread only. */
    public void destroy() {
        if (!initialized) {
            return;
        }
        if (fbo != 0) {
            if (useGl30) {
                GL30.glDeleteFramebuffers(fbo);
            } else if (canBlit) {
                EXTFramebufferObject.glDeleteFramebuffersEXT(fbo);
            }
            fbo = 0;
        }
        if (texture != 0) {
            GL11.glDeleteTextures(texture);
            texture = 0;
        }
        initialized = false;
    }
}
