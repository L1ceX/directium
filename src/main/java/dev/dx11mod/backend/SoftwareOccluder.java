package dev.dx11mod.backend;

import dev.dx11mod.DX11Mod;
import org.joml.Matrix4f;

import java.util.Arrays;

import static org.lwjgl.system.MemoryUtil.*;

public final class SoftwareOccluder {
    static volatile boolean ENABLED;
    static volatile boolean FOR_PACKS;
    static final boolean SHOW_HIDDEN = Boolean.getBoolean("dx11mod.swOccShow");
    static {
        reloadFlags();
    }

    static void reloadFlags() {
        ENABLED = Boolean.getBoolean("dx11mod.swOcc");
        FOR_PACKS = !"false".equalsIgnoreCase(System.getProperty("dx11mod.swOcc"));
    }

    private static final int W = 96;
    private static final int H = 54;
    private static final float HALF_W = W * 0.5f;
    private static final float HALF_H = H * 0.5f;
    private static final float CLEAR_W = 1e9f;
    private static final float DEPTH_MARGIN = 1.5f;
    private static final double MIN_CULL_DIST_SQ = 32.0 * 32.0;

    private static final float EDGE_SLACK = 0.05f;

    private final float[] depth = new float[W * H];
    private final long[] partMask = new long[W * H];
    private final float[] partW = new float[W * H];
    private final Matrix4f mv = new Matrix4f();
    private final Matrix4f proj = new Matrix4f();
    private final Matrix4f vp = new Matrix4f();
    private final Matrix4f cachedVp = new Matrix4f();
    private boolean hasCachedVp;

    private float m00, m01, m03;
    private float m10, m11, m13;
    private float m20, m21, m23;
    private float m30, m31, m33;
    private double camX, camY, camZ;
    private boolean anyRasterized;

    private final float[] sx = new float[8];
    private final float[] sy = new float[8];
    private final float[] sw = new float[8];

    static long statTested, statCulled, statRasterized;

    boolean prepareVp(long frameAddr, long projAddr, double x, double y, double z) {
        readMatrix(mv, frameAddr);
        readMatrix(proj, projAddr);
        vp.set(proj).mul(mv);
        if (!hasCachedVp) return true;
        if (Math.abs(x - camX) + Math.abs(y - camY) + Math.abs(z - camZ) > 0.02) return true;
        return Math.abs(vp.m00() - cachedVp.m00()) > 2e-4f
                || Math.abs(vp.m01() - cachedVp.m01()) > 2e-4f
                || Math.abs(vp.m02() - cachedVp.m02()) > 2e-4f
                || Math.abs(vp.m10() - cachedVp.m10()) > 2e-4f
                || Math.abs(vp.m11() - cachedVp.m11()) > 2e-4f
                || Math.abs(vp.m12() - cachedVp.m12()) > 2e-4f
                || Math.abs(vp.m20() - cachedVp.m20()) > 2e-4f
                || Math.abs(vp.m21() - cachedVp.m21()) > 2e-4f
                || Math.abs(vp.m22() - cachedVp.m22()) > 2e-4f;
    }

    void begin(double camX, double camY, double camZ) {
        cachedVp.set(vp);
        hasCachedVp = true;
        this.camX = camX;
        this.camY = camY;
        this.camZ = camZ;
        m00 = (vp.m00() + vp.m03()) * HALF_W;
        m10 = (vp.m10() + vp.m13()) * HALF_W;
        m20 = (vp.m20() + vp.m23()) * HALF_W;
        m30 = (vp.m30() + vp.m33()) * HALF_W;

        m01 = (vp.m01() + vp.m03()) * HALF_H;
        m11 = (vp.m11() + vp.m13()) * HALF_H;
        m21 = (vp.m21() + vp.m23()) * HALF_H;
        m31 = (vp.m31() + vp.m33()) * HALF_H;

        m03 = vp.m03();
        m13 = vp.m13();
        m23 = vp.m23();
        m33 = vp.m33();

        Arrays.fill(depth, CLEAR_W);
        Arrays.fill(partMask, 0L);
        Arrays.fill(partW, 0f);
        anyRasterized = false;
    }

