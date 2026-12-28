package dev.dx11mod.backend;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.d3d.D3D11;
import dev.dx11mod.d3d.FFI;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

final class HiZCuller {
    static boolean ENABLED;
    static boolean TWO_PASS;
    static {
        reloadFlags();
    }

    static void reloadFlags() {
        ENABLED = TerrainPages.ENABLED && TerrainPages.DIRECT && "true".equals(System.getProperty("dx11mod.hiz"));
        TWO_PASS = ENABLED;
    }

    void invalidate() {
        invalidateVisible = true;
    }

    private static final int MAX_GPU_INIT_BUCKETS = 256;

    private final D3D11Device device;
    private long vtableCtx;
    private long fnCSSetShader, fnCSSetCB, fnCSSetSRV, fnCSSetUAV, fnDispatch;
    private long fnClearUavUint, fnOMSetRenderTargets, fnMap, fnUnmap, fnUpdateSubresource;
    private boolean failed;
    private long downsample5Shader, downsampleTail6Shader;
    private long downsampleConstants, cullConstants;

    private long pyramid;
    private long[] mipSrvs = new long[0], mipUavs = new long[0];
    private long pyramidSrv;
    private int pyramidWidth, pyramidHeight, pyramidMips;
    private int sourceWidth, sourceHeight;
    private long depthResource, depthSrv;

    private final float[] currentViewProj = new float[16];
    private final int[] currentBlock = new int[3];
    private final float[] currentOffset = new float[3];

    HiZCuller(D3D11Device device) {
        this.device = device;
    }

    private void ensureVtable(long ctx) {
        if (vtableCtx == ctx || ctx == NULL) return;
        vtableCtx = ctx;
        this.fnCSSetShader = FFI.vtbl(ctx, ID3D11DeviceContext_CSSetShader);
        this.fnCSSetCB = FFI.vtbl(ctx, ID3D11DeviceContext_CSSetConstantBuffers);
        this.fnCSSetSRV = FFI.vtbl(ctx, ID3D11DeviceContext_CSSetShaderResources);
        this.fnCSSetUAV = FFI.vtbl(ctx, ID3D11DeviceContext_CSSetUnorderedAccessViews);
        this.fnDispatch = FFI.vtbl(ctx, ID3D11DeviceContext_Dispatch);
        this.fnClearUavUint = FFI.vtbl(ctx, ID3D11DeviceContext_ClearUnorderedAccessViewUint);
        this.fnOMSetRenderTargets = FFI.vtbl(ctx, ID3D11DeviceContext_OMSetRenderTargets);
        this.fnMap = FFI.vtbl(ctx, ID3D11DeviceContext_Map);
        this.fnUnmap = FFI.vtbl(ctx, ID3D11DeviceContext_Unmap);
        this.fnUpdateSubresource = FFI.vtbl(ctx, ID3D11DeviceContext_UpdateSubresource);
    }

    private static final class Slot {
        long out1, out1Uav, args1, args1Uav, out2, out2Uav, args2, args2Uav, drawn, drawnUav, drawnSrv;
        int instanceCapacity, bucketCapacity;
    }

    private final Slot[] slots = {new Slot(), new Slot()};
    private final long[] visible = new long[2], visibleSrv = new long[2], visibleUav = new long[2];
    private int visibleCapacity, current;
    private boolean invalidateVisible;
    private long initArgsShader, phaseAShader, phaseBShader, initArgsConstants;

    private final long scratch = nmemCalloc(1, 512);
    private final long scratchZero = scratch + 64;
    private final long scratchMap = scratch + 128;
    private final long scratchBox = scratch + 144;
    private final long scratchInts = scratch + 168;
    private final long scratchCullCb = scratch + 256;
    private long argsScratch = nmemAlloc(4096);
    private int argsScratchBytes = 4096;

    boolean twoPassReady() {
        return TWO_PASS && !failed;
    }

