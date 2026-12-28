package dev.dx11mod.backend;

import static org.lwjgl.system.MemoryUtil.*;

public final class TerrainMesh {
    public static final boolean ENABLED = !"false".equals(System.getProperty("dx11mod.compactTerrain"));
    public static final boolean FACE_CULLING = Boolean.getBoolean("dx11mod.faceCulling");
    static volatile boolean shadersReady;

    public static final int SOURCE_STRIDE = 32;
    public static final int COMPACT_STRIDE = 16;
    public static final int GROUPS = 7;
    public static final int POS_X = 0, POS_Z = 1, POS_Y = 2, OTHER = 3, NEG_X = 4, NEG_Z = 5, NEG_Y = 6;

    private TerrainMesh() {}

    public static boolean active() {
        return ENABLED && shadersReady;
    }

    private static final java.util.concurrent.ConcurrentHashMap<Long, Prepared> PREPARED = new java.util.concurrent.ConcurrentHashMap<>();
    static final int[] NO_GROUPS = new int[0];
    private static final long STALE_FRAMES = 3600;
    private static volatile long currentFrame;

    public record Prepared(int[] groups, int vertexCount, int expectedBytes, long frame) {
        public boolean compactSized() {
            return expectedBytes == vertexCount * COMPACT_STRIDE;
        }
    }

    private static final java.util.Set<WorkerScratch> ALL_SCRATCH = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<CompactSink> ALL_SINKS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static final class CompactSink {
        private static final int INITIAL_GROUP_CAP = 256 * COMPACT_STRIDE;
        final long[] groupAddr = new long[GROUPS];
        final int[] groupCap = new int[GROUPS];
        final int[] groupVerts = new int[GROUPS];
        int totalVerts;

        CompactSink() {
            ALL_SINKS.add(this);
        }

        public void reset() {
            for (int g = 0; g < GROUPS; g++) groupVerts[g] = 0;
            totalVerts = 0;
        }

        public long reserveQuad(int group) {
            int verts = groupVerts[group];
            int off = verts * COMPACT_STRIDE;
            int need = off + 4 * COMPACT_STRIDE;
            long addr = groupAddr[group];
            if (groupCap[group] < need || addr == 0L) {
                addr = grow(group, need);
            }
            groupVerts[group] = verts + 4;
            totalVerts += 4;
            return addr + off;
        }

        private synchronized long grow(int group, int need) {
            int curCap = groupCap[group];
            long curAddr = groupAddr[group];
            if (curCap >= need && curAddr != 0L) return curAddr;
            int nextCap = Math.max(need, curCap == 0 ? INITIAL_GROUP_CAP : curCap * 2);
            long nextAddr = nmemAlloc(nextCap);
            if (curAddr != 0L) {
                int used = groupVerts[group] * COMPACT_STRIDE;
                if (used > 0) memCopy(curAddr, nextAddr, used);
                nmemFree(curAddr);
            }
            groupAddr[group] = nextAddr;
            groupCap[group] = nextCap;
            return nextAddr;
        }

        public int totalVerts() {
            return totalVerts;
        }

        public void appendRawBlock(long src, int vertexCount) {
            int quads = vertexCount / 4;
            for (int q = 0; q < quads; q++) {
                long s = src + (long) q * 4 * SOURCE_STRIDE;
                int g = classify(s);
                long d = reserveQuad(g);
                convertVertex(s, d);
                convertVertex(s + SOURCE_STRIDE, d + COMPACT_STRIDE);
                convertVertex(s + 2 * SOURCE_STRIDE, d + 2 * COMPACT_STRIDE);
                convertVertex(s + 3 * SOURCE_STRIDE, d + 3 * COMPACT_STRIDE);
            }
        }

        public int[] flushTo(long dst) {
            int[] groupStarts = new int[GROUPS + 1];
            int quadCursor = 0;
            long out = dst;
            for (int g = 0; g < GROUPS; g++) {
                groupStarts[g] = quadCursor;
                int verts = groupVerts[g];
                if (verts > 0) {
                    int bytes = verts * COMPACT_STRIDE;
                    memCopy(groupAddr[g], out, bytes);
                    out += bytes;
                    quadCursor += verts >>> 2;
                }
            }
            groupStarts[GROUPS] = quadCursor;
            return groupStarts;
        }

        synchronized void release() {
            for (int g = 0; g < GROUPS; g++) {
                if (groupAddr[g] != 0L) {
                    nmemFree(groupAddr[g]);
                    groupAddr[g] = 0L;
                    groupCap[g] = 0;
                }
                groupVerts[g] = 0;
            }
            totalVerts = 0;
        }
    }

    private static final class WorkerSinks {
        final CompactSink solid = new CompactSink();
        final CompactSink cutout = new CompactSink();
    }

