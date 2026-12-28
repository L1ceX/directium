package dev.dx11mod.backend;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.GpuFence;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuQuery;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.FrameStats;
import dev.dx11mod.d3d.D3D11Context;
import dev.dx11mod.d3d.FFI;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ARGB;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.function.Supplier;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

public final class D3D11CommandEncoder implements CommandEncoder {
    private static final int MAX_SLOTS = 16;
    private static final long ZERO_FLOAT4 = nmemCalloc(1, 16);
    private static final int DIRECT_BACKBUFFER_MODE = parseTriState("dx11mod.directBackBuffer");
    private static final int COPY_PRESENT_MODE = parseTriState("dx11mod.copyPresent");
    static final boolean DIRECT_NO_CLEAR = Boolean.getBoolean("dx11mod.directNoClear");
    static final boolean FUSED_VIGNETTE = !"false".equalsIgnoreCase(System.getProperty("dx11mod.fusedVignette"));
    private boolean inLevelBeforeOpaque;
    private boolean pendingMainClear;
    private int pendingMainClearColor;
    @Nullable private D3D11Texture pendingMainClearDepth;
    private boolean forceSkyAtFarPlane;
    private boolean loggedGuiBeforeBlurDraw;
    private float pendingVigB;
    private float pendingVigU0, pendingVigV0, pendingVigU1, pendingVigV1;
    private float cachedVigB = -1f, cachedVigRx0 = -1f, cachedVigRy0 = -1f, cachedVigRx1 = -1f, cachedVigRy1 = -1f;
    private int cachedVigW = -1, cachedVigH = -1;
    @Nullable private GpuTextureView pendingVigView;

    private static int parseTriState(String propName) {
        String prop = System.getProperty(propName);
        if ("true".equalsIgnoreCase(prop)) return 1;
        if ("false".equalsIgnoreCase(prop)) return -1;
        return 0;
    }

    private final D3D11Device device;
    private boolean inRenderPass;
    @Nullable private D3D11Pipeline boundPipeline;
    private boolean boundPipelineNative;
    @Nullable private D3D11Pipeline lastResPipeline;
    private int lastResPassSeq = -1;
    private boolean backBufferDirty;
    private boolean activeNativeIsSwapChain;
    private boolean mainTexMirrored;
    @Nullable private D3D11Texture backBufferMainTex;
    private long backBufferCopyTex, backBufferCopySrv;
    private int backBufferCopyW, backBufferCopyH;
    private long nativeColorTex, nativeColorRtv, nativeColorSrv;
    private int nativeColorW, nativeColorH;
    private final ConstantBufferSlot[] constantBuffers = new ConstantBufferSlot[MAX_SLOTS];
    private long fanIndexBuffer;
    private int fanTrianglesCapacity;
    private boolean warnedIndexedFan;

    private final long fnOMSetRenderTargets, fnRSSetViewports, fnRSSetScissorRects;
    private final long fnClearRtv, fnClearDsv;
    private final long fnDraw, fnDrawIndexed, fnDrawIndexedInstanced, fnDrawIndexedInstancedIndirect;
    private final long fnIASetVertexBuffers, fnIASetIndexBuffer, fnIASetInputLayout, fnIASetPrimitiveTopology;
    private final long fnVSSetShader, fnPSSetShader, fnOMSetBlendState, fnOMSetDepthStencilState, fnRSSetState;
    private final long fnVSSetCB, fnPSSetCB, fnVSSetSRV, fnPSSetSRV, fnVSSetSamplers, fnPSSetSamplers;
    private final long fnMap, fnUnmap, fnUpdateSubresource, fnCopySubresourceRegion, fnCopyResource;
    private long cachedCtx1, fnVSSetCB1, fnPSSetCB1;

    private final long scratch = nmemAlloc(320);
    private final long scratchIntsA = scratch + 128;
    private final long scratchIntsB = scratch + 192;
    private final long scratchRect = scratch + 256;

    D3D11CommandEncoder(D3D11Device device) {
        this.device = device;
        long ctx = device.context();
        this.fnOMSetRenderTargets = FFI.vtbl(ctx, ID3D11DeviceContext_OMSetRenderTargets);
        this.fnRSSetViewports = FFI.vtbl(ctx, ID3D11DeviceContext_RSSetViewports);
        this.fnRSSetScissorRects = FFI.vtbl(ctx, ID3D11DeviceContext_RSSetScissorRects);
        this.fnClearRtv = FFI.vtbl(ctx, ID3D11DeviceContext_ClearRenderTargetView);
        this.fnClearDsv = FFI.vtbl(ctx, ID3D11DeviceContext_ClearDepthStencilView);
        this.fnDraw = FFI.vtbl(ctx, ID3D11DeviceContext_Draw);
        this.fnDrawIndexed = FFI.vtbl(ctx, ID3D11DeviceContext_DrawIndexed);
        this.fnDrawIndexedInstanced = FFI.vtbl(ctx, ID3D11DeviceContext_DrawIndexedInstanced);
        this.fnDrawIndexedInstancedIndirect = FFI.vtbl(ctx, ID3D11DeviceContext_DrawIndexedInstancedIndirect);
        this.fnIASetVertexBuffers = FFI.vtbl(ctx, ID3D11DeviceContext_IASetVertexBuffers);
        this.fnIASetIndexBuffer = FFI.vtbl(ctx, ID3D11DeviceContext_IASetIndexBuffer);
        this.fnIASetInputLayout = FFI.vtbl(ctx, ID3D11DeviceContext_IASetInputLayout);
        this.fnIASetPrimitiveTopology = FFI.vtbl(ctx, ID3D11DeviceContext_IASetPrimitiveTopology);
        this.fnVSSetShader = FFI.vtbl(ctx, ID3D11DeviceContext_VSSetShader);
        this.fnPSSetShader = FFI.vtbl(ctx, ID3D11DeviceContext_PSSetShader);
        this.fnOMSetBlendState = FFI.vtbl(ctx, ID3D11DeviceContext_OMSetBlendState);
        this.fnOMSetDepthStencilState = FFI.vtbl(ctx, ID3D11DeviceContext_OMSetDepthStencilState);
        this.fnRSSetState = FFI.vtbl(ctx, ID3D11DeviceContext_RSSetState);
        this.fnVSSetCB = FFI.vtbl(ctx, ID3D11DeviceContext_VSSetConstantBuffers);
        this.fnPSSetCB = FFI.vtbl(ctx, ID3D11DeviceContext_PSSetConstantBuffers);
        this.fnVSSetSRV = FFI.vtbl(ctx, ID3D11DeviceContext_VSSetShaderResources);
        this.fnPSSetSRV = FFI.vtbl(ctx, ID3D11DeviceContext_PSSetShaderResources);
        this.fnVSSetSamplers = FFI.vtbl(ctx, ID3D11DeviceContext_VSSetSamplers);
        this.fnPSSetSamplers = FFI.vtbl(ctx, ID3D11DeviceContext_PSSetSamplers);
        this.fnMap = FFI.vtbl(ctx, ID3D11DeviceContext_Map);
        this.fnUnmap = FFI.vtbl(ctx, ID3D11DeviceContext_Unmap);
        this.fnUpdateSubresource = FFI.vtbl(ctx, ID3D11DeviceContext_UpdateSubresource);
        this.fnCopySubresourceRegion = FFI.vtbl(ctx, ID3D11DeviceContext_CopySubresourceRegion);
        this.fnCopyResource = FFI.vtbl(ctx, ID3D11DeviceContext_CopyResource);
        for (int i = 0; i < MAX_SLOTS; i++) constantBuffers[i] = new ConstantBufferSlot();
        invalidateState();
    }

    private void ensureCtx1Vtable(long ctx1) {
        if (cachedCtx1 != ctx1) {
            cachedCtx1 = ctx1;
            fnVSSetCB1 = FFI.vtbl(ctx1, ID3D11DeviceContext1_VSSetConstantBuffers1);
            fnPSSetCB1 = FFI.vtbl(ctx1, ID3D11DeviceContext1_PSSetConstantBuffers1);
        }
    }

    D3D11Device device() {
        return device;
    }

    boolean isInRenderPass() {
        return inRenderPass;
    }

    private long ctx() {
        return device.context();
    }

    private int nativeTargetMode(D3D11Texture colorTex) {
        if (HiZCuller.ENABLED) return 0;
        if (dev.dx11mod.Compatibility.hasDistantHorizons()) return 0;
        D3D11Context sc = device.swapchain();
        boolean allowDirect = DIRECT_NO_CLEAR || DIRECT_BACKBUFFER_MODE > 0 || (DIRECT_BACKBUFFER_MODE == 0 && !sc.isFlipModel());
        boolean allowCopy = !DIRECT_NO_CLEAR && (COPY_PRESENT_MODE > 0 || (COPY_PRESENT_MODE == 0 && sc.isFlipModel()));
        if (!allowDirect && !allowCopy) return 0;
        if (dev.dx11mod.api.Dx11ModApi.activeBackend() != null) return 0;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return 0;
        if (!(mc.getMainRenderTarget() instanceof com.mojang.blaze3d.pipeline.MainTarget main)) return 0;
        if (colorTex != main.getColorTexture()) return 0;
        if (colorTex.getFormat() != TextureFormat.RGBA8) return 0;
        var window = mc.getWindow();
        if (window == null || window.isIconified() || window.isMinimized() || window.getWidth() <= 0 || window.getHeight() <= 0) {
            return 0;
        }
        if (sc.resize(window.getWidth(), window.getHeight())) {
            boundRtv = NULL;
            boundDsv = NULL;
            boundRtvRes = NULL;
            boundDsvRes = NULL;
            backBufferDirty = false;
            mainTexMirrored = false;
            device.hiZ.invalidate();
        }
        if (sc.backBufferView() == NULL || sc.backBufferTexture() == NULL
                || colorTex.getWidth(0) != sc.width() || colorTex.getHeight(0) != sc.height()) {
            return 0;
        }
        return allowDirect ? 1 : 2;
    }

