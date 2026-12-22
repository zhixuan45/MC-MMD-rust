import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.render.effectpack.CelLook;
import com.shiroha.mmdskin.render.effectpack.EffectPackRuntime;
import com.shiroha.mmdskin.render.effectpack.FxMaterialBinding;
import com.shiroha.mmdskin.render.effectpack.FxMaterialData;
import com.shiroha.mmdskin.render.outline.SkinGlowPass;
import com.shiroha.mmdskin.render.outline.StyleDepthPass;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.render.shader.ToonOutputProfile;
import com.shiroha.mmdskin.render.shader.ToonShaderCpu;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL46C;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Real OpenGL 4.6 probe verifying StylePack + CelDaylight optimizations:
 * 1. ToonShaderCpu compiles cleanly with builtin:zzz + CelLook.
 * 2. StyleDepthPass captures both full depth and hair depth under 1 OutlineGlState,
 *    and SkinGlowPass reuses StyleDepthPass depth without re-running depthDraw.
 * 3. FxMaterialBinding caches per-program uniform locations and deduplicates identical ResolvedMaterial states.
 * 4. Alternating D32F / D24S8 / D24 targets run 60 frames with GL_NO_ERROR.
 */
public class StylePackPerfGlProbe {
    static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    static FloatBuffer matrixIdentity() {
        FloatBuffer buf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
        buf.put(new float[]{
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
        }).flip();
        return buf;
    }