    private static final ThreadLocal<WorkerSinks> SINKS = ThreadLocal.withInitial(WorkerSinks::new);

    public static CompactSink solidSink() {
        CompactSink s = SINKS.get().solid;
        s.reset();
        return s;
    }

    public static CompactSink cutoutSink() {
        CompactSink s = SINKS.get().cutout;
        s.reset();
        return s;
    }

    private static final class WorkerScratch {
        long tempAddr;
        int tempCapacity;
        byte[] groups = new byte[4096];
        final int[] counts = new int[GROUPS];
        final int[] cursor = new int[GROUPS];

        WorkerScratch() {
            ALL_SCRATCH.add(this);
        }

        synchronized long ensureTemp(int bytes) {
            if (tempCapacity < bytes || tempAddr == 0L) {
                int nextCap = Math.max(bytes, tempCapacity == 0 ? 64 << 10 : tempCapacity * 2);
                long nextAddr = nmemAlloc(nextCap);
                if (tempAddr != 0L) nmemFree(tempAddr);
                tempAddr = nextAddr;
                tempCapacity = nextCap;
            }
            return tempAddr;
        }

        synchronized void release() {
            if (tempAddr != 0L) {
                nmemFree(tempAddr);
                tempAddr = 0L;
                tempCapacity = 0;
            }
        }

        byte[] ensureGroups(int quads) {
            if (groups.length < quads) groups = new byte[Math.max(quads, groups.length * 2)];
            return groups;
        }
    }

    static void releaseScratch() {
        for (WorkerScratch s : ALL_SCRATCH) {
            s.release();
        }
        for (CompactSink s : ALL_SINKS) {
            s.release();
        }
    }

    private static final ThreadLocal<WorkerScratch> SCRATCH = ThreadLocal.withInitial(WorkerScratch::new);

    public static int[] prepareInPlace(long address, int vertexCount, boolean groupFaces) {
        if (vertexCount <= 0) return NO_GROUPS;
        int expectedBytes = vertexCount * SOURCE_STRIDE;
        if (!groupFaces || vertexCount % 4 != 0) {
            for (int v = 0; v < vertexCount; v++) {
                convertVertex(address + (long) v * SOURCE_STRIDE, address + (long) v * COMPACT_STRIDE);
            }
            PREPARED.put(address, new Prepared(NO_GROUPS, vertexCount, expectedBytes, currentFrame));
            return NO_GROUPS;
        }
        int bytes = vertexCount * COMPACT_STRIDE;
        WorkerScratch scratch = SCRATCH.get();
        long temp = scratch.ensureTemp(bytes);
        int[] groups = new int[GROUPS + 1];
        convert(address, vertexCount, temp, groups, scratch);
        memCopy(temp, address, bytes);
        PREPARED.put(address, new Prepared(groups, vertexCount, expectedBytes, currentFrame));
        return groups;
    }

    public static void registerPreparedCompact(long address, int vertexCount, int[] groups) {
        PREPARED.put(address, new Prepared(groups != null ? groups : NO_GROUPS, vertexCount, vertexCount * COMPACT_STRIDE, currentFrame));
    }

    public static Prepared peekPrepared(long address, int remainingBytes) {
        Prepared prepared = PREPARED.get(address);
        return prepared != null && prepared.expectedBytes == remainingBytes ? prepared : null;
    }

    static Prepared takePrepared(long address, int remainingBytes) {
        Prepared prepared = PREPARED.remove(address);
        return prepared != null && prepared.expectedBytes == remainingBytes ? prepared : null;
    }

    static void endFrame(long frame) {
        currentFrame = frame;
        if (frame % 600 == 0) PREPARED.values().removeIf(p -> frame - p.frame > STALE_FRAMES);
    }

    static void convert(long src, int vertexCount, long dst, int[] groupStarts) {
        convert(src, vertexCount, dst, groupStarts, null);
    }

    private static void convert(long src, int vertexCount, long dst, int[] groupStarts, WorkerScratch scratch) {
        int quads = vertexCount / 4;
        if (groupStarts == null || vertexCount % 4 != 0) {
            for (int v = 0; v < vertexCount; v++) convertVertex(src + (long) v * SOURCE_STRIDE, dst + (long) v * COMPACT_STRIDE);
            return;
        }
        int[] counts = scratch != null ? scratch.counts : new int[GROUPS];
        java.util.Arrays.fill(counts, 0);
        byte[] groups = scratch != null ? scratch.ensureGroups(quads) : new byte[quads];
        for (int q = 0; q < quads; q++) {
            int g = classify(src + (long) q * 4 * SOURCE_STRIDE);
            groups[q] = (byte) g;
            counts[g]++;
        }
        int[] cursor = scratch != null ? scratch.cursor : new int[GROUPS];
        int start = 0;
        for (int g = 0; g < GROUPS; g++) {
            groupStarts[g] = start;
            cursor[g] = start;
            start += counts[g];
        }
        groupStarts[GROUPS] = quads;
        for (int q = 0; q < quads; q++) {
            int target = cursor[groups[q]]++;
            long s = src + (long) q * 4 * SOURCE_STRIDE;
            long d = dst + (long) target * 4 * COMPACT_STRIDE;
            for (int v = 0; v < 4; v++) convertVertex(s + (long) v * SOURCE_STRIDE, d + (long) v * COMPACT_STRIDE);
        }
    }