    boolean isOccluded(int ox, int oy, int oz, double distSq) {
        if (!anyRasterized || distSq < MIN_CULL_DIST_SQ) return false;
        statTested++;

        float rx0 = (float) (ox - camX);
        float ry0 = (float) (oy - camY);
        float rz0 = (float) (oz - camZ);

        float c000x = m00 * rx0 + m10 * ry0 + m20 * rz0 + m30;
        float c000y = m01 * rx0 + m11 * ry0 + m21 * rz0 + m31;
        float c000w = m03 * rx0 + m13 * ry0 + m23 * rz0 + m33;

        float dxX = m00 * 16.0f, dxY = m01 * 16.0f, dxW = m03 * 16.0f;
        float dyX = m10 * 16.0f, dyY = m11 * 16.0f, dyW = m13 * 16.0f;
        float dzX = m20 * 16.0f, dzY = m21 * 16.0f, dzW = m23 * 16.0f;

        float minX = 1e9f, maxX = -1e9f, minY = 1e9f, maxY = -1e9f, minW = 1e9f;

        for (int i = 0; i < 8; i++) {
            float cx = c000x + ((i & 1) != 0 ? dxX : 0f) + ((i & 2) != 0 ? dyX : 0f) + ((i & 4) != 0 ? dzX : 0f);
            float cy = c000y + ((i & 1) != 0 ? dxY : 0f) + ((i & 2) != 0 ? dyY : 0f) + ((i & 4) != 0 ? dzY : 0f);
            float cw = c000w + ((i & 1) != 0 ? dxW : 0f) + ((i & 2) != 0 ? dyW : 0f) + ((i & 4) != 0 ? dzW : 0f);
            if (cw <= 0.25f) return false;
            float invW = 1.0f / cw;
            float gx = cx * invW;
            float gy = cy * invW;
            if (gx < minX) minX = gx;
            if (gx > maxX) maxX = gx;
            if (gy < minY) minY = gy;
            if (gy > maxY) maxY = gy;
            if (cw < minW) minW = cw;
        }

        if (maxX < 0f || minX >= W || maxY < 0f || minY >= H) return false;

        int ix0 = Math.max(0, (int) Math.floor(minX - 0.1f));
        int ix1 = Math.min(W - 1, (int) Math.floor(maxX + 0.1f));
        int iy0 = Math.max(0, (int) Math.floor(minY - 0.1f));
        int iy1 = Math.min(H - 1, (int) Math.floor(maxY + 0.1f));

        float testW = minW - DEPTH_MARGIN;
        float[] d = depth;
        for (int y = iy0; y <= iy1; y++) {
            int row = y * W;
            for (int x = ix0; x <= ix1; x++) {
                if (d[row + x] >= testW) return false;
            }
        }
        statCulled++;
        return true;
    }

