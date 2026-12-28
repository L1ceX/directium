package dev.dx11mod.backend;

import dev.dx11mod.DX11Mod;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.lwjgl.system.MemoryUtil.*;

public final class VoxelLod {
    public static volatile int LOD_CHUNKS;
    public static final int AUTO = -1;
    public static final int ON = -2;
    public static final int AUTO_RENDER_DISTANCE = 24;
    public static volatile int LOD_NEAR_CHUNKS;
    public static volatile int LOD_FAR_CHUNKS;
    public static volatile boolean EXACT_GREEDY;

    static {
        reloadFlags();
    }

    public static void reloadFlags() {
        int chunks = Integer.getInteger("dx11mod.lodChunks", -1);
        LOD_CHUNKS = chunks == ON ? ON : chunks < 0 ? AUTO : Math.min(64, chunks);
        int near = Integer.getInteger("dx11mod.lodNearChunks", -1);
        LOD_NEAR_CHUNKS = near < 0 ? -1 : Math.min(64, near);
        int far = Integer.getInteger("dx11mod.lodFarChunks", -1);
        LOD_FAR_CHUNKS = far < 0 ? -1 : Math.min(64, far);
        EXACT_GREEDY = Boolean.getBoolean("dx11mod.exactGreedy");
    }

    private static int mode() {
        int cfg = LOD_CHUNKS;
        if (cfg != AUTO) return cfg;
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        return mc != null && mc.options != null && mc.options.getEffectiveRenderDistance() >= AUTO_RENDER_DISTANCE ? ON : 0;
    }

    public static boolean enabled() {
        return (mode() != 0 || EXACT_GREEDY) && TerrainMesh.ENABLED;
    }

    public static boolean exactOnly() {
        return EXACT_GREEDY && mode() == 0;
    }

    public static int effectiveChunks(int targetHeight) {
        int cfg = mode();
        if (cfg == 0) return 0;
        int nearCfg = LOD_NEAR_CHUNKS;
        if (nearCfg > 0) return nearCfg;
        if (cfg > 0) return Math.min(4, cfg);
        return 4;
    }

    public static int effectiveFarChunks(int targetHeight) {
        int cfg = mode();
        if (cfg == 0) return 0;
        int farCfg = LOD_FAR_CHUNKS;
        if (farCfg == 0) return 0;
        if (farCfg > 0) return farCfg;
        if (cfg > 0) return cfg;
        if (targetHeight <= 800) return 12;
        if (targetHeight <= 1150) return 14;
        if (targetHeight <= 1550) return 16;
        return 20;
    }

    private VoxelLod() {}

    public static void registerBlocksAtlas(int atlasW, int atlasH,
                                           java.util.List<net.minecraft.client.renderer.texture.TextureAtlasSprite> sprites) {
    }

    static final class PreparedLod {
        final int atlasGen;
        byte[] vertices;
        final int byteLength;
        final int totalVerts;
        final int solidGreedyOffset, solidGreedyVerts;
        final int[] solidGreedyGroups;
        final int cutoutGreedyOffset, cutoutGreedyVerts;
        final int[] cutoutGreedyGroups;
        final int residSolidOffset, residSolidVerts;
        final int[] residSolidGroups;
        final int residCutoutOffset, residCutoutVerts;
        final int[] residCutoutGroups;
        final int farSolidOffset, farSolidVerts;
        final int[] farSolidGroups;
        final int farCutoutOffset, farCutoutVerts;
        final int[] farCutoutGroups;
        final long frame;

        PreparedLod(int atlasGen, byte[] vertices, int byteLength, int totalVerts,
                    int solidGreedyOffset, int solidGreedyVerts, int[] solidGreedyGroups,
                    int cutoutGreedyOffset, int cutoutGreedyVerts, int[] cutoutGreedyGroups,
                    int residSolidOffset, int residSolidVerts, int[] residSolidGroups,
                    int residCutoutOffset, int residCutoutVerts, int[] residCutoutGroups,
                    int farSolidOffset, int farSolidVerts, int[] farSolidGroups,
                    int farCutoutOffset, int farCutoutVerts, int[] farCutoutGroups,
                    long frame) {
            this.atlasGen = atlasGen;
            this.vertices = vertices;
            this.byteLength = byteLength;
            this.totalVerts = totalVerts;
            this.solidGreedyOffset = solidGreedyOffset;
            this.solidGreedyVerts = solidGreedyVerts;
            this.solidGreedyGroups = solidGreedyGroups;
            this.cutoutGreedyOffset = cutoutGreedyOffset;
            this.cutoutGreedyVerts = cutoutGreedyVerts;
            this.cutoutGreedyGroups = cutoutGreedyGroups;
            this.residSolidOffset = residSolidOffset;
            this.residSolidVerts = residSolidVerts;
            this.residSolidGroups = residSolidGroups;
            this.residCutoutOffset = residCutoutOffset;
            this.residCutoutVerts = residCutoutVerts;
            this.residCutoutGroups = residCutoutGroups;
            this.farSolidOffset = farSolidOffset;
            this.farSolidVerts = farSolidVerts;
            this.farSolidGroups = farSolidGroups;
            this.farCutoutOffset = farCutoutOffset;
            this.farCutoutVerts = farCutoutVerts;
            this.farCutoutGroups = farCutoutGroups;
            this.frame = frame;
        }
    }

    private static final ConcurrentHashMap<Long, PreparedLod> PREPARED = new ConcurrentHashMap<>();
    private static final long STALE_FRAMES = 3600;
    private static volatile long currentFrame;

    static final AtomicLong STAT_IN_SOLID = new AtomicLong();
    static final AtomicLong STAT_IN_CUTOUT = new AtomicLong();
    static final AtomicLong STAT_OUT_SOLID_GREEDY = new AtomicLong();
    static final AtomicLong STAT_OUT_CUTOUT_GREEDY = new AtomicLong();
    static final AtomicLong STAT_OUT_RESID_SOLID = new AtomicLong();
    static final AtomicLong STAT_OUT_RESID_CUTOUT = new AtomicLong();
    static final AtomicLong STAT_OUT_FAR_SOLID = new AtomicLong();
    static final AtomicLong STAT_OUT_FAR_CUTOUT = new AtomicLong();
    static final AtomicLong STAT_FUSED_GRASS = new AtomicLong();
    static final AtomicLong STAT_DROPPED_MICRO = new AtomicLong();

    private static final int POOL_MIN_SHIFT = 12;
    private static final int POOL_BUCKETS = 8;
    private static final int POOL_MAX_PER_BUCKET = 16;
    @SuppressWarnings("unchecked")
    private static final java.util.concurrent.ConcurrentLinkedQueue<byte[]>[] PACKED_POOL = new java.util.concurrent.ConcurrentLinkedQueue[POOL_BUCKETS];
    private static final java.util.concurrent.atomic.AtomicInteger[] PACKED_POOL_COUNT = new java.util.concurrent.atomic.AtomicInteger[POOL_BUCKETS];
    static {
        for (int i = 0; i < POOL_BUCKETS; i++) {
            PACKED_POOL[i] = new java.util.concurrent.ConcurrentLinkedQueue<>();
            PACKED_POOL_COUNT[i] = new java.util.concurrent.atomic.AtomicInteger();
        }
    }

    private static int poolBucket(int bytes) {
        if (bytes <= (1 << POOL_MIN_SHIFT)) return 0;
        int shift = 32 - Integer.numberOfLeadingZeros(bytes - 1);
        int idx = shift - POOL_MIN_SHIFT;
        return idx < POOL_BUCKETS ? idx : -1;
    }

    private static byte[] borrowPackedBuf(int minBytes) {
        int b = poolBucket(minBytes);
        if (b < 0) return new byte[minBytes];
        byte[] buf = PACKED_POOL[b].poll();
        if (buf != null) {
            PACKED_POOL_COUNT[b].decrementAndGet();
            return buf;
        }
        return new byte[1 << (POOL_MIN_SHIFT + b)];
    }

    static void recycle(PreparedLod lod) {
        if (lod == null) return;
        byte[] buf = lod.vertices;
        if (buf == null) return;
        lod.vertices = null;
        int b = poolBucket(buf.length);
        if (b >= 0 && buf.length == (1 << (POOL_MIN_SHIFT + b))
                && PACKED_POOL_COUNT[b].get() < POOL_MAX_PER_BUCKET) {
            PACKED_POOL_COUNT[b].incrementAndGet();
            PACKED_POOL[b].offer(buf);
        }
    }

