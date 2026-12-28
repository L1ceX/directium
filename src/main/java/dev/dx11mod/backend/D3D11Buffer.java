package dev.dx11mod.backend;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlBuffer;
import dev.dx11mod.d3d.FFI;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

public final class D3D11Buffer extends GlBuffer {
    private final D3D11Device device;
    final String label;
    boolean solidLayer;
    long resource;
    ByteBuffer cpu;
    int version;
    private long srv;
    private int srvFormat = -1;
    private int pooledBucket = -1;

    D3D11Buffer(D3D11Device device, String label, int usage, long size, ByteBuffer initialData) {
        super(() -> label, null, usage, size, D3D11GlShim.allocBufferId(), null);
        this.device = device;
        this.label = label;

        int bind = 0;
        if ((usage & USAGE_VERTEX) != 0) bind |= D3D11_BIND_VERTEX_BUFFER;
        if ((usage & USAGE_INDEX) != 0) bind |= D3D11_BIND_INDEX_BUFFER;
        if ((usage & USAGE_UNIFORM_TEXEL_BUFFER) != 0) bind |= D3D11_BIND_SHADER_RESOURCE;

        if (bind == 0 || (usage & USAGE_UNIFORM) != 0) {
            cpu = memSlice(memCalloc((int) size + UPLOAD_PADDING), 0, (int) size);
            if (initialData != null) memCopy(memAddress(initialData), memAddress(cpu), initialData.remaining());
            D3D11GlShim.attachBuffer(this.handle, this);
        }
        terrain = TerrainMesh.active() && (usage & USAGE_VERTEX) != 0 && label.startsWith("Section vertex buffer");
        sortFaces = terrain && (label.contains("layer: solid") || label.contains("layer: cutout"));
        TerrainMesh.Prepared initialPrepared = terrain && initialData != null
                ? TerrainMesh.peekPrepared(memAddress(initialData), initialData.remaining()) : null;
        int initialVertices = initialPrepared != null
                ? initialPrepared.vertexCount()
                : (int) (size / TerrainMesh.SOURCE_STRIDE);
        SectionLabel section = terrain && (RegionRenderer.ARENA || TerrainPages.ENABLED) && initialVertices > 0
                ? SectionLabel.parse(label) : null;
        if (section != null && TerrainPages.ENABLED) {
            solidLayer = "solid".equals(section.layer());
            int sx = section.x(), sy = section.y(), sz = section.z();
            arenaSlot = RegionRenderer.slotOf(sx, sy, sz);
            arenaCapacity = (initialVertices + 3) & ~3;
            device.terrainPages.allocate(this, section.layer(), arenaCapacity, sx, sy, sz);
            if (initialData != null) writePage(0, initialData);
        } else if (section != null) {
            int sx = section.x(), sy = section.y(), sz = section.z();
            arenaSlot = RegionRenderer.slotOf(sx, sy, sz);
            arenaCapacity = (initialVertices + 3) & ~3;
            arena = device.regionRenderer.arenaFor(section.layer(), sx, sy, sz);
            arenaStart = device.regionRenderer.allocate(arena, arenaCapacity, sx, sy, sz);
            arenaUsed = arenaCapacity;
            if (initialData != null) {
                writeArena(0, initialData);
            } else {
                device.regionRenderer.zero(arena, arenaStart, arenaCapacity);
            }
        } else if (bind != 0) {
            if (terrain) {
                ByteBuffer compact = initialData != null ? compact(initialData) : null;
                long gpuSize = compact != null ? compact.remaining() : (long) initialVertices * TerrainMesh.COMPACT_STRIDE;
                resource = createGpuBuffer(device.device(), Math.max(TerrainMesh.COMPACT_STRIDE, gpuSize), bind, compact);
                if (compact != null) memFree(compact);
            } else if (isImmediate(label, bind, size) && cpu == null && createStream(bind, (int) size)) {
                if (initialData != null && initialData.remaining() > 0) {
                    streamWrite(memAddress(initialData), initialData.remaining());
                }
            } else if (bind == D3D11_BIND_INDEX_BUFFER && size > 0 && size <= (1 << 17)) {
                int cap = Math.max(256, Integer.highestOneBit(Math.max(1, (int) size - 1)) << 1);
                int bucket = Integer.numberOfTrailingZeros(cap) - 8;
                pooledBucket = bucket;
                long handle = device.acquireIndexBuffer(bucket);
                if (handle == NULL) handle = createGpuBuffer(device.device(), cap, bind, null);
                resource = handle;
                if (initialData != null && initialData.remaining() > 0) {
                    uploadGpu(0, memAddress(initialData), initialData.remaining());
                }
            } else {
                resource = createGpuBuffer(device.device(), size, bind, initialData);
            }
        }
    }

