package dev.dx11mod.backend;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.dx11mod.api.*;
import dev.dx11mod.d3d.D3D11;
import dev.dx11mod.d3d.FFI;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.Function;
import java.util.function.ToIntFunction;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

final class D3D11GpuBridge implements Dx11Gpu {
    private final D3D11Device device;

    D3D11GpuBridge(D3D11Device device) {
        this.device = device;
    }

    @Override public String adapterName() { return device.swapchain().adapterName(); }
    @Override public String vendor() { return device.getVendor(); }
    @Override public String renderer() { return device.getRenderer(); }
    @Override public long dedicatedVideoMemoryBytes() { return device.swapchain().dedicatedVideoMemory(); }
    @Override public int featureLevel() { return device.swapchain().featureLevel(); }
    @Override public int backBufferWidth() { return device.swapchain().width(); }
    @Override public int backBufferHeight() { return device.swapchain().height(); }
    @Override public long nativeDevice() { return device.device(); }
    @Override public long nativeContext() { return device.context(); }
    @Override public long nativeContext1() { return device.context1; }

    @Override
    public Dx11TextureResource createTexture(Dx11TextureDesc desc) {
        return new BridgeTexture(device, desc);
    }

    @Override
    public Dx11BufferResource createBuffer(Dx11BufferDesc desc) {
        return new BridgeBuffer(device, desc);
    }