    static PreparedLod takePrepared(long address) {
        return PREPARED.remove(address);
    }

    static void endFrame(long frame) {
        currentFrame = frame;
        if (frame % 600 == 0) {
            PREPARED.values().removeIf(p -> {
                if (frame - p.frame > STALE_FRAMES) {
                    recycle(p);
                    return true;
                }
                return false;
            });
        }
    }

    private static final int PLANES = 17;
    private static final int PLANE_CELLS = 256;
    private static final int TOTAL_CELLS = PLANES * PLANE_CELLS;
    private static final int DIR_WORDS = (TOTAL_CELLS + 63) >>> 6;
    private static final int CELLS2 = 512;
    private static final int COPLANAR_BIT = 1 << 28;

    private static final class ByteBufScratch {
        byte[] buf = new byte[4096];
        int len;

        void reset() {
            len = 0;
        }

        void ensure(int need) {
            if (buf.length < need) {
                buf = Arrays.copyOf(buf, Math.max(need, buf.length * 2));
            }
        }

        void zeroQuad() {
            ensure(len + 64);
            Arrays.fill(buf, len, len + 64, (byte) 0);
            len += 64;
        }

        void copyQuad(long qa) {
            int off = len;
            ensure(off + 64);
            byte[] b = buf;
            for (int i = 0; i < 64; i += 8) {
                long v = memGetLong(qa + i);
                b[off + i]     = (byte) v;
                b[off + i + 1] = (byte) (v >>> 8);
                b[off + i + 2] = (byte) (v >>> 16);
                b[off + i + 3] = (byte) (v >>> 24);
                b[off + i + 4] = (byte) (v >>> 32);
                b[off + i + 5] = (byte) (v >>> 40);
                b[off + i + 6] = (byte) (v >>> 48);
                b[off + i + 7] = (byte) (v >>> 56);
            }
            len = off + 64;
        }
    }

    private static final class FarGrid {
        final int[] sumR = new int[TerrainMesh.GROUPS * CELLS2];
        final int[] sumG = new int[TerrainMesh.GROUPS * CELLS2];
        final int[] sumB = new int[TerrainMesh.GROUPS * CELLS2];
        final int[] sumA = new int[TerrainMesh.GROUPS * CELLS2];
        final int[] sumLmU = new int[TerrainMesh.GROUPS * CELLS2];
        final int[] sumLmV = new int[TerrainMesh.GROUPS * CELLS2];
        final byte[] count = new byte[TerrainMesh.GROUPS * CELLS2];
        final short[] bestSlice = new short[TerrainMesh.GROUPS * CELLS2];
        final byte[] bestOrient = new byte[TerrainMesh.GROUPS * CELLS2];
        final byte[] bestWeight = new byte[TerrainMesh.GROUPS * CELLS2];
        final int[] dirSliceMask = new int[TerrainMesh.GROUPS];
        final boolean[] occ = new boolean[CELLS2];

        void reset() {
            Arrays.fill(dirSliceMask, 0);
            Arrays.fill(occ, false);
            Arrays.fill(count, (byte) 0);
        }
    }

    private static final class Scratch {
        final long[] solidFaceOcc = new long[TerrainMesh.GROUPS * DIR_WORDS];
        final long[] grassOverlayPresent = new long[TerrainMesh.GROUPS * DIR_WORDS];
        final long[] grassOverlayConsumed = new long[TerrainMesh.GROUPS * DIR_WORDS];
        final int[] grassOverlayRgb = new int[TerrainMesh.GROUPS * TOTAL_CELLS];
        final short[] grassOverlayLm = new short[TerrainMesh.GROUPS * TOTAL_CELLS];

        final boolean[] active = new boolean[TOTAL_CELLS];
        final long[] mergeKey = new long[TOTAL_CELLS];
        final int[] cellColor = new int[TOTAL_CELLS];
        final short[] cellLm = new short[TOTAL_CELLS];
        final short[] cellSlice = new short[TOTAL_CELLS];
        final byte[] cellOrient = new byte[TOTAL_CELLS];
        final byte[] cellCoplanar = new byte[TOTAL_CELLS];

        final FarGrid farSolidGrid = new FarGrid();
        final FarGrid farCutoutGrid = new FarGrid();
        final boolean[] active2 = new boolean[64];
        final long[] mergeKey2 = new long[64];
        final int[] cellColor2 = new int[64];
        final short[] cellLm2 = new short[64];
        final short[] cellSlice2 = new short[64];
        final byte[] cellOrient2 = new byte[64];

