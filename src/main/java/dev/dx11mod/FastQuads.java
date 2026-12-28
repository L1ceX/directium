package dev.dx11mod;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.dx11mod.backend.TerrainMesh;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import static org.lwjgl.system.MemoryUtil.*;

public final class FastQuads {
    public static volatile boolean ENABLED;
    private static final int[] DIR_NORMAL = new int[6];
    private static final int[] DIR_GROUP = new int[6];
    static {
        reloadFlags();
        for (Direction d : Direction.values()) {
            Vector3fc u = d.getUnitVec3f();
            int packed = packNormal(u.x(), u.y(), u.z());
            DIR_NORMAL[d.ordinal()] = packed;
            DIR_GROUP[d.ordinal()] = TerrainMesh.classifyPackedNormal(packed);
        }
    }

    public static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.fastQuads"));
    }

    private static final class Scratch {
        final Vector3f position = new Vector3f(), normal = new Vector3f();
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private FastQuads() {}

    private static boolean slanted(BakedQuad quad) {
        Vector3fc a = quad.position0(), b = quad.position1(), c = quad.position2(), d = quad.position3();
        return switch (quad.direction().getAxis()) {
            case X -> !TerrainMesh.flat(a.x(), b.x(), c.x(), d.x());
            case Y -> !TerrainMesh.flat(a.y(), b.y(), c.y(), d.y());
            case Z -> !TerrainMesh.flat(a.z(), b.z(), c.z(), d.z());
        };
    }

    public static void putBulkData(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad, float[] brightness,
                                   float r, float g, float b, float a, int[] lightmap, int overlay) {
        Matrix4f matrix = pose.pose();
        int emission = quad.lightEmission();
        if (consumer instanceof VertexBatch batch) {
            if (batch.dx11mod$hasCompactSink()) {
                int alphaByte = (Mth.floor(a * 255.0F) & 0xFF) << 24;
                boolean untinted = r == 1.0F && g == 1.0F && b == 1.0F;
                if ((matrix.properties() & (Matrix4fc.PROPERTY_IDENTITY | Matrix4fc.PROPERTY_TRANSLATION)) != 0) {
                    long ptr = batch.dx11mod$reserveCompactQuad(slanted(quad) ? TerrainMesh.OTHER : DIR_GROUP[quad.direction().ordinal()]);
                    if (ptr != 0L) {
                        float tx = matrix.m30(), ty = matrix.m31(), tz = matrix.m32();
                        writeCompactTranslatedVertex(ptr, quad.position0(), tx, ty, tz, quad.packedUV0(), brightness[0], alphaByte, untinted, r, g, b, emission, lightmap[0]);
                        writeCompactTranslatedVertex(ptr + 16, quad.position1(), tx, ty, tz, quad.packedUV1(), brightness[1], alphaByte, untinted, r, g, b, emission, lightmap[1]);
                        writeCompactTranslatedVertex(ptr + 32, quad.position2(), tx, ty, tz, quad.packedUV2(), brightness[2], alphaByte, untinted, r, g, b, emission, lightmap[2]);
                        writeCompactTranslatedVertex(ptr + 48, quad.position3(), tx, ty, tz, quad.packedUV3(), brightness[3], alphaByte, untinted, r, g, b, emission, lightmap[3]);
                        return;
                    }
                } else {
                    Scratch scratch = SCRATCH.get();
                    Vector3f n = pose.transformNormal(quad.direction().getUnitVec3f(), scratch.normal);
                    int group = slanted(quad) ? TerrainMesh.OTHER : TerrainMesh.classifyPackedNormal(packNormal(n.x(), n.y(), n.z()));
                    long ptr = batch.dx11mod$reserveCompactQuad(group);
                    if (ptr != 0L) {
                        Vector3f p = scratch.position;
                        writeCompactTransformedVertex(ptr, matrix, p, quad.position0(), quad.packedUV0(), brightness[0], alphaByte, untinted, r, g, b, emission, lightmap[0]);
                        writeCompactTransformedVertex(ptr + 16, matrix, p, quad.position1(), quad.packedUV1(), brightness[1], alphaByte, untinted, r, g, b, emission, lightmap[1]);
                        writeCompactTransformedVertex(ptr + 32, matrix, p, quad.position2(), quad.packedUV2(), brightness[2], alphaByte, untinted, r, g, b, emission, lightmap[2]);
                        writeCompactTransformedVertex(ptr + 48, matrix, p, quad.position3(), quad.packedUV3(), brightness[3], alphaByte, untinted, r, g, b, emission, lightmap[3]);
                        return;
                    }
                }
            }
            long ptr = batch.dx11mod$reserveBlockVertices(4);
            if (ptr != 0) {
                int alphaByte = (Mth.floor(a * 255.0F) & 0xFF) << 24;
                boolean untinted = r == 1.0F && g == 1.0F && b == 1.0F;
                if ((matrix.properties() & (Matrix4fc.PROPERTY_IDENTITY | Matrix4fc.PROPERTY_TRANSLATION)) != 0) {
                    float tx = matrix.m30(), ty = matrix.m31(), tz = matrix.m32();
                    int normal = DIR_NORMAL[quad.direction().ordinal()];
                    writeTranslatedVertex(ptr, quad.position0(), tx, ty, tz, quad.packedUV0(), brightness[0], alphaByte, untinted, r, g, b, emission, lightmap[0], normal);
                    writeTranslatedVertex(ptr + 32, quad.position1(), tx, ty, tz, quad.packedUV1(), brightness[1], alphaByte, untinted, r, g, b, emission, lightmap[1], normal);
                    writeTranslatedVertex(ptr + 64, quad.position2(), tx, ty, tz, quad.packedUV2(), brightness[2], alphaByte, untinted, r, g, b, emission, lightmap[2], normal);
                    writeTranslatedVertex(ptr + 96, quad.position3(), tx, ty, tz, quad.packedUV3(), brightness[3], alphaByte, untinted, r, g, b, emission, lightmap[3], normal);
                    return;
                }
                Scratch scratch = SCRATCH.get();
                Vector3f n = pose.transformNormal(quad.direction().getUnitVec3f(), scratch.normal);
                int normal = packNormal(n.x(), n.y(), n.z());
                Vector3f p = scratch.position;
                writeTransformedVertex(ptr, matrix, p, quad.position0(), quad.packedUV0(), brightness[0], alphaByte, untinted, r, g, b, emission, lightmap[0], normal);
                writeTransformedVertex(ptr + 32, matrix, p, quad.position1(), quad.packedUV1(), brightness[1], alphaByte, untinted, r, g, b, emission, lightmap[1], normal);
                writeTransformedVertex(ptr + 64, matrix, p, quad.position2(), quad.packedUV2(), brightness[2], alphaByte, untinted, r, g, b, emission, lightmap[2], normal);
                writeTransformedVertex(ptr + 96, matrix, p, quad.position3(), quad.packedUV3(), brightness[3], alphaByte, untinted, r, g, b, emission, lightmap[3], normal);
                return;
            }
        }
        Scratch scratch = SCRATCH.get();
        Vector3f normal = pose.transformNormal(quad.direction().getUnitVec3f(), scratch.normal);
        float nx = normal.x(), ny = normal.y(), nz = normal.z();
        Vector3f position = scratch.position;
        writeFallback(consumer, matrix, position, quad.position0(), quad.packedUV0(), brightness[0], r, g, b, a, emission, lightmap[0], overlay, nx, ny, nz);
        writeFallback(consumer, matrix, position, quad.position1(), quad.packedUV1(), brightness[1], r, g, b, a, emission, lightmap[1], overlay, nx, ny, nz);
        writeFallback(consumer, matrix, position, quad.position2(), quad.packedUV2(), brightness[2], r, g, b, a, emission, lightmap[2], overlay, nx, ny, nz);
        writeFallback(consumer, matrix, position, quad.position3(), quad.packedUV3(), brightness[3], r, g, b, a, emission, lightmap[3], overlay, nx, ny, nz);
    }

    private static void writeCompactTranslatedVertex(long dst, Vector3fc pos, float tx, float ty, float tz, long uv,
                                                     float shade, int alphaByte, boolean untinted, float r, float g, float b,
                                                     int emission, int light) {
        memPutShort(dst, TerrainMesh.packUnorm16((pos.x() + tx + 8.0F) * 2048.0F));
        memPutShort(dst + 2, TerrainMesh.packUnorm16((pos.y() + ty + 8.0F) * 2048.0F));
        memPutShort(dst + 4, TerrainMesh.packUnorm16((pos.z() + tz + 8.0F) * 2048.0F));
        int l = emission == 0 ? light : LightTexture.lightCoordsWithEmission(light, emission);
        int l0 = clampByte((short) l);
        int l1 = clampByte((short) (l >> 16));
        memPutShort(dst + 6, (short) (l0 | (l1 << 8)));
        memPutInt(dst + 8, packAbgr(alphaByte, untinted, shade, r, g, b));
        memPutShort(dst + 12, TerrainMesh.packUnorm16(UVPair.unpackU(uv) * 65535.0F));
        memPutShort(dst + 14, TerrainMesh.packUnorm16(UVPair.unpackV(uv) * 65535.0F));
    }

    private static void writeCompactTransformedVertex(long dst, Matrix4f matrix, Vector3f scratch, Vector3fc pos, long uv,
                                                      float shade, int alphaByte, boolean untinted, float r, float g, float b,
                                                      int emission, int light) {
        matrix.transformPosition(pos, scratch);
        memPutShort(dst, TerrainMesh.packUnorm16((scratch.x() + 8.0F) * 2048.0F));
        memPutShort(dst + 2, TerrainMesh.packUnorm16((scratch.y() + 8.0F) * 2048.0F));
        memPutShort(dst + 4, TerrainMesh.packUnorm16((scratch.z() + 8.0F) * 2048.0F));
        int l = emission == 0 ? light : LightTexture.lightCoordsWithEmission(light, emission);
        int l0 = clampByte((short) l);
        int l1 = clampByte((short) (l >> 16));
        memPutShort(dst + 6, (short) (l0 | (l1 << 8)));
        memPutInt(dst + 8, packAbgr(alphaByte, untinted, shade, r, g, b));
        memPutShort(dst + 12, TerrainMesh.packUnorm16(UVPair.unpackU(uv) * 65535.0F));
        memPutShort(dst + 14, TerrainMesh.packUnorm16(UVPair.unpackV(uv) * 65535.0F));
    }

    private static int clampByte(int v) {
        return v < 0 ? 0 : Math.min(v, 255);
    }

    private static void writeTranslatedVertex(long dst, Vector3fc pos, float tx, float ty, float tz, long uv,
                                              float shade, int alphaByte, boolean untinted, float r, float g, float b,
                                              int emission, int light, int packedNormal) {
        memPutFloat(dst, pos.x() + tx);
        memPutFloat(dst + 4, pos.y() + ty);
        memPutFloat(dst + 8, pos.z() + tz);
        memPutInt(dst + 12, packAbgr(alphaByte, untinted, shade, r, g, b));
        memPutFloat(dst + 16, UVPair.unpackU(uv));
        memPutFloat(dst + 20, UVPair.unpackV(uv));
        memPutInt(dst + 24, emission == 0 ? light : LightTexture.lightCoordsWithEmission(light, emission));
        memPutInt(dst + 28, packedNormal);
    }

    private static void writeTransformedVertex(long dst, Matrix4f matrix, Vector3f scratch, Vector3fc pos, long uv,
                                               float shade, int alphaByte, boolean untinted, float r, float g, float b,
                                               int emission, int light, int packedNormal) {
        matrix.transformPosition(pos, scratch);
        memPutFloat(dst, scratch.x());
        memPutFloat(dst + 4, scratch.y());
        memPutFloat(dst + 8, scratch.z());
        memPutInt(dst + 12, packAbgr(alphaByte, untinted, shade, r, g, b));
        memPutFloat(dst + 16, UVPair.unpackU(uv));
        memPutFloat(dst + 20, UVPair.unpackV(uv));
        memPutInt(dst + 24, emission == 0 ? light : LightTexture.lightCoordsWithEmission(light, emission));
        memPutInt(dst + 28, packedNormal);
    }

    private static void writeFallback(VertexConsumer consumer, Matrix4f matrix, Vector3f position, Vector3fc pos, long uv,
                                      float shade, float r, float g, float b, float a, int emission, int light,
                                      int overlay, float nx, float ny, float nz) {
        int color = ARGB.colorFromFloat(a, shade * r, shade * g, shade * b);
        int l = emission == 0 ? light : LightTexture.lightCoordsWithEmission(light, emission);
        matrix.transformPosition(pos, position);
        consumer.addVertex(position.x(), position.y(), position.z(), color, UVPair.unpackU(uv), UVPair.unpackV(uv), overlay, l, nx, ny, nz);
    }

    private static int packAbgr(int alphaByte, boolean untinted, float shade, float r, float g, float b) {
        if (untinted) {
            int c = Mth.floor(Mth.clamp(shade, 0.0F, 1.0F) * 255.0F) & 0xFF;
            return alphaByte | (c << 16) | (c << 8) | c;
        }
        int rb = Mth.floor(Mth.clamp(shade * r, 0.0F, 1.0F) * 255.0F) & 0xFF;
        int gb = Mth.floor(Mth.clamp(shade * g, 0.0F, 1.0F) * 255.0F) & 0xFF;
        int bb = Mth.floor(Mth.clamp(shade * b, 0.0F, 1.0F) * 255.0F) & 0xFF;
        return alphaByte | (bb << 16) | (gb << 8) | rb;
    }

    private static int packNormal(float nx, float ny, float nz) {
        int bx = ((byte) (int) (Mth.clamp(nx, -1.0F, 1.0F) * 127.0F)) & 0xFF;
        int by = ((byte) (int) (Mth.clamp(ny, -1.0F, 1.0F) * 127.0F)) & 0xFF;
        int bz = ((byte) (int) (Mth.clamp(nz, -1.0F, 1.0F) * 127.0F)) & 0xFF;
        return (bz << 16) | (by << 8) | bx;
    }
}