    public static int classifyPackedNormal(int packedNormal) {
        int nx = (byte) packedNormal;
        int ny = (byte) (packedNormal >> 8);
        int nz = (byte) (packedNormal >> 16);
        if (ny == 0 && nz == 0 && nx != 0) return nx > 0 ? POS_X : NEG_X;
        if (nx == 0 && nz == 0 && ny != 0) return ny > 0 ? POS_Y : NEG_Y;
        if (nx == 0 && ny == 0 && nz != 0) return nz > 0 ? POS_Z : NEG_Z;
        return OTHER;
    }

    private static final float FLAT = 1.0F / 4096.0F;

    public static boolean flat(float a, float b, float c, float d) {
        return Math.abs(a - b) < FLAT && Math.abs(a - c) < FLAT && Math.abs(a - d) < FLAT;
    }

    private static int classify(long s) {
        float x0 = memGetFloat(s), y0 = memGetFloat(s + 4), z0 = memGetFloat(s + 8);
        float x1 = memGetFloat(s + 32), y1 = memGetFloat(s + 36), z1 = memGetFloat(s + 40);
        float x2 = memGetFloat(s + 64), y2 = memGetFloat(s + 68), z2 = memGetFloat(s + 72);
        float x3 = memGetFloat(s + 96), y3 = memGetFloat(s + 100), z3 = memGetFloat(s + 104);
        float ax = x2 - x0, ay = y2 - y0, az = z2 - z0;
        float bx = x3 - x1, by = y3 - y1, bz = z3 - z1;
        float facing;
        if (flat(x0, x1, x2, x3)) {
            facing = ay * bz - az * by;
            return facing > 0f ? POS_X : facing < 0f ? NEG_X : OTHER;
        }
        if (flat(y0, y1, y2, y3)) {
            facing = az * bx - ax * bz;
            return facing > 0f ? POS_Y : facing < 0f ? NEG_Y : OTHER;
        }
        if (flat(z0, z1, z2, z3)) {
            facing = ax * by - ay * bx;
            return facing > 0f ? POS_Z : facing < 0f ? NEG_Z : OTHER;
        }
        return OTHER;
    }

    private static void convertVertex(long s, long d) {
        memPutShort(d, packUnorm16((memGetFloat(s) + 8f) * 2048f));
        memPutShort(d + 2, packUnorm16((memGetFloat(s + 4) + 8f) * 2048f));
        memPutShort(d + 4, packUnorm16((memGetFloat(s + 8) + 8f) * 2048f));
        memPutByte(d + 6, (byte) clamp(memGetShort(s + 24), 0, 255));
        memPutByte(d + 7, (byte) clamp(memGetShort(s + 26), 0, 255));
        memPutInt(d + 8, memGetInt(s + 12));
        memPutShort(d + 12, packUnorm16(memGetFloat(s + 16) * 65535f));
        memPutShort(d + 14, packUnorm16(memGetFloat(s + 20) * 65535f));
    }

    public static short packUnorm16(float scaled) {
        if (!(scaled > 0f)) return 0;
        if (scaled >= 65535f) return (short) 65535;
        return (short) (int) (scaled + 0.5f);
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : Math.min(v, max);
    }

    static boolean visible(int group, double camX, double camY, double camZ, int ox, int oy, int oz) {
        return switch (group) {
            case POS_X -> camX > ox - 1;
            case NEG_X -> camX < ox + 17;
            case POS_Y -> camY > oy - 1;
            case NEG_Y -> camY < oy + 17;
            case POS_Z -> camZ > oz - 1;
            case NEG_Z -> camZ < oz + 17;
            default -> true;
        };
    }

    static int visibleMask(double camX, double camY, double camZ, int ox, int oy, int oz) {
        int mask = 1 << OTHER;
        if (camX > ox - 1) mask |= 1 << POS_X;
        if (camX < ox + 17) mask |= 1 << NEG_X;
        if (camY > oy - 1) mask |= 1 << POS_Y;
        if (camY < oy + 17) mask |= 1 << NEG_Y;
        if (camZ > oz - 1) mask |= 1 << POS_Z;
        if (camZ < oz + 17) mask |= 1 << NEG_Z;
        return mask;
    }
}