        final ByteBufScratch solidGreedy = new ByteBufScratch();
        final ByteBufScratch cutoutGreedy = new ByteBufScratch();
        final ByteBufScratch residSolid = new ByteBufScratch();
        final ByteBufScratch residCutout = new ByteBufScratch();
        final ByteBufScratch farSolid = new ByteBufScratch();
        final ByteBufScratch farCutout = new ByteBufScratch();
        final int[] sgGroups = new int[TerrainMesh.GROUPS + 1];
        final int[] cgGroups = new int[TerrainMesh.GROUPS + 1];
        final int[] rsGroups = new int[TerrainMesh.GROUPS + 1];
        final int[] rcGroups = new int[TerrainMesh.GROUPS + 1];
        final int[] fsGroups = new int[TerrainMesh.GROUPS + 1];
        final int[] fcGroups = new int[TerrainMesh.GROUPS + 1];
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    public static void buildForSection(long primaryKey,
                                       long solidAddr, int solidVerts, int[] solidGroups,
                                       long cutoutAddr, int cutoutVerts, int[] cutoutGroups) {
        if (primaryKey == 0L) return;
        recycle(PREPARED.remove(primaryKey));
        if (!enabled()) return;
        BlockTextureArray.Lookup lookup = BlockTextureArray.lookup();
        if (lookup == null) return;
        int inSolidQuads = solidVerts >>> 2;
        int inCutoutQuads = cutoutVerts >>> 2;
        if (inSolidQuads + inCutoutQuads <= 0) return;

        Scratch sc = SCRATCH.get();
        sc.solidGreedy.reset();
        sc.cutoutGreedy.reset();
        sc.residSolid.reset();
        sc.residCutout.reset();
        sc.farSolid.reset();
        sc.farCutout.reset();
        sc.farSolidGrid.reset();
        sc.farCutoutGrid.reset();
        Arrays.fill(sc.solidFaceOcc, 0L);

        boolean hasCutout = cutoutGroups != null && cutoutGroups.length > TerrainMesh.GROUPS && inCutoutQuads > 0;
        boolean hasSolid = solidGroups != null && solidGroups.length > TerrainMesh.GROUPS && inSolidQuads > 0;
        boolean exactOnly = exactOnly();
        boolean buildFar = !exactOnly && LOD_FAR_CHUNKS != 0;

        boolean hasGrassOverlays = false;
        if (hasSolid && hasCutout && lookup.grassFusedSlice > 0) {
            Arrays.fill(sc.grassOverlayPresent, 0L);
            Arrays.fill(sc.grassOverlayConsumed, 0L);
            hasGrassOverlays = collectGrassOverlays(sc, lookup, cutoutAddr, cutoutGroups, exactOnly);
        }

        int[] sgGroups = sc.sgGroups;
        int[] cgGroups = sc.cgGroups;
        int[] rsGroups = sc.rsGroups;
        int[] rcGroups = sc.rcGroups;
        int[] fsGroups = sc.fsGroups;
        int[] fcGroups = sc.fcGroups;

        if (hasSolid) {
            for (int g = 0; g < TerrainMesh.GROUPS; g++) {
                sgGroups[g] = sc.solidGreedy.len >>> 6;
                rsGroups[g] = sc.residSolid.len >>> 6;
                int qStart = solidGroups[g], qEnd = solidGroups[g + 1];
                if (qStart >= qEnd) continue;
                if (g == TerrainMesh.OTHER) {
                    for (int q = qStart; q < qEnd; q++) {
                        sc.residSolid.copyQuad(solidAddr + (long) q * 64L);
                    }
                    continue;
                }
                processDirection(sc, lookup, solidAddr, qStart, qEnd, g, true, hasGrassOverlays, exactOnly, buildFar ? sc.farSolidGrid : null);
            }
            sgGroups[TerrainMesh.GROUPS] = sc.solidGreedy.len >>> 6;
            rsGroups[TerrainMesh.GROUPS] = sc.residSolid.len >>> 6;

            if (buildFar) {
                for (int g = 0; g < TerrainMesh.GROUPS; g++) {
                    fsGroups[g] = sc.farSolid.len >>> 6;
                    if (g == TerrainMesh.OTHER) continue;
                    boolean horizSkirts = (g != TerrainMesh.POS_Y && g != TerrainMesh.NEG_Y)
                            && sc.farSolidGrid.dirSliceMask[TerrainMesh.POS_Y] != 0;
                    if (horizSkirts || sc.farSolidGrid.dirSliceMask[g] != 0) {
                        emitFarGreedyDir(sc, sc.farSolidGrid, null, sc.farSolid, g, horizSkirts);
                    }
                }
                fsGroups[TerrainMesh.GROUPS] = sc.farSolid.len >>> 6;
            }
        }

        if (hasCutout) {
            for (int g = 0; g < TerrainMesh.GROUPS; g++) {
                cgGroups[g] = sc.cutoutGreedy.len >>> 6;
                rcGroups[g] = sc.residCutout.len >>> 6;
                int qStart = cutoutGroups[g], qEnd = cutoutGroups[g + 1];
                if (qStart >= qEnd) continue;
                if (g == TerrainMesh.OTHER) {
                    for (int q = qStart; q < qEnd; q++) {
                        long qa = cutoutAddr + (long) q * 64L;
                        if (!exactOnly && isMicroFoliageQuad(lookup, qa)) {
                            STAT_DROPPED_MICRO.incrementAndGet();
                            continue;
                        }
                        sc.residCutout.copyQuad(qa);
                    }
                    continue;
                }
                processDirection(sc, lookup, cutoutAddr, qStart, qEnd, g, false, hasGrassOverlays, exactOnly, buildFar ? sc.farCutoutGrid : null);
            }
            cgGroups[TerrainMesh.GROUPS] = sc.cutoutGreedy.len >>> 6;
            rcGroups[TerrainMesh.GROUPS] = sc.residCutout.len >>> 6;

            if (buildFar) {
                for (int g = 0; g < TerrainMesh.GROUPS; g++) {
                    fcGroups[g] = sc.farCutout.len >>> 6;
                    if (g != TerrainMesh.OTHER && sc.farCutoutGrid.dirSliceMask[g] != 0) {
                        emitFarGreedyDir(sc, sc.farCutoutGrid, sc.farSolidGrid.occ, sc.farCutout, g, false);
                    }
                }
                fcGroups[TerrainMesh.GROUPS] = sc.farCutout.len >>> 6;
            }
        }

        if (!exactOnly && sc.solidGreedy.len + sc.cutoutGreedy.len + sc.residSolid.len + sc.residCutout.len == 0) {
            sc.residCutout.zeroQuad();
            for (int g = 0; g <= TerrainMesh.GROUPS; g++) rcGroups[g] = g > TerrainMesh.OTHER ? 1 : 0;
        }

        int sgBytes = sc.solidGreedy.len;
        int cgBytes = sc.cutoutGreedy.len;
        int rsBytes = sc.residSolid.len;
        int rcBytes = sc.residCutout.len;
        int fsBytes = sc.farSolid.len;
        int fcBytes = sc.farCutout.len;
        int totalBytes = sgBytes + cgBytes + rsBytes + rcBytes + fsBytes + fcBytes;
        int totalVerts = totalBytes >>> 4;
        if (totalVerts <= 0) return;

        byte[] packed = borrowPackedBuf(totalBytes);
        int off = 0;
        if (sgBytes > 0) { System.arraycopy(sc.solidGreedy.buf, 0, packed, off, sgBytes); off += sgBytes; }
        int cgOff = off >>> 4;
        if (cgBytes > 0) { System.arraycopy(sc.cutoutGreedy.buf, 0, packed, off, cgBytes); off += cgBytes; }
        int rsOff = off >>> 4;
        if (rsBytes > 0) { System.arraycopy(sc.residSolid.buf, 0, packed, off, rsBytes); off += rsBytes; }
        int rcOff = off >>> 4;
        if (rcBytes > 0) { System.arraycopy(sc.residCutout.buf, 0, packed, off, rcBytes); off += rcBytes; }
        int fsOff = off >>> 4;
        if (fsBytes > 0) { System.arraycopy(sc.farSolid.buf, 0, packed, off, fsBytes); off += fsBytes; }
        int fcOff = off >>> 4;
        if (fcBytes > 0) { System.arraycopy(sc.farCutout.buf, 0, packed, off, fcBytes); }

        STAT_IN_SOLID.addAndGet(inSolidQuads);
        STAT_IN_CUTOUT.addAndGet(inCutoutQuads);
        STAT_OUT_SOLID_GREEDY.addAndGet(sgBytes >>> 6);
        STAT_OUT_CUTOUT_GREEDY.addAndGet(cgBytes >>> 6);
        STAT_OUT_RESID_SOLID.addAndGet(rsBytes >>> 6);
        STAT_OUT_RESID_CUTOUT.addAndGet(rcBytes >>> 6);
        STAT_OUT_FAR_SOLID.addAndGet(fsBytes >>> 6);
        STAT_OUT_FAR_CUTOUT.addAndGet(fcBytes >>> 6);

        PreparedLod prev = PREPARED.put(primaryKey, new PreparedLod(
                lookup.generation, packed, totalBytes, totalVerts,
                0, sgBytes >>> 4, sgBytes > 0 ? sgGroups.clone() : null,
                cgOff, cgBytes >>> 4, cgBytes > 0 ? cgGroups.clone() : null,
                rsOff, rsBytes >>> 4, rsBytes > 0 ? rsGroups.clone() : null,
                rcOff, rcBytes >>> 4, rcBytes > 0 ? rcGroups.clone() : null,
                fsOff, fsBytes >>> 4, fsBytes > 0 ? fsGroups.clone() : null,
                fcOff, fcBytes >>> 4, fcBytes > 0 ? fcGroups.clone() : null,
                currentFrame));
        if (prev != null) recycle(prev);
    }

    private static boolean isMicroFoliageQuad(BlockTextureArray.Lookup lookup, long qa) {
        int au = ((memGetShort(qa + 12) & 0xFFFF) + (memGetShort(qa + 28) & 0xFFFF)
                + (memGetShort(qa + 44) & 0xFFFF) + (memGetShort(qa + 60) & 0xFFFF)) >> 2;
        int av = ((memGetShort(qa + 14) & 0xFFFF) + (memGetShort(qa + 30) & 0xFFFF)
                + (memGetShort(qa + 46) & 0xFFFF) + (memGetShort(qa + 62) & 0xFFFF)) >> 2;
        int tx = (int) (((long) au * lookup.cols) >> 16);
        int ty = (int) (((long) av * lookup.rows) >> 16);
        if (tx >= lookup.cols) tx = lookup.cols - 1;
        if (ty >= lookup.rows) ty = lookup.rows - 1;
        int sl = lookup.cellSlice[ty * lookup.cols + tx] & 0xFFFF;
        return sl != 0 && (lookup.flags[sl] & BlockTextureArray.FLAG_MICRO_FOLIAGE) != 0;
    }