    boolean beginTwoPass(int sections) {
        long c0 = FFI.callCount;
        try {
            ensureShaders();
            if (visibleCapacity < sections) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    int capacity = Math.max(4096, Integer.highestOneBit(Math.max(1, sections - 1)) << 1);
                    visibleCapacity = 0;
                    for (int i = 0; i < 2; i++) {
                        long oldSrv = visibleSrv[i], oldUav = visibleUav[i], oldBuf = visible[i];
                        visibleSrv[i] = visibleUav[i] = visible[i] = NULL;
                        D3D11.release(oldSrv);
                        D3D11.release(oldUav);
                        D3D11.release(oldBuf);
                        visible[i] = rawBuffer(stack, capacity * 4L, D3D11_BIND_SHADER_RESOURCE | D3D11_BIND_UNORDERED_ACCESS, 0, "hi-z visibility");
                        visibleUav[i] = rawUav(stack, visible[i], capacity * 4L);
                        visibleSrv[i] = rawSrv(stack, visible[i], capacity * 4L);
                        clearUav(visibleUav[i]);
                    }
                    visibleCapacity = capacity;
                    invalidateVisible = false;
                }
            }
            if (invalidateVisible) {
                invalidateVisible = false;
                clearUav(visibleUav[1 - current]);
            }
            clearUav(visibleUav[current]);
            return true;
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsHiz += FFI.callCount - c0;
        }
    }

    boolean phaseA(int slot, long sectionsInSrv, long tableSrv, long metaSrv, int sectionCount, int maxInstances,
                   int buckets, int[] bucketStarts, int[] bucketQuads, boolean visLayout, boolean faceCull, float[] fog) {
        long c0 = FFI.callCount;
        try {
            Slot s = slots[slot];
            ensureSlot(s, maxInstances, buckets);
            long ctx = device.context();
            long tSub = device.gpuTimers.beginSub();
            if (buckets <= MAX_GPU_INIT_BUCKETS) {
                initArgsGpu(ctx, s.args1Uav, s.args2Uav, buckets, bucketStarts, bucketQuads);
            } else {
                writeArgs(s.args1, buckets, bucketStarts, bucketQuads);
                writeArgs(s.args2, buckets, bucketStarts, bucketQuads);
            }
            int flags = (visLayout ? 0x40000000 : 0) | (faceCull ? 0x10000000 : 0);
            writeCullConstants(currentViewProj, currentBlock, currentOffset, sectionCount, flags, fog);
            FFI.callV(fnCSSetShader, ctx, phaseAShader, NULL, 0);
            memPutAddress(scratch, cullConstants);
            FFI.callV(fnCSSetCB, ctx, 0, 1, scratch);
            memPutAddress(scratch, sectionsInSrv);
            memPutAddress(scratch + 8, tableSrv);
            memPutAddress(scratch + 16, metaSrv);
            memPutAddress(scratch + 24, visibleSrv[1 - current]);
            FFI.callV(fnCSSetSRV, ctx, 0, 4, scratch);
            memPutAddress(scratch, s.out1Uav);
            memPutAddress(scratch + 8, s.args1Uav);
            memPutAddress(scratch + 16, s.drawnUav);
            FFI.callV(fnCSSetUAV, ctx, 0, 3, scratch, NULL);
            FFI.callV(fnDispatch, ctx, (sectionCount + 63) / 64, 1, 1);
            FFI.callV(fnCSSetUAV, ctx, 0, 3, scratchZero, NULL);
            FFI.callV(fnCSSetSRV, ctx, 0, 4, scratchZero);
            device.gpuTimers.endSub("HiZ phase A", tSub);
            return true;
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsHiz += FFI.callCount - c0;
        }
    }

    boolean buildPyramid(D3D11Texture depth) {
        try {
            buildPyramidFrom(depth);
            return true;
        } catch (RuntimeException e) {
            fail(e);
            return false;
        }
    }

    boolean phaseB(int slot, long sectionsInSrv, long tableSrv, long metaSrv, int sectionCount,
                   boolean visLayout, boolean faceCull, float[] fog) {
        long c0 = FFI.callCount;
        try {
            Slot s = slots[slot];
            long ctx = device.context();
            long tSub = device.gpuTimers.beginSub();
            int flags = 0x80000000 | (visLayout ? 0x40000000 : 0) | (faceCull ? 0x10000000 : 0);
            writeCullConstants(currentViewProj, currentBlock, currentOffset, sectionCount, flags, fog);
            FFI.callV(fnCSSetShader, ctx, phaseBShader, NULL, 0);
            memPutAddress(scratch, cullConstants);
            FFI.callV(fnCSSetCB, ctx, 0, 1, scratch);
            memPutAddress(scratch, sectionsInSrv);
            memPutAddress(scratch + 8, tableSrv);
            memPutAddress(scratch + 16, pyramidSrv);
            memPutAddress(scratch + 24, s.drawnSrv);
            memPutAddress(scratch + 32, metaSrv);
            FFI.callV(fnCSSetSRV, ctx, 0, 5, scratch);
            memPutAddress(scratch, s.out2Uav);
            memPutAddress(scratch + 8, s.args2Uav);
            memPutAddress(scratch + 16, visibleUav[current]);
            FFI.callV(fnCSSetUAV, ctx, 0, 3, scratch, NULL);
            FFI.callV(fnDispatch, ctx, (sectionCount + 63) / 64, 1, 1);
            FFI.callV(fnCSSetUAV, ctx, 0, 3, scratchZero, NULL);
            FFI.callV(fnCSSetSRV, ctx, 0, 5, scratchZero);
            device.gpuTimers.endSub("HiZ phase B", tSub);
            return true;
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsHiz += FFI.callCount - c0;
        }
    }

    boolean phaseBOnePass(int slot, long sectionsInSrv, long tableSrv, long metaSrv, int sectionCount, int maxInstances,
                          int buckets, int[] bucketStarts, int[] bucketQuads, boolean visLayout, boolean faceCull, float[] fog) {
        long c0 = FFI.callCount;
        try {
            Slot s = slots[slot];
            ensureSlot(s, maxInstances, buckets);
            long ctx = device.context();
            long tSub = device.gpuTimers.beginSub();
            if (buckets <= MAX_GPU_INIT_BUCKETS) {
                initArgsGpu(ctx, s.args2Uav, NULL, buckets, bucketStarts, bucketQuads);
            } else {
                writeArgs(s.args2, buckets, bucketStarts, bucketQuads);
            }
            int flags = 0x80000000 | 0x20000000 | (visLayout ? 0x40000000 : 0) | (faceCull ? 0x10000000 : 0);
            writeCullConstants(currentViewProj, currentBlock, currentOffset, sectionCount, flags, fog);
            FFI.callV(fnCSSetShader, ctx, phaseBShader, NULL, 0);
            memPutAddress(scratch, cullConstants);
            FFI.callV(fnCSSetCB, ctx, 0, 1, scratch);
            memPutAddress(scratch, sectionsInSrv);
            memPutAddress(scratch + 8, tableSrv);
            memPutAddress(scratch + 16, pyramidSrv);
            memPutAddress(scratch + 24, s.drawnSrv);
            memPutAddress(scratch + 32, metaSrv);
            FFI.callV(fnCSSetSRV, ctx, 0, 5, scratch);
            memPutAddress(scratch, s.out2Uav);
            memPutAddress(scratch + 8, s.args2Uav);
            memPutAddress(scratch + 16, visibleUav[current]);
            FFI.callV(fnCSSetUAV, ctx, 0, 3, scratch, NULL);
            FFI.callV(fnDispatch, ctx, (sectionCount + 63) / 64, 1, 1);
            FFI.callV(fnCSSetUAV, ctx, 0, 3, scratchZero, NULL);
            FFI.callV(fnCSSetSRV, ctx, 0, 5, scratchZero);
            device.gpuTimers.endSub("HiZ phase B", tSub);
            return true;
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsHiz += FFI.callCount - c0;
        }
    }

    void endTwoPass() {
        current = 1 - current;
    }

    long firstInstances(int slot) { return slots[slot].out1; }
    long firstArguments(int slot) { return slots[slot].args1; }
    long secondInstances(int slot) { return slots[slot].out2; }
    long secondArguments(int slot) { return slots[slot].args2; }

    private void ensureSlot(Slot s, int instances, int buckets) {
        if (s.instanceCapacity >= instances && s.bucketCapacity >= buckets) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (s.instanceCapacity < instances) {
                long[] old = new long[]{s.out1Uav, s.out1, s.out2Uav, s.out2, s.drawnSrv, s.drawnUav, s.drawn};
                s.out1Uav = s.out1 = s.out2Uav = s.out2 = s.drawnSrv = s.drawnUav = s.drawn = NULL;
                s.instanceCapacity = 0;
                for (long v : old) D3D11.release(v);
                int capacity = Math.max(4096, Integer.highestOneBit(Math.max(1, instances - 1)) << 1);
                int bind = D3D11_BIND_VERTEX_BUFFER | D3D11_BIND_UNORDERED_ACCESS;
                s.out1 = rawBuffer(stack, capacity * 16L, bind, 0, "hi-z phase A instances");
                s.out1Uav = rawUav(stack, s.out1, capacity * 16L);
                s.out2 = rawBuffer(stack, capacity * 16L, bind, 0, "hi-z phase B instances");
                s.out2Uav = rawUav(stack, s.out2, capacity * 16L);
                s.drawn = rawBuffer(stack, capacity * 4L, D3D11_BIND_SHADER_RESOURCE | D3D11_BIND_UNORDERED_ACCESS, 0, "hi-z drawn flags");
                s.drawnUav = rawUav(stack, s.drawn, capacity * 4L);
                s.drawnSrv = rawSrv(stack, s.drawn, capacity * 4L);
                s.instanceCapacity = capacity;
            }
            if (s.bucketCapacity < buckets) {
                long[] old = new long[]{s.args1Uav, s.args1, s.args2Uav, s.args2};
                s.args1Uav = s.args1 = s.args2Uav = s.args2 = NULL;
                s.bucketCapacity = 0;
                for (long v : old) D3D11.release(v);
                int capacity = Math.max(256, Integer.highestOneBit(Math.max(1, buckets - 1)) << 1);
                s.args1 = rawBuffer(stack, capacity * 20L, D3D11_BIND_UNORDERED_ACCESS, D3D11_RESOURCE_MISC_DRAWINDIRECT_ARGS, "hi-z phase A args");
                s.args1Uav = rawUav(stack, s.args1, capacity * 20L);
                s.args2 = rawBuffer(stack, capacity * 20L, D3D11_BIND_UNORDERED_ACCESS, D3D11_RESOURCE_MISC_DRAWINDIRECT_ARGS, "hi-z phase B args");
                s.args2Uav = rawUav(stack, s.args2, capacity * 20L);
                s.bucketCapacity = capacity;
            }
        }
    }

    private void initArgsGpu(long ctx, long uav1, long uav2, int buckets, int[] bucketStarts, int[] bucketQuads) {
        check(FFI.callI(fnMap, ctx, initArgsConstants, 0, D3D11_MAP_WRITE_DISCARD, 0, scratchMap), "Map(hi-z initArgs)");
        long dst = memGetAddress(scratchMap);
        memPutInt(dst, buckets);
        memPutInt(dst + 4, uav2 != NULL ? 1 : 0);
        memPutInt(dst + 8, 0);
        memPutInt(dst + 12, 0);
        long pairDst = dst + 16;
        int pairs = (buckets + 1) >>> 1;
        for (int i = 0; i < pairs; i++) {
            int b0 = i << 1;
            int b1 = b0 + 1;
            long o = pairDst + (long) i * 16;
            memPutInt(o, bucketQuads[b0] * 6);
            memPutInt(o + 4, bucketStarts[b0]);
            if (b1 < buckets) {
                memPutInt(o + 8, bucketQuads[b1] * 6);
                memPutInt(o + 12, bucketStarts[b1]);
            } else {
                memPutInt(o + 8, 0);
                memPutInt(o + 12, 0);
            }
        }
        FFI.callV(fnUnmap, ctx, initArgsConstants, 0);

        FFI.callV(fnCSSetShader, ctx, initArgsShader, NULL, 0);
        memPutAddress(scratch, initArgsConstants);
        FFI.callV(fnCSSetCB, ctx, 0, 1, scratch);
        memPutAddress(scratch, uav1);
        memPutAddress(scratch + 8, uav2);
        FFI.callV(fnCSSetUAV, ctx, 0, 2, scratch, NULL);
        FFI.callV(fnDispatch, ctx, 1, 1, 1);
    }

    private void writeArgs(long buffer, int buckets, int[] bucketStarts, int[] bucketQuads) {
        int needed = buckets * 20 + 256;
        if (argsScratchBytes < needed) {
            nmemFree(argsScratch);
            argsScratchBytes = Math.max(needed, argsScratchBytes * 2);
            argsScratch = nmemAlloc(argsScratchBytes);
        }
        long args = argsScratch;
        for (int b = 0; b < buckets; b++) {
            long o = args + (long) b * 20;
            memPutInt(o, bucketQuads[b] * 6);
            memPutInt(o + 4, 0);
            memPutInt(o + 8, 0);
            memPutInt(o + 12, 0);
            memPutInt(o + 16, bucketStarts[b]);
        }
        memPutInt(scratchBox, 0);
        memPutInt(scratchBox + 4, 0);
        memPutInt(scratchBox + 8, 0);
        memPutInt(scratchBox + 12, buckets * 20);
        memPutInt(scratchBox + 16, 1);
        memPutInt(scratchBox + 20, 1);
        FFI.callV(fnUpdateSubresource, device.context(), buffer, 0, scratchBox, args, 0, 0);
    }

    private void writeCullConstants(float[] viewProj, int[] block, float[] offset, int sections, int flags, float[] fog) {
        long c = scratchCullCb;
        for (int i = 0; i < 16; i++) memPutFloat(c + (long) i * 4, viewProj[i]);
        memPutInt(c + 64, block[0]);
        memPutInt(c + 68, block[1]);
        memPutInt(c + 72, block[2]);
        memPutInt(c + 76, 0);
        memPutFloat(c + 80, offset[0]);
        memPutFloat(c + 84, offset[1]);
        memPutFloat(c + 88, offset[2]);
        memPutFloat(c + 92, 0f);
        memPutInt(c + 96, sections);
        memPutInt(c + 100, pyramidMips | flags);
        memPutInt(c + 104, sourceWidth);
        memPutInt(c + 108, sourceHeight);
        if (fog != null) {
            memPutFloat(c + 112, 1.0f);
            memPutFloat(c + 116, fog[1]);
            memPutFloat(c + 120, fog[2]);
            memPutFloat(c + 124, fog[3]);
        } else {
            memPutFloat(c + 112, 0.0f);
            memPutFloat(c + 116, 0.0f);
            memPutFloat(c + 120, 0.0f);
            memPutFloat(c + 124, 0.0f);
        }
        writeConstants(cullConstants, c, 128);
    }

    private void clearUav(long uav) {
        FFI.callV(fnClearUavUint, device.context(), uav, scratchZero);
    }

    private long rawSrv(MemoryStack stack, long buffer, long bytes) {
        ByteBuffer desc = stack.calloc(8, 40);
        desc.putInt(0, DXGI_FORMAT_R32_TYPELESS).putInt(4, D3D11_SRV_DIMENSION_BUFFEREX).putInt(8, 0)
                .putInt(12, (int) (bytes / 4)).putInt(16, D3D11_BUFFEREX_SRV_FLAG_RAW);
        PointerBuffer p = stack.callocPointer(1);
        check(FFI.com(device.device(), ID3D11Device_CreateShaderResourceView, "ipppp", buffer, memAddress(desc), memAddress(p)), "CreateShaderResourceView(raw)");
        return p.get(0);
    }

    void record(D3D11RenderPass pass, ByteBuffer frameHeader) {
        if (!ENABLED || failed) return;
        GpuBufferSlice projection = pass.uniforms.get("Projection");
        GpuBufferSlice globals = pass.uniforms.get("Globals");
        if (projection == null || globals == null) return;
        D3D11Buffer p = (D3D11Buffer) projection.buffer(), g = (D3D11Buffer) globals.buffer();
        if (p.cpu == null || g.cpu == null) return;
        long proj = memAddress(p.cpu) + projection.offset();
        long view = memAddress(frameHeader);
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                float sum = 0;
                for (int k = 0; k < 4; k++) sum += memGetFloat(proj + (k * 4L + row) * 4) * memGetFloat(view + (col * 4L + k) * 4);
                currentViewProj[col * 4 + row] = sum;
            }
        }
        long glob = memAddress(g.cpu) + globals.offset();
        for (int i = 0; i < 3; i++) {
            currentBlock[i] = memGetInt(glob + i * 4L);
            currentOffset[i] = memGetFloat(glob + 16 + i * 4L);
        }
    }

    private void buildPyramidFrom(D3D11Texture depth) {
        long c0 = FFI.callCount;
        try {
            ensureShaders();
            int width = depth.getWidth(0), height = depth.getHeight(0);
            ensurePyramid(width, height);
            ensureDepthView(depth);
            long ctx = device.context();
            long tSub = device.gpuTimers.beginSub();
            FFI.callV(fnOMSetRenderTargets, ctx, 0, NULL, NULL);
            device.invalidateEncoderVisState(false);
            memPutAddress(scratch, downsampleConstants);
            FFI.callV(fnCSSetCB, ctx, 0, 1, scratch);

            int srcW = width, srcH = height;
            int mip = 0;
            while (mip < pyramidMips) {
                int remaining = pyramidMips - mip;
                long source = mip == 0 ? depthSrv : mipSrvs[mip - 1];
                int dstW = Math.max(1, (srcW + 1) >> 1);
                int dstH = Math.max(1, (srcH + 1) >> 1);
                if (srcW <= 64 && srcH <= 64 && remaining <= 6) {
                    writeDownsampleConstants(srcW, srcH, dstW, dstH, remaining);
                    FFI.callV(fnCSSetShader, ctx, downsampleTail6Shader, NULL, 0);
                    memPutAddress(scratch, source);
                    FFI.callV(fnCSSetSRV, ctx, 0, 1, scratch);
                    for (int i = 0; i < remaining; i++) memPutAddress(scratch + (long) i * 8, mipUavs[mip + i]);
                    FFI.callV(fnCSSetUAV, ctx, 0, remaining, scratch, NULL);
                    FFI.callV(fnDispatch, ctx, 1, 1, 1);
                    FFI.callV(fnCSSetUAV, ctx, 0, remaining, scratchZero, NULL);
                    break;
                }
                int batch = Math.min(5, remaining);
                writeDownsampleConstants(srcW, srcH, dstW, dstH, batch);
                FFI.callV(fnCSSetShader, ctx, downsample5Shader, NULL, 0);
                memPutAddress(scratch, source);
                FFI.callV(fnCSSetSRV, ctx, 0, 1, scratch);
                for (int i = 0; i < batch; i++) memPutAddress(scratch + (long) i * 8, mipUavs[mip + i]);
                FFI.callV(fnCSSetUAV, ctx, 0, batch, scratch, NULL);
                FFI.callV(fnDispatch, ctx, (dstW + 15) / 16, (dstH + 15) / 16, 1);
                FFI.callV(fnCSSetUAV, ctx, 0, batch, scratchZero, NULL);
                mip += batch;
                srcW = Math.max(1, (pyramidWidth + (1 << (mip - 1)) - 1) >> (mip - 1));
                srcH = Math.max(1, (pyramidHeight + (1 << (mip - 1)) - 1) >> (mip - 1));
            }
            FFI.callV(fnCSSetSRV, ctx, 0, 1, scratchZero);
            device.gpuTimers.endSub("HiZ pyramid", tSub);
        } finally {
            dev.dx11mod.FrameStats.callsHiz += FFI.callCount - c0;
        }
    }

    private void fail(RuntimeException e) {
        failed = true;
        DX11Mod.LOGGER.warn("Hi-Z culling disabled: {}", e.toString());
    }

    private void ensureShaders() {
        ensureVtable(device.context());
        if (downsample5Shader != NULL) return;
        try {
            downsample5Shader = createComputeShader(ShaderCompiler.compileHlsl("dx11mod_hiz_downsample5", HiZShaders.DOWNSAMPLE_5_HLSL, "main", "cs_5_0"));
            downsampleTail6Shader = createComputeShader(ShaderCompiler.compileHlsl("dx11mod_hiz_downsample_tail6", HiZShaders.DOWNSAMPLE_TAIL6_HLSL, "main", "cs_5_0"));
            initArgsShader = createComputeShader(ShaderCompiler.compileHlsl("dx11mod_hiz_init_args", HiZShaders.INIT_ARGS_HLSL, "main", "cs_5_0"));
            phaseAShader = createComputeShader(ShaderCompiler.compileHlsl("dx11mod_hiz_phase_a_sec", HiZShaders.PHASE_A_HLSL, "main", "cs_5_0"));
            phaseBShader = createComputeShader(ShaderCompiler.compileHlsl("dx11mod_hiz_phase_b_sec", HiZShaders.PHASE_B_HLSL, "main", "cs_5_0"));
        } catch (ShaderCompiler.CompileException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
        downsampleConstants = createDynamicConstants(32);
        cullConstants = createDynamicConstants(128);
        initArgsConstants = createDynamicConstants(16 + (MAX_GPU_INIT_BUCKETS / 2) * 16);
    }

    private long createComputeShader(ByteBuffer bytecode) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateComputeShader, "ippppp", memAddress(bytecode), bytecode.remaining(), NULL, memAddress(p)), "CreateComputeShader");
            return p.get(0);
        }
    }

    private long createDynamicConstants(int bytes) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 24);
            desc.putInt(0, Math.max(16, bytes)).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, D3D11_BIND_CONSTANT_BUFFER).putInt(12, D3D11_CPU_ACCESS_WRITE);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(hi-z constants)");
            return p.get(0);
        }
    }

    private void writeConstants4Ints(long buffer, int a, int b, int c, int d) {
        memPutInt(scratchInts, a);
        memPutInt(scratchInts + 4, b);
        memPutInt(scratchInts + 8, c);
        memPutInt(scratchInts + 12, d);
        writeConstants(buffer, scratchInts, 16);
    }

    private void writeDownsampleConstants(int srcW, int srcH, int dstW, int dstH, int batchMips) {
        memPutInt(scratchInts, srcW);
        memPutInt(scratchInts + 4, srcH);
        memPutInt(scratchInts + 8, dstW);
        memPutInt(scratchInts + 12, dstH);
        memPutInt(scratchInts + 16, batchMips);
        memPutInt(scratchInts + 20, 0);
        memPutInt(scratchInts + 24, 0);
        memPutInt(scratchInts + 28, 0);
        writeConstants(downsampleConstants, scratchInts, 32);
    }

    private void writeConstants(long buffer, long srcAddr, long bytes) {
        long ctx = device.context();
        check(FFI.callI(fnMap, ctx, buffer, 0, D3D11_MAP_WRITE_DISCARD, 0, scratchMap), "Map(hi-z constants)");
        memCopy(srcAddr, memGetAddress(scratchMap), bytes);
        FFI.callV(fnUnmap, ctx, buffer, 0);
    }

    private void ensurePyramid(int width, int height) {
        if (pyramid != NULL && width == sourceWidth && height == sourceHeight) return;
        releasePyramid();
        sourceWidth = width;
        sourceHeight = height;
        pyramidWidth = Math.max(1, (width + 1) / 2);
        pyramidHeight = Math.max(1, (height + 1) / 2);
        int mips = 1;
        for (int w = pyramidWidth, h = pyramidHeight; w > 1 || h > 1; mips++) {
            w = Math.max(1, (w + 1) / 2);
            h = Math.max(1, (h + 1) / 2);
        }
        pyramidMips = mips;
        int textureWidth = Integer.highestOneBit(pyramidWidth - 1) << 1, textureHeight = Integer.highestOneBit(pyramidHeight - 1) << 1;
        textureWidth = Math.max(1, pyramidWidth == 1 ? 1 : textureWidth);
        textureHeight = Math.max(1, pyramidHeight == 1 ? 1 : textureHeight);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 44);
            desc.putInt(0, textureWidth).putInt(4, textureHeight).putInt(8, mips).putInt(12, 1).putInt(16, DXGI_FORMAT_R32_FLOAT)
                    .putInt(20, 1).putInt(24, 0).putInt(28, D3D11_USAGE_DEFAULT).putInt(32, D3D11_BIND_SHADER_RESOURCE | D3D11_BIND_UNORDERED_ACCESS);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateTexture2D, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateTexture2D(hi-z)");
            pyramid = p.get(0);
            mipSrvs = new long[mips];
            mipUavs = new long[mips];
            for (int mip = 0; mip < mips; mip++) {
                mipSrvs[mip] = textureView(stack, pyramid, DXGI_FORMAT_R32_FLOAT, mip, 1);
                ByteBuffer uav = stack.calloc(4, 24);
                uav.putInt(0, DXGI_FORMAT_R32_FLOAT).putInt(4, D3D11_UAV_DIMENSION_TEXTURE2D).putInt(8, mip);
                check(FFI.com(device.device(), ID3D11Device_CreateUnorderedAccessView, "ipppp", pyramid, memAddress(uav), memAddress(p)), "CreateUnorderedAccessView(hi-z)");
                mipUavs[mip] = p.get(0);
            }
            pyramidSrv = textureView(stack, pyramid, DXGI_FORMAT_R32_FLOAT, 0, mips);
        }
    }

    private long textureView(MemoryStack stack, long texture, int format, int firstMip, int mips) {
        ByteBuffer desc = stack.calloc(4, 24);
        desc.putInt(0, format).putInt(4, D3D11_SRV_DIMENSION_TEXTURE2D).putInt(8, firstMip).putInt(12, mips);
        PointerBuffer p = stack.callocPointer(1);
        check(FFI.com(device.device(), ID3D11Device_CreateShaderResourceView, "ipppp", texture, memAddress(desc), memAddress(p)), "CreateShaderResourceView(hi-z)");
        return p.get(0);
    }

    private void ensureDepthView(D3D11Texture depth) {
        if (depthResource == depth.resource && depthSrv != NULL) return;
        long oldSrv = depthSrv;
        depthSrv = NULL;
        depthResource = NULL;
        D3D11.release(oldSrv);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            depthSrv = textureView(stack, depth.resource, DXGI_FORMAT_R32_FLOAT, 0, 1);
        }
        depthResource = depth.resource;
    }

    private long rawBuffer(MemoryStack stack, long bytes, int bind, int extraMisc, String what) {
        ByteBuffer desc = stack.calloc(4, 24);
        desc.putInt(0, (int) bytes).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, bind).putInt(12, 0)
                .putInt(16, D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS | extraMisc);
        PointerBuffer p = stack.callocPointer(1);
        check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(" + what + ")");
        return p.get(0);
    }

    private long rawUav(MemoryStack stack, long buffer, long bytes) {
        ByteBuffer desc = stack.calloc(4, 24);
        desc.putInt(0, DXGI_FORMAT_R32_TYPELESS).putInt(4, D3D11_UAV_DIMENSION_BUFFER).putInt(8, 0)
                .putInt(12, (int) (bytes / 4)).putInt(16, D3D11_BUFFER_UAV_FLAG_RAW);
        PointerBuffer p = stack.callocPointer(1);
        check(FFI.com(device.device(), ID3D11Device_CreateUnorderedAccessView, "ipppp", buffer, memAddress(desc), memAddress(p)), "CreateUnorderedAccessView(raw)");
        return p.get(0);
    }

    private void releasePyramid() {
        for (long v : mipSrvs) D3D11.release(v);
        for (long v : mipUavs) D3D11.release(v);
        mipSrvs = mipUavs = new long[0];
        D3D11.release(pyramidSrv);
        D3D11.release(pyramid);
        pyramidSrv = pyramid = NULL;
    }

    void close() {
        releasePyramid();
        D3D11.release(depthSrv);
        D3D11.release(downsampleConstants);
        D3D11.release(cullConstants);
        D3D11.release(downsample5Shader);
        D3D11.release(downsampleTail6Shader);
        D3D11.release(initArgsShader);
        D3D11.release(phaseAShader);
        D3D11.release(phaseBShader);
        D3D11.release(initArgsConstants);
        for (Slot s : slots) {
            for (long v : new long[]{s.out1Uav, s.out1, s.args1Uav, s.args1, s.out2Uav, s.out2, s.args2Uav, s.args2, s.drawnSrv, s.drawnUav, s.drawn}) {
                D3D11.release(v);
            }
        }
        for (int i = 0; i < 2; i++) {
            D3D11.release(visibleSrv[i]);
            D3D11.release(visibleUav[i]);
            D3D11.release(visible[i]);
        }
        nmemFree(scratch);
        if (argsScratch != NULL) {
            nmemFree(argsScratch);
            argsScratch = NULL;
        }
    }
}
