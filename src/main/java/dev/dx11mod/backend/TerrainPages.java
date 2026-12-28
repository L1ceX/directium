package dev.dx11mod.backend;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderPass;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.d3d.D3D11;
import dev.dx11mod.d3d.FFI;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.SectionBuffers;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

final class TerrainPages {
    static boolean ENABLED, DIRECT, FACE_CULL, FOG_CULL, EXACT_QUADS, MERGE_SMALL_CLUSTERS;
    static final boolean ZERO_PAD_CLUSTERS = !"false".equalsIgnoreCase(System.getProperty("dx11mod.zeroPadClusters"));
    static int OPAQUE_BANDS;
    static {
        reloadFlags();
    }

    static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.pulled"));
        DIRECT = ENABLED && !"false".equals(System.getProperty("dx11mod.direct"));
        FACE_CULL = !"false".equals(System.getProperty("dx11mod.faceCull"));
        FOG_CULL = !"false".equals(System.getProperty("dx11mod.fogCull"));
        EXACT_QUADS = "true".equals(System.getProperty("dx11mod.exactQuads"));
        MERGE_SMALL_CLUSTERS = "true".equalsIgnoreCase(System.getProperty("dx11mod.mergeSmallClusters"));
        OPAQUE_BANDS = Integer.getInteger("dx11mod.opaqueBands", 0);
    }

    static final int PAGE_LIMIT = 1 << 21;
    private static final int LARGE_OPAQUE_PAGE_LIMIT = 1 << 23;
    private static final int XLARGE_OPAQUE_PAGE_LIMIT = 1 << 24;
    private static final int MIN_PAGE = 1 << 16;
    private static final int MIN_OPAQUE_PAGE_SMALL = 1 << 21;
    private static final int MIN_OPAQUE_PAGE_LARGE = 1 << 22;
    private static final int UPLOAD_PADDING = 256;
    private static final int FRAME_BYTES = 80;
    private static final int TABLE_INTS = 8;

    private static final int[] FADE_LUT = new int[256];
    static {
        for (int i = 0; i < 256; i++) FADE_LUT[i] = Float.floatToRawIntBits(i / 255.0f);
    }

    private static int quantizeFadeBits(float fv) {
        int q = (int) (fv * 255.0f + 0.5f);
        return q <= 0 ? 0 : (q >= 255 ? 0x3f800000 : FADE_LUT[q]);
    }

    static final int[] VIS_CLUSTERS = {256, 64, 16, 4, 1};
    static final int VIS_CLUSTER_COUNT = VIS_CLUSTERS.length;

    static final int[] CLASS_QUADS;
    private static final int CLASS_STEPS = Math.max(1, Math.min(4, Integer.getInteger("dx11mod.classSteps", 1)));
    static {
        IntArrayList classes = new IntArrayList();
        for (int k = 2; k <= 15; k++) {
            for (int j = 0; j < (k < 15 ? CLASS_STEPS : 1); j++) {
                classes.add((int) Math.ceil((1 << k) * Math.pow(2, j / (double) CLASS_STEPS)));
            }
        }
        CLASS_QUADS = classes.toIntArray();
    }
    static final int CLASSES = CLASS_QUADS.length;
    private static final int CLASS_LUT_MAX = 4096;
    private static final byte[] CLASS_LUT = new byte[CLASS_LUT_MAX + 1];
    static {
        for (int q = 0; q <= CLASS_LUT_MAX; q++) CLASS_LUT[q] = (byte) computeClassOf(q);
    }
    static final int INSTANCE_BYTES = 16;

    private final D3D11Device device;
    private boolean failed;
    private int cachedOpaqueLimit = -1;
    private int cachedNonOpaqueLimit = -1;

    TerrainPages(D3D11Device device) {
        this.device = device;
    }

    private int opaquePageLimit() {
        if (cachedOpaqueLimit < 0) {
            long vram = device.swapchain().dedicatedVideoMemory();
            cachedOpaqueLimit = vram >= (3500L << 20) ? XLARGE_OPAQUE_PAGE_LIMIT
                    : vram >= (900L << 20) ? LARGE_OPAQUE_PAGE_LIMIT : PAGE_LIMIT;
        }
        return cachedOpaqueLimit;
    }

    private int nonOpaquePageLimit() {
        if (cachedNonOpaqueLimit < 0) {
            long vram = device.swapchain().dedicatedVideoMemory();
            cachedNonOpaqueLimit = vram >= (1800L << 20) ? LARGE_OPAQUE_PAGE_LIMIT : PAGE_LIMIT;
        }
        return cachedNonOpaqueLimit;
    }

    private int initialOpaquePage() {
        long vram = device.swapchain().dedicatedVideoMemory();
        return vram >= (1800L << 20) ? MIN_OPAQUE_PAGE_LARGE : MIN_OPAQUE_PAGE_SMALL;
    }

    private static boolean isOpaqueLayer(String layer) {
        return "solid".equals(layer) || "cutout".equals(layer);
    }

    static final class Page {
        final String layer;
        long buffer;
        long srv;
        long posBuffer;
        long posSrv;
        int capacity;
        int top;
        int allocations;
        int maxFree;
        final TreeMap<Integer, Integer> free = new TreeMap<>();
        boolean disposed;
        int globalSlot = -1;
        int frameSlot = -1;

        Page(String layer) {
            this.layer = layer;
        }
    }

    private final Map<String, List<Page>> pages = new HashMap<>();
    private int opaqueSlotMask;
    private long pageGrowSeq;

    private long posScratch = nmemAlloc(65536);
    private int posScratchBytes = 65536;

    private float[] @Nullable [] sectionCentroids = new float[4096][];
    private long[] sectionPlaneKey = new long[4096];
    private int[] sectionMinY = new int[4096];
    private int[] sectionMaxY = new int[4096];

    private int allocOpaqueSlot() {
        for (int i = 0; i < VisBuffer.MAX_PAGES; i++) {
            int bit = 1 << i;
            if ((opaqueSlotMask & bit) == 0) {
                opaqueSlotMask |= bit;
                return i;
            }
        }
        return -1;
    }

    private void freeOpaqueSlot(int slot) {
        if (slot >= 0 && slot < VisBuffer.MAX_PAGES) opaqueSlotMask &= ~(1 << slot);
    }

    void allocate(D3D11Buffer owner, String layer, int vertices, int sx, int sy, int sz) {
        boolean opaque = isOpaqueLayer(layer);
        String key = opaque ? "opaque" : layer;
        int limit = opaque ? opaquePageLimit() : nonOpaquePageLimit();
        List<Page> list = pages.computeIfAbsent(key, l -> new ArrayList<>());
        int start = -1;
        Page page = null;
        for (Page candidate : list) {
            start = tryAllocate(candidate, vertices, limit);
            if (start >= 0) {
                page = candidate;
                break;
            }
        }
        if (page == null) {
            page = new Page(key);
            if (opaque) page.globalSlot = allocOpaqueSlot();
            list.add(page);
            int initial = opaque ? initialOpaquePage() : MIN_PAGE;
            grow(page, Math.min(limit, Math.max(initial, vertices)));
            start = tryAllocate(page, vertices, limit);
        }
        page.allocations++;
        owner.page = page;
        owner.arenaStart = start;
        owner.sectionId = newSection(start, sx, sy, sz);
        owner.tableVertices = 0;
    }

    private int tryAllocate(Page page, int count, int limit) {
        if (count <= page.maxFree && !page.free.isEmpty()) {
            int seenMax = 0;
            for (Map.Entry<Integer, Integer> range : page.free.entrySet()) {
                int len = range.getValue();
                if (len < count) {
                    if (len > seenMax) seenMax = len;
                    continue;
                }
                int start = range.getKey();
                int rest = len - count;
                page.free.remove(start);
                if (rest > 0) page.free.put(start + count, rest);
                return start;
            }
            page.maxFree = seenMax;
        }
        if (page.top + count > page.capacity) {
            if (page.top + count > limit) return -1;
            grow(page, Math.min(limit, Math.max(page.top + count, page.capacity * 2)));
        }
        int start = page.top;
        page.top += count;
        return start;
    }

    private void grow(Page page, int capacity) {
        if (page.buffer != NULL) device.uploadRing.flushIfPending(page.buffer);
        if (page.posBuffer != NULL) device.uploadRing.flushIfPending(page.posBuffer);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long bytes = (long) capacity * TerrainMesh.COMPACT_STRIDE;
            long buffer = createRawBuffer(stack, bytes, D3D11_BIND_VERTEX_BUFFER | D3D11_BIND_SHADER_RESOURCE, "terrain page", false);
            if (page.buffer != NULL && page.top > 0) {
                ByteBuffer box = stack.calloc(4, 24);
                box.putInt(0, 0).putInt(4, 0).putInt(8, 0).putInt(12, page.top * TerrainMesh.COMPACT_STRIDE).putInt(16, 1).putInt(20, 1);
                FFI.com(device.context(), ID3D11DeviceContext_CopySubresourceRegion, "vppiiiipip", buffer, 0, 0, 0, 0, page.buffer, 0, memAddress(box));
            }
            long oldSrv = page.srv, oldBuf = page.buffer;
            page.srv = page.buffer = NULL;
            D3D11.release(oldSrv);
            D3D11.release(oldBuf);
            page.buffer = buffer;
            page.srv = createRawView(stack, buffer, bytes);

            if ("opaque".equals(page.layer) && VisBuffer.needsPosBuffer()) {
                long streamBytes = (long) capacity * 8L;
                long posBuffer = createRawBuffer(stack, streamBytes, D3D11_BIND_SHADER_RESOURCE, "terrain pos page", false);
                if (page.top > 0 && page.posBuffer != NULL) {
                    ByteBuffer box = stack.calloc(4, 24);
                    box.putInt(0, 0).putInt(4, 0).putInt(8, 0).putInt(12, page.top * 8).putInt(16, 1).putInt(20, 1);
                    FFI.com(device.context(), ID3D11DeviceContext_CopySubresourceRegion, "vppiiiipip", posBuffer, 0, 0, 0, 0, page.posBuffer, 0, memAddress(box));
                }
                long oldPosSrv = page.posSrv, oldPosBuf = page.posBuffer;
                page.posSrv = page.posBuffer = NULL;
                D3D11.release(oldPosSrv);
                D3D11.release(oldPosBuf);
                page.posBuffer = posBuffer;
                page.posSrv = createRawView(stack, posBuffer, streamBytes);
            }
            page.capacity = capacity;
            pageGrowSeq++;
        }
    }

    private long lodUploadScratch;
    private int lodUploadScratchBytes;

    void uploadLod(D3D11Buffer owner, VoxelLod.PreparedLod lod) {
        try {
            if (owner.lodPage != null) freeLod(owner);
            int verts = (lod.totalVerts + 3) & ~3;
            int bytes = lod.byteLength;
            if (verts <= 0 || bytes <= 0 || lod.vertices == null) return;
            int limit = opaquePageLimit();
            List<Page> list = pages.computeIfAbsent("opaque", l -> new ArrayList<>());
            int start = -1;
            Page page = null;
            for (Page candidate : list) {
                start = tryAllocate(candidate, verts, limit);
                if (start >= 0) {
                    page = candidate;
                    break;
                }
            }
            if (page == null) {
                page = new Page("opaque");
                page.globalSlot = allocOpaqueSlot();
                list.add(page);
                int initial = initialOpaquePage();
                grow(page, Math.min(limit, Math.max(initial, verts)));
                start = tryAllocate(page, verts, limit);
                if (start < 0) return;
            }
            page.allocations++;
            owner.lodPage = page;
            owner.lodArenaStart = start;
            owner.lodArenaCapacity = verts;
            owner.lodAtlasGen = lod.atlasGen;
            owner.lodSolidOff = start + lod.solidGreedyOffset;
            owner.lodSolidVerts = lod.solidGreedyVerts;
            owner.lodSolidGroups = lod.solidGreedyGroups;
            owner.lodCutoutOff = start + lod.cutoutGreedyOffset;
            owner.lodCutoutVerts = lod.cutoutGreedyVerts;
            owner.lodCutoutGroups = lod.cutoutGreedyGroups;
            owner.lodResidSolidOff = start + lod.residSolidOffset;
            owner.lodResidSolidVerts = lod.residSolidVerts;
            owner.lodResidSolidGroups = lod.residSolidGroups;
            owner.lodResidCutoutOff = start + lod.residCutoutOffset;
            owner.lodResidCutoutVerts = lod.residCutoutVerts;
            owner.lodResidCutoutGroups = lod.residCutoutGroups;
            owner.lodFarSolidOff = start + lod.farSolidOffset;
            owner.lodFarSolidVerts = lod.farSolidVerts;
            owner.lodFarSolidGroups = lod.farSolidGroups;
            owner.lodFarCutoutOff = start + lod.farCutoutOffset;
            owner.lodFarCutoutVerts = lod.farCutoutVerts;
            owner.lodFarCutoutGroups = lod.farCutoutGroups;

            if (lodUploadScratchBytes < bytes) {
                if (lodUploadScratch != NULL) nmemFree(lodUploadScratch);
                lodUploadScratchBytes = Math.max(bytes, Math.max(8192, lodUploadScratchBytes * 2));
                lodUploadScratch = nmemAlloc(lodUploadScratchBytes);
            }
            ByteBuffer tmp = memByteBuffer(lodUploadScratch, bytes);
            tmp.put(0, lod.vertices, 0, bytes);
            uploadRaw(page.buffer, (long) start * TerrainMesh.COMPACT_STRIDE, lodUploadScratch, bytes);
        } finally {
            VoxelLod.recycle(lod);
        }
    }

    private void freeLod(D3D11Buffer owner) {
        Page page = owner.lodPage;
        if (page == null) return;
        owner.lodPage = null;
        int start = owner.lodArenaStart, count = owner.lodArenaCapacity;
        owner.lodArenaStart = owner.lodArenaCapacity = owner.lodAtlasGen = 0;
        owner.lodSolidOff = owner.lodSolidVerts = 0;
        owner.lodCutoutOff = owner.lodCutoutVerts = 0;
        owner.lodResidSolidOff = owner.lodResidSolidVerts = 0;
        owner.lodResidCutoutOff = owner.lodResidCutoutVerts = 0;
        owner.lodFarSolidOff = owner.lodFarSolidVerts = 0;
        owner.lodFarCutoutOff = owner.lodFarCutoutVerts = 0;
        owner.lodSolidGroups = owner.lodCutoutGroups = owner.lodResidSolidGroups = owner.lodResidCutoutGroups
                = owner.lodFarSolidGroups = owner.lodFarCutoutGroups = null;
        if (!page.disposed) releasePageRange(page, start, count);
    }

    void free(D3D11Buffer owner) {
        freeLod(owner);
        Page page = owner.page;
        if (page == null || page.disposed) return;
        freeSection(owner.sectionId);
        owner.sectionId = -1;
        releasePageRange(page, owner.arenaStart, owner.arenaCapacity);
    }

    private void releasePageRange(Page page, int start, int count) {
        int s = start, length = count;
        Map.Entry<Integer, Integer> before = page.free.floorEntry(start);
        if (before != null && before.getKey() + before.getValue() == start) {
            s = before.getKey();
            length += before.getValue();
            page.free.remove(before.getKey());
        }
        Integer after = page.free.remove(start + count);
        if (after != null) length += after;
        if (s + length == page.top) {
            page.top = s;
        } else {
            page.free.put(s, length);
            if (length > page.maxFree) page.maxFree = length;
        }
        if (--page.allocations <= 0) {
            if (page.buffer != NULL) device.uploadRing.flushIfPending(page.buffer);
            if (page.posBuffer != NULL) device.uploadRing.flushIfPending(page.posBuffer);
            page.disposed = true;
            freeOpaqueSlot(page.globalSlot);
            page.globalSlot = -1;
            long oldPosSrv = page.posSrv, oldPosBuf = page.posBuffer, oldSrv = page.srv, oldBuf = page.buffer;
            page.posSrv = page.posBuffer = page.srv = page.buffer = NULL;
            D3D11.release(oldPosSrv);
            D3D11.release(oldPosBuf);
            D3D11.release(oldSrv);
            D3D11.release(oldBuf);
            List<Page> list = pages.get(page.layer);
            if (list != null) list.remove(page);
            pageGrowSeq++;
        }
    }

    void upload(D3D11Buffer owner, long byteOffsetInSection, long src, int length) {
        Page page = owner.page;
        if (page == null || page.disposed || length <= 0) return;
        uploadRaw(page.buffer, (long) owner.arenaStart * TerrainMesh.COMPACT_STRIDE + byteOffsetInSection, src, length);
        int verts = length / TerrainMesh.COMPACT_STRIDE;
        if (verts <= 0) return;
        int id = owner.sectionId;

        if ("opaque".equals(page.layer)) {
            boolean writePos = page.posBuffer != NULL && owner.solidLayer;
            boolean needAabb = HiZCuller.ENABLED && id >= 0;
            if (!writePos && !needAabb) return;
            long posDst = 0L;
            int streamBytes = verts * 8;
            if (writePos) {
                if (posScratchBytes < streamBytes) {
                    nmemFree(posScratch);
                    posScratchBytes = Math.max(streamBytes, posScratchBytes * 2);
                    posScratch = nmemAlloc(posScratchBytes);
                }
                posDst = posScratch;
            }
            int minX = 32, minY = 32, minZ = 32;
            int maxX = -1, maxY = -1, maxZ = -1;
            for (int v = 0; v < verts; v++) {
                long vAddr = src + (long) v * 16L;
                long qw = memGetLong(vAddr);
                if (writePos) {
                    memPutLong(posDst + (long) v * 8L, qw);
                }
                if (needAabb) {
                    int x = (int) (qw & 0xFFFFL);
                    int y = (int) ((qw >>> 16) & 0xFFFFL);
                    int z = (int) ((qw >>> 32) & 0xFFFFL);
                    int bLoX = x >>> 11, bHiX = x > 0 ? (x - 1) >>> 11 : 0;
                    int bLoY = y >>> 11, bHiY = y > 0 ? (y - 1) >>> 11 : 0;
                    int bLoZ = z >>> 11, bHiZ = z > 0 ? (z - 1) >>> 11 : 0;
                    if (bLoX < minX) minX = bLoX;
                    if (bHiX > maxX) maxX = bHiX;
                    if (bLoY < minY) minY = bLoY;
                    if (bHiY > maxY) maxY = bHiY;
                    if (bLoZ < minZ) minZ = bLoZ;
                    if (bHiZ > maxZ) maxZ = bHiZ;
                }
            }
            if (writePos) {
                uploadRaw(page.posBuffer, (long) owner.arenaStart * 8L + byteOffsetInSection / 2, posDst, streamBytes);
            }
            if (needAabb) {
                if (byteOffsetInSection == 0) {
                    int aabb = packAabb(minX, minY, minZ, maxX, maxY, maxZ);
                    if (table[id * TABLE_INTS + 7] != aabb) {
                        table[id * TABLE_INTS + 7] = aabb;
                        markDirty(id);
                    }
                } else if (table[id * TABLE_INTS + 7] != 0) {
                    table[id * TABLE_INTS + 7] = 0;
                    markDirty(id);
                }
            }
        } else if (("translucent".equals(page.layer) || "tripwire".equals(page.layer)) && id >= 0 && (verts & 3) == 0) {
            int quadOffset = (int) (byteOffsetInSection / (4L * TerrainMesh.COMPACT_STRIDE));
            int quads = verts >> 2;
            int totalQuads = quadOffset + quads;
            if (id >= sectionCentroids.length) {
                int nextLen = Math.max(id + 1, sectionCentroids.length * 2);
                sectionCentroids = Arrays.copyOf(sectionCentroids, nextLen);
                sectionPlaneKey = Arrays.copyOf(sectionPlaneKey, nextLen);
                sectionMinY = Arrays.copyOf(sectionMinY, nextLen);
                sectionMaxY = Arrays.copyOf(sectionMaxY, nextLen);
            }
            float[] c = sectionCentroids[id];
            if (c == null || c.length < totalQuads * 3) {
                float[] next = new float[Math.max(totalQuads * 3, c == null ? quads * 3 : c.length * 2)];
                if (c != null) System.arraycopy(c, 0, next, 0, c.length);
                c = sectionCentroids[id] = next;
            }
            final float scale = 0.5f / 2048.0f;
            int minVx = 65535, maxVx = 0, minVy = 65535, maxVy = 0, minVz = 65535, maxVz = 0;
            for (int q = 0; q < quads; q++) {
                long qAddr = src + (long) q * 64L;
                long v0 = memGetLong(qAddr);
                long v1 = memGetLong(qAddr + 16L);
                long v2 = memGetLong(qAddr + 32L);
                long v3 = memGetLong(qAddr + 48L);
                int x0 = (int) (v0 & 0xFFFFL), y0 = (int) ((v0 >>> 16) & 0xFFFFL), z0 = (int) ((v0 >>> 32) & 0xFFFFL);
                int x1 = (int) (v1 & 0xFFFFL), y1 = (int) ((v1 >>> 16) & 0xFFFFL), z1 = (int) ((v1 >>> 32) & 0xFFFFL);
                int x2 = (int) (v2 & 0xFFFFL), y2 = (int) ((v2 >>> 16) & 0xFFFFL), z2 = (int) ((v2 >>> 32) & 0xFFFFL);
                int x3 = (int) (v3 & 0xFFFFL), y3 = (int) ((v3 >>> 16) & 0xFFFFL), z3 = (int) ((v3 >>> 32) & 0xFFFFL);
                int loX = Math.min(Math.min(x0, x1), Math.min(x2, x3)), hiX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
                int loY = Math.min(Math.min(y0, y1), Math.min(y2, y3)), hiY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
                int loZ = Math.min(Math.min(z0, z1), Math.min(z2, z3)), hiZ = Math.max(Math.max(z0, z1), Math.max(z2, z3));
                if (loX < minVx) minVx = loX; if (hiX > maxVx) maxVx = hiX;
                if (loY < minVy) minVy = loY; if (hiY > maxVy) maxVy = hiY;
                if (loZ < minVz) minVz = loZ; if (hiZ > maxVz) maxVz = hiZ;
                int o = (quadOffset + q) * 3;
                c[o] = (x0 + x2) * scale - 8.0f;
                c[o + 1] = (y0 + y2) * scale - 8.0f;
                c[o + 2] = (z0 + z2) * scale - 8.0f;
            }
            long planeKey = 0L;
            if (quads > 0) {
                int to = id * TABLE_INTS;
                int wMinY = (table[to + 5] << 11) + minVy;
                int wMaxY = (table[to + 5] << 11) + maxVy;
                if (byteOffsetInSection == 0) {
                    sectionMinY[id] = wMinY;
                    sectionMaxY[id] = wMaxY;
                    if (minVy == maxVy) {
                        planeKey = (1L << 60) | (((long) wMinY) & 0x0FFFFFFFFFFFFFFFL);
                    } else if (minVx == maxVx) {
                        planeKey = (2L << 60) | ((((long) table[to + 4] << 11) + minVx) & 0x0FFFFFFFFFFFFFFFL);
                    } else if (minVz == maxVz) {
                        planeKey = (3L << 60) | ((((long) table[to + 6] << 11) + minVz) & 0x0FFFFFFFFFFFFFFFL);
                    }
                    sectionPlaneKey[id] = planeKey;
                } else {
                    if (wMinY < sectionMinY[id]) sectionMinY[id] = wMinY;
                    if (wMaxY > sectionMaxY[id]) sectionMaxY[id] = wMaxY;
                    sectionPlaneKey[id] = 0L;
                }
            } else if (byteOffsetInSection == 0) {
                sectionMinY[id] = Integer.MIN_VALUE;
                sectionMaxY[id] = Integer.MAX_VALUE;
                sectionPlaneKey[id] = 0L;
            }
        }
    }

    private static int packAabb(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (minX > maxX || minY > maxY || minZ > maxZ) return 0;
        if (minX >= 8 && maxX <= 23 && minY >= 8 && maxY <= 23 && minZ >= 8 && maxZ <= 23) {
            int lx = minX - 8, ly = minY - 8, lz = minZ - 8;
            int hx = Math.max(lx, maxX - 8), hy = Math.max(ly, maxY - 8), hz = Math.max(lz, maxZ - 8);
            return 0x02000000 | lx | (ly << 4) | (lz << 8) | (hx << 12) | (hy << 16) | (hz << 20);
        }
        if (minX >= 7 && maxX <= 24 && minY >= 7 && maxY <= 24 && minZ >= 7 && maxZ <= 24) {
            int lx = clamp15(minX - 8), ly = clamp15(minY - 8), lz = clamp15(minZ - 8);
            int hx = Math.max(lx, clamp15(maxX - 8)), hy = Math.max(ly, clamp15(maxY - 8)), hz = Math.max(lz, clamp15(maxZ - 8));
            return 0x03000000 | lx | (ly << 4) | (lz << 8) | (hx << 12) | (hy << 16) | (hz << 20);
        }
        return 0;
    }

    private static int clamp15(int v) {
        return v < 0 ? 0 : Math.min(v, 15);
    }

    private int[] table = new int[TABLE_INTS * 4096];
    private int tableIds;
    private final IntArrayList freeIds = new IntArrayList();
    private long tableBuffer, tableSrv;
    private int tableGpuSections;
    private int dirtyLo = Integer.MAX_VALUE, dirtyHi = -1;

    private static final int META_INTS = 4;
    private int[] sectionMeta = new int[META_INTS * 4096];
    private long metaBuffer, metaSrv;
    private int metaGpuSections;
    private int metaDirtyLo = Integer.MAX_VALUE, metaDirtyHi = -1;
    private final int[] metaDirtyIdBuf = new int[MAX_DIRTY_IDS + 1];
    private int metaDirtyIdCount;
    private long[] metaDirtyBits = new long[128];

    private int newSection(int firstVertex, int sx, int sy, int sz) {
        int id = freeIds.isEmpty() ? tableIds++ : freeIds.removeInt(freeIds.size() - 1);
        if ((id + 1) * TABLE_INTS > table.length) table = Arrays.copyOf(table, table.length * 2);
        if ((id + 1) * META_INTS > sectionMeta.length) sectionMeta = Arrays.copyOf(sectionMeta, sectionMeta.length * 2);
        int o = id * TABLE_INTS;
        table[o] = firstVertex;
        table[o + 1] = 0;
        table[o + 2] = 0;
        table[o + 3] = 0;
        table[o + 4] = sx << 4;
        table[o + 5] = sy << 4;
        table[o + 6] = sz << 4;
        table[o + 7] = 0;
        markDirty(id);
        int m = id * META_INTS;
        sectionMeta[m] = sectionMeta[m + 1] = sectionMeta[m + 2] = sectionMeta[m + 3] = 0;
        markMetaDirty(id);
        return id;
    }

    private void freeSection(int id) {
        if (id < 0) return;
        table[id * TABLE_INTS + 1] = 0;
        table[id * TABLE_INTS + 7] = 0;
        if (id < sectionCentroids.length) {
            sectionCentroids[id] = null;
            sectionPlaneKey[id] = 0L;
        }
        markDirty(id);
        int m = id * META_INTS;
        if (m + 3 < sectionMeta.length) {
            sectionMeta[m] = sectionMeta[m + 1] = sectionMeta[m + 2] = sectionMeta[m + 3] = 0;
            markMetaDirty(id);
        }
        freeIds.add(id);
    }

    private void setSectionGroups(int id, int verts, int @Nullable [] groups) {
        if (id < 0) return;
        int m = id * META_INTS;
        if (m + 3 >= sectionMeta.length) sectionMeta = Arrays.copyOf(sectionMeta, Math.max(m + 4, sectionMeta.length * 2));
        int w0, w1, w2, w3;
        int quads = Math.min(verts >> 2, 0xFFFF);
        if (groups != null && groups.length > TerrainMesh.GROUPS && groups[TerrainMesh.GROUPS] * 4 == verts && groups[TerrainMesh.GROUPS] <= 0xFFFF) {
            w0 = (groups[0] & 0xFFFF) | ((groups[1] & 0xFFFF) << 16);
            w1 = (groups[2] & 0xFFFF) | ((groups[3] & 0xFFFF) << 16);
            w2 = (groups[4] & 0xFFFF) | ((groups[5] & 0xFFFF) << 16);
            w3 = (groups[6] & 0xFFFF) | ((groups[7] & 0xFFFF) << 16);
        } else {
            w0 = 0;
            w1 = 0;
            w2 = (quads & 0xFFFF) | ((quads & 0xFFFF) << 16);
            w3 = (quads & 0xFFFF) | ((quads & 0xFFFF) << 16);
        }
        if (sectionMeta[m] == w0 && sectionMeta[m + 1] == w1 && sectionMeta[m + 2] == w2 && sectionMeta[m + 3] == w3) return;
        sectionMeta[m] = w0;
        sectionMeta[m + 1] = w1;
        sectionMeta[m + 2] = w2;
        sectionMeta[m + 3] = w3;
        markMetaDirty(id);
    }

    private void markMetaDirty(int id) {
        metaDirtyLo = Math.min(metaDirtyLo, id);
        metaDirtyHi = Math.max(metaDirtyHi, id);
        if (metaDirtyIdCount <= MAX_DIRTY_IDS) {
            int w = id >>> 6;
            if (w >= metaDirtyBits.length) metaDirtyBits = Arrays.copyOf(metaDirtyBits, Math.max(w + 1, metaDirtyBits.length << 1));
            long bit = 1L << id;
            if ((metaDirtyBits[w] & bit) == 0L) {
                metaDirtyBits[w] |= bit;
                metaDirtyIdBuf[metaDirtyIdCount++] = id;
            }
        }
    }

    private void clearMetaDirty() {
        metaDirtyLo = Integer.MAX_VALUE;
        metaDirtyHi = -1;
        long[] bits = metaDirtyBits;
        int[] buf = metaDirtyIdBuf;
        for (int i = 0, n = metaDirtyIdCount; i < n; i++) {
            int id = buf[i];
            bits[id >>> 6] &= ~(1L << id);
        }
        metaDirtyIdCount = 0;
    }

    private boolean uploadMetaDirtyRuns() {
        int n = metaDirtyIdCount;
        if (n <= 0 || n > MAX_DIRTY_IDS) return false;
        int[] ids = dirtyIdScratch;
        System.arraycopy(metaDirtyIdBuf, 0, ids, 0, n);
        Arrays.sort(ids, 0, n);
        int[] runs = dirtyRunsScratch;
        int runCount = 0;
        int bytes = 0;
        for (int i = 0; i < n; ) {
            int first = ids[i], end = first + 1;
            while (++i < n && ids[i] - end < RUN_GAP) end = ids[i] + 1;
            if (runCount >= MAX_DIRTY_RUN_SLOTS) return false;
            runs[runCount++] = first;
            runs[runCount++] = end;
            bytes += (end - first) * META_INTS * 4;
            if (bytes > 8192) return false;
        }
        long dst = device.uploadRing.begin(bytes);
        if (dst == NULL) return false;
        int ringStart = device.uploadRing.mappedOffset();
        int at = 0;
        for (int r = 0; r < runCount; r += 2) {
            int from = runs[r] * META_INTS, ints = (runs[r + 1] - runs[r]) * META_INTS;
            long p = dst + at;
            for (int k = 0; k < ints; k++) {
                memPutInt(p + (long) k * 4L, sectionMeta[from + k]);
            }
            at += ints * 4;
        }
        device.uploadRing.end();
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.tdDirtyRuns += (runCount >>> 1);
        at = 0;
        for (int r = 0; r < runCount; r += 2) {
            int length = (runs[r + 1] - runs[r]) * META_INTS * 4;
            device.uploadRing.copy(metaBuffer, (long) runs[r] * META_INTS * 4, ringStart + at, length);
            at += length;
        }
        return true;
    }

    private long sectionMeta() {
        if (metaGpuSections < tableIds) {
            if (metaBuffer != NULL) device.uploadRing.flushIfPending(metaBuffer);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                int sections = Math.max(4096, Integer.highestOneBit(Math.max(1, tableIds - 1)) << 1);
                long oldSrv = metaSrv, oldBuf = metaBuffer;
                metaSrv = metaBuffer = NULL;
                metaGpuSections = 0;
                D3D11.release(oldSrv);
                D3D11.release(oldBuf);
                long bytes = (long) sections * META_INTS * 4;
                metaBuffer = createRawBuffer(stack, bytes, D3D11_BIND_SHADER_RESOURCE, "section meta");
                metaSrv = createRawView(stack, metaBuffer, bytes);
                metaGpuSections = sections;
                clearMetaDirty();
                metaDirtyLo = 0;
                metaDirtyHi = tableIds - 1;
            }
        } else if (metaDirtyHi >= metaDirtyLo && uploadMetaDirtyRuns()) {
            clearMetaDirty();
        }
        if (metaDirtyHi >= metaDirtyLo) {
            int from = metaDirtyLo * META_INTS, to = (metaDirtyHi + 1) * META_INTS;
            ByteBuffer scratch = scratch((to - from) * 4);
            memIntBuffer(memAddress(scratch), to - from).put(sectionMeta, from, to - from);
            uploadRaw(metaBuffer, from * 4L, memAddress(scratch), (to - from) * 4);
            clearMetaDirty();
        }
        return metaSrv;
    }

    private void setSectionFrameInfo(int id, int pageSlot, int fadeBits) {
        int o = id * TABLE_INTS;
        if (table[o + 2] == pageSlot && table[o + 3] == fadeBits) return;
        table[o + 2] = pageSlot;
        table[o + 3] = fadeBits;
        markDirty(id);
    }

    void setVertexCount(D3D11Buffer owner, int vertices) {
        if (owner.tableVertices == vertices) return;
        int id = owner.sectionId;
        if (id < 0) return;
        owner.tableVertices = vertices;
        int o = id * TABLE_INTS + 1;
        if (table[o] == vertices) return;
        table[o] = vertices;
        markDirty(id);
    }

    private void markDirty(int id) {
        dirtyLo = Math.min(dirtyLo, id);
        dirtyHi = Math.max(dirtyHi, id);
        if (dirtyIdCount <= MAX_DIRTY_IDS) {
            int w = id >>> 6;
            if (w >= dirtyBits.length) dirtyBits = Arrays.copyOf(dirtyBits, Math.max(w + 1, dirtyBits.length << 1));
            long bit = 1L << id;
            if ((dirtyBits[w] & bit) == 0L) {
                dirtyBits[w] |= bit;
                dirtyIdBuf[dirtyIdCount++] = id;
            }
        }
    }

    private final int[] dirtyIdBuf = new int[MAX_DIRTY_IDS + 1];
    private int dirtyIdCount;
    private long[] dirtyBits = new long[128];
    private static final int MAX_DIRTY_IDS = 4096;
    private static final int RUN_GAP = 16;
    private static final int MAX_DIRTY_RUN_SLOTS = 24;
    private final int[] dirtyIdScratch = new int[MAX_DIRTY_IDS];
    private final int[] dirtyRunsScratch = new int[MAX_DIRTY_RUN_SLOTS];

    private void clearDirty() {
        dirtyLo = Integer.MAX_VALUE;
        dirtyHi = -1;
        long[] bits = dirtyBits;
        int[] buf = dirtyIdBuf;
        for (int i = 0, n = dirtyIdCount; i < n; i++) {
            int id = buf[i];
            bits[id >>> 6] &= ~(1L << id);
        }
        dirtyIdCount = 0;
    }

    private boolean uploadDirtyRuns() {
        int n = dirtyIdCount;
        if (n <= 0 || n > MAX_DIRTY_IDS) return false;
        int spanBytes = (dirtyHi - dirtyLo + 1) * TABLE_INTS * 4;
        int maxRunBytes = Math.min(131072, Math.max(8192, spanBytes >>> 1));
        int[] runs = dirtyRunsScratch;
        int runCount = 0;
        int bytes = 0;
        if (n == 1) {
            int first = dirtyIdBuf[0];
            runs[0] = first;
            runs[1] = first + 1;
            runCount = 2;
            bytes = TABLE_INTS * 4;
        } else {
            int[] ids = dirtyIdScratch;
            System.arraycopy(dirtyIdBuf, 0, ids, 0, n);
            Arrays.sort(ids, 0, n);
            for (int i = 0; i < n; ) {
                int first = ids[i], end = first + 1;
                while (++i < n && ids[i] - end < RUN_GAP) end = ids[i] + 1;
                if (runCount >= runs.length) return false;
                runs[runCount++] = first;
                runs[runCount++] = end;
                bytes += (end - first) * TABLE_INTS * 4;
                if (bytes > maxRunBytes) return false;
            }
        }
        long dst = device.uploadRing.begin(bytes);
        if (dst == NULL) return false;
        int ringStart = device.uploadRing.mappedOffset();
        int at = 0;
        for (int r = 0; r < runCount; r += 2) {
            int from = runs[r] * TABLE_INTS, ints = (runs[r + 1] - runs[r]) * TABLE_INTS;
            long p = dst + at;
            if (ints >= 16) {
                memIntBuffer(p, ints).put(table, from, ints);
            } else {
                for (int k = 0; k < ints; k++) {
                    memPutInt(p + (long) k * 4L, table[from + k]);
                }
            }
            at += ints * 4;
        }
        device.uploadRing.end();
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.tdDirtyRuns += (runCount >>> 1);
        at = 0;
        for (int r = 0; r < runCount; r += 2) {
            int length = (runs[r + 1] - runs[r]) * TABLE_INTS * 4;
            device.uploadRing.copy(tableBuffer, (long) runs[r] * TABLE_INTS * 4, ringStart + at, length);
            at += length;
        }
        if (dev.dx11mod.FrameStats.isEnabled()) dev.dx11mod.FrameStats.meshUploads++;
        return true;
    }

    long sectionTable() {
        if (tableGpuSections < tableIds) {
            if (tableBuffer != NULL) device.uploadRing.flushIfPending(tableBuffer);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                int sections = Math.max(4096, Integer.highestOneBit(Math.max(1, tableIds - 1)) << 1);
                long oldSrv = tableSrv, oldBuf = tableBuffer;
                tableSrv = tableBuffer = NULL;
                tableGpuSections = 0;
                opaqueCacheValid = false;
                D3D11.release(oldSrv);
                D3D11.release(oldBuf);
                long bytes = (long) sections * TABLE_INTS * 4;
                tableBuffer = createRawBuffer(stack, bytes, D3D11_BIND_SHADER_RESOURCE, "section table");
                tableSrv = createRawView(stack, tableBuffer, bytes);
                tableGpuSections = sections;
                clearDirty();
                dirtyLo = 0;
                dirtyHi = tableIds - 1;
            }
        } else if (dirtyHi >= dirtyLo && uploadDirtyRuns()) {
            clearDirty();
        }
        if (dirtyHi >= dirtyLo) {
            int from = dirtyLo * TABLE_INTS, to = (dirtyHi + 1) * TABLE_INTS;
            ByteBuffer scratch = scratch((to - from) * 4);
            memIntBuffer(memAddress(scratch), to - from).put(table, from, to - from);
            uploadRaw(tableBuffer, from * 4L, memAddress(scratch), (to - from) * 4);
            clearDirty();
        }
        return tableSrv;
    }

    private final GpuBufferSlice[] captured = new GpuBufferSlice[1];
    private final RenderPass.UniformUploader capture = (name, slice) -> {
        if ("ChunkSection".equals(name)) captured[0] = slice;
    };
    private @Nullable D3D11Buffer frameBlock;
    private final ByteBuffer frameScratch = memCalloc(FRAME_BYTES);
    private final java.nio.FloatBuffer frameFloat = memFloatBuffer(memAddress(frameScratch), 16);
    private final long mapScratch = nmemAlloc(16);

    private int[] drawData = new int[4096], drawKeys = new int[1024];
    private ByteBuffer sortScratch = memAlloc(1024 * INSTANCE_BYTES);
    private final List<Page> framePages = new ArrayList<>();
    private int[] bucketCounts = new int[CLASSES * 4], bucketStarts = new int[CLASSES * 4], bucketQuads = new int[CLASSES * 4], bucketCursor = new int[CLASSES * 4];
    private boolean pipelinesVerified;

    private long instanceBuffer;
    private int instanceCapacity;
    private long shadowInstanceBuffer;
    private int shadowInstanceCapacity;
    private long quadIndices;

    private int instanceCount;

    private void beginInstances(int expected) {
        framePages.clear();
        instanceCount = 0;
        ensureInstanceArrays(expected);
    }

    private void ensureInstanceArrays(int n) {
        if (drawKeys.length >= n) return;
        int capacity = Math.max(n, drawKeys.length * 2);
        drawKeys = Arrays.copyOf(drawKeys, capacity);
        drawData = Arrays.copyOf(drawData, capacity << 2);
    }

    private void addInstance(D3D11Buffer vertices, int fadeBits, int firstVertexInSection, int vertices4) {
        if (vertices4 <= 0) return;
        Page page = vertices.page;
        int slot = page.frameSlot;
        if (slot < 0) {
            slot = framePages.size();
            page.frameSlot = slot;
            framePages.add(page);
        }
        int bucketBase = slot * CLASSES;
        if (EXACT_QUADS) {
            int quads = (vertices4 + 3) / 4, offset = 0;
            for (int bit = Integer.highestOneBit(quads); bit >= 4; bit >>= 1) {
                if ((quads & bit) == 0) continue;
                int count = Math.min(bit * 4, vertices4 - offset);
                ensureInstanceArrays(instanceCount + 1);
                addRunUnchecked(vertices.sectionId, fadeBits, vertices.arenaStart + firstVertexInSection + offset, count,
                        bucketBase + classOf((count + 3) / 4));
                offset += count;
            }
            if (offset < vertices4) {
                int tail = vertices4 - offset;
                ensureInstanceArrays(instanceCount + 1);
                addRunUnchecked(vertices.sectionId, fadeBits, vertices.arenaStart + firstVertexInSection + offset, tail,
                        bucketBase + classOf((tail + 3) / 4));
            }
            return;
        }
        ensureInstanceArrays(instanceCount + 1);
        addRunUnchecked(vertices.sectionId, fadeBits, vertices.arenaStart + firstVertexInSection, vertices4,
                bucketBase + classOf((vertices4 + 3) / 4));
    }

    private void addRunUnchecked(int a, int b, int c, int d, int key) {
        if (instanceCount >= drawKeys.length) ensureInstanceArrays(instanceCount + 1);
        int i = instanceCount++;
        drawKeys[i] = key;
        int idx = i << 2;
        int[] data = drawData;
        data[idx] = a;
        data[idx + 1] = b;
        data[idx + 2] = c;
        data[idx + 3] = d;
    }

    private void scatterInstances(int buckets, int[] starts, int count, long mapped, boolean packBucket) {
        int bytes = count * INSTANCE_BYTES;
        if (sortScratch.capacity() < bytes) {
            ByteBuffer next = memAlloc(Math.max(bytes, sortScratch.capacity() * 2));
            memFree(sortScratch);
            sortScratch = next;
        }
        if (bucketCursor.length < buckets) bucketCursor = new int[buckets];
        System.arraycopy(starts, 0, bucketCursor, 0, buckets);
        long sorted = memAddress(sortScratch);
        int[] keys = drawKeys;
        int[] data = drawData;
        int[] cursor = bucketCursor;
        for (int i = 0; i < count; i++) {
            int key = keys[i];
            long dst = sorted + (long) cursor[key]++ * INSTANCE_BYTES;
            int b = i << 2;
            int id = data[b];
            memPutInt(dst, packBucket ? (id | key << 21) : id);
            memPutInt(dst + 4, data[b + 1]);
            memPutInt(dst + 8, data[b + 2]);
            memPutInt(dst + 12, data[b + 3]);
        }
        memCopy(sorted, mapped, bytes);
    }

    private void scatterRaw(int buckets, int[] starts, int count, long mapped) {
        int bytes = count * INSTANCE_BYTES;
        if (sortScratch.capacity() < bytes) {
            ByteBuffer next = memAlloc(Math.max(bytes, sortScratch.capacity() * 2));
            memFree(sortScratch);
            sortScratch = next;
        }
        if (bucketCursor.length < buckets) bucketCursor = new int[buckets];
        System.arraycopy(starts, 0, bucketCursor, 0, buckets);
        long sorted = memAddress(sortScratch);
        int[] keys = drawKeys;
        int[] data = drawData;
        int[] cursor = bucketCursor;
        for (int i = 0; i < count; i++) {
            int key = keys[i];
            long dst = sorted + (long) cursor[key]++ * INSTANCE_BYTES;
            int b = i << 2;
            memPutLong(dst, (data[b] & 0xFFFFFFFFL) | ((long) data[b + 1] << 32));
            memPutLong(dst + 8L, (data[b + 2] & 0xFFFFFFFFL) | ((long) data[b + 3] << 32));
        }
        memCopy(sorted, mapped, bytes);
    }

    private void submitBuckets(D3D11RenderPass pass, D3D11Pipeline pulled) {
        submitBuckets(pass, pulled, null);
    }

    private void submitBuckets(D3D11RenderPass pass, D3D11Pipeline pulled, @Nullable GpuBufferSlice shadowFrame) {
        int count = instanceCount;
        if (count == 0) {
            resetFramePages();
            return;
        }
        int buckets = framePages.size() * CLASSES;
        if (bucketCounts.length < buckets) {
            bucketCounts = new int[buckets];
            bucketStarts = new int[buckets];
        }
        Arrays.fill(bucketCounts, 0, buckets, 0);
        for (int i = 0; i < count; i++) bucketCounts[drawKeys[i]]++;
        int running = 0;
        for (int b = 0; b < buckets; b++) {
            bucketStarts[b] = running;
            running += bucketCounts[b];
        }
        if (shadowFrame == null) {
            opaqueCacheValid = false;
            device.hiZ.record(pass, frameScratch);
        }
        long c0 = FFI.callCount;
        long table;
        GpuBufferSlice frame;
        try {
            long mapped = mapInstances(count);
            if (mapped == NULL) {
                resetFramePages();
                return;
            }
            scatterInstances(buckets, bucketStarts, count, mapped, false);
            unmapBuffer(instanceBuffer);

            ensureQuadIndices();
            table = sectionTable();
            frame = shadowFrame != null ? shadowFrame : writeFrame();
        } finally {
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }
        D3D11CommandEncoder encoder = pass.encoder();
        c0 = FFI.callCount;
        try {
            if (!encoder.beginPulled(pass, pulled, frame, table, framePages.get(0).srv, instanceBuffer)) return;
            dev.dx11mod.FrameStats.pulledBatches++;
            for (int p = 0; p < framePages.size(); p++) {
                if (!pageHasBuckets(bucketCounts, p)) continue;
                encoder.setPulledVertices(pulled, framePages.get(p).srv);
                int base = p * CLASSES;
                for (int c = 0; c < CLASSES; c++) {
                    int b = base + c;
                    if (bucketCounts[b] == 0) continue;
                    encoder.drawPulled(quadIndices, CLASS_QUADS[c] * 6, bucketCounts[b], bucketStarts[b]);
                }
            }
        } finally {
            encoder.endRegion(pass);
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
            resetFramePages();
        }
    }

    <T> boolean tryDraw(D3D11RenderPass pass, Collection<RenderPass.Draw<T>> draws, T userData) {
        D3D11Pipeline pipeline = pass.pipeline;
        if (!ENABLED || failed || pipeline == null || !pipeline.isValid() || pipeline.program == null
                || !pipeline.program.compactTerrain() || pipeline.batchedChunkSections) {
            return false;
        }
        for (RenderPass.Draw<T> draw : draws) {
            if (draw.indexBuffer() != null || draw.firstIndex() != 0 || draw.uniformUploaderConsumer() == null) return false;
            D3D11Buffer vertices = (D3D11Buffer) draw.vertexBuffer();
            if (vertices.page == null || vertices.sectionId < 0 || vertices.isClosed()) return false;
        }
        D3D11Pipeline pulled = device.getOrCompilePulledPipeline(pipeline.info);
        if (!pulled.isValid()) {
            failed = true;
            DX11Mod.LOGGER.warn("Pulled terrain shaders unavailable; using region/section drawing");
            return false;
        }
        beginInstances(draws.size());
        boolean header = false;
        for (RenderPass.Draw<T> draw : draws) {
            captured[0] = null;
            draw.uniformUploaderConsumer().accept(userData, capture);
            GpuBufferSlice section = captured[0];
            if (section == null || draw.indexCount() <= 0) continue;
            D3D11Buffer source = (D3D11Buffer) section.buffer();
            if (source.cpu == null) {
                resetFramePages();
                return false;
            }
            long block = memAddress(source.cpu) + section.offset();
            if (!header) {
                long f = memAddress(frameScratch);
                memCopy(block, f, 64);
                memPutInt(f + 64, memGetInt(block + 72));
                memPutInt(f + 68, memGetInt(block + 76));
                header = true;
            }
            D3D11Buffer vertices = (D3D11Buffer) draw.vertexBuffer();
            int count = Math.min(draw.indexCount() / 6 * 4, vertices.arenaCapacity);
            setVertexCount(vertices, count);
            addInstance(vertices, memGetInt(block + 64), 0, count);
        }
        if (!header) {
            resetFramePages();
            return true;
        }
        submitBuckets(pass, pulled);
        return true;
    }

    private static final ChunkSectionLayer[] LAYERS = ChunkSectionLayer.values();

    static final class SectionRecord {
        @Nullable SectionRenderDispatcher.RenderSection section;
        @Nullable SectionMesh mesh;
        int version;
        int buildId;
        int gatherGen;
        int originX, originY, originZ;
        int secX, secY, secZ;
        int layerMask;
        int occluderBox;
        byte opaqueBand;
        boolean swOccluded;
        boolean fadeDone;
        boolean hasBlockEntities;
        int frameFade;
        net.minecraft.client.renderer.texture.SpriteContents @Nullable [] sprites;

        @Nullable D3D11Buffer solidVb, cutoutVb, transVb, tripwireVb, lodVb;
        @Nullable D3D11Buffer transIb, tripwireIb;
        int solidVerts, cutoutVerts;
        int transIdxCount, transIdxFmt;
        int tripwireIdxCount, tripwireIdxFmt;
        int solidSectionId, cutoutSectionId, transSectionId, tripwireSectionId;
        int solidArenaStart, cutoutArenaStart, transArenaStart, tripwireArenaStart;
        int @Nullable [] solidGroups, cutoutGroups;
        int solidMaxB0, solidMaxB1, solidMaxB2, solidMaxB3;
        int cutoutMaxB0, cutoutMaxB1, cutoutMaxB2, cutoutMaxB3;
        int lodAtlasGen;
        int lodSolidOff, lodSolidVerts, lodCutoutOff, lodCutoutVerts;
        int lodResidSolidOff, lodResidSolidVerts, lodResidCutoutOff, lodResidCutoutVerts;
        int lodFarSolidOff, lodFarSolidVerts, lodFarCutoutOff, lodFarCutoutVerts;
        int @Nullable [] lodSolidGroups, lodCutoutGroups, lodResidSolidGroups, lodResidCutoutGroups;
        int @Nullable [] lodFarSolidGroups, lodFarCutoutGroups;

        int solidTableSlot = -1, solidTableFade;
        int cutoutTableSlot = -1, cutoutTableFade;

        int solidClusterMask = -1, solidClusterArena, solidClusterLen;
        int @Nullable [] solidClusterBuf;
        int cutoutClusterMask = -1, cutoutClusterArena, cutoutClusterLen;
        int @Nullable [] cutoutClusterBuf;

        int @Nullable [] transSortedQuads, tripwireSortedQuads;
        int transSortVer = -1, tripwireSortVer = -1;
        double transSortX, transSortY, transSortZ;
        double tripwireSortX, tripwireSortY, tripwireSortZ;
        long validatedEpoch;
        int validatedLocalEpoch;
    }

    private SectionRecord[] solidRecs = new SectionRecord[1024];
    private SectionRecord[] cutoutRecs = new SectionRecord[1024];
    private SectionRecord[] transRecs = new SectionRecord[1024];
    private SectionRecord[] tripwireRecs = new SectionRecord[256];
    private SectionRecord[] prevTransRecs = new SectionRecord[256];
    private SectionRecord[] prevTripwireRecs = new SectionRecord[64];
    private SectionRecord[] spriteRecs = new SectionRecord[256];
    private int solidCount, cutoutCount, transCount, tripwireCount;
    private int prevTransCount = -1, prevTripwireCount = -1;
    private int spriteRecCount;
    private int gatherMinSecX, gatherMaxSecX, gatherMinSecY, gatherMaxSecY, gatherMinSecZ, gatherMaxSecZ;
    private int gatherMaxOpaqueVerts;

    private SectionRecord[] prevVisibleRecs = new SectionRecord[2048];
    private Object[] prevVisibleSections = new Object[2048];
    private int prevVisibleCount = -1;
    private int gatherGeneration = 1;
    private long lastGatherMeshEpoch = -1L;
    private long gatherChangeSeq;
    private long transChangeSeq, tripwireChangeSeq;
    private int recordBuildSeq;
    private boolean lastGatherHadFading;
    private boolean sameVisAsLast;
    private boolean sameTransAsLast, sameTripwireAsLast;
    private boolean anyFading;
    private boolean anyTransFading;
    private boolean anyTripwireFading;
    private final it.unimi.dsi.fastutil.objects.ObjectArrayList<SectionRenderDispatcher.RenderSection> beSectionsList =
            new it.unimi.dsi.fastutil.objects.ObjectArrayList<>(32);
    private boolean beListValid;
    private SectionRecord[] fadingRecs = new SectionRecord[64];
    private int fadingCount;
    private long frameCounter;

    private boolean opaqueCacheValid;
    private boolean cachedUseVis;
    private boolean cachedFullDirect;
    private boolean cachedDirectFade;
    private int directFadeCooldown;
    private boolean cachedSolidDirect;
    private boolean cachedOpaqueAnyFogCulled;
    private boolean curEmitAnyFogCulled;
    private int cachedFadingBandsMask;
    private int curEmitFadingBandsMask;
    private long lastGatherVisEpoch = -1L;
    @Nullable private Object lastVisibleList;
    private long cachedOpaqueMeshSeq = -1;
    private int cachedOpaquePageCount;
    private int cachedOpaqueBands = 1;
    private int cachedZoneX, cachedZoneY, cachedZoneZ;
    private int cachedCamSecX, cachedCamSecY, cachedCamSecZ;
    private double cachedFogCamX, cachedFogCamY, cachedFogCamZ;
    private float cachedFogEnv, cachedFogCyl;
    private int cachedSolidInstances, cachedCutoutInstances, cachedLodSolidInstances, cachedLodCutoutInstances, cachedTotalInstances;
    private int cachedSolidBuckets, cachedCutoutBuckets, cachedLodSolidBucketOffset, cachedLodCutoutBucketOffset;
    private int cachedLodChunks = -1;
    private int cachedLodFarChunks = -1;
    private boolean cachedExactGreedy;
    private int cachedLodAtlasGen = -1;
    private int lodInstanceCount;
    private final List<Page> cachedOpaquePages = new ArrayList<>();
    private int[] cachedOpaqueBucketCounts = new int[32], cachedOpaqueBucketStarts = new int[32];
    private long cachedOpaqueTable;

    private boolean twoPassCacheValid;
    private boolean cachedTwoPassVis;
    private boolean cachedTwoPassFullDirect;
    private boolean cachedTwoPassSolidDirect;
    private long cachedTwoPassMeshSeq = -1;
    private int cachedTwoPassPageCount, cachedTwoPassUsed;
    private int cachedTwoPassZoneX, cachedTwoPassZoneY, cachedTwoPassZoneZ;
    private int cachedTwoPassCamSecX, cachedTwoPassCamSecY, cachedTwoPassCamSecZ;
    private double cachedTwoPassFogCamX, cachedTwoPassFogCamY, cachedTwoPassFogCamZ;
    private float cachedTwoPassFogEnv, cachedTwoPassFogCyl;

    private boolean frameReady;
    double cameraX, cameraY, cameraZ;
    private final SoftwareOccluder swOccluder = new SoftwareOccluder();

    boolean gather(List<SectionRenderDispatcher.RenderSection> visible,
                   org.joml.Matrix4fc modelView, double camX, double camY, double camZ, int atlasWidth, int atlasHeight) {
        frameReady = false;
        if (!DIRECT || failed || !TerrainMesh.active()) return false;
        if (!pipelinesVerified) {
            for (ChunkSectionLayer layer : LAYERS) {
                if (!device.getOrCompilePulledPipeline(layer.pipeline()).isValid()) {
                    failed = true;
                    DX11Mod.LOGGER.warn("Pulled terrain shaders unavailable for {}; using vanilla terrain submission", layer.label());
                    return false;
                }
            }
            pipelinesVerified = true;
        }
        frameCounter++;
        long meshEpoch = SectionRecords.GLOBAL_MESH_EPOCH.get();
        boolean epochUnchanged = (meshEpoch == lastGatherMeshEpoch);
        long visEpoch = SectionRecords.visListEpoch;

        int n = visible.size();
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.tdVisSections += n;
        long now = net.minecraft.util.Util.getMillis();
        boolean markSprites = dev.dx11mod.SpriteActivity.shouldMark(now);
        Object[] rawVis = visible instanceof it.unimi.dsi.fastutil.objects.ObjectArrayList<?> oal ? oal.elements() : null;

        if (n == prevVisibleCount && rawVis != null) {
            boolean identical = true;
            if (epochUnchanged && visEpoch == lastGatherVisEpoch && visible == lastVisibleList) {
            } else if (epochUnchanged) {
                Object[] prevSecs = prevVisibleSections;
                for (int s = 0; s < n; s++) {
                    if (rawVis[s] != prevSecs[s]) {
                        identical = false;
                        break;
                    }
                }
            } else {
                Object[] prevSecs = prevVisibleSections;
                SectionRecord[] prevRecs = prevVisibleRecs;
                int gen = gatherGeneration;
                for (int s = 0; s < n; s++) {
                    Object sec = rawVis[s];
                    if (sec != prevSecs[s]) {
                        identical = false;
                        break;
                    }
                    SectionRecord pr = prevRecs[s];
                    int le = ((SectionRecords.Holder) sec).dx11mod$localEpoch();
                    if (pr == null || pr.gatherGen != gen || (le & 1) != 0 || pr.validatedLocalEpoch != le) {
                        identical = false;
                        break;
                    }
                }
            }
            if (identical && (!epochUnchanged || SectionRecords.GLOBAL_MESH_EPOCH.get() == meshEpoch)) {
                lastGatherVisEpoch = visEpoch;
                lastVisibleList = visible;
                if (markSprites) {
                    SectionRecord[] spRecs = spriteRecs;
                    for (int i = 0, sc = spriteRecCount; i < sc; i++) {
                        dev.dx11mod.SpriteActivity.visible(spRecs[i].sprites);
                    }
                }
                if (lastGatherHadFading) {
                    final int oneFloatBits = 0x3f800000;
                    boolean stillFading = false;
                    boolean stillTransFading = false;
                    boolean stillTripwireFading = false;
                    int kept = 0;
                    SectionRecord[] fRecs = fadingRecs;
                    for (int i = 0, fc = fadingCount; i < fc; i++) {
                        SectionRecord fr = fRecs[i];
                        if (fr.fadeDone) continue;
                        SectionRenderDispatcher.RenderSection fsec = fr.section;
                        float fv = fsec != null ? fsec.getVisibility(now) : 1.0f;
                        if (fv >= 1.0f) {
                            fr.fadeDone = true;
                            fr.frameFade = oneFloatBits;
                            fRecs[kept++] = fr;
                        } else {
                            fr.frameFade = quantizeFadeBits(fv);
                            stillFading = true;
                            if ((fr.layerMask & 4) != 0) stillTransFading = true;
                            if ((fr.layerMask & 8) != 0) stillTripwireFading = true;
                            fRecs[kept++] = fr;
                        }
                    }
                    fadingCount = kept;
                    anyFading = stillFading;
                    anyTransFading = stillTransFading;
                    anyTripwireFading = stillTripwireFading;
                    lastGatherHadFading = stillFading;
                } else {
                    anyFading = false;
                    anyTransFading = false;
                    anyTripwireFading = false;
                    fadingCount = 0;
                }
                sameVisAsLast = true;
                sameTransAsLast = true;
                sameTripwireAsLast = true;
                long f = memAddress(frameScratch);
                modelView.get(0, frameFloat);
                memPutInt(f + 64, atlasWidth);
                memPutInt(f + 68, atlasHeight);
                cameraX = camX;
                cameraY = camY;
                cameraZ = camZ;
                dev.dx11mod.FrameStats.sceneSolid += solidCount;
                dev.dx11mod.FrameStats.sceneCutout += cutoutCount;
                dev.dx11mod.FrameStats.sceneSorted += transCount + tripwireCount;
                frameReady = true;
                return true;
            }
        }

        solidCount = cutoutCount = transCount = tripwireCount = 0;
        spriteRecCount = 0;
        beSectionsList.clear();
        anyFading = false;
        anyTransFading = false;
        anyTripwireFading = false;
        fadingCount = 0;

        if (prevVisibleRecs.length < n) {
            int cap = Math.max(n, prevVisibleRecs.length * 2);
            prevVisibleRecs = Arrays.copyOf(prevVisibleRecs, cap);
            prevVisibleSections = Arrays.copyOf(prevVisibleSections, cap);
        }
        if (solidRecs.length < n) solidRecs = new SectionRecord[Math.max(n, solidRecs.length * 2)];
        if (cutoutRecs.length < n) cutoutRecs = new SectionRecord[Math.max(n, cutoutRecs.length * 2)];
        if (transRecs.length < n) transRecs = new SectionRecord[Math.max(n, transRecs.length * 2)];
        if (tripwireRecs.length < n) tripwireRecs = new SectionRecord[Math.max(n, tripwireRecs.length * 2)];
        if (spriteRecs.length < n) spriteRecs = new SectionRecord[Math.max(n, spriteRecs.length * 2)];
        boolean sameVis = n == prevVisibleCount;

        final int oneFloatBits = 0x3f800000;

        SectionRecord[] prevRecs = prevVisibleRecs;
        Object[] prevSecs = prevVisibleSections;
        SectionRecord[] sRecs = solidRecs;
        SectionRecord[] cRecs = cutoutRecs;
        SectionRecord[] tRecs = transRecs;
        SectionRecord[] wRecs = tripwireRecs;
        SectionRecord[] spRecs = spriteRecs;
        int sCnt = 0, cCnt = 0, tCnt = 0, wCnt = 0, spCnt = 0;
        int minSx = Integer.MAX_VALUE, maxSx = Integer.MIN_VALUE;
        int minSy = Integer.MAX_VALUE, maxSy = Integer.MIN_VALUE;
        int minSz = Integer.MAX_VALUE, maxSz = Integer.MIN_VALUE;
        int maxOpVerts = 0;

        final int curGen = gatherGeneration;
        boolean transRebuilt = false, tripwireRebuilt = false;
        for (int s = 0; s < n; s++) {
            SectionRenderDispatcher.RenderSection section = rawVis != null
                    ? (SectionRenderDispatcher.RenderSection) rawVis[s]
                    : visible.get(s);
            prevSecs[s] = section;
            SectionRecords.Holder holder = (SectionRecords.Holder) section;
            SectionRecord rec = (SectionRecord) holder.dx11mod$terrainRecord();
            int localEpoch = holder.dx11mod$localEpoch();
            boolean needValidate = rec == null
                    || rec.gatherGen != curGen
                    || (localEpoch & 1) != 0
                    || rec.validatedLocalEpoch != localEpoch;
            if (needValidate) {
                SectionMesh mesh = section.getSectionMesh();
                if (rec == null || rec.gatherGen != curGen || rec.mesh != mesh
                        || (mesh instanceof SectionRecords.Versioned vm && rec.version != vm.dx11mod$meshVersion())) {
                    boolean versioned = mesh instanceof SectionRecords.Versioned;
                    int version = versioned ? ((SectionRecords.Versioned) mesh).dx11mod$meshVersion() : 0;
                    rec = rebuildRecord(section, holder, mesh, rec, versioned, version);
                    if (rec == null) {
                        prevVisibleCount = -1;
                        lastGatherMeshEpoch = -1L;
                        lastGatherVisEpoch = -1L;
                        lastVisibleList = null;
                        prevTransCount = prevTripwireCount = -1;
                        return false;
                    }
                    if ((rec.layerMask & 4) != 0) transRebuilt = true;
                    if ((rec.layerMask & 8) != 0) tripwireRebuilt = true;
                    sameVis = false;
                    prevRecs[s] = rec;
                } else if (rec != prevRecs[s]) {
                    sameVis = false;
                    prevRecs[s] = rec;
                }
                int afterLocal = holder.dx11mod$localEpoch();
                rec.validatedLocalEpoch = ((localEpoch & 1) == 0 && afterLocal == localEpoch) ? localEpoch : 0;
                rec.validatedEpoch = meshEpoch;
                rec.gatherGen = curGen;
            } else if (rec != prevRecs[s]) {
                sameVis = false;
                prevRecs[s] = rec;
            }
            if (rec.sprites != null && rec.sprites.length != 0) {
                spRecs[spCnt++] = rec;
                if (markSprites) dev.dx11mod.SpriteActivity.visible(rec.sprites);
            }
            if (rec.hasBlockEntities) beSectionsList.add(section);
            int lmask = rec.layerMask;
            if (lmask == 0) continue;
            int fade;
            if (rec.fadeDone) {
                fade = oneFloatBits;
            } else {
                float f = section.getVisibility(now);
                if (f >= 1.0f) {
                    rec.fadeDone = true;
                    fade = oneFloatBits;
                } else {
                    fade = quantizeFadeBits(f);
                    anyFading = true;
                    if ((lmask & 4) != 0) anyTransFading = true;
                    if ((lmask & 8) != 0) anyTripwireFading = true;
                }
                if (fadingCount == fadingRecs.length) fadingRecs = Arrays.copyOf(fadingRecs, fadingCount * 2);
                fadingRecs[fadingCount++] = rec;
            }
            rec.frameFade = fade;
            if ((lmask & 3) != 0) {
                int sx = rec.secX, sy = rec.secY, sz = rec.secZ;
                if (sx < minSx) minSx = sx;
                if (sx > maxSx) maxSx = sx;
                if (sy < minSy) minSy = sy;
                if (sy > maxSy) maxSy = sy;
                if (sz < minSz) minSz = sz;
                if (sz > maxSz) maxSz = sz;
                if ((lmask & 1) != 0) {
                    sRecs[sCnt++] = rec;
                    if (rec.solidVerts > maxOpVerts) maxOpVerts = rec.solidVerts;
                }
                if ((lmask & 2) != 0) {
                    cRecs[cCnt++] = rec;
                    if (rec.cutoutVerts > maxOpVerts) maxOpVerts = rec.cutoutVerts;
                }
            }
            if ((lmask & 4) != 0) tRecs[tCnt++] = rec;
            if ((lmask & 8) != 0) wRecs[wCnt++] = rec;
        }
        solidCount = sCnt;
        cutoutCount = cCnt;
        transCount = tCnt;
        tripwireCount = wCnt;
        spriteRecCount = spCnt;
        gatherMinSecX = minSx; gatherMaxSecX = maxSx;
        gatherMinSecY = minSy; gatherMaxSecY = maxSy;
        gatherMinSecZ = minSz; gatherMaxSecZ = maxSz;
        gatherMaxOpaqueVerts = maxOpVerts;
        if (prevVisibleCount > n) {
            Arrays.fill(prevRecs, n, prevVisibleCount, null);
            Arrays.fill(prevSecs, n, prevVisibleCount, null);
        }
        prevVisibleCount = n;
        sameVisAsLast = sameVis;
        if (!sameVis) gatherChangeSeq++;

        boolean sameTrans = sameVis;
        if (!sameTrans) {
            if (prevTransRecs.length < tCnt) prevTransRecs = new SectionRecord[Math.max(tCnt, prevTransRecs.length * 2)];
            sameTrans = !transRebuilt && tCnt == prevTransCount;
            if (sameTrans) {
                for (int i = 0; i < tCnt; i++) {
                    if (tRecs[i] != prevTransRecs[i]) {
                        sameTrans = false;
                        break;
                    }
                }
            }
            if (!sameTrans) {
                System.arraycopy(tRecs, 0, prevTransRecs, 0, tCnt);
                if (prevTransCount > tCnt) Arrays.fill(prevTransRecs, tCnt, prevTransCount, null);
                prevTransCount = tCnt;
                transChangeSeq++;
            }
        }
        sameTransAsLast = sameTrans;

        boolean sameTrip = sameVis;
        if (!sameTrip) {
            if (prevTripwireRecs.length < wCnt) prevTripwireRecs = new SectionRecord[Math.max(wCnt, prevTripwireRecs.length * 2)];
            sameTrip = !tripwireRebuilt && wCnt == prevTripwireCount;
            if (sameTrip) {
                for (int i = 0; i < wCnt; i++) {
                    if (wRecs[i] != prevTripwireRecs[i]) {
                        sameTrip = false;
                        break;
                    }
                }
            }
            if (!sameTrip) {
                System.arraycopy(wRecs, 0, prevTripwireRecs, 0, wCnt);
                if (prevTripwireCount > wCnt) Arrays.fill(prevTripwireRecs, wCnt, prevTripwireCount, null);
                prevTripwireCount = wCnt;
                tripwireChangeSeq++;
            }
        }
        sameTripwireAsLast = sameTrip;

        lastGatherHadFading = anyFading;
        lastGatherMeshEpoch = (SectionRecords.GLOBAL_MESH_EPOCH.get() == meshEpoch) ? meshEpoch : -1L;
        lastGatherVisEpoch = visEpoch;
        lastVisibleList = visible;
        beListValid = true;

        long f = memAddress(frameScratch);
        modelView.get(0, frameFloat);
        memPutInt(f + 64, atlasWidth);
        memPutInt(f + 68, atlasHeight);
        cameraX = camX;
        cameraY = camY;
        cameraZ = camZ;

        dev.dx11mod.FrameStats.sceneSolid += solidCount;
        dev.dx11mod.FrameStats.sceneCutout += cutoutCount;
        dev.dx11mod.FrameStats.sceneSorted += transCount + tripwireCount;
        frameReady = true;
        return true;
    }

    private @Nullable SectionRecord rebuildRecord(SectionRenderDispatcher.RenderSection section, SectionRecords.Holder holder,
                                                  SectionMesh mesh, @Nullable SectionRecord rec, boolean versioned, int version) {
        if (rec == null) {
            rec = new SectionRecord();
            holder.dx11mod$setTerrainRecord(rec);
        }
        rec.section = section;
        rec.buildId = ++recordBuildSeq;
        rec.mesh = null;
        rec.fadeDone = false;
        rec.solidTableSlot = -1;
        rec.cutoutTableSlot = -1;
        rec.solidClusterMask = -1;
        rec.cutoutClusterMask = -1;
        rec.sprites = mesh instanceof dev.dx11mod.SectionSprites s ? s.dx11mod$sprites() : null;
        rec.occluderBox = mesh instanceof dev.dx11mod.FastVisibility.MeshVisibility mv ? mv.dx11mod$occluderBox() : 0;
        rec.swOccluded = false;
        rec.solidVb = rec.cutoutVb = rec.transVb = rec.tripwireVb = rec.lodVb = null;
        rec.transIb = rec.tripwireIb = null;
        rec.solidVerts = rec.cutoutVerts = rec.transIdxCount = rec.tripwireIdxCount = 0;
        rec.lodAtlasGen = rec.lodSolidVerts = rec.lodCutoutVerts = rec.lodResidSolidVerts = rec.lodResidCutoutVerts
                = rec.lodFarSolidVerts = rec.lodFarCutoutVerts = 0;
        rec.solidGroups = rec.cutoutGroups = null;
        rec.lodSolidGroups = rec.lodCutoutGroups = rec.lodResidSolidGroups = rec.lodResidCutoutGroups
                = rec.lodFarSolidGroups = rec.lodFarCutoutGroups = null;

        for (int l = 0; l < LAYERS.length; l++) {
            ChunkSectionLayer layer = LAYERS[l];
            SectionBuffers buffers = mesh.getBuffers(layer);
            if (buffers == null || buffers.getIndexCount() <= 0) continue;
            if (!(buffers.getVertexBuffer() instanceof D3D11Buffer vb) || vb.page == null || vb.sectionId < 0 || vb.isClosed()) return null;
            if (layer == ChunkSectionLayer.SOLID) {
                int verts = Math.min(buffers.getIndexCount() / 6 * 4, vb.arenaCapacity);
                if (verts > 0) {
                    rec.solidVb = vb;
                    rec.solidVerts = verts;
                    rec.solidSectionId = vb.sectionId;
                    rec.solidArenaStart = vb.arenaStart;
                    rec.solidGroups = vb.faceGroups;
                    setVertexCount(vb, verts);
                    setSectionGroups(vb.sectionId, verts, vb.faceGroups);
                    int q = verts >> 2;
                    int nonEmpty = countNonEmptyGroups(vb.faceGroups, verts);
                    int maxSmall = nonEmpty * 3;
                    rec.solidMaxB0 = q / 193;
                    rec.solidMaxB1 = Math.min(q / 49, maxSmall);
                    rec.solidMaxB2 = Math.min(q / 13, maxSmall);
                    rec.solidMaxB3 = Math.min((q + 3) >> 2, maxSmall);
                }
            } else if (layer == ChunkSectionLayer.CUTOUT) {
                int verts = Math.min(buffers.getIndexCount() / 6 * 4, vb.arenaCapacity);
                if (verts > 0) {
                    rec.cutoutVb = vb;
                    rec.cutoutVerts = verts;
                    rec.cutoutSectionId = vb.sectionId;
                    rec.cutoutArenaStart = vb.arenaStart;
                    rec.cutoutGroups = vb.faceGroups;
                    setVertexCount(vb, verts);
                    setSectionGroups(vb.sectionId, verts, vb.faceGroups);
                    int q = verts >> 2;
                    int nonEmpty = countNonEmptyGroups(vb.faceGroups, verts);
                    int maxSmall = nonEmpty * 3;
                    rec.cutoutMaxB0 = q / 193;
                    rec.cutoutMaxB1 = Math.min(q / 49, maxSmall);
                    rec.cutoutMaxB2 = Math.min(q / 13, maxSmall);
                    rec.cutoutMaxB3 = Math.min((q + 3) >> 2, maxSmall);
                }
            } else {
                D3D11Buffer ib = null;
                int format = DXGI_FORMAT_R32_UINT;
                if (buffers.getIndexBuffer() instanceof D3D11Buffer indices && !indices.isClosed()) {
                    ib = indices;
                    format = buffers.getIndexType() == com.mojang.blaze3d.vertex.VertexFormat.IndexType.SHORT ? DXGI_FORMAT_R16_UINT : DXGI_FORMAT_R32_UINT;
                }
                if (layer == ChunkSectionLayer.TRANSLUCENT) {
                    rec.transVb = vb;
                    rec.transIb = ib;
                    rec.transIdxCount = buffers.getIndexCount();
                    rec.transIdxFmt = format;
                    rec.transSectionId = vb.sectionId;
                    rec.transArenaStart = vb.arenaStart;
                } else {
                    rec.tripwireVb = vb;
                    rec.tripwireIb = ib;
                    rec.tripwireIdxCount = buffers.getIndexCount();
                    rec.tripwireIdxFmt = format;
                    rec.tripwireSectionId = vb.sectionId;
                    rec.tripwireArenaStart = vb.arenaStart;
                }
            }
        }
        D3D11Buffer lodSrc = (rec.solidVb != null && rec.solidVb.lodPage != null) ? rec.solidVb
                : (rec.cutoutVb != null && rec.cutoutVb.lodPage != null ? rec.cutoutVb : null);
        if (lodSrc != null) {
            rec.lodVb = lodSrc;
            rec.lodAtlasGen = lodSrc.lodAtlasGen;
            rec.lodSolidOff = lodSrc.lodSolidOff;
            rec.lodSolidVerts = lodSrc.lodSolidVerts;
            rec.lodSolidGroups = lodSrc.lodSolidGroups;
            rec.lodCutoutOff = lodSrc.lodCutoutOff;
            rec.lodCutoutVerts = lodSrc.lodCutoutVerts;
            rec.lodCutoutGroups = lodSrc.lodCutoutGroups;
            rec.lodResidSolidOff = lodSrc.lodResidSolidOff;
            rec.lodResidSolidVerts = lodSrc.lodResidSolidVerts;
            rec.lodResidSolidGroups = lodSrc.lodResidSolidGroups;
            rec.lodResidCutoutOff = lodSrc.lodResidCutoutOff;
            rec.lodResidCutoutVerts = lodSrc.lodResidCutoutVerts;
            rec.lodResidCutoutGroups = lodSrc.lodResidCutoutGroups;
            rec.lodFarSolidOff = lodSrc.lodFarSolidOff;
            rec.lodFarSolidVerts = lodSrc.lodFarSolidVerts;
            rec.lodFarSolidGroups = lodSrc.lodFarSolidGroups;
            rec.lodFarCutoutOff = lodSrc.lodFarCutoutOff;
            rec.lodFarCutoutVerts = lodSrc.lodFarCutoutVerts;
            rec.lodFarCutoutGroups = lodSrc.lodFarCutoutGroups;
        }
        net.minecraft.core.BlockPos origin = section.getRenderOrigin();
        rec.originX = origin.getX();
        rec.originY = origin.getY();
        rec.originZ = origin.getZ();
        rec.secX = rec.originX >> 4;
        rec.secY = rec.originY >> 4;
        rec.secZ = rec.originZ >> 4;
        rec.layerMask = (rec.solidVerts > 0 ? 1 : 0)
                | (rec.cutoutVerts > 0 ? 2 : 0)
                | (rec.transIdxCount > 0 ? 4 : 0)
                | (rec.tripwireIdxCount > 0 ? 8 : 0);
        rec.hasBlockEntities = !mesh.getRenderableBlockEntities().isEmpty();
        if (versioned) {
            rec.mesh = mesh;
            rec.version = version;
        }
        return rec;
    }

    it.unimi.dsi.fastutil.objects.@Nullable ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleBlockEntitySections(
            it.unimi.dsi.fastutil.objects.ObjectArrayList<SectionRenderDispatcher.RenderSection> visible) {
        if (!DIRECT || failed || !TerrainMesh.active()) return null;
        int n = visible.size();
        if (n == 0) {
            beSectionsList.clear();
            return beSectionsList;
        }
        long epoch = SectionRecords.GLOBAL_MESH_EPOCH.get();
        int curGen = gatherGeneration;
        Object[] rawVis = visible.elements();
        if (beListValid && n == prevVisibleCount) {
            if (epoch == lastGatherMeshEpoch && SectionRecords.visListEpoch == lastGatherVisEpoch
                    && visible == lastVisibleList && SectionRecords.GLOBAL_MESH_EPOCH.get() == epoch) {
                return beSectionsList;
            }
            Object[] prevSecs = prevVisibleSections;
            boolean identical = true;
            if (epoch == lastGatherMeshEpoch) {
                for (int s = 0; s < n; s++) {
                    if (rawVis[s] != prevSecs[s]) {
                        identical = false;
                        break;
                    }
                }
            } else {
                SectionRecord[] prevRecs = prevVisibleRecs;
                for (int s = 0; s < n; s++) {
                    Object sec = rawVis[s];
                    if (sec != prevSecs[s]) {
                        identical = false;
                        break;
                    }
                    SectionRecord pr = prevRecs[s];
                    int le = ((SectionRecords.Holder) sec).dx11mod$localEpoch();
                    if (pr == null || pr.gatherGen != curGen || (le & 1) != 0 || pr.validatedLocalEpoch != le) {
                        identical = false;
                        break;
                    }
                }
            }
            if (identical && (epoch != lastGatherMeshEpoch || SectionRecords.GLOBAL_MESH_EPOCH.get() == epoch)) {
                return beSectionsList;
            }
        }
        beSectionsList.clear();
        for (int s = 0; s < n; s++) {
            SectionRenderDispatcher.RenderSection section = (SectionRenderDispatcher.RenderSection) rawVis[s];
            SectionRecords.Holder holder = (SectionRecords.Holder) section;
            SectionRecord rec = (SectionRecord) holder.dx11mod$terrainRecord();
            int le = holder.dx11mod$localEpoch();
            boolean hasBe = (rec != null && rec.gatherGen == curGen
                    && (le & 1) == 0 && rec.validatedLocalEpoch == le)
                    ? rec.hasBlockEntities
                    : !section.getSectionMesh().getRenderableBlockEntities().isEmpty();
            if (hasBe) beSectionsList.add(section);
        }
        beListValid = false;
        return beSectionsList;
    }

    void onLevelChanged() {
        beSectionsList.clear();
        beListValid = false;
        prevVisibleCount = -1;
        prevTransCount = -1;
        prevTripwireCount = -1;
        spriteRecCount = 0;
        gatherGeneration++;
        lastGatherMeshEpoch = -1L;
        lastGatherVisEpoch = -1L;
        lastVisibleList = null;
        gatherChangeSeq++;
        transChangeSeq++;
        tripwireChangeSeq++;
        opaqueCacheValid = false;
        twoPassCacheValid = false;
        for (SortedLayerCache sc : sortedCaches) sc.steadyValid = false;
    }

    private static int countNonEmptyGroups(int @Nullable [] groups, int verts) {
        if (groups == null || groups.length <= TerrainMesh.GROUPS || groups[TerrainMesh.GROUPS] * 4 != verts) {
            return verts > 0 ? 1 : 0;
        }
        int c = 0;
        for (int g = 0; g < TerrainMesh.GROUPS; g++) {
            if (groups[g + 1] > groups[g]) c++;
        }
        return c;
    }

    boolean frameReady() {
        return frameReady;
    }

    void renderGroup(com.mojang.blaze3d.textures.GpuTextureView atlas, ChunkSectionLayerGroup group,
                     com.mojang.blaze3d.textures.GpuSampler sampler) {
        if (group == ChunkSectionLayerGroup.OPAQUE) {
            hiddenKnown = false;
            dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
            if (backend != null) backend.renderShadows(device.gpuBridge().createShadowContext(atlas, sampler));
            boolean own = backend != null && backend.resolveTerrainPipeline(ChunkSectionLayer.SOLID.pipeline(), false) != null;
            if (!own && device.hiZ.twoPassReady()) {
                renderOpaqueTwoPass(atlas, group, sampler);
                return;
            }
        }
        if (group == ChunkSectionLayerGroup.TRANSLUCENT) {
            dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
            if (backend != null) backend.beforeTranslucentTerrain(device.gpuBridge());
        }
        if (group == ChunkSectionLayerGroup.OPAQUE) {
            if (solidCount == 0 && cutoutCount == 0) return;
        } else if (group == ChunkSectionLayerGroup.TRANSLUCENT) {
            if (transCount == 0) return;
        } else if (group == ChunkSectionLayerGroup.TRIPWIRE) {
            if (tripwireCount == 0) return;
        }

        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        com.mojang.blaze3d.pipeline.RenderTarget target = group.outputTarget();
        try (RenderPass pass = com.mojang.blaze3d.systems.RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Section layers for " + group.label(), target.getColorTextureView(), java.util.OptionalInt.empty(),
                target.getDepthTextureView(), java.util.OptionalDouble.empty())) {
            com.mojang.blaze3d.systems.RenderSystem.bindDefaultUniforms(pass);
            com.mojang.blaze3d.textures.GpuTextureView lightmap = minecraft.gameRenderer.lightTexture().getTextureView();
            com.mojang.blaze3d.textures.GpuSampler lightmapSampler = com.mojang.blaze3d.systems.RenderSystem.getSamplerCache()
                    .getClampToEdge(com.mojang.blaze3d.textures.FilterMode.LINEAR);
            pass.bindTexture("Sampler2", lightmap, lightmapSampler);
            D3D11RenderPass d3d = (D3D11RenderPass) pass;

            if (group == ChunkSectionLayerGroup.OPAQUE) {
                renderOpaqueDirect(d3d, atlas, sampler, lightmap, lightmapSampler);
                return;
            }

            for (ChunkSectionLayer layer : group.layers()) {
                int count = layer == ChunkSectionLayer.TRANSLUCENT ? transCount : tripwireCount;
                if (count == 0) continue;
                SectionRecord[] recs = layer == ChunkSectionLayer.TRANSLUCENT ? transRecs : tripwireRecs;
                pass.setPipeline(layer.pipeline());
                pass.bindTexture("Sampler0", atlas, sampler);
                D3D11Pipeline pulled = device.getOrCompilePulledPipeline(layer.pipeline());
                dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
                dev.dx11mod.api.Dx11PipelineHandle addonHandle = backend != null
                        ? backend.resolveTerrainPipeline(layer.pipeline(), layer.sortOnUpload()) : null;
                D3D11Pipeline packPulled = addonHandle instanceof D3D11Pipeline p && p.isValid() ? p : null;
                if (packPulled != null) pulled = packPulled;
                drawSortedLayer(d3d, pulled, recs, count, layer, packPulled != null,
                        ((D3D11TextureView) atlas).shaderResourceView(), ((D3D11Sampler) sampler).state,
                        ((D3D11TextureView) lightmap).shaderResourceView(), ((D3D11Sampler) lightmapSampler).state);
            }
        }
    }

    private static int faceZone(double c) {
        int f = (int) Math.floor(c);
        int s = f >> 4;
        int r = f & 15;
        if (r >= 2 && r <= 14) return (s << 3) | 4;
        if (r == 0) return (s << 3);
        if (r == 1) return (s << 3) | (c == f ? 1 : 2);
        return (s << 3) | (c == f ? 5 : 6);
    }

    private void updateFadingTableEntries() {
        int fadingBands = 0;
        for (int i = 0; i < fadingCount; i++) {
            SectionRecord rec = fadingRecs[i];
            int fade = rec.frameFade;
            if (fade != 0x3f800000 && (rec.layerMask & 3) != 0) {
                fadingBands |= (1 << (rec.opaqueBand & 7));
            }
            if (rec.solidVerts > 0 && rec.solidTableSlot >= 0 && rec.solidTableFade != fade) {
                setSectionFrameInfo(rec.solidSectionId, rec.solidTableSlot, fade);
                rec.solidTableFade = fade;
            }
            if (rec.cutoutVerts > 0 && rec.cutoutTableSlot >= 0 && rec.cutoutTableFade != fade) {
                setSectionFrameInfo(rec.cutoutSectionId, rec.cutoutTableSlot, fade);
                rec.cutoutTableFade = fade;
            }
        }
        cachedFadingBandsMask = fadingBands;
    }

    private static int opaqueBands(int pagesN, boolean fullDirect) {
        if (!fullDirect || pagesN <= 0) return 1;
        int bands = OPAQUE_BANDS > 0 ? Math.min(6, OPAQUE_BANDS) : (pagesN == 1 ? 6 : 2);
        while (bands > 1 && pagesN * bands * VIS_CLUSTER_COUNT * 4 > 255) bands--;
        return bands;
    }

    private void renderOpaqueDirect(D3D11RenderPass d3d, com.mojang.blaze3d.textures.GpuTextureView atlas,
                                    com.mojang.blaze3d.textures.GpuSampler sampler, com.mojang.blaze3d.textures.GpuTextureView lightmap,
                                    com.mojang.blaze3d.textures.GpuSampler lightmapSampler) {
        if (solidCount == 0 && cutoutCount == 0) return;
        dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
        dev.dx11mod.api.Dx11PipelineHandle solidAddon = backend != null
                ? backend.resolveTerrainPipeline(ChunkSectionLayer.SOLID.pipeline(), false) : null;
        dev.dx11mod.api.Dx11PipelineHandle cutoutAddon = backend != null
                ? backend.resolveTerrainPipeline(ChunkSectionLayer.CUTOUT.pipeline(), false) : null;
        boolean packActive = (solidAddon instanceof D3D11Pipeline p && p.isValid())
                || (cutoutAddon instanceof D3D11Pipeline p2 && p2.isValid());

        twoPassCacheValid = false;
        if (packActive) {
            drawOpaque(d3d, atlas, sampler, lightmap, lightmapSampler,
                    solidAddon instanceof D3D11Pipeline p && p.isValid() ? p : null,
                    cutoutAddon instanceof D3D11Pipeline p2 && p2.isValid() ? p2 : null, true);
            backend.afterOpaqueTerrain(device.gpuBridge());
            return;
        }
        drawOpaque(d3d, atlas, sampler, lightmap, lightmapSampler, null, null, false);
    }

    private void drawOpaque(D3D11RenderPass d3d, com.mojang.blaze3d.textures.GpuTextureView atlas,
                            com.mojang.blaze3d.textures.GpuSampler sampler, com.mojang.blaze3d.textures.GpuTextureView lightmap,
                            com.mojang.blaze3d.textures.GpuSampler lightmapSampler,
                            @Nullable D3D11Pipeline packSolid, @Nullable D3D11Pipeline packCutout, boolean packActive) {
        List<Page> opaquePages = pages.get("opaque");
        int opaquePageCount = opaquePages != null ? opaquePages.size() : 0;
        boolean allSlotsValid = opaquePageCount > 0;
        boolean allPosValid = opaquePageCount > 0;
        if (opaquePages != null) {
            for (int i = 0; i < opaquePageCount; i++) {
                Page p = opaquePages.get(i);
                if (p.globalSlot < 0) allSlotsValid = false;
                if (p.posSrv == NULL) allPosValid = false;
            }
        }
        boolean wantVis = !packActive && VisBuffer.ENABLED && allSlotsValid && device.visBuffer.canUse(tableIds, opaquePageCount, true);
        boolean useFullDirect = wantVis && VisBuffer.useFullDirect();
        boolean useSolidDirect = wantVis && !useFullDirect && VisBuffer.SOLID_DIRECT && !VisBuffer.HYBRID_CUTOUT;
        if (wantVis && !useFullDirect && !useSolidDirect && !allPosValid) {
            if (!VisBuffer.HYBRID_CUTOUT) useSolidDirect = true;
            else wantVis = false;
        }
        int camSecX = 0, camSecY = 0, camSecZ = 0;
        if (wantVis) {
            GpuBufferSlice globals = d3d.uniforms.get("Globals");
            if (globals != null && globals.buffer() instanceof D3D11Buffer gb && gb.cpu != null) {
                long gAddr = memAddress(gb.cpu) + globals.offset();
                camSecX = memGetInt(gAddr) >> 4;
                camSecY = memGetInt(gAddr + 4) >> 4;
                camSecZ = memGetInt(gAddr + 8) >> 4;
            } else {
                wantVis = false;
                useFullDirect = false;
                useSolidDirect = false;
            }
        }

        float[] fog = fogEnds(d3d);
        float fogEnv = fog != null ? fog[0] : 0f;
        float fogCyl = fog != null ? fog[2] : 0f;
        int zoneX = faceZone(cameraX), zoneY = faceZone(cameraY), zoneZ = faceZone(cameraZ);
        double fdx = cameraX - cachedFogCamX, fdy = cameraY - cachedFogCamY, fdz = cameraZ - cachedFogCamZ;
        boolean fogOk = fog == null || !cachedOpaqueAnyFogCulled || (fdx * fdx + fdy * fdy + fdz * fdz) <= 16.0;

        boolean movingCamera = !opaqueCacheValid || !sameVisAsLast
                || cachedZoneX != zoneX || cachedZoneY != zoneY || cachedZoneZ != zoneZ
                || (wantVis && (cachedCamSecX != camSecX || cachedCamSecY != camSecY || cachedCamSecZ != camSecZ))
                || cachedFogEnv != fogEnv || cachedFogCyl != fogCyl || !fogOk;
        if (anyFading) directFadeCooldown = 120;
        else if (directFadeCooldown > 0) directFadeCooldown--;
        boolean largeSections = tableIds > VisBuffer.MAX_SECTIONS;
        boolean useDirectFade = (useFullDirect && largeSections) || directFadeCooldown == 0;

        GpuBufferSlice projSlice = d3d.uniforms.get("Projection");
        long projAddr = (projSlice != null && projSlice.buffer() instanceof D3D11Buffer pb && pb.cpu != null)
                ? memAddress(pb.cpu) + projSlice.offset() : NULL;
        boolean useSwOcc = (packActive ? SoftwareOccluder.FOR_PACKS : SoftwareOccluder.ENABLED) && projAddr != NULL && !cameraInsideSolid();
        boolean vpChanged = useSwOcc && swOccluder.prepareVp(memAddress(frameScratch), projAddr, cameraX, cameraY, cameraZ);
        hiddenKnown = useSwOcc;

        BlockTextureArray.Lookup texArrLookup = BlockTextureArray.ready() ? BlockTextureArray.lookup() : null;
        int curLodGen = texArrLookup != null ? texArrLookup.generation : 0;
        boolean exactGreedyActive = useFullDirect && curLodGen != 0 && VoxelLod.exactOnly();
        int activeLodChunks = exactGreedyActive ? 1 : ((useFullDirect && VoxelLod.enabled() && curLodGen != 0) ? VoxelLod.effectiveChunks(d3d.targetHeight) : 0);
        int activeLodFarChunks = exactGreedyActive ? 0 : (activeLodChunks > 0 ? VoxelLod.effectiveFarChunks(d3d.targetHeight) : 0);
        boolean cacheHit = opaqueCacheValid && sameVisAsLast && (!anyFading || (wantVis && !(useFullDirect && useDirectFade)))
                && cachedSwOcc == useSwOcc && !vpChanged
                && cachedUseVis == wantVis
                && cachedFullDirect == useFullDirect
                && cachedSolidDirect == useSolidDirect
                && cachedLodChunks == activeLodChunks
                && cachedLodFarChunks == activeLodFarChunks
                && cachedExactGreedy == exactGreedyActive
                && cachedLodAtlasGen == curLodGen
                && (!useFullDirect || cachedDirectFade == useDirectFade)
                && cachedOpaqueMeshSeq == pageGrowSeq
                && cachedOpaquePageCount == opaquePageCount
                && cachedZoneX == zoneX && cachedZoneY == zoneY && cachedZoneZ == zoneZ
                && (!wantVis || (cachedCamSecX == camSecX && cachedCamSecY == camSecY && cachedCamSecZ == camSecZ))
                && cachedFogEnv == fogEnv && cachedFogCyl == fogCyl && fogOk;

        if (cacheHit) {
            if (wantVis && (!useFullDirect || !cachedDirectFade) && fadingCount > 0) {
                updateFadingTableEntries();
                long c0 = FFI.callCount;
                cachedOpaqueTable = sectionTable();
                dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
            } else if (!anyFading) {
                cachedFadingBandsMask = 0;
            }
        } else {
            cachedOpaquePages.clear();
            if (opaquePages != null) {
                for (int i = 0; i < opaquePageCount; i++) {
                    Page p = opaquePages.get(i);
                    p.frameSlot = i;
                    cachedOpaquePages.add(p);
                }
            }
            int pagesN = cachedOpaquePages.size();
            int bands = opaqueBands(pagesN, useFullDirect || packActive);
            int clustersPerLayer = pagesN * bands * VIS_CLUSTER_COUNT;
            int totalBuckets = clustersPerLayer * (activeLodChunks > 0 ? 4 : 2);
            if (cachedOpaqueBucketCounts.length < totalBuckets) {
                cachedOpaqueBucketCounts = new int[totalBuckets];
                cachedOpaqueBucketStarts = new int[totalBuckets];
            }
            Arrays.fill(cachedOpaqueBucketCounts, 0, totalBuckets, 0);

            instanceCount = 0;
            lodInstanceCount = 0;
            if (wantVis && (solidCount > 0 || cutoutCount > 0)) {
                boolean fits8 = (useFullDirect || (gatherMaxOpaqueVerts <= 131072 && tableIds <= 65535))
                        && (gatherMinSecX - camSecX >= -127) && (gatherMaxSecX - camSecX <= 127)
                        && (gatherMinSecY - camSecY >= -127) && (gatherMaxSecY - camSecY <= 127)
                        && (gatherMinSecZ - camSecZ >= -127) && (gatherMaxSecZ - camSecZ <= 127);
                if (!fits8) {
                    wantVis = false;
                    useFullDirect = false;
                    useSolidDirect = false;
                    activeLodChunks = 0;
                }
            }

            ensureInstanceArrays((solidCount + cutoutCount) * 4);
            boolean directFade = useFullDirect && useDirectFade;
            int lodSolidBucketOffset = activeLodChunks > 0 ? clustersPerLayer * 2 : -1;
            int lodCutoutBucketOffset = activeLodChunks > 0 ? clustersPerLayer * 3 : -1;
            double lodDistSq = exactGreedyActive ? -1.0 : (activeLodChunks > 0 ? (activeLodChunks * 16.0) * (activeLodChunks * 16.0) : Double.POSITIVE_INFINITY);
            double lodFarDistSq = (activeLodChunks > 0 && activeLodFarChunks > 0) ? (activeLodFarChunks * 16.0) * (activeLodFarChunks * 16.0) : Double.POSITIVE_INFINITY;
            SoftwareOccluder occ = useSwOcc ? swOccluder : null;
            if (occ != null) {
                occ.begin(cameraX, cameraY, cameraZ);
                for (int i = 0; i < solidCount; i++) {
                    SectionRecord rec = solidRecs[i];
                    if (rec.occluderBox != 0) {
                        occ.rasterizeOccluder(rec.originX, rec.originY, rec.originZ, rec.occluderBox);
                    }
                }
            }
            curEmitAnyFogCulled = false;
            curEmitFadingBandsMask = 0;
            if (solidCount > 0) {
                emitOpaqueClusters(solidRecs, solidCount, true, fog, occ, wantVis, directFade, camSecX, camSecY, camSecZ,
                        0, lodSolidBucketOffset, lodDistSq, lodFarDistSq, curLodGen, bands, pagesN, cachedOpaqueBucketCounts);
            }
            int lodSolidInsts = lodInstanceCount;
            int solidInsts = instanceCount - lodSolidInsts;
            int beforeCutoutInsts = instanceCount;
            int beforeCutoutLod = lodInstanceCount;
            if (cutoutCount > 0) {
                emitOpaqueClusters(cutoutRecs, cutoutCount, false, fog, occ, wantVis, directFade, camSecX, camSecY, camSecZ,
                        clustersPerLayer, lodCutoutBucketOffset, lodDistSq, lodFarDistSq, curLodGen, bands, pagesN, cachedOpaqueBucketCounts);
            }
            int lodCutoutInsts = lodInstanceCount - beforeCutoutLod;
            int cutoutInsts = (instanceCount - beforeCutoutInsts) - lodCutoutInsts;
            int totalInsts = instanceCount;
            for (int i = 0; i < pagesN; i++) cachedOpaquePages.get(i).frameSlot = -1;

            int running = 0;
            for (int b = 0; b < totalBuckets; b++) {
                cachedOpaqueBucketStarts[b] = running;
                running += cachedOpaqueBucketCounts[b];
            }

            long c0 = FFI.callCount;
            long table = NULL;
            try {
                if (totalInsts > 0) {
                    long mapped = mapInstances(totalInsts);
                    if (mapped == NULL) {
                        opaqueCacheValid = false;
                        return;
                    }
                    scatterRaw(totalBuckets, cachedOpaqueBucketStarts, totalInsts, mapped);
                    unmapBuffer(instanceBuffer);
                }
                if (!useFullDirect) {
                    ensureQuadIndices();
                }
                if (!directFade) {
                    table = sectionTable();
                }
            } finally {
                dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
            }

            cachedUseVis = wantVis;
            cachedSwOcc = useSwOcc;
            cachedFullDirect = useFullDirect;
            cachedDirectFade = directFade;
            cachedSolidDirect = useSolidDirect;
            cachedOpaqueAnyFogCulled = curEmitAnyFogCulled;
            cachedFadingBandsMask = curEmitFadingBandsMask;
            cachedLodChunks = activeLodChunks;
            cachedLodFarChunks = activeLodFarChunks;
            cachedExactGreedy = exactGreedyActive;
            cachedLodAtlasGen = curLodGen;
            cachedOpaqueMeshSeq = pageGrowSeq;
            cachedOpaquePageCount = opaquePageCount;
            cachedOpaqueBands = bands;
            cachedZoneX = zoneX; cachedZoneY = zoneY; cachedZoneZ = zoneZ;
            cachedCamSecX = camSecX; cachedCamSecY = camSecY; cachedCamSecZ = camSecZ;
            cachedFogCamX = cameraX; cachedFogCamY = cameraY; cachedFogCamZ = cameraZ;
            cachedFogEnv = fogEnv; cachedFogCyl = fogCyl;
            cachedSolidInstances = solidInsts;
            cachedCutoutInstances = cutoutInsts;
            cachedLodSolidInstances = lodSolidInsts;
            cachedLodCutoutInstances = lodCutoutInsts;
            cachedTotalInstances = totalInsts;
            cachedSolidBuckets = clustersPerLayer;
            cachedCutoutBuckets = clustersPerLayer;
            cachedLodSolidBucketOffset = lodSolidBucketOffset >= 0 ? lodSolidBucketOffset : 0;
            cachedLodCutoutBucketOffset = lodCutoutBucketOffset >= 0 ? lodCutoutBucketOffset : 0;
            cachedOpaqueTable = table;
            opaqueCacheValid = totalInsts > 0;
        }

        if (cachedTotalInstances == 0) return;

        long atlasSrv = ((D3D11TextureView) atlas).shaderResourceView();
        long atlasSampler = ((D3D11Sampler) sampler).state;
        long lmSrv = ((D3D11TextureView) lightmap).shaderResourceView();
        long lmSampler = ((D3D11Sampler) lightmapSampler).state;

        D3D11Pipeline solidPulled = packSolid != null ? packSolid : device.getOrCompilePulledPipeline(ChunkSectionLayer.SOLID.pipeline());
        D3D11Pipeline cutoutPulled = packCutout != null ? packCutout : device.getOrCompilePulledPipeline(ChunkSectionLayer.CUTOUT.pipeline());

        if (cachedUseVis) {
            if (cachedFullDirect) {
                if (dev.dx11mod.DeepProfile.ENABLED) {
                    dev.dx11mod.DeepProfile.tdFrames++;
                    dev.dx11mod.DeepProfile.tdPages += cachedOpaquePages.size();
                    dev.dx11mod.DeepProfile.tdBands += cachedOpaqueBands;
                    int bPagesN = cachedOpaquePages.size();
                    int bStride = bPagesN * VIS_CLUSTER_COUNT;
                    int bMax = Math.min(cachedOpaqueBands, dev.dx11mod.DeepProfile.MAX_BANDS);
                    for (int band = 0; band < bMax; band++) {
                        int sSum = 0, cSum = 0, lsSum = 0, lcSum = 0;
                        int sBase = band * bStride;
                        int cBase = cachedSolidBuckets + band * bStride;
                        for (int k = 0; k < bStride; k++) {
                            sSum += cachedOpaqueBucketCounts[sBase + k];
                            cSum += cachedOpaqueBucketCounts[cBase + k];
                        }
                        if (cachedLodSolidInstances > 0) {
                            int lsBase = cachedLodSolidBucketOffset + band * bStride;
                            for (int k = 0; k < bStride; k++) lsSum += cachedOpaqueBucketCounts[lsBase + k];
                        }
                        if (cachedLodCutoutInstances > 0) {
                            int lcBase = cachedLodCutoutBucketOffset + band * bStride;
                            for (int k = 0; k < bStride; k++) lcSum += cachedOpaqueBucketCounts[lcBase + k];
                        }
                        dev.dx11mod.DeepProfile.recordBandInsts(band, sSum, cSum, lsSum, lcSum);
                    }
                }
                if (device.visBuffer.prepareFrame(d3d, frameScratch, frameCounter, false)
                        && device.visBuffer.drawFullDirectOpaque(d3d, solidPulled, cutoutPulled,
                                cachedDirectFade ? NULL : cachedOpaqueTable,
                                cachedOpaquePages, instanceBuffer, cachedOpaqueBucketCounts, cachedOpaqueBucketStarts,
                                cachedSolidInstances, cachedCutoutInstances,
                                cachedLodSolidInstances, cachedLodCutoutInstances,
                                cachedSolidBuckets, cachedLodSolidBucketOffset, cachedLodCutoutBucketOffset, cachedOpaqueBands,
                                cachedFadingBandsMask,
                                atlasSrv, atlasSampler, lmSrv, lmSampler)) {
                    return;
                }
                ensureQuadIndices();
                cachedOpaqueTable = sectionTable();
            } else if (cachedSolidDirect) {
                if (device.visBuffer.prepareFrame(d3d, frameScratch, frameCounter)) {
                    boolean ok = true;
                    if (cachedSolidInstances > 0) {
                        ok = device.visBuffer.drawSolidDirect(d3d, solidPulled, cachedOpaqueTable, cachedOpaquePages,
                                instanceBuffer, cachedOpaqueBucketCounts, cachedOpaqueBucketStarts, 0, cachedOpaqueBands,
                                atlasSrv, atlasSampler, lmSrv, lmSampler, 0L, false, false);
                        if (ok) dev.dx11mod.FrameStats.pulledBatches++;
                    }
                    if (ok && cachedCutoutInstances > 0) {
                        if (device.visBuffer.beginVisTarget(d3d, true)) {
                            device.visBuffer.drawPrepass(cutoutPulled, cachedOpaquePages, instanceBuffer,
                                    cachedOpaqueBucketCounts, cachedOpaqueBucketStarts, cachedSolidBuckets, cachedOpaqueBands,
                                    true, true, atlasSrv, atlasSampler);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            device.visBuffer.resolveOpaque(d3d, cachedOpaqueTable, cachedOpaquePages,
                                    atlasSrv, atlasSampler, lmSrv, lmSampler);
                            return;
                        }
                        ok = false;
                    }
                    if (ok) {
                        d3d.encoder().invalidateVisTouchedState(true);
                        return;
                    }
                    d3d.encoder().invalidateVisTouchedState(true);
                }
            } else if (VisBuffer.HYBRID_CUTOUT) {
                if (cachedSolidInstances > 0) {
                    if (device.visBuffer.beginOpaque(d3d, frameScratch, frameCounter)) {
                        device.visBuffer.drawPrepass(solidPulled, cachedOpaquePages, instanceBuffer,
                                cachedOpaqueBucketCounts, cachedOpaqueBucketStarts, 0, cachedOpaqueBands, true, false, atlasSrv, atlasSampler);
                        dev.dx11mod.FrameStats.pulledBatches++;
                        device.visBuffer.resolveOpaque(d3d, cachedOpaqueTable, cachedOpaquePages, atlasSrv, atlasSampler, lmSrv, lmSampler);
                        if (cachedCutoutInstances > 0 && device.visBuffer.drawDirectCutout(
                                d3d, cutoutPulled, frameScratch, frameCounter, cachedOpaqueTable, cachedOpaquePages,
                                instanceBuffer, cachedOpaqueBucketCounts, cachedOpaqueBucketStarts, cachedSolidBuckets, cachedOpaqueBands,
                                atlasSrv, atlasSampler, lmSrv, lmSampler, true)) {
                            dev.dx11mod.FrameStats.pulledBatches++;
                        }
                        return;
                    }
                } else if (cachedCutoutInstances > 0 && device.visBuffer.drawDirectCutout(
                        d3d, cutoutPulled, frameScratch, frameCounter, cachedOpaqueTable, cachedOpaquePages,
                        instanceBuffer, cachedOpaqueBucketCounts, cachedOpaqueBucketStarts, cachedSolidBuckets, cachedOpaqueBands,
                        atlasSrv, atlasSampler, lmSrv, lmSampler, false)) {
                    dev.dx11mod.FrameStats.pulledBatches++;
                    return;
                }
            } else if (device.visBuffer.beginOpaque(d3d, frameScratch, frameCounter)) {
                boolean first = true;
                if (cachedSolidInstances > 0) {
                    device.visBuffer.drawPrepass(solidPulled, cachedOpaquePages, instanceBuffer,
                            cachedOpaqueBucketCounts, cachedOpaqueBucketStarts, 0, cachedOpaqueBands, true, false, atlasSrv, atlasSampler);
                    dev.dx11mod.FrameStats.pulledBatches++;
                    first = false;
                }
                if (cachedCutoutInstances > 0) {
                    device.visBuffer.drawPrepass(cutoutPulled, cachedOpaquePages, instanceBuffer,
                            cachedOpaqueBucketCounts, cachedOpaqueBucketStarts, cachedSolidBuckets, cachedOpaqueBands, first, true, atlasSrv, atlasSampler);
                    dev.dx11mod.FrameStats.pulledBatches++;
                }
                device.visBuffer.resolveOpaque(d3d, cachedOpaqueTable, cachedOpaquePages, atlasSrv, atlasSampler, lmSrv, lmSampler);
                return;
            }
            opaqueCacheValid = false;
            return;
        }

        long c0 = FFI.callCount;
        GpuBufferSlice frame = writeFrame();
        D3D11CommandEncoder encoder = d3d.encoder();
        if (cachedSolidInstances > 0) {
            d3d.setPipeline(ChunkSectionLayer.SOLID.pipeline());
            d3d.bindTexture("Sampler0", atlas, sampler);
            try {
                if (encoder.beginPulled(d3d, solidPulled, frame, cachedOpaqueTable, cachedOpaquePages.get(0).srv, instanceBuffer)) {
                    dev.dx11mod.FrameStats.pulledBatches++;
                    drawDirectClusterRange(encoder, solidPulled, cachedOpaquePages, cachedOpaqueBucketCounts, cachedOpaqueBucketStarts, 0, cachedOpaqueBands);
                }
            } finally {
                encoder.endRegion(d3d);
            }
        }
        if (cachedCutoutInstances > 0) {
            d3d.setPipeline(ChunkSectionLayer.CUTOUT.pipeline());
            d3d.bindTexture("Sampler0", atlas, sampler);
            try {
                if (encoder.beginPulled(d3d, cutoutPulled, frame, cachedOpaqueTable, cachedOpaquePages.get(0).srv, instanceBuffer)) {
                    dev.dx11mod.FrameStats.pulledBatches++;
                    drawDirectClusterRange(encoder, cutoutPulled, cachedOpaquePages, cachedOpaqueBucketCounts, cachedOpaqueBucketStarts, cachedSolidBuckets, cachedOpaqueBands);
                }
            } finally {
                encoder.endRegion(d3d);
            }
        }
        dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
    }

    private void drawDirectClusterRange(D3D11CommandEncoder encoder, D3D11Pipeline pulled, List<Page> pagesList,
                                        int[] counts, int[] starts, int offset, int bands) {
        int pagesN = pagesList.size();
        int bandStride = pagesN * VIS_CLUSTER_COUNT;
        for (int band = 0; band < bands; band++) {
            int bandBase = offset + band * bandStride;
            for (int p = 0; p < pagesN; p++) {
                int base = bandBase + p * VIS_CLUSTER_COUNT;
                if (!rangeHasBuckets(counts, base, VIS_CLUSTER_COUNT)) continue;
                encoder.setPulledVertices(pulled, pagesList.get(p).srv);
                for (int c = 0; c < VIS_CLUSTER_COUNT; c++) {
                    int b = base + c;
                    if (counts[b] != 0) encoder.drawPulled(quadIndices, VIS_CLUSTERS[c] * 6, counts[b], starts[b]);
                }
            }
        }
    }

    private void emitOpaqueClusters(SectionRecord[] recs, int count, boolean solid, float @Nullable [] fog,
                                    @Nullable SoftwareOccluder occ,
                                    boolean visLayout, boolean directFade, int camSecX, int camSecY, int camSecZ,
                                    int bucketOffset, int lodBucketOffset, double lodDistSq, double lodFarDistSq, int curLodGen,
                                    int bands, int pagesN, int @Nullable [] bucketCounts) {
        int bandStride = pagesN * VIS_CLUSTER_COUNT;
        double camX = cameraX, camY = cameraY, camZ = cameraZ;
        for (int i = 0; i < count; i++) {
            SectionRecord rec = recs[i];
            D3D11Buffer vb = solid ? rec.solidVb : rec.cutoutVb;
            if (vb == null || vb.isClosed() || vb.page == null) continue;
            int ox = rec.originX, oy = rec.originY, oz = rec.originZ;
            if (fog != null && fogged(fog, ox, oy, oz)) {
                curEmitAnyFogCulled = true;
                continue;
            }

            double bdx = ox + 8.0 - camX;
            double bdy = oy + 8.0 - camY;
            double bdz = oz + 8.0 - camZ;
            double distSq = bdx * bdx + bdy * bdy + bdz * bdz;
            if (occ != null) {
                if (solid) {
                    rec.swOccluded = occ.isOccluded(ox, oy, oz, distSq);
                    if (rec.swOccluded && !SoftwareOccluder.SHOW_HIDDEN) continue;
                } else {
                    if ((rec.layerMask & 1) != 0) {
                        if (rec.swOccluded && !SoftwareOccluder.SHOW_HIDDEN) continue;
                    } else {
                        rec.swOccluded = occ.isOccluded(ox, oy, oz, distSq);
                        if (rec.swOccluded && !SoftwareOccluder.SHOW_HIDDEN) continue;
                    }
                }
            }
            int band = 0;
            if (bands >= 6) {
                band = distSq <= 4624.0 ? 0 : (distSq <= 14400.0 ? 1 : (distSq <= 28224.0 ? 2 : (distSq <= 43264.0 ? 3 : (distSq <= 55696.0 ? 4 : 5))));
            } else if (bands == 5) {
                band = distSq <= 4624.0 ? 0 : (distSq <= 14400.0 ? 1 : (distSq <= 28224.0 ? 2 : (distSq <= 43264.0 ? 3 : 4)));
            } else if (bands == 4) {
                band = distSq <= 6400.0 ? 0 : (distSq <= 18496.0 ? 1 : (distSq <= 36864.0 ? 2 : 3));
            } else if (bands == 3) {
                band = distSq <= 6400.0 ? 0 : (distSq <= 25600.0 ? 1 : 2);
            } else if (bands == 2) {
                band = distSq > 12544.0 ? 1 : 0;
            }

            rec.opaqueBand = (byte) band;
            int sectionId = solid ? rec.solidSectionId : rec.cutoutSectionId;
            int fade = rec.frameFade;
            if (SoftwareOccluder.SHOW_HIDDEN && occ != null && rec.swOccluded) fade = Float.floatToRawIntBits(2.0f);
            if (fade != 0x3f800000) curEmitFadingBandsMask |= (1 << band);
            int relPacked = visLayout
                    ? ((rec.secX - camSecX + 128) & 0xFF)
                    | (((rec.secY - camSecY + 128) & 0xFF) << 8)
                    | (((rec.secZ - camSecZ + 128) & 0xFF) << 16)
                    : fade;

            if (lodBucketOffset >= 0 && distSq > lodDistSq
                    && rec.lodVb != null && rec.lodAtlasGen == curLodGen
                    && rec.lodVb.lodPage != null && !rec.lodVb.lodPage.disposed) {
                Page page = rec.lodVb.lodPage;
                int drawSlot = page.frameSlot >= 0 ? page.frameSlot : 0;
                int tableSlot = page.globalSlot >= 0 ? page.globalSlot : Math.max(0, page.frameSlot);
                if (!directFade) {
                    if (solid) {
                        if (rec.solidTableSlot != tableSlot || rec.solidTableFade != fade) {
                            setSectionFrameInfo(sectionId, tableSlot, fade);
                            rec.solidTableSlot = tableSlot;
                            rec.solidTableFade = fade;
                        }
                    } else {
                        if (rec.cutoutTableSlot != tableSlot || rec.cutoutTableFade != fade) {
                            setSectionFrameInfo(sectionId, tableSlot, fade);
                            rec.cutoutTableSlot = tableSlot;
                            rec.cutoutTableFade = fade;
                        }
                    }
                }
                int mask = FACE_CULL ? TerrainMesh.visibleMask(camX, camY, camZ, ox, oy, oz) : 0x7F;
                boolean useFar = distSq > lodFarDistSq;
                int gVerts, gOff;
                int[] gGroups;
                int rVerts;
                if (useFar) {
                    gVerts = solid ? rec.lodFarSolidVerts : rec.lodFarCutoutVerts;
                    gOff = solid ? rec.lodFarSolidOff : rec.lodFarCutoutOff;
                    gGroups = solid ? rec.lodFarSolidGroups : rec.lodFarCutoutGroups;
                    rVerts = 0;
                } else {
                    gVerts = solid ? rec.lodSolidVerts : rec.lodCutoutVerts;
                    gOff = solid ? rec.lodSolidOff : rec.lodCutoutOff;
                    gGroups = solid ? rec.lodSolidGroups : rec.lodCutoutGroups;
                    rVerts = solid ? rec.lodResidSolidVerts : rec.lodResidCutoutVerts;
                }
                if (gVerts > 0) {
                    int bucketBase = lodBucketOffset + band * bandStride + drawSlot * VIS_CLUSTER_COUNT;
                    int beforeInst = instanceCount;
                    emitSectionRange(sectionId, gOff, gVerts, gGroups, mask,
                            bucketBase, visLayout, directFade, relPacked, fade, bucketCounts);
                    lodInstanceCount += instanceCount - beforeInst;
                }
                if (rVerts > 0) {
                    int bucketBase = bucketOffset + band * bandStride + drawSlot * VIS_CLUSTER_COUNT;
                    emitSectionRange(sectionId, solid ? rec.lodResidSolidOff : rec.lodResidCutoutOff, rVerts,
                            solid ? rec.lodResidSolidGroups : rec.lodResidCutoutGroups, mask,
                            bucketBase, visLayout, directFade, relPacked, fade, bucketCounts);
                }
                continue;
            }

            Page page = vb.page;
            int verts = solid ? rec.solidVerts : rec.cutoutVerts;
            int arenaStart = solid ? rec.solidArenaStart : rec.cutoutArenaStart;
            int[] groups = solid ? rec.solidGroups : rec.cutoutGroups;
            int drawSlot = page.frameSlot >= 0 ? page.frameSlot : 0;
            int tableSlot = page.globalSlot >= 0 ? page.globalSlot : Math.max(0, page.frameSlot);

            if (!directFade) {
                if (solid) {
                    if (rec.solidTableSlot != tableSlot || rec.solidTableFade != fade) {
                        setSectionFrameInfo(sectionId, tableSlot, fade);
                        rec.solidTableSlot = tableSlot;
                        rec.solidTableFade = fade;
                    }
                } else {
                    if (rec.cutoutTableSlot != tableSlot || rec.cutoutTableFade != fade) {
                        setSectionFrameInfo(sectionId, tableSlot, fade);
                        rec.cutoutTableSlot = tableSlot;
                        rec.cutoutTableFade = fade;
                    }
                }
            }

            int bucketBase = bucketOffset + band * bandStride + drawSlot * VIS_CLUSTER_COUNT;
            int mask = FACE_CULL ? TerrainMesh.visibleMask(camX, camY, camZ, ox, oy, oz) : 0x7F;
            if (visLayout && bucketCounts != null) {
                emitSectionRangeCached(rec, solid, sectionId, arenaStart, verts, groups, mask,
                        bucketBase, directFade, relPacked, fade, bucketCounts);
            } else {
                emitSectionRange(sectionId, arenaStart, verts, groups, mask,
                        bucketBase, visLayout, directFade, relPacked, fade, bucketCounts);
            }
        }
    }

    private void emitSectionRangeCached(SectionRecord rec, boolean solid, int sectionId, int arenaStart, int verts,
                                        int @Nullable [] groups, int mask,
                                        int bucketBase, boolean directFade, int relPacked, int fade, int[] bucketCounts) {
        int cachedMask = solid ? rec.solidClusterMask : rec.cutoutClusterMask;
        int cachedArena = solid ? rec.solidClusterArena : rec.cutoutClusterArena;
        int[] packed;
        int len;
        if (cachedMask == mask && cachedArena == arenaStart) {
            packed = solid ? rec.solidClusterBuf : rec.cutoutClusterBuf;
            len = solid ? rec.solidClusterLen : rec.cutoutClusterLen;
        } else {
            int before = instanceCount;
            emitSectionRange(sectionId, arenaStart, verts, groups, mask, bucketBase, true, directFade, relPacked, fade, bucketCounts);
            int emitted = instanceCount - before;
            int need = emitted << 1;
            packed = solid ? rec.solidClusterBuf : rec.cutoutClusterBuf;
            if (need > 0 && (packed == null || packed.length < need)) {
                packed = new int[Math.max(need, 8)];
                if (solid) rec.solidClusterBuf = packed;
                else rec.cutoutClusterBuf = packed;
            }
            int[] keys = drawKeys;
            int[] data = drawData;
            int p = 0;
            for (int j = before, end = instanceCount; j < end; j++) {
                int cIdx = keys[j] - bucketBase;
                int dIdx = j << 2;
                packed[p++] = data[dIdx + 2];
                packed[p++] = (cIdx << 24) | (data[dIdx + 3] & 0xFFFFFF);
            }
            if (solid) {
                rec.solidClusterMask = mask;
                rec.solidClusterArena = arenaStart;
                rec.solidClusterLen = need;
            } else {
                rec.cutoutClusterMask = mask;
                rec.cutoutClusterArena = arenaStart;
                rec.cutoutClusterLen = need;
            }
            return;
        }
        if (len <= 0 || packed == null) return;
        int count = len >>> 1;
        int i = instanceCount;
        int maxNeeded = i + count;
        if (drawKeys.length < maxNeeded) ensureInstanceArrays(maxNeeded);
        int[] keys = drawKeys;
        int[] data = drawData;
        int idx = i << 2;
        if (directFade) {
            for (int k = 0; k < len; k += 2) {
                int w1 = packed[k + 1];
                int b = bucketBase + (w1 >>> 24);
                keys[i++] = b;
                bucketCounts[b]++;
                data[idx] = fade;
                data[idx + 1] = relPacked | (b << 24);
                data[idx + 2] = packed[k];
                data[idx + 3] = w1 & 0xFFFFFF;
                idx += 4;
            }
        } else {
            int secHigh = (sectionId + 1) << 15;
            for (int k = 0; k < len; k += 2) {
                int vertOff = packed[k];
                int w1 = packed[k + 1];
                int b = bucketBase + (w1 >>> 24);
                keys[i++] = b;
                bucketCounts[b]++;
                data[idx] = secHigh | (((vertOff - arenaStart) >>> 2) & 0x7FFF);
                data[idx + 1] = relPacked | (b << 24);
                data[idx + 2] = vertOff;
                data[idx + 3] = w1 & 0xFFFFFF;
                idx += 4;
            }
        }
        instanceCount = i;
    }

    private void emitSectionRange(int sectionId, int arenaStart, int verts, int @Nullable [] groups, int mask,
                                  int bucketBase, boolean visLayout, boolean directFade, int relPacked, int fade,
                                  int @Nullable [] bucketCounts) {
        int maxNeeded = instanceCount + (verts >> 10) + 64;
        if (drawKeys.length < maxNeeded) ensureInstanceArrays(maxNeeded);
        if (!FACE_CULL || (mask & 0x7F) == 0x7F || groups == null || groups[TerrainMesh.GROUPS] * 4 != verts) {
            emitRunClusters(sectionId, arenaStart, 0, verts >> 2, bucketBase, visLayout, directFade, relPacked, fade, bucketCounts);
        } else {
            int runStart = -1;
            int gPrev = groups[0];
            for (int g = 0; g < TerrainMesh.GROUPS; g++) {
                int gNext = groups[g + 1];
                if (gNext != gPrev) {
                    if ((mask & (1 << g)) != 0) {
                        if (runStart < 0) runStart = gPrev;
                    } else if (runStart >= 0) {
                        emitRunClusters(sectionId, arenaStart, runStart, gPrev - runStart, bucketBase, visLayout, directFade, relPacked, fade, bucketCounts);
                        runStart = -1;
                    }
                    gPrev = gNext;
                }
            }
            if (runStart >= 0) {
                emitRunClusters(sectionId, arenaStart, runStart, gPrev - runStart, bucketBase, visLayout, directFade, relPacked, fade, bucketCounts);
            }
        }
    }

    private void emitRunClusters(int sectionId, int arenaStart, int q, int rem, int bucketBase,
                                 boolean visLayout, boolean directFade, int relPacked, int fade,
                                 int @Nullable [] bucketCounts) {
        if (visLayout && bucketCounts != null) {
            int[] keys = drawKeys;
            int[] data = drawData;
            int i = instanceCount;
            int idx = i << 2;
            int vertOff = arenaStart + (q << 2);
            if (directFade) {
                int y0 = relPacked | (bucketBase << 24);
                if (rem >= 256) {
                    int start = i;
                    do {
                        keys[i++] = bucketBase;
                        data[idx] = fade;
                        data[idx + 1] = y0;
                        data[idx + 2] = vertOff;
                        data[idx + 3] = 1024;
                        idx += 4; vertOff += 1024; rem -= 256;
                    } while (rem >= 256);
                    bucketCounts[bucketBase] += i - start;
                }
                if (!ZERO_PAD_CLUSTERS && rem > 224) {
                    keys[i++] = bucketBase;
                    bucketCounts[bucketBase]++;
                    data[idx] = fade;
                    data[idx + 1] = y0;
                    data[idx + 2] = vertOff;
                    data[idx + 3] = rem << 2;
                    instanceCount = i;
                    return;
                }
                int b1 = bucketBase + 1;
                int y1 = relPacked | (b1 << 24);
                if (rem >= 64) {
                    int start = i;
                    do {
                        keys[i++] = b1;
                        data[idx] = fade;
                        data[idx + 1] = y1;
                        data[idx + 2] = vertOff;
                        data[idx + 3] = 256;
                        idx += 4; vertOff += 256; rem -= 64;
                    } while (rem >= 64);
                    bucketCounts[b1] += i - start;
                }
                if (!ZERO_PAD_CLUSTERS && rem > 56) {
                    keys[i++] = b1;
                    bucketCounts[b1]++;
                    data[idx] = fade;
                    data[idx + 1] = y1;
                    data[idx + 2] = vertOff;
                    data[idx + 3] = rem << 2;
                    instanceCount = i;
                    return;
                }
                int b2 = bucketBase + 2;
                int y2 = relPacked | (b2 << 24);
                if (rem >= 16) {
                    int start = i;
                    do {
                        keys[i++] = b2;
                        data[idx] = fade;
                        data[idx + 1] = y2;
                        data[idx + 2] = vertOff;
                        data[idx + 3] = 64;
                        idx += 4; vertOff += 64; rem -= 16;
                    } while (rem >= 16);
                    bucketCounts[b2] += i - start;
                }
                if (!ZERO_PAD_CLUSTERS && (rem > 14 || (MERGE_SMALL_CLUSTERS && rem > 0))) {
                    keys[i++] = b2;
                    bucketCounts[b2]++;
                    data[idx] = fade;
                    data[idx + 1] = y2;
                    data[idx + 2] = vertOff;
                    data[idx + 3] = rem << 2;
                    instanceCount = i;
                    return;
                }
                int b3 = bucketBase + 3;
                int y3 = relPacked | (b3 << 24);
                if (rem >= 4) {
                    int start = i;
                    do {
                        keys[i++] = b3;
                        data[idx] = fade;
                        data[idx + 1] = y3;
                        data[idx + 2] = vertOff;
                        data[idx + 3] = 16;
                        idx += 4; vertOff += 16; rem -= 4;
                    } while (rem >= 4);
                    bucketCounts[b3] += i - start;
                }
                if (rem > 0) {
                    if (ZERO_PAD_CLUSTERS) {
                        int b4 = bucketBase + 4;
                        int y4 = relPacked | (b4 << 24);
                        bucketCounts[b4] += rem;
                        do {
                            keys[i++] = b4;
                            data[idx] = fade;
                            data[idx + 1] = y4;
                            data[idx + 2] = vertOff;
                            data[idx + 3] = 4;
                            idx += 4; vertOff += 4; rem--;
                        } while (rem > 0);
                    } else {
                        keys[i++] = b3;
                        bucketCounts[b3]++;
                        data[idx] = fade;
                        data[idx + 1] = y3;
                        data[idx + 2] = vertOff;
                        data[idx + 3] = rem << 2;
                    }
                }
                instanceCount = i;
                return;
            }
            int secHigh = (sectionId + 1) << 15;
            int y0 = relPacked | (bucketBase << 24);
            if (rem >= 256) {
                int start = i;
                do {
                    keys[i++] = bucketBase;
                    data[idx] = secHigh | (q & 0x7FFF);
                    data[idx + 1] = y0;
                    data[idx + 2] = vertOff;
                    data[idx + 3] = 1024;
                    idx += 4; vertOff += 1024; q += 256; rem -= 256;
                } while (rem >= 256);
                bucketCounts[bucketBase] += i - start;
            }
            if (!ZERO_PAD_CLUSTERS && rem > 224) {
                keys[i++] = bucketBase;
                bucketCounts[bucketBase]++;
                data[idx] = secHigh | (q & 0x7FFF);
                data[idx + 1] = y0;
                data[idx + 2] = vertOff;
                data[idx + 3] = rem << 2;
                instanceCount = i;
                return;
            }
            int b1 = bucketBase + 1;
            int y1 = relPacked | (b1 << 24);
            if (rem >= 64) {
                int start = i;
                do {
                    keys[i++] = b1;
                    data[idx] = secHigh | (q & 0x7FFF);
                    data[idx + 1] = y1;
                    data[idx + 2] = vertOff;
                    data[idx + 3] = 256;
                    idx += 4; vertOff += 256; q += 64; rem -= 64;
                } while (rem >= 64);
                bucketCounts[b1] += i - start;
            }
            if (!ZERO_PAD_CLUSTERS && rem > 56) {
                keys[i++] = b1;
                bucketCounts[b1]++;
                data[idx] = secHigh | (q & 0x7FFF);
                data[idx + 1] = y1;
                data[idx + 2] = vertOff;
                data[idx + 3] = rem << 2;
                instanceCount = i;
                return;
            }
            int b2 = bucketBase + 2;
            int y2 = relPacked | (b2 << 24);
            if (rem >= 16) {
                int start = i;
                do {
                    keys[i++] = b2;
                    data[idx] = secHigh | (q & 0x7FFF);
                    data[idx + 1] = y2;
                    data[idx + 2] = vertOff;
                    data[idx + 3] = 64;
                    idx += 4; vertOff += 64; q += 16; rem -= 16;
                } while (rem >= 16);
                bucketCounts[b2] += i - start;
            }
            if (!ZERO_PAD_CLUSTERS && (rem > 14 || (MERGE_SMALL_CLUSTERS && rem > 0))) {
                keys[i++] = b2;
                bucketCounts[b2]++;
                data[idx] = secHigh | (q & 0x7FFF);
                data[idx + 1] = y2;
                data[idx + 2] = vertOff;
                data[idx + 3] = rem << 2;
                instanceCount = i;
                return;
            }
            int b3 = bucketBase + 3;
            int y3 = relPacked | (b3 << 24);
            if (rem >= 4) {
                int start = i;
                do {
                    keys[i++] = b3;
                    data[idx] = secHigh | (q & 0x7FFF);
                    data[idx + 1] = y3;
                    data[idx + 2] = vertOff;
                    data[idx + 3] = 16;
                    idx += 4; vertOff += 16; q += 4; rem -= 4;
                } while (rem >= 4);
                bucketCounts[b3] += i - start;
            }
            if (rem > 0) {
                if (ZERO_PAD_CLUSTERS) {
                    int b4 = bucketBase + 4;
                    int y4 = relPacked | (b4 << 24);
                    bucketCounts[b4] += rem;
                    do {
                        keys[i++] = b4;
                        data[idx] = secHigh | (q & 0x7FFF);
                        data[idx + 1] = y4;
                        data[idx + 2] = vertOff;
                        data[idx + 3] = 4;
                        idx += 4; vertOff += 4; q++; rem--;
                    } while (rem > 0);
                } else {
                    keys[i++] = b3;
                    bucketCounts[b3]++;
                    data[idx] = secHigh | (q & 0x7FFF);
                    data[idx + 1] = y3;
                    data[idx + 2] = vertOff;
                    data[idx + 3] = rem << 2;
                }
            }
            instanceCount = i;
            return;
        }
        while (rem >= 256) {
            emitCluster(sectionId, arenaStart, q, 256, bucketBase, visLayout, directFade, relPacked, fade, bucketCounts);
            q += 256;
            rem -= 256;
        }
        if (rem > 192) {
            emitCluster(sectionId, arenaStart, q, rem, bucketBase, visLayout, directFade, relPacked, fade, bucketCounts);
            return;
        }
        while (rem >= 64) {
            emitCluster(sectionId, arenaStart, q, 64, bucketBase + 1, visLayout, directFade, relPacked, fade, bucketCounts);
            q += 64;
            rem -= 64;
        }
        if (rem > 48) {
            emitCluster(sectionId, arenaStart, q, rem, bucketBase + 1, visLayout, directFade, relPacked, fade, bucketCounts);
            return;
        }
        while (rem >= 16) {
            emitCluster(sectionId, arenaStart, q, 16, bucketBase + 2, visLayout, directFade, relPacked, fade, bucketCounts);
            q += 16;
            rem -= 16;
        }
        if (rem > 12) {
            emitCluster(sectionId, arenaStart, q, rem, bucketBase + 2, visLayout, directFade, relPacked, fade, bucketCounts);
            return;
        }
        while (rem >= 4) {
            emitCluster(sectionId, arenaStart, q, 4, bucketBase + 3, visLayout, directFade, relPacked, fade, bucketCounts);
            q += 4;
            rem -= 4;
        }
        if (rem > 0) {
            emitCluster(sectionId, arenaStart, q, rem, bucketBase + 3, visLayout, directFade, relPacked, fade, bucketCounts);
        }
    }

    private void emitCluster(int sectionId, int arenaStart, int q, int quads, int bucket,
                             boolean visLayout, boolean directFade, int relPacked, int fade,
                             int @Nullable [] bucketCounts) {
        int i = instanceCount++;
        drawKeys[i] = bucket;
        if (bucketCounts != null) bucketCounts[bucket]++;
        int idx = i << 2;
        int[] data = drawData;
        if (visLayout) {
            data[idx] = directFade ? fade : (((sectionId + 1) << 15) | (q & 0x7FFF));
            data[idx + 1] = relPacked | (bucket << 24);
        } else {
            data[idx] = sectionId;
            data[idx + 1] = fade;
        }
        data[idx + 2] = arenaStart + (q << 2);
        data[idx + 3] = quads << 2;
    }

    private final List<D3D11Buffer>[] shadowVbs = new ArrayList[LAYERS.length];
    private final IntArrayList[] shadowCounts = new IntArrayList[LAYERS.length];
    private @Nullable D3D11Buffer shadowFrameBlock;

    void drawShadow(D3D11RenderPass pass, java.util.function.Function<ChunkSectionLayer, @Nullable D3D11Pipeline> pipelines,
                    float[] frame, double radius, Runnable afterOpaque,
                    dev.dx11mod.api.Dx11ShadowContext.@Nullable SectionFilter filter) {
        if (!frameReady) return;
        if (shadowVbs[0] == null) {
            for (int l = 0; l < LAYERS.length; l++) {
                shadowVbs[l] = new ArrayList<>();
                shadowCounts[l] = new IntArrayList();
            }
        }
        for (int l = 0; l < LAYERS.length; l++) {
            shadowVbs[l].clear();
            shadowCounts[l].clear();
        }
        net.minecraft.client.renderer.ViewArea area = ((dev.dx11mod.mixin.LevelRendererAccessor) net.minecraft.client.Minecraft.getInstance().levelRenderer).dx11mod$viewArea();
        if (area == null) return;
        for (SectionRenderDispatcher.RenderSection section : area.sections) {
            net.minecraft.core.BlockPos origin = section.getRenderOrigin();
            if (Math.abs(origin.getX() + 8 - cameraX) > radius + 8 || Math.abs(origin.getY() + 8 - cameraY) > radius + 8
                    || Math.abs(origin.getZ() + 8 - cameraZ) > radius + 8) continue;
            if (filter != null && !filter.test(origin.getX() + 8 - cameraX, origin.getY() + 8 - cameraY, origin.getZ() + 8 - cameraZ)) continue;
            SectionMesh mesh = section.getSectionMesh();
            for (int l = 0; l < LAYERS.length; l++) {
                SectionBuffers buffers = mesh.getBuffers(LAYERS[l]);
                if (buffers == null || buffers.getIndexCount() <= 0) continue;
                if (!(buffers.getVertexBuffer() instanceof D3D11Buffer vb) || vb.page == null || vb.sectionId < 0 || vb.isClosed()) continue;
                shadowVbs[l].add(vb);
                shadowCounts[l].add(buffers.getIndexCount());
            }
        }
        if (shadowFrameBlock == null) {
            shadowFrameBlock = (D3D11Buffer) device.createBuffer(() -> "DX11Mod shadow terrain frame", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, 256);
        }
        ByteBuffer block = memAlloc(FRAME_BYTES).order(java.nio.ByteOrder.nativeOrder());
        try {
            memCopy(memAddress(frameScratch), memAddress(block), FRAME_BYTES);
            for (int i = 0; i < 16; i++) block.putFloat(i * 4, frame[i]);
            shadowFrameBlock.write(0, block);
        } finally {
            memFree(block);
        }
        GpuBufferSlice slice = shadowFrameBlock.slice(0, FRAME_BYTES);
        int fadeOne = Float.floatToRawIntBits(1.0f);
        boolean opaqueDone = false;
        for (ChunkSectionLayer layer : LAYERS) {
            if (layer.sortOnUpload() && !opaqueDone) {
                afterOpaque.run();
                opaqueDone = true;
            }
            int l = layer.ordinal();
            List<D3D11Buffer> vbs = shadowVbs[l];
            IntArrayList counts = shadowCounts[l];
            D3D11Pipeline pipeline = pipelines.apply(layer);
            if (vbs.isEmpty() || pipeline == null || !pipeline.isValid()) continue;
            beginInstances(vbs.size());
            for (int i = 0; i < vbs.size(); i++) {
                D3D11Buffer vb = vbs.get(i);
                int vertices = Math.min(counts.getInt(i) / 6 * 4, vb.arenaCapacity);
                setVertexCount(vb, vertices);
                addInstance(vb, fadeOne, 0, vertices);
            }
            swapShadowInstances();
            try {
                submitBuckets(pass, pipeline, slice);
            } finally {
                swapShadowInstances();
            }
        }
        if (!opaqueDone) afterOpaque.run();
    }

    private float @Nullable [] fogEnds(D3D11RenderPass pass) {
        GpuBufferSlice fog = pass.uniforms.get("Fog");
        if (!FOG_CULL || fog == null || !(fog.buffer() instanceof D3D11Buffer buffer) || buffer.cpu == null) return null;
        long base = memAddress(buffer.cpu) + fog.offset();
        float envEnd = memGetFloat(base + 20);
        float cylEnd = memGetFloat(base + 28);
        float envSafe = envEnd > 0f ? envEnd + 4.0f : 0f;
        float cylSafe = cylEnd > 0f ? cylEnd + 4.0f : 0f;
        fogScratch[0] = envEnd;
        fogScratch[1] = envSafe > 0f ? envSafe * envSafe : 0f;
        fogScratch[2] = cylEnd;
        fogScratch[3] = cylSafe > 0f ? cylSafe * cylSafe : 0f;
        return fogScratch;
    }

    private final float[] fogScratch = new float[4];

    private boolean fogged(float @Nullable [] fog, int ox, int oy, int oz) {
        if (fog == null) return false;
        double dx = Math.max(0.0, Math.abs(cameraX - (ox + 8)) - 8.0);
        double dy = Math.max(0.0, Math.abs(cameraY - (oy + 8)) - 8.0);
        double dz = Math.max(0.0, Math.abs(cameraZ - (oz + 8)) - 8.0);
        double xzSq = dx * dx + dz * dz;
        return xzSq + dy * dy >= fog[1] || dy >= fog[2] || xzSq >= fog[3];
    }

    private static final class Batch {
        ChunkSectionLayer layer;
        D3D11Pipeline pulled;
        final List<Page> pages = new ArrayList<>();
        int count, maxInstances, buckets, bands = 1;
        int[] counts = new int[CLASSES * 4], starts = new int[CLASSES * 4], quads = new int[CLASSES * 4];
        long buffer, view;
        int capacity;
    }

    private final Batch[] batches = {new Batch(), new Batch()};

    private void renderOpaqueTwoPass(com.mojang.blaze3d.textures.GpuTextureView atlas, ChunkSectionLayerGroup group,
                                     com.mojang.blaze3d.textures.GpuSampler sampler) {
        HiZCuller culler = device.hiZ;
        com.mojang.blaze3d.pipeline.RenderTarget target = group.outputTarget();
        int used = 0;
        long table;
        GpuBufferSlice frame;
        boolean useVis = false;
        long atlasSrv = ((D3D11TextureView) atlas).shaderResourceView();
        long atlasSampler = ((D3D11Sampler) sampler).state;
        resetFramePages();
        try {
            RenderPass pass = openGroupPass(group, target);
            try {
                D3D11RenderPass d3d = (D3D11RenderPass) pass;
                List<Page> opaquePages = pages.get("opaque");
                int opaquePageCount = opaquePages != null ? opaquePages.size() : 0;
                boolean allSlotsValid = opaquePageCount > 0;
                boolean allPosValid = opaquePageCount > 0;
                if (opaquePages != null) {
                    for (int i = 0; i < opaquePageCount; i++) {
                        Page p = opaquePages.get(i);
                        if (p.globalSlot < 0) allSlotsValid = false;
                        if (p.posSrv == NULL) allPosValid = false;
                    }
                }
                dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
                dev.dx11mod.api.Dx11PipelineHandle solidAddon = backend != null
                        ? backend.resolveTerrainPipeline(ChunkSectionLayer.SOLID.pipeline(), false) : null;
                dev.dx11mod.api.Dx11PipelineHandle cutoutAddon = backend != null
                        ? backend.resolveTerrainPipeline(ChunkSectionLayer.CUTOUT.pipeline(), false) : null;
                boolean packActive = (solidAddon instanceof D3D11Pipeline p && p.isValid())
                        || (cutoutAddon instanceof D3D11Pipeline p2 && p2.isValid());
                boolean wantVis = !packActive
                        && VisBuffer.ENABLED && allSlotsValid
                        && device.visBuffer.canUse(tableIds, opaquePageCount);
                boolean useFullDirect = wantVis && VisBuffer.useFullDirect();
                boolean useSolidDirect = wantVis && !useFullDirect && VisBuffer.SOLID_DIRECT && !VisBuffer.HYBRID_CUTOUT;
                if (wantVis && !useFullDirect && !useSolidDirect && !allPosValid) {
                    useSolidDirect = true;
                }

                int camSecX = 0, camSecY = 0, camSecZ = 0;
                if (wantVis) {
                    GpuBufferSlice globals = d3d.uniforms.get("Globals");
                    if (globals != null && globals.buffer() instanceof D3D11Buffer gb && gb.cpu != null) {
                        long gAddr = memAddress(gb.cpu) + globals.offset();
                        camSecX = memGetInt(gAddr) >> 4;
                        camSecY = memGetInt(gAddr + 4) >> 4;
                        camSecZ = memGetInt(gAddr + 8) >> 4;
                        if (solidCount > 0 || cutoutCount > 0) {
                            boolean fits8 = (useFullDirect || (gatherMaxOpaqueVerts <= 131072 && tableIds <= 65535))
                                    && (gatherMinSecX - camSecX >= -127) && (gatherMaxSecX - camSecX <= 127)
                                    && (gatherMinSecY - camSecY >= -127) && (gatherMaxSecY - camSecY <= 127)
                                    && (gatherMinSecZ - camSecZ >= -127) && (gatherMaxSecZ - camSecZ <= 127);
                            if (!fits8) wantVis = false;
                        }
                        if (!wantVis) {
                            useFullDirect = false;
                            useSolidDirect = false;
                        }
                    } else {
                        wantVis = false;
                        useFullDirect = false;
                        useSolidDirect = false;
                    }
                }

                float[] fog = fogEnds(d3d);
                if (opaquePages != null) {
                    for (int i = 0; i < opaquePageCount; i++) {
                        Page p = opaquePages.get(i);
                        p.frameSlot = i;
                        framePages.add(p);
                    }
                }

                boolean cacheHit = twoPassCacheValid && sameVisAsLast
                        && cachedTwoPassMeshSeq == pageGrowSeq
                        && cachedTwoPassPageCount == opaquePageCount;

                opaqueCacheValid = false;
                if (cacheHit) {
                    used = cachedTwoPassUsed;
                    if (fadingCount > 0) updateFadingTableEntries();
                } else {
                    for (int layerIdx = 0; layerIdx < 2; layerIdx++) {
                        boolean solid = layerIdx == 0;
                        int count = solid ? solidCount : cutoutCount;
                        if (count == 0) continue;
                        SectionRecord[] recs = solid ? solidRecs : cutoutRecs;
                        Batch batch = batches[used];
                        batch.layer = solid ? ChunkSectionLayer.SOLID : ChunkSectionLayer.CUTOUT;
                        batch.pulled = device.getOrCompilePulledPipeline(batch.layer.pipeline());
                        if (fillBatchSections(batch, recs, count, solid)) used++;
                    }
                    twoPassCacheValid = used > 0;
                    cachedTwoPassUsed = used;
                    cachedTwoPassMeshSeq = pageGrowSeq;
                    cachedTwoPassPageCount = opaquePageCount;
                }
                if (used == 0) {
                    twoPassCacheValid = false;
                    return;
                }

                culler.record(d3d, frameScratch);
                long c0 = FFI.callCount;
                ensureQuadIndices();
                table = sectionTable();
                long meta = sectionMeta();
                dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
                if (!culler.beginTwoPass(tableIds)) return;

                int solidIdx = -1, cutoutIdx = -1;
                for (int i = 0; i < used; i++) {
                    if (batches[i].layer == ChunkSectionLayer.SOLID) solidIdx = i;
                    else cutoutIdx = i;
                }
                boolean cutoutSinglePass = solidIdx >= 0 && cutoutIdx >= 0;
                if (cutoutSinglePass) {
                    Batch sb = batches[solidIdx];
                    if (!culler.phaseA(solidIdx, sb.view, table, meta, sb.count, sb.maxInstances, sb.buckets, sb.starts, sb.quads, wantVis, FACE_CULL, fog)) return;
                } else {
                    for (int i = 0; i < used; i++) {
                        Batch batch = batches[i];
                        if (!culler.phaseA(i, batch.view, table, meta, batch.count, batch.maxInstances, batch.buckets, batch.starts, batch.quads, wantVis, FACE_CULL, fog)) return;
                    }
                }
                if (useFullDirect && device.visBuffer.prepareFrame(d3d, frameScratch, frameCounter, false)) {
                    boolean hasCutout = cutoutIdx >= 0;
                    net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
                    com.mojang.blaze3d.textures.GpuTextureView lightmap = minecraft.gameRenderer.lightTexture().getTextureView();
                    com.mojang.blaze3d.textures.GpuSampler lightmapSampler = com.mojang.blaze3d.systems.RenderSystem.getSamplerCache()
                            .getClampToEdge(com.mojang.blaze3d.textures.FilterMode.LINEAR);
                    long lmSrv = ((D3D11TextureView) lightmap).shaderResourceView();
                    long lmSampler = ((D3D11Sampler) lightmapSampler).state;
                    boolean completedTargets = false;
                    try {
                        if (solidIdx >= 0) {
                            Batch sb = batches[solidIdx];
                            device.visBuffer.drawFullDirectIndirect(d3d, sb.pulled, table, sb.pages,
                                    culler.firstInstances(solidIdx), sb.counts, culler.firstArguments(solidIdx),
                                    sb.bands, false, true, false, atlasSrv, atlasSampler, lmSrv, lmSampler);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                        } else if (hasCutout) {
                            Batch cb = batches[cutoutIdx];
                            device.visBuffer.drawFullDirectIndirect(d3d, cb.pulled, table, cb.pages,
                                    culler.firstInstances(cutoutIdx), cb.counts, culler.firstArguments(cutoutIdx),
                                    cb.bands, true, true, false, atlasSrv, atlasSampler, lmSrv, lmSampler);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                        }
                        device.visBuffer.pauseOpaque(d3d);
                        if (!(target.getDepthTexture() instanceof D3D11Texture depth) || !culler.buildPyramid(depth)) return;
                        if (cutoutSinglePass) {
                            Batch sb = batches[solidIdx];
                            if (!culler.phaseB(solidIdx, sb.view, table, meta, sb.count, true, FACE_CULL, fog)) return;
                            Batch cb = batches[cutoutIdx];
                            if (!culler.phaseBOnePass(cutoutIdx, cb.view, table, meta, cb.count, cb.maxInstances, cb.buckets, cb.starts, cb.quads, true, FACE_CULL, fog)) return;
                        } else {
                            for (int i = 0; i < used; i++) {
                                Batch batch = batches[i];
                                if (!culler.phaseB(i, batch.view, table, meta, batch.count, true, FACE_CULL, fog)) return;
                            }
                        }
                        boolean firstPhaseB = true;
                        if (solidIdx >= 0) {
                            Batch sb = batches[solidIdx];
                            device.visBuffer.drawFullDirectIndirect(d3d, sb.pulled, table, sb.pages,
                                    culler.secondInstances(solidIdx), sb.counts, culler.secondArguments(solidIdx),
                                    sb.bands, false, true, true, atlasSrv, atlasSampler, lmSrv, lmSampler);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                            firstPhaseB = false;
                        }
                        if (hasCutout) {
                            Batch cb = batches[cutoutIdx];
                            device.visBuffer.drawFullDirectIndirect(d3d, cb.pulled, table, cb.pages,
                                    culler.secondInstances(cutoutIdx), cb.counts, culler.secondArguments(cutoutIdx),
                                    cb.bands, true, firstPhaseB, firstPhaseB, atlasSrv, atlasSampler, lmSrv, lmSampler);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                        }
                        completedTargets = true;
                    } finally {
                        d3d.encoder().invalidateVisTouchedState(completedTargets);
                        culler.endTwoPass();
                    }
                    return;
                }
                if (useSolidDirect && device.visBuffer.prepareFrame(d3d, frameScratch, frameCounter)) {
                    boolean hasCutout = cutoutIdx >= 0;
                    net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
                    com.mojang.blaze3d.textures.GpuTextureView lightmap = minecraft.gameRenderer.lightTexture().getTextureView();
                    com.mojang.blaze3d.textures.GpuSampler lightmapSampler = com.mojang.blaze3d.systems.RenderSystem.getSamplerCache()
                            .getClampToEdge(com.mojang.blaze3d.textures.FilterMode.LINEAR);
                    long lmSrv = ((D3D11TextureView) lightmap).shaderResourceView();
                    long lmSampler = ((D3D11Sampler) lightmapSampler).state;
                    boolean completedTargets = false;
                    try {
                        if (solidIdx >= 0) {
                            Batch sb = batches[solidIdx];
                            device.visBuffer.drawSolidDirect(d3d, sb.pulled, table, sb.pages,
                                    culler.firstInstances(solidIdx), sb.counts, null, 0, sb.bands,
                                    atlasSrv, atlasSampler, lmSrv, lmSampler, culler.firstArguments(solidIdx),
                                    false, false);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                        }
                        if (hasCutout && !cutoutSinglePass) {
                            Batch cb = batches[cutoutIdx];
                            if (!device.visBuffer.beginVisTarget(d3d, true)) return;
                            device.visBuffer.drawPrepassIndirect(cb.pulled, cb.pages,
                                    culler.firstInstances(cutoutIdx), cb.counts, culler.firstArguments(cutoutIdx),
                                    cb.bands, true, true, false, atlasSrv, atlasSampler);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                        }
                        device.visBuffer.pauseOpaque(d3d);
                        if (!(target.getDepthTexture() instanceof D3D11Texture depth) || !culler.buildPyramid(depth)) return;
                        if (cutoutSinglePass) {
                            Batch sb = batches[solidIdx];
                            if (!culler.phaseB(solidIdx, sb.view, table, meta, sb.count, true, FACE_CULL, fog)) return;
                            Batch cb = batches[cutoutIdx];
                            if (!culler.phaseBOnePass(cutoutIdx, cb.view, table, meta, cb.count, cb.maxInstances, cb.buckets, cb.starts, cb.quads, true, FACE_CULL, fog)) return;
                        } else {
                            for (int i = 0; i < used; i++) {
                                Batch batch = batches[i];
                                if (!culler.phaseB(i, batch.view, table, meta, batch.count, true, FACE_CULL, fog)) return;
                            }
                        }
                        if (solidIdx >= 0) {
                            Batch sb = batches[solidIdx];
                            device.visBuffer.drawSolidDirect(d3d, sb.pulled, table, sb.pages,
                                    culler.secondInstances(solidIdx), sb.counts, null, 0, sb.bands,
                                    atlasSrv, atlasSampler, lmSrv, lmSampler, culler.secondArguments(solidIdx),
                                    hasCutout && !cutoutSinglePass, hasCutout && !cutoutSinglePass);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                        }
                        if (hasCutout) {
                            Batch cb = batches[cutoutIdx];
                            if (cutoutSinglePass) {
                                if (!device.visBuffer.beginVisTarget(d3d, true)) return;
                            } else {
                                device.visBuffer.resumeOpaque(d3d);
                            }
                            device.visBuffer.drawPrepassIndirect(cb.pulled, cb.pages,
                                    culler.secondInstances(cutoutIdx), cb.counts, culler.secondArguments(cutoutIdx),
                                    cb.bands, true, true, false, atlasSrv, atlasSampler);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                            device.visBuffer.resolveOpaque(d3d, table, framePages, atlasSrv, atlasSampler, lmSrv, lmSampler);
                        }
                        completedTargets = true;
                    } finally {
                        d3d.encoder().invalidateVisTouchedState(completedTargets);
                        culler.endTwoPass();
                    }
                    return;
                }
                useVis = wantVis && !useSolidDirect && device.visBuffer.beginOpaque(d3d, frameScratch, frameCounter);
                if (useVis) {
                    boolean completedTargets = false;
                    try {
                        if (cutoutSinglePass) {
                            Batch sb = batches[solidIdx];
                            device.visBuffer.drawPrepassIndirect(sb.pulled, sb.pages,
                                    culler.firstInstances(solidIdx), sb.counts, culler.firstArguments(solidIdx), sb.bands,
                                    true, false, false, atlasSrv, atlasSampler);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                        } else {
                            for (int i = 0; i < used; i++) {
                                Batch batch = batches[i];
                                boolean cutout = batch.layer != ChunkSectionLayer.SOLID;
                                device.visBuffer.drawPrepassIndirect(batch.pulled, batch.pages,
                                        culler.firstInstances(i), batch.counts, culler.firstArguments(i), batch.bands,
                                        i == 0, cutout, false, atlasSrv, atlasSampler);
                                dev.dx11mod.FrameStats.pulledBatches++;
                                dev.dx11mod.FrameStats.culledBatches++;
                            }
                        }
                        device.visBuffer.pauseOpaque(d3d);
                        if (!(target.getDepthTexture() instanceof D3D11Texture depth) || !culler.buildPyramid(depth)) return;
                        if (cutoutSinglePass) {
                            Batch sb = batches[solidIdx];
                            if (!culler.phaseB(solidIdx, sb.view, table, meta, sb.count, true, FACE_CULL, fog)) return;
                            Batch cb = batches[cutoutIdx];
                            if (!culler.phaseBOnePass(cutoutIdx, cb.view, table, meta, cb.count, cb.maxInstances, cb.buckets, cb.starts, cb.quads, true, FACE_CULL, fog)) return;
                        } else {
                            for (int i = 0; i < used; i++) {
                                Batch batch = batches[i];
                                if (!culler.phaseB(i, batch.view, table, meta, batch.count, true, FACE_CULL, fog)) return;
                            }
                        }
                        device.visBuffer.resumeOpaque(d3d);
                        if (cutoutSinglePass) {
                            Batch sb = batches[solidIdx];
                            device.visBuffer.drawPrepassIndirect(sb.pulled, sb.pages,
                                    culler.secondInstances(solidIdx), sb.counts, culler.secondArguments(solidIdx), sb.bands,
                                    true, false, true, atlasSrv, atlasSampler);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                            Batch cb = batches[cutoutIdx];
                            device.visBuffer.drawPrepassIndirect(cb.pulled, cb.pages,
                                    culler.secondInstances(cutoutIdx), cb.counts, culler.secondArguments(cutoutIdx), cb.bands,
                                    false, true, false, atlasSrv, atlasSampler);
                            dev.dx11mod.FrameStats.pulledBatches++;
                            dev.dx11mod.FrameStats.culledBatches++;
                        } else {
                            for (int i = 0; i < used; i++) {
                                Batch batch = batches[i];
                                boolean cutout = batch.layer != ChunkSectionLayer.SOLID;
                                device.visBuffer.drawPrepassIndirect(batch.pulled, batch.pages,
                                        culler.secondInstances(i), batch.counts, culler.secondArguments(i), batch.bands,
                                        i == 0, cutout, !cutout, atlasSrv, atlasSampler);
                                dev.dx11mod.FrameStats.pulledBatches++;
                                dev.dx11mod.FrameStats.culledBatches++;
                            }
                        }
                        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
                        com.mojang.blaze3d.textures.GpuTextureView lightmap = minecraft.gameRenderer.lightTexture().getTextureView();
                        com.mojang.blaze3d.textures.GpuSampler lightmapSampler = com.mojang.blaze3d.systems.RenderSystem.getSamplerCache()
                                .getClampToEdge(com.mojang.blaze3d.textures.FilterMode.LINEAR);
                        device.visBuffer.resolveOpaque(d3d, table, framePages, atlasSrv, atlasSampler,
                                ((D3D11TextureView) lightmap).shaderResourceView(), ((D3D11Sampler) lightmapSampler).state);
                        completedTargets = true;
                    } finally {
                        if (!completedTargets) d3d.encoder().invalidateVisTouchedState(false);
                        culler.endTwoPass();
                    }
                    return;
                }
                if (wantVis) {
                    twoPassCacheValid = false;
                    culler.endTwoPass();
                    return;
                }
                long c1 = FFI.callCount;
                frame = writeFrame();
                dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c1;
                if (cutoutSinglePass) {
                    drawBatch(d3d, batches[solidIdx], atlas, sampler, frame, table, culler.firstInstances(solidIdx), culler.firstArguments(solidIdx));
                } else {
                    for (int i = 0; i < used; i++) {
                        drawBatch(d3d, batches[i], atlas, sampler, frame, table, culler.firstInstances(i), culler.firstArguments(i));
                    }
                }
            } finally {
                pass.close();
            }
            if (!(target.getDepthTexture() instanceof D3D11Texture depth) || !culler.buildPyramid(depth)) return;
            pass = openGroupPass(group, target);
            try {
                D3D11RenderPass d3d = (D3D11RenderPass) pass;
                float[] fogB = fogEnds(d3d);
                long metaB = sectionMeta();
                int solidIdx = -1, cutoutIdx = -1;
                for (int i = 0; i < used; i++) {
                    if (batches[i].layer == ChunkSectionLayer.SOLID) solidIdx = i;
                    else cutoutIdx = i;
                }
                if (solidIdx >= 0 && cutoutIdx >= 0) {
                    Batch sb = batches[solidIdx];
                    if (!culler.phaseB(solidIdx, sb.view, table, metaB, sb.count, false, FACE_CULL, fogB)) return;
                    Batch cb = batches[cutoutIdx];
                    if (!culler.phaseBOnePass(cutoutIdx, cb.view, table, metaB, cb.count, cb.maxInstances, cb.buckets, cb.starts, cb.quads, false, FACE_CULL, fogB)) return;
                    drawBatch(d3d, sb, atlas, sampler, frame, table, culler.secondInstances(solidIdx), culler.secondArguments(solidIdx));
                    drawBatch(d3d, cb, atlas, sampler, frame, table, culler.secondInstances(cutoutIdx), culler.secondArguments(cutoutIdx));
                } else {
                    for (int i = 0; i < used; i++) {
                        Batch batch = batches[i];
                        if (!culler.phaseB(i, batch.view, table, metaB, batch.count, false, FACE_CULL, fogB)) return;
                    }
                    for (int i = 0; i < used; i++) {
                        drawBatch(d3d, batches[i], atlas, sampler, frame, table, culler.secondInstances(i), culler.secondArguments(i));
                    }
                }
            } finally {
                pass.close();
                culler.endTwoPass();
            }
        } finally {
            resetFramePages();
        }
    }

    private RenderPass openGroupPass(ChunkSectionLayerGroup group, com.mojang.blaze3d.pipeline.RenderTarget target) {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        RenderPass pass = com.mojang.blaze3d.systems.RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Section layers for " + group.label(), target.getColorTextureView(), java.util.OptionalInt.empty(),
                target.getDepthTextureView(), java.util.OptionalDouble.empty());
        com.mojang.blaze3d.systems.RenderSystem.bindDefaultUniforms(pass);
        pass.bindTexture("Sampler2", minecraft.gameRenderer.lightTexture().getTextureView(),
                com.mojang.blaze3d.systems.RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.LINEAR));
        return pass;
    }

    private boolean fillBatchSections(Batch batch, SectionRecord[] recs, int count, boolean solid) {
        int pagesN = framePages.size();
        int buckets = pagesN * VIS_CLUSTER_COUNT;
        if (batch.counts.length < buckets) {
            batch.counts = new int[buckets];
            batch.starts = new int[buckets];
            batch.quads = new int[buckets];
        }
        int[] counts = batch.counts;
        Arrays.fill(counts, 0, buckets, 0);

        long c0 = FFI.callCount;
        int written = 0;
        try {
            if (batch.capacity < count) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    long oldView = batch.view, oldBuf = batch.buffer;
                    batch.view = batch.buffer = NULL;
                    batch.capacity = 0;
                    D3D11.release(oldView);
                    D3D11.release(oldBuf);
                    int capacity = Math.max(1024, Integer.highestOneBit(Math.max(1, count - 1)) << 1);
                    ByteBuffer desc = stack.calloc(4, 24);
                    desc.putInt(0, capacity * 4).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, D3D11_BIND_SHADER_RESOURCE)
                            .putInt(12, D3D11_CPU_ACCESS_WRITE).putInt(16, D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS);
                    PointerBuffer p = stack.callocPointer(1);
                    check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(two-pass sections)");
                    batch.buffer = p.get(0);
                    batch.view = createRawView(stack, batch.buffer, (long) capacity * 4L);
                    batch.capacity = capacity;
                }
            }
            check(mapDiscard(batch.buffer), "Map(two-pass sections)");
            long dst = memGetAddress(mapScratch);
            for (int i = 0; i < count; i++) {
                SectionRecord rec = recs[i];
                D3D11Buffer vb = solid ? rec.solidVb : rec.cutoutVb;
                if (vb == null || vb.isClosed() || vb.page == null) continue;
                Page page = vb.page;
                int drawSlot = page.frameSlot >= 0 ? page.frameSlot : 0;
                int tableSlot = page.globalSlot >= 0 ? page.globalSlot : Math.max(0, page.frameSlot);
                int sectionId = solid ? rec.solidSectionId : rec.cutoutSectionId;
                int fade = rec.frameFade;
                if (solid) {
                    if (rec.solidTableSlot != tableSlot || rec.solidTableFade != fade) {
                        setSectionFrameInfo(sectionId, tableSlot, fade);
                        rec.solidTableSlot = tableSlot;
                        rec.solidTableFade = fade;
                    }
                    int base = drawSlot * VIS_CLUSTER_COUNT;
                    counts[base] += rec.solidMaxB0;
                    counts[base + 1] += rec.solidMaxB1;
                    counts[base + 2] += rec.solidMaxB2;
                    counts[base + 3] += rec.solidMaxB3;
                } else {
                    if (rec.cutoutTableSlot != tableSlot || rec.cutoutTableFade != fade) {
                        setSectionFrameInfo(sectionId, tableSlot, fade);
                        rec.cutoutTableSlot = tableSlot;
                        rec.cutoutTableFade = fade;
                    }
                    int base = drawSlot * VIS_CLUSTER_COUNT;
                    counts[base] += rec.cutoutMaxB0;
                    counts[base + 1] += rec.cutoutMaxB1;
                    counts[base + 2] += rec.cutoutMaxB2;
                    counts[base + 3] += rec.cutoutMaxB3;
                }
                memPutInt(dst + (long) written * 4L, (sectionId & 0xFFFFF) | (drawSlot << 20));
                written++;
            }
            unmapBuffer(batch.buffer);
        } finally {
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }
        int running = 0;
        for (int b = 0; b < buckets; b++) {
            batch.starts[b] = running;
            batch.quads[b] = VIS_CLUSTERS[b % VIS_CLUSTER_COUNT];
            running += counts[b];
        }
        if (written == 0 || running == 0) return false;
        batch.count = written;
        batch.maxInstances = running;
        batch.buckets = buckets;
        batch.bands = 1;
        batch.pages.clear();
        batch.pages.addAll(framePages);
        return true;
    }

    private void drawBatch(D3D11RenderPass pass, Batch batch, com.mojang.blaze3d.textures.GpuTextureView atlas,
                           com.mojang.blaze3d.textures.GpuSampler sampler, GpuBufferSlice frame, long table, long instances, long args) {
        pass.setPipeline(batch.layer.pipeline());
        pass.bindTexture("Sampler0", atlas, sampler);
        D3D11CommandEncoder encoder = pass.encoder();
        long c0 = FFI.callCount;
        try {
            if (!encoder.beginPulled(pass, batch.pulled, frame, table, batch.pages.get(0).srv, instances)) return;
            dev.dx11mod.FrameStats.pulledBatches++;
            dev.dx11mod.FrameStats.culledBatches++;
            int pagesN = batch.pages.size();
            int bandStride = pagesN * VIS_CLUSTER_COUNT;
            for (int band = 0; band < batch.bands; band++) {
                int bandBase = band * bandStride;
                for (int p = 0; p < pagesN; p++) {
                    int base = bandBase + p * VIS_CLUSTER_COUNT;
                    if (!rangeHasBuckets(batch.counts, base, VIS_CLUSTER_COUNT)) continue;
                    encoder.setPulledVertices(batch.pulled, batch.pages.get(p).srv);
                    for (int c = 0; c < VIS_CLUSTER_COUNT; c++) {
                        int b = base + c;
                        if (batch.counts[b] != 0) encoder.drawPulledIndirect(quadIndices, args, b * 20);
                    }
                }
            }
        } finally {
            encoder.endRegion(pass);
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }
    }

    private static final int MAX_SORTED_PAGES = 16;

    private static final class SortedLayerCache {
        Page[] pages = new Page[4];
        long[] pageSrvs = new long[4];
        int pageCount;
        long pageGrowSeq = -1L;
        int count;
        int totalIndices;
        int copCount;
        int nonCopCount;
        boolean runsMode;
        int runCount;
        boolean singleNoFog;
        int[] runOps = new int[256];
        int[] ids = new int[256];
        int[] versions = new int[256];
        int[] fades = new int[256];
        int[] fadeDstSlot = new int[256];
        SectionRecord[] steadyRecs = new SectionRecord[256];
        double camX, camY, camZ;
        double minDistSq;
        boolean steadyValid;
        long steadyGatherSeq = -1L;
        int steadySrcCount;
        int steadyCamSecX, steadyCamSecY, steadyCamSecZ;
        double steadyFogCamX, steadyFogCamY, steadyFogCamZ;
        float steadyFogEnv, steadyFogCyl, steadyNoFogMaxDist;
        boolean steadyHasNonCoplanar;
        boolean steadyHadFading;
        boolean steadyAnyFogCulled;
        int instCamSecX, instCamSecY, instCamSecZ;
        long sortedIb;
        int ibCapacity;
        long instBuffer, instSrv;
        int instCapacity;
        long coplanarInstBuffer;
        int coplanarInstCapacity;
        long instScratch = nmemAlloc(4096);
        int instScratchBytes = 4096;
        long coplanarScratch = nmemAlloc(4096);
        int coplanarScratchBytes = 4096;

        void close() {
            Arrays.fill(steadyRecs, null);
            D3D11.release(sortedIb);
            D3D11.release(instSrv);
            D3D11.release(instBuffer);
            D3D11.release(coplanarInstBuffer);
            sortedIb = instSrv = instBuffer = coplanarInstBuffer = NULL;
            nmemFree(instScratch);
            nmemFree(coplanarScratch);
        }
    }

    private final SortedLayerCache[] sortedCaches = {new SortedLayerCache(), new SortedLayerCache()};
    private SectionRecord[] sortedRecs = new SectionRecord[1024];
    private int[] sortedPageIdx = new int[1024];
    private int[] sortedQuadsScratch = new int[1024];
    private int[][] sortedOrdersScratch = new int[1024][];
    private int lastSortedTotalQuads;
    private int lastSortedNonCoplanarQuads;
    private final Page[] sortedFramePages = new Page[MAX_SORTED_PAGES];
    private long[] quadSortKeys = new long[1024];
    private static final int COP_CLASSES = 3;
    private static final int MAX_INSTANCED_STRETCHES = 16;
    private static final int MAX_MIXED_COP_QUADS = 512;
    private int[] coplanarClassCounts = new int[COP_CLASSES];
    private int[] coplanarClassCursor = new int[COP_CLASSES];
    private int[] coplanarClassMaxQuads = new int[COP_CLASSES];
    private int[] copStretchStart = new int[128];
    private int[] copStretchEnd = new int[128];
    private int[] copStretchQuads = new int[128];
    private int[] copStretchMaxQ = new int[128];
    private boolean[] copStretchSamePlane = new boolean[128];
    private final int[] copSelectedIndices = new int[MAX_INSTANCED_STRETCHES];
    private int[] sortedStretchEnd = new int[1024];
    private SectionRecord[] sortedPartitionRecs = new SectionRecord[1024];
    private int[] sortedPartitionPageIdx = new int[1024];

    private int recordCoplanarStretch(int count, int start, int end, int quads, int maxQ, boolean samePlane) {
        if (count >= copStretchStart.length) {
            int next = Math.max(count + 1, copStretchStart.length * 2);
            copStretchStart = Arrays.copyOf(copStretchStart, next);
            copStretchEnd = Arrays.copyOf(copStretchEnd, next);
            copStretchQuads = Arrays.copyOf(copStretchQuads, next);
            copStretchMaxQ = Arrays.copyOf(copStretchMaxQ, next);
            copStretchSamePlane = Arrays.copyOf(copStretchSamePlane, next);
        }
        copStretchStart[count] = start;
        copStretchEnd[count] = end;
        copStretchQuads[count] = quads;
        copStretchMaxQ[count] = maxQ;
        copStretchSamePlane[count] = samePlane;
        return count + 1;
    }

    private static int copClassOf(int quads) {
        if (quads <= 128) return 0;
        if (quads <= 1024) return 1;
        return 2;
    }

    private static int packRelSec(int dx, int dy, int dz) {
        return ((dx + 128) & 0xFF) | (((dy + 128) & 0xFF) << 8) | (((dz + 128) & 0xFF) << 16);
    }

    private static float sortedNoFogMaxDist(D3D11RenderPass pass) {
        GpuBufferSlice fogSlice = pass.uniforms.get("Fog");
        if (fogSlice == null || !(fogSlice.buffer() instanceof D3D11Buffer fb) || fb.cpu == null) return -1.0f;
        long a = memAddress(fb.cpu) + fogSlice.offset();
        float fogA = memGetFloat(a + 12);
        if (fogA <= 1e-4f) return 1e6f;
        float envStart = memGetFloat(a + 16);
        float rdStart = memGetFloat(a + 24);
        return Math.min(envStart, rdStart) - 15.0f;
    }

    private boolean hiddenKnown;
    private boolean cachedSwOcc;

    private boolean hidden(SectionRecord rec) {
        double dx = rec.originX + 8.0 - cameraX, dy = rec.originY + 8.0 - cameraY, dz = rec.originZ + 8.0 - cameraZ;
        return swOccluder.isOccluded(rec.originX, rec.originY, rec.originZ, dx * dx + dy * dy + dz * dz);
    }

    private boolean cameraInsideSolid() {
        net.minecraft.client.multiplayer.ClientLevel level = net.minecraft.client.Minecraft.getInstance().level;
        return level == null || level.getBlockState(net.minecraft.core.BlockPos.containing(cameraX, cameraY, cameraZ)).isSolidRender();
    }

    private void drawSortedLayer(D3D11RenderPass pass, D3D11Pipeline pulled, SectionRecord[] recs, int n,
                                 ChunkSectionLayer layer, boolean packPulled,
                                 long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler) {
        boolean tripwire = layer == ChunkSectionLayer.TRIPWIRE;
        SortedLayerCache cache = sortedCaches[tripwire ? 1 : 0];
        float[] fog = fogEnds(pass);
        float fogEnv = fog != null ? fog[0] : 0f;
        float fogCyl = fog != null ? fog[2] : 0f;
        float noFogMaxDist = tripwire ? -1.0f : sortedNoFogMaxDist(pass);
        int camSecX = 0, camSecY = 0, camSecZ = 0;
        boolean hasGlobals = false;
        GpuBufferSlice globals = pass.uniforms.get("Globals");
        if (globals != null && globals.buffer() instanceof D3D11Buffer gb && gb.cpu != null) {
            long gAddr = memAddress(gb.cpu) + globals.offset();
            camSecX = memGetInt(gAddr) >> 4;
            camSecY = memGetInt(gAddr + 4) >> 4;
            camSecZ = memGetInt(gAddr + 8) >> 4;
            hasGlobals = true;
        }

        boolean sameLayerVis = tripwire ? sameTripwireAsLast : sameTransAsLast;
        long layerChangeSeq = tripwire ? tripwireChangeSeq : transChangeSeq;
        boolean layerFading = tripwire ? anyTripwireFading : anyTransFading;
        if (!packPulled && hasGlobals && tryDrawSortedSteady(pass, pulled, cache, n, tripwire,
                sameLayerVis, layerChangeSeq, layerFading, camSecX, camSecY, camSecZ,
                fog != null, fogEnv, fogCyl, noFogMaxDist, atlasSrv, atlasSampler, lightmapSrv, lightmapSampler)) {
            return;
        }

        if (sortedRecs.length < n) {
            int cap = Math.max(n, sortedRecs.length * 2);
            sortedRecs = new SectionRecord[cap];
            sortedPageIdx = new int[cap];
            sortedQuadsScratch = new int[cap];
            sortedOrdersScratch = new int[cap][];
            sortedStretchEnd = new int[cap];
            sortedPartitionRecs = new SectionRecord[cap];
            sortedPartitionPageIdx = new int[cap];
        }

        int drawn = 0;
        int pageCount = 0;
        boolean anyFogCulled = false;
        boolean canCoalesce = !packPulled && hasGlobals && n <= (1 << 14);
        long domCandPk = 0L;
        int domCandVotes = 0;

        for (int i = n - 1; i >= 0; i--) {
            SectionRecord rec = recs[i];
            D3D11Buffer vb = tripwire ? rec.tripwireVb : rec.transVb;
            if (vb == null || vb.isClosed() || vb.page == null) continue;
            if (fogged(fog, rec.originX, rec.originY, rec.originZ)) {
                anyFogCulled = true;
                continue;
            }
            if (packPulled && hiddenKnown && !SoftwareOccluder.SHOW_HIDDEN && hidden(rec)) continue;
            int slot = drawn++;
            sortedRecs[slot] = rec;
            if (canCoalesce) {
                int rdx = rec.secX - camSecX, rdy = rec.secY - camSecY, rdz = rec.secZ - camSecZ;
                if (rdx < -127 || rdx > 127 || rdy < -127 || rdy > 127 || rdz < -127 || rdz > 127) {
                    canCoalesce = false;
                    continue;
                }
                Page page = vb.page;
                int pIdx = -1;
                for (int p = 0; p < pageCount; p++) {
                    if (sortedFramePages[p] == page) {
                        pIdx = p;
                        break;
                    }
                }
                if (pIdx < 0) {
                    if (pageCount < MAX_SORTED_PAGES) {
                        pIdx = pageCount++;
                        sortedFramePages[pIdx] = page;
                    } else {
                        canCoalesce = false;
                    }
                }
                sortedPageIdx[slot] = pIdx;
                int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
                int idxCount = tripwire ? rec.tripwireIdxCount : rec.transIdxCount;
                int quads = idxCount / 6;
                if (quads <= 0 || quads * 4 > (1 << 17) || id >= sectionCentroids.length || sectionCentroids[id] == null
                        || sectionCentroids[id].length < quads * 3) {
                    canCoalesce = false;
                } else {
                    long pk = (id < sectionPlaneKey.length && quads <= VisBuffer.CLUSTER_QUADS) ? sectionPlaneKey[id] : 0L;
                    if ((pk >>> 60) == 1L) {
                        if (pk == domCandPk) domCandVotes++;
                        else if (domCandVotes == 0) { domCandPk = pk; domCandVotes = 1; }
                        else domCandVotes--;
                    }
                }
            }
        }
        if (drawn == 0) {
            if (!packPulled && hasGlobals) {
                cache.count = 0;
                cache.pageGrowSeq = pageGrowSeq;
                markSortedSteady(cache, layerChangeSeq, n, camSecX, camSecY, camSecZ, fogEnv, fogCyl, noFogMaxDist, false, layerFading, anyFogCulled);
            }
            return;
        }

        if (canCoalesce && domCandPk != 0L && drawn >= 8) {
            partitionDominantPlane(drawn, tripwire, domCandPk);
        }

        if (canCoalesce && pageCount > 0 && drawn <= (1 << 14)) {
            int stretchCount = findCoplanarStretches(drawn, tripwire);
            int totalQuads = lastSortedTotalQuads;
            int nonCoplanarQuads = lastSortedNonCoplanarQuads;

            int minStretchQuads = nonCoplanarQuads == 0 ? 128 : 256;
            int selCount = selectTopCoplanarStretches(stretchCount, minStretchQuads);
            int selectedQuads = 0;
            for (int j = 0; j < selCount; j++) selectedQuads += copStretchQuads[copSelectedIndices[j]];
            int ibQuads = totalQuads - selectedQuads;

            boolean multiPage = pageCount > 1;
            boolean useRuns = multiPage
                    || (nonCoplanarQuads == 0 && selectedQuads >= 256)
                    || selectedQuads >= 512;

            if (useRuns) {
                if (drawSortedWithRuns(pass, pulled, cache, drawn, n, pageCount, tripwire,
                        layerChangeSeq, layerFading, anyFogCulled, camSecX, camSecY, camSecZ,
                        fogEnv, fogCyl, noFogMaxDist, nonCoplanarQuads, selectedQuads, ibQuads, selCount,
                        atlasSrv, atlasSampler, lightmapSrv, lightmapSampler)) {
                    return;
                }
            }

            if (!multiPage) {
                if (drawSortedSinglePage(pass, pulled, cache, sortedFramePages[0], drawn, n, tripwire,
                        layerChangeSeq, layerFading, anyFogCulled, camSecX, camSecY, camSecZ,
                        fogEnv, fogCyl, noFogMaxDist, totalQuads, nonCoplanarQuads,
                        atlasSrv, atlasSampler, lightmapSrv, lightmapSampler)) {
                    return;
                }
            }
        }

        drawSortedImmediate(pass, pulled, cache, drawn, tripwire);
    }

    private void markSortedSteady(SortedLayerCache cache, long layerChangeSeq, int srcCount,
                                  int camSecX, int camSecY, int camSecZ,
                                  float fogEnv, float fogCyl, float noFogMaxDist,
                                  boolean hasNonCoplanar, boolean layerFading, boolean anyFogCulled) {
        cache.steadyValid = true;
        cache.steadyGatherSeq = layerChangeSeq;
        cache.steadySrcCount = srcCount;
        cache.steadyCamSecX = camSecX;
        cache.steadyCamSecY = camSecY;
        cache.steadyCamSecZ = camSecZ;
        cache.steadyFogCamX = cameraX;
        cache.steadyFogCamY = cameraY;
        cache.steadyFogCamZ = cameraZ;
        cache.steadyFogEnv = fogEnv;
        cache.steadyFogCyl = fogCyl;
        cache.steadyNoFogMaxDist = noFogMaxDist;
        cache.steadyHasNonCoplanar = hasNonCoplanar;
        cache.steadyHadFading = layerFading;
        cache.steadyAnyFogCulled = anyFogCulled;
    }

    private boolean tryDrawSortedSteady(D3D11RenderPass pass, D3D11Pipeline pulled, SortedLayerCache cache,
                                        int n, boolean tripwire, boolean sameLayerVis, long layerChangeSeq,
                                        boolean layerFading, int camSecX, int camSecY, int camSecZ,
                                        boolean hasFog, float fogEnv, float fogCyl, float noFogMaxDist,
                                        long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler) {
        if (!sameLayerVis || !cache.steadyValid
                || cache.steadyGatherSeq != layerChangeSeq
                || cache.steadySrcCount != n
                || cache.pageGrowSeq != pageGrowSeq
                || cache.steadyFogEnv != fogEnv || cache.steadyFogCyl != fogCyl
                || cache.steadyNoFogMaxDist != noFogMaxDist) {
            return false;
        }
        boolean camSecChanged = cache.steadyCamSecX != camSecX || cache.steadyCamSecY != camSecY || cache.steadyCamSecZ != camSecZ;
        boolean fadeActive = layerFading || cache.steadyHadFading;
        if (!cache.runsMode && (fadeActive || camSecChanged)) return false;
        if (hasFog && cache.steadyAnyFogCulled) {
            double fdx = cameraX - cache.steadyFogCamX, fdy = cameraY - cache.steadyFogCamY, fdz = cameraZ - cache.steadyFogCamZ;
            if ((fdx * fdx + fdy * fdy + fdz * fdz) > 16.0) return false;
        }
        if (cache.steadyHasNonCoplanar) {
            double cdx = cameraX - cache.camX, cdy = cameraY - cache.camY, cdz = cameraZ - cache.camZ;
            double camMoveSq = cdx * cdx + cdy * cdy + cdz * cdz;
            double ibMoveThreshSq = Math.max(4.0, cache.minDistSq * 0.005);
            if (camMoveSq > ibMoveThreshSq) {
                if (!cache.runsMode || anySectionNeedsResort(cache.steadyRecs, cache.count, tripwire)) return false;
                cache.camX = cameraX; cache.camY = cameraY; cache.camZ = cameraZ;
            }
        }
        if (cache.count == 0) return true;
        if (cache.runsMode) {
            if (fadeActive || camSecChanged) {
                if (camSecChanged && !sortedRelSecFits(cache.steadyRecs, cache.count, camSecX, camSecY, camSecZ)) return false;
                updateSortedRunsFades(cache, cache.steadyRecs, cache.count, camSecChanged, camSecX, camSecY, camSecZ);
                cache.steadyCamSecX = camSecX; cache.steadyCamSecY = camSecY; cache.steadyCamSecZ = camSecZ;
                cache.steadyHadFading = layerFading;
            }
            int runDraws = device.visBuffer.drawSortedRuns(pass, pulled, frameScratch, frameCounter,
                    cache.pageSrvs, cache.pageCount, cache.instSrv, cache.sortedIb, cache.coplanarInstBuffer,
                    cache.runOps, cache.runCount, tripwire, atlasSrv, atlasSampler, lightmapSrv, lightmapSampler);
            if (runDraws > 0) {
                dev.dx11mod.FrameStats.pulledBatches++;
                dev.dx11mod.FrameStats.sortedDraws += runDraws;
                return true;
            }
        } else if (cache.pageCount == 1) {
            if (device.visBuffer.drawSorted(pass, pulled, frameScratch, frameCounter, cache.pageSrvs[0],
                    cache.instSrv, cache.sortedIb, cache.totalIndices, tripwire, cache.singleNoFog,
                    atlasSrv, atlasSampler, lightmapSrv, lightmapSampler)) {
                dev.dx11mod.FrameStats.pulledBatches++;
                dev.dx11mod.FrameStats.sortedDraws++;
                return true;
            }
        }
        return false;
    }

    private static boolean sortedRelSecFits(SectionRecord[] recs, int count, int camSecX, int camSecY, int camSecZ) {
        for (int i = 0; i < count; i++) {
            SectionRecord rec = recs[i];
            int rdx = rec.secX - camSecX, rdy = rec.secY - camSecY, rdz = rec.secZ - camSecZ;
            if (rdx < -127 || rdx > 127 || rdy < -127 || rdy > 127 || rdz < -127 || rdz > 127) return false;
        }
        return true;
    }

    private void partitionDominantPlane(int drawn, boolean tripwire, long domCandPk) {
        int domCount = 0;
        int domY = 0;
        long[] pks = sectionPlaneKey;
        int pkLen = pks.length;
        for (int d = 0; d < drawn; d++) {
            SectionRecord rec = sortedRecs[d];
            int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
            if (id < pkLen && pks[id] == domCandPk) {
                domCount++;
                domY = sectionMinY[id];
            }
        }
        double camYQuant = (cameraY + 8.0) * 2048.0;
        if (domCount < 6 || Math.abs(camYQuant - domY) <= 64.0) return;

        boolean camAbove = camYQuant > domY;
        SectionRecord[] tmpRecs = sortedPartitionRecs;
        int[] tmpPages = sortedPartitionPageIdx;
        int[] minYs = sectionMinY;
        int[] maxYs = sectionMaxY;
        int segStart = 0;
        while (segStart < drawn) {
            int segEnd = segStart;
            boolean hasOnPlane = false;
            boolean hasOther = false;
            while (segEnd < drawn) {
                SectionRecord rec = sortedRecs[segEnd];
                int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
                int lo = id < minYs.length ? minYs[id] : Integer.MIN_VALUE;
                int hi = id < maxYs.length ? maxYs[id] : Integer.MAX_VALUE;
                if (lo < domY && hi > domY) break;
                if (id < pkLen && pks[id] == domCandPk) hasOnPlane = true;
                else hasOther = true;
                segEnd++;
            }
            if (hasOnPlane && hasOther && segEnd - segStart >= 3) {
                int out = segStart;
                for (int k = segStart; k < segEnd; k++) {
                    SectionRecord rec = sortedRecs[k];
                    int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
                    if (id < pkLen && pks[id] == domCandPk) continue;
                    boolean behind = camAbove ? (maxYs[id] <= domY) : (minYs[id] >= domY);
                    if (behind) {
                        tmpRecs[out] = rec;
                        tmpPages[out] = sortedPageIdx[k];
                        out++;
                    }
                }
                for (int k = segStart; k < segEnd; k++) {
                    SectionRecord rec = sortedRecs[k];
                    int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
                    if (id < pkLen && pks[id] == domCandPk) {
                        tmpRecs[out] = rec;
                        tmpPages[out] = sortedPageIdx[k];
                        out++;
                    }
                }
                for (int k = segStart; k < segEnd; k++) {
                    SectionRecord rec = sortedRecs[k];
                    int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
                    if (id < pkLen && pks[id] == domCandPk) continue;
                    boolean behind = camAbove ? (maxYs[id] <= domY) : (minYs[id] >= domY);
                    if (!behind) {
                        tmpRecs[out] = rec;
                        tmpPages[out] = sortedPageIdx[k];
                        out++;
                    }
                }
                System.arraycopy(tmpRecs, segStart, sortedRecs, segStart, segEnd - segStart);
                System.arraycopy(tmpPages, segStart, sortedPageIdx, segStart, segEnd - segStart);
            }
            segStart = segEnd + 1;
        }
    }

    private int findCoplanarStretches(int drawn, boolean tripwire) {
        int totalQuads = 0;
        int nonCoplanarQuads = 0;
        int stretchCount = 0;
        int openStart = -1, openPageGroup = -1, openQuads = 0, openMaxQ = 0;
        long openFirstPk = 0L;
        boolean openSamePlane = true;
        long[] pks = sectionPlaneKey;
        int pkLen = pks.length;
        for (int slot = 0; slot < drawn; slot++) {
            SectionRecord rec = sortedRecs[slot];
            int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
            int quads = (tripwire ? rec.tripwireIdxCount : rec.transIdxCount) / 6;
            totalQuads += quads;
            long pk = (id < pkLen && quads <= VisBuffer.CLUSTER_QUADS) ? pks[id] : 0L;
            if (pk != 0L) {
                int pg = sortedPageIdx[slot] >>> 2;
                boolean canExtend = openStart >= 0 && pg == openPageGroup
                        && (pk == openFirstPk || (quads <= MAX_MIXED_COP_QUADS && openMaxQ <= MAX_MIXED_COP_QUADS));
                if (canExtend) {
                    openQuads += quads;
                    if (quads > openMaxQ) openMaxQ = quads;
                    if (pk != openFirstPk) openSamePlane = false;
                } else {
                    if (openStart >= 0) {
                        stretchCount = recordCoplanarStretch(stretchCount, openStart, slot, openQuads, openMaxQ, openSamePlane);
                    }
                    openStart = slot;
                    openPageGroup = pg;
                    openFirstPk = pk;
                    openSamePlane = true;
                    openQuads = quads;
                    openMaxQ = quads;
                }
            } else {
                nonCoplanarQuads += quads;
                if (openStart >= 0) {
                    stretchCount = recordCoplanarStretch(stretchCount, openStart, slot, openQuads, openMaxQ, openSamePlane);
                    openStart = -1;
                }
            }
        }
        if (openStart >= 0) {
            stretchCount = recordCoplanarStretch(stretchCount, openStart, drawn, openQuads, openMaxQ, openSamePlane);
        }
        lastSortedTotalQuads = totalQuads;
        lastSortedNonCoplanarQuads = nonCoplanarQuads;
        return stretchCount;
    }

    private int selectTopCoplanarStretches(int stretchCount, int minStretchQuads) {
        int selCount = 0;
        for (int s = 0; s < stretchCount; s++) {
            int sq = copStretchQuads[s];
            if (sq < minStretchQuads) continue;
            if (selCount < MAX_INSTANCED_STRETCHES) {
                copSelectedIndices[selCount++] = s;
            } else {
                int minPos = 0;
                int minVal = copStretchQuads[copSelectedIndices[0]];
                for (int j = 1; j < MAX_INSTANCED_STRETCHES; j++) {
                    int v = copStretchQuads[copSelectedIndices[j]];
                    if (v < minVal) {
                        minVal = v;
                        minPos = j;
                    }
                }
                if (sq > minVal) copSelectedIndices[minPos] = s;
            }
        }
        return selCount;
    }

    private boolean drawSortedWithRuns(D3D11RenderPass pass, D3D11Pipeline pulled, SortedLayerCache cache,
                                       int drawn, int srcCount, int pageCount, boolean tripwire,
                                       long layerChangeSeq, boolean layerFading, boolean anyFogCulled,
                                       int camSecX, int camSecY, int camSecZ,
                                       float fogEnv, float fogCyl, float noFogMaxDist,
                                       int nonCoplanarQuads, int selectedQuads, int ibQuads, int selCount,
                                       long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler) {
        double dx = cameraX - cache.camX, dy = cameraY - cache.camY, dz = cameraZ - cache.camZ;
        double camMoveSq = dx * dx + dy * dy + dz * dz;
        double ibMoveThreshSq = Math.max(4.0, cache.minDistSq * 0.005);
        boolean camSecChanged = cache.instCamSecX != camSecX || cache.instCamSecY != camSecY || cache.instCamSecZ != camSecZ;

        boolean sameMeta = cache.runsMode && cache.pageGrowSeq == pageGrowSeq && cache.pageCount == pageCount && cache.count == drawn;
        if (sameMeta) {
            for (int p = 0; p < pageCount; p++) {
                if (cache.pages[p] != sortedFramePages[p]) {
                    sameMeta = false;
                    break;
                }
            }
        }
        boolean instHit = sameMeta && !camSecChanged;
        if (sameMeta) {
            for (int d = 0; d < drawn; d++) {
                SectionRecord rec = sortedRecs[d];
                int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
                if (cache.ids[d] != id || cache.versions[d] != rec.buildId) {
                    sameMeta = false;
                    instHit = false;
                    break;
                }
                if (cache.fades[d] != rec.frameFade) {
                    instHit = false;
                }
            }
        }
        boolean hit = sameMeta && (nonCoplanarQuads == 0 || camMoveSq <= ibMoveThreshSq
                || !anySectionNeedsResort(sortedRecs, drawn, tripwire));
        if (hit && nonCoplanarQuads > 0 && camMoveSq > ibMoveThreshSq) {
            cache.camX = cameraX; cache.camY = cameraY; cache.camZ = cameraZ;
        }

        if (!hit) {
            rebuildSortedRuns(cache, drawn, pageCount, tripwire, camSecX, camSecY, camSecZ,
                    noFogMaxDist, selectedQuads, ibQuads, selCount);
        } else if (!instHit) {
            updateSortedRunsFades(cache, sortedRecs, drawn, camSecChanged, camSecX, camSecY, camSecZ);
        }

        int runDraws = device.visBuffer.drawSortedRuns(pass, pulled, frameScratch, frameCounter,
                cache.pageSrvs, cache.pageCount, cache.instSrv, cache.sortedIb, cache.coplanarInstBuffer,
                cache.runOps, cache.runCount, tripwire, atlasSrv, atlasSampler, lightmapSrv, lightmapSampler);
        if (runDraws > 0) {
            markSortedSteady(cache, layerChangeSeq, srcCount, camSecX, camSecY, camSecZ,
                    fogEnv, fogCyl, noFogMaxDist, nonCoplanarQuads > 0, layerFading, anyFogCulled);
            dev.dx11mod.FrameStats.pulledBatches++;
            dev.dx11mod.FrameStats.sortedDraws += runDraws;
            return true;
        }
        return false;
    }

    private void rebuildSortedRuns(SortedLayerCache cache, int drawn, int pageCount, boolean tripwire,
                                   int camSecX, int camSecY, int camSecZ, float noFogMaxDist,
                                   int selectedQuads, int ibQuads, int selCount) {
        if (cache.ids.length < drawn) {
            int cap = Math.max(drawn, cache.ids.length * 2);
            cache.ids = new int[cap];
            cache.versions = new int[cap];
            cache.fades = new int[cap];
            cache.fadeDstSlot = new int[cap];
            cache.steadyRecs = new SectionRecord[cap];
        }
        System.arraycopy(sortedRecs, 0, cache.steadyRecs, 0, drawn);
        int neededCopBytes = drawn * INSTANCE_BYTES;
        if (selectedQuads > 0 && cache.coplanarScratchBytes < neededCopBytes) {
            nmemFree(cache.coplanarScratch);
            cache.coplanarScratchBytes = Math.max(neededCopBytes, cache.coplanarScratchBytes * 2);
            cache.coplanarScratch = nmemAlloc(cache.coplanarScratchBytes);
        }
        if (ibQuads > 0 && cache.instScratchBytes < neededCopBytes) {
            nmemFree(cache.instScratch);
            cache.instScratchBytes = Math.max(neededCopBytes, cache.instScratchBytes * 2);
            cache.instScratch = nmemAlloc(cache.instScratchBytes);
        }
        Arrays.fill(sortedStretchEnd, 0, drawn, 0);
        for (int j = 0; j < selCount; j++) {
            int s = copSelectedIndices[j];
            sortedStretchEnd[copStretchStart[s]] = copStretchEnd[s] | (copStretchSamePlane[s] ? Integer.MIN_VALUE : 0);
        }

        boolean allowNoFog = !tripwire && pageCount == 1 && noFogMaxDist > 0.0f;
        double noFogMaxDistSq = allowNoFog ? (double) noFogMaxDist * (double) noFogMaxDist : -1.0;

        int copCount = 0;
        int nonCopCount = 0;
        int outIdx = 0;
        int opCount = 0;
        int openIbGroup = -1;
        int openIbStart = 0;
        boolean openIbNoFog = false;
        double minDistSq = Double.MAX_VALUE;
        long copDst = cache.coplanarScratch;
        long instDst = cache.instScratch;
        int[] quadsArr = sortedQuadsScratch;
        int[][] ordersArr = sortedOrdersScratch;
        long[] planeKeys = sectionPlaneKey;
        int pkLen = planeKeys.length;
        double camX = cameraX, camY = cameraY, camZ = cameraZ;

        int d = 0;
        while (d < drawn) {
            int stretchTag = sortedStretchEnd[d];
            if (stretchTag != 0) {
                int gEnd = stretchTag & 0x7FFFFFFF;
                boolean samePlane = stretchTag < 0;
                int pGroup = sortedPageIdx[d] >>> 2;
                if (openIbGroup >= 0 && outIdx > openIbStart) {
                    int ibOpKind = (openIbGroup << 8) | 1 | (openIbNoFog ? 0x80 : 0);
                    opCount = appendRunOp(cache, opCount, ibOpKind, outIdx - openIbStart, openIbStart, 0);
                    openIbGroup = -1;
                }
                boolean stretchNoFog = allowNoFog;
                if (stretchNoFog) {
                    for (int k = d; k < gEnd; k++) {
                        SectionRecord rec = sortedRecs[k];
                        if (rec.frameFade != 0x3f800000) { stretchNoFog = false; break; }
                        double sdx = rec.originX + 8.0 - camX, sdy = rec.originY + 8.0 - camY, sdz = rec.originZ + 8.0 - camZ;
                        if (sdx * sdx + sdy * sdy + sdz * sdz > noFogMaxDistSq) { stretchNoFog = false; break; }
                    }
                }
                int copOpKind = (pGroup << 8) | (stretchNoFog ? 0x80 : 0);
                if (samePlane && (gEnd - d) >= 4 && selCount <= 8) {
                    Arrays.fill(coplanarClassCounts, 0, COP_CLASSES, 0);
                    Arrays.fill(coplanarClassMaxQuads, 0, COP_CLASSES, 0);
                    for (int k = d; k < gEnd; k++) {
                        SectionRecord rec = sortedRecs[k];
                        int q = (tripwire ? rec.tripwireIdxCount : rec.transIdxCount) / 6;
                        int c = copClassOf(q);
                        coplanarClassCounts[c]++;
                        if (q > coplanarClassMaxQuads[c]) coplanarClassMaxQuads[c] = q;
                    }
                    int runCursor = copCount;
                    for (int c = 0; c < COP_CLASSES; c++) {
                        coplanarClassCursor[c] = runCursor;
                        int cnt = coplanarClassCounts[c];
                        if (cnt > 0) {
                            opCount = appendRunOp(cache, opCount, copOpKind, coplanarClassMaxQuads[c] * 6, cnt, runCursor);
                            runCursor += cnt;
                        }
                    }
                    for (int k = d; k < gEnd; k++) {
                        SectionRecord rec = sortedRecs[k];
                        int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
                        int arenaStart = tripwire ? rec.tripwireArenaStart : rec.transArenaStart;
                        int q = (tripwire ? rec.tripwireIdxCount : rec.transIdxCount) / 6;
                        int pIdx = sortedPageIdx[k];
                        cache.ids[k] = id;
                        cache.versions[k] = rec.buildId;
                        cache.fades[k] = rec.frameFade;
                        int slot = coplanarClassCursor[copClassOf(q)]++;
                        cache.fadeDstSlot[k] = slot;
                        long dst = copDst + (long) slot * INSTANCE_BYTES;
                        memPutInt(dst, packRelSec(rec.secX - camSecX, rec.secY - camSecY, rec.secZ - camSecZ));
                        memPutInt(dst + 4, rec.frameFade);
                        memPutInt(dst + 8, arenaStart);
                        memPutInt(dst + 12, ((pIdx & 3) << 30) | (q << 2));
                    }
                    copCount = runCursor;
                } else {
                    int runStartInst = copCount;
                    int runMaxQuads = 0;
                    for (int k = d; k < gEnd; k++) {
                        SectionRecord rec = sortedRecs[k];
                        int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
                        int arenaStart = tripwire ? rec.tripwireArenaStart : rec.transArenaStart;
                        int q = (tripwire ? rec.tripwireIdxCount : rec.transIdxCount) / 6;
                        int pIdx = sortedPageIdx[k];
                        cache.ids[k] = id;
                        cache.versions[k] = rec.buildId;
                        cache.fades[k] = rec.frameFade;
                        cache.fadeDstSlot[k] = copCount;
                        long dst = copDst + (long) copCount * INSTANCE_BYTES;
                        memPutInt(dst, packRelSec(rec.secX - camSecX, rec.secY - camSecY, rec.secZ - camSecZ));
                        memPutInt(dst + 4, rec.frameFade);
                        memPutInt(dst + 8, arenaStart);
                        memPutInt(dst + 12, ((pIdx & 3) << 30) | (q << 2));
                        if (q > runMaxQuads) runMaxQuads = q;
                        copCount++;
                    }
                    opCount = appendRunOp(cache, opCount, copOpKind, runMaxQuads * 6, gEnd - d, runStartInst);
                }
                d = gEnd;
            } else {
                int pIdx = sortedPageIdx[d];
                int pGroup = pIdx >>> 2;
                int localPage = pIdx & 3;
                if (openIbGroup != pGroup) {
                    if (openIbGroup >= 0 && outIdx > openIbStart) {
                        int ibOpKind = (openIbGroup << 8) | 1 | (openIbNoFog ? 0x80 : 0);
                        opCount = appendRunOp(cache, opCount, ibOpKind, outIdx - openIbStart, openIbStart, 0);
                    }
                    openIbGroup = pGroup;
                    openIbStart = outIdx;
                    openIbNoFog = allowNoFog;
                }
                SectionRecord rec = sortedRecs[d];
                int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
                int arenaStart = tripwire ? rec.tripwireArenaStart : rec.transArenaStart;
                int q = (tripwire ? rec.tripwireIdxCount : rec.transIdxCount) / 6;
                boolean isCoplanarFold = id < pkLen && q <= VisBuffer.CLUSTER_QUADS && planeKeys[id] != 0L;

                if (!isCoplanarFold || openIbNoFog) {
                    double sdx = rec.originX + 8.0 - camX;
                    double sdy = rec.originY + 8.0 - camY;
                    double sdz = rec.originZ + 8.0 - camZ;
                    double sd2 = sdx * sdx + sdy * sdy + sdz * sdz;
                    if (!isCoplanarFold && sd2 < minDistSq) minDistSq = sd2;
                    if (openIbNoFog && (rec.frameFade != 0x3f800000 || sd2 > noFogMaxDistSq)) openIbNoFog = false;
                }

                cache.ids[d] = id;
                cache.versions[d] = rec.buildId;
                cache.fades[d] = rec.frameFade;

                int instSlot = nonCopCount++;
                cache.fadeDstSlot[d] = instSlot | Integer.MIN_VALUE;
                long dst = instDst + (long) instSlot * INSTANCE_BYTES;
                memPutInt(dst, packRelSec(rec.secX - camSecX, rec.secY - camSecY, rec.secZ - camSecZ));
                memPutInt(dst + 4, rec.frameFade);
                memPutInt(dst + 8, arenaStart);
                memPutInt(dst + 12, localPage);

                quadsArr[instSlot] = q;
                ordersArr[instSlot] = isCoplanarFold ? null : sortedQuadsFor(rec, tripwire, id, q);
                outIdx += q * 6;
                d++;
            }
        }
        if (openIbGroup >= 0 && outIdx > openIbStart) {
            int ibOpKind = (openIbGroup << 8) | 1 | (openIbNoFog ? 0x80 : 0);
            opCount = appendRunOp(cache, opCount, ibOpKind, outIdx - openIbStart, openIbStart, 0);
        }

        long c0 = FFI.callCount;
        boolean ibMapped = false;
        try {
            if (outIdx > 0) {
                ensureSortedBuffers(cache, outIdx, Math.max(1, nonCopCount));
                check(mapDiscard(cache.sortedIb), "Map(sorted hybrid IB)");
                ibMapped = true;
                streamSortedIb(memGetAddress(mapScratch), nonCopCount, quadsArr, ordersArr);
                unmapBuffer(cache.sortedIb);
                ibMapped = false;
            }
            if (copCount > 0) {
                ensureCoplanarInstBuffer(cache, copCount);
                check(mapDiscard(cache.coplanarInstBuffer), "Map(coplanar insts)");
                memCopy(copDst, memGetAddress(mapScratch), (long) copCount * INSTANCE_BYTES);
                unmapBuffer(cache.coplanarInstBuffer);
            }
            if (nonCopCount > 0) {
                check(mapDiscard(cache.instBuffer), "Map(sorted hybrid insts)");
                memCopy(instDst, memGetAddress(mapScratch), (long) nonCopCount * INSTANCE_BYTES);
                unmapBuffer(cache.instBuffer);
            }
        } finally {
            if (ibMapped) unmapBuffer(cache.sortedIb);
            if (nonCopCount > 0) Arrays.fill(ordersArr, 0, nonCopCount, null);
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }
        if (cache.pages.length < pageCount) {
            cache.pages = new Page[pageCount];
            cache.pageSrvs = new long[pageCount];
        }
        for (int p = 0; p < pageCount; p++) {
            cache.pages[p] = sortedFramePages[p];
            cache.pageSrvs[p] = sortedFramePages[p].srv;
        }
        cache.pageCount = pageCount;
        cache.pageGrowSeq = pageGrowSeq;
        cache.runsMode = true;
        cache.runCount = opCount;
        cache.count = drawn;
        cache.copCount = copCount;
        cache.nonCopCount = nonCopCount;
        cache.totalIndices = outIdx;
        cache.minDistSq = minDistSq == Double.MAX_VALUE ? 1e12 : minDistSq;
        cache.camX = camX; cache.camY = camY; cache.camZ = camZ;
        cache.instCamSecX = camSecX; cache.instCamSecY = camSecY; cache.instCamSecZ = camSecZ;
    }

    private void updateSortedRunsFades(SortedLayerCache cache, SectionRecord[] recs, int drawn, boolean camSecChanged,
                                       int camSecX, int camSecY, int camSecZ) {
        boolean copDirty = false, nonCopDirty = false;
        boolean clearNoFog = camSecChanged;
        long copDst = cache.coplanarScratch;
        long instDst = cache.instScratch;
        for (int d = 0; d < drawn; d++) {
            SectionRecord rec = recs[d];
            int fade = rec.frameFade;
            if (fade != 0x3f800000) clearNoFog = true;
            boolean fadeDiff = cache.fades[d] != fade;
            if (camSecChanged || fadeDiff) {
                if (fadeDiff) cache.fades[d] = fade;
                int packedSlot = cache.fadeDstSlot[d];
                if (packedSlot >= 0) {
                    long dst = copDst + (long) packedSlot * INSTANCE_BYTES;
                    if (camSecChanged) memPutInt(dst, packRelSec(rec.secX - camSecX, rec.secY - camSecY, rec.secZ - camSecZ));
                    if (fadeDiff) memPutInt(dst + 4L, fade);
                    copDirty = true;
                } else {
                    long dst = instDst + (long) (packedSlot & 0x7FFFFFFF) * INSTANCE_BYTES;
                    if (camSecChanged) memPutInt(dst, packRelSec(rec.secX - camSecX, rec.secY - camSecY, rec.secZ - camSecZ));
                    if (fadeDiff) memPutInt(dst + 4L, fade);
                    nonCopDirty = true;
                }
            }
        }
        if (clearNoFog) {
            int[] ops = cache.runOps;
            for (int r = 0, rc = cache.runCount; r < rc; r++) {
                ops[r << 2] &= ~0x80;
            }
        }
        cache.instCamSecX = camSecX; cache.instCamSecY = camSecY; cache.instCamSecZ = camSecZ;
        if (!copDirty && !nonCopDirty) return;
        long c0 = FFI.callCount;
        try {
            if (copDirty && cache.copCount > 0) {
                check(mapDiscard(cache.coplanarInstBuffer), "Map(coplanar insts fade)");
                memCopy(copDst, memGetAddress(mapScratch), (long) cache.copCount * INSTANCE_BYTES);
                unmapBuffer(cache.coplanarInstBuffer);
            }
            if (nonCopDirty && cache.nonCopCount > 0) {
                check(mapDiscard(cache.instBuffer), "Map(sorted hybrid insts fade)");
                memCopy(instDst, memGetAddress(mapScratch), (long) cache.nonCopCount * INSTANCE_BYTES);
                unmapBuffer(cache.instBuffer);
            }
        } finally {
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }
    }

    private boolean drawSortedSinglePage(D3D11RenderPass pass, D3D11Pipeline pulled, SortedLayerCache cache,
                                         Page singlePage, int drawn, int srcCount, boolean tripwire,
                                         long layerChangeSeq, boolean layerFading, boolean anyFogCulled,
                                         int camSecX, int camSecY, int camSecZ,
                                         float fogEnv, float fogCyl, float noFogMaxDist,
                                         int totalQuads, int nonCoplanarQuads,
                                         long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler) {
        double dx = cameraX - cache.camX, dy = cameraY - cache.camY, dz = cameraZ - cache.camZ;
        double camMoveSq = dx * dx + dy * dy + dz * dz;
        double ibMoveThreshSq = Math.max(4.0, cache.minDistSq * 0.005);
        boolean camSecChanged = cache.instCamSecX != camSecX || cache.instCamSecY != camSecY || cache.instCamSecZ != camSecZ;

        boolean sameMeta = !cache.runsMode && cache.pageGrowSeq == pageGrowSeq && cache.pageCount == 1
                && cache.pages[0] == singlePage && cache.count == drawn;
        boolean instHit = sameMeta && !camSecChanged;
        if (sameMeta) {
            for (int d = 0; d < drawn; d++) {
                SectionRecord rec = sortedRecs[d];
                int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
                if (cache.ids[d] != id || cache.versions[d] != rec.buildId) {
                    sameMeta = false;
                    instHit = false;
                    break;
                }
                if (cache.fades[d] != rec.frameFade) {
                    instHit = false;
                }
            }
        }
        boolean ibHit = sameMeta && (nonCoplanarQuads == 0 || camMoveSq <= ibMoveThreshSq
                || !anySectionNeedsResort(sortedRecs, drawn, tripwire));
        if (ibHit && nonCoplanarQuads > 0 && camMoveSq > ibMoveThreshSq) {
            cache.camX = cameraX; cache.camY = cameraY; cache.camZ = cameraZ;
        }

        if (!ibHit) {
            rebuildSortedSinglePage(cache, singlePage, drawn, tripwire, camSecX, camSecY, camSecZ, noFogMaxDist, totalQuads);
        } else if (!instHit) {
            updateSortedSinglePageFades(cache, drawn, camSecChanged, camSecX, camSecY, camSecZ);
        }

        if (device.visBuffer.drawSorted(pass, pulled, frameScratch, frameCounter, singlePage.srv,
                cache.instSrv, cache.sortedIb, cache.totalIndices, tripwire, cache.singleNoFog,
                atlasSrv, atlasSampler, lightmapSrv, lightmapSampler)) {
            markSortedSteady(cache, layerChangeSeq, srcCount, camSecX, camSecY, camSecZ,
                    fogEnv, fogCyl, noFogMaxDist, nonCoplanarQuads > 0, layerFading, anyFogCulled);
            dev.dx11mod.FrameStats.pulledBatches++;
            dev.dx11mod.FrameStats.sortedDraws++;
            return true;
        }
        return false;
    }

    private void rebuildSortedSinglePage(SortedLayerCache cache, Page singlePage, int drawn, boolean tripwire,
                                         int camSecX, int camSecY, int camSecZ, float noFogMaxDist, int totalQuads) {
        if (cache.ids.length < drawn) {
            int cap = Math.max(drawn, cache.ids.length * 2);
            cache.ids = new int[cap];
            cache.versions = new int[cap];
            cache.fades = new int[cap];
            cache.fadeDstSlot = new int[cap];
        }
        int neededInstBytes = drawn * INSTANCE_BYTES;
        if (cache.instScratchBytes < neededInstBytes) {
            nmemFree(cache.instScratch);
            cache.instScratchBytes = Math.max(neededInstBytes, cache.instScratchBytes * 2);
            cache.instScratch = nmemAlloc(cache.instScratchBytes);
        }
        int neededIndices = totalQuads * 6;
        double minDistSq = Double.MAX_VALUE;
        boolean singleNoFog = !tripwire && noFogMaxDist > 0.0f;
        double noFogMaxDistSq = singleNoFog ? (double) noFogMaxDist * (double) noFogMaxDist : -1.0;
        long instDst = cache.instScratch;
        int[] quadsArr = sortedQuadsScratch;
        int[][] ordersArr = sortedOrdersScratch;
        long[] planeKeys = sectionPlaneKey;
        int pkLen = planeKeys.length;
        double camX = cameraX, camY = cameraY, camZ = cameraZ;

        for (int d = 0; d < drawn; d++) {
            SectionRecord rec = sortedRecs[d];
            int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
            int arenaStart = tripwire ? rec.tripwireArenaStart : rec.transArenaStart;
            int quads = (tripwire ? rec.tripwireIdxCount : rec.transIdxCount) / 6;
            quadsArr[d] = quads;

            boolean coplanar = id < pkLen && planeKeys[id] != 0L;
            if (!coplanar || singleNoFog) {
                double sdx = rec.originX + 8.0 - camX;
                double sdy = rec.originY + 8.0 - camY;
                double sdz = rec.originZ + 8.0 - camZ;
                double sd2 = sdx * sdx + sdy * sdy + sdz * sdz;
                if (!coplanar && sd2 < minDistSq) minDistSq = sd2;
                if (singleNoFog && (rec.frameFade != 0x3f800000 || sd2 > noFogMaxDistSq)) singleNoFog = false;
            }
            ordersArr[d] = coplanar ? null : sortedQuadsFor(rec, tripwire, id, quads);

            cache.ids[d] = id;
            cache.versions[d] = rec.buildId;
            cache.fades[d] = rec.frameFade;

            long dst = instDst + (long) d * INSTANCE_BYTES;
            memPutInt(dst, packRelSec(rec.secX - camSecX, rec.secY - camSecY, rec.secZ - camSecZ));
            memPutInt(dst + 4, rec.frameFade);
            memPutInt(dst + 8, arenaStart);
            memPutInt(dst + 12, 0);
        }

        long c0 = FFI.callCount;
        boolean ibMapped = false;
        try {
            ensureSortedBuffers(cache, neededIndices, drawn);
            check(mapDiscard(cache.sortedIb), "Map(sorted IB)");
            ibMapped = true;
            streamSortedIb(memGetAddress(mapScratch), drawn, quadsArr, ordersArr);
            unmapBuffer(cache.sortedIb);
            ibMapped = false;

            check(mapDiscard(cache.instBuffer), "Map(sorted insts)");
            memCopy(instDst, memGetAddress(mapScratch), neededInstBytes);
            unmapBuffer(cache.instBuffer);
        } finally {
            if (ibMapped) unmapBuffer(cache.sortedIb);
            Arrays.fill(ordersArr, 0, drawn, null);
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }
        cache.pages[0] = singlePage;
        cache.pageSrvs[0] = singlePage.srv;
        cache.pageCount = 1;
        cache.pageGrowSeq = pageGrowSeq;
        cache.runsMode = false;
        cache.singleNoFog = singleNoFog;
        cache.count = drawn;
        cache.totalIndices = neededIndices;
        cache.minDistSq = minDistSq == Double.MAX_VALUE ? 1e12 : minDistSq;
        cache.camX = camX; cache.camY = camY; cache.camZ = camZ;
        cache.instCamSecX = camSecX; cache.instCamSecY = camSecY; cache.instCamSecZ = camSecZ;
    }

    private void updateSortedSinglePageFades(SortedLayerCache cache, int drawn, boolean camSecChanged,
                                             int camSecX, int camSecY, int camSecZ) {
        long instDst = cache.instScratch;
        boolean clearNoFog = camSecChanged;
        for (int d = 0; d < drawn; d++) {
            SectionRecord rec = sortedRecs[d];
            int fade = rec.frameFade;
            if (fade != 0x3f800000) clearNoFog = true;
            boolean fadeDiff = cache.fades[d] != fade;
            if (camSecChanged || fadeDiff) {
                long dst = instDst + (long) d * INSTANCE_BYTES;
                if (camSecChanged) memPutInt(dst, packRelSec(rec.secX - camSecX, rec.secY - camSecY, rec.secZ - camSecZ));
                if (fadeDiff) {
                    cache.fades[d] = fade;
                    memPutInt(dst + 4L, fade);
                }
            }
        }
        if (clearNoFog) cache.singleNoFog = false;
        cache.instCamSecX = camSecX; cache.instCamSecY = camSecY; cache.instCamSecZ = camSecZ;
        long c0 = FFI.callCount;
        try {
            check(mapDiscard(cache.instBuffer), "Map(sorted insts fade)");
            memCopy(instDst, memGetAddress(mapScratch), (long) drawn * INSTANCE_BYTES);
            unmapBuffer(cache.instBuffer);
        } finally {
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }
    }

    private static void streamSortedIb(long ibPtr, int count, int[] quadsArr, int[][] ordersArr) {
        for (int d = 0; d < count; d++) {
            int quads = quadsArr[d];
            int[] sq = ordersArr[d];
            long slotBase = ((long) d << 17) & 0xFFFFFFFFL;
            if (sq == null) {
                long v = slotBase;
                for (long endV = v + ((long) quads << 2); v < endV; v += 4L, ibPtr += 24L) {
                    memPutLong(ibPtr, v | ((v + 1L) << 32));
                    memPutLong(ibPtr + 8L, (v + 2L) | ((v + 2L) << 32));
                    memPutLong(ibPtr + 16L, (v + 3L) | (v << 32));
                }
            } else {
                for (int i = 0; i < quads; i++) {
                    long v = slotBase | ((long) sq[i] << 2);
                    memPutLong(ibPtr, v | ((v + 1L) << 32));
                    memPutLong(ibPtr + 8L, (v + 2L) | ((v + 2L) << 32));
                    memPutLong(ibPtr + 16L, (v + 3L) | (v << 32));
                    ibPtr += 24L;
                }
            }
        }
    }

    private void drawSortedImmediate(D3D11RenderPass pass, D3D11Pipeline pulled, SortedLayerCache cache,
                                     int drawn, boolean tripwire) {
        cache.steadyValid = false;
        opaqueCacheValid = false;
        long c0 = FFI.callCount;
        try {
            long mapped = mapInstances(drawn);
            if (mapped == NULL) return;
            for (int d = 0; d < drawn; d++) {
                SectionRecord rec = sortedRecs[d];
                D3D11Buffer vb = tripwire ? rec.tripwireVb : rec.transVb;
                long dst = mapped + (long) d * INSTANCE_BYTES;
                memPutInt(dst, vb.sectionId);
                memPutInt(dst + 4, rec.frameFade);
                memPutInt(dst + 8, vb.arenaStart);
                memPutInt(dst + 12, vb.arenaCapacity);
            }
            unmapBuffer(instanceBuffer);
            ensureQuadIndices();
            long table = sectionTable();
            GpuBufferSlice frame = writeFrame();
            D3D11CommandEncoder encoder = pass.encoder();
            try {
                D3D11Buffer firstVb = tripwire ? sortedRecs[0].tripwireVb : sortedRecs[0].transVb;
                if (!encoder.beginPulled(pass, pulled, frame, table, firstVb.page.srv, instanceBuffer)) return;
                dev.dx11mod.FrameStats.pulledBatches++;
                dev.dx11mod.FrameStats.sortedDraws += drawn;
                for (int d = 0; d < drawn; d++) {
                    SectionRecord rec = sortedRecs[d];
                    D3D11Buffer vb = tripwire ? rec.tripwireVb : rec.transVb;
                    encoder.setPulledVertices(pulled, vb.page.srv);
                    D3D11Buffer ib = tripwire ? rec.tripwireIb : rec.transIb;
                    int idxCount = tripwire ? rec.tripwireIdxCount : rec.transIdxCount;
                    int idxFmt = tripwire ? rec.tripwireIdxFmt : rec.transIdxFmt;
                    if (ib != null) {
                        encoder.drawPulledSection(ib.resource, idxFmt, idxCount, d);
                    } else {
                        encoder.drawPulledSection(quadIndices, DXGI_FORMAT_R32_UINT, idxCount, d);
                    }
                }
            } finally {
                encoder.endRegion(pass);
            }
        } finally {
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }
    }

    private static final int[] SINGLE_QUAD_ORDER = {0};
    private final int[] radixHist = new int[256];
    private int[] radixKeys = new int[1024];
    private int[] radixTmp = new int[1024];

    private boolean anySectionNeedsResort(SectionRecord[] recs, int count, boolean tripwire) {
        double camX = cameraX, camY = cameraY, camZ = cameraZ;
        for (int d = 0; d < count; d++) {
            SectionRecord rec = recs[d];
            int id = tripwire ? rec.tripwireSectionId : rec.transSectionId;
            if (id < sectionPlaneKey.length && sectionPlaneKey[id] != 0L) continue;
            int quads = (tripwire ? rec.tripwireIdxCount : rec.transIdxCount) / 6;
            if (quads <= 1) continue;
            int[] cached = tripwire ? rec.tripwireSortedQuads : rec.transSortedQuads;
            int ver = tripwire ? rec.tripwireSortVer : rec.transSortVer;
            if (cached == null || cached.length < quads || ver != rec.buildId) return true;
            double sx = tripwire ? rec.tripwireSortX : rec.transSortX;
            double sy = tripwire ? rec.tripwireSortY : rec.transSortY;
            double sz = tripwire ? rec.tripwireSortZ : rec.transSortZ;
            double dx = camX - sx, dy = camY - sy, dz = camZ - sz;
            double sdx = rec.originX + 8.0 - camX, sdy = rec.originY + 8.0 - camY, sdz = rec.originZ + 8.0 - camZ;
            double maxMoveSq = Math.max(4.0, (sdx * sdx + sdy * sdy + sdz * sdz) * 0.005);
            if (dx * dx + dy * dy + dz * dz > maxMoveSq) return true;
        }
        return false;
    }

    private int[] sortedQuadsFor(SectionRecord rec, boolean tripwire, int sectionId, int quads) {
        if (quads <= 1) return SINGLE_QUAD_ORDER;
        int[] cached = tripwire ? rec.tripwireSortedQuads : rec.transSortedQuads;
        int ver = tripwire ? rec.tripwireSortVer : rec.transSortVer;
        double sx = tripwire ? rec.tripwireSortX : rec.transSortX;
        double sy = tripwire ? rec.tripwireSortY : rec.transSortY;
        double sz = tripwire ? rec.tripwireSortZ : rec.transSortZ;
        double dx = cameraX - sx, dy = cameraY - sy, dz = cameraZ - sz;
        double sdx = rec.originX + 8.0 - cameraX, sdy = rec.originY + 8.0 - cameraY, sdz = rec.originZ + 8.0 - cameraZ;
        double maxMoveSq = Math.max(4.0, (sdx * sdx + sdy * sdy + sdz * sdz) * 0.005);
        if (cached != null && cached.length >= quads && ver == rec.buildId && (dx * dx + dy * dy + dz * dz) <= maxMoveSq) {
            return cached;
        }
        float[] centroids = sectionCentroids[sectionId];
        float relCamX = (float) (cameraX - rec.originX);
        float relCamY = (float) (cameraY - rec.originY);
        float relCamZ = (float) (cameraZ - rec.originZ);
        if (cached == null || cached.length < quads) cached = new int[quads];
        if (quads == 2) {
            float dx0 = centroids[0] - relCamX, dy0 = centroids[1] - relCamY, dz0 = centroids[2] - relCamZ;
            float dx1 = centroids[3] - relCamX, dy1 = centroids[4] - relCamY, dz1 = centroids[5] - relCamZ;
            if (dx0 * dx0 + dy0 * dy0 + dz0 * dz0 >= dx1 * dx1 + dy1 * dy1 + dz1 * dz1) {
                cached[0] = 0; cached[1] = 1;
            } else {
                cached[0] = 1; cached[1] = 0;
            }
        } else if (quads <= 32) {
            int[] keys = radixKeys;
            for (int q = 0; q < quads; q++) {
                int o = q * 3;
                float qx = centroids[o] - relCamX;
                float qy = centroids[o + 1] - relCamY;
                float qz = centroids[o + 2] - relCamZ;
                int key = ~Float.floatToRawIntBits(qx * qx + qy * qy + qz * qz);
                int j = q;
                while (j > 0 && keys[j - 1] > key) {
                    keys[j] = keys[j - 1];
                    cached[j] = cached[j - 1];
                    j--;
                }
                keys[j] = key;
                cached[j] = q;
            }
        } else {
            if (radixKeys.length < quads) {
                int cap = Math.max(quads, radixKeys.length * 2);
                radixKeys = new int[cap];
                radixTmp = new int[cap];
            }
            int[] hist = radixHist;
            int[] keys = radixKeys;
            int[] tmp = radixTmp;
            Arrays.fill(hist, 0);
            for (int q = 0; q < quads; q++) {
                int o = q * 3;
                float qx = centroids[o] - relCamX;
                float qy = centroids[o + 1] - relCamY;
                float qz = centroids[o + 2] - relCamZ;
                float distSq = qx * qx + qy * qy + qz * qz;
                int key = (~Float.floatToRawIntBits(distSq) >>> 16) & 0xFFFF;
                keys[q] = key;
                hist[key & 0xFF]++;
            }
            int sum = 0;
            for (int i = 0; i < 256; i++) {
                int c = hist[i];
                hist[i] = sum;
                sum += c;
            }
            for (int q = 0; q < quads; q++) {
                tmp[hist[keys[q] & 0xFF]++] = q;
            }
            Arrays.fill(hist, 0);
            for (int q = 0; q < quads; q++) {
                hist[keys[q] >>> 8]++;
            }
            sum = 0;
            for (int i = 0; i < 256; i++) {
                int c = hist[i];
                hist[i] = sum;
                sum += c;
            }
            for (int i = 0; i < quads; i++) {
                int q = tmp[i];
                cached[hist[keys[q] >>> 8]++] = q;
            }
        }
        if (tripwire) {
            rec.tripwireSortedQuads = cached;
            rec.tripwireSortVer = rec.buildId;
            rec.tripwireSortX = cameraX; rec.tripwireSortY = cameraY; rec.tripwireSortZ = cameraZ;
        } else {
            rec.transSortedQuads = cached;
            rec.transSortVer = rec.buildId;
            rec.transSortX = cameraX; rec.transSortY = cameraY; rec.transSortZ = cameraZ;
        }
        return cached;
    }

    private static int appendRunOp(SortedLayerCache cache, int opCount, int kind, int a, int b, int c) {
        int needed = (opCount + 1) << 2;
        if (cache.runOps.length < needed) {
            cache.runOps = Arrays.copyOf(cache.runOps, Math.max(needed, cache.runOps.length * 2));
        }
        int o = opCount << 2;
        cache.runOps[o] = kind;
        cache.runOps[o + 1] = a;
        cache.runOps[o + 2] = b;
        cache.runOps[o + 3] = c;
        return opCount + 1;
    }

    private void ensureCoplanarInstBuffer(SortedLayerCache cache, int insts) {
        if (cache.coplanarInstCapacity >= insts) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer p = stack.callocPointer(1);
            long oldBuf = cache.coplanarInstBuffer;
            cache.coplanarInstBuffer = NULL;
            cache.coplanarInstCapacity = 0;
            D3D11.release(oldBuf);
            int cap = Math.max(256, Integer.highestOneBit(Math.max(1, insts - 1)) << 1);
            ByteBuffer desc = stack.calloc(4, 24);
            desc.putInt(0, cap * INSTANCE_BYTES).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, D3D11_BIND_VERTEX_BUFFER)
                    .putInt(12, D3D11_CPU_ACCESS_WRITE);
            check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(coplanar insts)");
            cache.coplanarInstBuffer = p.get(0);
            cache.coplanarInstCapacity = cap;
        }
    }

    private void ensureSortedBuffers(SortedLayerCache cache, int indices, int insts) {
        if (cache.ibCapacity >= indices && cache.instCapacity >= insts) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer p = stack.callocPointer(1);
            if (cache.ibCapacity < indices) {
                long oldIb = cache.sortedIb;
                cache.sortedIb = NULL;
                cache.ibCapacity = 0;
                D3D11.release(oldIb);
                int cap = Math.max(4096, Integer.highestOneBit(Math.max(1, indices - 1)) << 1);
                ByteBuffer desc = stack.calloc(4, 24);
                desc.putInt(0, cap * 4).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, D3D11_BIND_INDEX_BUFFER).putInt(12, D3D11_CPU_ACCESS_WRITE);
                check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(sorted IB)");
                cache.sortedIb = p.get(0);
                cache.ibCapacity = cap;
            }
            if (cache.instCapacity < insts) {
                long oldSrv = cache.instSrv, oldBuf = cache.instBuffer;
                cache.instSrv = cache.instBuffer = NULL;
                cache.instCapacity = 0;
                D3D11.release(oldSrv);
                D3D11.release(oldBuf);
                int cap = Math.max(256, Integer.highestOneBit(Math.max(1, insts - 1)) << 1);
                ByteBuffer desc = stack.calloc(4, 24);
                desc.putInt(0, cap * INSTANCE_BYTES).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, D3D11_BIND_SHADER_RESOURCE)
                        .putInt(12, D3D11_CPU_ACCESS_WRITE).putInt(16, D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS);
                check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(sorted insts)");
                cache.instBuffer = p.get(0);
                cache.instSrv = createRawView(stack, cache.instBuffer, (long) cap * INSTANCE_BYTES);
                cache.instCapacity = cap;
            }
        }
    }

    private void resetFramePages() {
        for (Page page : framePages) page.frameSlot = -1;
        framePages.clear();
    }

    static boolean pageHasBuckets(int[] bucketCounts, int page) {
        return rangeHasBuckets(bucketCounts, page * CLASSES, CLASSES);
    }

    static boolean rangeHasBuckets(int[] bucketCounts, int base, int count) {
        for (int c = 0; c < count; c++) {
            if (bucketCounts[base + c] != 0) return true;
        }
        return false;
    }

    static int classOf(int quads) {
        return quads <= CLASS_LUT_MAX ? (CLASS_LUT[Math.max(0, quads)] & 0xFF) : computeClassOf(quads);
    }

    private static int computeClassOf(int quads) {
        if (quads <= 4) return 0;
        int k = 31 - Integer.numberOfLeadingZeros(quads - 1);
        int index = (k - 2) * CLASS_STEPS + 1;
        int last = Math.min((k - 1) * CLASS_STEPS, CLASSES - 1);
        while (index < last && CLASS_QUADS[index] < quads) index++;
        return Math.min(index, CLASSES - 1);
    }

    long instanceBuffer() {
        return instanceBuffer;
    }

    private long cachedCtx, fnMap, fnUnmap;

    private long ensureVtable() {
        long ctx = device.context();
        if (cachedCtx != ctx) {
            cachedCtx = ctx;
            fnMap = FFI.vtbl(ctx, ID3D11DeviceContext_Map);
            fnUnmap = FFI.vtbl(ctx, ID3D11DeviceContext_Unmap);
        }
        return ctx;
    }

    private int mapDiscard(long resource) {
        long ctx = ensureVtable();
        return FFI.callI(fnMap, ctx, resource, 0, D3D11_MAP_WRITE_DISCARD, 0, mapScratch);
    }

    private void unmapBuffer(long resource) {
        long ctx = ensureVtable();
        FFI.callV(fnUnmap, ctx, resource, 0);
    }

    private void swapShadowInstances() {
        long buffer = instanceBuffer;
        int capacity = instanceCapacity;
        instanceBuffer = shadowInstanceBuffer;
        instanceCapacity = shadowInstanceCapacity;
        shadowInstanceBuffer = buffer;
        shadowInstanceCapacity = capacity;
    }

    private long mapInstances(int count) {
        if (instanceCapacity < count) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long oldBuf = instanceBuffer;
                instanceBuffer = NULL;
                instanceCapacity = 0;
                D3D11.release(oldBuf);
                int capacity = Math.max(4096, Integer.highestOneBit(count - 1) << 1);
                ByteBuffer desc = stack.calloc(4, 24);
                desc.putInt(0, capacity * INSTANCE_BYTES).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, D3D11_BIND_VERTEX_BUFFER)
                        .putInt(12, D3D11_CPU_ACCESS_WRITE);
                PointerBuffer p = stack.callocPointer(1);
                check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(terrain instances)");
                instanceBuffer = p.get(0);
                instanceCapacity = capacity;
            }
        }
        int hr = mapDiscard(instanceBuffer);
        return hr < 0 ? NULL : memGetAddress(mapScratch);
    }

    long quadIndices() {
        ensureQuadIndices();
        return quadIndices;
    }

    static final int MAX_QUADS = 1 << 15;

    private void ensureQuadIndices() {
        if (quadIndices != NULL) return;
        int quads = CLASS_QUADS[CLASSES - 1];
        ByteBuffer indices = memAlloc(quads * 24 + UPLOAD_PADDING);
        long p = memAddress(indices);
        for (int q = 0; q < quads; q++) {
            int v = q * 4;
            long d = p + (long) q * 24;
            memPutInt(d, v);
            memPutInt(d + 4, v + 1);
            memPutInt(d + 8, v + 2);
            memPutInt(d + 12, v + 2);
            memPutInt(d + 16, v + 3);
            memPutInt(d + 20, v);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 24);
            desc.putInt(0, quads * 24).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, D3D11_BIND_INDEX_BUFFER);
            ByteBuffer data = stack.calloc(8, 24);
            data.putLong(0, p);
            PointerBuffer out = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), memAddress(data), memAddress(out)), "CreateBuffer(pulled quad indices)");
            quadIndices = out.get(0);
        } finally {
            memFree(indices);
        }
    }

    private GpuBufferSlice writeFrame() {
        if (frameBlock == null) {
            frameBlock = (D3D11Buffer) device.createBuffer(() -> "DX11Mod pulled terrain frame", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, 256);
        }
        frameBlock.write(0, frameScratch);
        return frameBlock.slice(0, FRAME_BYTES);
    }

    ByteBuffer frameHeader() {
        return frameScratch;
    }

    int pageCount() {
        List<Page> list = pages.get("opaque");
        if (list == null) list = pages.get("solid");
        return list != null ? list.size() : 0;
    }

    long pageSrv(int index) {
        List<Page> list = pages.get("opaque");
        if (list == null) list = pages.get("solid");
        if (list == null || index < 0 || index >= list.size()) return NULL;
        return list.get(index).srv;
    }

    int sectionCapacity() {
        return tableIds;
    }

    long createRawBuffer(MemoryStack stack, long bytes, int bind, String what) {
        return createRawBuffer(stack, bytes, bind, what, false);
    }

    long createRawBuffer(MemoryStack stack, long bytes, int bind, String what, boolean zeroed) {
        ByteBuffer desc = stack.calloc(4, 24);
        desc.putInt(0, (int) bytes).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, bind).putInt(12, 0).putInt(16, D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS);
        PointerBuffer p = stack.callocPointer(1);
        ByteBuffer zeros = zeroed ? memCalloc((int) bytes + UPLOAD_PADDING) : null;
        try {
            long initial = NULL;
            if (zeros != null) {
                ByteBuffer data = stack.calloc(8, 16);
                data.putLong(0, memAddress(zeros));
                initial = memAddress(data);
            }
            check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), initial, memAddress(p)), "CreateBuffer(" + what + ")");
            return p.get(0);
        } finally {
            if (zeros != null) memFree(zeros);
        }
    }

    long createRawView(MemoryStack stack, long buffer, long bytes) {
        ByteBuffer desc = stack.calloc(8, 40);
        desc.putInt(0, DXGI_FORMAT_R32_TYPELESS).putInt(4, D3D11_SRV_DIMENSION_BUFFEREX).putInt(8, 0)
                .putInt(12, (int) (bytes / 4)).putInt(16, D3D11_BUFFEREX_SRV_FLAG_RAW);
        PointerBuffer p = stack.callocPointer(1);
        check(FFI.com(device.device(), ID3D11Device_CreateShaderResourceView, "ipppp", buffer, memAddress(desc), memAddress(p)), "CreateShaderResourceView(raw)");
        return p.get(0);
    }

    private ByteBuffer scratch = memAlloc(0);

    private ByteBuffer scratch(int bytes) {
        if (scratch.capacity() < bytes + UPLOAD_PADDING) {
            ByteBuffer next = memAlloc(Math.max(bytes, 65536) + UPLOAD_PADDING);
            memFree(scratch);
            scratch = next;
        }
        return scratch;
    }

    private void uploadRaw(long buffer, long offset, long src, int length) {
        boolean stats = dev.dx11mod.FrameStats.isEnabled();
        long ringStart = stats ? System.nanoTime() : 0L;
        if (device.uploadRing.upload(buffer, offset, src, length)) {
            if (stats) {
                dev.dx11mod.FrameStats.meshUploads++;
                dev.dx11mod.FrameStats.meshUploadNanos += System.nanoTime() - ringStart;
            }
            return;
        }
        ByteBuffer copy = length + UPLOAD_PADDING <= scratch.capacity() && src == memAddress(scratch) ? scratch : null;
        long from = src;
        if (copy == null) {
            ByteBuffer padded = memAlloc(length + UPLOAD_PADDING);
            memCopy(src, memAddress(padded), length);
            from = memAddress(padded);
            copy = padded;
        }
        long start = stats ? System.nanoTime() : 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer box = stack.calloc(4, 24);
            box.putInt(0, (int) offset).putInt(4, 0).putInt(8, 0).putInt(12, (int) (offset + length)).putInt(16, 1).putInt(20, 1);
            FFI.com(device.context(), ID3D11DeviceContext_UpdateSubresource, "vppippii", buffer, 0, memAddress(box), from, 0, 0);
        } finally {
            if (copy != scratch) memFree(copy);
        }
        if (stats) {
            dev.dx11mod.FrameStats.meshUploads++;
            dev.dx11mod.FrameStats.meshUploadNanos += System.nanoTime() - start;
        }
    }

    void close() {
        device.uploadRing.flush();
        for (List<Page> list : pages.values()) {
            for (Page page : list) {
                page.disposed = true;
                D3D11.release(page.posSrv);
                D3D11.release(page.posBuffer);
                D3D11.release(page.srv);
                D3D11.release(page.buffer);
            }
        }
        pages.clear();
        for (Batch batch : batches) {
            D3D11.release(batch.view);
            D3D11.release(batch.buffer);
            batch.view = batch.buffer = NULL;
            batch.capacity = 0;
        }
        for (SortedLayerCache cache : sortedCaches) cache.close();
        D3D11.release(metaSrv);
        D3D11.release(metaBuffer);
        D3D11.release(tableSrv);
        D3D11.release(tableBuffer);
        D3D11.release(instanceBuffer);
        D3D11.release(shadowInstanceBuffer);
        D3D11.release(quadIndices);
        metaSrv = metaBuffer = tableSrv = tableBuffer = instanceBuffer = shadowInstanceBuffer = quadIndices = NULL;
        if (frameBlock != null) frameBlock.close();
        if (shadowFrameBlock != null) shadowFrameBlock.close();
        if (lodUploadScratch != NULL) {
            nmemFree(lodUploadScratch);
            lodUploadScratch = NULL;
            lodUploadScratchBytes = 0;
        }
        nmemFree(posScratch);
        nmemFree(mapScratch);
        memFree(sortScratch);
        memFree(frameScratch);
        memFree(scratch);
    }
}