    private static boolean collectGrassOverlays(Scratch sc, BlockTextureArray.Lookup lookup,
                                                long cutoutAddr, int[] cutoutGroups, boolean exactOnly) {
        int overlaySlice = lookup.grassOverlaySlice;
        short[] cellSliceLut = lookup.cellSlice;
        int cols = lookup.cols, rows = lookup.rows;
        long[] present = sc.grassOverlayPresent;
        int[] rgbOut = sc.grassOverlayRgb;
        short[] lmOut = sc.grassOverlayLm;
        boolean found = false;

        for (int g = 0; g < TerrainMesh.GROUPS; g++) {
            if (g == TerrainMesh.OTHER || g == TerrainMesh.POS_Y || g == TerrainMesh.NEG_Y) continue;
            int qStart = cutoutGroups[g], qEnd = cutoutGroups[g + 1];
            if (qStart >= qEnd) continue;
            int axis = (g == TerrainMesh.POS_X || g == TerrainMesh.NEG_X) ? 0 : 2;
            int wordOff = g * DIR_WORDS;
            int cellOff = g * TOTAL_CELLS;

            for (int q = qStart; q < qEnd; q++) {
                long qa = cutoutAddr + (long) q * 64L;
                int au = ((memGetShort(qa + 12) & 0xFFFF) + (memGetShort(qa + 28) & 0xFFFF)
                        + (memGetShort(qa + 44) & 0xFFFF) + (memGetShort(qa + 60) & 0xFFFF)) >> 2;
                int av = ((memGetShort(qa + 14) & 0xFFFF) + (memGetShort(qa + 30) & 0xFFFF)
                        + (memGetShort(qa + 46) & 0xFFFF) + (memGetShort(qa + 62) & 0xFFFF)) >> 2;
                int tx = (int) (((long) au * cols) >> 16);
                int ty = (int) (((long) av * rows) >> 16);
                if (tx >= cols) tx = cols - 1;
                if (ty >= rows) ty = rows - 1;
                if ((cellSliceLut[ty * cols + tx] & 0xFFFF) != overlaySlice) continue;

                int x0 = memGetShort(qa) & 0xFFFF, x1 = memGetShort(qa + 16) & 0xFFFF, x2 = memGetShort(qa + 32) & 0xFFFF, x3 = memGetShort(qa + 48) & 0xFFFF;
                int y0 = memGetShort(qa + 2) & 0xFFFF, y1 = memGetShort(qa + 18) & 0xFFFF, y2 = memGetShort(qa + 34) & 0xFFFF, y3 = memGetShort(qa + 50) & 0xFFFF;
                int z0 = memGetShort(qa + 4) & 0xFFFF, z1 = memGetShort(qa + 20) & 0xFFFF, z2 = memGetShort(qa + 36) & 0xFFFF, z3 = memGetShort(qa + 52) & 0xFFFF;

                int minA, maxA, minU, minV;
                if (axis == 0) {
                    minA = Math.min(Math.min(x0, x1), Math.min(x2, x3));
                    maxA = Math.max(Math.max(x0, x1), Math.max(x2, x3));
                    minU = Math.min(Math.min(z0, z1), Math.min(z2, z3));
                    minV = Math.min(Math.min(y0, y1), Math.min(y2, y3));
                } else {
                    minA = Math.min(Math.min(z0, z1), Math.min(z2, z3));
                    maxA = Math.max(Math.max(z0, z1), Math.max(z2, z3));
                    minU = Math.min(Math.min(x0, x1), Math.min(x2, x3));
                    minV = Math.min(Math.min(y0, y1), Math.min(y2, y3));
                }
                int plane = (((minA + maxA) >> 1) + 1024 >> 11) - 8;
                int bu = ((minU + 1024) >> 11) - 8;
                int bv = ((minV + 1024) >> 11) - 8;
                if (plane < 0 || plane > 16 || bu < 0 || bu > 15 || bv < 0 || bv > 15) continue;

                int c0 = memGetInt(qa + 8), c1 = memGetInt(qa + 24), c2 = memGetInt(qa + 40), c3 = memGetInt(qa + 56);
                int lm0 = memGetShort(qa + 6) & 0xFFFF;
                if (exactOnly) {
                    int lm1 = memGetShort(qa + 22) & 0xFFFF;
                    int lm2 = memGetShort(qa + 38) & 0xFFFF;
                    int lm3 = memGetShort(qa + 54) & 0xFFFF;
                    if (c0 != c1 || c1 != c2 || c2 != c3 || lm0 != lm1 || lm1 != lm2 || lm2 != lm3) continue;
                    int maxA_ = maxA, minA_ = minA;
                    if (maxA_ - minA_ > 8) continue;
                    int minV_ = Math.min(Math.min(y0, y1), Math.min(y2, y3));
                    int maxV_ = Math.max(Math.max(y0, y1), Math.max(y2, y3));
                    int maxU_ = axis == 0 ? Math.max(Math.max(z0, z1), Math.max(z2, z3)) : Math.max(Math.max(x0, x1), Math.max(x2, x3));
                    if (maxU_ - minU < 2032 || maxU_ - minU > 2064 || maxV_ - minV_ < 2032 || maxV_ - minV_ > 2064) continue;
                }
                int vr = exactOnly ? (c0 & 0xFF) : (((c0 & 0xFF) + (c1 & 0xFF) + (c2 & 0xFF) + (c3 & 0xFF)) >> 2);
                int vg = exactOnly ? ((c0 >>> 8) & 0xFF) : ((((c0 >>> 8) & 0xFF) + ((c1 >>> 8) & 0xFF) + ((c2 >>> 8) & 0xFF) + ((c3 >>> 8) & 0xFF)) >> 2);
                int vb = exactOnly ? ((c0 >>> 16) & 0xFF) : ((((c0 >>> 16) & 0xFF) + ((c1 >>> 16) & 0xFF) + ((c2 >>> 16) & 0xFF) + ((c3 >>> 16) & 0xFF)) >> 2);
                int cell = (plane << 8) | (bv << 4) | bu;
                present[wordOff + (cell >>> 6)] |= 1L << (cell & 63);
                rgbOut[cellOff + cell] = (vb << 16) | (vg << 8) | vr;
                lmOut[cellOff + cell] = (short) lm0;
                found = true;
            }
        }
        return found;
    }