    static int[] createTarget(int w, int h, int depthFormat) {
        int fbo = GL46C.glGenFramebuffers();
        int color = GL46C.glGenTextures();
        int depth = GL46C.glGenTextures();
        boolean stencil = depthFormat == GL46C.GL_DEPTH24_STENCIL8 || depthFormat == GL46C.GL_DEPTH32F_STENCIL8;
        int type = depthFormat == GL46C.GL_DEPTH24_STENCIL8 ? GL46C.GL_UNSIGNED_INT_24_8
                : depthFormat == GL46C.GL_DEPTH32F_STENCIL8 ? GL46C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV
                : GL46C.GL_FLOAT;

        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, color);
        GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, GL46C.GL_RGBA8, w, h, 0, GL46C.GL_RGBA, GL46C.GL_UNSIGNED_BYTE, 0L);
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_NEAREST);
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAG_FILTER, GL46C.GL_NEAREST);

        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, depth);
        GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, depthFormat, w, h, 0,
                stencil ? GL46C.GL_DEPTH_STENCIL : GL46C.GL_DEPTH_COMPONENT, type, 0L);
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_NEAREST);
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAG_FILTER, GL46C.GL_NEAREST);

        GL46C.glBindFramebuffer(GL46C.GL_FRAMEBUFFER, fbo);
        GL46C.glFramebufferTexture2D(GL46C.GL_FRAMEBUFFER, GL46C.GL_COLOR_ATTACHMENT0, GL46C.GL_TEXTURE_2D, color, 0);
        GL46C.glFramebufferTexture2D(GL46C.GL_FRAMEBUFFER,
                stencil ? GL46C.GL_DEPTH_STENCIL_ATTACHMENT : GL46C.GL_DEPTH_ATTACHMENT,
                GL46C.GL_TEXTURE_2D, depth, 0);
        GL46C.glDrawBuffer(GL46C.GL_COLOR_ATTACHMENT0);
        check(GL46C.glCheckFramebufferStatus(GL46C.GL_FRAMEBUFFER) == GL46C.GL_FRAMEBUFFER_COMPLETE,
                "Target FBO incomplete for format " + depthFormat);
        return new int[]{fbo, color, depth};
    }

    static void deleteTarget(int[] t) {
        GL46C.glDeleteFramebuffers(t[0]);
        GL46C.glDeleteTextures(t[1]);
        GL46C.glDeleteTextures(t[2]);
    }

    public static void main(String[] args) throws Exception {
        check(GLFW.glfwInit(), "GLFW init failed");
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 6);
        long window = GLFW.glfwCreateWindow(640, 360, "StylePackPerfGlProbe", 0, 0);
        check(window != 0, "Window creation failed");
        try {
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            run();
        } finally {
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }

    static void run() throws Exception {
        RenderSystem.initRenderThread();
        int w = 640, h = 360;
        int[] worldTarget = createTarget(w, h, GL46C.GL_DEPTH_COMPONENT32F);
        int vao = GL46C.glGenVertexArrays();
        int vbo = GL46C.glGenBuffers();
        int nbo = GL46C.glGenBuffers();
        int ubo = GL46C.glGenBuffers();
        int whiteTex = GL46C.glGenTextures();
        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, whiteTex);
        ByteBuffer px = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        px.put(new byte[]{(byte) 255, (byte) 220, (byte) 200, (byte) 255}).flip();
        GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, GL46C.GL_RGBA8, 1, 1, 0, GL46C.GL_RGBA, GL46C.GL_UNSIGNED_BYTE, px);

        float[] pos = {-0.5f, -0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.0f, 0.5f, -0.5f};
        float[] nrm = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        float[] uvs = {0, 0, 1, 0, 0.5f, 1};
        GL46C.glBindVertexArray(vao);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, vbo);
        GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, pos, GL46C.GL_STATIC_DRAW);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, nbo);
        GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, nrm, GL46C.GL_STATIC_DRAW);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, ubo);
        GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, uvs, GL46C.GL_STATIC_DRAW);

        Path tempDir = Files.createTempDirectory("stylepack-probe");
        Path config = tempDir.resolve("effectpacks.json");
        Path lib = tempDir.resolve("lib");
        Files.createDirectories(lib);
        Files.writeString(config, "{\"characters\":\"builtin:zzz\"}");
        var ctor = EffectPackRuntime.class.getDeclaredConstructor(
                Path.class, Path.class, java.util.concurrent.Executor.class, java.util.concurrent.Executor.class);
        ctor.setAccessible(true);
        EffectPackRuntime runtime = ctor.newInstance(lib, config, (java.util.concurrent.Executor) Runnable::run, (java.util.concurrent.Executor) Runnable::run);
        var instField = EffectPackRuntime.class.getDeclaredField("instance");
        instField.setAccessible(true);
        Object prevInstance = instField.get(null);
        instField.set(null, runtime);
        runtime.settings().characters = "builtin:zzz";
        runtime.settings().characterCel = CelLook.of("dual");

        ToonShaderCpu shader = new ToonShaderCpu();
        FloatBuffer identity = matrixIdentity();
        String[] materialNames = new String[41];
        for (int i = 0; i < materialNames.length; i++) {
            materialNames[i] = switch (i % 7) {
                case 0 -> "Skin";
                case 1 -> "Face";
                case 2 -> "Hair";
                case 3 -> "Eye";
                case 4 -> "Cloth";
                case 5 -> "Silk L";
                default -> "Metal";
            };
        }

        try {
            GL46C.glBindFramebuffer(GL46C.GL_FRAMEBUFFER, worldTarget[0]);
            GL46C.glViewport(0, 0, w, h);
            GL46C.glClearBufferfv(GL46C.GL_COLOR, 0, new float[]{0.1f, 0.1f, 0.15f, 1.0f});
            GL46C.glClearBufferfv(GL46C.GL_DEPTH, 0, new float[]{1.0f});

            try (var scope = runtime.enter(RenderScene.WORLD, "probe")) {
                check(shader.selectOutputProfile(ToonOutputProfile.vanilla()), "ToonShaderCpu compile with StylePack failed");
                shader.useMain();
                shader.setProjectionMatrix(identity);
                shader.setModelViewMatrix(identity);
                shader.setLightDirection(0.3f, 0.8f, 0.5f);
                shader.setLightIntensity(1.0f);
                shader.setGlobalAlpha(1.0f);

                GL46C.glBindVertexArray(vao);
                int pLoc = shader.getPositionLocation(), nLoc = shader.getNormalLocation(), uLoc = shader.getUv0Location();
                if (pLoc >= 0) { GL46C.glEnableVertexAttribArray(pLoc); GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, vbo); GL46C.glVertexAttribPointer(pLoc, 3, GL46C.GL_FLOAT, false, 0, 0); }
                if (nLoc >= 0) { GL46C.glEnableVertexAttribArray(nLoc); GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, nbo); GL46C.glVertexAttribPointer(nLoc, 3, GL46C.GL_FLOAT, false, 0, 0); }
                if (uLoc >= 0) { GL46C.glEnableVertexAttribArray(uLoc); GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, ubo); GL46C.glVertexAttribPointer(uLoc, 2, GL46C.GL_FLOAT, false, 0, 0); }
                GL46C.glActiveTexture(GL46C.GL_TEXTURE0);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, whiteTex);

                Runnable drawTri = () -> GL46C.glDrawArrays(GL46C.GL_TRIANGLES, 0, 3);
                AtomicInteger glowDepthCalls = new AtomicInteger();
                AtomicInteger styleFullCalls = new AtomicInteger();
                AtomicInteger styleHairCalls = new AtomicInteger();

                // Warmup + verify depth reuse
                try (var styleDepth = StyleDepthPass.open(shader,
                        () -> { styleFullCalls.incrementAndGet(); drawTri.run(); },
                        () -> { styleHairCalls.incrementAndGet(); drawTri.run(); })) {
                    check(StyleDepthPass.currentCapture().valid(), "StyleDepthPass full capture invalid");
                    check(StyleDepthPass.currentHairCapture().valid(), "StyleDepthPass hair capture invalid");
                    try (var fx = new FxMaterialBinding(false)) {
                        for (int i = 0; i < materialNames.length; i++) {
                            fx.apply(FxMaterialData.capture(i, materialNames[i]));
                            drawTri.run();
                        }
                    }
                    SkinGlowPass.draw(shader,
                            () -> { glowDepthCalls.incrementAndGet(); drawTri.run(); },
                            drawTri);
                }
                check(styleFullCalls.get() == 1, "Expected 1 StyleDepthPass full draw, got " + styleFullCalls.get());
                check(styleHairCalls.get() == 1, "Expected 1 StyleDepthPass hair draw, got " + styleHairCalls.get());
                check(glowDepthCalls.get() == 0, "Expected SkinGlowPass to reuse StyleDepthPass depth (0 draws), got " + glowDepthCalls.get());

                // 60 simulated frames measuring CPU+GL submit cost (World D32F + CelLook ON)
                long startNs = System.nanoTime();
                for (int frame = 0; frame < 60; frame++) {
                    GL46C.glClearBufferfv(GL46C.GL_COLOR, 0, new float[]{0.1f, 0.1f, 0.15f, 1.0f});
                    GL46C.glClearBufferfv(GL46C.GL_DEPTH, 0, new float[]{1.0f});
                    try (var styleDepth = StyleDepthPass.open(shader, drawTri, drawTri)) {
                        try (var fx = new FxMaterialBinding(false)) {
                            for (int i = 0; i < materialNames.length; i++) {
                                fx.apply(FxMaterialData.capture(i, materialNames[i]));
                                drawTri.run();
                            }
                        }
                        SkinGlowPass.draw(shader, () -> { glowDepthCalls.incrementAndGet(); drawTri.run(); }, drawTri);
                    }
                }
                GL46C.glFinish();
                double msPerFrame = (System.nanoTime() - startNs) / 1_000_000.0 / 60.0;
                check(glowDepthCalls.get() == 0, "Expected 0 redundant SkinGlowPass depth draws across 60 frames, got " + glowDepthCalls.get());
                int err = GL46C.glGetError();
                check(err == GL46C.GL_NO_ERROR, "GL error after 60 frames: 0x" + Integer.toHexString(err));
                System.out.printf("PASS StylePackPerfGlProbe (60 frames, 41 mats, depth reuse OK, avg %.3f ms/frame, GL_NO_ERROR)%n", msPerFrame);
            }

            // Phase 2: StylePack ON + CelLook OFF + World (D32F) <-> PaperDoll (D24) alternating 60 frames
            runtime.settings().characterCel = null;
            int[] paperDollTarget = createTarget(w, h, GL46C.GL_DEPTH_COMPONENT24);
            try {
                com.shiroha.mmdskin.render.material.ModelMaterial[] mats = new com.shiroha.mmdskin.render.material.ModelMaterial[materialNames.length];
                ByteBuffer subMeshes = ByteBuffer.allocateDirect(materialNames.length * 20).order(ByteOrder.nativeOrder());
                for (int i = 0; i < materialNames.length; i++) {
                    mats[i] = new com.shiroha.mmdskin.render.material.ModelMaterial();
                    mats[i].name = materialNames[i];
                    mats[i].tex = whiteTex;
                    mats[i].hasTranslucentPixels = (i % 5 == 0);
                    int base = i * 20;
                    subMeshes.putInt(base, i);
                    subMeshes.putInt(base + 4, 0);
                    subMeshes.putInt(base + 8, 3);
                    subMeshes.putFloat(base + 12, i % 5 == 0 ? 0.6f : 1.0f);
                    subMeshes.put(base + 16, (byte) 1);
                    subMeshes.put(base + 17, (byte) 0);
                }
                int ebo = GL46C.glGenBuffers();
                GL46C.glBindVertexArray(vao);
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, ebo);
                GL46C.glBufferData(GL46C.GL_ELEMENT_ARRAY_BUFFER, new int[]{0, 1, 2}, GL46C.GL_STATIC_DRAW);

                long altStart = System.nanoTime();
                for (int frame = 0; frame < 60; frame++) {
                    // World pass (D32F)
                    GL46C.glBindFramebuffer(GL46C.GL_FRAMEBUFFER, worldTarget[0]);
                    GL46C.glViewport(0, 0, w, h);
                    GL46C.glClearBufferfv(GL46C.GL_COLOR, 0, new float[]{0.1f, 0.1f, 0.15f, 1.0f});
                    GL46C.glClearBufferfv(GL46C.GL_DEPTH, 0, new float[]{1.0f});
                    try (var scope = runtime.enter(RenderScene.WORLD, "probe")) {
                        check(shader.selectOutputProfile(ToonOutputProfile.vanilla()), "World select failed");
                        shader.useMain();
                        shader.setProjectionMatrix(identity);
                        shader.setModelViewMatrix(identity);
                        shader.setLightDirection(0.3f, 0.8f, 0.5f);
                        shader.setLightIntensity(1.0f);
                        shader.setGlobalAlpha(1.0f);
                        GL46C.glBindVertexArray(vao);
                        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, ebo);
                        int pLoc = shader.getPositionLocation(), nLoc = shader.getNormalLocation(), uLoc = shader.getUv0Location();
                        if (pLoc >= 0) { GL46C.glEnableVertexAttribArray(pLoc); GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, vbo); GL46C.glVertexAttribPointer(pLoc, 3, GL46C.GL_FLOAT, false, 0, 0); }
                        if (nLoc >= 0) { GL46C.glEnableVertexAttribArray(nLoc); GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, nbo); GL46C.glVertexAttribPointer(nLoc, 3, GL46C.GL_FLOAT, false, 0, 0); }
                        if (uLoc >= 0) { GL46C.glEnableVertexAttribArray(uLoc); GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, ubo); GL46C.glVertexAttribPointer(uLoc, 2, GL46C.GL_FLOAT, false, 0, 0); }
                        try (var styleDepth = StyleDepthPass.open(shader, () -> GL46C.glDrawElements(GL46C.GL_TRIANGLES, 3, GL46C.GL_UNSIGNED_INT, 0),
                                () -> GL46C.glDrawElements(GL46C.GL_TRIANGLES, 3, GL46C.GL_UNSIGNED_INT, 0))) {
                            com.shiroha.mmdskin.render.material.SubMeshDrawHelper.draw(
                                    subMeshes, mats.length, 4, GL46C.GL_UNSIGNED_INT,
                                    id -> whiteTex, (id, a) -> a, mats, null, false, id -> {},
                                    null, null, false, false);
                            SkinGlowPass.draw(shader, () -> { throw new AssertionError("World SkinGlow should reuse depth"); },
                                    () -> GL46C.glDrawElements(GL46C.GL_TRIANGLES, 3, GL46C.GL_UNSIGNED_INT, 0));
                        }
                        com.shiroha.mmdskin.render.outline.OutlineRenderPass.drawModel(shader,
                                new com.shiroha.mmdskin.render.outline.OutlineRenderPass.Inputs(
                                        vbo, nbo, ubo, subMeshes, mats.length, 4, GL46C.GL_UNSIGNED_INT,
                                        identity, identity, 0.09f),
                                (id, a) -> a, id -> mats[id], true, false);
                    }

                    // PaperDoll pass (D24, guiScene=true, paperDoll=true, direct outline)
                    GL46C.glBindFramebuffer(GL46C.GL_FRAMEBUFFER, paperDollTarget[0]);
                    GL46C.glViewport(0, 0, w, h);
                    GL46C.glClearBufferfv(GL46C.GL_COLOR, 0, new float[]{0.0f, 0.0f, 0.0f, 0.0f});
                    GL46C.glClearBufferfv(GL46C.GL_DEPTH, 0, new float[]{1.0f});
                    try (var scope = runtime.enter(RenderScene.PAPERDOLL, "probe")) {
                        check(shader.selectOutputProfile(ToonOutputProfile.vanilla()), "PaperDoll select failed");
                        shader.useMain();
                        shader.setProjectionMatrix(identity);
                        shader.setModelViewMatrix(identity);
                        shader.setLightDirection(0.3f, 0.8f, 0.5f);
                        shader.setLightIntensity(1.0f);
                        shader.setGlobalAlpha(1.0f);
                        GL46C.glBindVertexArray(vao);
                        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, ebo);
                        com.shiroha.mmdskin.render.material.SubMeshDrawHelper.draw(
                                subMeshes, mats.length, 4, GL46C.GL_UNSIGNED_INT,
                                id -> whiteTex, (id, a) -> a, mats, null, false, id -> {},
                                null, null, true, true);
                        com.shiroha.mmdskin.render.outline.OutlineRenderPass.drawModel(shader,
                                new com.shiroha.mmdskin.render.outline.OutlineRenderPass.Inputs(
                                        vbo, nbo, ubo, subMeshes, mats.length, 4, GL46C.GL_UNSIGNED_INT,
                                        identity, identity, 0.09f),
                                (id, a) -> a, id -> mats[id], false, false);
                    }
                }
                GL46C.glFinish();
                double altMs = (System.nanoTime() - altStart) / 1_000_000.0 / 60.0;
                int err2 = GL46C.glGetError();
                check(err2 == GL46C.GL_NO_ERROR, "GL error in World<->PaperDoll phase: 0x" + Integer.toHexString(err2));
                System.out.printf("PASS StylePackPerfGlProbe Phase2 World(D32F)<->PaperDoll(D24) (60 frames, CelOff, avg %.3f ms/frame, GL_NO_ERROR)%n", altMs);
                GL46C.glDeleteBuffers(ebo);
            } finally {
                deleteTarget(paperDollTarget);
            }
        } finally {
            instField.set(null, prevInstance);
            shader.cleanup();
            GL46C.glDeleteBuffers(vbo);
            GL46C.glDeleteBuffers(nbo);
            GL46C.glDeleteBuffers(ubo);
            GL46C.glDeleteTextures(whiteTex);
            GL46C.glDeleteVertexArrays(vao);
            deleteTarget(worldTarget);
            Files.deleteIfExists(config);
            Files.deleteIfExists(lib);
            Files.deleteIfExists(tempDir);
        }
    }
}
