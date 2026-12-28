package dev.dx11mod.backend;

import dev.dx11mod.DX11Mod;
import dev.dx11mod.d3d.FFI;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

final class UploadRing {
    static boolean ENABLED;
    static {
        reloadFlags();
    }

    static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.uploadRing"));
    }

    private static final int CAPACITY = 16 << 20;
    private static final int ALIGN = 16;
    private static final int INITIAL_PENDING = 64;

    private final D3D11Device device;
    private long buffer;
    private int head = CAPACITY;
    private boolean failed;
    private boolean mapped;
    private boolean ringMapped;
    private long ringPtr;
    private long[] pendingTarget = new long[INITIAL_PENDING];
    private long[] pendingDstOffset = new long[INITIAL_PENDING];
    private int[] pendingRingOffset = new int[INITIAL_PENDING];
    private int[] pendingLength = new int[INITIAL_PENDING];
    private int pendingCount;
    private long scratch = initScratch();
    private long cachedCtx, fnMap, fnUnmap, fnCopySubresourceRegion;

    private static long initScratch() {
        long mem = nmemCalloc(1, 48);
        memPutInt(mem + 32, 1);
        memPutInt(mem + 36, 1);
        return mem;
    }

    UploadRing(D3D11Device device) {
        this.device = device;
    }

    private void ensureVtable(long ctx) {
        if (cachedCtx == ctx) return;
        cachedCtx = ctx;
        fnMap = FFI.vtbl(ctx, ID3D11DeviceContext_Map);
        fnUnmap = FFI.vtbl(ctx, ID3D11DeviceContext_Unmap);
        fnCopySubresourceRegion = FFI.vtbl(ctx, ID3D11DeviceContext_CopySubresourceRegion);
    }

    boolean upload(long target, long offset, long src, int length) {
        if (target == NULL) return false;
        long dst = begin(length);
        if (dst == NULL) return false;
        try {
            memCopy(src, dst, length);
        } finally {
            end();
        }
        copy(target, offset, mappedStart, length);
        return true;
    }

    private int mappedStart;

    private boolean encoderInRenderPass() {
        return device.createCommandEncoder() instanceof D3D11CommandEncoder enc && enc.isInRenderPass();
    }

    long begin(int length) {
        if (!ENABLED || failed || mapped || scratch == NULL || length <= 0 || length > CAPACITY) return NULL;
        if (buffer == NULL) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                if (!create(stack)) return NULL;
            }
        }
        int start = (head + ALIGN - 1) & -ALIGN;
        boolean wrap = start + length > CAPACITY;
        if (wrap) {
            if (ringMapped || pendingCount > 0) flush();
            start = 0;
        }
        if (!ringMapped) {
            int mapType = wrap || head >= CAPACITY ? D3D11_MAP_WRITE_DISCARD : D3D11_MAP_WRITE_NO_OVERWRITE;
            long ctx = device.context();
            ensureVtable(ctx);
            int hr = FFI.callI(fnMap, ctx, buffer, 0, mapType, 0, scratch);
            if (hr < 0) {
                fail("Map HRESULT 0x" + Integer.toHexString(hr));
                return NULL;
            }
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dMaps++;
            ringPtr = memGetAddress(scratch);
            ringMapped = true;
        }
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dUploadBytes += length;
        mapped = true;
        mappedStart = start;
        head = start + length;
        return ringPtr + start;
    }

    int mappedOffset() {
        return mappedStart;
    }

    void end() {
        mapped = false;
        if (ringMapped && encoderInRenderPass()) {
            flush();
        }
    }

    void copy(long target, long offset, int ringOffset, int length) {
        if (length <= 0 || target == NULL) return;
        if (ringMapped && !mapped && !encoderInRenderPass()) {
            if (pendingCount > 0) {
                int last = pendingCount - 1;
                if (pendingTarget[last] == target
                        && pendingDstOffset[last] + pendingLength[last] == offset
                        && pendingRingOffset[last] + pendingLength[last] == ringOffset) {
                    pendingLength[last] += length;
                    return;
                }
            }
            if (pendingCount == pendingTarget.length) {
                int next = pendingTarget.length * 2;
                pendingTarget = Arrays.copyOf(pendingTarget, next);
                pendingDstOffset = Arrays.copyOf(pendingDstOffset, next);
                pendingRingOffset = Arrays.copyOf(pendingRingOffset, next);
                pendingLength = Arrays.copyOf(pendingLength, next);
            }
            pendingTarget[pendingCount] = target;
            pendingDstOffset[pendingCount] = offset;
            pendingRingOffset[pendingCount] = ringOffset;
            pendingLength[pendingCount] = length;
            pendingCount++;
            return;
        }
        if (ringMapped && !mapped) {
            flush();
        } else if (pendingCount > 0 && !mapped) {
            flush();
        }
        issueCopy(device.context(), target, offset, ringOffset, length);
    }

    private void issueCopy(long ctx, long target, long offset, int ringOffset, int length) {
        ensureVtable(ctx);
        long box = scratch + 16;
        memPutInt(box, ringOffset);
        memPutInt(box + 12, ringOffset + length);
        FFI.callCopySubresourceRegion(fnCopySubresourceRegion, ctx, target, 0, (int) offset, 0, 0, buffer, 0, box);
    }

    void flush() {
        if (mapped || (!ringMapped && pendingCount == 0)) return;
        long ctx = device.context();
        ensureVtable(ctx);
        if (ringMapped) {
            FFI.callV(fnUnmap, ctx, buffer, 0);
            ringMapped = false;
            ringPtr = NULL;
        }
        if (pendingCount > 0) {
            long box = scratch + 16;
            for (int i = 0; i < pendingCount; i++) {
                int ringOffset = pendingRingOffset[i];
                int length = pendingLength[i];
                memPutInt(box, ringOffset);
                memPutInt(box + 12, ringOffset + length);
                FFI.callCopySubresourceRegion(fnCopySubresourceRegion, ctx,
                        pendingTarget[i], 0, (int) pendingDstOffset[i], 0, 0, buffer, 0, box);
            }
            pendingCount = 0;
        }
    }

    void flushIfPending(long target) {
        if (target == NULL || pendingCount == 0 || mapped) return;
        for (int i = 0; i < pendingCount; i++) {
            if (pendingTarget[i] == target) {
                flush();
                return;
            }
        }
    }

    private boolean create(MemoryStack stack) {
        ByteBuffer desc = stack.calloc(4, 24);
        desc.putInt(0, CAPACITY).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, D3D11_BIND_VERTEX_BUFFER).putInt(12, D3D11_CPU_ACCESS_WRITE);
        PointerBuffer p = stack.callocPointer(1);
        int hr = (int) FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p));
        if (hr < 0) {
            fail("CreateBuffer HRESULT 0x" + Integer.toHexString(hr));
            return false;
        }
        buffer = p.get(0);
        head = CAPACITY;
        return true;
    }

    private void fail(String why) {
        failed = true;
        mapped = false;
        ringMapped = false;
        ringPtr = NULL;
        pendingCount = 0;
        DX11Mod.LOGGER.warn("Upload ring unavailable ({}); using UpdateSubresource", why);
    }

    void close() {
        pendingCount = 0;
        ringMapped = false;
        ringPtr = NULL;
        release(buffer);
        buffer = NULL;
        mapped = false;
        cachedCtx = NULL;
        if (scratch != NULL) {
            nmemFree(scratch);
            scratch = NULL;
        }
    }
}
