package dev.dx11mod.backend;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPass;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.d3d.D3D11;
import dev.dx11mod.d3d.FFI;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

final class RegionRenderer {
    static boolean ENABLED;
    static boolean ARENA;
    static boolean SORTED;
    static {
        reloadFlags();
    }

    static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.regions"));
        ARENA = !"false".equals(System.getProperty("dx11mod.arena"));
        SORTED = !"false".equals(System.getProperty("dx11mod.regionsSorted"));
    }

    static int slotOf(int sx, int sy, int sz) {
        return (sx & 7) | ((sy & 3) << 3) | ((sz & 7) << 5);
    }

    private static final int SLOTS = 256;
    static final int TABLE_BYTES = SLOTS * 16;
    private static final int FRAME_BYTES = 80;
    private static final int UPLOAD_PADDING = 256;
    private static final int REBUILDS_PER_FRAME = 24;
    private static final int EVICT_AFTER_FRAMES = 600;

    private final D3D11Device device;
    private final Map<RenderPipeline, Long2ObjectOpenHashMap<Region>> regionsByPipeline = new IdentityHashMap<>();
    private final ArrayList<Region> touched = new ArrayList<>();
    private int callId;
    private boolean failed;

    private @Nullable D3D11Buffer frameBlock;
    private final ByteBuffer frameScratch = memCalloc(FRAME_BYTES);
    private final GpuBufferSlice[] captured = new GpuBufferSlice[1];
    private final RenderPass.UniformUploader capture = (name, slice) -> {
        if ("ChunkSection".equals(name)) captured[0] = slice;
    };

    private long quadIndices;

    private long frame = 1;
    private int rebuildsThisFrame;

    RegionRenderer(D3D11Device device) {
        this.device = device;
    }

    static final class Region {
        final boolean arena;
        int top;
        final java.util.TreeMap<Integer, Integer> free = new java.util.TreeMap<>();
        int allocations;
        @Nullable Long2ObjectOpenHashMap<Region> home;
        long key;
        boolean disposed;

        Region(boolean arena) {
            this.arena = arena;
        }

        final D3D11Buffer[] buffers = new D3D11Buffer[SLOTS];
        final int[] versions = new int[SLOTS];
        final int[] vertices = new int[SLOTS];
        final int[] packedFirst = new int[SLOTS];
        long packed;
        long slots;
        int packedCapacity;
        int packedVertices;
        boolean dirty = true;
        int packVersion;

        final ByteBuffer tableCpu = memCalloc(TABLE_BYTES + UPLOAD_PADDING);
        long table;
        boolean tableDirty = true;

        int callId;
        final long[] visible = new long[SLOTS / 64];
        final D3D11Buffer[] drawBuffers = new D3D11Buffer[SLOTS];
        final GpuBufferSlice[] drawSections = new GpuBufferSlice[SLOTS];
        final int[] drawVertices = new int[SLOTS];

        final long[] runsVisible = new long[SLOTS / 64];
        int runsPackVersion = -1;
        int[] runFirst = new int[16];
        int[] runCount = new int[16];
        int runs;

        long lastDrawn;

        void setEntry(int slot, int ox, int oy, int oz, int visibilityBits) {
            long e = memAddress(tableCpu) + (long) slot * 16;
            if (memGetInt(e) == ox && memGetInt(e + 4) == oy && memGetInt(e + 8) == oz && memGetInt(e + 12) == visibilityBits) return;
            memPutInt(e, ox);
            memPutInt(e + 4, oy);
            memPutInt(e + 8, oz);
            memPutInt(e + 12, visibilityBits);
            tableDirty = true;
        }
    }

    <T> boolean tryDraw(D3D11RenderPass pass, Collection<RenderPass.Draw<T>> draws, T userData) {
        D3D11Pipeline pipeline = pass.pipeline;
        if (!ENABLED || failed || pipeline == null || !pipeline.isValid()
                || pipeline.program == null || !pipeline.program.compactTerrain() || pipeline.batchedChunkSections) {
            return false;
        }
        boolean sorted = false;
        for (RenderPass.Draw<T> draw : draws) {
            if (draw.uniformUploaderConsumer() == null) return false;
            if (draw.indexBuffer() != null || draw.firstIndex() != 0) sorted = true;
        }
        if (sorted && !(ARENA && SORTED)) return false;
        D3D11Pipeline regionPipeline = device.getOrCompileRegionPipeline(pipeline.info);
        if (!regionPipeline.isValid()) {
            failed = true;
            DX11Mod.LOGGER.warn("Region terrain shaders unavailable; using per-section drawing");
            return false;
        }
        if (sorted) return drawSorted(pass, regionPipeline, draws, userData);

        Long2ObjectOpenHashMap<Region> regions = regionsByPipeline.computeIfAbsent(pipeline.info, p -> new Long2ObjectOpenHashMap<>());
        int call = ++callId;
        touched.clear();
        boolean header = false;
        for (RenderPass.Draw<T> draw : draws) {
            captured[0] = null;
            draw.uniformUploaderConsumer().accept(userData, capture);
            GpuBufferSlice section = captured[0];
            if (section == null || draw.indexCount() <= 0) continue;
            D3D11Buffer source = (D3D11Buffer) section.buffer();
            D3D11Buffer vertexBuffer = (D3D11Buffer) draw.vertexBuffer();
            if (source.cpu == null || !vertexBuffer.terrain || vertexBuffer.isClosed() || vertexBuffer.page != null) return false;
            long block = memAddress(source.cpu) + section.offset();
            if (!header) {
                long f = memAddress(frameScratch);
                memCopy(block, f, 64);
                memPutInt(f + 64, memGetInt(block + 72));
                memPutInt(f + 68, memGetInt(block + 76));
                header = true;
            }
            int ox = memGetInt(block + 80), oy = memGetInt(block + 84), oz = memGetInt(block + 88);
            int slot = slotOf(ox >> 4, oy >> 4, oz >> 4);
            Region region = vertexBuffer.arena;
            if (region != null) {
                if (vertexBuffer.arenaSlot != slot || region.disposed) return false;
            } else {
                long key = regionKey(ox >> 7, oy >> 6, oz >> 7);
                region = regions.get(key);
                if (region == null) regions.put(key, region = new Region(false));
            }
            if (region.callId != call) {
                region.callId = call;
                Arrays.fill(region.visible, 0);
                touched.add(region);
            }
            region.visible[slot >>> 6] |= 1L << slot;
            region.drawBuffers[slot] = vertexBuffer;
            region.drawSections[slot] = section;
            region.drawVertices[slot] = draw.indexCount() / 6 * 4;
            region.setEntry(slot, ox, oy, oz, memGetInt(block + 64));
        }
        if (!header) return true;
        GpuBufferSlice frameSlice = writeFrame();
        dev.dx11mod.FrameStats.regionBatches++;

        for (Region region : touched) {
            region.lastDrawn = frame;
            if (region.arena) {
                syncArena(region);
                drawRegion(pass, regionPipeline, region, frameSlice);
                Arrays.fill(region.drawSections, null);
                continue;
            }
            update(region);
            if (region.dirty && rebuildsThisFrame < REBUILDS_PER_FRAME) rebuild(region);
            if (region.dirty || region.packed == NULL) {
                forEachVisible(region, slot -> pass.drawSectionFallback(region.drawBuffers[slot], region.drawSections[slot], region.drawVertices[slot] / 4 * 6));
            } else {
                drawRegion(pass, regionPipeline, region, frameSlice);
            }
            Arrays.fill(region.drawSections, null);
        }
        touched.clear();
        return true;
    }

    private GpuBufferSlice writeFrame() {
        if (frameBlock == null) {
            frameBlock = (D3D11Buffer) device.createBuffer(() -> "DX11Mod region frame", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, 256);
        }
        frameBlock.write(0, frameScratch);
        return frameBlock.slice(0, FRAME_BYTES);
    }

    private Region[] sortedRegions = new Region[0];
    private long[] sortedIndexBuffers = new long[0];
    private int[] sortedFormats = new int[0], sortedFirst = new int[0], sortedCounts = new int[0], sortedBase = new int[0];

    private <T> boolean drawSorted(D3D11RenderPass pass, D3D11Pipeline regionPipeline, Collection<RenderPass.Draw<T>> draws, T userData) {
        int n = draws.size();
        if (sortedRegions.length < n) {
            int capacity = Math.max(n, sortedRegions.length * 2);
            sortedRegions = new Region[capacity];
            sortedIndexBuffers = new long[capacity];
            sortedFormats = new int[capacity];
            sortedFirst = new int[capacity];
            sortedCounts = new int[capacity];
            sortedBase = new int[capacity];
        }
        int count = 0;
        boolean header = false;
        for (RenderPass.Draw<T> draw : draws) {
            captured[0] = null;
            draw.uniformUploaderConsumer().accept(userData, capture);
            GpuBufferSlice section = captured[0];
            if (section == null || draw.indexCount() <= 0) continue;
            D3D11Buffer source = (D3D11Buffer) section.buffer();
            D3D11Buffer vertexBuffer = (D3D11Buffer) draw.vertexBuffer();
            if (source.cpu == null || !vertexBuffer.terrain || vertexBuffer.isClosed()) return false;
            Region region = vertexBuffer.arena;
            if (region == null || region.disposed) return false;
            D3D11Buffer indices = (D3D11Buffer) (draw.indexBuffer() != null ? draw.indexBuffer() : pass.multiDrawIndexBuffer());
            com.mojang.blaze3d.vertex.VertexFormat.IndexType type = draw.indexType() != null ? draw.indexType() : pass.multiDrawIndexType();
            if (indices == null || indices.resource == NULL || indices.isClosed()) return false;
            long block = memAddress(source.cpu) + section.offset();
            int ox = memGetInt(block + 80), oy = memGetInt(block + 84), oz = memGetInt(block + 88);
            int slot = slotOf(ox >> 4, oy >> 4, oz >> 4);
            if (vertexBuffer.arenaSlot != slot) return false;
            if (!header) {
                long f = memAddress(frameScratch);
                memCopy(block, f, 64);
                memPutInt(f + 64, memGetInt(block + 72));
                memPutInt(f + 68, memGetInt(block + 76));
                header = true;
            }
            region.setEntry(slot, ox, oy, oz, memGetInt(block + 64));
            sortedRegions[count] = region;
            sortedIndexBuffers[count] = indices.resource;
            sortedFormats[count] = type == com.mojang.blaze3d.vertex.VertexFormat.IndexType.SHORT ? DXGI_FORMAT_R16_UINT : DXGI_FORMAT_R32_UINT;
            sortedFirst[count] = draw.firstIndex();
            sortedCounts[count] = draw.indexCount();
            sortedBase[count] = vertexBuffer.arenaStart;
            count++;
        }
        if (!header) return true;
        GpuBufferSlice frameSlice = writeFrame();
        D3D11CommandEncoder encoder = pass.encoder();
        try {
            Region current = null;
            for (int i = 0; i < count; i++) {
                Region region = sortedRegions[i];
                if (region != current) {
                    if (region.table == NULL || region.tableDirty) uploadTable(region);
                    if (!encoder.beginRegion(pass, regionPipeline, region.packed, region.slots, frameSlice, region.table)) return true;
                    current = region;
                }
                encoder.drawRegionIndexed(sortedIndexBuffers[i], sortedFormats[i], sortedFirst[i], sortedCounts[i], sortedBase[i]);
            }
        } finally {
            encoder.endRegion(pass);
            Arrays.fill(sortedRegions, 0, count, null);
        }
        return true;
    }

    private static long regionKey(int rx, int ry, int rz) {
        return ((long) (rx & 0x3FFFFF) << 42) | ((long) (ry & 0xFFFFF) << 22) | (rz & 0x3FFFFF);
    }

    private interface SlotAction {
        void run(int slot);
    }

    private static void forEachVisible(Region region, SlotAction action) {
        for (int w = 0; w < region.visible.length; w++) {
            long bits = region.visible[w];
            while (bits != 0) {
                action.run(w * 64 + Long.numberOfTrailingZeros(bits));
                bits &= bits - 1;
            }
        }
    }

    private static void syncArena(Region region) {
        for (int w = 0; w < region.visible.length; w++) {
            long bits = region.visible[w];
            while (bits != 0) {
                int slot = w * 64 + Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
                D3D11Buffer buffer = region.drawBuffers[slot];
                int count = Math.min(region.drawVertices[slot], buffer.arenaCapacity);
                if (region.buffers[slot] != buffer || region.packedFirst[slot] != buffer.arenaStart || region.vertices[slot] != count) {
                    region.buffers[slot] = buffer;
                    region.packedFirst[slot] = buffer.arenaStart;
                    region.vertices[slot] = count;
                    region.packVersion++;
                }
            }
        }
    }

    private final java.util.HashMap<String, Long2ObjectOpenHashMap<Region>> arenas = new java.util.HashMap<>();
    private ByteBuffer slotFill = memAlloc(0);

    Region arenaFor(String layer, int sx, int sy, int sz) {
        Long2ObjectOpenHashMap<Region> map = arenas.computeIfAbsent(layer, l -> new Long2ObjectOpenHashMap<>());
        long key = regionKey(sx >> 3, sy >> 2, sz >> 3);
        Region region = map.get(key);
        if (region == null || region.disposed) {
            region = new Region(true);
            region.home = map;
            region.key = key;
            map.put(key, region);
        }
        return region;
    }

    private static final int MERGE_GAP = Math.max(0, Integer.getInteger("dx11mod.mergeGap", 1024));

    int allocate(Region region, int count, int sx, int sy, int sz) {
        int slot = slotOf(sx, sy, sz);
        long e = memAddress(region.tableCpu) + (long) slot * 16;
        if (memGetInt(e + 12) == 0) region.setEntry(slot, sx << 4, sy << 4, sz << 4, Float.floatToRawIntBits(1.0f));
        int start = -1;
        for (Map.Entry<Integer, Integer> range : region.free.entrySet()) {
            if (range.getValue() < count) continue;
            start = range.getKey();
            int rest = range.getValue() - count;
            region.free.remove(start);
            if (rest > 0) region.free.put(start + count, rest);
            break;
        }
        if (start < 0) {
            if (region.top + count > region.packedCapacity) growArena(region, region.top + count);
            start = region.top;
            region.top += count;
        }
        region.allocations++;
        region.packedVertices = region.top;
        region.packVersion++;
        fillSlots(region, start, count, slot);
        return start;
    }

    void free(Region region, int start, int count) {
        if (region.disposed) return;
        if (region.allocations > 1) zero(region, start, count);
        int s = start, length = count;
        Map.Entry<Integer, Integer> before = region.free.floorEntry(start);
        if (before != null && before.getKey() + before.getValue() == start) {
            s = before.getKey();
            length += before.getValue();
            region.free.remove(before.getKey());
        }
        Integer after = region.free.remove(start + count);
        if (after != null) length += after;
        if (s + length == region.top) {
            region.top = s;
        } else {
            region.free.put(s, length);
        }
        region.packedVertices = region.top;
        region.packVersion++;
        if (--region.allocations <= 0) {
            dispose(region);
            if (region.home != null && region.home.get(region.key) == region) region.home.remove(region.key);
        }
    }

    private void growArena(Region region, int vertices) {
        if (region.packed != NULL) device.uploadRing.flushIfPending(region.packed);
        int capacity = Math.max(Math.max(vertices, region.packedCapacity * 2), 16384);
        long ctx = device.context();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long packed = createBuffer(stack, (long) capacity * TerrainMesh.COMPACT_STRIDE, D3D11_BIND_VERTEX_BUFFER, "arena");
            long slots = createBuffer(stack, capacity + 256, D3D11_BIND_VERTEX_BUFFER, "arena slots");
            if (region.packed != NULL && region.top > 0) {
                ByteBuffer box = stack.calloc(4, 24);
                box.putInt(0, 0).putInt(4, 0).putInt(8, 0).putInt(12, region.top * TerrainMesh.COMPACT_STRIDE).putInt(16, 1).putInt(20, 1);
                FFI.com(ctx, ID3D11DeviceContext_CopySubresourceRegion, "vppiiiipip", packed, 0, 0, 0, 0, region.packed, 0, memAddress(box));
                box.putInt(12, region.top);
                FFI.com(ctx, ID3D11DeviceContext_CopySubresourceRegion, "vppiiiipip", slots, 0, 0, 0, 0, region.slots, 0, memAddress(box));
            }
            releasePacked(region);
            region.packed = packed;
            region.slots = slots;
            region.packedCapacity = capacity;
            region.packVersion++;
        }
    }

    private ByteBuffer zeros = memCalloc(0);

    void zero(Region region, int start, int count) {
        if (count <= 0 || region.disposed || region.packed == NULL) return;
        int bytes = count * TerrainMesh.COMPACT_STRIDE;
        if (zeros.capacity() < bytes + UPLOAD_PADDING) {
            memFree(zeros);
            zeros = memCalloc(Math.max(bytes, 1 << 20) + UPLOAD_PADDING);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer box = stack.calloc(4, 24);
            int from = start * TerrainMesh.COMPACT_STRIDE;
            box.putInt(0, from).putInt(4, 0).putInt(8, 0).putInt(12, from + bytes).putInt(16, 1).putInt(20, 1);
            FFI.com(device.context(), ID3D11DeviceContext_UpdateSubresource, "vppippii", region.packed, 0, memAddress(box), memAddress(zeros), 0, 0);
        }
    }

    private void fillSlots(Region region, int start, int count, int slot) {
        if (count <= 0) return;
        if (slotFill.capacity() < count + UPLOAD_PADDING) {
            memFree(slotFill);
            slotFill = memAlloc(Math.max(count, 65536) + UPLOAD_PADDING);
        }
        memSet(memAddress(slotFill), slot, count);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer box = stack.calloc(4, 24);
            box.putInt(0, start).putInt(4, 0).putInt(8, 0).putInt(12, start + count).putInt(16, 1).putInt(20, 1);
            FFI.com(device.context(), ID3D11DeviceContext_UpdateSubresource, "vppippii", region.slots, 0, memAddress(box), memAddress(slotFill), 0, 0);
        }
    }

    private static void update(Region region) {
        for (int w = 0; w < region.visible.length; w++) {
            long bits = region.visible[w];
            while (bits != 0) {
                int slot = w * 64 + Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
                D3D11Buffer buffer = region.drawBuffers[slot];
                if (region.buffers[slot] != buffer || region.versions[slot] != buffer.version || region.vertices[slot] != region.drawVertices[slot]) {
                    region.buffers[slot] = buffer;
                    region.versions[slot] = buffer.version;
                    region.vertices[slot] = region.drawVertices[slot];
                    region.dirty = true;
                }
            }
        }
        for (int i = 0; i < SLOTS; i++) {
            D3D11Buffer buffer = region.buffers[i];
            if (buffer != null && (buffer.isClosed() || buffer.version != region.versions[i])) {
                region.buffers[i] = null;
                region.vertices[i] = 0;
                region.dirty = true;
            }
        }
    }

    private void rebuild(Region region) {
        rebuildsThisFrame++;
        int total = 0;
        for (int slot = 0; slot < SLOTS; slot++) if (region.buffers[slot] != null) total += region.vertices[slot];
        region.packVersion++;
        if (total == 0) {
            releasePacked(region);
            region.dirty = false;
            return;
        }
        long ctx = device.context();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (region.packedCapacity < total) {
                releasePacked(region);
                int capacity = total + total / 4 + 1024;
                region.packed = createBuffer(stack, (long) capacity * TerrainMesh.COMPACT_STRIDE, D3D11_BIND_VERTEX_BUFFER, "packed");
                region.slots = createBuffer(stack, capacity + 256, D3D11_BIND_VERTEX_BUFFER, "slots");
                region.packedCapacity = capacity;
            }
            ByteBuffer slotBytes = memAlloc(total + UPLOAD_PADDING);
            ByteBuffer box = stack.calloc(4, 24);
            int cursor = 0;
            for (int slot = 0; slot < SLOTS; slot++) {
                D3D11Buffer buffer = region.buffers[slot];
                int count = region.vertices[slot];
                if (buffer == null || count == 0) continue;
                region.packedFirst[slot] = cursor;
                box.putInt(0, 0).putInt(4, 0).putInt(8, 0).putInt(12, count * TerrainMesh.COMPACT_STRIDE).putInt(16, 1).putInt(20, 1);
                FFI.com(ctx, ID3D11DeviceContext_CopySubresourceRegion, "vppiiiipip",
                        region.packed, 0, cursor * TerrainMesh.COMPACT_STRIDE, 0, 0, buffer.resource, 0, memAddress(box));
                memSet(memAddress(slotBytes) + cursor, slot, count);
                cursor += count;
            }
            box.putInt(0, 0).putInt(4, 0).putInt(8, 0).putInt(12, total).putInt(16, 1).putInt(20, 1);
            FFI.com(ctx, ID3D11DeviceContext_UpdateSubresource, "vppippii", region.slots, 0, memAddress(box), memAddress(slotBytes), 0, 0);
            memFree(slotBytes);
            region.packedVertices = total;
            region.dirty = false;
        }
    }

    private long createBuffer(MemoryStack stack, long bytes, int bind, String what) {
        ByteBuffer desc = stack.calloc(4, 24);
        desc.putInt(0, (int) bytes).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, bind);
        PointerBuffer p = stack.callocPointer(1);
        check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(region " + what + ")");
        return p.get(0);
    }

    private static void releasePacked(Region region) {
        D3D11.release(region.packed);
        D3D11.release(region.slots);
        region.packed = region.slots = NULL;
        region.packedCapacity = 0;
        region.packedVertices = 0;
    }

    private static void dispose(Region region) {
        if (region.disposed) return;
        region.disposed = true;
        releasePacked(region);
        D3D11.release(region.table);
        region.table = NULL;
        memFree(region.tableCpu);
    }

    private void drawRegion(D3D11RenderPass pass, D3D11Pipeline regionPipeline, Region region, GpuBufferSlice frameSlice) {
        if (region.packed == NULL || region.disposed) return;
        if (region.table == NULL || region.tableDirty) uploadTable(region);
        if (region.runsPackVersion != region.packVersion || !Arrays.equals(region.runsVisible, region.visible)) computeRuns(region);
        if (region.runs == 0) return;
        pass.encoder().drawRegion(pass, regionPipeline, region.packed, region.slots, frameSlice, region.table,
                quadIndices, region.runFirst, region.runCount, region.runs);
    }

    private void uploadTable(Region region) {
        if (region.table == NULL) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                region.table = createBuffer(stack, TABLE_BYTES, D3D11_BIND_CONSTANT_BUFFER, "table");
            }
        }
        FFI.com(device.context(), ID3D11DeviceContext_UpdateSubresource, "vppippii", region.table, 0, NULL, memAddress(region.tableCpu), 0, 0);
        region.tableDirty = false;
    }

    private final long[] rangeScratch = new long[SLOTS];

    private void computeRuns(Region region) {
        System.arraycopy(region.visible, 0, region.runsVisible, 0, region.visible.length);
        region.runsPackVersion = region.packVersion;
        ensureQuadIndices();
        int ranges = 0;
        for (int w = 0; w < region.visible.length; w++) {
            long bits = region.visible[w];
            while (bits != 0) {
                int slot = w * 64 + Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
                int count = region.vertices[slot];
                if (region.buffers[slot] == null || count == 0) continue;
                rangeScratch[ranges++] = ((long) region.packedFirst[slot] << 32) | count;
            }
        }
        Arrays.sort(rangeScratch, 0, ranges);
        int gap = region.arena ? MERGE_GAP : 0;
        region.runs = 0;
        int runStart = -1, runEnd = -1;
        for (int i = 0; i < ranges; i++) {
            int start = (int) (rangeScratch[i] >>> 32);
            int count = (int) rangeScratch[i];
            if (runStart >= 0 && start >= runEnd && start - runEnd <= gap) {
                runEnd = start + count;
                continue;
            }
            if (runStart >= 0) addRun(region, runStart, runEnd);
            runStart = start;
            runEnd = start + count;
        }
        if (runStart >= 0) addRun(region, runStart, runEnd);
    }

    private static final int MAX_RUN_QUADS = 16384;

    private static void addRun(Region region, int startVertex, int endVertex) {
        for (int start = startVertex; start < endVertex; start += MAX_RUN_QUADS * 4) {
            int quads = Math.min(MAX_RUN_QUADS, (endVertex - start) / 4);
            if (quads <= 0) break;
            if (region.runs == region.runFirst.length) {
                region.runFirst = Arrays.copyOf(region.runFirst, region.runs * 2);
                region.runCount = Arrays.copyOf(region.runCount, region.runs * 2);
            }
            region.runFirst[region.runs] = start;
            region.runCount[region.runs++] = quads * 6;
        }
    }

    private void ensureQuadIndices() {
        if (quadIndices != NULL) return;
        int capacity = MAX_RUN_QUADS;
        ByteBuffer indices = memAlloc(capacity * 6 * 2 + UPLOAD_PADDING);
        long p = memAddress(indices);
        for (int q = 0; q < capacity; q++) {
            int v = q * 4;
            long d = p + (long) q * 12;
            memPutShort(d, (short) v);
            memPutShort(d + 2, (short) (v + 1));
            memPutShort(d + 4, (short) (v + 2));
            memPutShort(d + 6, (short) (v + 2));
            memPutShort(d + 8, (short) (v + 3));
            memPutShort(d + 10, (short) v);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 24);
            desc.putInt(0, capacity * 12).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, D3D11_BIND_INDEX_BUFFER);
            ByteBuffer data = stack.calloc(8, 24);
            data.putLong(0, p);
            PointerBuffer out = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), memAddress(data), memAddress(out)), "CreateBuffer(region quad indices)");
            quadIndices = out.get(0);
        } finally {
            memFree(indices);
        }
    }

    void endFrame() {
        frame++;
        rebuildsThisFrame = 0;
        TerrainMesh.endFrame(frame);
        VoxelLod.endFrame(frame);
        if (frame % 120 == 0) {
            for (Long2ObjectOpenHashMap<Region> regions : regionsByPipeline.values()) {
                regions.long2ObjectEntrySet().removeIf(e -> {
                    if (frame - e.getValue().lastDrawn < EVICT_AFTER_FRAMES) return false;
                    dispose(e.getValue());
                    return true;
                });
            }
        }
    }

    void close() {
        for (Long2ObjectOpenHashMap<Region> regions : regionsByPipeline.values()) {
            for (Region region : regions.values()) dispose(region);
        }
        regionsByPipeline.clear();
        for (Long2ObjectOpenHashMap<Region> regions : arenas.values()) {
            for (Region region : regions.values()) dispose(region);
        }
        arenas.clear();
        if (frameBlock != null) frameBlock.close();
        D3D11.release(quadIndices);
        quadIndices = NULL;
        memFree(frameScratch);
        memFree(slotFill);
        memFree(zeros);
    }
}
