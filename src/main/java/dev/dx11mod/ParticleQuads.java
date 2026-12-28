package dev.dx11mod;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.feature.ParticleFeatureRenderer;
import net.minecraft.client.renderer.state.QuadParticleRenderState;
import org.jspecify.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.system.MemoryUtil.*;

public final class ParticleQuads {
    private static volatile boolean ENABLED;
    static {
        reloadFlags();
    }

    public static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.fastParticles"));
    }

    private static final int VERTEX_BYTES = 28;
    private static @Nullable ByteBuffer buffer;
    private static final Vector4f ONE_COLOR = new Vector4f(1.0F, 1.0F, 1.0F, 1.0F);
    private static final Vector3f ZERO_OFFSET = new Vector3f();
    private static final Matrix4f IDENTITY_MATRIX = new Matrix4f();

    private ParticleQuads() {}

    public static boolean enabled() {
        return ENABLED && DefaultVertexFormat.PARTICLE.getVertexSize() == VERTEX_BYTES;
    }

    public static void releaseBuffer() {
        if (buffer != null) {
            memFree(buffer);
            buffer = null;
        }
    }

    public static QuadParticleRenderState.@Nullable PreparedBuffers prepare(
            Map<SingleQuadParticle.Layer, QuadParticleRenderState.Storage> particles,
            int particleCount,
            ParticleFeatureRenderer.ParticleBufferCache cache,
            @Nullable Map<SingleQuadParticle.Layer, QuadParticleRenderState.PreparedLayer> reusableLayers) {
        if (particleCount == 0) return null;
        int bytes = particleCount * 4 * VERTEX_BYTES;
        if (buffer == null || buffer.capacity() < bytes) {
            int nextCap = Math.max(bytes, buffer == null ? 0 : buffer.capacity() * 2);
            ByteBuffer next = memAlloc(nextCap);
            if (buffer != null) memFree(buffer);
            buffer = next;
        }
        long p = memAddress(buffer);
        Map<SingleQuadParticle.Layer, QuadParticleRenderState.PreparedLayer> layers;
        if (reusableLayers != null) {
            reusableLayers.clear();
            layers = reusableLayers;
        } else {
            layers = new HashMap<>(Math.max(4, particles.size() * 2));
        }
        int vertices = 0;
        for (Map.Entry<SingleQuadParticle.Layer, QuadParticleRenderState.Storage> entry : particles.entrySet()) {
            QuadParticleRenderState.Storage storage = entry.getValue();
            int count = storage.currentParticleIndex;
            if (count <= 0) continue;
            float[] f = storage.floatValues;
            int[] ints = storage.intValues;
            for (int i = 0, o = 0, io = 0; i < count; i++, o += 12, io += 2) {
                float x = f[o], y = f[o + 1], z = f[o + 2];
                float qx = f[o + 3], qy = f[o + 4], qz = f[o + 5], qw = f[o + 6];
                float size = f[o + 7];
                float u0 = f[o + 8], u1 = f[o + 9], v0 = f[o + 10], v1 = f[o + 11];
                float qxx = qx * qx, qyy = qy * qy, qzz = qz * qz, qww = qw * qw;
                float qxy = qx * qy, qxz = qx * qz, qyz = qy * qz;
                float qwx = qw * qx, qwy = qw * qy, qwz = qw * qz;
                float s2 = size + size;
                float xx = (qww + qxx - qyy - qzz) * size;
                float xy = (qxy + qwz) * s2;
                float xz = (qxz - qwy) * s2;
                float yx = (qxy - qwz) * s2;
                float yy = (qww - qxx + qyy - qzz) * size;
                float yz = (qyz + qwx) * s2;
                int argb = ints[io];
                int color = (argb & 0xFF00FF00) | ((argb & 0xFF) << 16) | ((argb >>> 16) & 0xFF);
                int light = ints[io + 1];
                p = vertex(p, x + xx - yx, y + xy - yy, z + xz - yz, u1, v1, color, light);
                p = vertex(p, x + xx + yx, y + xy + yy, z + xz + yz, u1, v0, color, light);
                p = vertex(p, x - xx + yx, y - xy + yy, z - xz + yz, u0, v0, color, light);
                p = vertex(p, x - xx - yx, y - xy - yy, z - xz - yz, u0, v1, color, light);
            }
            layers.put(entry.getKey(), new QuadParticleRenderState.PreparedLayer(vertices, count * 6));
            vertices += count * 4;
        }
        buffer.limit(bytes).position(0);
        cache.write(buffer);
        buffer.clear();
        int indexCount = particleCount * 6;
        RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS).getBuffer(indexCount);
        GpuBufferSlice transforms = RenderSystem.getDynamicUniforms()
                .writeTransform(RenderSystem.getModelViewMatrix(), ONE_COLOR, ZERO_OFFSET, IDENTITY_MATRIX);
        return new QuadParticleRenderState.PreparedBuffers(indexCount, transforms, layers);
    }

    private static long vertex(long p, float x, float y, float z, float u, float v, int abgr, int light) {
        memPutFloat(p, x);
        memPutFloat(p + 4, y);
        memPutFloat(p + 8, z);
        memPutFloat(p + 12, u);
        memPutFloat(p + 16, v);
        memPutInt(p + 20, abgr);
        memPutInt(p + 24, light);
        return p + VERTEX_BYTES;
    }
}