    private void ensureNativeColor(int width, int height) {
        if (nativeColorTex != NULL && nativeColorW == width && nativeColorH == height) return;
        releaseNativeColor();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 44);
            desc.putInt(0, width).putInt(4, height).putInt(8, 1).putInt(12, 1)
                .putInt(16, DXGI_FORMAT_B8G8R8A8_UNORM).putInt(20, 1).putInt(24, 0)
                .putInt(28, D3D11_USAGE_DEFAULT)
                .putInt(32, D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateTexture2D, "ipppp", memAddress(desc), NULL, memAddress(p)),
                    "CreateTexture2D(native BGRA color)");
            nativeColorTex = p.get(0);
            check(FFI.com(device.device(), ID3D11Device_CreateRenderTargetView, "ipppp", nativeColorTex, NULL, memAddress(p)),
                    "CreateRenderTargetView(native BGRA color)");
            nativeColorRtv = p.get(0);
            check(FFI.com(device.device(), ID3D11Device_CreateShaderResourceView, "ipppp", nativeColorTex, NULL, memAddress(p)),
                    "CreateShaderResourceView(native BGRA color)");
            nativeColorSrv = p.get(0);
            nativeColorW = width;
            nativeColorH = height;
        }
    }

    private void releaseNativeColor() {
        clearPendingVignette();
        if (boundRtv == nativeColorRtv && nativeColorRtv != NULL) {
            boundRtv = NULL;
            boundRtvRes = NULL;
        }
        release(nativeColorSrv);
        release(nativeColorRtv);
        release(nativeColorTex);
        nativeColorSrv = nativeColorRtv = nativeColorTex = NULL;
        nativeColorW = nativeColorH = 0;
    }

    boolean tryFuseVignette(float brightness, GpuTextureView vigView, float u0, float v0, float u1, float v1) {
        if (!FUSED_VIGNETTE || !backBufferDirty || activeNativeIsSwapChain || nativeColorTex == NULL || mainTexMirrored) {
            return false;
        }
        if (vigView == null || vigView.isClosed()) return false;
        pendingVigB = brightness;
        pendingVigU0 = u0;
        pendingVigV0 = v0;
        pendingVigU1 = u1;
        pendingVigV1 = v1;
        pendingVigView = vigView;
        return true;
    }

    void clearPendingVignette() {
        pendingVigB = 0.0f;
        pendingVigU0 = pendingVigV0 = pendingVigU1 = pendingVigV1 = 0.0f;
        pendingVigView = null;
    }

    private void uploadVignetteCb(long ctx, float b, int w, int h, long cb) {
        float rx0 = pendingVigU0 * w;
        float ry0 = pendingVigV0 * h;
        float rx1 = pendingVigU1 * w;
        float ry1 = pendingVigV1 * h;
        if (b == cachedVigB && w == cachedVigW && h == cachedVigH
                && rx0 == cachedVigRx0 && ry0 == cachedVigRy0 && rx1 == cachedVigRx1 && ry1 == cachedVigRy1) {
            return;
        }
        cachedVigB = b;
        cachedVigW = w;
        cachedVigH = h;
        cachedVigRx0 = rx0;
        cachedVigRy0 = ry0;
        cachedVigRx1 = rx1;
        cachedVigRy1 = ry1;
        check(FFI.callI(fnMap, ctx, cb, 0, D3D11_MAP_WRITE_DISCARD, 0, scratchRect), "Map(vignette constants)");
        long dst = memGetAddress(scratchRect);
        memPutFloat(dst, b);
        memPutFloat(dst + 4, 1.0f / Math.max(1, w));
        memPutFloat(dst + 8, 1.0f / Math.max(1, h));
        memPutFloat(dst + 12, 0.0f);
        memPutFloat(dst + 16, rx0);
        memPutFloat(dst + 20, ry0);
        memPutFloat(dst + 24, rx1);
        memPutFloat(dst + 28, ry1);
        FFI.callV(fnUnmap, ctx, cb, 0);
    }

    private void ensureBackBufferCopy(int width, int height) {
        if (backBufferCopyTex != NULL && backBufferCopyW == width && backBufferCopyH == height) return;
        releaseBackBufferCopy();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 44);
            desc.putInt(0, width).putInt(4, height).putInt(8, 1).putInt(12, 1)
                .putInt(16, DXGI_FORMAT_B8G8R8A8_UNORM).putInt(20, 1).putInt(24, 0)
                .putInt(28, D3D11_USAGE_DEFAULT).putInt(32, D3D11_BIND_SHADER_RESOURCE);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateTexture2D, "ipppp", memAddress(desc), NULL, memAddress(p)),
                    "CreateTexture2D(backbuffer mirror)");
            backBufferCopyTex = p.get(0);
            check(FFI.com(device.device(), ID3D11Device_CreateShaderResourceView, "ipppp", backBufferCopyTex, NULL, memAddress(p)),
                    "CreateShaderResourceView(backbuffer mirror)");
            backBufferCopySrv = p.get(0);
            backBufferCopyW = width;
            backBufferCopyH = height;
        }
    }

    private void releaseBackBufferCopy() {
        release(backBufferCopySrv);
        release(backBufferCopyTex);
        backBufferCopySrv = backBufferCopyTex = NULL;
        backBufferCopyW = backBufferCopyH = 0;
    }

    private void syncBackBufferToMainColor(D3D11Texture mainTex) {
        if (mainTex.isClosed()) return;
        D3D11Context sc = device.swapchain();
        int w = sc.width(), h = sc.height();
        if (w <= 0 || h <= 0 || mainTex.getWidth(0) != w || mainTex.getHeight(0) != h) return;
        long ctx = ctx();
        long srcSrv;
        if (activeNativeIsSwapChain) {
            flushPendingMainClear(false);
            long bbTex = sc.backBufferTexture();
            if (bbTex == NULL) return;
            ensureBackBufferCopy(w, h);
            FFI.callV(fnCopyResource, ctx, backBufferCopyTex, bbTex);
            srcSrv = backBufferCopySrv;
        } else {
            if (nativeColorSrv == NULL || nativeColorW != w || nativeColorH != h) return;
            srcSrv = nativeColorSrv;
        }
        memPutAddress(scratch, mainTex.renderTargetView(0));
        FFI.callV(fnOMSetRenderTargets, ctx, 1, scratch, NULL);
        setViewport(w, h);
        setScissor(0, 0, w, h);
        InternalShaders internal = device.internal;
        long vigSrv = NULL;
        if (!activeNativeIsSwapChain && pendingVigB > 0.0f && pendingVigView != null && !pendingVigView.isClosed()) {
            vigSrv = ((D3D11TextureView) pendingVigView).shaderResourceView();
        }
        if (vigSrv != NULL) {
            uploadVignetteCb(ctx, pendingVigB, w, h, internal.vignetteConstants);
            bindFullscreenState(internal.blit1to1VignettePixelShader, internal.noDepth);
            memPutAddress(scratch, internal.vignetteConstants);
            FFI.callV(fnPSSetCB, ctx, 0, 1, scratch);
            memPutAddress(scratch, internal.linearClampSampler);
            FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
            memPutAddress(scratch, srcSrv);
            memPutAddress(scratch + 8, vigSrv);
            FFI.callV(fnPSSetSRV, ctx, 0, 2, scratch);
            FFI.callV(fnDraw, ctx, 3, 0);
            memPutAddress(scratch, NULL);
            memPutAddress(scratch + 8, NULL);
            FFI.callV(fnPSSetSRV, ctx, 0, 2, scratch);
            clearPendingVignette();
        } else {
            bindFullscreenState(internal.blit1to1PixelShader, internal.noDepth);
            memPutAddress(scratch, srcSrv);
            FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
            FFI.callV(fnDraw, ctx, 3, 0);
            memPutAddress(scratch, NULL);
            FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
        }
        mainTexMirrored = true;
        invalidateState();
    }

    private boolean passReadsMainColor(D3D11RenderPass pass, D3D11Pipeline pipeline) {
        D3D11Texture main = backBufferMainTex;
        if (main == null) return false;
        int[] bindingIds = pipeline.texBindingIds;
        D3D11RenderPass.FlatTextureMap textures = pass.flatTextures;
        for (int i = 0; i < bindingIds.length; i++) {
            D3D11RenderPass.TextureBinding b = textures.getById(bindingIds[i]);
            if (b != null && b.view().texture() == main) return true;
        }
        return false;
    }

    void flushPendingDepthClear(@Nullable D3D11Texture depthTex) {
        if (depthTex == null || !depthTex.pendingDepthClear) return;
        depthTex.pendingDepthClear = false;
        long tSub = dev.dx11mod.DeepProfile.ENABLED ? device.gpuTimers.beginSub() : 0L;
        clearDsv(depthTex.depthStencilView(0), depthTex.pendingDepthClearValue);
        depthTex.cleanUnitDepth = (depthTex.pendingDepthClearValue == 1.0);
        if (tSub != 0L) device.gpuTimers.endSub("Clear", tSub);
    }

    @Override
    public RenderPass createRenderPass(Supplier<String> label, GpuTextureView color, OptionalInt clearColor) {
        return createRenderPass(label, color, clearColor, null, OptionalDouble.empty());
    }

    @Override
    public RenderPass createRenderPass(Supplier<String> label, GpuTextureView colorView, OptionalInt clearColor,
                                       @Nullable GpuTextureView depthView, OptionalDouble clearDepth) {
        if (inRenderPass) throw new IllegalStateException("Close the existing render pass before creating a new one!");
        if (colorView.isClosed()) throw new IllegalStateException("Color texture is closed");
        if ((colorView.texture().usage() & GpuTexture.USAGE_RENDER_ATTACHMENT) == 0) {
            throw new IllegalStateException("Color texture must have USAGE_RENDER_ATTACHMENT");
        }
        D3D11Texture color = device.resolveTexture(colorView.texture());
        int nMode = colorView.baseMipLevel() == 0 ? nativeTargetMode(color) : 0;
        boolean directBb = nMode != 0;
        long colorRes;
        long rtv;
        if (nMode == 1) {
            D3D11Context sc = device.swapchain();
            rtv = sc.backBufferView();
            colorRes = sc.backBufferTexture();
            backBufferMainTex = color;
            activeNativeIsSwapChain = true;
        } else if (nMode == 2) {
            D3D11Context sc = device.swapchain();
            ensureNativeColor(sc.width(), sc.height());
            rtv = nativeColorRtv;
            colorRes = nativeColorTex;
            backBufferMainTex = color;
            activeNativeIsSwapChain = false;
        } else {
            colorRes = color.resource;
            rtv = color.renderTargetView(colorView.baseMipLevel());
        }
        long dsv = NULL;
        long dsvRes = NULL;
        @Nullable D3D11Texture depthTex = null;
        int depthMip = 0;
        if (depthView != null) {
            if (depthView.isClosed()) throw new IllegalStateException("Depth texture is closed");
            depthTex = device.resolveTexture(depthView.texture());
            depthMip = depthView.baseMipLevel();
            dsv = depthTex.depthStencilView(depthMip);
            dsvRes = depthTex.resource;
        }
        long c0 = FFI.callCount;
        try {
            inRenderPass = true;
            int width = colorView.getWidth(0);
            int height = colorView.getHeight(0);
            dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
            boolean worldPass = backend != null && backend.isFrameActive()
                    && color == net.minecraft.client.Minecraft.getInstance().getMainRenderTarget().getColorTexture();
            D3D11TextureView passColorView = (colorView instanceof D3D11TextureView tv && tv.texture() == color) ? tv : null;
            reusablePass.reset(width, height, rtv, colorRes, dsv, dsvRes, nMode == 0 ? color : null, nMode == 0 ? passColorView : null,
                    depthMip == 0 ? depthTex : null, worldPass, directBb, label);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passCreated(label != null ? label.get() : null);
            if (clearColor.isPresent() || (dsv != NULL && clearDepth.isPresent())) {
                ensureTargetsBound(reusablePass);
                if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passCleared();
                if (clearColor.isPresent()) {
                    if (DIRECT_NO_CLEAR && nMode == 1) {
                        clearMainNoClear(clearColor.getAsInt(), depthMip == 0 ? depthTex : null);
                    } else {
                        clearRtv(rtv, clearColor.getAsInt());
                    }
                }
                if (dsv != NULL && clearDepth.isPresent()) {
                    double cd = clearDepth.getAsDouble();
                    if (depthTex != null && depthMip == 0) depthTex.pendingDepthClear = false;
                    if (!(depthTex != null && depthMip == 0 && cd == 1.0 && depthTex.cleanUnitDepth)) {
                        clearDsv(dsv, cd);
                    }
                    if (depthTex != null && depthMip == 0) depthTex.cleanUnitDepth = (cd == 1.0);
                }
            }
            return reusablePass;
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    void ensureTargetsBound(D3D11RenderPass pass) {
        if (pass.targetsBound) return;
        pass.targetsBound = true;
        if (pass.directBackBuffer) {
            backBufferDirty = true;
            mainTexMirrored = false;
        }
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passBound();
        device.uploadRing.flush();
        if (pass.colorRtv != boundRtv || pass.dsv != boundDsv) {
            memPutAddress(scratch, pass.colorRtv);
            FFI.callV(fnOMSetRenderTargets, ctx(), 1, scratch, pass.dsv);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dRtvBinds++;
            boundRtv = pass.colorRtv;
            boundDsv = pass.dsv;
            boundRtvRes = pass.colorRes;
            boundDsvRes = pass.dsvRes;
            invalidateConflictingSrvs(pass.colorRes, pass.dsvRes);
        }
        if (forceSkyAtFarPlane) {
            setViewportDepthFar(pass.targetWidth, pass.targetHeight);
            boundViewportW = -1;
        } else {
            setViewportCached(pass.targetWidth, pass.targetHeight);
        }
        if (GpuTimers.ENABLED && pass.passLabel != null) device.gpuTimers.passOpened(pass.passLabel);
    }

    private final D3D11RenderPass reusablePass = new D3D11RenderPass(this);

    void finishRenderPass() {
        long c0 = FFI.callCount;
        inRenderPass = false;
        lastResPipeline = null;
        lastResPassSeq = -1;
        if (reusablePass.targetsBound) device.gpuTimers.passClosed();
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passClosed();
        if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
    }

    private void setViewportCached(int width, int height) {
        if (width == boundViewportW && height == boundViewportH) return;
        boundViewportW = width;
        boundViewportH = height;
        setViewport(width, height);
    }

    private void setViewport(int width, int height) {
        memPutFloat(scratchRect, 0f);
        memPutFloat(scratchRect + 4, 0f);
        memPutFloat(scratchRect + 8, width);
        memPutFloat(scratchRect + 12, height);
        memPutFloat(scratchRect + 16, 0f);
        memPutFloat(scratchRect + 20, 1f);
        FFI.callV(fnRSSetViewports, ctx(), 1, scratchRect);
    }

    private void setViewportDepthFar(int width, int height) {
        memPutFloat(scratchRect, 0f);
        memPutFloat(scratchRect + 4, 0f);
        memPutFloat(scratchRect + 8, width);
        memPutFloat(scratchRect + 12, height);
        memPutFloat(scratchRect + 16, 1f);
        memPutFloat(scratchRect + 20, 1f);
        FFI.callV(fnRSSetViewports, ctx(), 1, scratchRect);
    }

    void setForceSkyAtFarPlane(boolean on) {
        if (this.forceSkyAtFarPlane == on) return;
        this.forceSkyAtFarPlane = on;
        boundPipeline = null;
        boundViewportW = -1;
    }

    void onLevelStart() {
        inLevelBeforeOpaque = true;
    }

    void onOpaqueFinished() {
        inLevelBeforeOpaque = false;
        if (pendingMainClear) flushPendingMainClear(true);
    }

    void onLevelEnd() {
        inLevelBeforeOpaque = false;
        if (pendingMainClear) flushPendingMainClear(false);
    }

    private void clearMainNoClear(int argb, @Nullable D3D11Texture depthTex) {
        pendingMainClear = true;
        pendingMainClearColor = argb;
        pendingMainClearDepth = depthTex;
        if (!inLevelBeforeOpaque) {
            flushPendingMainClear(false);
        }
    }

    void flushPendingMainClear(boolean depthTestEqual) {
        if (!pendingMainClear) return;
        pendingMainClear = false;
        int argb = pendingMainClearColor;
        D3D11Texture depthTex = pendingMainClearDepth;
        pendingMainClearDepth = null;
        D3D11Context sc = device.swapchain();
        long bbRtv = sc.backBufferView();
        int w = sc.width(), h = sc.height();
        if (bbRtv == NULL || w <= 0 || h <= 0) return;
        long ctx = ctx();
        InternalShaders internal = device.internal;
        long tSub = dev.dx11mod.DeepProfile.ENABLED ? device.gpuTimers.beginSub() : 0L;
        try {
            if (FFI.callI(fnMap, ctx, internal.clearConstants, 0, D3D11_MAP_WRITE_DISCARD, 0, scratchRect) == 0) {
                long ptr = memGetAddress(scratchRect);
                memPutFloat(ptr, ARGB.redFloat(argb));
                memPutFloat(ptr + 4, ARGB.greenFloat(argb));
                memPutFloat(ptr + 8, ARGB.blueFloat(argb));
                memPutFloat(ptr + 12, ARGB.alphaFloat(argb));
                memPutFloat(ptr + 16, 1.0f);
                FFI.callV(fnUnmap, ctx, internal.clearConstants, 0);
            }
            boolean useDepth = depthTestEqual && depthTex != null && !depthTex.isClosed();
            long dsv = useDepth ? depthTex.depthStencilView(0) : NULL;
            memPutAddress(scratch, bbRtv);
            FFI.callV(fnOMSetRenderTargets, ctx, 1, scratch, dsv);
            invalidateConflictingSrvs(sc.backBufferTexture(), useDepth ? depthTex.resource : NULL);
            setViewport(w, h);
            setScissor(0, 0, w, h);
            long vs = useDepth ? internal.vertexShaderFar : internal.vertexShader;
            long ds = useDepth ? internal.readDepthEqual : internal.noDepth;
            FFI.callV(fnIASetInputLayout, ctx, NULL);
            FFI.callV(fnIASetPrimitiveTopology, ctx, D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
            FFI.callV(fnVSSetShader, ctx, vs, NULL, 0);
            FFI.callV(fnPSSetShader, ctx, internal.clearColorPixelShader, NULL, 0);
            memPutAddress(scratch, internal.clearConstants);
            FFI.callV(fnPSSetCB, ctx, 0, 1, scratch);
            FFI.callV(fnOMSetBlendState, ctx, internal.opaqueBlend, ZERO_FLOAT4, 0xFFFFFFFFL);
            FFI.callV(fnOMSetDepthStencilState, ctx, ds, 0);
            FFI.callV(fnRSSetState, ctx, internal.noCullScissor);
            FFI.callV(fnDraw, ctx, 3, 0);
            if (dev.dx11mod.DeepProfile.ENABLED) {
                dev.dx11mod.DeepProfile.d3dDraws++;
                dev.dx11mod.DeepProfile.d3dRtvBinds++;
                dev.dx11mod.DeepProfile.d3dVsBinds++;
                dev.dx11mod.DeepProfile.d3dPsBinds++;
                dev.dx11mod.DeepProfile.d3dCbBinds++;
            }
            boundPipeline = null;
            boundRtv = bbRtv;
            boundDsv = dsv;
            boundRtvRes = -1;
            boundDsvRes = useDepth ? depthTex.resource : NULL;
            boundInputLayout = NULL;
            boundTopology = D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST;
            boundVs = vs;
            boundPs = internal.clearColorPixelShader;
            boundBlendState = internal.opaqueBlend;
            boundDepthState = ds;
            boundRasterState = internal.noCullScissor;
            boundViewportW = w;
            boundViewportH = h;
            boundPsCb[0] = internal.clearConstants;
            boundPsFirst[0] = 0;
            boundPsCount[0] = 2;
        } finally {
            if (tSub != 0L) device.gpuTimers.endSub("Clear", tSub);
        }
    }

    private void setScissor(int x, int y, int width, int height) {
        memPutInt(scratchRect, x);
        memPutInt(scratchRect + 4, y);
        memPutInt(scratchRect + 8, x + width);
        memPutInt(scratchRect + 12, y + height);
        FFI.callV(fnRSSetScissorRects, ctx(), 1, scratchRect);
    }

    private void clearRtv(long rtv, int argb) {
        memPutFloat(scratchRect, ARGB.redFloat(argb));
        memPutFloat(scratchRect + 4, ARGB.greenFloat(argb));
        memPutFloat(scratchRect + 8, ARGB.blueFloat(argb));
        memPutFloat(scratchRect + 12, ARGB.alphaFloat(argb));
        FFI.callV(fnClearRtv, ctx(), rtv, scratchRect);
    }

    private void clearDsv(long dsv, double depth) {
        FFI.callClearDsv(fnClearDsv, ctx(), dsv, D3D11_CLEAR_DEPTH, (float) depth);
    }

    private long sectionMirror;
    private int sectionMirrorCapacity;
    @Nullable private D3D11Buffer sectionMirrorSource;
    private int sectionMirrorVersion;
    private long boundInstanceBuffer = -1;

    void drawSection(D3D11RenderPass pass, GpuBufferSlice section, int firstIndex, int indexCount) {
        long c0 = FFI.callCount;
        try {
            D3D11Buffer source = (D3D11Buffer) section.buffer();
            syncSectionMirror(source);
            if (!prepareDraw(pass)) return;
            if (pass.indexBuffer == null || pass.indexBuffer.resource == NULL) return;
            bindIndexBuffer(pass.indexBuffer.resource, pass.indexType == VertexFormat.IndexType.SHORT ? DXGI_FORMAT_R16_UINT : DXGI_FORMAT_R32_UINT, pass.indexBuffer.streamOffset);
            FFI.callV(fnDrawIndexedInstanced, ctx(), indexCount, 1, firstIndex, baseVertex(pass), (int) (section.offset() >>> 4));
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    private void syncSectionMirror(D3D11Buffer source) {
        int size = (int) ((source.size() + 15) & ~15L);
        if (sectionMirrorCapacity < size) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long old = sectionMirror;
                sectionMirror = NULL;
                sectionMirrorCapacity = 0;
                sectionMirrorSource = null;
                if (old != NULL) {
                    if (boundInstanceBuffer == old) boundInstanceBuffer = -1;
                    release(old);
                }
                ByteBuffer desc = stack.calloc(4, 24);
                desc.putInt(0, size + 96).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, D3D11_BIND_VERTEX_BUFFER);
                PointerBuffer p = stack.callocPointer(1);
                check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(section mirror)");
                sectionMirror = p.get(0);
                sectionMirrorCapacity = size;
                invalidateState();
            }
        }
        if (sectionMirrorSource == source && sectionMirrorVersion == source.version) return;
        sectionMirrorSource = source;
        sectionMirrorVersion = source.version;
        int length = (int) source.size();
        memPutInt(scratchRect, 0);
        memPutInt(scratchRect + 4, 0);
        memPutInt(scratchRect + 8, 0);
        memPutInt(scratchRect + 12, length);
        memPutInt(scratchRect + 16, 1);
        memPutInt(scratchRect + 20, 1);
        if (source.cpu != null) {
            FFI.callV(fnUpdateSubresource, ctx(), sectionMirror, 0, scratchRect, memAddress(source.cpu), 0, 0);
        } else {
            ByteBuffer data = source.read(0, length);
            FFI.callV(fnUpdateSubresource, ctx(), sectionMirror, 0, scratchRect, memAddress(data), 0, 0);
            memFree(data);
        }
    }

    void drawIndexed(D3D11RenderPass pass, int baseVertex, int firstIndex, int indexCount, int instanceCount) {
        long c0 = FFI.callCount;
        try {
            if (!prepareDraw(pass)) return;
            baseVertex += baseVertex(pass);
            if (pass.pipeline.info.getVertexFormatMode() == VertexFormat.Mode.TRIANGLE_FAN) {
                if (!warnedIndexedFan) {
                    warnedIndexedFan = true;
                    DX11Mod.LOGGER.debug("Converting indexed triangle fans assuming sequential indices");
                }
                drawFan(baseVertex + firstIndex, indexCount);
                return;
            }
            if (pass.indexBuffer == null || pass.indexBuffer.resource == NULL) return;
            int format = pass.indexType == VertexFormat.IndexType.SHORT ? DXGI_FORMAT_R16_UINT : DXGI_FORMAT_R32_UINT;
            bindIndexBuffer(pass.indexBuffer.resource, format, pass.indexBuffer.streamOffset);
            if (instanceCount > 1) {
                FFI.callV(fnDrawIndexedInstanced, ctx(), indexCount, instanceCount, firstIndex, baseVertex, 0);
            } else {
                FFI.callV(fnDrawIndexed, ctx(), indexCount, firstIndex, baseVertex);
            }
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    void draw(D3D11RenderPass pass, int firstVertex, int vertexCount) {
        long c0 = FFI.callCount;
        try {
            if (tryDhHardwareCopy(pass)) return;
            if (!prepareDraw(pass)) return;
            firstVertex += baseVertex(pass);
            if (pass.pipeline.info.getVertexFormatMode() == VertexFormat.Mode.TRIANGLE_FAN) {
                drawFan(firstVertex, vertexCount);
            } else {
                FFI.callV(fnDraw, ctx(), vertexCount, firstVertex);
                if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
            }
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    private boolean tryDhHardwareCopy(D3D11RenderPass pass) {
        D3D11Pipeline pipeline = pass.pipeline;
        if (pipeline == null || !pipeline.isDhCopy || pass.directBackBuffer || pass.scissor.enabled()
                || pass.colorRes == NULL || pipeline.texBindingIds.length != 1) {
            return false;
        }
        D3D11RenderPass.TextureBinding binding = pass.flatTextures.getById(pipeline.texBindingIds[0]);
        if (binding == null) return false;
        D3D11Texture src = binding.view().texture();
        if (src.resource == NULL || src.resource == pass.colorRes || src.cubemap || src.dhUint4Packed
                || src.getFormat() != TextureFormat.RGBA8
                || src.getWidth(0) != pass.targetWidth || src.getHeight(0) != pass.targetHeight) {
            return false;
        }
        if (dev.dx11mod.DhCompat.ZERO_COPY && dev.dx11mod.DhCompat.inDiscardableCopy()
                && pass.colorTexture != null && pass.colorView != null
                && src.resource != nativeColorTex && pass.colorTexture.resource != nativeColorTex
                && src != backBufferMainTex && pass.colorTexture != backBufferMainTex
                && src.resource != device.swapchain().backBufferTexture()
                && pass.colorTexture.resource != device.swapchain().backBufferTexture()
                && D3D11Texture.canSwapBacking(src, pass.colorTexture)) {
            long oldSrcRes = src.resource;
            long oldDstRes = pass.colorTexture.resource;
            D3D11Texture.swapBacking(src, pass.colorTexture, binding.view(), pass.colorView);
            onTextureSwapped(oldSrcRes, oldDstRes);
            return true;
        }
        if (!pass.targetsBound) {
            device.gpuTimers.passOpened(pass.passLabel);
            pass.targetsBound = true;
        }
        FFI.callCopySubresourceRegion(fnCopySubresourceRegion, ctx(), pass.colorRes, 0, 0, 0, 0, src.resource, 0, NULL);
        return true;
    }

    private void drawFan(int firstVertex, int vertexCount) {
        int triangles = vertexCount - 2;
        if (triangles <= 0) return;
        if (fanTrianglesCapacity < triangles) {
            long oldFan = fanIndexBuffer;
            fanIndexBuffer = NULL;
            int prevCap = fanTrianglesCapacity;
            fanTrianglesCapacity = 0;
            if (oldFan != NULL) {
                if (boundIndexBuffer == oldFan) {
                    boundIndexBuffer = -1;
                    boundIndexFormat = -1;
                }
                release(oldFan);
            }
            int newCap = Math.max(triangles, Math.max(1024, prevCap * 2));
            int indexCap = newCap * 3;
            ByteBuffer initial = memAlloc((indexCap + 64) * 4);
            try {
                long dst = memAddress(initial);
                for (int i = 0; i < newCap; i++) {
                    memPutInt(dst + i * 12L, 0);
                    memPutInt(dst + i * 12L + 4, i + 1);
                    memPutInt(dst + i * 12L + 8, i + 2);
                }
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    ByteBuffer desc = stack.calloc(4, 24);
                    desc.putInt(0, indexCap * 4).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, D3D11_BIND_INDEX_BUFFER);
                    ByteBuffer sub = stack.calloc(8, 24);
                    sub.putLong(0, dst);
                    PointerBuffer p = stack.callocPointer(1);
                    check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), memAddress(sub), memAddress(p)), "CreateBuffer(fan indices)");
                    fanIndexBuffer = p.get(0);
                    fanTrianglesCapacity = newCap;
                }
            } finally {
                memFree(initial);
            }
        }
        int indexCount = triangles * 3;
        bindIndexBuffer(fanIndexBuffer, DXGI_FORMAT_R32_UINT);
        FFI.callV(fnDrawIndexed, ctx(), indexCount, 0, firstVertex);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
    }

    private void bindVertexBuffers(D3D11RenderPass pass, D3D11Pipeline pipeline) {
        int stride = pipeline.vertexStride;
        long vb = pass.vertexBuffer != null ? pass.vertexBuffer.vertexResource() : NULL;
        int vbOffset = pass.vertexBuffer != null ? pass.vertexBuffer.streamOffset : 0;
        int vbCount = pipeline.batchedChunkSections ? 3 : pipeline.usesMissingAttributes ? 2 : 1;
        long instanceVb = pipeline.batchedChunkSections ? sectionMirror : NULL;
        if (vb != boundVertexBuffer || vbOffset != boundVertexOffset || stride != boundStride || vbCount != boundVertexBufferCount || instanceVb != boundInstanceBuffer) {
            boundVertexBuffer = vb;
            boundVertexOffset = vbOffset;
            boundStride = stride;
            boundVertexBufferCount = vbCount;
            boundInstanceBuffer = instanceVb;
            regionBoundVertices = regionBoundSlots = -1;
            memPutAddress(scratch, vb);
            memPutAddress(scratch + 8, device.zeroVertexBuffer);
            memPutAddress(scratch + 16, instanceVb);
            memPutInt(scratchIntsA, stride);
            memPutInt(scratchIntsA + 4, 0);
            memPutInt(scratchIntsA + 8, 16);
            memPutInt(scratchIntsB, vbOffset);
            memPutInt(scratchIntsB + 4, 0);
            memPutInt(scratchIntsB + 8, 0);
            FFI.callV(fnIASetVertexBuffers, ctx(), 0, vbCount, scratch, scratchIntsA, scratchIntsB);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dVbBinds++;
        }
    }

    void drawRegion(D3D11RenderPass pass, D3D11Pipeline regionPipeline, long vertices, long slots, GpuBufferSlice frame,
                    long table, long quadIndices, int[] baseVertex, int[] indexCount, int runs) {
        try {
            if (!beginRegion(pass, regionPipeline, vertices, slots, frame, table)) return;
            long c0 = FFI.callCount;
            bindIndexBuffer(quadIndices, DXGI_FORMAT_R16_UINT);
            long ctx = ctx();
            for (int i = 0; i < runs; i++) {
                FFI.callV(fnDrawIndexed, ctx, indexCount[i], 0, baseVertex[i]);
                if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
            }
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        } finally {
            endRegion(pass);
        }
    }

    void drawRegionIndexed(long indexBuffer, int indexFormat, int firstIndex, int indexCount, int baseVertex) {
        long c0 = FFI.callCount;
        bindIndexBuffer(indexBuffer, indexFormat);
        FFI.callV(fnDrawIndexed, ctx(), indexCount, firstIndex, baseVertex);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
        if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
    }

    private @Nullable D3D11Pipeline regionSavedPipeline;
    private @Nullable D3D11Buffer regionSavedVertices;
    private @Nullable GpuBufferSlice regionSavedFrame;
    private boolean regionActive;
    private boolean inPulledOrEntities;
    private long regionBoundVertices = -1, regionBoundSlots = -1;

    boolean beginRegion(D3D11RenderPass pass, D3D11Pipeline regionPipeline, long vertices, long slots, GpuBufferSlice frame, long table) {
        long c0 = FFI.callCount;
        try {
            if (!regionActive) {
                regionActive = true;
                regionSavedPipeline = pass.pipeline;
                regionSavedVertices = pass.vertexBuffer;
                regionSavedFrame = pass.uniforms.get(ShaderCompiler.REGION_FRAME_BLOCK);
            }
            pass.uniforms.put(ShaderCompiler.REGION_FRAME_BLOCK, frame);
            pass.pipeline = regionPipeline;
            pass.vertexBuffer = null;
            directConstantBufferName = ShaderCompiler.REGION_BLOCK;
            directConstantBuffer = table;
            skipVertexBuffers = true;
            boolean ok;
            try {
                ok = prepareDraw(pass);
            } finally {
                skipVertexBuffers = false;
            }
            if (!ok) return false;
            if (vertices != regionBoundVertices || slots != regionBoundSlots) {
                memPutAddress(scratch, vertices);
                memPutAddress(scratch + 8, slots);
                memPutInt(scratchIntsA, TerrainMesh.COMPACT_STRIDE);
                memPutInt(scratchIntsA + 4, 1);
                memPutInt(scratchIntsB, 0);
                memPutInt(scratchIntsB + 4, 0);
                FFI.callV(fnIASetVertexBuffers, ctx(), 0, 2, scratch, scratchIntsA, scratchIntsB);
                regionBoundVertices = vertices;
                regionBoundSlots = slots;
            }
            boundVertexBuffer = -1;
            return true;
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    private static final int DIRECT_NONE = 0, DIRECT_PULLED = 1, DIRECT_ENTITY = 2, DIRECT_MAP = 3;
    private int directKind = DIRECT_NONE;
    private long directPullSections, directPullVerts;
    private long directEntVerts, directEntParts, directEntInsts;

    private java.util.@Nullable Map<String, Long> directShaderResources;
    private final java.util.Map<String, Long> pulledResources = new java.util.HashMap<>();

    boolean beginPulled(D3D11RenderPass pass, D3D11Pipeline pulledPipeline, GpuBufferSlice frame, long sectionsSrv, long verticesSrv, long instances) {
        inPulledOrEntities = true;
        if (!regionActive) {
            regionActive = true;
            regionSavedPipeline = pass.pipeline;
            regionSavedVertices = pass.vertexBuffer;
            regionSavedFrame = pass.uniforms.get(ShaderCompiler.REGION_FRAME_BLOCK);
        }
        pass.uniforms.put(ShaderCompiler.REGION_FRAME_BLOCK, frame);
        pass.pipeline = pulledPipeline;
        pass.vertexBuffer = null;
        if (pulledPipeline.pack != null) {
            pulledResources.put(ShaderCompiler.PULL_SECTIONS, sectionsSrv);
            pulledResources.put(ShaderCompiler.PULL_VERTICES, verticesSrv);
            directShaderResources = pulledResources;
            directKind = DIRECT_MAP;
        } else {
            directPullSections = sectionsSrv;
            directPullVerts = verticesSrv;
            directShaderResources = null;
            directKind = DIRECT_PULLED;
        }
        skipVertexBuffers = true;
        boolean ok;
        try {
            ok = prepareDraw(pass);
        } finally {
            skipVertexBuffers = false;
        }
        if (!ok) return false;
        if (boundVertexBuffer != instances || boundStride != TerrainPages.INSTANCE_BYTES || boundVertexBufferCount != 1) {
            boundVertexBuffer = instances;
            boundStride = TerrainPages.INSTANCE_BYTES;
            boundVertexBufferCount = 1;
            boundInstanceBuffer = -1;
            regionBoundVertices = regionBoundSlots = -1;
            memPutAddress(scratch, instances);
            memPutInt(scratchIntsA, TerrainPages.INSTANCE_BYTES);
            memPutInt(scratchIntsB, 0);
            FFI.callV(fnIASetVertexBuffers, ctx(), 0, 1, scratch, scratchIntsA, scratchIntsB);
        }
        return true;
    }

    private final java.util.Map<String, Long> entityResources = new java.util.HashMap<>();

    boolean beginEntities(D3D11RenderPass pass, D3D11Pipeline entityPipeline, long verticesSrv, long partsSrv, long instancesSrv, long slots) {
        inPulledOrEntities = true;
        if (!regionActive) {
            regionActive = true;
            regionSavedPipeline = pass.pipeline;
            regionSavedVertices = pass.vertexBuffer;
            regionSavedFrame = pass.uniforms.get(ShaderCompiler.REGION_FRAME_BLOCK);
        }
        pass.pipeline = entityPipeline;
        pass.vertexBuffer = null;
        if (entityPipeline.pack != null) {
            entityResources.put(ShaderCompiler.ENTITY_VERTICES, verticesSrv);
            entityResources.put(ShaderCompiler.ENTITY_PARTS, partsSrv);
            entityResources.put(ShaderCompiler.ENTITY_INSTANCES, instancesSrv);
            directShaderResources = entityResources;
            directKind = DIRECT_MAP;
        } else {
            directEntVerts = verticesSrv;
            directEntParts = partsSrv;
            directEntInsts = instancesSrv;
            directShaderResources = null;
            directKind = DIRECT_ENTITY;
        }
        skipVertexBuffers = true;
        boolean ok;
        try {
            ok = prepareDraw(pass);
        } finally {
            skipVertexBuffers = false;
        }
        if (!ok) return false;
        if (boundVertexBuffer != slots || boundStride != EntityInstancer.SLOT_BYTES || boundVertexBufferCount != 1) {
            boundVertexBuffer = slots;
            boundStride = EntityInstancer.SLOT_BYTES;
            boundVertexBufferCount = 1;
            boundInstanceBuffer = -1;
            regionBoundVertices = regionBoundSlots = -1;
            memPutAddress(scratch, slots);
            memPutInt(scratchIntsA, EntityInstancer.SLOT_BYTES);
            memPutInt(scratchIntsB, 0);
            FFI.callV(fnIASetVertexBuffers, ctx(), 0, 1, scratch, scratchIntsA, scratchIntsB);
        }
        return true;
    }

    void setEntityVertices(D3D11Pipeline entityPipeline, long verticesSrv) {
        int slot = entityPipeline.entityVerticesSlot;
        if (slot < 0) return;
        if (slot < MAX_SLOTS) {
            if (boundVsSrv[slot] == verticesSrv) return;
            boundVsSrv[slot] = verticesSrv;
            boundVsSrvRes[slot] = NULL;
        }
        directEntVerts = verticesSrv;
        if (entityPipeline.pack != null) entityResources.put(ShaderCompiler.ENTITY_VERTICES, verticesSrv);
        memPutAddress(scratch, verticesSrv);
        FFI.callV(fnVSSetSRV, ctx(), slot, 1, scratch);
    }

    void drawEntities(long quadIndices, int quads, int instanceCount, int startInstance) {
        bindIndexBuffer(quadIndices, DXGI_FORMAT_R32_UINT);
        FFI.callV(fnDrawIndexedInstanced, ctx(), quads * 6, instanceCount, 0, 0, startInstance);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
    }

    void drawEntitiesSorted(long indexBuffer, int firstIndex, int indexCount, int baseSlot) {
        bindIndexBuffer(indexBuffer, DXGI_FORMAT_R32_UINT);
        FFI.callV(fnDrawIndexedInstanced, ctx(), indexCount, 1, firstIndex, 0, baseSlot);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
    }

    void setPulledVertices(D3D11Pipeline pulledPipeline, long verticesSrv) {
        int slot = pulledPipeline.pulledVerticesSlot;
        if (slot < 0) return;
        if (slot < MAX_SLOTS) {
            if (boundVsSrv[slot] == verticesSrv) return;
            boundVsSrv[slot] = verticesSrv;
            boundVsSrvRes[slot] = NULL;
        }
        directPullVerts = verticesSrv;
        if (pulledPipeline.pack != null) pulledResources.put(ShaderCompiler.PULL_VERTICES, verticesSrv);
        memPutAddress(scratch, verticesSrv);
        FFI.callV(fnVSSetSRV, ctx(), slot, 1, scratch);
    }

    void drawPulled(long quadIndices, int indexCount, int instanceCount, int startInstance) {
        bindIndexBuffer(quadIndices, DXGI_FORMAT_R32_UINT);
        FFI.callV(fnDrawIndexedInstanced, ctx(), indexCount, instanceCount, 0, 0, startInstance);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
    }

    void drawPulledSection(long indexBuffer, int indexFormat, int indexCount, int instance) {
        bindIndexBuffer(indexBuffer, indexFormat);
        FFI.callV(fnDrawIndexedInstanced, ctx(), indexCount, 1, 0, 0, instance);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
    }

    void drawPulledIndirect(long quadIndices, long args, int argsOffset) {
        bindIndexBuffer(quadIndices, DXGI_FORMAT_R32_UINT);
        FFI.callV(fnDrawIndexedInstancedIndirect, ctx(), args, argsOffset);
    }

    void endRegion(D3D11RenderPass pass) {
        inPulledOrEntities = false;
        directConstantBufferName = null;
        directConstantBuffer = NULL;
        directShaderResources = null;
        directKind = DIRECT_NONE;
        if (!regionActive) return;
        regionActive = false;
        pass.pipeline = regionSavedPipeline;
        pass.vertexBuffer = regionSavedVertices;
        if (regionSavedFrame != null) pass.uniforms.put(ShaderCompiler.REGION_FRAME_BLOCK, regionSavedFrame);
        else pass.uniforms.remove(ShaderCompiler.REGION_FRAME_BLOCK);
        regionSavedPipeline = null;
        regionSavedVertices = null;
        regionSavedFrame = null;
    }

    private boolean skipVertexBuffers;

    private @Nullable String directConstantBufferName;
    private long directConstantBuffer;

    void drawIndexedFast(D3D11RenderPass pass, java.util.Collection<String> dynamicUniforms, int firstIndex, int indexCount) {
        D3D11Pipeline pipeline = pass.pipeline;
        if (pipeline == null || !pipeline.isValid()) return;
        if (boundPipeline != pipeline || pipeline.info.getVertexFormatMode() == VertexFormat.Mode.TRIANGLE_FAN) {
            drawIndexed(pass, 0, firstIndex, indexCount, 1);
            return;
        }
        if (pass.depthTexture != null && pipeline.info.isWriteDepth()) {
            pass.depthTexture.cleanUnitDepth = false;
        }
        if (pass.indexBuffer == null || pass.indexBuffer.resource == NULL) return;
        long c0 = FFI.callCount;
        try {
            ensureTargetsBound(pass);
            bindVertexBuffers(pass, pipeline);
            for (String name : dynamicUniforms) {
                int slot = pipeline.constantBufferSlot(name);
                if (slot >= 0) bindUniformSlot(pipeline, slot, pass.flatUniforms.get(name));
            }
            bindIndexBuffer(pass.indexBuffer.resource, pass.indexType == VertexFormat.IndexType.SHORT ? DXGI_FORMAT_R16_UINT : DXGI_FORMAT_R32_UINT, pass.indexBuffer.streamOffset);
            FFI.callV(fnDrawIndexed, ctx(), indexCount, firstIndex, baseVertex(pass));
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    private static int baseVertex(D3D11RenderPass pass) {
        return pass.vertexBuffer != null ? pass.vertexBuffer.baseVertex() : 0;
    }

    private void bindUniformSlot(D3D11Pipeline pipeline, int slot, @Nullable GpuBufferSlice slice) {
        int bit = 1 << slot;
        boolean needVs = (pipeline.vsCbMask & bit) != 0;
        boolean needPs = (pipeline.psCbMask & bit) != 0;
        if (!needVs && !needPs) return;

        long cb = NULL;
        int first = 0, count = 16;
        long ctx1 = device.context1;
        if (slice != null) {
            D3D11Buffer source = (D3D11Buffer) slice.buffer();
            if (ctx1 != NULL && source.cpu != null && (slice.offset() & 255L) == 0) {
                cb = source.constantBufferMirror();
                first = (int) (slice.offset() >>> 4);
                count = Math.max(16, (int) (((slice.length() + 255L) & ~255L) >>> 4));
            } else if (source.cpu != null && slice.offset() == 0 && source.tryPromoteStaticCb()) {
                cb = source.staticConstantBuffer();
                count = (int) (((source.size() + 255L) & ~255L) >>> 4);
            } else {
                ConstantBufferSlot copy = constantBuffers[slot];
                cb = copy.upload(slice);
                count = copy.capacity >>> 4;
            }
        }
        boolean updateVs = needVs && (boundVsCb[slot] != cb || boundVsFirst[slot] != first || boundVsCount[slot] != count);
        boolean updatePs = needPs && (boundPsCb[slot] != cb || boundPsFirst[slot] != first || boundPsCount[slot] != count);
        if (!updateVs && !updatePs) return;

        memPutAddress(scratch, cb);
        if (ctx1 != NULL) {
            ensureCtx1Vtable(ctx1);
            memPutInt(scratchIntsA, first);
            memPutInt(scratchIntsB, count);
            if (updateVs) {
                boundVsCb[slot] = cb;
                boundVsFirst[slot] = first;
                boundVsCount[slot] = count;
                FFI.callV(fnVSSetCB1, ctx1, slot, 1, scratch, scratchIntsA, scratchIntsB);
                if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dCbBinds++;
            }
            if (updatePs) {
                boundPsCb[slot] = cb;
                boundPsFirst[slot] = first;
                boundPsCount[slot] = count;
                FFI.callV(fnPSSetCB1, ctx1, slot, 1, scratch, scratchIntsA, scratchIntsB);
                if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dCbBinds++;
            }
        } else {
            long ctx = ctx();
            if (updateVs) {
                boundVsCb[slot] = cb;
                boundVsFirst[slot] = first;
                boundVsCount[slot] = count;
                FFI.callV(fnVSSetCB, ctx, slot, 1, scratch);
                if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dCbBinds++;
            }
            if (updatePs) {
                boundPsCb[slot] = cb;
                boundPsFirst[slot] = first;
                boundPsCount[slot] = count;
                FFI.callV(fnPSSetCB, ctx, slot, 1, scratch);
                if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dCbBinds++;
            }
        }
    }

    private void bindPipelineState(D3D11Pipeline pipeline, boolean directBackBuffer) {
        if (boundPipeline == pipeline && boundPipelineNative == directBackBuffer) return;
        boundPipeline = pipeline;
        boundPipelineNative = directBackBuffer;
        long ctx = ctx();
        long vs = directBackBuffer ? pipeline.vertexShaderNative : pipeline.vertexShader;
        if (vs != boundVs) {
            boundVs = vs;
            FFI.callV(fnVSSetShader, ctx, vs, NULL, 0);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dVsBinds++;
        }
        long ps = pipeline.pixelShader;
        if (ps != boundPs) {
            boundPs = ps;
            FFI.callV(fnPSSetShader, ctx, ps, NULL, 0);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dPsBinds++;
        }
        long il = pipeline.inputLayout;
        if (il != boundInputLayout) {
            boundInputLayout = il;
            FFI.callV(fnIASetInputLayout, ctx, il);
        }
        int topo = pipeline.topology;
        if (topo != boundTopology) {
            boundTopology = topo;
            FFI.callV(fnIASetPrimitiveTopology, ctx, topo);
        }
        long bs = pipeline.blendState;
        if (bs != boundBlendState) {
            boundBlendState = bs;
            FFI.callV(fnOMSetBlendState, ctx, bs, ZERO_FLOAT4, 0xFFFFFFFFL);
        }
        long ds = forceSkyAtFarPlane ? device.internal.readDepthEqual : pipeline.depthState;
        if (ds != boundDepthState) {
            boundDepthState = ds;
            FFI.callV(fnOMSetDepthStencilState, ctx, ds, 0);
        }
        long rs = directBackBuffer ? pipeline.rasterStateNative : pipeline.rasterState;
        if (rs != boundRasterState) {
            boundRasterState = rs;
            FFI.callV(fnRSSetState, ctx, rs);
        }
    }

    private void bindFullscreenState(long ps, long ds) {
        boundPipeline = null;
        long ctx = ctx();
        InternalShaders internal = device.internal;
        if (boundInputLayout != NULL) {
            boundInputLayout = NULL;
            FFI.callV(fnIASetInputLayout, ctx, NULL);
        }
        if (boundTopology != D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST) {
            boundTopology = D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST;
            FFI.callV(fnIASetPrimitiveTopology, ctx, D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        }
        if (boundVs != internal.vertexShader) {
            boundVs = internal.vertexShader;
            FFI.callV(fnVSSetShader, ctx, internal.vertexShader, NULL, 0);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dVsBinds++;
        }
        if (boundPs != ps) {
            boundPs = ps;
            FFI.callV(fnPSSetShader, ctx, ps, NULL, 0);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dPsBinds++;
        }
        if (boundBlendState != internal.opaqueBlend) {
            boundBlendState = internal.opaqueBlend;
            FFI.callV(fnOMSetBlendState, ctx, internal.opaqueBlend, ZERO_FLOAT4, 0xFFFFFFFFL);
        }
        if (boundDepthState != ds) {
            boundDepthState = ds;
            FFI.callV(fnOMSetDepthStencilState, ctx, ds, 0);
        }
        if (boundRasterState != internal.noCullScissor) {
            boundRasterState = internal.noCullScissor;
            FFI.callV(fnRSSetState, ctx, internal.noCullScissor);
        }
    }

    private boolean prepareDraw(D3D11RenderPass pass) {
        D3D11Pipeline pipeline = pass.pipeline;
        if (pipeline == null || !pipeline.isValid()) return false;
        if (backBufferDirty && !mainTexMirrored && backBufferMainTex != null && passReadsMainColor(pass, pipeline)) {
            syncBackBufferToMainColor(backBufferMainTex);
            pass.targetsBound = false;
        }
        ensureTargetsBound(pass);
        if (pass.depthTexture != null) {
            if (pass.depthTexture.pendingDepthClear && pipeline.usesDepth) {
                flushPendingDepthClear(pass.depthTexture);
            }
            if (pipeline.info.isWriteDepth()) {
                pass.depthTexture.cleanUnitDepth = false;
            }
        }
        long ctx = ctx();
        bindPipelineState(pipeline, pass.directBackBuffer);

        if (!skipVertexBuffers) bindVertexBuffers(pass, pipeline);

        if (pipeline.cbNames.length > 0) bindConstantBuffers(pass, pipeline, ctx);

        if (pass.packTargets != pipeline.pack) {
            if (pipeline.pack != null) {
                pipeline.pack.bindTargets(device.gpuBridge());
                boundRtv = -1;
                boundDsv = -1;
                boundRtvRes = -1;
                boundDsvRes = -1;
                boundViewportW = -1;
                boundViewportH = -1;
                Arrays.fill(boundVsSrv, -1L);
                Arrays.fill(boundPsSrv, -1L);
                Arrays.fill(boundVsSrvRes, -1L);
                Arrays.fill(boundPsSrvRes, -1L);
            } else if (pass.colorRtv != boundRtv || pass.dsv != boundDsv) {
                memPutAddress(scratch, pass.colorRtv);
                FFI.callV(fnOMSetRenderTargets, ctx, 1, scratch, pass.dsv);
                boundRtv = pass.colorRtv;
                boundDsv = pass.dsv;
                boundRtvRes = pass.colorRes;
                boundDsvRes = pass.dsvRes;
                invalidateConflictingSrvs(pass.colorRes, pass.dsvRes);
            }
            pass.packTargets = pipeline.pack;
        }
        boolean packResources = pipeline.pack != null && pipeline.pack.ownsResources();
        if (packResources) {
            pipeline.pack.bindResources(device.gpuBridge(), pipeline, device.gpuBridge().wrapPass(pass, directShaderResources));
            Arrays.fill(boundVsSrv, -1L);
            Arrays.fill(boundPsSrv, -1L);
            Arrays.fill(boundVsSrvRes, -1L);
            Arrays.fill(boundPsSrvRes, -1L);
            Arrays.fill(boundVsSampler, -1L);
            Arrays.fill(boundPsSampler, -1L);
            Arrays.fill(boundVsCb, -1L);
            Arrays.fill(boundVsFirst, -1);
            Arrays.fill(boundVsCount, -1);
            Arrays.fill(boundPsCb, -1L);
            Arrays.fill(boundPsFirst, -1);
            Arrays.fill(boundPsCount, -1);
        }
        if (!packResources && pipeline.texNames.length > 0) {
            bindShaderResources(pass, pipeline, ctx);
        }

        if (pass.scissor.enabled()) {
            int sy = pass.directBackBuffer
                    ? Math.max(0, pass.targetHeight - pass.scissor.y() - pass.scissor.height())
                    : pass.scissor.y();
            setScissorCached(pass.scissor.x(), sy, pass.scissor.width(), pass.scissor.height());
        } else {
            setScissorCached(0, 0, pass.targetWidth, pass.targetHeight);
        }
        if (dev.dx11mod.DeepProfile.ENABLED && !loggedGuiBeforeBlurDraw
                && dev.dx11mod.FlightBench.flying() && pass.passLabel != null
                && "GUI before blur".equals(pass.passLabel.get())) {
            loggedGuiBeforeBlurDraw = true;
            dev.dx11mod.DX11Mod.LOGGER.info("[gui-diag] GUI before blur: pipeline={} blend={} depth={} target={}x{}",
                    pipeline.info.getLocation(), pipeline.info.getBlendFunction().isPresent(),
                    pipeline.usesDepth, pass.targetWidth, pass.targetHeight);
        }
        return true;
    }

    private void bindConstantBuffers(D3D11RenderPass pass, D3D11Pipeline pipeline, long ctx) {
        long ctx1 = device.context1;
        String[] names = pipeline.cbNames;
        int[] slots = pipeline.cbSlots;
        int[] bindingIds = pipeline.cbBindingIds;
        int vsMask = pipeline.vsCbMask;
        int psMask = pipeline.psCbMask;
        int vsMin = MAX_SLOTS, vsMax = -1;
        int psMin = MAX_SLOTS, psMax = -1;
        D3D11RenderPass.FlatUniformMap uniforms = pass.flatUniforms;

        for (int i = 0; i < names.length; i++) {
            int slot = slots[i];
            int bit = 1 << slot;
            boolean needVs = (vsMask & bit) != 0;
            boolean needPs = (psMask & bit) != 0;
            if (!needVs && !needPs) continue;

            String name = names[i];
            long cb = NULL;
            int first = 0, count = 16;
            if (directConstantBufferName != null && (directConstantBufferName == name || directConstantBufferName.equals(name))) {
                cb = directConstantBuffer;
                count = RegionRenderer.TABLE_BYTES >>> 4;
            } else {
                GpuBufferSlice slice = uniforms.getById(bindingIds[i]);
                if (slice != null) {
                    D3D11Buffer source = (D3D11Buffer) slice.buffer();
                    if (ctx1 != NULL && source.cpu != null && (slice.offset() & 255L) == 0) {
                        cb = source.constantBufferMirror();
                        first = (int) (slice.offset() >>> 4);
                        count = Math.max(16, (int) (((slice.length() + 255L) & ~255L) >>> 4));
                    } else if (source.cpu != null && slice.offset() == 0 && source.tryPromoteStaticCb()) {
                        cb = source.staticConstantBuffer();
                        count = (int) (((source.size() + 255L) & ~255L) >>> 4);
                    } else {
                        ConstantBufferSlot copy = constantBuffers[slot];
                        cb = copy.upload(slice);
                        count = copy.capacity >>> 4;
                    }
                }
            }
            if (needVs && (boundVsCb[slot] != cb || boundVsFirst[slot] != first || boundVsCount[slot] != count)) {
                boundVsCb[slot] = cb;
                boundVsFirst[slot] = first;
                boundVsCount[slot] = count;
                if (slot < vsMin) vsMin = slot;
                if (slot > vsMax) vsMax = slot;
            }
            if (needPs && (boundPsCb[slot] != cb || boundPsFirst[slot] != first || boundPsCount[slot] != count)) {
                boundPsCb[slot] = cb;
                boundPsFirst[slot] = first;
                boundPsCount[slot] = count;
                if (slot < psMin) psMin = slot;
                if (slot > psMax) psMax = slot;
            }
        }
        if (vsMin <= vsMax) flushCbRange(true, ctx, ctx1, vsMin, vsMax, boundVsCb, boundVsFirst, boundVsCount);
        if (psMin <= psMax) flushCbRange(false, ctx, ctx1, psMin, psMax, boundPsCb, boundPsFirst, boundPsCount);
    }

    private void flushCbRange(boolean vs, long ctx, long ctx1, int min, int max,
                              long[] cbs, int[] firsts, int[] counts) {
        int n = max - min + 1;
        for (int s = min, j = 0; s <= max; s++, j++) {
            long b = cbs[s];
            if (b == -1L) {
                b = NULL;
                cbs[s] = NULL;
                firsts[s] = 0;
                counts[s] = 16;
            }
            memPutAddress(scratch + (long) j * 8, b);
            if (ctx1 != NULL) {
                memPutInt(scratchIntsA + (long) j * 4, Math.max(0, firsts[s]));
                memPutInt(scratchIntsB + (long) j * 4, Math.max(16, counts[s]));
            }
        }
        if (ctx1 != NULL) {
            ensureCtx1Vtable(ctx1);
            FFI.callV(vs ? fnVSSetCB1 : fnPSSetCB1, ctx1, min, n, scratch, scratchIntsA, scratchIntsB);
        } else {
            FFI.callV(vs ? fnVSSetCB : fnPSSetCB, ctx, min, n, scratch);
        }
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dCbBinds++;
    }

    private void bindShaderResources(D3D11RenderPass pass, D3D11Pipeline pipeline, long ctx) {
        if (directKind == DIRECT_NONE && !pipeline.hasTexelBuffers
                && lastResPipeline == pipeline && lastResPassSeq == pass.textureBindSeq) {
            return;
        }
        String[] names = pipeline.texNames;
        int[] slots = pipeline.texSlots;
        int[] bindingIds = pipeline.texBindingIds;
        int[] texelUniformIds = pipeline.texelUniformIds;
        TextureFormat[] texelFormats = pipeline.texelFormats;
        int vsSrvMask = pipeline.vsSrvMask, psSrvMask = pipeline.psSrvMask;
        int vsSampMask = pipeline.vsSamplerMask, psSampMask = pipeline.psSamplerMask;
        int vsSrvMin = MAX_SLOTS, vsSrvMax = -1;
        int psSrvMin = MAX_SLOTS, psSrvMax = -1;
        int vsSampMin = MAX_SLOTS, vsSampMax = -1;
        int psSampMin = MAX_SLOTS, psSampMax = -1;
        D3D11RenderPass.FlatTextureMap textures = pass.flatTextures;
        D3D11RenderPass.FlatUniformMap uniforms = pass.flatUniforms;

        for (int i = 0; i < names.length; i++) {
            int slot = slots[i];
            int bit = 1 << slot;
            boolean needVsSrv = (vsSrvMask & bit) != 0;
            boolean needPsSrv = (psSrvMask & bit) != 0;
            boolean needVsSamp = (vsSampMask & bit) != 0;
            boolean needPsSamp = (psSampMask & bit) != 0;
            if (!needVsSrv && !needPsSrv && !needVsSamp && !needPsSamp) continue;

            long srv = NULL, sampler = NULL, texRes = NULL;
            D3D11RenderPass.TextureBinding binding = textures.getById(bindingIds[i]);
            if (binding != null) {
                D3D11Texture bTex = binding.view().texture();
                if (bTex.pendingDepthClear) flushPendingDepthClear(bTex);
                srv = binding.view().shaderResourceView();
                if (srv != NULL) texRes = bTex.resource;
                sampler = binding.sampler().state;
            } else {
                if (directKind == DIRECT_PULLED) {
                    if (slot == pipeline.pulledVerticesSlot) srv = directPullVerts;
                    else if (slot == pipeline.pulledSectionsSlot) srv = directPullSections;
                } else if (directKind == DIRECT_ENTITY) {
                    if (slot == pipeline.entityVerticesSlot) srv = directEntVerts;
                    else if (slot == pipeline.entityPartsSlot) srv = directEntParts;
                    else if (slot == pipeline.entityInstancesSlot) srv = directEntInsts;
                } else if (directKind == DIRECT_MAP && directShaderResources != null) {
                    Long ds = directShaderResources.get(names[i]);
                    if (ds != null) srv = ds;
                }
                if (srv == NULL && texelFormats[i] != null) {
                    GpuBufferSlice slice = uniforms.getById(texelUniformIds[i]);
                    if (slice != null) {
                        D3D11Buffer buffer = (D3D11Buffer) slice.buffer();
                        srv = buffer.texelBufferView(pipeline.texelViewFormats[i], pipeline.texelPixelSizes[i]);
                    }
                }
            }
            if (needVsSrv && boundVsSrv[slot] != srv) {
                boundVsSrv[slot] = srv;
                boundVsSrvRes[slot] = texRes;
                if (slot < vsSrvMin) vsSrvMin = slot;
                if (slot > vsSrvMax) vsSrvMax = slot;
            }
            if (needPsSrv && boundPsSrv[slot] != srv) {
                boundPsSrv[slot] = srv;
                boundPsSrvRes[slot] = texRes;
                if (slot < psSrvMin) psSrvMin = slot;
                if (slot > psSrvMax) psSrvMax = slot;
            }
            if (needVsSamp && boundVsSampler[slot] != sampler) {
                boundVsSampler[slot] = sampler;
                if (slot < vsSampMin) vsSampMin = slot;
                if (slot > vsSampMax) vsSampMax = slot;
            }
            if (needPsSamp && boundPsSampler[slot] != sampler) {
                boundPsSampler[slot] = sampler;
                if (slot < psSampMin) psSampMin = slot;
                if (slot > psSampMax) psSampMax = slot;
            }
        }
        if (vsSrvMin <= vsSrvMax) {
            flushPtrRange(fnVSSetSRV, ctx, vsSrvMin, vsSrvMax, boundVsSrv, boundVsSrvRes);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dSrvBinds++;
        }
        if (psSrvMin <= psSrvMax) {
            flushPtrRange(fnPSSetSRV, ctx, psSrvMin, psSrvMax, boundPsSrv, boundPsSrvRes);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dSrvBinds++;
        }
        if (vsSampMin <= vsSampMax) flushPtrRange(fnVSSetSamplers, ctx, vsSampMin, vsSampMax, boundVsSampler, null);
        if (psSampMin <= psSampMax) flushPtrRange(fnPSSetSamplers, ctx, psSampMin, psSampMax, boundPsSampler, null);
        if (directKind == DIRECT_NONE && !pipeline.hasTexelBuffers) {
            lastResPipeline = pipeline;
            lastResPassSeq = pass.textureBindSeq;
        } else {
            lastResPipeline = null;
            lastResPassSeq = -1;
        }
    }

    private void flushPtrRange(long fn, long ctx, int min, int max, long[] bound, long @Nullable [] boundRes) {
        int n = max - min + 1;
        for (int s = min, j = 0; s <= max; s++, j++) {
            long p = bound[s];
            if (p == -1L) {
                p = NULL;
                bound[s] = NULL;
                if (boundRes != null) boundRes[s] = NULL;
            }
            memPutAddress(scratch + (long) j * 8, p);
        }
        FFI.callV(fn, ctx, min, n, scratch);
    }

    private long boundVs = -1, boundPs = -1, boundInputLayout = -1;
    private int boundTopology = -1;
    private long boundBlendState = -1, boundDepthState = -1, boundRasterState = -1;
    private long boundVertexBuffer = -1;
    private int boundVertexOffset;
    private int boundStride = -1;
    private int boundVertexBufferCount = -1;
    private long boundIndexBuffer = -1;
    private int boundIndexFormat = -1;
    private int boundIndexOffset;
    private final long[] boundVsCb = new long[MAX_SLOTS];
    private final int[] boundVsFirst = new int[MAX_SLOTS];
    private final int[] boundVsCount = new int[MAX_SLOTS];
    private final long[] boundPsCb = new long[MAX_SLOTS];
    private final int[] boundPsFirst = new int[MAX_SLOTS];
    private final int[] boundPsCount = new int[MAX_SLOTS];
    private final long[] boundVsSrv = new long[MAX_SLOTS];
    private final long[] boundPsSrv = new long[MAX_SLOTS];
    private final long[] boundVsSrvRes = new long[MAX_SLOTS];
    private final long[] boundPsSrvRes = new long[MAX_SLOTS];
    private final long[] boundVsSampler = new long[MAX_SLOTS];
    private final long[] boundPsSampler = new long[MAX_SLOTS];
    private int scissorX = -1, scissorY = -1, scissorW = -1, scissorH = -1;
    private long boundRtv = -1, boundDsv = -1;
    private long boundRtvRes = -1, boundDsvRes = -1;
    private int boundViewportW = -1, boundViewportH = -1;

    private void onTextureSwapped(long oldResA, long oldResB) {
        if (boundRtvRes == oldResA || boundRtvRes == oldResB) {
            boundRtv = -1;
            boundRtvRes = -1;
        }
        if (boundDsvRes == oldResA || boundDsvRes == oldResB) {
            boundDsv = -1;
            boundDsvRes = -1;
        }
        invalidateConflictingSrvs(oldResA, oldResB);
    }

    private void invalidateConflictingSrvs(long colorRes, long dsvRes) {
        for (int i = 0; i < MAX_SLOTS; i++) {
            long vsRes = boundVsSrvRes[i];
            if (boundVsSrv[i] != -1L && boundVsSrv[i] != NULL
                    && (vsRes == -1L || (vsRes != NULL && (vsRes == colorRes || (dsvRes != NULL && vsRes == dsvRes))))) {
                boundVsSrv[i] = -1L;
                boundVsSrvRes[i] = -1L;
            }
            long psRes = boundPsSrvRes[i];
            if (boundPsSrv[i] != -1L && boundPsSrv[i] != NULL
                    && (psRes == -1L || (psRes != NULL && (psRes == colorRes || (dsvRes != NULL && psRes == dsvRes))))) {
                boundPsSrv[i] = -1L;
                boundPsSrvRes[i] = -1L;
            }
        }
    }

    void invalidateState() {
        boundRtv = -1;
        boundDsv = -1;
        boundRtvRes = -1;
        boundDsvRes = -1;
        boundViewportW = -1;
        boundViewportH = -1;
        boundPipeline = null;
        lastResPipeline = null;
        lastResPassSeq = -1;
        boundVs = -1;
        boundPs = -1;
        boundInputLayout = -1;
        boundTopology = -1;
        boundBlendState = -1;
        boundDepthState = -1;
        boundRasterState = -1;
        boundVertexBuffer = -1;
        boundStride = -1;
        boundVertexBufferCount = -1;
        boundInstanceBuffer = -1;
        regionBoundVertices = regionBoundSlots = -1;
        boundIndexBuffer = -1;
        boundIndexFormat = -1;
        Arrays.fill(boundVsCb, -1L);
        Arrays.fill(boundVsFirst, -1);
        Arrays.fill(boundVsCount, -1);
        Arrays.fill(boundPsCb, -1L);
        Arrays.fill(boundPsFirst, -1);
        Arrays.fill(boundPsCount, -1);
        Arrays.fill(boundVsSrv, -1L);
        Arrays.fill(boundPsSrv, -1L);
        Arrays.fill(boundVsSrvRes, -1L);
        Arrays.fill(boundPsSrvRes, -1L);
        Arrays.fill(boundVsSampler, -1L);
        Arrays.fill(boundPsSampler, -1L);
        scissorX = scissorY = scissorW = scissorH = -1;
    }

    public void invalidateVisTouchedState(boolean targetsPreserved) {
        if (!targetsPreserved) {
            boundRtv = -1;
            boundDsv = -1;
            boundRtvRes = -1;
            boundDsvRes = -1;
            boundViewportW = -1;
            boundViewportH = -1;
            scissorX = scissorY = scissorW = scissorH = -1;
        } else if (scissorX != 0 || scissorY != 0 || scissorW != boundViewportW || scissorH != boundViewportH) {
            scissorX = scissorY = scissorW = scissorH = -1;
        }
        boundPipeline = null;
        lastResPipeline = null;
        lastResPassSeq = -1;
        boundVs = -1;
        boundPs = -1;
        boundInputLayout = -1;
        boundTopology = -1;
        boundBlendState = -1;
        boundDepthState = -1;
        boundRasterState = -1;
        boundVertexBuffer = -1;
        boundStride = -1;
        boundVertexBufferCount = -1;
        boundInstanceBuffer = -1;
        regionBoundVertices = regionBoundSlots = -1;
        boundIndexBuffer = -1;
        boundIndexFormat = -1;
        for (int i = 0; i < 4; i++) {
            boundVsCb[i] = -1L;
            boundVsFirst[i] = -1;
            boundVsCount[i] = -1;
            boundPsCb[i] = -1L;
            boundPsFirst[i] = -1;
            boundPsCount[i] = -1;
        }
        for (int i = 0; i < 12; i++) {
            boundVsSrv[i] = -1L;
            boundPsSrv[i] = -1L;
            boundVsSrvRes[i] = -1L;
            boundPsSrvRes[i] = -1L;
        }
        for (int i = 0; i < 2; i++) {
            boundVsSampler[i] = -1L;
            boundPsSampler[i] = -1L;
        }
    }

    void onBufferReleased(D3D11Buffer buf, long resource, long cbMirror, long srv) {
        if (sectionMirrorSource == buf) sectionMirrorSource = null;
        for (int i = 0; i < MAX_SLOTS; i++) {
            if (constantBuffers[i].lastSource == buf) constantBuffers[i].lastSource = null;
        }
        if (resource != NULL) {
            if (boundVertexBuffer == resource) {
                boundVertexBuffer = -1;
                boundStride = -1;
                boundVertexBufferCount = -1;
            }
            if (boundIndexBuffer == resource) {
                boundIndexBuffer = -1;
                boundIndexFormat = -1;
            }
            if (boundInstanceBuffer == resource) boundInstanceBuffer = -1;
            if (regionBoundVertices == resource) regionBoundVertices = -1;
            if (regionBoundSlots == resource) regionBoundSlots = -1;
            onCbReleased(resource);
        }
        if (cbMirror != NULL) onCbReleased(cbMirror);
        if (srv != NULL) onSrvReleased(srv);
    }

    private void onCbReleased(long cb) {
        if (cb == NULL) return;
        for (int i = 0; i < MAX_SLOTS; i++) {
            if (boundVsCb[i] == cb) {
                boundVsCb[i] = -1L;
                boundVsFirst[i] = -1;
                boundVsCount[i] = -1;
            }
            if (boundPsCb[i] == cb) {
                boundPsCb[i] = -1L;
                boundPsFirst[i] = -1;
                boundPsCount[i] = -1;
            }
        }
    }

    void onTextureReleased(long resource, long[] rtvs, long[] dsvs) {
        if (resource != NULL) {
            if (boundRtvRes == resource) {
                boundRtv = -1;
                boundRtvRes = -1;
            }
            if (boundDsvRes == resource) {
                boundDsv = -1;
                boundDsvRes = -1;
            }
            for (int i = 0; i < MAX_SLOTS; i++) {
                if (boundVsSrvRes[i] == resource) {
                    boundVsSrv[i] = -1L;
                    boundVsSrvRes[i] = -1L;
                }
                if (boundPsSrvRes[i] == resource) {
                    boundPsSrv[i] = -1L;
                    boundPsSrvRes[i] = -1L;
                }
            }
        }
        for (long r : rtvs) {
            if (r != NULL && boundRtv == r) {
                boundRtv = -1;
                boundRtvRes = -1;
            }
        }
        for (long d : dsvs) {
            if (d != NULL && boundDsv == d) {
                boundDsv = -1;
                boundDsvRes = -1;
            }
        }
    }

    void onSrvReleased(long srv) {
        if (srv == NULL) return;
        for (int i = 0; i < MAX_SLOTS; i++) {
            if (boundVsSrv[i] == srv) {
                boundVsSrv[i] = -1L;
                boundVsSrvRes[i] = -1L;
            }
            if (boundPsSrv[i] == srv) {
                boundPsSrv[i] = -1L;
                boundPsSrvRes[i] = -1L;
            }
        }
    }

    void onSamplerReleased(long state) {
        if (state == NULL) return;
        for (int i = 0; i < MAX_SLOTS; i++) {
            if (boundVsSampler[i] == state) boundVsSampler[i] = -1L;
            if (boundPsSampler[i] == state) boundPsSampler[i] = -1L;
        }
    }

    void setScissorCached(int x, int y, int width, int height) {
        if (x == scissorX && y == scissorY && width == scissorW && height == scissorH) return;
        scissorX = x;
        scissorY = y;
        scissorW = width;
        scissorH = height;
        setScissor(x, y, width, height);
    }

    void setInputLayoutCached(long il) {
        if (il == boundInputLayout) return;
        boundInputLayout = il;
        FFI.callV(fnIASetInputLayout, ctx(), il);
    }

    void setTopologyCached(int topo) {
        if (topo == boundTopology) return;
        boundTopology = topo;
        FFI.callV(fnIASetPrimitiveTopology, ctx(), topo);
    }

    void setBlendCached(long bs) {
        if (bs == boundBlendState) return;
        boundBlendState = bs;
        FFI.callV(fnOMSetBlendState, ctx(), bs, ZERO_FLOAT4, 0xFFFFFFFFL);
    }

    void setDepthCached(long ds) {
        if (ds == boundDepthState) return;
        boundDepthState = ds;
        FFI.callV(fnOMSetDepthStencilState, ctx(), ds, 0);
    }

    void setRasterCached(long rs) {
        if (rs == boundRasterState) return;
        boundRasterState = rs;
        FFI.callV(fnRSSetState, ctx(), rs);
    }

    void setVsCached(long vs) {
        if (vs == boundVs) return;
        boundVs = vs;
        boundPipeline = null;
        FFI.callV(fnVSSetShader, ctx(), vs, NULL, 0);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dVsBinds++;
    }

    void setPsCached(long ps) {
        if (ps == boundPs) return;
        boundPs = ps;
        boundPipeline = null;
        FFI.callV(fnPSSetShader, ctx(), ps, NULL, 0);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dPsBinds++;
    }

    void setVertexBuffer0Cached(long vb, int stride) {
        if (vb == boundVertexBuffer && stride == boundStride && boundVertexBufferCount == 1) return;
        boundVertexBuffer = vb;
        boundStride = stride;
        boundVertexBufferCount = 1;
        boundInstanceBuffer = -1;
        regionBoundVertices = regionBoundSlots = -1;
        memPutAddress(scratch, vb);
        memPutInt(scratchIntsA, stride);
        memPutInt(scratchIntsB, 0);
        FFI.callV(fnIASetVertexBuffers, ctx(), 0, 1, scratch, scratchIntsA, scratchIntsB);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dVbBinds++;
    }

    void setIndexBufferCached(long buffer, int format) {
        bindIndexBuffer(buffer, format);
    }

    void markVisResourceSlots(int vsCbs, int psCbs, int vsSrvs, int psSrvs, int vsSamps, int psSamps,
                              long psSrv0, long psSrv1, long psSamp0, long psSamp1) {
        boundPipeline = null;
        lastResPipeline = null;
        lastResPassSeq = -1;
        for (int i = 0; i < vsCbs; i++) {
            boundVsCb[i] = -1L; boundVsFirst[i] = -1; boundVsCount[i] = -1;
        }
        for (int i = 0; i < psCbs; i++) {
            boundPsCb[i] = -1L; boundPsFirst[i] = -1; boundPsCount[i] = -1;
        }
        for (int i = 0; i < vsSrvs; i++) {
            boundVsSrv[i] = -1L; boundVsSrvRes[i] = -1L;
        }
        for (int i = 0; i < psSrvs; i++) {
            boundPsSrv[i] = -1L; boundPsSrvRes[i] = -1L;
        }
        if (psSrv0 != -1L) { boundPsSrv[0] = psSrv0; boundPsSrvRes[0] = -1L; }
        if (psSrv1 != -1L) { boundPsSrv[1] = psSrv1; boundPsSrvRes[1] = -1L; }
        for (int i = 0; i < vsSamps; i++) boundVsSampler[i] = -1L;
        for (int i = 0; i < psSamps; i++) boundPsSampler[i] = -1L;
        if (psSamp0 != -1L) boundPsSampler[0] = psSamp0;
        if (psSamp1 != -1L) boundPsSampler[1] = psSamp1;
    }

    private void bindIndexBuffer(long buffer, int format) {
        bindIndexBuffer(buffer, format, 0);
    }

    private void bindIndexBuffer(long buffer, int format, int offset) {
        if (buffer == boundIndexBuffer && format == boundIndexFormat && offset == boundIndexOffset) return;
        boundIndexBuffer = buffer;
        boundIndexFormat = format;
        boundIndexOffset = offset;
        FFI.callV(fnIASetIndexBuffer, ctx(), buffer, format, offset);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dIbBinds++;
    }

    long uploadConstant(int slot, GpuBufferSlice slice) {
        long c0 = FFI.callCount;
        try {
            return constantBuffers[slot].upload(slice);
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    private final class ConstantBufferSlot {
        long buffer;
        int capacity;
        @Nullable GpuBuffer lastSource;
        long lastOffset;
        int lastVersion;
        int lastLength;
        private final long[] lastInlineWords = new long[16];
        private int lastInlineLen = -1;

        long upload(GpuBufferSlice slice) {
            D3D11Buffer source = (D3D11Buffer) slice.buffer();
            int length = (int) Math.min(slice.length(), 65536);
            int size = (length + 15) & ~15;
            if (capacity < size) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    long old = buffer;
                    buffer = NULL;
                    capacity = 0;
                    lastSource = null;
                    lastInlineLen = -1;
                    if (old != NULL) {
                        onCbReleased(old);
                        release(old);
                    }
                    int newCapacity = (Math.max(size, 256) + 255) & ~255;
                    ByteBuffer desc = stack.calloc(4, 24);
                    desc.putInt(0, newCapacity).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, D3D11_BIND_CONSTANT_BUFFER).putInt(12, D3D11_CPU_ACCESS_WRITE);
                    PointerBuffer p = stack.callocPointer(1);
                    check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(constants)");
                    buffer = p.get(0);
                    capacity = newCapacity;
                }
            }
            if (lastSource == source && lastOffset == slice.offset() && lastVersion == source.version && lastLength == length) {
                return buffer;
            }
            boolean inlineEligible = source.cpu != null && length > 0 && length <= 128;
            long srcAddr = inlineEligible ? (memAddress(source.cpu) + slice.offset()) : NULL;
            if (inlineEligible && lastInlineLen == length) {
                int fullWords = length >>> 3;
                boolean same = true;
                for (int w = 0; w < fullWords; w++) {
                    if (memGetLong(srcAddr + ((long) w << 3)) != lastInlineWords[w]) {
                        same = false;
                        break;
                    }
                }
                if (same && (length & 7) != 0) {
                    long tail = 0L;
                    int base = fullWords << 3;
                    for (int b = 0; b < (length & 7); b++) {
                        tail |= (long) (memGetByte(srcAddr + base + b) & 0xFF) << (b << 3);
                    }
                    same = tail == lastInlineWords[fullWords];
                }
                if (same) {
                    lastSource = source;
                    lastOffset = slice.offset();
                    lastVersion = source.version;
                    lastLength = length;
                    return buffer;
                }
            }
            long ctx = ctx();
            check(FFI.callI(fnMap, ctx, buffer, 0, D3D11_MAP_WRITE_DISCARD, 0, scratchRect), "Map(constants)");
            if (dev.dx11mod.DeepProfile.ENABLED) {
                dev.dx11mod.DeepProfile.d3dMaps++;
                dev.dx11mod.DeepProfile.d3dUploadBytes += length;
            }
            try {
                long dst = memGetAddress(scratchRect);
                if (source.cpu != null) {
                    long sAddr = srcAddr != NULL ? srcAddr : (memAddress(source.cpu) + slice.offset());
                    memCopy(sAddr, dst, length);
                } else {
                    ByteBuffer data = source.read(slice.offset(), length);
                    try {
                        memCopy(memAddress(data), dst, length);
                    } finally {
                        memFree(data);
                    }
                }
            } finally {
                FFI.callV(fnUnmap, ctx, buffer, 0);
            }
            if (inlineEligible) {
                int fullWords = length >>> 3;
                for (int w = 0; w < fullWords; w++) {
                    lastInlineWords[w] = memGetLong(srcAddr + ((long) w << 3));
                }
                if ((length & 7) != 0) {
                    long tail = 0L;
                    int base = fullWords << 3;
                    for (int b = 0; b < (length & 7); b++) {
                        tail |= (long) (memGetByte(srcAddr + base + b) & 0xFF) << (b << 3);
                    }
                    lastInlineWords[fullWords] = tail;
                }
                lastInlineLen = length;
            } else {
                lastInlineLen = -1;
            }
            lastSource = source;
            lastOffset = slice.offset();
            lastVersion = source.version;
            lastLength = length;
            return buffer;
        }

        void close() {
            long old = buffer;
            buffer = NULL;
            capacity = 0;
            lastSource = null;
            lastInlineLen = -1;
            if (old != NULL) {
                onCbReleased(old);
                release(old);
            }
        }
    }

    private void requireNoPass() {
        if (inRenderPass) throw new IllegalStateException("Close the existing render pass before performing additional commands");
    }

    @Override
    public void clearColorTexture(GpuTexture texture, int color) {
        requireNoPass();
        long c0 = FFI.callCount;
        try {
            long tSub = dev.dx11mod.DeepProfile.ENABLED ? device.gpuTimers.beginSub() : 0L;
            D3D11Texture tex = device.resolveTexture(texture);
            long rtv;
            int nMode = nativeTargetMode(tex);
            if (nMode == 1) {
                rtv = device.swapchain().backBufferView();
                backBufferMainTex = tex;
                activeNativeIsSwapChain = true;
                backBufferDirty = true;
                mainTexMirrored = false;
            } else if (nMode == 2) {
                D3D11Context sc = device.swapchain();
                ensureNativeColor(sc.width(), sc.height());
                rtv = nativeColorRtv;
                backBufferMainTex = tex;
                activeNativeIsSwapChain = false;
                backBufferDirty = true;
                mainTexMirrored = false;
            } else {
                rtv = tex.renderTargetView(0);
            }
            if (DIRECT_NO_CLEAR && nMode == 1) {
                clearMainNoClear(color, null);
            } else {
                clearRtv(rtv, color);
            }
            if (tSub != 0L) device.gpuTimers.endSub("Clear", tSub);
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    @Override
    public void clearColorAndDepthTextures(GpuTexture color, int clearColor, GpuTexture depth, double clearDepth) {
        requireNoPass();
        long c0 = FFI.callCount;
        try {
            long tSub = dev.dx11mod.DeepProfile.ENABLED ? device.gpuTimers.beginSub() : 0L;
            D3D11Texture colorTex = device.resolveTexture(color);
            long rtv;
            int nMode = nativeTargetMode(colorTex);
            if (nMode == 1) {
                rtv = device.swapchain().backBufferView();
                backBufferMainTex = colorTex;
                activeNativeIsSwapChain = true;
                backBufferDirty = true;
                mainTexMirrored = false;
            } else if (nMode == 2) {
                D3D11Context sc = device.swapchain();
                ensureNativeColor(sc.width(), sc.height());
                rtv = nativeColorRtv;
                backBufferMainTex = colorTex;
                activeNativeIsSwapChain = false;
                backBufferDirty = true;
                mainTexMirrored = false;
            } else {
                rtv = colorTex.renderTargetView(0);
            }
            D3D11Texture depthTex = device.resolveTexture(depth);
            if (DIRECT_NO_CLEAR && nMode == 1) {
                clearMainNoClear(clearColor, depthTex);
            } else {
                clearRtv(rtv, clearColor);
            }
            depthTex.pendingDepthClear = false;
            if (!(clearDepth == 1.0 && depthTex.cleanUnitDepth)) {
                clearDsv(depthTex.depthStencilView(0), clearDepth);
            }
            depthTex.cleanUnitDepth = (clearDepth == 1.0);
            if (tSub != 0L) device.gpuTimers.endSub("Clear", tSub);
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    @Override
    public void clearColorAndDepthTextures(GpuTexture color, int clearColor, GpuTexture depth, double clearDepth,
                                           int x, int y, int width, int height) {
        requireNoPass();
        long c0 = FFI.callCount;
        try {
            D3D11Texture colorTexture = device.resolveTexture(color);
            D3D11Texture depthTex = device.resolveTexture(depth);
            flushPendingDepthClear(depthTex);
            depthTex.cleanUnitDepth = false;
            int nMode = nativeTargetMode(colorTexture);
            boolean directBb = nMode != 0;
            long rtv;
            if (nMode == 1) {
                rtv = device.swapchain().backBufferView();
                backBufferMainTex = colorTexture;
                activeNativeIsSwapChain = true;
                backBufferDirty = true;
                mainTexMirrored = false;
            } else if (nMode == 2) {
                D3D11Context sc = device.swapchain();
                ensureNativeColor(sc.width(), sc.height());
                rtv = nativeColorRtv;
                backBufferMainTex = colorTexture;
                activeNativeIsSwapChain = false;
                backBufferDirty = true;
                mainTexMirrored = false;
            } else {
                rtv = colorTexture.renderTargetView(0);
            }
            long dsv = depthTex.depthStencilView(0);
            long ctx = ctx();
            InternalShaders internal = device.internal;
            check(FFI.com(ctx, ID3D11DeviceContext_Map, "ippiiip", internal.clearConstants, 0, D3D11_MAP_WRITE_DISCARD, 0, scratchRect), "Map(clear constants)");
            long dst = memGetAddress(scratchRect);
            memPutFloat(dst, ARGB.redFloat(clearColor));
            memPutFloat(dst + 4, ARGB.greenFloat(clearColor));
            memPutFloat(dst + 8, ARGB.blueFloat(clearColor));
            memPutFloat(dst + 12, ARGB.alphaFloat(clearColor));
            memPutFloat(dst + 16, (float) clearDepth);
            FFI.com(ctx, ID3D11DeviceContext_Unmap, "vppi", internal.clearConstants, 0);

            memPutAddress(scratch, rtv);
            FFI.com(ctx, ID3D11DeviceContext_OMSetRenderTargets, "vpipp", 1, scratch, dsv);
            setViewport(color.getWidth(0), color.getHeight(0));
            int sy = directBb ? Math.max(0, color.getHeight(0) - y - height) : y;
            setScissor(x, sy, width, height);
            internal.bindFullscreen(ctx, internal.clearPixelShader, internal.writeDepthAlways);
            memPutAddress(scratch, internal.clearConstants);
            FFI.com(ctx, ID3D11DeviceContext_PSSetConstantBuffers, "vpiip", 0, 1, scratch);
            FFI.com(ctx, ID3D11DeviceContext_Draw, "vpii", 3, 0);
            FFI.com(ctx, ID3D11DeviceContext_OMSetRenderTargets, "vpipp", 0, NULL, NULL);
            invalidateState();
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    @Override
    public void clearDepthTexture(GpuTexture texture, double depth) {
        requireNoPass();
        long c0 = FFI.callCount;
        try {
            dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
            if (backend != null) backend.onBeforeDepthClear(device.gpuBridge(), texture);
            D3D11Texture depthTex = device.resolveTexture(texture);
            if (depth == 1.0 && depthTex.cleanUnitDepth) return;
            if (backend == null) {
                depthTex.pendingDepthClear = true;
                depthTex.pendingDepthClearValue = depth;
                return;
            }
            long tSub = dev.dx11mod.DeepProfile.ENABLED ? device.gpuTimers.beginSub() : 0L;
            depthTex.pendingDepthClear = false;
            clearDsv(depthTex.depthStencilView(0), depth);
            depthTex.cleanUnitDepth = (depth == 1.0);
            if (tSub != 0L) device.gpuTimers.endSub("Clear", tSub);
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
        }
    }

    @Override
    public void writeToBuffer(GpuBufferSlice slice, ByteBuffer data) {
        requireNoPass();
        D3D11Buffer buffer = (D3D11Buffer) slice.buffer();
        if (buffer.isClosed()) throw new IllegalStateException("Buffer already closed");
        if (data.remaining() > slice.length()) {
            throw new IllegalArgumentException("Cannot write more data than the slice allows (attempting to write "
                    + data.remaining() + " bytes into a slice of length " + slice.length() + ")");
        }
        buffer.write(slice.offset(), data);
    }

    @Override
    public GpuBuffer.MappedView mapBuffer(GpuBuffer buffer, boolean read, boolean write) {
        return mapBuffer(buffer.slice(), read, write);
    }

    @Override
    public GpuBuffer.MappedView mapBuffer(GpuBufferSlice slice, boolean read, boolean write) {
        requireNoPass();
        D3D11Buffer buffer = (D3D11Buffer) slice.buffer();
        if (buffer.isClosed()) throw new IllegalStateException("Buffer already closed");
        if (!read && !write) throw new IllegalArgumentException("At least read or write must be true");
        return buffer.map(slice.offset(), (int) slice.length(), read, write);
    }

    @Override
    public void copyToBuffer(GpuBufferSlice from, GpuBufferSlice to) {
        requireNoPass();
        D3D11Buffer src = (D3D11Buffer) from.buffer();
        D3D11Buffer dst = (D3D11Buffer) to.buffer();
        if (from.length() != to.length()) {
            throw new IllegalArgumentException("Cannot copy from slice of size " + from.length() + " to slice of size " + to.length() + ", they must be equal");
        }
        device.uploadRing.flush();
        dst.leaveStream();
        int srcOffset = (int) from.offset() + src.streamOffset;
        int length = (int) from.length();
        if (src != dst && src.resource != NULL && dst.resource != NULL && dst.cpu == null) {
            memPutInt(scratchRect, srcOffset);
            memPutInt(scratchRect + 4, 0);
            memPutInt(scratchRect + 8, 0);
            memPutInt(scratchRect + 12, srcOffset + length);
            memPutInt(scratchRect + 16, 1);
            memPutInt(scratchRect + 20, 1);
            FFI.callCopySubresourceRegion(fnCopySubresourceRegion, ctx(), dst.resource, 0, (int) to.offset(), 0, 0, src.resource, 0, scratchRect);
            dst.version++;
            return;
        }
        ByteBuffer data = src.read(from.offset(), length);
        try {
            dst.write(to.offset(), data);
        } finally {
            memFree(data);
        }
    }

    @Override
    public void writeToTexture(GpuTexture texture, NativeImage image) {
        int width = texture.getWidth(0);
        int height = texture.getHeight(0);
        if (image.getWidth() != width || image.getHeight() != height) {
            throw new IllegalArgumentException("Cannot replace texture of size " + width + "x" + height + " with image of size " + image.getWidth() + "x" + image.getHeight());
        }
        writeToTexture(texture, image, 0, 0, 0, 0, width, height, 0, 0);
    }

    @Override
    public void writeToTexture(GpuTexture texture, NativeImage image, int mip, int layer, int dstX, int dstY, int width, int height, int srcX, int srcY) {
        requireNoPass();
        int components = image.format().components();
        long src = image.getPointer() + ((long) srcY * image.getWidth() + srcX) * components;
        upload(device.resolveTexture(texture), mip, layer, dstX, dstY, width, height, src, image.getWidth() * components, components);
    }

    @Override
    public void writeToTexture(GpuTexture texture, ByteBuffer data, NativeImage.Format format, int mip, int layer, int dstX, int dstY, int width, int height) {
        requireNoPass();
        upload(device.resolveTexture(texture), mip, layer, dstX, dstY, width, height, memAddress(data), width * format.components(), format.components());
    }

    void uploadRaw(D3D11Texture texture, int mip, int layer, int x, int y, int width, int height, long src, int rowPitch, int srcComponents) {
        upload(texture, mip, layer, x, y, width, height, src, rowPitch, srcComponents);
    }

    private void upload(D3D11Texture texture, int mip, int layer, int x, int y, int width, int height, long src, int rowPitch, int srcComponents) {
        if (texture.isClosed()) throw new IllegalStateException("Destination texture is closed");
        if (width <= 0 || height <= 0 || !texture.hasMip(mip)) return;
        int pixelSize = texture.getFormat().pixelSize();
        ByteBuffer converted = null;
        if (srcComponents != pixelSize) {
            converted = memAlloc(width * height * pixelSize);
            long dst = memAddress(converted);
            for (int row = 0; row < height; row++) {
                for (int col = 0; col < width; col++) {
                    long s = src + (long) row * rowPitch + (long) col * srcComponents;
                    long d = dst + ((long) row * width + col) * pixelSize;
                    convertPixel(s, srcComponents, d, pixelSize);
                }
            }
            src = dst;
            rowPitch = width * pixelSize;
        }
        try {
            int boxLeft = texture.dhUint4Packed ? (x >>> 2) : x;
            int boxRight = texture.dhUint4Packed ? ((x + width) >>> 2) : (x + width);
            memPutInt(scratchRect, boxLeft);
            memPutInt(scratchRect + 4, y);
            memPutInt(scratchRect + 8, 0);
            memPutInt(scratchRect + 12, boxRight);
            memPutInt(scratchRect + 16, y + height);
            memPutInt(scratchRect + 20, 1);
            FFI.callV(fnUpdateSubresource, ctx(), texture.resource, texture.subresource(mip, layer), scratchRect, src, rowPitch, 0);
        } finally {
            if (converted != null) memFree(converted);
        }
    }

    private static void convertPixel(long src, int srcComponents, long dst, int dstComponents) {
        int r, g, b, a;
        switch (srcComponents) {
            case 1 -> { r = g = b = memGetByte(src) & 0xFF; a = 255; }
            case 2 -> { r = g = b = memGetByte(src) & 0xFF; a = memGetByte(src + 1) & 0xFF; }
            case 3 -> { r = memGetByte(src) & 0xFF; g = memGetByte(src + 1) & 0xFF; b = memGetByte(src + 2) & 0xFF; a = 255; }
            default -> { r = memGetByte(src) & 0xFF; g = memGetByte(src + 1) & 0xFF; b = memGetByte(src + 2) & 0xFF; a = memGetByte(src + 3) & 0xFF; }
        }
        if (dstComponents == 1) {
            memPutByte(dst, (byte) r);
        } else {
            memPutByte(dst, (byte) r);
            memPutByte(dst + 1, (byte) g);
            memPutByte(dst + 2, (byte) b);
            memPutByte(dst + 3, (byte) a);
        }
    }

    @Override
    public void copyTextureToBuffer(GpuTexture texture, GpuBuffer buffer, long offset, Runnable callback, int mip) {
        copyTextureToBuffer(texture, buffer, offset, callback, mip, 0, 0, texture.getWidth(mip), texture.getHeight(mip));
    }

    void readPixels(D3D11Texture texture, int mip, long dst) {
        int width = texture.getWidth(mip), height = texture.getHeight(mip);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 44);
            desc.putInt(0, width).putInt(4, height).putInt(8, 1).putInt(12, 1)
                .putInt(16, D3D11Texture.resourceFormat(texture.getFormat())).putInt(20, 1)
                .putInt(28, D3D11_USAGE_STAGING).putInt(36, D3D11_CPU_ACCESS_READ);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateTexture2D, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateTexture2D(read back)");
            long staging = p.get(0);
            try {
                FFI.com(ctx(), ID3D11DeviceContext_CopySubresourceRegion, "vppiiiipip", staging, 0, 0, 0, 0,
                        texture.resource, texture.subresource(mip, 0), NULL);
                ByteBuffer mapped = stack.calloc(8, 16);
                check(FFI.com(ctx(), ID3D11DeviceContext_Map, "ippiiip", staging, 0, D3D11_MAP_READ, 0, memAddress(mapped)), "Map(read back)");
                try {
                    long data = mapped.getLong(0);
                    int pitch = mapped.getInt(8);
                    for (int row = 0; row < height; row++) memCopy(data + (long) row * pitch, dst + (long) row * width * 4L, width * 4L);
                } finally {
                    FFI.com(ctx(), ID3D11DeviceContext_Unmap, "vppi", staging, 0);
                }
            } finally {
                release(staging);
            }
        }
    }

    @Override
    public void copyTextureToBuffer(GpuTexture gpuTexture, GpuBuffer gpuBuffer, long offset, Runnable callback, int mip, int x, int y, int width, int height) {
        requireNoPass();
        D3D11Texture texture = device.resolveTexture(gpuTexture);
        if (texture.pendingDepthClear) flushPendingDepthClear(texture);
        D3D11Buffer buffer = (D3D11Buffer) gpuBuffer;
        if (!texture.hasMip(mip)) {
            RenderSystem.queueFencedTask(callback);
            return;
        }
        int pixelSize = texture.getFormat().pixelSize();
        boolean depth = texture.getFormat().hasDepthAspect();
        int stagingWidth = depth ? texture.getWidth(mip) : width;
        int stagingHeight = depth ? texture.getHeight(mip) : height;
        int readX = depth ? x : 0;
        int readY = depth ? y : 0;
        long liveNativeRes = activeNativeIsSwapChain ? device.swapchain().backBufferTexture() : nativeColorTex;
        boolean readFromBackBuffer = backBufferDirty && mip == 0 && !depth && texture == backBufferMainTex
                && liveNativeRes != NULL
                && texture.getWidth(0) == device.swapchain().width() && texture.getHeight(0) == device.swapchain().height();
        long srcResource = readFromBackBuffer ? liveNativeRes : texture.resource;
        int srcSub = readFromBackBuffer ? 0 : texture.subresource(mip, 0);
        int boxY = readFromBackBuffer ? Math.max(0, texture.getHeight(0) - y - height) : y;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 44);
            int stagingFormat = readFromBackBuffer ? DXGI_FORMAT_B8G8R8A8_UNORM : D3D11Texture.resourceFormat(texture.getFormat());
            desc.putInt(0, stagingWidth).putInt(4, stagingHeight).putInt(8, 1).putInt(12, 1)
                .putInt(16, stagingFormat).putInt(20, 1)
                .putInt(28, D3D11_USAGE_STAGING).putInt(36, D3D11_CPU_ACCESS_READ);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateTexture2D, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateTexture2D(staging)");
            long staging = p.get(0);
            try {
                long box = NULL;
                if (!depth) {
                    ByteBuffer b = stack.calloc(4, 24);
                    b.putInt(0, x).putInt(4, boxY).putInt(8, 0).putInt(12, x + width).putInt(16, boxY + height).putInt(20, 1);
                    box = memAddress(b);
                }
                FFI.com(ctx(), ID3D11DeviceContext_CopySubresourceRegion, "vppiiiipip", staging, 0, 0, 0, 0, srcResource, srcSub, box);
                ByteBuffer mapped = stack.calloc(8, 16);
                check(FFI.com(ctx(), ID3D11DeviceContext_Map, "ippiiip", staging, 0, D3D11_MAP_READ, 0, memAddress(mapped)), "Map(staging texture)");
                ByteBuffer out = null;
                try {
                    try {
                        long data = mapped.getLong(0);
                        int rowPitch = mapped.getInt(8);
                        int rowBytes = width * pixelSize;
                        out = memAlloc(rowBytes * height);
                        for (int row = 0; row < height; row++) {
                            int srcRow = readFromBackBuffer ? (readY + (height - 1 - row)) : (readY + row);
                            long srcRowAddr = data + (long) srcRow * rowPitch + (long) readX * pixelSize;
                            long dstRowAddr = memAddress(out) + (long) row * rowBytes;
                            if (readFromBackBuffer && pixelSize == 4) {
                                for (int col = 0; col < width; col++) {
                                    long off = (long) col << 2;
                                    int bgra = memGetInt(srcRowAddr + off);
                                    int rgba = (bgra & 0xFF00FF00) | ((bgra & 0xFF) << 16) | ((bgra >>> 16) & 0xFF);
                                    memPutInt(dstRowAddr + off, rgba);
                                }
                            } else {
                                memCopy(srcRowAddr, dstRowAddr, rowBytes);
                            }
                        }
                    } finally {
                        FFI.com(ctx(), ID3D11DeviceContext_Unmap, "vppi", staging, 0);
                    }
                    buffer.write(offset, out);
                } finally {
                    if (out != null) memFree(out);
                }
            } finally {
                release(staging);
            }
        }
        RenderSystem.queueFencedTask(callback);
    }

    @Override
    public void copyTextureToTexture(GpuTexture from, GpuTexture to, int mip, int dstX, int dstY, int srcX, int srcY, int width, int height) {
        requireNoPass();
        D3D11Texture src = device.resolveTexture(from);
        D3D11Texture dst = device.resolveTexture(to);
        if (!src.hasMip(mip) || !dst.hasMip(mip)) return;
        if (src.pendingDepthClear) flushPendingDepthClear(src);
        if (dst.pendingDepthClear) {
            dst.pendingDepthClear = false;
            dst.cleanUnitDepth = false;
        }
        if (backBufferDirty && !mainTexMirrored && src == backBufferMainTex) {
            syncBackBufferToMainColor(src);
        }
        if (backBufferDirty && dst == backBufferMainTex) {
            backBufferDirty = false;
            mainTexMirrored = false;
        }
        long box = NULL;
        boolean whole = srcX == 0 && srcY == 0 && dstX == 0 && dstY == 0
                && width == src.getWidth(mip) && height == src.getHeight(mip)
                && width == dst.getWidth(mip) && height == dst.getHeight(mip);
        if (src.getFormat().hasDepthAspect() && !whole) {
            DX11Mod.LOGGER.warn("Partial depth copy {} -> {} is not supported by D3D11; skipped", src.getLabel(), dst.getLabel());
            return;
        }
        if (!whole) {
            memPutInt(scratchRect, srcX);
            memPutInt(scratchRect + 4, srcY);
            memPutInt(scratchRect + 8, 0);
            memPutInt(scratchRect + 12, srcX + width);
            memPutInt(scratchRect + 16, srcY + height);
            memPutInt(scratchRect + 20, 1);
            box = scratchRect;
        }
        long tSub = dev.dx11mod.DeepProfile.ENABLED ? device.gpuTimers.beginSub() : 0L;
        FFI.callCopySubresourceRegion(fnCopySubresourceRegion, ctx(),
                dst.resource, dst.subresource(mip, 0), dstX, dstY, 0, src.resource, src.subresource(mip, 0), box);
        if (tSub != 0L) device.gpuTimers.endSub("CopyTex", tSub);
    }

    @Override
    public void presentTexture(GpuTextureView view) {
        requireNoPass();
        long tCpu0 = dev.dx11mod.DeepProfile.ENABLED ? System.nanoTime() : 0L;
        device.uploadRing.flush();
        device.regionRenderer.endFrame();
        long c0 = FFI.callCount;
        try {
            D3D11Context swapchain = device.swapchain();
            var window = Minecraft.getInstance().getWindow();
            if (window.isIconified() || window.isMinimized() || window.getWidth() <= 0 || window.getHeight() <= 0) {
                return;
            }
            if (swapchain.resize(window.getWidth(), window.getHeight())) {
                boundRtv = NULL;
                boundDsv = NULL;
                boundRtvRes = NULL;
                boundDsvRes = NULL;
                backBufferDirty = false;
                mainTexMirrored = false;
                device.hiZ.invalidate();
            }
            if (swapchain.backBufferView() == NULL) return;
            D3D11TextureView tv = (D3D11TextureView) view;
            boolean exactSize = tv.getWidth(0) == swapchain.width() && tv.getHeight(0) == swapchain.height();
            if (backBufferDirty && exactSize && tv.texture() == backBufferMainTex) {
                if (activeNativeIsSwapChain) {
                    flushPendingMainClear(false);
                    boundRtv = NULL;
                    boundDsv = NULL;
                    boundRtvRes = NULL;
                    boundDsvRes = NULL;
                    return;
                }
                if (nativeColorTex != NULL && nativeColorW == swapchain.width() && nativeColorH == swapchain.height()) {
                    long vigSrv = NULL;
                    if (pendingVigB > 0.0f && pendingVigView != null && !pendingVigView.isClosed()) {
                        vigSrv = ((D3D11TextureView) pendingVigView).shaderResourceView();
                    }
                    long tPresentSub = device.gpuTimers.beginSub();
                    if (vigSrv != NULL) {
                        long ctx = ctx();
                        int sw = swapchain.width(), sh = swapchain.height();
                        InternalShaders internal = device.internal;
                        uploadVignetteCb(ctx, pendingVigB, sw, sh, internal.vignetteConstants);
                        memPutAddress(scratch, swapchain.backBufferView());
                        FFI.callV(fnOMSetRenderTargets, ctx, 1, scratch, NULL);
                        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dRtvBinds++;
                        setViewportCached(sw, sh);
                        setScissorCached(0, 0, sw, sh);
                        bindFullscreenState(internal.presentVignettePixelShader, internal.noDepth);
                        memPutAddress(scratch, internal.vignetteConstants);
                        FFI.callV(fnPSSetCB, ctx, 0, 1, scratch);
                        memPutAddress(scratch, internal.linearClampSampler);
                        FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                        memPutAddress(scratch, nativeColorSrv);
                        memPutAddress(scratch + 8, vigSrv);
                        FFI.callV(fnPSSetSRV, ctx, 0, 2, scratch);
                        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dSrvBinds++;
                        FFI.callV(fnDraw, ctx, 3, 0);
                        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dDraws++;
                        memPutAddress(scratch, NULL);
                        memPutAddress(scratch + 8, NULL);
                        FFI.callV(fnPSSetSRV, ctx, 0, 2, scratch);
                        clearPendingVignette();
                        invalidateState();
                    } else {
                        clearPendingVignette();
                        FFI.callV(fnCopyResource, ctx(), swapchain.backBufferTexture(), nativeColorTex);
                    }
                    device.gpuTimers.endSub("Present blit", tPresentSub);
                    boundRtv = NULL;
                    boundDsv = NULL;
                    boundRtvRes = NULL;
                    boundDsvRes = NULL;
                    return;
                }
            }
            backBufferDirty = false;
            mainTexMirrored = false;
            long tPresentSub = device.gpuTimers.beginSub();
            long ctx = ctx();
            InternalShaders internal = device.internal;
            memPutAddress(scratch, swapchain.backBufferView());
            FFI.callV(fnOMSetRenderTargets, ctx, 1, scratch, NULL);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dRtvBinds++;
            boundRtv = swapchain.backBufferView();
            boundDsv = NULL;
            boundRtvRes = -1;
            boundDsvRes = NULL;
            setViewportCached(swapchain.width(), swapchain.height());
            setScissorCached(0, 0, swapchain.width(), swapchain.height());
            bindFullscreenState(exactSize ? internal.blit1to1PixelShader : internal.blitPixelShader, internal.noDepth);
            long viewSrv = tv.shaderResourceView();
            if (boundPsSrv[0] != viewSrv) {
                boundPsSrv[0] = viewSrv;
                boundPsSrvRes[0] = viewSrv != NULL ? tv.texture().resource : NULL;
                memPutAddress(scratch, viewSrv);
                FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dSrvBinds++;
            }
            if (!exactSize && boundPsSampler[0] != internal.pointSampler) {
                boundPsSampler[0] = internal.pointSampler;
                memPutAddress(scratch, internal.pointSampler);
                FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
            }
            FFI.callV(fnDraw, ctx, 3, 0);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dDraws++;
            device.gpuTimers.endSub("Present blit", tPresentSub);
            memPutAddress(scratch, NULL);
            FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.d3dSrvBinds++;
            boundPsSrv[0] = NULL;
            boundPsSrvRes[0] = NULL;
            boundRtv = NULL;
            boundDsv = NULL;
            boundRtvRes = NULL;
            boundDsvRes = NULL;
        } finally {
            if (!inPulledOrEntities) FrameStats.callsPass += FFI.callCount - c0;
            if (tCpu0 != 0L) dev.dx11mod.DeepProfile.recordPresentBlitCpu(System.nanoTime() - tCpu0);
        }
    }

    void onPostPresent() {
        clearPendingVignette();
        backBufferDirty = false;
        mainTexMirrored = false;
        boundRtv = NULL;
        boundDsv = NULL;
        boundRtvRes = NULL;
        boundDsvRes = NULL;
    }

    private static final GpuFence COMPLETED_FENCE = new GpuFence() {
        @Override public boolean awaitCompletion(long timeoutNanos) { return true; }
        @Override public void close() {}
    };

    @Override
    public GpuFence createFence() {
        requireNoPass();
        device.uploadRing.flush();
        return COMPLETED_FENCE;
    }

    @Override
    public GpuQuery timerQueryBegin() {
        return new GpuQuery() {
            @Override public OptionalLong getValue() { return OptionalLong.empty(); }
            @Override public void close() {}
        };
    }

    @Override
    public void timerQueryEnd(GpuQuery query) {
    }

    void close() {
        for (ConstantBufferSlot slot : constantBuffers) slot.close();
        release(sectionMirror);
        sectionMirror = NULL;
        release(fanIndexBuffer);
        fanIndexBuffer = NULL;
        releaseBackBufferCopy();
        releaseNativeColor();
        nmemFree(scratch);
    }
}