    private static void processDirection(Scratch sc, BlockTextureArray.Lookup lookup,
                                         long baseAddr, int qStart, int qEnd,
                                         int dir, boolean solid, boolean hasGrassOverlays, boolean exactOnly,
                                         FarGrid farGrid) {
        int axis = (dir == TerrainMesh.POS_X || dir == TerrainMesh.NEG_X) ? 0
                : (dir == TerrainMesh.POS_Y || dir == TerrainMesh.NEG_Y) ? 1 : 2;
        int posDir = (dir == TerrainMesh.POS_X || dir == TerrainMesh.POS_Y || dir == TerrainMesh.POS_Z) ? 1 : 0;
        int occDirOffset = dir * DIR_WORDS;
        int cellDirOffset = dir * TOTAL_CELLS;
        int farDirOff = dir * CELLS2;

        short[] cellSliceLut = lookup.cellSlice;
        byte[] flags = lookup.flags;
        int[] su0Arr = lookup.u0, sv0Arr = lookup.v0, su1Arr = lookup.u1, sv1Arr = lookup.v1;
        int cols = lookup.cols, rows = lookup.rows;
        int grassSideSlice = lookup.grassSideSlice;
        int grassOverlaySlice = lookup.grassOverlaySlice;
        int grassFusedSlice = lookup.grassFusedSlice;

        boolean[] active = sc.active;
        long[] mergeKey = sc.mergeKey;
        int[] cellColor = sc.cellColor;
        short[] cellLm = sc.cellLm;
        short[] cellSlice = sc.cellSlice;
        byte[] cellOrient = sc.cellOrient;
        byte[] cellCoplanar = sc.cellCoplanar;
        long[] solidFaceOcc = sc.solidFaceOcc;
        long[] grassPresent = sc.grassOverlayPresent;
        long[] grassConsumed = sc.grassOverlayConsumed;
        int[] grassRgb = sc.grassOverlayRgb;
        short[] grassLm = sc.grassOverlayLm;
        ByteBufScratch resid = solid ? sc.residSolid : sc.residCutout;
        ByteBufScratch greedyOut = solid ? sc.solidGreedy : sc.cutoutGreedy;

        int planeMask = 0;
        int farSliceMask = 0;
        long fusedGrass = 0, droppedMicro = 0;

        for (int q = qStart; q < qEnd; q++) {
            long qa = baseAddr + (long) q * 64L;
            int u0 = memGetShort(qa + 12) & 0xFFFF, u1 = memGetShort(qa + 28) & 0xFFFF, u2 = memGetShort(qa + 44) & 0xFFFF, u3 = memGetShort(qa + 60) & 0xFFFF;
            int v0 = memGetShort(qa + 14) & 0xFFFF, v1 = memGetShort(qa + 30) & 0xFFFF, v2 = memGetShort(qa + 46) & 0xFFFF, v3 = memGetShort(qa + 62) & 0xFFFF;
            int au = (u0 + u1 + u2 + u3) >> 2;
            int av = (v0 + v1 + v2 + v3) >> 2;
            int tx = (int) (((long) au * cols) >> 16);
            int ty = (int) (((long) av * rows) >> 16);
            if (tx >= cols) tx = cols - 1;
            if (ty >= rows) ty = rows - 1;
            int slice = cellSliceLut[ty * cols + tx] & 0xFFFF;
            byte sFlags = slice != 0 ? flags[slice] : 0;

            if (!exactOnly && !solid && (sFlags & BlockTextureArray.FLAG_MICRO_FOLIAGE) != 0) {
                droppedMicro++;
                continue;
            }

            int x0 = memGetShort(qa) & 0xFFFF, x1 = memGetShort(qa + 16) & 0xFFFF, x2 = memGetShort(qa + 32) & 0xFFFF, x3 = memGetShort(qa + 48) & 0xFFFF;
            int y0 = memGetShort(qa + 2) & 0xFFFF, y1 = memGetShort(qa + 18) & 0xFFFF, y2 = memGetShort(qa + 34) & 0xFFFF, y3 = memGetShort(qa + 50) & 0xFFFF;
            int z0 = memGetShort(qa + 4) & 0xFFFF, z1 = memGetShort(qa + 20) & 0xFFFF, z2 = memGetShort(qa + 36) & 0xFFFF, z3 = memGetShort(qa + 52) & 0xFFFF;

            int minX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
            int maxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
            int minY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
            int maxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
            int minZ = Math.min(Math.min(z0, z1), Math.min(z2, z3));
            int maxZ = Math.max(Math.max(z0, z1), Math.max(z2, z3));

            int minA, maxA, minU, maxU, minV, maxV;
            if (axis == 0) {
                minA = minX; maxA = maxX; minU = minZ; maxU = maxZ; minV = minY; maxV = maxY;
            } else if (axis == 1) {
                minA = minY; maxA = maxY; minU = minX; maxU = maxX; minV = minZ; maxV = maxZ;
            } else {
                minA = minZ; maxA = maxZ; minU = minX; maxU = maxX; minV = minY; maxV = maxY;
            }

            int spanA = maxA - minA;
            int spanU = maxU - minU;
            int spanV = maxV - minV;
            if (slice == 0 || spanA > 8 || spanU < 2032 || spanU > 2064 || spanV < 2032 || spanV > 2064) {
                resid.copyQuad(qa);
                continue;
            }
            int coordA = (minA + maxA) >> 1;
            int fracA = coordA & 2047;
            int fracU = minU & 2047;
            int fracV = minV & 2047;
            if ((fracA > 8 && fracA < 2040) || (fracU > 8 && fracU < 2040) || (fracV > 8 && fracV < 2040)) {
                resid.copyQuad(qa);
                if (farGrid != null && solid && dir == TerrainMesh.POS_Y
                        && (fracU <= 8 || fracU >= 2040) && (fracV <= 8 || fracV >= 2040)
                        && fracA > 8 && fracA < 2040) {
                    int sPlane = (coordA >> 11) - 8;
                    int sBu = ((minU + 1024) >> 11) - 8;
                    int sBv = ((minV + 1024) >> 11) - 8;
                    int sBa = sPlane - 1;
                    if (sBa < 0 && sPlane == 0) sBa = 0;
                    if (sBa >= 0 && sBa < 16 && sBu >= 0 && sBu < 16 && sBv >= 0 && sBv < 16) {
                        int c0 = memGetInt(qa + 8), c1 = memGetInt(qa + 24), c2 = memGetInt(qa + 40), c3 = memGetInt(qa + 56);
                        int vr = ((c0 & 0xFF) + (c1 & 0xFF) + (c2 & 0xFF) + (c3 & 0xFF)) >> 2;
                        int vg = (((c0 >>> 8) & 0xFF) + ((c1 >>> 8) & 0xFF) + ((c2 >>> 8) & 0xFF) + ((c3 >>> 8) & 0xFF)) >> 2;
                        int vb = (((c0 >>> 16) & 0xFF) + ((c1 >>> 16) & 0xFF) + ((c2 >>> 16) & 0xFF) + ((c3 >>> 16) & 0xFF)) >> 2;
                        int lm0 = memGetShort(qa + 6) & 0xFFFF, lm1 = memGetShort(qa + 22) & 0xFFFF,
                            lm2 = memGetShort(qa + 38) & 0xFFFF, lm3 = memGetShort(qa + 54) & 0xFFFF;
                        int lmU = ((lm0 & 0xFF) + (lm1 & 0xFF) + (lm2 & 0xFF) + (lm3 & 0xFF)) >> 2;
                        int lmV = (((lm0 >>> 8) & 0xFF) + ((lm1 >>> 8) & 0xFF) + ((lm2 >>> 8) & 0xFF) + ((lm3 >>> 8) & 0xFF)) >> 2;
                        int gx = sBu >>> 1, gy = sBa >>> 1, gz = sBv >>> 1;
                        int fc2 = (gy << 6) | (gz << 3) | gx;
                        farGrid.occ[fc2] = true;
                        int idx = farDirOff + fc2;
                        int cnt = farGrid.count[idx] & 0xFF;
                        int weight = 4;
                        if (cnt == 0) {
                            farGrid.sumR[idx] = vr; farGrid.sumG[idx] = vg; farGrid.sumB[idx] = vb; farGrid.sumA[idx] = 255;
                            farGrid.sumLmU[idx] = lmU; farGrid.sumLmV[idx] = lmV;
                            farGrid.count[idx] = 1;
                            farGrid.bestSlice[idx] = (short) slice;
                            farGrid.bestOrient[idx] = 0;
                            farGrid.bestWeight[idx] = (byte) weight;
                            farSliceMask |= 1 << gy;
                        } else if ((farGrid.bestSlice[idx] & 0xFFFF) == slice) {
                            if (cnt < 120) {
                                farGrid.sumR[idx] += vr; farGrid.sumG[idx] += vg; farGrid.sumB[idx] += vb; farGrid.sumA[idx] += 255;
                                farGrid.sumLmU[idx] += lmU; farGrid.sumLmV[idx] += lmV;
                                farGrid.count[idx] = (byte) (cnt + 1);
                            }
                            farGrid.bestWeight[idx] = (byte) Math.max(farGrid.bestWeight[idx] & 0xFF, weight + 1);
                        } else if (weight >= (farGrid.bestWeight[idx] & 0xFF)) {
                            farGrid.sumR[idx] = vr; farGrid.sumG[idx] = vg; farGrid.sumB[idx] = vb; farGrid.sumA[idx] = 255;
                            farGrid.sumLmU[idx] = lmU; farGrid.sumLmV[idx] = lmV;
                            farGrid.count[idx] = 1;
                            farGrid.bestSlice[idx] = (short) slice;
                            farGrid.bestOrient[idx] = 0;
                            farGrid.bestWeight[idx] = (byte) (weight + 1);
                        }
                    }
                }
                continue;
            }

            int plane = ((coordA + 1024) >> 11) - 8;
            int bu = ((minU + 1024) >> 11) - 8;
            int bv = ((minV + 1024) >> 11) - 8;
            if (plane < 0 || plane > 16 || bu < 0 || bu > 15 || bv < 0 || bv > 15) {
                resid.copyQuad(qa);
                continue;
            }

            int cell = (plane << 8) | (bv << 4) | bu;

            if (!solid && hasGrassOverlays && slice == grassOverlaySlice
                    && (grassConsumed[occDirOffset + (cell >>> 6)] & (1L << (cell & 63))) != 0L) {
                continue;
            }

            int su0 = su0Arr[slice], sv0 = sv0Arr[slice], su1 = su1Arr[slice], sv1 = sv1Arr[slice];
            int minUvU = Math.min(Math.min(u0, u1), Math.min(u2, u3));
            int maxUvU = Math.max(Math.max(u0, u1), Math.max(u2, u3));
            int minUvV = Math.min(Math.min(v0, v1), Math.min(v2, v3));
            int maxUvV = Math.max(Math.max(v0, v1), Math.max(v2, v3));
            int spriteW = su1 - su0;
            int spriteH = sv1 - sv0;
            if (spriteW <= 0 || spriteH <= 0
                    || (exactOnly
                        ? (Math.abs(minUvU - su0) > 8 || Math.abs(maxUvU - su1) > 8 || Math.abs(minUvV - sv0) > 8 || Math.abs(maxUvV - sv1) > 8)
                        : ((maxUvU - minUvU) * 10 < spriteW * 8 || (maxUvV - minUvV) * 10 < spriteH * 8))) {
                resid.copyQuad(qa);
                continue;
            }

            int orient;
            if ((sFlags & BlockTextureArray.FLAG_ISOTROPIC) != 0) {
                orient = 0;
            } else {
                orient = detectOrient(axis,
                        x0, y0, z0, u0, v0,
                        x1, y1, z1, u1, v1,
                        x2, y2, z2, u2, v2,
                        x3, y3, z3, u3, v3,
                        (minU + maxU) >> 1, (minV + maxV) >> 1,
                        (su0 + su1) >> 1, (sv0 + sv1) >> 1);
                if (orient < 0) {
                    resid.copyQuad(qa);
                    continue;
                }
            }

            if ((planeMask & (1 << plane)) == 0) {
                Arrays.fill(active, plane << 8, (plane + 1) << 8, false);
                planeMask |= 1 << plane;
            }
            if (active[cell]) {
                resid.copyQuad(qa);
                continue;
            }

            int c0 = memGetInt(qa + 8), c1 = memGetInt(qa + 24), c2 = memGetInt(qa + 40), c3 = memGetInt(qa + 56);
            int lm0 = memGetShort(qa + 6) & 0xFFFF;
            if (exactOnly) {
                int lm1 = memGetShort(qa + 22) & 0xFFFF;
                int lm2 = memGetShort(qa + 38) & 0xFFFF;
                int lm3 = memGetShort(qa + 54) & 0xFFFF;
                if (c0 != c1 || c1 != c2 || c2 != c3 || lm0 != lm1 || lm1 != lm2 || lm2 != lm3) {
                    if (solid) solidFaceOcc[occDirOffset + (cell >>> 6)] |= 1L << (cell & 63);
                    resid.copyQuad(qa);
                    continue;
                }
            }
            int vr = exactOnly ? (c0 & 0xFF) : (((c0 & 0xFF) + (c1 & 0xFF) + (c2 & 0xFF) + (c3 & 0xFF)) >> 2);
            int vg = exactOnly ? ((c0 >>> 8) & 0xFF) : ((((c0 >>> 8) & 0xFF) + ((c1 >>> 8) & 0xFF) + ((c2 >>> 8) & 0xFF) + ((c3 >>> 8) & 0xFF)) >> 2);
            int vb = exactOnly ? ((c0 >>> 16) & 0xFF) : ((((c0 >>> 16) & 0xFF) + ((c1 >>> 16) & 0xFF) + ((c2 >>> 16) & 0xFF) + ((c3 >>> 16) & 0xFF)) >> 2);
            int va = 255;
            int lmU = exactOnly ? (lm0 & 0xFF) : (((memGetByte(qa + 6) & 0xFF) + (memGetByte(qa + 22) & 0xFF)
                    + (memGetByte(qa + 38) & 0xFF) + (memGetByte(qa + 54) & 0xFF)) >> 2);
            int lmV = exactOnly ? ((lm0 >>> 8) & 0xFF) : (((memGetByte(qa + 7) & 0xFF) + (memGetByte(qa + 23) & 0xFF)
                    + (memGetByte(qa + 39) & 0xFF) + (memGetByte(qa + 55) & 0xFF)) >> 2);

            byte coplanar = 0;
            if (solid) {
                solidFaceOcc[occDirOffset + (cell >>> 6)] |= 1L << (cell & 63);
                if (hasGrassOverlays && slice == grassSideSlice
                        && (grassPresent[occDirOffset + (cell >>> 6)] & (1L << (cell & 63))) != 0L
                        && (!exactOnly || (vr == vg && vg == vb && (grassLm[cellDirOffset + cell] & 0xFFFF) == lm0))) {
                    int ovRgb = grassRgb[cellDirOffset + cell];
                    va = vr;
                    vr = ovRgb & 0xFF;
                    vg = (ovRgb >>> 8) & 0xFF;
                    vb = (ovRgb >>> 16) & 0xFF;
                    slice = grassFusedSlice;
                    grassConsumed[occDirOffset + (cell >>> 6)] |= 1L << (cell & 63);
                    fusedGrass++;
                }
            } else {
                if ((sFlags & BlockTextureArray.FLAG_OVERLAY) != 0
                        || (solidFaceOcc[occDirOffset + (cell >>> 6)] & (1L << (cell & 63))) != 0L) {
                    coplanar = 1;
                }
            }

            long key;
            if (exactOnly) {
                key = ((long) (slice & 0x7FF) << 52)
                        | ((long) (orient & 7) << 49)
                        | ((long) (coplanar & 1) << 48)
                        | ((long) (va & 0xFF) << 40)
                        | ((long) (vr & 0xFF) << 32)
                        | ((long) (vg & 0xFF) << 24)
                        | ((long) (vb & 0xFF) << 16)
                        | ((long) (lmV & 0xFF) << 8)
                        | (lmU & 0xFF);
            } else {
                int qr = vr >>> 5, qg = vg >>> 5, qb = vb >>> 5, qaQ = va >>> 5;
                int qlu = lmU >>> 5, qlv = lmV >>> 5;
                key = ((long) slice << 26)
                        | ((long) orient << 23)
                        | ((long) coplanar << 22)
                        | ((long) qaQ << 19)
                        | ((long) qr << 16)
                        | ((long) qg << 13)
                        | ((long) qb << 10)
                        | ((long) qlu << 4)
                        | qlv;
            }

            active[cell] = true;
            mergeKey[cell] = key;
            cellColor[cell] = (va << 24) | (vb << 16) | (vg << 8) | vr;
            cellLm[cell] = (short) ((lmV << 8) | lmU);
            cellSlice[cell] = (short) slice;
            cellOrient[cell] = (byte) orient;
            cellCoplanar[cell] = coplanar;

            if (farGrid != null) {
                int ba = plane - posDir;
                if (ba >= 0 && ba < 16) {
                    int gx = (axis == 0 ? ba : bu) >>> 1;
                    int gy = (axis == 1 ? ba : bv) >>> 1;
                    int gz = (axis == 2 ? ba : (axis == 0 ? bu : bv)) >>> 1;
                    int fc2 = (gy << 6) | (gz << 3) | gx;
                    farGrid.occ[fc2] = true;
                    int idx = farDirOff + fc2;
                    int cnt = farGrid.count[idx] & 0xFF;
                    int weight = ((sFlags & BlockTextureArray.FLAG_ORE) != 0 || slice == grassFusedSlice) ? 3 : 2;
                    if (cnt == 0) {
                        farGrid.sumR[idx] = vr;
                        farGrid.sumG[idx] = vg;
                        farGrid.sumB[idx] = vb;
                        farGrid.sumA[idx] = va;
                        farGrid.sumLmU[idx] = lmU;
                        farGrid.sumLmV[idx] = lmV;
                        farGrid.count[idx] = 1;
                        farGrid.bestSlice[idx] = (short) slice;
                        farGrid.bestOrient[idx] = (byte) orient;
                        farGrid.bestWeight[idx] = (byte) weight;
                        int sl2 = axis == 0 ? gx : (axis == 1 ? gy : gz);
                        farSliceMask |= 1 << sl2;
                    } else if ((farGrid.bestSlice[idx] & 0xFFFF) == slice) {
                        if (cnt < 120) {
                            farGrid.sumR[idx] += vr;
                            farGrid.sumG[idx] += vg;
                            farGrid.sumB[idx] += vb;
                            farGrid.sumA[idx] += va;
                            farGrid.sumLmU[idx] += lmU;
                            farGrid.sumLmV[idx] += lmV;
                            farGrid.count[idx] = (byte) (cnt + 1);
                        }
                        farGrid.bestWeight[idx] = (byte) Math.min(120, (farGrid.bestWeight[idx] & 0xFF) + weight);
                    } else if (weight > (farGrid.bestWeight[idx] & 0xFF)) {
                        farGrid.sumR[idx] = vr;
                        farGrid.sumG[idx] = vg;
                        farGrid.sumB[idx] = vb;
                        farGrid.sumA[idx] = va;
                        farGrid.sumLmU[idx] = lmU;
                        farGrid.sumLmV[idx] = lmV;
                        farGrid.count[idx] = 1;
                        farGrid.bestSlice[idx] = (short) slice;
                        farGrid.bestOrient[idx] = (byte) orient;
                        farGrid.bestWeight[idx] = (byte) weight;
                    }
                }
            }
        }

        if (farGrid != null) farGrid.dirSliceMask[dir] = farSliceMask;
        if (fusedGrass > 0) STAT_FUSED_GRASS.addAndGet(fusedGrass);
        if (droppedMicro > 0) STAT_DROPPED_MICRO.addAndGet(droppedMicro);
        if (planeMask == 0) return;

        for (int p = 0; p < PLANES; p++) {
            if ((planeMask & (1 << p)) == 0) continue;
            int base = p << 8;
            for (int v = 0; v < 16; v++) {
                for (int u = 0; u < 16; u++) {
                    int c = base | (v << 4) | u;
                    if (!active[c]) continue;
                    long key = mergeKey[c];
                    int w = 1;
                    while (u + w < 16 && active[c + w] && mergeKey[c + w] == key) w++;
                    int h = 1;
                    outer:
                    while (v + h < 16) {
                        int row = base | ((v + h) << 4) | u;
                        for (int k = 0; k < w; k++) {
                            if (!active[row + k] || mergeKey[row + k] != key) break outer;
                        }
                        h++;
                    }
                    int avgR = 0, avgG = 0, avgB = 0, avgA = 0, cells = w * h;
                    for (int dy2 = 0; dy2 < h; dy2++) {
                        int row = base | ((v + dy2) << 4) | u;
                        for (int dx2 = 0; dx2 < w; dx2++) {
                            int col = cellColor[row + dx2];
                            avgR += col & 0xFF;
                            avgG += (col >>> 8) & 0xFF;
                            avgB += (col >>> 16) & 0xFF;
                            avgA += (col >>> 24) & 0xFF;
                            active[row + dx2] = false;
                        }
                    }
                    int abgr = ((avgA / cells) << 24) | ((avgB / cells) << 16) | ((avgG / cells) << 8) | (avgR / cells);
                    emitTexQuad(greedyOut, dir, p, u, v, w, h, abgr, cellLm[c],
                            cellSlice[c] & 0xFFFF, cellOrient[c] & 7, cellCoplanar[c] != 0);
                }
            }
        }
    }

