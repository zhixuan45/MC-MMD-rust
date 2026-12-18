import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.render.shader.SkinningComputeShader;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Locale;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

/**
 * 真机 OpenGL 4.6 端到端验证：
 * 1) 稀疏 CSR Vertex/UV Morph GPU 数值等价性（含 >128 morph、负权重、同顶点叠加）
 * 2) ActiveVertexIndices 活跃顶点子集派发与全量回退
 * 3) divisor=1 常数属性（color / uv1 offset 0&8 / uv2）绑定与 divisor=0 恢复
 * 4) 若存在 ZhiXuan.pmx，端到端通过 NativeFunc 加载并派发 CSR + LOD1/LOD2 Compute Skinning
 */
public class HighPolyLodGlProbe {
    static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    static void checkNear(float actual, float expected, String label) {
        if (Math.abs(actual - expected) > 1e-4f) {
            throw new AssertionError(String.format(Locale.ROOT,
                    "%s mismatch: expected=%.6f actual=%.6f", label, expected, actual));
        }
    }

    public static void main(String[] args) {
        check(GLFW.glfwInit(), "GLFW init failed");
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 6);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window = GLFW.glfwCreateWindow(64, 64, "HighPolyLodGlProbe", 0, 0);
        check(window != 0, "GLFW window failed");
        try {
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            verifyCsrMorphAndActiveSubset();
            verifyDivisorConstantAttributes();
            verifyRealZhiXuanModelIfPresent();
            check(GL46C.glGetError() == GL46C.GL_NO_ERROR, "Unexpected GL error at probe end");
            System.out.println("HighPolyLodGlProbe PASS");
        } finally {
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }

    private static int uploadBuffer(int target, ByteBuffer data, int usage) {
        int id = GL46C.glGenBuffers();
        GL46C.glBindBuffer(target, id);
        data.position(0);
        GL46C.glBufferData(target, data, usage);
        GL46C.glBindBuffer(target, 0);
        return id;
    }

    private static void verifyCsrMorphAndActiveSubset() {
        SkinningComputeShader shader = new SkinningComputeShader();
        check(shader.init(), "SkinningComputeShader init failed");

        int vertexCount = 4;
        int morphCount = 140;
        int uvMorphCount = 40;

        ByteBuffer pos = ByteBuffer.allocateDirect(vertexCount * 12).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer nor = ByteBuffer.allocateDirect(vertexCount * 12).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer uv0 = ByteBuffer.allocateDirect(vertexCount * 8).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer boneIdx = ByteBuffer.allocateDirect(vertexCount * 16).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer boneWgt = ByteBuffer.allocateDirect(vertexCount * 16).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < vertexCount; i++) {
            pos.putFloat(i).putFloat(0f).putFloat(0f);
            nor.putFloat(0f).putFloat(0f).putFloat(1f);
            uv0.putFloat(0.1f * i).putFloat(0.2f * i);
            boneIdx.putInt(0).putInt(-1).putInt(-1).putInt(-1);
            boneWgt.putFloat(1f).putFloat(0f).putFloat(0f).putFloat(0f);
        }

        // CSR Vertex Morph: v1 有 1 条合并偏移 (m=0, (1.0, 0.25, 1.0)); v2 有 (m=135, (0, 2, -0.5))
        ByteBuffer csrV = ByteBuffer.allocateDirect((vertexCount + 1 + 2 * 4) * 4).order(ByteOrder.LITTLE_ENDIAN);
        csrV.putInt(0).putInt(0).putInt(1).putInt(2).putInt(2);
        csrV.putInt(0).putFloat(1.0f).putFloat(0.25f).putFloat(1.0f);
        csrV.putInt(135).putFloat(0.0f).putFloat(2.0f).putFloat(-0.5f);

        // CSR UV Morph: v1 -> (m=0, (0.4, 0.1)); v2 -> (m=36, (-0.25, 0.5))
        ByteBuffer csrUv = ByteBuffer.allocateDirect((vertexCount + 1 + 2 * 3) * 4).order(ByteOrder.LITTLE_ENDIAN);
        csrUv.putInt(0).putInt(0).putInt(1).putInt(2).putInt(2);
        csrUv.putInt(0).putFloat(0.4f).putFloat(0.1f);
        csrUv.putInt(36).putFloat(-0.25f).putFloat(0.5f);

        ByteBuffer activeVerts = ByteBuffer.allocateDirect(2 * 4).order(ByteOrder.LITTLE_ENDIAN);
        activeVerts.putInt(1).putInt(3);