    @Override
    public long createSampler(int filter, int addressU, int addressV, int addressW, int comparisonFunc, int maxAnisotropy, float maxLod) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 52);
            desc.putInt(0, filter).putInt(4, addressU).putInt(8, addressV).putInt(12, addressW)
                .putInt(20, Math.max(1, maxAnisotropy))
                .putInt(24, comparisonFunc != 0 ? comparisonFunc : D3D11_COMPARISON_ALWAYS)
                .putFloat(48, maxLod);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateSamplerState, "ippp", memAddress(desc), memAddress(p)), "CreateSamplerState(api)");
            return p.get(0);
        }
    }

    @Override
    public long createBlendState(boolean enabled, int srcBlend, int dstBlend, int blendOp,
                                 int srcAlpha, int dstAlpha, int blendOpAlpha, int writeMask) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 264);
            int rt = 8;
            desc.putInt(rt, enabled ? 1 : 0)
                .putInt(rt + 4, srcBlend).putInt(rt + 8, dstBlend).putInt(rt + 12, blendOp)
                .putInt(rt + 16, srcAlpha).putInt(rt + 20, dstAlpha).putInt(rt + 24, blendOpAlpha)
                .put(rt + 28, (byte) writeMask);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateBlendState, "ippp", memAddress(desc), memAddress(p)), "CreateBlendState(api)");
            return p.get(0);
        }
    }

    @Override
    public long createIndependentBlendState(boolean[] enabled, int[] srcColor, int[] dstColor, int[] opColor,
                                            int[] srcAlpha, int[] dstAlpha, int[] opAlpha, int[] writeMasks) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 264);
            desc.putInt(4, 1);
            for (int i = 0; i < 8; i++) {
                int rt = 8 + i * 32;
                boolean en = i < enabled.length && enabled[i];
                desc.putInt(rt, en ? 1 : 0)
                    .putInt(rt + 4, i < srcColor.length ? srcColor[i] : D3D11_BLEND_ONE)
                    .putInt(rt + 8, i < dstColor.length ? dstColor[i] : D3D11_BLEND_ZERO)
                    .putInt(rt + 12, i < opColor.length ? opColor[i] : D3D11_BLEND_OP_ADD)
                    .putInt(rt + 16, i < srcAlpha.length ? srcAlpha[i] : D3D11_BLEND_ONE)
                    .putInt(rt + 20, i < dstAlpha.length ? dstAlpha[i] : D3D11_BLEND_ZERO)
                    .putInt(rt + 24, i < opAlpha.length ? opAlpha[i] : D3D11_BLEND_OP_ADD)
                    .put(rt + 28, (byte) (i < writeMasks.length ? writeMasks[i] : 0xF));
            }
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateBlendState, "ippp", memAddress(desc), memAddress(p)), "CreateBlendState(independent)");
            return p.get(0);
        }
    }

    @Override
    public long createDepthStencilState(boolean depthEnable, boolean depthWrite, int depthFunc) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 52);
            desc.putInt(0, depthEnable ? 1 : 0).putInt(4, depthWrite ? 1 : 0).putInt(8, depthFunc);
            desc.put(16, (byte) 0xFF).put(17, (byte) 0xFF);
            for (int face = 20; face <= 36; face += 16) {
                desc.putInt(face, D3D11_STENCIL_OP_KEEP).putInt(face + 4, D3D11_STENCIL_OP_KEEP)
                    .putInt(face + 8, D3D11_STENCIL_OP_KEEP).putInt(face + 12, D3D11_COMPARISON_ALWAYS);
            }
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateDepthStencilState, "ippp", memAddress(desc), memAddress(p)), "CreateDepthStencilState(api)");
            return p.get(0);
        }
    }

    @Override
    public long createRasterizerState(int fillMode, int cullMode, boolean scissorEnable, boolean depthClip) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 40);
            desc.putInt(0, fillMode).putInt(4, cullMode)
                .putInt(24, depthClip ? 1 : 0)
                .putInt(28, scissorEnable ? 1 : 0);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateRasterizerState, "ippp", memAddress(desc), memAddress(p)), "CreateRasterizerState(api)");
            return p.get(0);
        }
    }

    @Override public void addRefNative(long comPointer) { if (comPointer != NULL) FFI.com(comPointer, IUnknown_AddRef, "ip"); }
    @Override public void releaseNative(long comPointer) { release(comPointer); }

    @Override public Dx11ShaderService newShaderCompiler() { return new BridgeShaderService(device); }

    @Override
    public Dx11CompiledProgram compileProgramForFormat(Dx11CompiledProgram base, VertexFormat format) {
        ShaderCompiler.Program program = ((BridgeCompiledProgram) base).program;
        List<String> names = format.getElementAttributeNames();
        List<ShaderCompiler.VertexInput> inputs = new ArrayList<>(program.vertexInputs().size());
        for (ShaderCompiler.VertexInput input : program.vertexInputs()) {
            int index = input.formatIndex() >= 0 || input.formatIndex() == -1 ? names.indexOf(input.name()) : input.formatIndex();
            inputs.add(new ShaderCompiler.VertexInput(input.name(), input.location(), index, input.integer(), input.rawByte()));
        }
        ShaderCompiler.Program rebound = new ShaderCompiler.Program(program.vertexBytecode(), program.pixelBytecode(),
                program.constantBuffers(), program.textures(), inputs, program.compactTerrain(), program.samplers());
        return new BridgeCompiledProgram(rebound, base.looseUniforms(), base.uniformOffsets(), base.uniformBlockSize());
    }

    @Override
    public Dx11PipelineHandle createPipeline(RenderPipeline vanilla, Dx11CompiledProgram program,
                                             long customBlendState, @Nullable Dx11PipelineBinder binder) {
        ShaderCompiler.Program prog = ((BridgeCompiledProgram) program).program;
        D3D11Pipeline pipeline = new D3D11Pipeline(device, vanilla, prog);
        pipeline.compiledApi = program;
        if (customBlendState != NULL) {
            release(pipeline.blendState);
            pipeline.blendState = customBlendState;
            FFI.com(customBlendState, IUnknown_AddRef, "ip");
        }
        pipeline.pack = binder;
        return pipeline;
    }

    @Override
    public Dx11PipelineHandle createVanillaPassWrapper(RenderPipeline vanilla, @Nullable Dx11PipelineBinder binder) {
        D3D11Pipeline compiled = device.getOrCompilePipeline(vanilla);
        if (compiled.program == null) return compiled;
        D3D11Pipeline pipeline = new D3D11Pipeline(device, vanilla, compiled.program);
        pipeline.pack = binder;
        return pipeline;
    }

    @Override
    public Dx11PipelineHandle createSuppressedPipeline(RenderPipeline vanilla) {
        return new D3D11Pipeline(vanilla);
    }

    @Override
    public void drawFullscreenCopy(long srcSrv, long targetRtv, int width, int height, long customBlendState) {
        long ctx = device.context();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FFI.com(ctx, ID3D11DeviceContext_OMSetRenderTargets, "vpipp", 1, memAddress(stack.pointers(targetRtv)), NULL);
            setViewport(0, 0, width, height);
            device.internal.bindFullscreen(ctx, device.internal.copyPixelShader, device.internal.noDepth);
            if (customBlendState != NULL) {
                FFI.com(ctx, ID3D11DeviceContext_OMSetBlendState, "vpppi", customBlendState, NULL, 0xFFFFFFFFL);
            }
            FFI.com(ctx, ID3D11DeviceContext_PSSetShaderResources, "vpiip", 0, 1, memAddress(stack.pointers(srcSrv)));
            FFI.com(ctx, ID3D11DeviceContext_Draw, "vpii", 3, 0);
            FFI.com(ctx, ID3D11DeviceContext_OMSetRenderTargets, "vpipp", 0, NULL, NULL);
            FFI.com(ctx, ID3D11DeviceContext_PSSetShaderResources, "vpiip", 0, 1, memAddress(stack.pointers(NULL)));
        }
    }

    @Override
    public void drawHandDepthMerge(long baseDepthSrv, long handDepthSrv, long targetRtv, int width, int height) {
        long ctx = device.context();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            setViewport(0, 0, width, height);
            device.internal.bindFullscreen(ctx, device.internal.handDepthPixelShader, device.internal.noDepth);
            FFI.com(ctx, ID3D11DeviceContext_OMSetRenderTargets, "vpipp", 1, memAddress(stack.pointers(targetRtv)), NULL);
            FFI.com(ctx, ID3D11DeviceContext_PSSetShaderResources, "vpiip", 0, 2, memAddress(stack.pointers(baseDepthSrv, handDepthSrv)));
            FFI.com(ctx, ID3D11DeviceContext_Draw, "vpii", 3, 0);
            FFI.com(ctx, ID3D11DeviceContext_OMSetRenderTargets, "vpipp", 0, NULL, NULL);
            FFI.com(ctx, ID3D11DeviceContext_PSSetShaderResources, "vpiip", 0, 2, memAddress(stack.callocPointer(2)));
        }
    }

    @Override public void invalidateEncoderState() { device.invalidateEncoderState(); }

    @Override
    public void rebindMainRenderTarget() {
        RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        if (main == null || !(main.getColorTextureView() instanceof D3D11TextureView color)) return;
        long dsv = main.getDepthTextureView() instanceof D3D11TextureView depth ? depth.texture().depthStencilView(0) : NULL;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FFI.com(device.context(), ID3D11DeviceContext_OMSetRenderTargets, "vpipp", 1, memAddress(stack.pointers(color.texture().renderTargetView(0))), dsv);
        }
    }

    @Override
    public void setFullscreenState() {
        device.internal.bindFullscreen(device.context(), NULL, device.internal.noDepth);
        FFI.com(device.context(), ID3D11DeviceContext_OMSetBlendState, "vpppi", NULL, NULL, -1);
    }

    @Override
    public void setRenderTargets(long[] rtvs, long dsv) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (rtvs.length == 0) {
                FFI.com(device.context(), ID3D11DeviceContext_OMSetRenderTargets, "vpipp", 0, NULL, dsv);
            } else {
                PointerBuffer p = stack.mallocPointer(rtvs.length);
                for (int i = 0; i < rtvs.length; i++) p.put(i, rtvs[i]);
                FFI.com(device.context(), ID3D11DeviceContext_OMSetRenderTargets, "vpipp", rtvs.length, memAddress(p), dsv);
            }
        }
    }

    @Override
    public void clearRtv(long rtv, float r, float g, float b, float a) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FFI.com(device.context(), ID3D11DeviceContext_ClearRenderTargetView, "vppp", rtv, memAddress(stack.floats(r, g, b, a)));
        }
    }

    @Override
    public void clearDsv(long dsv, int clearFlags, float depth, int stencil) {
        FFI.com(device.context(), ID3D11DeviceContext_ClearDepthStencilView, "vppifi", dsv, clearFlags, FFI.f(depth), stencil);
    }

    @Override
    public void setViewport(float x, float y, float width, float height) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer vp = stack.calloc(4, 24);
            vp.putFloat(0, x).putFloat(4, y).putFloat(8, width).putFloat(12, height).putFloat(16, 0f).putFloat(20, 1f);
            FFI.com(device.context(), ID3D11DeviceContext_RSSetViewports, "vpip", 1, memAddress(vp));
        }
    }

    @Override
    public void setScissor(int left, int top, int right, int bottom) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer rect = stack.calloc(4, 16);
            rect.putInt(0, left).putInt(4, top).putInt(8, right).putInt(12, bottom);
            FFI.com(device.context(), ID3D11DeviceContext_RSSetScissorRects, "vpip", 1, memAddress(rect));
        }
    }

    @Override
    public void setGraphicsShaders(long vertexShader, long pixelShader, long geometryShader, long inputLayout) {
        long ctx = device.context();
        FFI.com(ctx, ID3D11DeviceContext_IASetInputLayout, "vpp", inputLayout);
        FFI.com(ctx, ID3D11DeviceContext_VSSetShader, "vpppi", vertexShader, NULL, 0);
        FFI.com(ctx, ID3D11DeviceContext_PSSetShader, "vpppi", pixelShader, NULL, 0);
        if (geometryShader != NULL) FFI.com(ctx, ID3D11DeviceContext_GSSetShader, "vpppi", geometryShader, NULL, 0);
    }

    @Override
    public void setBlendState(long blendState, float r, float g, float b, float a, int sampleMask) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FFI.com(device.context(), ID3D11DeviceContext_OMSetBlendState, "vpppi", blendState, memAddress(stack.floats(r, g, b, a)), sampleMask);
        }
    }

    @Override
    public void setDepthStencilState(long depthStencilState, int stencilRef) {
        FFI.com(device.context(), ID3D11DeviceContext_OMSetDepthStencilState, "vppi", depthStencilState, stencilRef);
    }

    @Override
    public void setRasterizerState(long rasterizerState) {
        FFI.com(device.context(), ID3D11DeviceContext_RSSetState, "vpp", rasterizerState);
    }

    @Override
    public void setTopology(int d3dTopology) {
        FFI.com(device.context(), ID3D11DeviceContext_IASetPrimitiveTopology, "vpi", d3dTopology);
    }

    @Override
    public void setVertexBuffer(int slot, long nativeBuffer, int stride, int offset) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FFI.com(device.context(), ID3D11DeviceContext_IASetVertexBuffers, "vpiippp",
                    slot, 1, memAddress(stack.pointers(nativeBuffer)), memAddress(stack.ints(stride)), memAddress(stack.ints(offset)));
        }
    }

    @Override
    public void setIndexBuffer(long nativeBuffer, int dxgiFormat, int offset) {
        FFI.com(device.context(), ID3D11DeviceContext_IASetIndexBuffer, "vppii", nativeBuffer, dxgiFormat, offset);
    }

    private void bindPtrs(int vtableId, int start, long[] ptrs) {
        if (ptrs.length == 0) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pb = stack.mallocPointer(ptrs.length);
            for (int i = 0; i < ptrs.length; i++) pb.put(i, ptrs[i]);
            FFI.com(device.context(), vtableId, "vpiip", start, ptrs.length, memAddress(pb));
        }
    }

    @Override public void bindVsConstantBuffers(int startSlot, long[] buffers) { bindPtrs(ID3D11DeviceContext_VSSetConstantBuffers, startSlot, buffers); }
    @Override public void bindPsConstantBuffers(int startSlot, long[] buffers) { bindPtrs(ID3D11DeviceContext_PSSetConstantBuffers, startSlot, buffers); }
    @Override public void bindVsShaderResources(int startSlot, long[] srvs) { bindPtrs(ID3D11DeviceContext_VSSetShaderResources, startSlot, srvs); }
    @Override public void bindPsShaderResources(int startSlot, long[] srvs) { bindPtrs(ID3D11DeviceContext_PSSetShaderResources, startSlot, srvs); }
    @Override public void bindVsSamplers(int startSlot, long[] samplers) { bindPtrs(ID3D11DeviceContext_VSSetSamplers, startSlot, samplers); }
    @Override public void bindPsSamplers(int startSlot, long[] samplers) { bindPtrs(ID3D11DeviceContext_PSSetSamplers, startSlot, samplers); }

    @Override public void drawFullscreenTriangle() { FFI.com(device.context(), ID3D11DeviceContext_Draw, "vpii", 3, 0); }
    @Override public void draw(int vertexCount, int startVertex) { FFI.com(device.context(), ID3D11DeviceContext_Draw, "vpii", vertexCount, startVertex); }
    @Override public void drawIndexed(int indexCount, int startIndex, int baseVertex) { FFI.com(device.context(), ID3D11DeviceContext_DrawIndexed, "vpiii", indexCount, startIndex, baseVertex); }

    @Override
    public void setComputeShader(@Nullable Dx11ComputeShader shader) {
        FFI.com(device.context(), ID3D11DeviceContext_CSSetShader, "vpppi", shader != null ? shader.nativeShader() : NULL, NULL, 0);
    }

    @Override public void bindCsConstantBuffers(int startSlot, long[] buffers) { bindPtrs(ID3D11DeviceContext_CSSetConstantBuffers, startSlot, buffers); }
    @Override public void bindCsShaderResources(int startSlot, long[] srvs) { bindPtrs(ID3D11DeviceContext_CSSetShaderResources, startSlot, srvs); }
    @Override public void bindCsSamplers(int startSlot, long[] samplers) { bindPtrs(ID3D11DeviceContext_CSSetSamplers, startSlot, samplers); }

    @Override
    public void bindCsUnorderedAccess(int startSlot, long[] uavs, int @Nullable [] initialCounts) {
        if (uavs.length == 0) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pb = stack.mallocPointer(uavs.length);
            for (int i = 0; i < uavs.length; i++) pb.put(i, uavs[i]);
            long countsPtr = NULL;
            if (initialCounts != null) {
                java.nio.IntBuffer cb = stack.mallocInt(uavs.length);
                for (int i = 0; i < uavs.length; i++) cb.put(i, i < initialCounts.length ? initialCounts[i] : -1);
                countsPtr = memAddress(cb);
            }
            FFI.com(device.context(), ID3D11DeviceContext_CSSetUnorderedAccessViews, "vpiipp", startSlot, uavs.length, memAddress(pb), countsPtr);
        }
    }

    @Override
    public void clearUavUint(long uav, int v0, int v1, int v2, int v3) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FFI.com(device.context(), ID3D11DeviceContext_ClearUnorderedAccessViewUint, "vppp", uav, memAddress(stack.ints(v0, v1, v2, v3)));
        }
    }

    @Override
    public void clearUavFloat(long uav, float v0, float v1, float v2, float v3) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FFI.com(device.context(), ID3D11DeviceContext_ClearUnorderedAccessViewFloat, "vppp", uav, memAddress(stack.floats(v0, v1, v2, v3)));
        }
    }

    @Override public void dispatch(int gx, int gy, int gz) { FFI.com(device.context(), ID3D11DeviceContext_Dispatch, "vpiii", gx, gy, gz); }
    @Override public void dispatchIndirect(Dx11BufferResource argsBuffer, int alignedByteOffset) { FFI.com(device.context(), ID3D11DeviceContext_DispatchIndirect, "vppi", argsBuffer.nativeBuffer(), alignedByteOffset); }

    @Override
    public void unbindCompute() {
        long ctx = device.context();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long zeros = memAddress(stack.callocPointer(16));
            FFI.com(ctx, ID3D11DeviceContext_CSSetShader, "vpppi", NULL, NULL, 0);
            FFI.com(ctx, ID3D11DeviceContext_CSSetUnorderedAccessViews, "vpiipp", 0, 8, zeros, NULL);
            FFI.com(ctx, ID3D11DeviceContext_CSSetShaderResources, "vpiip", 0, 16, zeros);
        }
    }

    @Override public void copyResource(long dstResource, long srcResource) { FFI.com(device.context(), ID3D11DeviceContext_CopyResource, "vppp", dstResource, srcResource); }

    @Override
    public void copySubresourceRegion(long dstResource, int dstSub, int dstX, int dstY, int dstZ, long srcResource, int srcSub) {
        FFI.com(device.context(), ID3D11DeviceContext_CopySubresourceRegion, "vppiiiipip",
                dstResource, dstSub, dstX, dstY, dstZ, srcResource, srcSub, NULL);
    }

    @Override public void generateMips(long srv) { FFI.com(device.context(), ID3D11DeviceContext_GenerateMips, "vpp", srv); }

    @Override
    public long mainColorNativeResource() {
        RenderTarget rt = Minecraft.getInstance().getMainRenderTarget();
        return rt != null && rt.getColorTexture() instanceof D3D11Texture t ? t.resource : NULL;
    }

    @Override
    public long mainColorRtv() {
        RenderTarget rt = Minecraft.getInstance().getMainRenderTarget();
        return rt != null && rt.getColorTexture() instanceof D3D11Texture t ? t.renderTargetView(0) : NULL;
    }

    @Override
    public long mainColorSrv() {
        RenderTarget rt = Minecraft.getInstance().getMainRenderTarget();
        return rt != null && rt.getColorTextureView() instanceof D3D11TextureView v ? v.shaderResourceView() : NULL;
    }

    @Override
    public long mainDepthNativeResource() {
        RenderTarget rt = Minecraft.getInstance().getMainRenderTarget();
        return rt != null && rt.getDepthTexture() instanceof D3D11Texture t ? t.resource : NULL;
    }

    @Override
    public long mainDepthDsv() {
        RenderTarget rt = Minecraft.getInstance().getMainRenderTarget();
        return rt != null && rt.getDepthTexture() instanceof D3D11Texture t ? t.depthStencilView(0) : NULL;
    }

    @Override
    public long mainDepthSrv() {
        RenderTarget rt = Minecraft.getInstance().getMainRenderTarget();
        return rt != null && rt.getDepthTextureView() instanceof D3D11TextureView v ? v.shaderResourceView() : NULL;
    }

    @Override
    public int mainColorWidth() {
        RenderTarget rt = Minecraft.getInstance().getMainRenderTarget();
        return rt != null ? rt.width : 1;
    }

    @Override
    public int mainColorHeight() {
        RenderTarget rt = Minecraft.getInstance().getMainRenderTarget();
        return rt != null ? rt.height : 1;
    }

    @Override public long nativeResource(GpuTexture texture) { return texture instanceof D3D11Texture t ? t.resource : NULL; }
    @Override public long nativeSrv(GpuTextureView view) { return view instanceof D3D11TextureView v ? v.shaderResourceView() : NULL; }
    @Override public long nativeRtv(GpuTextureView view) { return view instanceof D3D11TextureView v ? v.texture().renderTargetView(v.baseMipLevel()) : NULL; }
    @Override public long nativeDsv(GpuTextureView view) { return view instanceof D3D11TextureView v ? v.texture().depthStencilView(v.baseMipLevel()) : NULL; }
    @Override public long nativeSampler(GpuSampler sampler) { return sampler instanceof D3D11Sampler s ? s.state : NULL; }

    @Override
    public long terrainAtlasSrv() {
        GpuTextureView v = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
        return nativeSrv(v);
    }

    @Override
    public long lightmapSrv() {
        return nativeSrv(Minecraft.getInstance().gameRenderer.lightTexture().getTextureView());
    }

    @Override public ByteBuffer terrainFrameHeader() { return device.terrainPages.frameHeader(); }
    @Override public int terrainPageCount() { return device.terrainPages.pageCount(); }
    @Override public long terrainPageSrv(int index) { return device.terrainPages.pageSrv(index); }
    @Override public long terrainSectionTableSrv() { return device.terrainPages.sectionTable(); }
    @Override public int terrainSectionCapacity() { return device.terrainPages.sectionCapacity(); }

    static Dx11CompiledProgram wrapProgram(ShaderCompiler.@Nullable Program program) {
        return new BridgeCompiledProgram(program, List.of(), Map.of(), 0);
    }

    Dx11PassContext wrapPass(D3D11RenderPass pass, @Nullable Map<String, Long> direct) {
        return new BridgePassContext(pass, direct);
    }

    Dx11ShadowContext createShadowContext(GpuTextureView atlas, GpuSampler sampler) {
        return new BridgeShadowContext(atlas, sampler);
    }

    private final class BridgeShadowContext implements Dx11ShadowContext {
        private final GpuTextureView atlas;
        private final GpuSampler sampler;

        BridgeShadowContext(GpuTextureView atlas, GpuSampler sampler) {
            this.atlas = atlas;
            this.sampler = sampler;
        }

        @Override public Dx11Gpu gpu() { return D3D11GpuBridge.this; }
        @Override public GpuTextureView terrainAtlas() { return atlas; }
        @Override public GpuSampler terrainAtlasSampler() { return sampler; }
        @Override public ByteBuffer frameHeader() { return device.terrainPages.frameHeader(); }

        @Override
        public void drawTerrainShadow(String passLabel, GpuTextureView colorTarget, int clearArgb,
                                      GpuTextureView depthTarget, double clearDepth, GpuBufferSlice shadowProjection,
                                      float[] shadowModelView16, double shadowDistance,
                                      Function<RenderPipeline, @Nullable Dx11PipelineHandle> pipelineForLayer,
                                      @Nullable Runnable afterOpaque) {
            drawTerrainShadow(passLabel, colorTarget, clearArgb, depthTarget, clearDepth, shadowProjection,
                    shadowModelView16, shadowDistance, pipelineForLayer, afterOpaque, null);
        }

        @Override
        public void drawTerrainShadow(String passLabel, GpuTextureView colorTarget, int clearArgb,
                                      GpuTextureView depthTarget, double clearDepth, GpuBufferSlice shadowProjection,
                                      float[] shadowModelView16, double shadowDistance,
                                      Function<RenderPipeline, @Nullable Dx11PipelineHandle> pipelineForLayer,
                                      @Nullable Runnable afterOpaque, @Nullable SectionFilter filter) {
            try (RenderPass pass = device.createCommandEncoder().createRenderPass(
                    () -> passLabel, colorTarget, OptionalInt.of(clearArgb), depthTarget, OptionalDouble.of(clearDepth))) {
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("Projection", shadowProjection);
                pass.bindTexture("Sampler0", atlas, sampler);
                pass.bindTexture("Sampler2", Minecraft.getInstance().gameRenderer.lightTexture().getTextureView(),
                        RenderSystem.getSamplerCache().getClampToEdge(com.mojang.blaze3d.textures.FilterMode.LINEAR));
                device.terrainPages.drawShadow((D3D11RenderPass) pass,
                        layer -> pipelineForLayer.apply(layer.pipeline()) instanceof D3D11Pipeline p ? p : null,
                        shadowModelView16, shadowDistance, afterOpaque != null ? afterOpaque : () -> {}, filter);
            }
        }
    }

    private final class BridgePassContext implements Dx11PassContext {
        private final D3D11RenderPass pass;
        private final @Nullable Map<String, Long> direct;

        BridgePassContext(D3D11RenderPass pass, @Nullable Map<String, Long> direct) {
            this.pass = pass;
            this.direct = direct;
        }

        @Override public int width() { return pass.targetWidth; }
        @Override public int height() { return pass.targetHeight; }
        @Override public long defaultColorRtv() { return pass.colorRtv; }
        @Override public long defaultDsv() { return pass.dsv; }

        @Override
        public long boundTextureSrv(String name) {
            D3D11RenderPass.TextureBinding b = pass.textures.get(name);
            return b != null ? b.view().shaderResourceView() : NULL;
        }

        @Override
        public long boundSampler(String name) {
            D3D11RenderPass.TextureBinding b = pass.textures.get(name);
            return b != null ? b.sampler().state : NULL;
        }

        @Override public @Nullable Map<String, Long> directShaderResources() { return direct; }

        @Override
        public boolean copyUniformSlice(String name, long dstAddress, int maxBytes) {
            GpuBufferSlice slice = pass.uniforms.get(name);
            if (slice == null || !(slice.buffer() instanceof D3D11Buffer buf) || buf.cpu == null) return false;
            int n = Math.min((int) slice.length(), maxBytes);
            memCopy(memAddress(buf.cpu) + slice.offset(), dstAddress, n);
            return true;
        }
    }

    private record BridgeCompiledProgram(
            ShaderCompiler.@Nullable Program program,
            List<GlslUniformBlock.Uniform> looseUniforms,
            Map<String, Integer> uniformOffsets,
            int uniformBlockSize
    ) implements Dx11CompiledProgram {
        @Override public ByteBuffer vertexBytecode() { return program != null ? program.vertexBytecode() : ByteBuffer.allocateDirect(0); }
        @Override public ByteBuffer pixelBytecode() { return program != null ? program.pixelBytecode() : ByteBuffer.allocateDirect(0); }
        @Override public Map<String, Integer> constantBuffers() { return program != null ? program.constantBuffers() : Map.of(); }
        @Override public Map<String, Integer> textures() { return program != null ? program.textures() : Map.of(); }
        @Override public Map<String, Integer> samplers() { return program != null ? program.samplers() : Map.of(); }
    }

    private static final class BridgeComputeShader implements Dx11ComputeShader {
        private long shader;
        private final ByteBuffer bytecode;
        private final Map<String, Integer> cbuffers, textures, samplers, uavs;

        BridgeComputeShader(long devicePtr, ByteBuffer bytecode, Map<String, Integer> cbuffers,
                            Map<String, Integer> textures, Map<String, Integer> samplers, Map<String, Integer> uavs) {
            this.bytecode = bytecode;
            this.cbuffers = cbuffers;
            this.textures = textures;
            this.samplers = samplers;
            this.uavs = uavs;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer p = stack.callocPointer(1);
                check(FFI.com(devicePtr, ID3D11Device_CreateComputeShader, "ippppp",
                        memAddress(bytecode), bytecode.remaining(), NULL, memAddress(p)), "CreateComputeShader(api)");
                shader = p.get(0);
            }
        }

        @Override public long nativeShader() { return shader; }
        @Override public ByteBuffer bytecode() { return bytecode; }
        @Override public Map<String, Integer> constantBuffers() { return cbuffers; }
        @Override public Map<String, Integer> textures() { return textures; }
        @Override public Map<String, Integer> samplers() { return samplers; }
        @Override public Map<String, Integer> uavs() { return uavs; }
        @Override public void close() { release(shader); shader = NULL; }
    }

    private static final class BridgeShaderService implements Dx11ShaderService {
        private final D3D11Device device;
        private final ShaderCompiler compiler = new ShaderCompiler();

        BridgeShaderService(D3D11Device device) {
            this.device = device;
        }

        @Override
        public Dx11CompiledProgram compileGlsl(String label, String vertexGlsl, String fragmentGlsl, VertexFormat format,
                                               ToIntFunction<String> samplerSlots, String samplerSalt, CompileKind kind) throws Exception {
            ShaderCompiler.PackKind pk = switch (kind) {
                case FULLSCREEN -> ShaderCompiler.PackKind.FULLSCREEN;
                case TERRAIN_PULLED -> ShaderCompiler.PackKind.TERRAIN;
                case GEOMETRY -> ShaderCompiler.PackKind.GEOMETRY;
                case ENTITY_INSTANCED -> ShaderCompiler.PackKind.ENTITY;
            };
            ShaderCompiler.PackProgram pp = compiler.compilePack(label, vertexGlsl, fragmentGlsl, format, samplerSlots, samplerSalt, pk);
            return new BridgeCompiledProgram(pp.program(), pp.uniforms(), pp.uniformOffsets(), pp.uniformBlockSize());
        }

        @Override
        public Dx11CompiledProgram compileHlslGraphics(String label, String vsHlsl, String vsEntry, String psHlsl, String psEntry,
                                                       Map<String, Integer> constantBuffers, Map<String, Integer> textures,
                                                       Map<String, Integer> samplers) throws Exception {
            ByteBuffer vs = ShaderCompiler.compileHlsl(label + ".vs.hlsl", vsHlsl, vsEntry, "vs_5_0");
            ByteBuffer ps = ShaderCompiler.compileHlsl(label + ".ps.hlsl", psHlsl, psEntry, "ps_5_0");
            ShaderCompiler.Program p = new ShaderCompiler.Program(vs, ps, constantBuffers, textures, List.of(), false, samplers);
            return new BridgeCompiledProgram(p, List.of(), Map.of(), 0);
        }

        @Override
        public Dx11ComputeShader compileGlslCompute(String label, String computeGlsl) throws Exception {
            ShaderCompiler.ComputeProgram cp = compiler.compileComputeGlsl(label, computeGlsl);
            return new BridgeComputeShader(device.device(), cp.bytecode(), cp.constantBuffers(), cp.textures(), cp.samplers(), cp.uavs());
        }

        @Override
        public Dx11ComputeShader compileHlslCompute(String label, String hlslSource, String entryPoint) throws Exception {
            ByteBuffer dxbc = ShaderCompiler.compileHlsl(label + ".cs.hlsl", hlslSource, entryPoint, "cs_5_0");
            return new BridgeComputeShader(device.device(), dxbc, Map.of(), Map.of(), Map.of(), Map.of());
        }

        @Override
        public ByteBuffer compileHlslStage(String label, String hlslSource, String entryPoint, String target) throws Exception {
            return ShaderCompiler.compileHlsl(label, hlslSource, entryPoint, target);
        }

        @Override
        public long createGeometryShader(ByteBuffer dxbc) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer p = stack.callocPointer(1);
                check(FFI.com(device.device(), ID3D11Device_CreateGeometryShader, "ippppp",
                        memAddress(dxbc), dxbc.remaining(), NULL, memAddress(p)), "CreateGeometryShader(api)");
                return p.get(0);
            }
        }

        @Override public void close() { compiler.close(); }
    }

    private static final class BridgeTexture implements Dx11TextureResource {
        private final D3D11Device device;
        private final Dx11TextureDesc desc;
        private long resource, srv, rtv, dsv, uav;
        private final Map<Integer, Long> subRtvs = new HashMap<>(), subDsvs = new HashMap<>(), subUavs = new HashMap<>();

        BridgeTexture(D3D11Device device, Dx11TextureDesc desc) {
            this.device = device;
            this.desc = desc;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long init = NULL;
                if (desc.initialData() != null) {
                    ByteBuffer initData = stack.calloc(8, 24);
                    initData.putLong(0, memAddress(desc.initialData()))
                        .putInt(8, desc.initialRowPitch())
                        .putInt(12, desc.initialSlicePitch());
                    init = memAddress(initData);
                }
                PointerBuffer p = stack.callocPointer(1);
                if (desc.kind() == Dx11TextureDesc.Kind.TEXTURE_3D) {
                    ByteBuffer d = stack.calloc(4, 36);
                    d.putInt(0, desc.width()).putInt(4, desc.height()).putInt(8, desc.depthOrArraySize())
                     .putInt(12, desc.mipLevels()).putInt(16, desc.resourceFormat())
                     .putInt(20, D3D11_USAGE_DEFAULT).putInt(24, desc.bindFlags()).putInt(28, 0).putInt(32, desc.miscFlags());
                    check(FFI.com(device.device(), ID3D11Device_CreateTexture3D, "ipppp", memAddress(d), init, memAddress(p)),
                            "CreateTexture3D(" + desc.label() + ")");
                } else {
                    int arraySize = desc.kind() == Dx11TextureDesc.Kind.CUBEMAP ? 6 : Math.max(1, desc.depthOrArraySize());
                    ByteBuffer d = stack.calloc(4, 44);
                    d.putInt(0, desc.width()).putInt(4, desc.height()).putInt(8, desc.mipLevels())
                     .putInt(12, arraySize).putInt(16, desc.resourceFormat()).putInt(20, 1).putInt(24, 0)
                     .putInt(28, D3D11_USAGE_DEFAULT).putInt(32, desc.bindFlags()).putInt(36, 0).putInt(40, desc.miscFlags());
                    check(FFI.com(device.device(), ID3D11Device_CreateTexture2D, "ipppp", memAddress(d), init, memAddress(p)),
                            "CreateTexture2D(" + desc.label() + ")");
                }
                resource = p.get(0);
            }
        }

        @Override public int width() { return desc.width(); }
        @Override public int height() { return desc.height(); }
        @Override public int depthOrArraySize() { return desc.depthOrArraySize(); }
        @Override public int mipLevels() { return desc.mipLevels(); }
        @Override public int format() { return desc.viewFormat(); }
        @Override public long nativeResource() { return resource; }

        @Override
        public long srv() {
            if (srv == NULL) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    ByteBuffer d = stack.calloc(8, 40);
                    d.putInt(0, desc.viewFormat());
                    switch (desc.kind()) {
                        case TEXTURE_3D -> d.putInt(4, D3D11_SRV_DIMENSION_TEXTURE3D).putInt(8, 0).putInt(12, desc.mipLevels());
                        case CUBEMAP -> d.putInt(4, D3D11_SRV_DIMENSION_TEXTURECUBE).putInt(8, 0).putInt(12, desc.mipLevels());
                        case TEXTURE_2D_ARRAY -> d.putInt(4, D3D11_SRV_DIMENSION_TEXTURE2DARRAY).putInt(8, 0).putInt(12, desc.mipLevels()).putInt(16, 0).putInt(20, desc.depthOrArraySize());
                        case TEXTURE_2D -> d.putInt(4, D3D11_SRV_DIMENSION_TEXTURE2D).putInt(8, 0).putInt(12, desc.mipLevels());
                    }
                    PointerBuffer p = stack.callocPointer(1);
                    check(FFI.com(device.device(), ID3D11Device_CreateShaderResourceView, "ipppp", resource, memAddress(d), memAddress(p)), "CreateSRV(" + desc.label() + ")");
                    srv = p.get(0);
                }
            }
            return srv;
        }

        @Override public long rtv() { return rtv == NULL ? (rtv = rtv(0)) : rtv; }

        @Override
        public long rtv(int mipOrSlice) {
            if (mipOrSlice == 0 && rtv != NULL) return rtv;
            return subRtvs.computeIfAbsent(mipOrSlice, m -> {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    ByteBuffer d = stack.calloc(4, 20);
                    d.putInt(0, desc.viewFormat());
                    if (desc.kind() == Dx11TextureDesc.Kind.TEXTURE_3D) {
                        d.putInt(4, D3D11_RTV_DIMENSION_TEXTURE3D).putInt(8, 0).putInt(12, m).putInt(16, 1);
                    } else if (desc.kind() == Dx11TextureDesc.Kind.TEXTURE_2D_ARRAY || desc.kind() == Dx11TextureDesc.Kind.CUBEMAP) {
                        d.putInt(4, D3D11_RTV_DIMENSION_TEXTURE2DARRAY).putInt(8, 0).putInt(12, m).putInt(16, 1);
                    } else {
                        d.putInt(4, D3D11_RTV_DIMENSION_TEXTURE2D).putInt(8, m);
                    }
                    PointerBuffer p = stack.callocPointer(1);
                    check(FFI.com(device.device(), ID3D11Device_CreateRenderTargetView, "ipppp", resource, memAddress(d), memAddress(p)), "CreateRTV(" + desc.label() + ")");
                    return p.get(0);
                }
            });
        }

        @Override public long dsv() { return dsv == NULL ? (dsv = dsv(DXGI_FORMAT_D32_FLOAT)) : dsv; }

        @Override
        public long dsv(int format) {
            return subDsvs.computeIfAbsent(format, f -> {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    ByteBuffer d = stack.calloc(4, 24);
                    d.putInt(0, f).putInt(4, D3D11_DSV_DIMENSION_TEXTURE2D).putInt(8, 0).putInt(12, 0);
                    PointerBuffer p = stack.callocPointer(1);
                    check(FFI.com(device.device(), ID3D11Device_CreateDepthStencilView, "ipppp", resource, memAddress(d), memAddress(p)), "CreateDSV(" + desc.label() + ")");
                    return p.get(0);
                }
            });
        }

        @Override public long uav() { return uav == NULL ? (uav = uav(0)) : uav; }

        @Override
        public long uav(int mipLevel) {
            if (mipLevel == 0 && uav != NULL) return uav;
            return subUavs.computeIfAbsent(mipLevel, m -> {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    ByteBuffer d = stack.calloc(4, 24);
                    d.putInt(0, desc.viewFormat());
                    if (desc.kind() == Dx11TextureDesc.Kind.TEXTURE_3D) {
                        d.putInt(4, D3D11_UAV_DIMENSION_TEXTURE3D).putInt(8, m).putInt(12, 0).putInt(16, Math.max(1, desc.depthOrArraySize() >> m));
                    } else if (desc.kind() == Dx11TextureDesc.Kind.TEXTURE_2D_ARRAY || desc.kind() == Dx11TextureDesc.Kind.CUBEMAP) {
                        d.putInt(4, D3D11_UAV_DIMENSION_TEXTURE2DARRAY).putInt(8, m).putInt(12, 0).putInt(16, desc.depthOrArraySize());
                    } else {
                        d.putInt(4, D3D11_UAV_DIMENSION_TEXTURE2D).putInt(8, m);
                    }
                    PointerBuffer p = stack.callocPointer(1);
                    check(FFI.com(device.device(), ID3D11Device_CreateUnorderedAccessView, "ipppp", resource, memAddress(d), memAddress(p)), "CreateUAV(" + desc.label() + ")");
                    return p.get(0);
                }
            });
        }

        @Override public void generateMips() { FFI.com(device.context(), ID3D11DeviceContext_GenerateMips, "vpp", srv()); }

        @Override
        public void update2D(int x, int y, int w, int h, ByteBuffer data, int rowPitch) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer box = stack.calloc(4, 24);
                box.putInt(0, x).putInt(4, y).putInt(8, 0).putInt(12, x + w).putInt(16, y + h).putInt(20, 1);
                FFI.com(device.context(), ID3D11DeviceContext_UpdateSubresource, "vppippii",
                        resource, 0, memAddress(box), memAddress(data), rowPitch, 0);
            }
        }

        @Override
        public void update3D(int x, int y, int z, int w, int h, int d, ByteBuffer data, int rowPitch, int slicePitch) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer box = stack.calloc(4, 24);
                box.putInt(0, x).putInt(4, y).putInt(8, z).putInt(12, x + w).putInt(16, y + h).putInt(20, z + d);
                FFI.com(device.context(), ID3D11DeviceContext_UpdateSubresource, "vppippii",
                        resource, 0, memAddress(box), memAddress(data), rowPitch, slicePitch);
            }
        }

        @Override public void copyFrom(Dx11TextureResource src) { copyFromNative(src.nativeResource()); }
        @Override public void copyFromNative(long srcNative) { FFI.com(device.context(), ID3D11DeviceContext_CopyResource, "vppp", resource, srcNative); }

        @Override
        public void close() {
            subRtvs.values().forEach(D3D11::release);
            subDsvs.values().forEach(D3D11::release);
            subUavs.values().forEach(D3D11::release);
            subRtvs.clear(); subDsvs.clear(); subUavs.clear();
            release(srv); release(resource);
            srv = rtv = dsv = uav = resource = NULL;
        }
    }

    private static final class BridgeBuffer implements Dx11BufferResource {
        private final D3D11Device device;
        private final Dx11BufferDesc desc;
        private long buffer, srv, uav;

        BridgeBuffer(D3D11Device device, Dx11BufferDesc desc) {
            this.device = device;
            this.desc = desc;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer d = stack.calloc(4, 24);
                d.putInt(0, desc.byteSize()).putInt(4, desc.usage()).putInt(8, desc.bindFlags())
                 .putInt(12, desc.cpuAccessFlags()).putInt(16, desc.miscFlags()).putInt(20, desc.structureByteStride());
                long init = NULL;
                if (desc.initialData() != null) {
                    ByteBuffer initData = stack.calloc(8, 24);
                    initData.putLong(0, memAddress(desc.initialData()));
                    init = memAddress(initData);
                }
                PointerBuffer p = stack.callocPointer(1);
                check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(d), init, memAddress(p)), "CreateBuffer(" + desc.label() + ")");
                buffer = p.get(0);
            }
        }

        @Override public int byteSize() { return desc.byteSize(); }
        @Override public long nativeBuffer() { return buffer; }

        @Override
        public long srv() {
            if (srv == NULL && (desc.bindFlags() & D3D11_BIND_SHADER_RESOURCE) != 0) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    ByteBuffer d = stack.calloc(8, 40);
                    if ((desc.miscFlags() & D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS) != 0) {
                        d.putInt(0, DXGI_FORMAT_R32_TYPELESS).putInt(4, D3D11_SRV_DIMENSION_BUFFEREX)
                         .putInt(8, 0).putInt(12, desc.byteSize() / 4).putInt(16, D3D11_BUFFEREX_SRV_FLAG_RAW);
                    } else if ((desc.miscFlags() & D3D11_RESOURCE_MISC_BUFFER_STRUCTURED) != 0) {
                        int count = desc.byteSize() / Math.max(1, desc.structureByteStride());
                        d.putInt(0, DXGI_FORMAT_UNKNOWN).putInt(4, D3D11_SRV_DIMENSION_BUFFER)
                         .putInt(8, 0).putInt(12, count);
                    } else {
                        d.putInt(0, desc.viewFormat()).putInt(4, D3D11_SRV_DIMENSION_BUFFER).putInt(8, 0).putInt(12, desc.byteSize() / 4);
                    }
                    PointerBuffer p = stack.callocPointer(1);
                    check(FFI.com(device.device(), ID3D11Device_CreateShaderResourceView, "ipppp", buffer, memAddress(d), memAddress(p)), "CreateBufferSRV(" + desc.label() + ")");
                    srv = p.get(0);
                }
            }
            return srv;
        }

        @Override
        public long uav() {
            if (uav == NULL && (desc.bindFlags() & D3D11_BIND_UNORDERED_ACCESS) != 0) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    ByteBuffer d = stack.calloc(4, 24);
                    if ((desc.miscFlags() & D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS) != 0) {
                        d.putInt(0, DXGI_FORMAT_R32_TYPELESS).putInt(4, D3D11_UAV_DIMENSION_BUFFER)
                         .putInt(8, 0).putInt(12, desc.byteSize() / 4).putInt(16, D3D11_BUFFER_UAV_FLAG_RAW);
                    } else {
                        int count = desc.byteSize() / Math.max(4, desc.structureByteStride());
                        d.putInt(0, desc.viewFormat()).putInt(4, D3D11_UAV_DIMENSION_BUFFER).putInt(8, 0).putInt(12, count);
                    }
                    PointerBuffer p = stack.callocPointer(1);
                    check(FFI.com(device.device(), ID3D11Device_CreateUnorderedAccessView, "ipppp", buffer, memAddress(d), memAddress(p)), "CreateBufferUAV(" + desc.label() + ")");
                    uav = p.get(0);
                }
            }
            return uav;
        }

        @Override
        public void writeDiscard(ByteBuffer data, int size) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer mapped = stack.calloc(8, 16);
                check(FFI.com(device.context(), ID3D11DeviceContext_Map, "ippiiip", buffer, 0, D3D11_MAP_WRITE_DISCARD, 0, memAddress(mapped)), "Map(" + desc.label() + ")");
                memCopy(memAddress(data), mapped.getLong(0), size);
                FFI.com(device.context(), ID3D11DeviceContext_Unmap, "vppi", buffer, 0);
            }
        }

        @Override
        public void updateSubresource(ByteBuffer data, int offsetBytes, int sizeBytes) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer box = stack.calloc(4, 24);
                box.putInt(0, offsetBytes).putInt(4, 0).putInt(8, 0).putInt(12, offsetBytes + sizeBytes).putInt(16, 1).putInt(20, 1);
                FFI.com(device.context(), ID3D11DeviceContext_UpdateSubresource, "vppippii",
                        buffer, 0, memAddress(box), memAddress(data), sizeBytes, 0);
            }
        }

        @Override
        public void close() {
            release(uav); release(srv); release(buffer);
            uav = srv = buffer = NULL;
        }
    }
}