    final boolean terrain;

    private static final boolean IMMEDIATE_STREAM = !"false".equals(System.getProperty("dx11mod.immediateStream"));
    private static final int STREAM_MIN = 1 << 18, STREAM_MAX = 1 << 22, STREAM_ALIGN = 64;
    private int streamCapacity;
    private int streamHead;
    int streamOffset;

    private static boolean isImmediate(String label, int bind, long size) {
        return IMMEDIATE_STREAM && label != null && size > 0 && size <= (1 << 26)
                && (bind == D3D11_BIND_VERTEX_BUFFER || bind == D3D11_BIND_INDEX_BUFFER)
                && (label.startsWith("Immediate vertex buffer") || label.startsWith("Immediate index buffer"));
    }

    private boolean createStream(int bind, int size) {
        int capacity = Math.max(size * 2, Math.min(STREAM_MAX, Math.max(STREAM_MIN, size * 8)));
        capacity = (capacity + STREAM_ALIGN - 1) & -STREAM_ALIGN;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 24);
            desc.putInt(0, capacity).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, bind).putInt(12, D3D11_CPU_ACCESS_WRITE);
            PointerBuffer p = stack.callocPointer(1);
            if ((int) FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)) < 0) return false;
            resource = p.get(0);
        }
        streamBind = bind;
        streamCapacity = streamHead = capacity;
        return true;
    }

    private int streamBind;

    private void streamWrite(long src, int length) {
        int start = (streamHead + STREAM_ALIGN - 1) & -STREAM_ALIGN;
        boolean wrap = start + length > streamCapacity;
        if (wrap) start = 0;
        long ctx = device.context();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer mapped = stack.calloc(8, 16);
            check(FFI.callI(FFI.vtbl(ctx, ID3D11DeviceContext_Map), ctx, resource, 0,
                    wrap ? D3D11_MAP_WRITE_DISCARD : D3D11_MAP_WRITE_NO_OVERWRITE, 0, memAddress(mapped)), "Map(" + label + ")");
            memCopy(src, memGetAddress(memAddress(mapped)) + start, length);
            FFI.callV(FFI.vtbl(ctx, ID3D11DeviceContext_Unmap), ctx, resource, 0);
        }
        streamOffset = start;
        streamHead = start + length;
    }

    void leaveStream() {
        if (streamCapacity == 0) return;
        long old = resource;
        long plain = createGpuBuffer(device.device(), size(), streamBind, null);
        int length = (int) Math.min(size(), streamCapacity - streamOffset);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer box = stack.calloc(4, 24);
            box.putInt(0, streamOffset).putInt(12, streamOffset + length).putInt(16, 1).putInt(20, 1);
            long ctx = device.context();
            FFI.callCopySubresourceRegion(FFI.vtbl(ctx, ID3D11DeviceContext_CopySubresourceRegion), ctx, plain, 0, 0, 0, 0, old, 0, memAddress(box));
        }
        resource = plain;
        streamCapacity = streamHead = streamOffset = 0;
        device.encoder.onBufferReleased(this, old, NULL, NULL);
        release(old);
    }

    private record SectionLabel(String layer, int x, int y, int z) {
        static @org.jspecify.annotations.Nullable SectionLabel parse(String label) {
            int layer = label.indexOf("layer: ");
            if (layer < 0) return null;
            layer += 7;
            int semicolon = label.indexOf(';', layer);
            int x = semicolon < 0 ? -1 : label.indexOf("cords: ", semicolon);
            if (x < 0) return null;
            x += 7;
            int comma1 = label.indexOf(',', x);
            int comma2 = comma1 < 0 ? -1 : label.indexOf(',', comma1 + 1);
            if (comma2 < 0) return null;
            int y = comma1 + 2, z = comma2 + 2, end = z;
            if (end < label.length() && label.charAt(end) == '-') end++;
            while (end < label.length() && Character.isDigit(label.charAt(end))) end++;
            try {
                return new SectionLabel(label.substring(layer, semicolon),
                        Integer.parseInt(label, x, comma1, 10), Integer.parseInt(label, y, comma2, 10), Integer.parseInt(label, z, end, 10));
            } catch (NumberFormatException | IndexOutOfBoundsException e) {
                return null;
            }
        }
    }
    RegionRenderer.@org.jspecify.annotations.Nullable Region arena;
    int arenaStart;
    int arenaCapacity;
    int arenaSlot;
    private int arenaUsed;

    private void writeArena(long offset, ByteBuffer data) {
        long srcAddr = memAddress(data);
        int rem = data.remaining();
        TerrainMesh.Prepared prepared = TerrainMesh.takePrepared(srcAddr, rem);
        int vertices;
        if (prepared != null) {
            vertices = prepared.vertexCount();
            int bytes = vertices * TerrainMesh.COMPACT_STRIDE;
            long dstOff = prepared.compactSized() ? offset : offset / 2;
            faceGroups = prepared.groups() == TerrainMesh.NO_GROUPS ? null : prepared.groups();
            int uploadBytes = Math.min(bytes, (int) Math.max(0L, (long) arenaCapacity * TerrainMesh.COMPACT_STRIDE - dstOff));
            uploadTo(arena.packed, (long) arenaStart * TerrainMesh.COMPACT_STRIDE + dstOff, srcAddr, uploadBytes);
        } else {
            ByteBuffer compact = compactRaw(data, rem / TerrainMesh.SOURCE_STRIDE);
            vertices = compact.remaining() / TerrainMesh.COMPACT_STRIDE;
            uploadTo(arena.packed, (long) arenaStart * TerrainMesh.COMPACT_STRIDE + offset / 2, memAddress(compact), compact.remaining());
            memFree(compact);
        }
        if (offset == 0) {
            int end = Math.min(vertices, arenaCapacity);
            if (end < arenaUsed) {
                device.uploadRing.flushIfPending(arena.packed);
                device.regionRenderer.zero(arena, arenaStart + end, arenaUsed - end);
            }
            arenaUsed = end;
        }
    }

    TerrainPages.@org.jspecify.annotations.Nullable Page page;
    int sectionId = -1;
    int tableVertices = -1;
    TerrainPages.@org.jspecify.annotations.Nullable Page lodPage;
    int lodArenaStart, lodArenaCapacity, lodAtlasGen;
    int lodSolidOff, lodSolidVerts;
    int @org.jspecify.annotations.Nullable [] lodSolidGroups;
    int lodCutoutOff, lodCutoutVerts;
    int @org.jspecify.annotations.Nullable [] lodCutoutGroups;
    int lodResidSolidOff, lodResidSolidVerts;
    int @org.jspecify.annotations.Nullable [] lodResidSolidGroups;
    int lodResidCutoutOff, lodResidCutoutVerts;
    int @org.jspecify.annotations.Nullable [] lodResidCutoutGroups;
    int lodFarSolidOff, lodFarSolidVerts;
    int @org.jspecify.annotations.Nullable [] lodFarSolidGroups;
    int lodFarCutoutOff, lodFarCutoutVerts;
    int @org.jspecify.annotations.Nullable [] lodFarCutoutGroups;

    private void writePage(long offset, ByteBuffer data) {
        long srcAddr = memAddress(data);
        int rem = data.remaining();
        TerrainMesh.Prepared prepared = TerrainMesh.takePrepared(srcAddr, rem);
        VoxelLod.PreparedLod lod = (offset == 0 && VoxelLod.enabled()) ? VoxelLod.takePrepared(srcAddr) : null;
        if (prepared != null) {
            int vertices = prepared.vertexCount();
            if (offset == 0 && vertices > arenaCapacity) {
                SectionLabel sec = SectionLabel.parse(label);
                if (sec != null) {
                    device.terrainPages.free(this);
                    arenaCapacity = (vertices + 3) & ~3;
                    device.terrainPages.allocate(this, sec.layer(), arenaCapacity, sec.x(), sec.y(), sec.z());
                }
            }
            int bytes = vertices * TerrainMesh.COMPACT_STRIDE;
            long dstOff = prepared.compactSized() ? offset : offset / 2;
            faceGroups = prepared.groups() == TerrainMesh.NO_GROUPS ? null : prepared.groups();
            int uploadBytes = Math.min(bytes, (int) Math.max(0L, (long) arenaCapacity * TerrainMesh.COMPACT_STRIDE - dstOff));
            device.terrainPages.upload(this, dstOff, srcAddr, uploadBytes);
            if (offset == 0) device.terrainPages.setVertexCount(this, Math.min(vertices, arenaCapacity));
            if (lod != null) device.terrainPages.uploadLod(this, lod);
            return;
        }
        int vertices = rem / TerrainMesh.SOURCE_STRIDE;
        ByteBuffer compact = compactRaw(data, vertices);
        int compactVerts = compact.remaining() / TerrainMesh.COMPACT_STRIDE;
        device.terrainPages.upload(this, offset / 2, memAddress(compact), Math.min(compact.remaining(), (int) ((long) arenaCapacity * TerrainMesh.COMPACT_STRIDE - offset / 2)));
        memFree(compact);
        if (offset == 0) device.terrainPages.setVertexCount(this, Math.min(compactVerts, arenaCapacity));
        if (lod != null) device.terrainPages.uploadLod(this, lod);
    }

    long vertexResource() {
        return arena != null ? arena.packed : page != null ? page.buffer : resource;
    }

    int baseVertex() {
        return arena != null || page != null ? arenaStart : 0;
    }
    private final boolean sortFaces;
    int @org.jspecify.annotations.Nullable [] faceGroups;

    private ByteBuffer compact(ByteBuffer data) {
        long srcAddr = memAddress(data);
        int rem = data.remaining();
        TerrainMesh.Prepared prepared = TerrainMesh.takePrepared(srcAddr, rem);
        if (prepared != null) {
            int bytes = prepared.vertexCount() * TerrainMesh.COMPACT_STRIDE;
            ByteBuffer out = memAlloc(bytes + UPLOAD_PADDING);
            memCopy(srcAddr, memAddress(out), bytes);
            faceGroups = prepared.groups() == TerrainMesh.NO_GROUPS ? null : prepared.groups();
            out.limit(bytes);
            return out;
        }
        return compactRaw(data, rem / TerrainMesh.SOURCE_STRIDE);
    }

    private ByteBuffer compactRaw(ByteBuffer data, int vertices) {
        int bytes = vertices * TerrainMesh.COMPACT_STRIDE;
        ByteBuffer out = memAlloc(bytes + UPLOAD_PADDING);
        int[] groups = sortFaces ? new int[TerrainMesh.GROUPS + 1] : null;
        TerrainMesh.convert(memAddress(data), vertices, memAddress(out), groups);
        faceGroups = groups;
        out.limit(bytes);
        return out;
    }

    private static long createGpuBuffer(long d3dDevice, long size, int bind, ByteBuffer initialData) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(8, 24);
            desc.putInt(0, (int) size);
            desc.putInt(4, D3D11_USAGE_DEFAULT);
            desc.putInt(8, bind);
            long initial = NULL;
            if (initialData != null) {
                ByteBuffer data = stack.calloc(8, 24);
                data.putLong(0, memAddress(initialData));
                initial = memAddress(data);
            }
            PointerBuffer pBuffer = stack.callocPointer(1);
            check(FFI.com(d3dDevice, ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), initial, memAddress(pBuffer)), "CreateBuffer(" + size + ")");
            return pBuffer.get(0);
        }
    }

    void write(long offset, ByteBuffer data) {
        int length = data.remaining();
        if (length == 0) return;
        if (terrain) {
            if (page != null) {
                writePage(offset, data);
                version++;
                return;
            }
            if (arena != null) {
                writeArena(offset, data);
                version++;
                return;
            }
            long srcAddr = memAddress(data);
            TerrainMesh.Prepared prepared = TerrainMesh.takePrepared(srcAddr, length);
            if (prepared != null) {
                int bytes = prepared.vertexCount() * TerrainMesh.COMPACT_STRIDE;
                long dstOff = prepared.compactSized() ? offset : offset / 2;
                faceGroups = prepared.groups() == TerrainMesh.NO_GROUPS ? null : prepared.groups();
                uploadGpu(dstOff, srcAddr, bytes);
            } else {
                ByteBuffer compact = compactRaw(data, length / TerrainMesh.SOURCE_STRIDE);
                uploadGpu(offset / 2, memAddress(compact), compact.remaining());
                memFree(compact);
            }
            version++;
            return;
        }
        if (cpu != null) {
            memCopy(memAddress(data), memAddress(cpu) + offset, length);
            markDirty(offset, length);
        }
        if (streamCapacity != 0) {
            if (offset == 0) {
                streamWrite(memAddress(data), length);
                version++;
                return;
            }
            leaveStream();
        }
        if (resource != NULL) uploadGpu(offset, memAddress(data), length);
        version++;
    }

    private long cbMirror;
    private long dirtyStart = Long.MAX_VALUE;
    private long dirtyEnd;
    private int cbStableVersion = -1;
    private int cbStableUses;

    private void markDirty(long offset, long length) {
        dirtyStart = Math.min(dirtyStart, offset);
        dirtyEnd = Math.max(dirtyEnd, offset + length);
        cbStableUses = 0;
    }

    boolean tryPromoteStaticCb() {
        if (cpu == null || size() <= 0 || size() > 256L) return false;
        if (cbMirror != NULL) return true;
        if (version != cbStableVersion) {
            cbStableVersion = version;
            cbStableUses = 1;
            return false;
        }
        return ++cbStableUses >= 4;
    }

    long staticConstantBuffer() {
        long mirrorSize = (size() + 255L) & ~255L;
        if (cbMirror == NULL) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer desc = stack.calloc(4, 24);
                desc.putInt(0, (int) mirrorSize).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, D3D11_BIND_CONSTANT_BUFFER);
                ByteBuffer init = stack.calloc(8, 24);
                init.putLong(0, memAddress(cpu));
                PointerBuffer p = stack.callocPointer(1);
                check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), memAddress(init), memAddress(p)),
                        "CreateBuffer(static uniform " + label + ")");
                cbMirror = p.get(0);
            }
            dirtyStart = Long.MAX_VALUE;
            dirtyEnd = 0;
            return cbMirror;
        }
        if (dirtyEnd > dirtyStart) {
            long ctx = device.context();
            if (cachedCtx != ctx) {
                cachedCtx = ctx;
                fnUpdateSubresource = FFI.vtbl(ctx, ID3D11DeviceContext_UpdateSubresource);
            }
            FFI.callV(fnUpdateSubresource, ctx, cbMirror, 0, NULL, memAddress(cpu), 0, 0);
            if (dev.dx11mod.DeepProfile.ENABLED) {
                dev.dx11mod.DeepProfile.d3dUpdateSub++;
                dev.dx11mod.DeepProfile.d3dUploadBytes += mirrorSize;
            }
            dirtyStart = Long.MAX_VALUE;
            dirtyEnd = 0;
        }
        return cbMirror;
    }

    long constantBufferMirror() {
        long mirrorSize = ((size() + 255) & ~255L) + 256;
        if (cbMirror == NULL) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer desc = stack.calloc(4, 24);
                desc.putInt(0, (int) mirrorSize).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, D3D11_BIND_CONSTANT_BUFFER);
                PointerBuffer p = stack.callocPointer(1);
                check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(uniform mirror " + label + ")");
                cbMirror = p.get(0);
            }
            dirtyStart = 0;
            dirtyEnd = size();
        }
        if (dirtyEnd > dirtyStart) {
            long start = dirtyStart & ~15L;
            long end = Math.min((dirtyEnd + 15) & ~15L, mirrorSize);
            long ctx1 = device.context1;
            if (cachedCtx1 != ctx1) {
                cachedCtx1 = ctx1;
                fnUpdateSubresource1 = FFI.vtbl(ctx1, ID3D11DeviceContext1_UpdateSubresource1);
            }
            memPutInt(BOX_SCRATCH, (int) start);
            memPutInt(BOX_SCRATCH + 12, (int) end);
            FFI.callUpdateSubresource1(fnUpdateSubresource1, ctx1, cbMirror, 0, BOX_SCRATCH, memAddress(cpu) + start, 0, 0, 0);
            if (dev.dx11mod.DeepProfile.ENABLED) {
                dev.dx11mod.DeepProfile.d3dUpdateSub++;
                dev.dx11mod.DeepProfile.d3dUploadBytes += (end - start);
            }
            dirtyStart = Long.MAX_VALUE;
            dirtyEnd = 0;
        }
        return cbMirror;
    }

    private static final long BOX_SCRATCH = initBoxScratch();
    private static long cachedCtx1, fnUpdateSubresource1;
    private static long cachedCtx, fnUpdateSubresource;

    private static long initBoxScratch() {
        long mem = nmemCalloc(1, 24);
        memPutInt(mem + 16, 1);
        memPutInt(mem + 20, 1);
        return mem;
    }

    private static final int UPLOAD_PADDING = 256;
    private static long uploadScratch;
    private static int uploadScratchSize;

    private static long paddedCopy(long src, int length) {
        if (uploadScratchSize < length) {
            int prevSize = uploadScratchSize;
            if (uploadScratch != NULL) {
                nmemAlignedFree(uploadScratch);
                uploadScratch = NULL;
                uploadScratchSize = 0;
            }
            int nextSize = Math.max(length, Math.max(4096, prevSize * 2));
            uploadScratch = nmemAlignedAlloc(64, nextSize + UPLOAD_PADDING);
            uploadScratchSize = nextSize;
        }
        memCopy(src, uploadScratch, length);
        return uploadScratch;
    }

    static void releaseScratch() {
        if (uploadScratch != NULL) {
            nmemAlignedFree(uploadScratch);
            uploadScratch = NULL;
            uploadScratchSize = 0;
        }
        if (mapScratch != NULL && !mapScratchInUse) {
            nmemAlignedFree(mapScratch);
            mapScratch = NULL;
            mapScratchSize = 0;
        }
    }

    private static final int MAX_REUSABLE_MAP_SCRATCH = 4 << 20;
    private static long mapScratch;
    private static int mapScratchSize;
    private static boolean mapScratchInUse;

    private static long acquireMapScratch(int length) {
        if (mapScratchSize < length) {
            int prevSize = mapScratchSize;
            if (mapScratch != NULL) {
                nmemAlignedFree(mapScratch);
                mapScratch = NULL;
                mapScratchSize = 0;
            }
            int nextSize = Math.max(length, Math.max(4096, prevSize * 2));
            mapScratch = nmemAlignedAlloc(64, nextSize + UPLOAD_PADDING);
            mapScratchSize = nextSize;
        }
        mapScratchInUse = true;
        return mapScratch;
    }

    static long createDynamicRawBuffer(long d3dDevice, int bytes, int bindFlags, String what) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 24);
            desc.putInt(0, bytes)
                .putInt(4, D3D11_USAGE_DYNAMIC)
                .putInt(8, bindFlags)
                .putInt(12, D3D11_CPU_ACCESS_WRITE)
                .putInt(16, D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(d3dDevice, ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(" + what + ")");
            return p.get(0);
        }
    }

    static long createRawBufferView(long d3dDevice, long buffer, int bytes, String what) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 40);
            desc.putInt(0, DXGI_FORMAT_R32_TYPELESS)
                .putInt(4, D3D11_SRV_DIMENSION_BUFFEREX)
                .putInt(8, 0)
                .putInt(12, bytes >>> 2)
                .putInt(16, D3D11_BUFFEREX_SRV_FLAG_RAW);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(d3dDevice, ID3D11Device_CreateShaderResourceView, "ipppp", buffer, memAddress(desc), memAddress(p)), "CreateShaderResourceView(" + what + ")");
            return p.get(0);
        }
    }

    private void uploadGpu(long offset, long src, int length) {
        uploadTo(resource, offset, src, length);
    }

    void uploadTo(long target, long offset, long src, int length) {
        if (length <= 0) return;
        boolean stats = dev.dx11mod.FrameStats.isEnabled();
        long start = stats ? System.nanoTime() : 0L;
        if (!device.uploadRing.upload(target, offset, src, length)) {
            device.uploadRing.flushIfPending(target);
            src = paddedCopy(src, length);
            long ctx = device.context();
            if (cachedCtx != ctx) {
                cachedCtx = ctx;
                fnUpdateSubresource = FFI.vtbl(ctx, ID3D11DeviceContext_UpdateSubresource);
            }
            memPutInt(BOX_SCRATCH, (int) offset);
            memPutInt(BOX_SCRATCH + 12, (int) (offset + length));
            FFI.callV(fnUpdateSubresource, ctx, target, 0, BOX_SCRATCH, src, 0, 0);
            if (dev.dx11mod.DeepProfile.ENABLED) {
                dev.dx11mod.DeepProfile.d3dUpdateSub++;
                dev.dx11mod.DeepProfile.d3dUploadBytes += length;
            }
        }
        if (stats) {
            dev.dx11mod.FrameStats.meshUploads++;
            dev.dx11mod.FrameStats.meshUploadNanos += System.nanoTime() - start;
        }
    }

    ByteBuffer read(long offset, int length) {
        ByteBuffer out = memAlloc(length);
        if (cpu != null) {
            memCopy(memAddress(cpu) + offset, memAddress(out), length);
        } else if (resource == NULL) {
            memSet(memAddress(out), 0, length);
        } else {
            device.uploadRing.flushIfPending(resource);
            device.readbackBuffer(resource, offset + streamOffset, length, memAddress(out));
        }
        return out;
    }

    private static final ByteBuffer EMPTY_BUFFER = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder());
    private @org.jspecify.annotations.Nullable CpuMappedView cpuView;
    private boolean cpuViewInUse;
    private @org.jspecify.annotations.Nullable ByteBuffer cachedCpuSlice;
    private long cachedCpuSliceOffset = -1;
    private int cachedCpuSliceLength = -1;
    private @org.jspecify.annotations.Nullable RingMappedView ringView;

    private final class CpuMappedView implements MappedView {
        private ByteBuffer view;
        private long offset;
        private int length;
        private boolean write;
        private boolean pooled;
        private boolean closedView;

        void init(ByteBuffer view, long offset, int length, boolean write, boolean pooled) {
            this.view = view;
            this.offset = offset;
            this.length = length;
            this.write = write;
            this.pooled = pooled;
            this.closedView = false;
        }

        @Override public ByteBuffer data() { return view; }

        @Override public void close() {
            if (closedView) return;
            closedView = true;
            if (write && !closed) {
                markDirty(offset, length);
                if (resource != NULL && cpu != null) uploadGpu(offset, memAddress(cpu) + offset, length);
                version++;
            }
            view = null;
            if (pooled) cpuViewInUse = false;
        }
    }

    private final class RingMappedView implements MappedView {
        private ByteBuffer view;
        private long offset;
        private int ringOffset;
        private int length;
        private boolean active;

        void init(ByteBuffer view, long offset, int ringOffset, int length) {
            this.view = view;
            this.offset = offset;
            this.ringOffset = ringOffset;
            this.length = length;
            this.active = true;
        }

        @Override public ByteBuffer data() { return view; }

        @Override public void close() {
            if (!active) return;
            active = false;
            view = null;
            boolean stats = dev.dx11mod.FrameStats.isEnabled();
            long start = stats ? System.nanoTime() : 0L;
            device.uploadRing.end();
            if (!closed && resource != NULL) {
                device.uploadRing.copy(resource, offset, ringOffset, length);
                version++;
                if (stats) {
                    dev.dx11mod.FrameStats.meshUploads++;
                    dev.dx11mod.FrameStats.meshUploadNanos += System.nanoTime() - start;
                }
            }
        }
    }

    MappedView map(long offset, int length, boolean read, boolean write) {
        if (length == 0) {
            return new MappedView() {
                @Override public ByteBuffer data() { return EMPTY_BUFFER; }
                @Override public void close() { if (write && !closed) version++; }
            };
        }
        if (cpu != null) {
            ByteBuffer view;
            if (!cpuViewInUse && cachedCpuSlice != null && cachedCpuSliceOffset == offset && cachedCpuSliceLength == length) {
                view = cachedCpuSlice;
                view.clear().order(ByteOrder.nativeOrder());
            } else {
                view = memSlice(cpu, (int) offset, length);
                if (!cpuViewInUse) {
                    cachedCpuSlice = view;
                    cachedCpuSliceOffset = offset;
                    cachedCpuSliceLength = length;
                }
            }
            if (!cpuViewInUse) {
                cpuViewInUse = true;
                if (cpuView == null) cpuView = new CpuMappedView();
                cpuView.init(view, offset, length, write, true);
                return cpuView;
            }
            CpuMappedView nested = new CpuMappedView();
            nested.init(view, offset, length, write, false);
            return nested;
        }
        if (write) leaveStream();
        if (!read && write && !terrain && resource != NULL) {
            long ringAddr = device.uploadRing.begin(length);
            if (ringAddr != NULL) {
                int ringOffset = device.uploadRing.mappedOffset();
                ByteBuffer view = memByteBuffer(ringAddr, length).order(ByteOrder.nativeOrder());
                RingMappedView rv = ringView;
                if (rv == null || rv.active) {
                    rv = new RingMappedView();
                    if (ringView == null) ringView = rv;
                }
                rv.init(view, offset, ringOffset, length);
                return rv;
            }
        }
        if (!read && write && !mapScratchInUse && length <= MAX_REUSABLE_MAP_SCRATCH) {
            long addr = acquireMapScratch(length);
            ByteBuffer view = memByteBuffer(addr, length).order(ByteOrder.nativeOrder());
            return new MappedView() {
                private boolean closedView;
                @Override public ByteBuffer data() { return view; }
                @Override public void close() {
                    if (closedView) return;
                    closedView = true;
                    try {
                        if (!closed) {
                            if (terrain) {
                                write(offset, memByteBuffer(addr, length).order(ByteOrder.nativeOrder()));
                            } else {
                                uploadGpu(offset, addr, length);
                                version++;
                            }
                        }
                    } finally {
                        mapScratchInUse = false;
                    }
                }
            };
        }
        ByteBuffer temp = read ? read(offset, length) : memAlloc(length);
        ByteBuffer view = memSlice(temp, 0, length);
        return new MappedView() {
            private boolean closedView;
            @Override public ByteBuffer data() { return view; }
            @Override public void close() {
                if (closedView) return;
                closedView = true;
                try {
                    if (write && !closed) {
                        if (terrain) {
                            write(offset, memSlice(temp, 0, length));
                        } else {
                            uploadGpu(offset, memAddress(temp), length);
                            version++;
                        }
                    }
                } finally {
                    memFree(temp);
                }
            }
        };
    }

    long texelBufferView(int dxgiFormat, int elementSize) {
        if (srv != NULL && srvFormat == dxgiFormat) return srv;
        if (srv != NULL) {
            long oldSrv = srv;
            srv = NULL;
            device.encoder.onSrvReleased(oldSrv);
            release(oldSrv);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(8, 40);
            desc.putInt(0, dxgiFormat);
            desc.putInt(4, D3D11_SRV_DIMENSION_BUFFER);
            desc.putInt(8, 0);
            desc.putInt(12, (int) (size() / elementSize));
            PointerBuffer pView = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateShaderResourceView, "ipppp", resource, memAddress(desc), memAddress(pView)), "CreateShaderResourceView(buffer)");
            srv = pView.get(0);
            srvFormat = dxgiFormat;
            return srv;
        }
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        D3D11GlShim.detachBuffer(this.handle, this);
        MEMORY_POOl.free(this.handle);
        if (arena != null) {
            if (arena.packed != NULL) device.uploadRing.flushIfPending(arena.packed);
            device.regionRenderer.free(arena, arenaStart, arenaCapacity);
        }
        if (page != null) {
            device.terrainPages.free(this);
        }
        device.encoder.onBufferReleased(this, resource, cbMirror, srv);
        release(srv);
        release(cbMirror);
        cbMirror = NULL;
        if (resource != NULL) {
            device.uploadRing.flushIfPending(resource);
            if (pooledBucket < 0 || !device.releaseIndexBuffer(pooledBucket, resource)) release(resource);
        }
        srv = resource = NULL;
        cachedCpuSlice = null;
        cachedCpuSliceOffset = -1;
        cachedCpuSliceLength = -1;
        cpuView = null;
        ringView = null;
        if (cpu != null) {
            memFree(cpu);
            cpu = null;
        }
    }
}
