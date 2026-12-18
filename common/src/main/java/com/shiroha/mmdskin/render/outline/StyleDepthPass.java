package com.shiroha.mmdskin.render.outline;

import com.shiroha.mmdskin.render.effectpack.EffectPackRuntime;
import com.shiroha.mmdskin.render.gl.DepthAttachment;
import com.shiroha.mmdskin.render.shader.ToonShaderBase;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.opengl.GL46C;

/**
 * 为 StylePack 屏幕空间深度边缘光捕获“宿主场景 + 当前角色实心深度”的只读深度缓冲。
 * 当 MC/Iris 宿主深度附件不可用、开启 MSAA 或显存预算不足时安全返回 EMPTY，由着色器自动回退 Fresnel。
 */
public final class StyleDepthPass {
    public record Capture(int texture, int viewportX, int viewportY, int viewportWidth, int viewportHeight) {
        public static final Capture EMPTY = new Capture(0, 0, 0, 0, 0);
        public boolean valid() { return texture > 0 && viewportWidth > 0 && viewportHeight > 0; }
    }

    public static final class Scope implements AutoCloseable {
        private final Capture previous;
        private Scope(Capture previous) { this.previous = previous; }
        @Override public void close() { activeCapture = previous; }
    }

    private static final long MAX_DEPTH_PIXELS = 32L * 1024 * 1024;
    private static int framebuffer, depthTexture, width, height, depthFormat;
    private static boolean warned;
    private static Capture activeCapture = Capture.EMPTY;

    private StyleDepthPass() { }

    public static Capture currentCapture() {
        return activeCapture;
    }

    public static Scope open(ToonShaderBase shader, Runnable depthDraw) {
        Capture previous = activeCapture;
        EffectPackRuntime runtime = EffectPackRuntime.active();
        if (runtime != null && runtime.enabled() && runtime.program().hasStyleDepthRim()) {
            activeCapture = capture(shader, depthDraw);
        } else {
            activeCapture = Capture.EMPTY;
        }
        return new Scope(previous);
    }

    public static Capture capture(ToonShaderBase shader, Runnable depthDraw) {
        if (shader == null || shader.getMainProgram() <= 0 || depthDraw == null) return Capture.EMPTY;
        try (OutlineGlState state = new OutlineGlState()) {
            DepthAttachment attachment = DepthAttachment.inspect();
            if (attachment == null || attachment.format() == 0 || attachment.samples() != 0
                    || !attachment.contains(state.viewport)
                    || GL46C.glIsEnabled(GL46C.GL_STENCIL_TEST)
                    || GL46C.glIsEnabled(GL46C.GL_COLOR_LOGIC_OP)) {
                return Capture.EMPTY;
            }
            int w = state.viewport[2], h = state.viewport[3];
            if (w <= 0 || h <= 0 || (long) w * h > MAX_DEPTH_PIXELS) return Capture.EMPTY;
            int maxTex = GL46C.glGetInteger(GL46C.GL_MAX_TEXTURE_SIZE);
            if (w > maxTex || h > maxTex) return Capture.EMPTY;

            try {
                allocate(w, h, attachment.format());
                GL46C.glDisable(GL46C.GL_SCISSOR_TEST);
                GL46C.glBindFramebuffer(GL46C.GL_READ_FRAMEBUFFER, state.drawFbo);
                GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, framebuffer);
                int[] v = state.viewport;
                if (!DepthAttachment.blit(v[0], v[1], v[0] + w, v[1] + h, 0, 0, w, h)) {
                    return Capture.EMPTY;
                }

                GL46C.glViewport(0, 0, w, h);
                GL46C.glColorMask(false, false, false, false);
                GL46C.glEnable(GL46C.GL_DEPTH_TEST);
                GL46C.glDepthFunc(GL46C.GL_LEQUAL);
                GL46C.glDepthMask(true);
                shader.setSkinGlowCapture(1);
                depthDraw.run();
                return new Capture(depthTexture, v[0], v[1], w, h);
            } catch (RuntimeException e) {
                if (!warned) {
                    warned = true;
                    LogManager.getLogger().warn("StylePack 屏幕空间深度缓冲捕获不可用，自动回退 Fresnel 边缘光: {}", e.getMessage());
                }
                return Capture.EMPTY;
            } finally {
                shader.setSkinGlowCapture(0);
            }
        }
    }

    private static void allocate(int requestedWidth, int requestedHeight, int format) {
        if (framebuffer != 0 && width == requestedWidth && height == requestedHeight && depthFormat == format) {
            return;
        }
        release();
        width = requestedWidth;
        height = requestedHeight;
        depthFormat = format;
        int unpackBuffer = GL46C.glGetInteger(GL46C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, 0);
        try {
            framebuffer = GL46C.glGenFramebuffers();
            depthTexture = GL46C.glGenTextures();
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, depthTexture);
            boolean stencil = format == GL46C.GL_DEPTH24_STENCIL8 || format == GL46C.GL_DEPTH32F_STENCIL8;
            int type = format == GL46C.GL_DEPTH24_STENCIL8 ? GL46C.GL_UNSIGNED_INT_24_8
                    : format == GL46C.GL_DEPTH32F_STENCIL8 ? GL46C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV
                    : GL46C.GL_FLOAT;
            GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, format, width, height, 0,
                    stencil ? GL46C.GL_DEPTH_STENCIL : GL46C.GL_DEPTH_COMPONENT, type, 0L);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_NEAREST);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAG_FILTER, GL46C.GL_NEAREST);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_WRAP_S, GL46C.GL_CLAMP_TO_EDGE);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_WRAP_T, GL46C.GL_CLAMP_TO_EDGE);
            GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_COMPARE_MODE, GL46C.GL_NONE);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, 0);

            GL46C.glBindFramebuffer(GL46C.GL_DRAW_FRAMEBUFFER, framebuffer);
            GL46C.glFramebufferTexture2D(GL46C.GL_DRAW_FRAMEBUFFER,
                    stencil ? GL46C.GL_DEPTH_STENCIL_ATTACHMENT : GL46C.GL_DEPTH_ATTACHMENT,
                    GL46C.GL_TEXTURE_2D, depthTexture, 0);
            GL46C.glDrawBuffer(GL46C.GL_NONE);
            GL46C.glReadBuffer(GL46C.GL_NONE);
            if (GL46C.glCheckFramebufferStatus(GL46C.GL_DRAW_FRAMEBUFFER) != GL46C.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("StyleDepthPass FBO 不完整");
            }
        } finally {
            GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
        }
    }

    public static void release() {
        activeCapture = Capture.EMPTY;
        if (framebuffer != 0) GL46C.glDeleteFramebuffers(framebuffer);
        if (depthTexture != 0) GL46C.glDeleteTextures(depthTexture);
        framebuffer = depthTexture = 0;
        width = height = depthFormat = 0;
    }
}