    private static void emitFarGreedyDir(Scratch sc, FarGrid grid, boolean[] extraOcc,
                                         ByteBufScratch out, int dir, boolean watertightSkirts) {
        int axis = (dir == TerrainMesh.POS_X || dir == TerrainMesh.NEG_X) ? 0
                : (dir == TerrainMesh.POS_Y || dir == TerrainMesh.NEG_Y) ? 1 : 2;
        int dx = dir == TerrainMesh.POS_X ? 1 : (dir == TerrainMesh.NEG_X ? -1 : 0);
        int dy = dir == TerrainMesh.POS_Y ? 1 : (dir == TerrainMesh.NEG_Y ? -1 : 0);
        int dz = dir == TerrainMesh.POS_Z ? 1 : (dir == TerrainMesh.NEG_Z ? -1 : 0);
        boolean posDir = (dx > 0 || dy > 0 || dz > 0);
        int sliceMask = grid.dirSliceMask[dir];
        int dirOff = dir * CELLS2;

        boolean[] occ = grid.occ;
        boolean[] active = sc.active2;
        long[] mergeKey = sc.mergeKey2;
        int[] cellColor = sc.cellColor2;
        short[] cellLm = sc.cellLm2;
        short[] cellSlice = sc.cellSlice2;
        byte[] cellOrient = sc.cellOrient2;

        for (int s = 0; s < 8; s++) {
            if (!watertightSkirts && (sliceMask & (1 << s)) == 0) continue;
            Arrays.fill(active, false);
            boolean anyInSlice = false;
            for (int v = 0; v < 8; v++) {
                for (int u = 0; u < 8; u++) {
                    int gx = axis == 0 ? s : u;
                    int gy = axis == 1 ? s : v;
                    int gz = axis == 2 ? s : (axis == 0 ? u : v);
                    int c2 = (gy << 6) | (gz << 3) | gx;
                    int idx = dirOff + c2;
                    int n = grid.count[idx] & 0xFF;

                    int ngx = gx + dx, ngy = gy + dy, ngz = gz + dz;
                    boolean neighborInside = (ngx | ngy | ngz) >= 0 && ngx < 8 && ngy < 8 && ngz < 8;
                    if (neighborInside) {
                        int nc = (ngy << 6) | (ngz << 3) | ngx;
                        if (occ[nc] || (extraOcc != null && extraOcc[nc])) continue;
                    }

                    int r, g, b, a, lmU, lmV, sl, or;
                    if (n > 0) {
                        r = grid.sumR[idx] / n;
                        g = grid.sumG[idx] / n;
                        b = grid.sumB[idx] / n;
                        a = grid.sumA[idx] / n;
                        lmU = grid.sumLmU[idx] / n;
                        lmV = grid.sumLmV[idx] / n;
                        sl = grid.bestSlice[idx] & 0xFFFF;
                        or = grid.bestOrient[idx] & 7;
                    } else if (watertightSkirts && occ[c2]) {
                        int topIdx = TerrainMesh.POS_Y * CELLS2 + c2;
                        int nTop = grid.count[topIdx] & 0xFF;
                        if (nTop == 0) continue;
                        lmV = grid.sumLmV[topIdx] / nTop;
                        if (lmV < 140) continue;
                        r = grid.sumR[topIdx] / nTop;
                        g = grid.sumG[topIdx] / nTop;
                        b = grid.sumB[topIdx] / nTop;
                        a = grid.sumA[topIdx] / nTop;
                        lmU = grid.sumLmU[topIdx] / nTop;
                        sl = grid.bestSlice[topIdx] & 0xFFFF;
                        or = 0;
                    } else {
                        continue;
                    }

                    int qr = r >>> 5, qg = g >>> 5, qb = b >>> 5, qaQ = a >>> 5;
                    int qlu = lmU >>> 5, qlv = lmV >>> 5;
                    int i2d = (v << 3) | u;
                    active[i2d] = true;
                    anyInSlice = true;
                    mergeKey[i2d] = ((long) sl << 26)
                            | ((long) or << 23)
                            | ((long) qaQ << 19)
                            | ((long) qr << 16)
                            | ((long) qg << 13)
                            | ((long) qb << 10)
                            | ((long) qlu << 4)
                            | qlv;
                    cellColor[i2d] = (a << 24) | (b << 16) | (g << 8) | r;
                    cellLm[i2d] = (short) ((lmV << 8) | lmU);
                    cellSlice[i2d] = (short) sl;
                    cellOrient[i2d] = (byte) or;
                }
            }
            if (!anyInSlice) continue;

            int pBlock = posDir ? ((s + 1) << 1) : (s << 1);
            for (int v = 0; v < 8; v++) {
                for (int u = 0; u < 8; u++) {
                    int c = (v << 3) | u;
                    if (!active[c]) continue;
                    long key = mergeKey[c];
                    int w = 1;
                    while (u + w < 8 && active[c + w] && mergeKey[c + w] == key) w++;
                    int h = 1;
                    outer:
                    while (v + h < 8) {
                        int row = ((v + h) << 3) | u;
                        for (int k = 0; k < w; k++) {
                            if (!active[row + k] || mergeKey[row + k] != key) break outer;
                        }
                        h++;
                    }
                    int avgR = 0, avgG = 0, avgB = 0, avgA = 0, cells = w * h;
                    for (int dy2 = 0; dy2 < h; dy2++) {
                        int row = ((v + dy2) << 3) | u;
                        for (int dx2 = 0; dx2 < w; dx2++) {
                            int col = cellColor[row + dx2];
                            avgR += col & 0xFF;
                            avgG += (col >>> 8) & 0xFF;
                            avgB += (col >>> 16) & 0xFF;
                            avgA += (col >>> 24) & 0xFF;
                            active[row + dx2] = false;
                        }
                    }
                    int abgr = ((avgA / cells) << 24) | ((avgB / cells) << 16) | ((avgG / cells) << 8) | (avgR / cells);
                    emitTexQuad(out, dir, pBlock, u << 1, v << 1, w << 1, h << 1,
                            abgr, cellLm[c], cellSlice[c] & 0xFFFF, cellOrient[c] & 7, false);
                }
            }
        }
    }