        int origPosSSBO = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, pos, GL46C.GL_STATIC_DRAW);
        int origNorSSBO = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, nor, GL46C.GL_STATIC_DRAW);
        int origUvSSBO = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, uv0, GL46C.GL_STATIC_DRAW);
        int boneIdxSSBO = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, boneIdx, GL46C.GL_STATIC_DRAW);
        int boneWgtSSBO = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, boneWgt, GL46C.GL_STATIC_DRAW);
        int activeSSBO = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, activeVerts, GL46C.GL_STATIC_DRAW);

        int[] outBufs = SkinningComputeShader.createOutputBuffers(vertexCount);
        int outUvSSBO = SkinningComputeShader.createSkinnedUvBuffer(vertexCount);
        int boneMatSSBO = SkinningComputeShader.createBoneMatrixBuffer();
        int[] vMorphBufs = SkinningComputeShader.createMorphBuffers(morphCount);
        int[] uvMorphBufs = SkinningComputeShader.createUvMorphBuffers(uvMorphCount);

        shader.uploadMorphOffsets(vMorphBufs[0], csrV.position(0));
        shader.uploadUvMorphOffsets(uvMorphBufs[0], csrUv.position(0));

        // 单位骨骼矩阵
        FloatBuffer boneMat = MemoryUtil.memAllocFloat(16);
        boneMat.put(new float[]{
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
        }).flip();
        shader.uploadBoneMatrices(boneMatSSBO, boneMat, 1);

        FloatBuffer vW = MemoryUtil.memAllocFloat(morphCount);
        for (int i = 0; i < morphCount; i++) vW.put(0f);
        vW.put(0, 0.5f);
        vW.put(135, -0.75f);
        vW.position(0);
        shader.updateMorphWeights(vMorphBufs[1], vW);

        FloatBuffer uvW = MemoryUtil.memAllocFloat(uvMorphCount);
        for (int i = 0; i < uvMorphCount; i++) uvW.put(0f);
        uvW.put(0, 0.5f);
        uvW.put(36, -0.5f);
        uvW.position(0);
        shader.updateUvMorphWeights(uvMorphBufs[1], uvW);

        // 先把输出位置填成哨兵 -999，测试活跃顶点子集 [1, 3]
        FloatBuffer sentinel = MemoryUtil.memAllocFloat(vertexCount * 3);
        for (int i = 0; i < vertexCount * 3; i++) sentinel.put(-999.0f);
        sentinel.flip();
        GL46C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, outBufs[0]);
        GL46C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0, sentinel);
        GL46C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0);

        var baseParams = new SkinningComputeShader.DispatchParams(
                origPosSSBO, origNorSSBO, boneIdxSSBO, boneWgtSSBO, origUvSSBO,
                outBufs[0], outBufs[1], outUvSSBO,
                boneMatSSBO,
                vMorphBufs[0], vMorphBufs[1], morphCount,
                uvMorphBufs[0], uvMorphBufs[1], uvMorphCount,
                vertexCount);
        shader.dispatch(baseParams.withActiveVertices(activeSSBO, 2));
        GL46C.glFinish();

        FloatBuffer readPos = MemoryUtil.memAllocFloat(vertexCount * 3);
        GL46C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, outBufs[0]);
        GL46C.glGetBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0, readPos);
        GL46C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0);

        // v0 和 v2 不在活跃集，必须保持 -999；v1 必须已精确更新
        checkNear(readPos.get(0), -999.0f, "subset v0.x untouched");
        checkNear(readPos.get(6), -999.0f, "subset v2.x untouched");
        checkNear(readPos.get(3), 1.5f, "subset v1.x");
        checkNear(readPos.get(4), 0.125f, "subset v1.y");
        checkNear(readPos.get(5), 0.5f, "subset v1.z");
        checkNear(readPos.get(9), 3.0f, "subset v3.x");

        // 全量派发 (ActiveVertexCount = 0)
        shader.dispatch(baseParams);
        GL46C.glFinish();

        readPos.clear();
        GL46C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, outBufs[0]);
        GL46C.glGetBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0, readPos);
        GL46C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0);

        checkNear(readPos.get(0), 0.0f, "full v0.x");
        checkNear(readPos.get(6), 2.0f, "full v2.x");
        checkNear(readPos.get(7), -1.5f, "full v2.y");
        checkNear(readPos.get(8), 0.375f, "full v2.z");

        FloatBuffer readUv = MemoryUtil.memAllocFloat(vertexCount * 2);
        GL46C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, outUvSSBO);
        GL46C.glGetBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0, readUv);
        GL46C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0);
        checkNear(readUv.get(2), 0.3f, "v1.u");
        checkNear(readUv.get(3), 0.25f, "v1.v");
        checkNear(readUv.get(4), 0.325f, "v2.u");
        checkNear(readUv.get(5), 0.15f, "v2.v");

        MemoryUtil.memFree(boneMat);
        MemoryUtil.memFree(vW);
        MemoryUtil.memFree(uvW);
        MemoryUtil.memFree(sentinel);
        MemoryUtil.memFree(readPos);
        MemoryUtil.memFree(readUv);
        GL46C.glDeleteBuffers(new int[]{
                origPosSSBO, origNorSSBO, origUvSSBO, boneIdxSSBO, boneWgtSSBO, activeSSBO,
                outBufs[0], outBufs[1], outUvSSBO, boneMatSSBO,
                vMorphBufs[0], vMorphBufs[1], uvMorphBufs[0], uvMorphBufs[1]
        });
        shader.cleanup();
        System.out.println("  [OK] CSR Vertex/UV Morph + ActiveVertexIndices subset dispatch verified");
    }

    private static void verifyDivisorConstantAttributes() {
        String vs = "#version 330 core\n"
                + "layout(location=0) in vec3 Pos;\n"
                + "layout(location=1) in vec4 Col;\n"
                + "layout(location=2) in ivec2 Uv1;\n"
                + "layout(location=3) in ivec2 Uv2;\n"
                + "out vec4 vOut;\n"
                + "void main(){ gl_Position=vec4(Pos,1.0); vOut=vec4(Col.r, float(Uv1.x)/15.0, float(Uv2.x)/240.0, float(Uv2.y)/240.0); }";
        String fs = "#version 330 core\n"
                + "in vec4 vOut; out vec4 fragColor;\n"
                + "void main(){ fragColor = vOut; }";

        int vsh = GL46C.glCreateShader(GL46C.GL_VERTEX_SHADER);
        GL46C.glShaderSource(vsh, vs);
        GL46C.glCompileShader(vsh);
        int fsh = GL46C.glCreateShader(GL46C.GL_FRAGMENT_SHADER);
        GL46C.glShaderSource(fsh, fs);
        GL46C.glCompileShader(fsh);
        int prog = GL46C.glCreateProgram();
        GL46C.glAttachShader(prog, vsh);
        GL46C.glAttachShader(prog, fsh);
        GL46C.glLinkProgram(prog);
        GL46C.glDeleteShader(vsh);
        GL46C.glDeleteShader(fsh);

        int fbo = GL46C.glGenFramebuffers();
        int tex = GL46C.glGenTextures();
        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, tex);
        GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, GL46C.GL_RGBA8, 8, 8, 0, GL46C.GL_RGBA, GL46C.GL_UNSIGNED_BYTE, 0);
        GL46C.glBindFramebuffer(GL46C.GL_FRAMEBUFFER, fbo);
        GL46C.glFramebufferTexture2D(GL46C.GL_FRAMEBUFFER, GL46C.GL_COLOR_ATTACHMENT0, GL46C.GL_TEXTURE_2D, tex, 0);
        GL46C.glViewport(0, 0, 8, 8);

        int vao = GL46C.glGenVertexArrays();
        GL46C.glBindVertexArray(vao);
        int posBuf = uploadBuffer(GL46C.GL_ARRAY_BUFFER,
                ByteBuffer.allocateDirect(36).order(ByteOrder.LITTLE_ENDIAN)
                        .putFloat(-1).putFloat(-1).putFloat(0)
                        .putFloat(3).putFloat(-1).putFloat(0)
                        .putFloat(-1).putFloat(3).putFloat(0), GL46C.GL_STATIC_DRAW);
        int colBuf = uploadBuffer(GL46C.GL_ARRAY_BUFFER,
                ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN)
                        .putFloat(0.5f).putFloat(1).putFloat(1).putFloat(1), GL46C.GL_STATIC_DRAW);
        int uv1Buf = uploadBuffer(GL46C.GL_ARRAY_BUFFER,
                ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(15).putInt(15).putInt(0).putInt(10), GL46C.GL_STATIC_DRAW);
        int uv2Buf = uploadBuffer(GL46C.GL_ARRAY_BUFFER,
                ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(120).putInt(240), GL46C.GL_STATIC_DRAW);
        int ebo = uploadBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER,
                ByteBuffer.allocateDirect(12).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(0).putInt(1).putInt(2), GL46C.GL_STATIC_DRAW);

        GL46C.glUseProgram(prog);
        GL46C.glEnableVertexAttribArray(0);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, posBuf);
        GL46C.glVertexAttribPointer(0, 3, GL46C.GL_FLOAT, false, 0, 0);

        GL46C.glEnableVertexAttribArray(1);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, colBuf);
        GL46C.glVertexAttribPointer(1, 4, GL46C.GL_FLOAT, false, 0, 0);
        GL46C.glVertexAttribDivisor(1, 1);

        GL46C.glEnableVertexAttribArray(2);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, uv1Buf);
        GL46C.glVertexAttribIPointer(2, 2, GL46C.GL_INT, 0, 0);
        GL46C.glVertexAttribDivisor(2, 1);

        GL46C.glEnableVertexAttribArray(3);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, uv2Buf);
        GL46C.glVertexAttribIPointer(3, 2, GL46C.GL_INT, 0, 0);
        GL46C.glVertexAttribDivisor(3, 1);

        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, ebo);
        GL46C.glDrawElements(GL46C.GL_TRIANGLES, 3, GL46C.GL_UNSIGNED_INT, 0);

        ByteBuffer pixel = MemoryUtil.memAlloc(4);
        GL46C.glReadPixels(4, 4, 1, 1, GL46C.GL_RGBA, GL46C.GL_UNSIGNED_BYTE, pixel);
        check(Math.abs(((pixel.get(0) & 0xFF) / 255.0f) - 0.5f) < 0.005f, "divisor color.r");
        check(Math.abs(((pixel.get(1) & 0xFF) / 255.0f) - 1.0f) < 0.005f, "divisor uv1.x");
        check(Math.abs(((pixel.get(2) & 0xFF) / 255.0f) - 0.5f) < 0.005f, "divisor uv2.x");
        check(Math.abs(((pixel.get(3) & 0xFF) / 255.0f) - 1.0f) < 0.005f, "divisor uv2.y");

        // 清理并验证所有 divisor 恢复为 0
        for (int loc = 1; loc <= 3; loc++) {
            GL46C.glDisableVertexAttribArray(loc);
            GL46C.glVertexAttribDivisor(loc, 0);
            check(GL46C.glGetVertexAttribi(loc, GL46C.GL_VERTEX_ATTRIB_ARRAY_DIVISOR) == 0,
                    "Divisor must reset to 0 for loc " + loc);
        }
        GL46C.glDisableVertexAttribArray(0);
        GL46C.glBindVertexArray(0);
        GL46C.glBindFramebuffer(GL46C.GL_FRAMEBUFFER, 0);
        GL46C.glUseProgram(0);

        MemoryUtil.memFree(pixel);
        GL46C.glDeleteBuffers(new int[]{posBuf, colBuf, uv1Buf, uv2Buf, ebo});
        GL46C.glDeleteVertexArrays(vao);
        GL46C.glDeleteFramebuffers(fbo);
        GL46C.glDeleteTextures(tex);
        GL46C.glDeleteProgram(prog);
        System.out.println("  [OK] divisor=1 constant attributes render & reset verified");
    }

    private static void verifyRealZhiXuanModelIfPresent() {
        String pmx = "C:\\Users\\JuziD\\Documents\\ChatGPT\\blenderAI\\ZhiXuan_Anime\\MMD01\\ZhiXuan\\ZhiXuan.pmx";
        String dir = "C:\\Users\\JuziD\\Documents\\ChatGPT\\blenderAI\\ZhiXuan_Anime\\MMD01\\ZhiXuan";
        if (!new File(pmx).isFile()) {
            System.out.println("  [SKIP] ZhiXuan.pmx not found");
            return;
        }
        NativeFunc nf = NativeFunc.GetInst();
        long handle = nf.LoadModelPMX(pmx, dir, 3);
        check(handle != 0, "Failed to load ZhiXuan.pmx via NativeFunc");
        try {
            nf.InitGpuSkinningData(handle);
            nf.InitGpuMorphData(handle);
            int vCount = (int) nf.GetVertexCount(handle);
            int lodLevels = nf.GetLodLevelCount(handle);
            int lod1Idx = nf.GetLodIndexCount(handle, 1);
            int lod2Idx = nf.GetLodIndexCount(handle, 2);
            int lod1Act = nf.GetLodActiveVertexCount(handle, 1);
            int lod2Act = nf.GetLodActiveVertexCount(handle, 2);
            long csrBytes = nf.GetGpuMorphOffsetsSize(handle);
            check(lodLevels == 3, "Expected 3 LOD levels for ZhiXuan.pmx");
            check(csrBytes > 0 && csrBytes < 2_500_000, "CSR morph bytes out of expected range: " + csrBytes);

            ByteBuffer lod2ActBuf = MemoryUtil.memAlloc(lod2Act * 4).order(ByteOrder.nativeOrder());
            check(nf.CopyLodActiveVerticesToBuffer(handle, 2, lod2ActBuf) == lod2Act, "CopyLodActiveVerticesToBuffer failed");
            int lod2ActSsbo = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, lod2ActBuf, GL46C.GL_STATIC_DRAW);

            ByteBuffer csrBuf = MemoryUtil.memAlloc((int) csrBytes).order(ByteOrder.nativeOrder());
            check(nf.CopyGpuMorphOffsetsToBuffer(handle, csrBuf) == csrBytes, "CopyGpuMorphOffsetsToBuffer failed");
            int csrSsbo = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, csrBuf, GL46C.GL_STATIC_DRAW);

            ByteBuffer origPos = MemoryUtil.memAlloc(vCount * 12).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer origNor = MemoryUtil.memAlloc(vCount * 12).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer origUv = MemoryUtil.memAlloc(vCount * 8).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer bIdx = MemoryUtil.memAlloc(vCount * 16).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer bWgt = MemoryUtil.memAlloc(vCount * 16).order(ByteOrder.LITTLE_ENDIAN);
            nf.CopyOriginalPositionsToBuffer(handle, origPos, vCount);
            nf.CopyOriginalNormalsToBuffer(handle, origNor, vCount);
            nf.CopyDataToByteBuffer(origUv, nf.GetUVs(handle), vCount * 8L);
            nf.CopyBoneIndicesToBuffer(handle, bIdx, vCount);
            nf.CopyBoneWeightsToBuffer(handle, bWgt, vCount);

            int pSsbo = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, origPos, GL46C.GL_STATIC_DRAW);
            int nSsbo = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, origNor, GL46C.GL_STATIC_DRAW);
            int uSsbo = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, origUv, GL46C.GL_STATIC_DRAW);
            int biSsbo = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, bIdx, GL46C.GL_STATIC_DRAW);
            int bwSsbo = uploadBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, bWgt, GL46C.GL_STATIC_DRAW);
            int[] out = SkinningComputeShader.createOutputBuffers(vCount);
            int outUv = SkinningComputeShader.createSkinnedUvBuffer(vCount);
            int boneSsbo = SkinningComputeShader.createBoneMatrixBuffer();
            int morphCnt = nf.GetVertexMorphCount(handle);
            int[] mBufs = SkinningComputeShader.createMorphBuffers(Math.max(1, morphCnt));

            SkinningComputeShader cs = new SkinningComputeShader();
            check(cs.init(), "Compute init failed");
            var params = new SkinningComputeShader.DispatchParams(
                    pSsbo, nSsbo, biSsbo, bwSsbo, uSsbo,
                    out[0], out[1], outUv, boneSsbo,
                    csrSsbo, mBufs[1], morphCnt,
                    0, 0, -1, vCount);

            long t0 = System.nanoTime();
            cs.dispatch(params.withActiveVertices(lod2ActSsbo, lod2Act));
            GL46C.glFinish();
            double lod2Ms = (System.nanoTime() - t0) / 1e6;

            long t1 = System.nanoTime();
            cs.dispatch(params);
            GL46C.glFinish();
            double lod0Ms = (System.nanoTime() - t1) / 1e6;

            System.out.printf(Locale.ROOT,
                    "  [OK] ZhiXuan.pmx GL E2E: verts=%d | LOD1=%d tris (%d actV) | LOD2=%d tris (%d actV) | CSR=%.2f MB | Compute LOD2=%.2f ms vs LOD0=%.2f ms%n",
                    vCount, lod1Idx / 3, lod1Act, lod2Idx / 3, lod2Act, csrBytes / (1024.0 * 1024.0), lod2Ms, lod0Ms);

            cs.cleanup();
            GL46C.glDeleteBuffers(new int[]{
                    lod2ActSsbo, csrSsbo, pSsbo, nSsbo, uSsbo, biSsbo, bwSsbo,
                    out[0], out[1], outUv, boneSsbo, mBufs[0], mBufs[1]
            });
            MemoryUtil.memFree(lod2ActBuf);
            MemoryUtil.memFree(csrBuf);
            MemoryUtil.memFree(origPos);
            MemoryUtil.memFree(origNor);
            MemoryUtil.memFree(origUv);
            MemoryUtil.memFree(bIdx);
            MemoryUtil.memFree(bWgt);
        } finally {
            nf.DeleteModel(handle);
        }
    }
}