    void rasterizeOccluder(int ox, int oy, int oz, int packedBox) {
        if (packedBox == 0) return;
        int bx0 = packedBox & 15;
        int by0 = (packedBox >>> 4) & 15;
        int bz0 = (packedBox >>> 8) & 15;
        int bw = ((packedBox >>> 12) & 15) + 1;
        int bh = ((packedBox >>> 16) & 15) + 1;
        int bd = ((packedBox >>> 20) & 15) + 1;

        float rx0 = (float) (ox + bx0 - camX);
        float ry0 = (float) (oy + by0 - camY);
        float rz0 = (float) (oz + bz0 - camZ);
        float rx1 = rx0 + bw;
        float ry1 = ry0 + bh;
        float rz1 = rz0 + bd;

        if (rx0 <= 0f && rx1 >= 0f && ry0 <= 0f && ry1 >= 0f && rz0 <= 0f && rz1 >= 0f) return;

        float c000x = m00 * rx0 + m10 * ry0 + m20 * rz0 + m30;
        float c000y = m01 * rx0 + m11 * ry0 + m21 * rz0 + m31;
        float c000w = m03 * rx0 + m13 * ry0 + m23 * rz0 + m33;

        float dxX = m00 * bw, dxY = m01 * bw, dxW = m03 * bw;
        float dyX = m10 * bh, dyY = m11 * bh, dyW = m13 * bh;
        float dzX = m20 * bd, dzY = m21 * bd, dzW = m23 * bd;

        float[] px = sx, py = sy, pw = sw;
        for (int i = 0; i < 8; i++) {
            float cw = c000w + ((i & 1) != 0 ? dxW : 0f) + ((i & 2) != 0 ? dyW : 0f) + ((i & 4) != 0 ? dzW : 0f);
            pw[i] = cw;
            if (cw > 0.25f) {
                float cx = c000x + ((i & 1) != 0 ? dxX : 0f) + ((i & 2) != 0 ? dyX : 0f) + ((i & 4) != 0 ? dzX : 0f);
                float cy = c000y + ((i & 1) != 0 ? dxY : 0f) + ((i & 2) != 0 ? dyY : 0f) + ((i & 4) != 0 ? dzY : 0f);
                float invW = 1.0f / cw;
                px[i] = cx * invW;
                py[i] = cy * invW;
            }
        }

        boolean didAny = false;
        if (ry1 < 0f) didAny |= rasterizeQuad(2, 6, 7, 3);
        else if (ry0 > 0f) didAny |= rasterizeQuad(0, 1, 5, 4);
        if (rx1 < 0f) didAny |= rasterizeQuad(1, 3, 7, 5);
        else if (rx0 > 0f) didAny |= rasterizeQuad(0, 4, 6, 2);
        if (rz1 < 0f) didAny |= rasterizeQuad(4, 5, 7, 6);
        else if (rz0 > 0f) didAny |= rasterizeQuad(0, 2, 3, 1);

        if (didAny) {
            anyRasterized = true;
            statRasterized++;
        }
    }