    private static int detectOrient(int axis,
                                    int x0, int y0, int z0, int u0, int v0,
                                    int x1, int y1, int z1, int u1, int v1,
                                    int x2, int y2, int z2, int u2, int v2,
                                    int x3, int y3, int z3, int u3, int v3,
                                    int midU, int midV, int suMid, int svMid) {
        int c0u = 0, c0v = 0, c1u = 0, c1v = 0, c2u = 0, c2v = 0, c3u = 0, c3v = 0;
        int seen = 0;
        for (int k = 0; k < 4; k++) {
            int px, py, pz, au, av;
            if (k == 0) { px = x0; py = y0; pz = z0; au = u0; av = v0; }
            else if (k == 1) { px = x1; py = y1; pz = z1; au = u1; av = v1; }
            else if (k == 2) { px = x2; py = y2; pz = z2; au = u2; av = v2; }
            else { px = x3; py = y3; pz = z3; au = u3; av = v3; }

            int pu = axis == 0 ? pz : px;
            int pv = axis == 1 ? pz : py;
            int idx = (pu > midU ? 1 : 0) | (pv > midV ? 2 : 0);
            int su = au > suMid ? 1 : 0;
            int sv = av > svMid ? 1 : 0;
            seen |= 1 << idx;
            switch (idx) {
                case 0 -> { c0u = su; c0v = sv; }
                case 1 -> { c1u = su; c1v = sv; }
                case 2 -> { c2u = su; c2v = sv; }
                default -> { c3u = su; c3v = sv; }
            }
        }
        if (seen != 0xF) return -1;

        int duU = c1u - c0u, duV = c1v - c0v;
        int dvU = c2u - c0u, dvV = c2v - c0v;
        if (c3u != c0u + duU + dvU || c3v != c0v + duV + dvV) return -1;

        if (duV == 0 && dvU == 0 && (duU == 1 || duU == -1) && (dvV == 1 || dvV == -1)) {
            return (duU < 0 ? 1 : 0) | (dvV < 0 ? 2 : 0);
        }
        if (duU == 0 && dvV == 0 && (duV == 1 || duV == -1) && (dvU == 1 || dvU == -1)) {
            return 4 | (dvU < 0 ? 1 : 0) | (duV < 0 ? 2 : 0);
        }
        return -1;
    }

    private static void emitTexQuad(ByteBufScratch out, int dir, int p, int u, int v, int w, int h,
                                    int abgr, short lm, int slice, int orient, boolean coplanar) {
        int off = out.len;
        out.ensure(off + 64);
        byte[] buf = out.buf;

        int u0 = u, u1 = u + w;
        int v0 = v, v1 = v + h;
        int sliceBits = (slice << 16) | (coplanar ? COPLANAR_BIT : 0);

        switch (dir) {
            case TerrainMesh.POS_Y -> {
                putTexVert(buf, off,      u0, p, v0, 0, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 16, u0, p, v1, 0, h, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 32, u1, p, v1, w, h, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 48, u1, p, v0, w, 0, w, h, orient, sliceBits, lm, abgr);
            }
            case TerrainMesh.NEG_Y -> {
                putTexVert(buf, off,      u0, p, v1, 0, h, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 16, u0, p, v0, 0, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 32, u1, p, v0, w, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 48, u1, p, v1, w, h, w, h, orient, sliceBits, lm, abgr);
            }
            case TerrainMesh.POS_X -> {
                putTexVert(buf, off,      p, v1, u1, w, h, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 16, p, v0, u1, w, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 32, p, v0, u0, 0, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 48, p, v1, u0, 0, h, w, h, orient, sliceBits, lm, abgr);
            }
            case TerrainMesh.NEG_X -> {
                putTexVert(buf, off,      p, v1, u0, 0, h, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 16, p, v0, u0, 0, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 32, p, v0, u1, w, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 48, p, v1, u1, w, h, w, h, orient, sliceBits, lm, abgr);
            }
            case TerrainMesh.POS_Z -> {
                putTexVert(buf, off,      u0, v1, p, 0, h, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 16, u0, v0, p, 0, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 32, u1, v0, p, w, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 48, u1, v1, p, w, h, w, h, orient, sliceBits, lm, abgr);
            }
            case TerrainMesh.NEG_Z -> {
                putTexVert(buf, off,      u1, v1, p, w, h, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 16, u1, v0, p, w, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 32, u0, v0, p, 0, 0, w, h, orient, sliceBits, lm, abgr);
                putTexVert(buf, off + 48, u0, v1, p, 0, h, w, h, orient, sliceBits, lm, abgr);
            }
            default -> {
                return;
            }
        }
        out.len = off + 64;
    }

    private static void putTexVert(byte[] buf, int o, int bx, int by, int bz,
                                   int lu, int lv, int w, int h, int orient, int sliceBits,
                                   short lm, int abgr) {
        int px = (bx + 8) << 11;
        int py = (by + 8) << 11;
        int pz = (bz + 8) << 11;

        int tu, tv;
        switch (orient) {
            case 0 -> { tu = lu;     tv = lv; }
            case 1 -> { tu = w - lu; tv = lv; }
            case 2 -> { tu = lu;     tv = h - lv; }
            case 3 -> { tu = w - lu; tv = h - lv; }
            case 4 -> { tu = lv;     tv = lu; }
            case 5 -> { tu = h - lv; tv = lu; }
            case 6 -> { tu = lv;     tv = w - lu; }
            default -> { tu = h - lv; tv = w - lu; }
        }
        int packedW = sliceBits | ((tv & 0xFF) << 8) | (tu & 0xFF);

        buf[o]      = (byte) px;
        buf[o + 1]  = (byte) (px >>> 8);
        buf[o + 2]  = (byte) py;
        buf[o + 3]  = (byte) (py >>> 8);
        buf[o + 4]  = (byte) pz;
        buf[o + 5]  = (byte) (pz >>> 8);
        buf[o + 6]  = (byte) lm;
        buf[o + 7]  = (byte) (lm >>> 8);
        buf[o + 8]  = (byte) abgr;
        buf[o + 9]  = (byte) (abgr >>> 8);
        buf[o + 10] = (byte) (abgr >>> 16);
        buf[o + 11] = (byte) (abgr >>> 24);
        buf[o + 12] = (byte) packedW;
        buf[o + 13] = (byte) (packedW >>> 8);
        buf[o + 14] = (byte) (packedW >>> 16);
        buf[o + 15] = (byte) (packedW >>> 24);
    }

    public static void logStats() {
        long inS = STAT_IN_SOLID.get();
        long inC = STAT_IN_CUTOUT.get();
        long outSG = STAT_OUT_SOLID_GREEDY.get();
        long outCG = STAT_OUT_CUTOUT_GREEDY.get();
        long outRS = STAT_OUT_RESID_SOLID.get();
        long outRC = STAT_OUT_RESID_CUTOUT.get();
        long outFS = STAT_OUT_FAR_SOLID.get();
        long outFC = STAT_OUT_FAR_CUTOUT.get();
        long inTot = inS + inC;
        long t1Tot = outSG + outCG + outRS + outRC;
        long t2Tot = outFS + outFC;
        if (inTot > 0) {
            DX11Mod.detail("[lod] 2-tier textured: in={} -> T1={} ({}x: SG={} CG={} rS={} rC={}) | T2={} ({}x: fS={} fC={}) | fusedGrass={} droppedMicro={}",
                    inTot, t1Tot, String.format(java.util.Locale.ROOT, "%.2f", (double) inTot / Math.max(1L, t1Tot)),
                    outSG, outCG, outRS, outRC,
                    t2Tot, String.format(java.util.Locale.ROOT, "%.1f", (double) inTot / Math.max(1L, t2Tot)),
                    outFS, outFC, STAT_FUSED_GRASS.get(), STAT_DROPPED_MICRO.get());
        }
    }
}