    private boolean rasterizeQuad(int i0, int i1, int i2, int i3) {
        float w0 = sw[i0], w1 = sw[i1], w2 = sw[i2], w3 = sw[i3];
        if (w0 <= 0.5f || w1 <= 0.5f || w2 <= 0.5f || w3 <= 0.5f) return false;

        float x0 = sx[i0], y0 = sy[i0];
        float x1 = sx[i1], y1 = sy[i1];
        float x2 = sx[i2], y2 = sy[i2];
        float x3 = sx[i3], y3 = sy[i3];

        float area = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
        if (Math.abs(area) < 0.5f) return false;
        if (area < 0f) {
            float tx = x1, ty = y1;
            x1 = x3; y1 = y3;
            x3 = tx; y3 = ty;
        }

        float fMinX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
        float fMaxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
        float fMinY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
        float fMaxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
        int minX = Math.max(0, (int) Math.floor(fMinX));
        int maxX = Math.min(W - 1, (int) Math.floor(fMaxX));
        int minY = Math.max(0, (int) Math.floor(fMinY));
        int maxY = Math.min(H - 1, (int) Math.floor(fMaxY));
        if (minX > maxX || minY > maxY) return false;

        float maxW = Math.max(Math.max(w0, w1), Math.max(w2, w3));

        float dx0 = x1 - x0, dy0 = y1 - y0;
        float dx1 = x2 - x1, dy1 = y2 - y1;
        float dx2 = x3 - x2, dy2 = y3 - y2;
        float dx3 = x0 - x3, dy3 = y0 - y3;

        float py0 = minY + 0.5f, px0 = minX + 0.5f;
        float r0 = dx0 * (py0 - y0) - dy0 * (px0 - x0);
        float r1 = dx1 * (py0 - y1) - dy1 * (px0 - x1);
        float r2 = dx2 * (py0 - y2) - dy2 * (px0 - x2);
        float r3 = dx3 * (py0 - y3) - dy3 * (px0 - x3);

        float h0 = (Math.abs(dx0) + Math.abs(dy0)) * 0.5f, h1 = (Math.abs(dx1) + Math.abs(dy1)) * 0.5f;
        float h2 = (Math.abs(dx2) + Math.abs(dy2)) * 0.5f, h3 = (Math.abs(dx3) + Math.abs(dy3)) * 0.5f;
        float t0 = h0 * EDGE_SLACK, t1 = h1 * EDGE_SLACK, t2 = h2 * EDGE_SLACK, t3 = h3 * EDGE_SLACK;

        boolean wrote = false;
        float[] d = depth;
        for (int iy = minY; iy <= maxY; iy++) {
            float e0 = r0, e1 = r1, e2 = r2, e3 = r3;
            int row = iy * W;
            for (int ix = minX; ix <= maxX; ix++) {
                int cell = row + ix;
                if (maxW < d[cell] && e0 >= -h0 && e1 >= -h1 && e2 >= -h2 && e3 >= -h3) {
                    long mask = -1L;
                    if (e0 < h0 - t0) mask = edgeMask(e0 + t0, dx0, dy0);
                    if (e1 < h1 - t1) mask &= edgeMask(e1 + t1, dx1, dy1);
                    if (e2 < h2 - t2) mask &= edgeMask(e2 + t2, dx2, dy2);
                    if (e3 < h3 - t3) mask &= edgeMask(e3 + t3, dx3, dy3);
                    if (mask == -1L) {
                        d[cell] = maxW;
                        wrote = true;
                    } else if (mask != 0L) {
                        float far = Math.max(partW[cell], maxW);
                        mask |= partMask[cell];
                        if (mask == -1L) {
                            d[cell] = Math.min(d[cell], far);
                            wrote = true;
                            mask = 0L;
                            far = 0f;
                        }
                        partMask[cell] = mask;
                        partW[cell] = far;
                    }
                }
                e0 -= dy0; e1 -= dy1; e2 -= dy2; e3 -= dy3;
            }
            r0 += dx0; r1 += dx1; r2 += dx2; r3 += dx3;
        }
        return wrote;
    }

    private static long edgeMask(float e, float dx, float dy) {
        long mask = 0L;
        float row = e - dx * 0.4375f, rowStep = dx * 0.125f;
        if (Math.abs(dy) < 1e-6f) {
            for (int j = 0; j < 64; j += 8, row += rowStep) if (row >= 0f) mask |= 0xFFL << j;
            return mask;
        }
        float inv = 8f / dy;
        for (int j = 0; j < 64; j += 8, row += rowStep) {
            float column = row * inv + 3.5f;
            int bits;
            if (dy > 0f) bits = column < 0f ? 0 : column >= 7f ? 0xFF : (2 << (int) column) - 1;
            else bits = column > 7f ? 0 : column <= 0f ? 0xFF : (0xFF << (int) Math.ceil(column)) & 0xFF;
            mask |= (long) bits << j;
        }
        return mask;
    }

    private static void readMatrix(Matrix4f m, long addr) {
        m.set(
                memGetFloat(addr), memGetFloat(addr + 4), memGetFloat(addr + 8), memGetFloat(addr + 12),
                memGetFloat(addr + 16), memGetFloat(addr + 20), memGetFloat(addr + 24), memGetFloat(addr + 28),
                memGetFloat(addr + 32), memGetFloat(addr + 36), memGetFloat(addr + 40), memGetFloat(addr + 44),
                memGetFloat(addr + 48), memGetFloat(addr + 52), memGetFloat(addr + 56), memGetFloat(addr + 60)
        );
    }

    public static void logStats() {
        long t = statTested;
        long c = statCulled;
        long r = statRasterized;
        statTested = statCulled = statRasterized = 0;
        if (t > 0) {
            DX11Mod.LOGGER.info("[sw-occ] tested={} culled={} ({}%) rasterized={}",
                    t, c, String.format(java.util.Locale.ROOT, "%.1f", c * 100.0 / t), r);
        }
    }
}
