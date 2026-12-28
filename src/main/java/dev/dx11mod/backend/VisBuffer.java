package dev.dx11mod.backend;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.d3d.D3D11;
import dev.dx11mod.d3d.FFI;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.List;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

final class VisBuffer {
    static final int MAX_PAGES = 8;
    static final int MAX_SECTIONS = 131070;
    static final int CLUSTER_QUADS = 16384;

    static volatile boolean ENABLED;
    static volatile boolean FULL_DIRECT;
    static volatile int PS_LIGHTMAP_MODE;
    static volatile boolean HYBRID_CUTOUT;
    static volatile boolean SOLID_DIRECT;
    static volatile boolean ANISO_RESOLVE;
    static volatile boolean INTERLEAVE_BANDS;
    static final boolean DISTANT_POINT_CUTOUT = !"false".equalsIgnoreCase(System.getProperty("dx11mod.distantPointCutout"));
    static {
        reloadFlags();
    }

    static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.visBuffer"));
        FULL_DIRECT = !"false".equals(System.getProperty("dx11mod.fullDirect"));
        String pslm = System.getProperty("dx11mod.psLightmap", "false");
        if ("true".equalsIgnoreCase(pslm)) PS_LIGHTMAP_MODE = 1;
        else if ("auto".equalsIgnoreCase(pslm)) PS_LIGHTMAP_MODE = 2;
        else PS_LIGHTMAP_MODE = 0;
        HYBRID_CUTOUT = Boolean.parseBoolean(System.getProperty("dx11mod.hybridCutout", "false"));
        SOLID_DIRECT = Boolean.parseBoolean(System.getProperty("dx11mod.solidDirect", "false"));
        ANISO_RESOLVE = !"false".equals(System.getProperty("dx11mod.anisoResolve"));
        INTERLEAVE_BANDS = "true".equalsIgnoreCase(System.getProperty("dx11mod.interleaveBands"));
    }

    private boolean usePsLightmap() {
        int m = PS_LIGHTMAP_MODE;
        if (m == 1) return true;
        if (m == 0) return false;
        return device.swapchain().featureLevel() >= D3D_FEATURE_LEVEL_11_1;
    }

    static int terrainSolidFilter() {
        String mode = System.getProperty("dx11mod.terrainFilter", "vanilla");
        if ("trilinear".equalsIgnoreCase(mode)) return D3D11_FILTER_MIN_LINEAR_MAG_POINT_MIP_LINEAR;
        if ("bilinear".equalsIgnoreCase(mode)) return D3D11_FILTER_MIN_LINEAR_MAG_POINT_MIP_POINT;
        return D3D11_FILTER_MIN_MAG_POINT_MIP_LINEAR;
    }

    private static float bandMaxDist(int bands, int band) {
        if (bands >= 6) {
            return band == 0 ? 68.0f : (band == 1 ? 120.0f : (band == 2 ? 168.0f : (band == 3 ? 208.0f : (band == 4 ? 236.0f : Float.POSITIVE_INFINITY))));
        }
        if (bands == 5) {
            return band == 0 ? 68.0f : (band == 1 ? 120.0f : (band == 2 ? 168.0f : (band == 3 ? 208.0f : Float.POSITIVE_INFINITY)));
        }
        if (bands == 4) {
            return band == 0 ? 80.0f : (band == 1 ? 136.0f : (band == 2 ? 192.0f : Float.POSITIVE_INFINITY));
        }
        if (bands == 3) {
            return band == 0 ? 80.0f : (band == 1 ? 160.0f : Float.POSITIVE_INFINITY);
        }
        if (bands == 2) {
            return band == 0 ? 112.0f : Float.POSITIVE_INFINITY;
        }
        return Float.POSITIVE_INFINITY;
    }

    private static final java.util.regex.Pattern IMPORT = java.util.regex.Pattern.compile("#moj_import\\s*[<\"]([^>\"]+)[>\"]");
    private static @Nullable Boolean packReplacesTerrain;

    static void onShadersReloaded() {
        packReplacesTerrain = null;
    }

    private static boolean packReplacesTerrain() {
        if (packReplacesTerrain == null) {
            String changed = null;
            try {
                changed = changedTerrainShader();
            } catch (Exception e) {
                DX11Mod.LOGGER.warn("Could not check resource packs for terrain shaders: {}", e.toString());
            }
            if (changed != null) DX11Mod.detail("A resource pack replaces {}: blocks are drawn with its shaders", changed);
            packReplacesTerrain = changed != null;
        }
        return packReplacesTerrain;
    }

    private static @Nullable String changedTerrainShader() throws java.io.IOException {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        java.util.LinkedHashSet<String> files = new java.util.LinkedHashSet<>(java.util.List.of("minecraft:shaders/core/terrain.vsh", "minecraft:shaders/core/terrain.fsh"));
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>(files);
        while (!queue.isEmpty()) {
            String name = queue.poll();
            net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(name);
            var used = id == null ? null : mc.getResourceManager().getResource(id).orElse(null);
            if (used == null) continue;
            String text;
            try (java.io.InputStream in = used.open()) {
                text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            var original = mc.getVanillaPackResources().getResource(net.minecraft.server.packs.PackType.CLIENT_RESOURCES, id);
            if (original == null) return name;
            try (java.io.InputStream in = original.get()) {
                String vanilla = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                if (!text.strip().replaceAll("\\s+", " ").equals(vanilla.strip().replaceAll("\\s+", " "))) return name;
            }
            java.util.regex.Matcher imports = IMPORT.matcher(text);
            while (imports.find()) {
                String target = imports.group(1);
                int colon = target.indexOf(':');
                String file = (colon < 0 ? "minecraft" : target.substring(0, colon)) + ":shaders/include/" + target.substring(colon + 1);
                if (files.add(file)) queue.add(file);
            }
        }
        return null;
    }

    static boolean useFullDirect() {
        return ENABLED && FULL_DIRECT && ANISO_RESOLVE && !HYBRID_CUTOUT && !SOLID_DIRECT;
    }

    static boolean needsPosBuffer() {
        return ENABLED && !useFullDirect() && (!SOLID_DIRECT || HYBRID_CUTOUT);
    }

    private final D3D11Device device;
    private long vtableCtx;
    private long fnOMSetRenderTargets, fnClearRtv, fnMap, fnUnmap;
    private long fnRSSetViewports, fnRSSetScissorRects, fnIASetInputLayout, fnIASetPrimitiveTopology;
    private long fnIASetIndexBuffer, fnIASetVertexBuffers;
    private long fnOMSetBlendState, fnOMSetDepthStencilState, fnRSSetState;
    private long fnVSSetShader, fnPSSetShader, fnVSSetCB, fnPSSetCB;
    private long fnVSSetSRV, fnPSSetSRV, fnVSSetSamplers, fnPSSetSamplers;
    private long fnDraw, fnDrawIndexed, fnDrawIndexedInstanced, fnDrawIndexedInstancedIndirect;
    private boolean failed;
    private boolean loggedActive;

    private long prepassVs, prepassPs, prepassInputLayout;
    private long cutoutPrepassVs, cutoutPrepassPs, cutoutPointSampler, cutoutMipSampler, anisoSampler;
    private long cutoutDirectVs, cutoutDirectPs;
    private long solidDirectVs, solidDirectPs, solidDirectPsClearVis;
    private long fullDirectVs, fullDirectFogNoFadeVs, fullDirectEnvFogVs, fullDirectNoFogVs, fullDirectHizVs, solidDirectFastPs, solidDirectNoFogPs, cutoutDirectFastPs, cutoutDirectNoFogPs;
    private long fullDirectPslmVs, fullDirectFogNoFadePslmVs, fullDirectEnvFogPslmVs, fullDirectNoFogPslmVs, fullDirectHizPslmVs, solidDirectFastPslmPs, solidDirectNoFogPslmPs, cutoutDirectFastPslmPs, cutoutDirectNoFogPslmPs;
    private long texGreedyVs, texGreedyFogNoFadeVs, texGreedyEnvFogVs, texGreedyNoFogVs, texGreedyHizVs, texGreedySolidPs, texGreedySolidNoFogPs, texGreedyCutoutPs, texGreedyCutoutNoFogPs;
    private long texGreedyPslmVs, texGreedyFogNoFadePslmVs, texGreedyEnvFogPslmVs, texGreedyNoFogPslmVs, texGreedyHizPslmVs, texGreedySolidPslmPs, texGreedySolidNoFogPslmPs, texGreedyCutoutPslmPs, texGreedyCutoutNoFogPslmPs;
    private long resolveVs, resolvePs, resolvePsSingle, resolvePsAniso, resolvePsSingleAniso, readOnlyDepthGreater, depthLessWrite;
    private long sortedSingleVs, sortedSingleNoFogVs, sortedVs, sortedCoplanarSingleVs, sortedCoplanarSingleNoFogVs, sortedCoplanarVs;
    private long translucentPs, translucentPsAniso, translucentNoFogPsAniso, tripwirePs, tripwirePsAniso;
    private long clusterIndices16;
    private long visConstants;

    private long cbGlobals, cbFog;
    private long constantsFrame = -1;
    private int constantsWidth, constantsHeight;
    private boolean constantsResolveMatrices;
    private boolean constantsFlipY = true;
    private float noFogMaxDist = -1.0f;
    private float envOnlyMaxDist = -1.0f;
    private long boundPrepassInstBuf = -1;
    private long boundPrepassDepth = -1;
    private final long scratch = nmemAlloc(256);

    private long visTex, visRtv, visSrv;
    private int texWidth, texHeight;

    private final Matrix4f mv = new Matrix4f();
    private final Matrix4f proj = new Matrix4f();
    private final Matrix4f vp = new Matrix4f();
    private final Matrix4f d3dVp = new Matrix4f();
    private final Matrix4f invVp = new Matrix4f();
    private final Matrix4f invVpRel = new Matrix4f();
    private final Matrix4f invMv = new Matrix4f();
    private final Vector3f rayOrigin = new Vector3f();

    VisBuffer(D3D11Device device) {
        this.device = device;
    }

    private void ensureVtable(long ctx) {
        if (vtableCtx == ctx || ctx == NULL) return;
        vtableCtx = ctx;
        this.fnOMSetRenderTargets = FFI.vtbl(ctx, ID3D11DeviceContext_OMSetRenderTargets);
        this.fnClearRtv = FFI.vtbl(ctx, ID3D11DeviceContext_ClearRenderTargetView);
        this.fnMap = FFI.vtbl(ctx, ID3D11DeviceContext_Map);
        this.fnUnmap = FFI.vtbl(ctx, ID3D11DeviceContext_Unmap);
        this.fnRSSetViewports = FFI.vtbl(ctx, ID3D11DeviceContext_RSSetViewports);
        this.fnRSSetScissorRects = FFI.vtbl(ctx, ID3D11DeviceContext_RSSetScissorRects);
        this.fnIASetInputLayout = FFI.vtbl(ctx, ID3D11DeviceContext_IASetInputLayout);
        this.fnIASetPrimitiveTopology = FFI.vtbl(ctx, ID3D11DeviceContext_IASetPrimitiveTopology);
        this.fnIASetIndexBuffer = FFI.vtbl(ctx, ID3D11DeviceContext_IASetIndexBuffer);
        this.fnIASetVertexBuffers = FFI.vtbl(ctx, ID3D11DeviceContext_IASetVertexBuffers);
        this.fnOMSetBlendState = FFI.vtbl(ctx, ID3D11DeviceContext_OMSetBlendState);
        this.fnOMSetDepthStencilState = FFI.vtbl(ctx, ID3D11DeviceContext_OMSetDepthStencilState);
        this.fnRSSetState = FFI.vtbl(ctx, ID3D11DeviceContext_RSSetState);
        this.fnVSSetShader = FFI.vtbl(ctx, ID3D11DeviceContext_VSSetShader);
        this.fnPSSetShader = FFI.vtbl(ctx, ID3D11DeviceContext_PSSetShader);
        this.fnVSSetCB = FFI.vtbl(ctx, ID3D11DeviceContext_VSSetConstantBuffers);
        this.fnPSSetCB = FFI.vtbl(ctx, ID3D11DeviceContext_PSSetConstantBuffers);
        this.fnVSSetSRV = FFI.vtbl(ctx, ID3D11DeviceContext_VSSetShaderResources);
        this.fnPSSetSRV = FFI.vtbl(ctx, ID3D11DeviceContext_PSSetShaderResources);
        this.fnVSSetSamplers = FFI.vtbl(ctx, ID3D11DeviceContext_VSSetSamplers);
        this.fnPSSetSamplers = FFI.vtbl(ctx, ID3D11DeviceContext_PSSetSamplers);
        this.fnDraw = FFI.vtbl(ctx, ID3D11DeviceContext_Draw);
        this.fnDrawIndexed = FFI.vtbl(ctx, ID3D11DeviceContext_DrawIndexed);
        this.fnDrawIndexedInstanced = FFI.vtbl(ctx, ID3D11DeviceContext_DrawIndexedInstanced);
        this.fnDrawIndexedInstancedIndirect = FFI.vtbl(ctx, ID3D11DeviceContext_DrawIndexedInstancedIndirect);
    }

    boolean canUse(int sectionIds, int pageCount) {
        return canUse(sectionIds, pageCount, false);
    }

    boolean canUse(int sectionIds, int pageCount, boolean allowLargeFullDirect) {
        int maxSec = (allowLargeFullDirect && useFullDirect()) ? (1 << 20) : MAX_SECTIONS;
        return ENABLED && !failed && !packReplacesTerrain() && TerrainMesh.ENABLED && sectionIds <= maxSec && pageCount > 0 && pageCount <= MAX_PAGES;
    }

    boolean prepareFrame(D3D11RenderPass pass, ByteBuffer frameScratch, long frameId) {
        return prepareFrame(pass, frameScratch, frameId, true);
    }

    boolean prepareFrame(D3D11RenderPass pass, ByteBuffer frameScratch, long frameId, boolean needResolveMatrices) {
        if (failed) return false;
        GpuBufferSlice globalsSlice = pass.uniforms.get("Globals");
        GpuBufferSlice projSlice = pass.uniforms.get("Projection");
        GpuBufferSlice fogSlice = pass.uniforms.get("Fog");
        if (globalsSlice == null || projSlice == null || fogSlice == null) return false;
        if (!(projSlice.buffer() instanceof D3D11Buffer projBuf) || projBuf.cpu == null) return false;
        if (!(globalsSlice.buffer() instanceof D3D11Buffer globalsBuf) || globalsBuf.cpu == null) return false;

        long c0 = FFI.callCount;
        try {
            ensureCommonResources();
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }

        if (!loggedActive) {
            loggedActive = true;
            DX11Mod.detail("[vis] active: {}x{} (fullDirect={}, psLightmap={}, solidDirect={}, hybridCutout={})",
                    pass.targetWidth, pass.targetHeight, useFullDirect(), usePsLightmap(), SOLID_DIRECT && !HYBRID_CUTOUT, HYBRID_CUTOUT);
        }
        D3D11CommandEncoder encoder = pass.encoder();
        if (needResolveMatrices) {
            cbGlobals = encoder.uploadConstant(1, globalsSlice);
        }
        cbFog = encoder.uploadConstant(3, fogSlice);

        boolean flipY = !pass.directBackBuffer;
        if (constantsFrame != frameId || constantsWidth != pass.targetWidth || constantsHeight != pass.targetHeight
                || constantsFlipY != flipY || (needResolveMatrices && !constantsResolveMatrices)) {
            c0 = FFI.callCount;
            try {
                long fogAddr = (fogSlice.buffer() instanceof D3D11Buffer fb && fb.cpu != null)
                        ? memAddress(fb.cpu) + fogSlice.offset() : NULL;
                uploadConstants(memAddress(frameScratch), memAddress(projBuf.cpu) + projSlice.offset(),
                        memAddress(globalsBuf.cpu) + globalsSlice.offset(), fogAddr, pass.targetWidth, pass.targetHeight,
                        needResolveMatrices, flipY);
                constantsFrame = frameId;
                constantsWidth = pass.targetWidth;
                constantsHeight = pass.targetHeight;
                constantsResolveMatrices = needResolveMatrices;
                constantsFlipY = flipY;
            } finally {
                dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
            }
        }
        return true;
    }

    boolean beginVisTarget(D3D11RenderPass pass, boolean clearVis) {
        long c0 = FFI.callCount;
        try {
            pass.encoder().ensureTargetsBound(pass);
            pass.encoder().flushPendingDepthClear(pass.depthTexture);
            ensurePrepassResolveShaders();
            ensureTarget(pass.targetWidth, pass.targetHeight);
            long ctx = device.context();
            memPutAddress(scratch, visRtv);
            FFI.callV(fnOMSetRenderTargets, ctx, 1, scratch, pass.dsv);
            boolean skipClear = clearVis && pass.depthTexture != null && pass.depthTexture.cleanUnitDepth;
            if (clearVis && !skipClear) {
                memPutFloat(scratch, 0f);
                memPutFloat(scratch + 4, 0f);
                memPutFloat(scratch + 8, 0f);
                memPutFloat(scratch + 12, 0f);
                FFI.callV(fnClearRtv, ctx, visRtv, scratch);
            }
            if (pass.depthTexture != null) pass.depthTexture.cleanUnitDepth = false;
            bindPrepassCommon(ctx, pass);
            return true;
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }
    }

    boolean beginOpaque(D3D11RenderPass pass, ByteBuffer frameScratch, long frameId) {
        return prepareFrame(pass, frameScratch, frameId) && beginVisTarget(pass, true);
    }

    private void uploadConstants(long frameAddr, long projAddr, long gAddr, long fogAddr,
                                 int targetWidth, int targetHeight, boolean fullResolve, boolean flipY) {
        readMatrix(mv, frameAddr);
        readMatrix(proj, projAddr);
        vp.set(proj).mul(mv);
        d3dVp.set(vp);
        if (flipY) {
            d3dVp.m01(-vp.m01()); d3dVp.m11(-vp.m11()); d3dVp.m21(-vp.m21()); d3dVp.m31(-vp.m31());
        }
        d3dVp.m02(0.5f * (vp.m02() + vp.m03()));
        d3dVp.m12(0.5f * (vp.m12() + vp.m13()));
        d3dVp.m22(0.5f * (vp.m22() + vp.m23()));
        d3dVp.m32(0.5f * (vp.m32() + vp.m33()));

        int camBlockX = memGetInt(gAddr), camBlockY = memGetInt(gAddr + 4), camBlockZ = memGetInt(gAddr + 8);
        float rawCamOffX = memGetFloat(gAddr + 16);
        float rawCamOffY = memGetFloat(gAddr + 20);
        float rawCamOffZ = memGetFloat(gAddr + 24);
        float camOffX = rawCamOffX - 8.0f - (camBlockX & 15);
        float camOffY = rawCamOffY - 8.0f - (camBlockY & 15);
        float camOffZ = rawCamOffZ - 8.0f - (camBlockZ & 15);

        float invEnvSpan = 0.0f, invRdSpan = 0.0f;
        if (fogAddr != NULL) {
            float fogA = memGetFloat(fogAddr + 12);
            float envStart = memGetFloat(fogAddr + 16);
            float envEnd = memGetFloat(fogAddr + 20);
            float rdStart = memGetFloat(fogAddr + 24);
            float rdEnd = memGetFloat(fogAddr + 28);
            invEnvSpan = 1.0f / Math.max(envEnd - envStart, 1e-6f);
            invRdSpan = 1.0f / Math.max(rdEnd - rdStart, 1e-6f);
            envOnlyMaxDist = fogA <= 1e-4f ? 1e6f : (rdStart - 15.0f);
            noFogMaxDist = fogA <= 1e-4f ? 1e6f : (Math.min(envStart, rdStart) - 15.0f);
            if (dev.dx11mod.DeepProfile.ENABLED) {
                dev.dx11mod.DeepProfile.recordFogDiag(envStart, envEnd, rdStart, rdEnd, fogA, noFogMaxDist);
            }
        } else {
            envOnlyMaxDist = -1.0f;
            noFogMaxDist = -1.0f;
        }

        long ctx = device.context();
        check(FFI.callI(fnMap, ctx, visConstants, 0, D3D11_MAP_WRITE_DISCARD, 0, scratch), "Map(vis constants)");
        long dst = memGetAddress(scratch);
        if (fullResolve) {
            invVp.set(vp).invert();
            invMv.set(mv).invert();
            rayOrigin.set(0f, 0f, 0f);
            invMv.transformPosition(rayOrigin);
            invVpRel.set(invVp);
            invVpRel.m00(invVp.m00() - rayOrigin.x * invVp.m03());
            invVpRel.m10(invVp.m10() - rayOrigin.x * invVp.m13());
            invVpRel.m20(invVp.m20() - rayOrigin.x * invVp.m23());
            invVpRel.m30(invVp.m30() - rayOrigin.x * invVp.m33());
            invVpRel.m01(invVp.m01() - rayOrigin.y * invVp.m03());
            invVpRel.m11(invVp.m11() - rayOrigin.y * invVp.m13());
            invVpRel.m21(invVp.m21() - rayOrigin.y * invVp.m23());
            invVpRel.m31(invVp.m31() - rayOrigin.y * invVp.m33());
            invVpRel.m02(invVp.m02() - rayOrigin.z * invVp.m03());
            invVpRel.m12(invVp.m12() - rayOrigin.z * invVp.m13());
            invVpRel.m22(invVp.m22() - rayOrigin.z * invVp.m23());
            invVpRel.m32(invVp.m32() - rayOrigin.z * invVp.m33());
            int atlasW = Math.max(1, memGetInt(frameAddr + 64));
            int atlasH = Math.max(1, memGetInt(frameAddr + 68));
            float px = 1.0f / atlasW, py = 1.0f / atlasH;
            float minPx = Math.min(px, py);
            float negLog2MinPx = (float) (-Math.log(minPx) / Math.log(2.0));
            float dNdcX = 2.0f / Math.max(1, targetWidth);
            float dNdcY = (flipY ? 2.0f : -2.0f) / Math.max(1, targetHeight);

            writeMatrix(invVpRel, dst);
            memPutFloat(dst + 64, rayOrigin.x);
            memPutFloat(dst + 68, rayOrigin.y);
            memPutFloat(dst + 72, rayOrigin.z);
            memPutFloat(dst + 76, 1.0f);
            memPutFloat(dst + 160, rawCamOffX - 8.0f - rayOrigin.x);
            memPutFloat(dst + 164, rawCamOffY - 8.0f - rayOrigin.y);
            memPutFloat(dst + 168, rawCamOffZ - 8.0f - rayOrigin.z);
            memPutFloat(dst + 172, invRdSpan);
            memPutFloat(dst + 176, dNdcX * invVpRel.m00());
            memPutFloat(dst + 180, dNdcX * invVpRel.m01());
            memPutFloat(dst + 184, dNdcX * invVpRel.m02());
            memPutFloat(dst + 188, (float) atlasW);
            memPutFloat(dst + 192, dNdcY * invVpRel.m10());
            memPutFloat(dst + 196, dNdcY * invVpRel.m11());
            memPutFloat(dst + 200, dNdcY * invVpRel.m12());
            memPutFloat(dst + 204, (float) atlasH);
            memPutFloat(dst + 208, px);
            memPutFloat(dst + 212, py);
            memPutFloat(dst + 216, negLog2MinPx);
            memPutFloat(dst + 220, minPx);
        } else {
            memPutFloat(dst + 172, invRdSpan);
        }
        writeMatrix(d3dVp, dst + 80);
        memPutFloat(dst + 144, camOffX);
        memPutFloat(dst + 148, camOffY);
        memPutFloat(dst + 152, camOffZ);
        memPutFloat(dst + 156, invEnvSpan);
        FFI.callV(fnUnmap, ctx, visConstants, 0);
    }

    private static void readMatrix(Matrix4f m, long addr) {
        m.set(
                memGetFloat(addr), memGetFloat(addr + 4), memGetFloat(addr + 8), memGetFloat(addr + 12),
                memGetFloat(addr + 16), memGetFloat(addr + 20), memGetFloat(addr + 24), memGetFloat(addr + 28),
                memGetFloat(addr + 32), memGetFloat(addr + 36), memGetFloat(addr + 40), memGetFloat(addr + 44),
                memGetFloat(addr + 48), memGetFloat(addr + 52), memGetFloat(addr + 56), memGetFloat(addr + 60)
        );
    }

    private static void writeMatrix(Matrix4f m, long dst) {
        memPutFloat(dst, m.m00()); memPutFloat(dst + 4, m.m01()); memPutFloat(dst + 8, m.m02()); memPutFloat(dst + 12, m.m03());
        memPutFloat(dst + 16, m.m10()); memPutFloat(dst + 20, m.m11()); memPutFloat(dst + 24, m.m12()); memPutFloat(dst + 28, m.m13());
        memPutFloat(dst + 32, m.m20()); memPutFloat(dst + 36, m.m21()); memPutFloat(dst + 40, m.m22()); memPutFloat(dst + 44, m.m23());
        memPutFloat(dst + 48, m.m30()); memPutFloat(dst + 52, m.m31()); memPutFloat(dst + 56, m.m32()); memPutFloat(dst + 60, m.m33());
    }

    void pauseOpaque(D3D11RenderPass pass) {
        long c0 = FFI.callCount;
        pass.encoder().invalidateVisTouchedState(false);
        dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
    }

    void resumeOpaque(D3D11RenderPass pass) {
        long c0 = FFI.callCount;
        long ctx = device.context();
        memPutAddress(scratch, visRtv);
        FFI.callV(fnOMSetRenderTargets, ctx, 1, scratch, pass.dsv);
        bindPrepassCommon(ctx, pass);
        dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
    }

    private void setViewportAndScissor(long ctx, int width, int height) {
        memPutFloat(scratch, 0f);
        memPutFloat(scratch + 4, 0f);
        memPutFloat(scratch + 8, width);
        memPutFloat(scratch + 12, height);
        memPutFloat(scratch + 16, 0f);
        memPutFloat(scratch + 20, 1f);
        FFI.callV(fnRSSetViewports, ctx, 1, scratch);

        memPutInt(scratch, 0);
        memPutInt(scratch + 4, 0);
        memPutInt(scratch + 8, width);
        memPutInt(scratch + 12, height);
        FFI.callV(fnRSSetScissorRects, ctx, 1, scratch);
    }

    private void bindPrepassCommon(long ctx, D3D11RenderPass pass) {
        boundPrepassInstBuf = -1;
        boundPrepassDepth = -1;
        setViewportAndScissor(ctx, pass.targetWidth, pass.targetHeight);
        FFI.callV(fnIASetInputLayout, ctx, prepassInputLayout);
        FFI.callV(fnIASetPrimitiveTopology, ctx, D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        FFI.callV(fnOMSetBlendState, ctx, device.internal.opaqueBlend, NULL, 0xFFFFFFFFL);
        memPutAddress(scratch, visConstants);
        FFI.callV(fnVSSetCB, ctx, 0, 1, scratch);
    }

    private void bindClusterInputs(long ctx, D3D11Pipeline pulledTemplate, long instanceBuffer, boolean directBackBuffer) {
        FFI.callV(fnIASetIndexBuffer, ctx, clusterIndices16, DXGI_FORMAT_R16_UINT, 0);
        memPutAddress(scratch, instanceBuffer);
        memPutInt(scratch + 8, TerrainPages.INSTANCE_BYTES);
        memPutInt(scratch + 12, 0);
        FFI.callV(fnIASetVertexBuffers, ctx, 0, 1, scratch, scratch + 8, scratch + 12);
        FFI.callV(fnRSSetState, ctx, directBackBuffer ? pulledTemplate.rasterStateNative : pulledTemplate.rasterState);
    }

    private void bindPrepassLayer(long ctx, D3D11Pipeline pulledTemplate, long instanceBuffer,
                                  boolean cutout, boolean firstLayer, boolean strictDepth,
                                  long atlasSrv, long atlasSampler) {
        if (firstLayer) {
            bindClusterInputs(ctx, pulledTemplate, instanceBuffer, !constantsFlipY);
            boundPrepassInstBuf = instanceBuffer;
        } else if (instanceBuffer != boundPrepassInstBuf) {
            memPutAddress(scratch, instanceBuffer);
            memPutInt(scratch + 8, TerrainPages.INSTANCE_BYTES);
            memPutInt(scratch + 12, 0);
            FFI.callV(fnIASetVertexBuffers, ctx, 0, 1, scratch, scratch + 8, scratch + 12);
            boundPrepassInstBuf = instanceBuffer;
        }
        long wantDepth = strictDepth ? depthLessWrite : pulledTemplate.depthState;
        if (wantDepth != boundPrepassDepth) {
            FFI.callV(fnOMSetDepthStencilState, ctx, wantDepth, 0);
            boundPrepassDepth = wantDepth;
        }
        FFI.callV(fnVSSetShader, ctx, cutout ? cutoutPrepassVs : prepassVs, NULL, 0);
        FFI.callV(fnPSSetShader, ctx, cutout ? cutoutPrepassPs : prepassPs, NULL, 0);
        if (cutout) {
            memPutAddress(scratch, atlasSrv);
            FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
            memPutAddress(scratch, cutoutPointSampler != NULL ? cutoutPointSampler : atlasSampler);
            FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
        }
    }

    void drawPrepass(D3D11Pipeline pulledTemplate, List<TerrainPages.Page> framePages, long instanceBuffer,
                     int[] bucketCounts, int[] bucketStarts, int bucketOffset, int bands, boolean firstLayer,
                     boolean cutout, long atlasSrv, long atlasSampler) {
        long c0 = FFI.callCount;
        long ctx = device.context();
        long tSub = device.gpuTimers.beginSub();
        bindPrepassLayer(ctx, pulledTemplate, instanceBuffer, cutout, firstLayer, false, atlasSrv, atlasSampler);
        drawClusterBuckets(ctx, framePages, bucketCounts, bucketStarts, bucketOffset, bands, cutout ? 0 : 1, 0L);
        device.gpuTimers.endSub(cutout ? "Vis cutout" : "Vis solid", tSub);
        dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
    }

    void drawPrepassIndirect(D3D11Pipeline pulledTemplate, List<TerrainPages.Page> framePages,
                             long instanceBuffer, int[] bucketCounts, long argsBuffer, int bands,
                             boolean firstLayer, boolean cutout, boolean strictDepth,
                             long atlasSrv, long atlasSampler) {
        long c0 = FFI.callCount;
        long ctx = device.context();
        long tSub = device.gpuTimers.beginSub();
        bindPrepassLayer(ctx, pulledTemplate, instanceBuffer, cutout, firstLayer, strictDepth, atlasSrv, atlasSampler);
        drawClusterBuckets(ctx, framePages, bucketCounts, null, 0, bands, cutout ? 0 : 1, argsBuffer);
        device.gpuTimers.endSub(cutout ? "Vis cutout" : "Vis solid", tSub);
        dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
    }

    private void drawClusterBuckets(long ctx, List<TerrainPages.Page> framePages, int[] bucketCounts,
                                    int[] bucketStarts, int bucketOffset, int bands, int streamMode, long argsBuffer) {
        int clusters = TerrainPages.VIS_CLUSTER_COUNT;
        int pagesN = framePages.size();
        int bandStride = pagesN * clusters;
        long boundPageSrv = -1;
        for (int band = 0; band < bands; band++) {
            int bandBase = bucketOffset + band * bandStride;
            for (int p = 0; p < pagesN; p++) {
                TerrainPages.Page page = framePages.get(p);
                int base = bandBase + p * clusters;
                if (!TerrainPages.rangeHasBuckets(bucketCounts, base, clusters)) continue;
                long srv = streamMode != 0 ? page.posSrv : page.srv;
                if (srv != boundPageSrv) {
                    boundPageSrv = srv;
                    memPutAddress(scratch, srv);
                    FFI.callV(fnVSSetSRV, ctx, 0, 1, scratch);
                }
                for (int c = 0; c < clusters; c++) {
                    int b = base + c;
                    if (bucketCounts[b] == 0) continue;
                    if (argsBuffer != 0L) {
                        FFI.callV(fnDrawIndexedInstancedIndirect, ctx, argsBuffer, b * 20);
                    } else {
                        FFI.callV(fnDrawIndexedInstanced, ctx,
                                TerrainPages.VIS_CLUSTERS[c] * 6, bucketCounts[b], 0, 0, bucketStarts[b]);
                    }
                }
            }
        }
    }

    boolean drawSolidDirect(D3D11RenderPass pass, D3D11Pipeline pulledTemplate, long sectionsSrv,
                            List<TerrainPages.Page> framePages, long instanceBuffer,
                            int[] bucketCounts, int[] bucketStarts, int bucketOffset, int bands,
                            long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler,
                            long argsBuffer, boolean clearVisMrt, boolean strictDepth) {
        if (failed) return false;
        long c0 = FFI.callCount;
        try {
            ensureSolidDirectShaders();
            if (clearVisMrt) ensureTarget(pass.targetWidth, pass.targetHeight);
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }

        c0 = FFI.callCount;
        long ctx = device.context();
        try {
            pass.encoder().ensureTargetsBound(pass);
            pass.encoder().flushPendingDepthClear(pass.depthTexture);
            long tSub = device.gpuTimers.beginSub();
            if (pass.depthTexture != null) pass.depthTexture.cleanUnitDepth = false;
            if (clearVisMrt) {
                memPutAddress(scratch, pass.colorRtv);
                memPutAddress(scratch + 8, visRtv);
                FFI.callV(fnOMSetRenderTargets, ctx, 2, scratch, pass.dsv);
            } else {
                memPutAddress(scratch, pass.colorRtv);
                FFI.callV(fnOMSetRenderTargets, ctx, 1, scratch, pass.dsv);
            }
            setViewportAndScissor(ctx, pass.targetWidth, pass.targetHeight);
            FFI.callV(fnIASetInputLayout, ctx, prepassInputLayout);
            FFI.callV(fnIASetPrimitiveTopology, ctx, D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
            FFI.callV(fnOMSetBlendState, ctx, device.internal.opaqueBlend, NULL, 0xFFFFFFFFL);
            bindClusterInputs(ctx, pulledTemplate, instanceBuffer, pass.directBackBuffer);
            FFI.callV(fnOMSetDepthStencilState, ctx, strictDepth ? depthLessWrite : pulledTemplate.depthState, 0);
            FFI.callV(fnVSSetShader, ctx, solidDirectVs, NULL, 0);
            FFI.callV(fnPSSetShader, ctx, clearVisMrt ? solidDirectPsClearVis : solidDirectPs, NULL, 0);

            memPutAddress(scratch, visConstants);
            FFI.callV(fnVSSetCB, ctx, 0, 1, scratch);
            memPutAddress(scratch, visConstants);
            memPutAddress(scratch + 8, cbGlobals);
            memPutAddress(scratch + 16, cbFog);
            FFI.callV(fnPSSetCB, ctx, 0, 3, scratch);

            memPutAddress(scratch, sectionsSrv);
            memPutAddress(scratch + 8, lightmapSrv);
            FFI.callV(fnVSSetSRV, ctx, 1, 2, scratch);
            memPutAddress(scratch, lightmapSampler);
            FFI.callV(fnVSSetSamplers, ctx, 0, 1, scratch);

            memPutAddress(scratch, atlasSrv);
            FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
            memPutAddress(scratch, atlasSampler);
            FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);

            drawClusterBuckets(ctx, framePages, bucketCounts, bucketStarts, bucketOffset, bands, 0, argsBuffer);
            device.gpuTimers.endSub("Solid direct", tSub);
            return true;
        } finally {
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }
    }

    boolean drawFullDirectOpaque(D3D11RenderPass pass, D3D11Pipeline solidPulled, D3D11Pipeline cutoutPulled,
                                 long sectionsSrv, List<TerrainPages.Page> framePages, long instanceBuffer,
                                 int[] bucketCounts, int[] bucketStarts, int solidInstances, int cutoutInstances,
                                 int lodSolidInstances, int lodCutoutInstances,
                                 int cutoutBucketOffset, int lodSolidBucketOffset, int lodCutoutBucketOffset, int bands,
                                 int fadingBandsMask,
                                 long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler) {
        if (failed) return false;
        long c0 = FFI.callCount;
        try {
            ensureFullDirectShaders();
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }

        c0 = FFI.callCount;
        long ctx = device.context();
        D3D11CommandEncoder encoder = pass.encoder();
        boolean psLm = usePsLightmap();
        boolean useSections = sectionsSrv != NULL;
        boolean texArrReady = BlockTextureArray.ready();
        long solidAtlasSamp = anisoSampler != NULL ? anisoSampler : atlasSampler;
        long cutoutAtlasSamp = cutoutMipSampler != NULL ? cutoutMipSampler : solidAtlasSamp;
        long distantCutoutSamp = (DISTANT_POINT_CUTOUT && cutoutPointSampler != NULL) ? cutoutPointSampler : cutoutAtlasSamp;
        long lodArrSrv = texArrReady ? BlockTextureArray.srv() : NULL;
        long lodSolidSamp = texArrReady ? BlockTextureArray.solidSampler() : NULL;
        long lodCutoutSamp = texArrReady ? BlockTextureArray.cutoutSampler() : NULL;
        long lodCutoutPointSamp = texArrReady ? BlockTextureArray.cutoutPointSampler() : NULL;
        long boundPsSrv0 = atlasSrv;
        long boundPsSamp0 = solidAtlasSamp;
        try {
            encoder.ensureTargetsBound(pass);
            encoder.flushPendingDepthClear(pass.depthTexture);
            if (pass.depthTexture != null) pass.depthTexture.cleanUnitDepth = false;
            encoder.setScissorCached(0, 0, pass.targetWidth, pass.targetHeight);
            encoder.setInputLayoutCached(prepassInputLayout);
            encoder.setTopologyCached(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
            encoder.setBlendCached(device.internal.opaqueBlend);
            encoder.setVertexBuffer0Cached(instanceBuffer, TerrainPages.INSTANCE_BYTES);
            encoder.setIndexBufferCached(clusterIndices16, DXGI_FORMAT_R16_UINT);
            long solidRaster = pass.directBackBuffer ? solidPulled.rasterStateNative : solidPulled.rasterState;
            long cutoutRaster = pass.directBackBuffer ? cutoutPulled.rasterStateNative : cutoutPulled.rasterState;
            long boundRaster = solidRaster;
            long boundDepth = solidPulled.depthState;
            encoder.setRasterCached(boundRaster);
            encoder.setDepthCached(boundDepth);

            long vsFog = psLm
                    ? (useSections ? fullDirectHizPslmVs : fullDirectPslmVs)
                    : (useSections ? fullDirectHizVs : fullDirectVs);
            long vsFogNoFade = psLm ? fullDirectFogNoFadePslmVs : fullDirectFogNoFadeVs;
            long vsEnvFog = psLm ? fullDirectEnvFogPslmVs : fullDirectEnvFogVs;
            long vsNoFog = psLm ? fullDirectNoFogPslmVs : fullDirectNoFogVs;
            long solidPsFog = psLm ? solidDirectFastPslmPs : solidDirectFastPs;
            long solidPsNoFog = psLm ? solidDirectNoFogPslmPs : solidDirectNoFogPs;
            long cutoutPsFog = psLm ? cutoutDirectFastPslmPs : cutoutDirectFastPs;
            long cutoutPsNoFog = psLm ? cutoutDirectNoFogPslmPs : cutoutDirectNoFogPs;

            long tgVsFog = psLm
                    ? (useSections ? texGreedyHizPslmVs : texGreedyPslmVs)
                    : (useSections ? texGreedyHizVs : texGreedyVs);
            long tgVsFogNoFade = psLm ? texGreedyFogNoFadePslmVs : texGreedyFogNoFadeVs;
            long tgVsEnvFog = psLm ? texGreedyEnvFogPslmVs : texGreedyEnvFogVs;
            long tgVsNoFog = psLm ? texGreedyNoFogPslmVs : texGreedyNoFogVs;
            long tgSolidPsFog = psLm ? texGreedySolidPslmPs : texGreedySolidPs;
            long tgSolidPsNoFog = psLm ? texGreedySolidNoFogPslmPs : texGreedySolidNoFogPs;
            long tgCutoutPsFog = psLm ? texGreedyCutoutPslmPs : texGreedyCutoutPs;
            long tgCutoutPsNoFog = psLm ? texGreedyCutoutNoFogPslmPs : texGreedyCutoutNoFogPs;

            memPutAddress(scratch, visConstants);
            memPutAddress(scratch + 8, cbFog);
            FFI.callV(fnVSSetCB, ctx, 0, 2, scratch);

            if (psLm) {
                if (useSections) {
                    memPutAddress(scratch, sectionsSrv);
                    FFI.callV(fnVSSetSRV, ctx, 1, 1, scratch);
                }
                memPutAddress(scratch, cbFog);
                FFI.callV(fnPSSetCB, ctx, 0, 1, scratch);
                memPutAddress(scratch, atlasSrv);
                memPutAddress(scratch + 8, lightmapSrv);
                FFI.callV(fnPSSetSRV, ctx, 0, 2, scratch);
                memPutAddress(scratch, boundPsSamp0);
                memPutAddress(scratch + 8, lightmapSampler);
                FFI.callV(fnPSSetSamplers, ctx, 0, 2, scratch);
            } else {
                memPutAddress(scratch, sectionsSrv);
                memPutAddress(scratch + 8, lightmapSrv);
                FFI.callV(fnVSSetSRV, ctx, 1, 2, scratch);
                memPutAddress(scratch, lightmapSampler);
                FFI.callV(fnVSSetSamplers, ctx, 0, 1, scratch);
                memPutAddress(scratch, cbFog);
                FFI.callV(fnPSSetCB, ctx, 0, 1, scratch);
                memPutAddress(scratch, atlasSrv);
                FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                memPutAddress(scratch, boundPsSamp0);
                FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
            }

            long boundVs = -1L;
            long boundPs = -1L;
            long boundPageSrv = -1L;
            int pagesN = framePages.size();
            int clusters = TerrainPages.VIS_CLUSTER_COUNT;
            int bandStride = pagesN * clusters;
            boolean deep = dev.dx11mod.DeepProfile.ENABLED;
            boolean haveLodSolid = lodSolidInstances > 0 && texArrReady;
            boolean haveLodCutout = lodCutoutInstances > 0 && texArrReady;

            boolean interleave = INTERLEAVE_BANDS && bands > 1;
            if (interleave && (solidInstances > 0 || haveLodSolid || cutoutInstances > 0 || haveLodCutout)) {
                boolean anySolid = false, anyCutout = false;
                for (int band = 0; band < bands; band++) {
                    boolean hasSolid = solidInstances > 0 && TerrainPages.rangeHasBuckets(bucketCounts, band * bandStride, bandStride);
                    boolean hasLod = haveLodSolid && TerrainPages.rangeHasBuckets(bucketCounts, lodSolidBucketOffset + band * bandStride, bandStride);
                    boolean hasCut = cutoutInstances > 0 && TerrainPages.rangeHasBuckets(bucketCounts, cutoutBucketOffset + band * bandStride, bandStride);
                    boolean hasLodCut = haveLodCutout && TerrainPages.rangeHasBuckets(bucketCounts, lodCutoutBucketOffset + band * bandStride, bandStride);
                    if (!hasSolid && !hasLod && !hasCut && !hasLodCut) continue;

                    boolean bandNoFade = (fadingBandsMask & (1 << band)) == 0;
                    float bandDist = bandMaxDist(bands, band);
                    boolean bandNoFog = bandNoFade && bandDist <= noFogMaxDist;
                    boolean bandEnvOnly = bandNoFade && !bandNoFog && bandDist <= envOnlyMaxDist;
                    long curVs = bandNoFog ? vsNoFog : (bandEnvOnly ? vsEnvFog : (bandNoFade ? vsFogNoFade : vsFog));
                    long curTgVs = bandNoFog ? tgVsNoFog : (bandEnvOnly ? tgVsEnvFog : (bandNoFade ? tgVsFogNoFade : tgVsFog));

                    if (hasSolid || hasLod) {
                        anySolid = true;
                        long tSolidPart = device.gpuTimers.beginSub();
                        long tBand = (deep && band < SOLID_BAND_LABELS.length) ? device.gpuTimers.beginSub() : 0L;
                        if (solidRaster != boundRaster) { boundRaster = solidRaster; encoder.setRasterCached(boundRaster); }
                        if (solidPulled.depthState != boundDepth) { boundDepth = solidPulled.depthState; encoder.setDepthCached(boundDepth); }
                        long curPs = bandNoFog ? solidPsNoFog : solidPsFog;
                        long curTgPs = bandNoFog ? tgSolidPsNoFog : tgSolidPsFog;
                        boolean lodFirst = band >= 1;
                        for (int step = 0; step < 2; step++) {
                            boolean doLod = (step == 0) == lodFirst;
                            if (doLod) {
                                if (!hasLod) continue;
                                if (boundVs != curTgVs) { boundVs = curTgVs; encoder.setVsCached(boundVs); }
                                if (boundPs != curTgPs) { boundPs = curTgPs; encoder.setPsCached(boundPs); }
                                if (boundPsSrv0 != lodArrSrv) {
                                    boundPsSrv0 = lodArrSrv;
                                    memPutAddress(scratch, lodArrSrv);
                                    FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                                }
                                if (boundPsSamp0 != lodSolidSamp) {
                                    boundPsSamp0 = lodSolidSamp;
                                    memPutAddress(scratch, lodSolidSamp);
                                    FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                                }
                                boundPageSrv = drawBandBucketsTracked(ctx, framePages, bucketCounts, bucketStarts,
                                        lodSolidBucketOffset + band * bandStride, 0, 0L, boundPageSrv, false);
                            } else {
                                if (!hasSolid) continue;
                                if (boundVs != curVs) { boundVs = curVs; encoder.setVsCached(boundVs); }
                                if (boundPs != curPs) { boundPs = curPs; encoder.setPsCached(boundPs); }
                                if (boundPsSrv0 != atlasSrv) {
                                    boundPsSrv0 = atlasSrv;
                                    memPutAddress(scratch, atlasSrv);
                                    FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                                }
                                if (boundPsSamp0 != solidAtlasSamp) {
                                    boundPsSamp0 = solidAtlasSamp;
                                    memPutAddress(scratch, solidAtlasSamp);
                                    FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                                }
                                boundPageSrv = drawBandBucketsTracked(ctx, framePages, bucketCounts, bucketStarts,
                                        band * bandStride, 0, 0L, boundPageSrv, false);
                            }
                        }
                        if (tBand != 0L) device.gpuTimers.endSub(SOLID_BAND_LABELS[band], tBand);
                        device.gpuTimers.endSub("Solid direct", tSolidPart);
                    }

                    if (hasCut || hasLodCut) {
                        anyCutout = true;
                        long tCutPart = device.gpuTimers.beginSub();
                        long tBand = (deep && band < CUTOUT_BAND_LABELS.length) ? device.gpuTimers.beginSub() : 0L;
                        if (cutoutRaster != boundRaster) { boundRaster = cutoutRaster; encoder.setRasterCached(boundRaster); }
                        if (cutoutPulled.depthState != boundDepth) { boundDepth = cutoutPulled.depthState; encoder.setDepthCached(boundDepth); }
                        long curPs = bandNoFog ? cutoutPsNoFog : cutoutPsFog;
                        long curTgPs = bandNoFog ? tgCutoutPsNoFog : tgCutoutPsFog;
                        long bandCutoutSamp = band >= 2 ? distantCutoutSamp : cutoutAtlasSamp;
                        long bandLodCutoutSamp = (DISTANT_POINT_CUTOUT && band >= 2 && lodCutoutPointSamp != NULL) ? lodCutoutPointSamp : lodCutoutSamp;
                        boolean lodFirst = band >= 1;
                        for (int step = 0; step < 2; step++) {
                            boolean doLod = (step == 0) == lodFirst;
                            if (doLod) {
                                if (!hasLodCut) continue;
                                if (boundVs != curTgVs) { boundVs = curTgVs; encoder.setVsCached(boundVs); }
                                if (boundPs != curTgPs) { boundPs = curTgPs; encoder.setPsCached(boundPs); }
                                if (boundPsSrv0 != lodArrSrv) {
                                    boundPsSrv0 = lodArrSrv;
                                    memPutAddress(scratch, lodArrSrv);
                                    FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                                }
                                if (boundPsSamp0 != bandLodCutoutSamp) {
                                    boundPsSamp0 = bandLodCutoutSamp;
                                    memPutAddress(scratch, bandLodCutoutSamp);
                                    FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                                }
                                boundPageSrv = drawBandBucketsTracked(ctx, framePages, bucketCounts, bucketStarts,
                                        lodCutoutBucketOffset + band * bandStride, 0, 0L, boundPageSrv, true);
                            } else {
                                if (!hasCut) continue;
                                if (boundVs != curVs) { boundVs = curVs; encoder.setVsCached(boundVs); }
                                if (boundPs != curPs) { boundPs = curPs; encoder.setPsCached(boundPs); }
                                if (boundPsSrv0 != atlasSrv) {
                                    boundPsSrv0 = atlasSrv;
                                    memPutAddress(scratch, atlasSrv);
                                    FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                                }
                                if (boundPsSamp0 != bandCutoutSamp) {
                                    boundPsSamp0 = bandCutoutSamp;
                                    memPutAddress(scratch, bandCutoutSamp);
                                    FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                                }
                                boundPageSrv = drawBandBucketsTracked(ctx, framePages, bucketCounts, bucketStarts,
                                        cutoutBucketOffset + band * bandStride, 0, 0L, boundPageSrv, true);
                            }
                        }
                        if (tBand != 0L) device.gpuTimers.endSub(CUTOUT_BAND_LABELS[band], tBand);
                        device.gpuTimers.endSub("Cutout direct", tCutPart);
                    }
                }
                if (anySolid) dev.dx11mod.FrameStats.pulledBatches++;
                if (anyCutout) dev.dx11mod.FrameStats.pulledBatches++;
                return true;
            }

            if (solidInstances > 0 || haveLodSolid) {
                long tSolidAll = device.gpuTimers.beginSub();
                if (haveLodSolid) {
                    for (int step = 0; step < 2; step++) {
                        boolean doLod = (step == 0);
                        if (!doLod && solidInstances <= 0) continue;
                        for (int band = 0; band < bands; band++) {
                            int bOff = (doLod ? lodSolidBucketOffset : 0) + band * bandStride;
                            if (!TerrainPages.rangeHasBuckets(bucketCounts, bOff, bandStride)) continue;
                            long tBand = (deep && bands > 1 && band < SOLID_BAND_LABELS.length) ? device.gpuTimers.beginSub() : 0L;
                            boolean bandNoFade = (fadingBandsMask & (1 << band)) == 0;
                            float bandDist = bandMaxDist(bands, band);
                            boolean bandNoFog = bandNoFade && bandDist <= noFogMaxDist;
                            boolean bandEnvOnly = bandNoFade && !bandNoFog && bandDist <= envOnlyMaxDist;
                            if (doLod) {
                                long curTgVs = bandNoFog ? tgVsNoFog : (bandEnvOnly ? tgVsEnvFog : (bandNoFade ? tgVsFogNoFade : tgVsFog));
                                long curTgPs = bandNoFog ? tgSolidPsNoFog : tgSolidPsFog;
                                if (boundVs != curTgVs) { boundVs = curTgVs; encoder.setVsCached(boundVs); }
                                if (boundPs != curTgPs) { boundPs = curTgPs; encoder.setPsCached(boundPs); }
                                if (boundPsSrv0 != lodArrSrv) {
                                    boundPsSrv0 = lodArrSrv;
                                    memPutAddress(scratch, lodArrSrv);
                                    FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                                }
                                if (boundPsSamp0 != lodSolidSamp) {
                                    boundPsSamp0 = lodSolidSamp;
                                    memPutAddress(scratch, lodSolidSamp);
                                    FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                                }
                            } else {
                                long curVs = bandNoFog ? vsNoFog : (bandEnvOnly ? vsEnvFog : (bandNoFade ? vsFogNoFade : vsFog));
                                long curPs = bandNoFog ? solidPsNoFog : solidPsFog;
                                if (boundVs != curVs) { boundVs = curVs; encoder.setVsCached(boundVs); }
                                if (boundPs != curPs) { boundPs = curPs; encoder.setPsCached(boundPs); }
                                if (boundPsSrv0 != atlasSrv) {
                                    boundPsSrv0 = atlasSrv;
                                    memPutAddress(scratch, atlasSrv);
                                    FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                                }
                                if (boundPsSamp0 != solidAtlasSamp) {
                                    boundPsSamp0 = solidAtlasSamp;
                                    memPutAddress(scratch, solidAtlasSamp);
                                    FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                                }
                            }
                            boundPageSrv = drawBandBucketsTracked(ctx, framePages, bucketCounts, bucketStarts,
                                    bOff, 0, 0L, boundPageSrv, false);
                            if (tBand != 0L) device.gpuTimers.endSub(SOLID_BAND_LABELS[band], tBand);
                        }
                    }
                } else {
                    if (boundPsSrv0 != atlasSrv) {
                        boundPsSrv0 = atlasSrv;
                        memPutAddress(scratch, atlasSrv);
                        FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                    }
                    if (boundPsSamp0 != solidAtlasSamp) {
                        boundPsSamp0 = solidAtlasSamp;
                        memPutAddress(scratch, solidAtlasSamp);
                        FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                    }
                    for (int band = 0; band < bands; band++) {
                        int bOff = band * bandStride;
                        if (!TerrainPages.rangeHasBuckets(bucketCounts, bOff, bandStride)) continue;
                        long tBand = (deep && bands > 1 && band < SOLID_BAND_LABELS.length) ? device.gpuTimers.beginSub() : 0L;
                        boolean bandNoFade = (fadingBandsMask & (1 << band)) == 0;
                        float bandDist = bandMaxDist(bands, band);
                        boolean bandNoFog = bandNoFade && bandDist <= noFogMaxDist;
                        boolean bandEnvOnly = bandNoFade && !bandNoFog && bandDist <= envOnlyMaxDist;
                        long curVs = bandNoFog ? vsNoFog : (bandEnvOnly ? vsEnvFog : (bandNoFade ? vsFogNoFade : vsFog));
                        long curPs = bandNoFog ? solidPsNoFog : solidPsFog;
                        if (boundVs != curVs) { boundVs = curVs; encoder.setVsCached(boundVs); }
                        if (boundPs != curPs) { boundPs = curPs; encoder.setPsCached(boundPs); }
                        boundPageSrv = drawBandBucketsTracked(ctx, framePages, bucketCounts, bucketStarts,
                                bOff, 0, 0L, boundPageSrv, false);
                        if (tBand != 0L) device.gpuTimers.endSub(SOLID_BAND_LABELS[band], tBand);
                    }
                }
                device.gpuTimers.endSub("Solid direct", tSolidAll);
                dev.dx11mod.FrameStats.pulledBatches++;
            }

            if (cutoutInstances > 0 || haveLodCutout) {
                long tCutoutAll = device.gpuTimers.beginSub();
                if (cutoutRaster != boundRaster) {
                    boundRaster = cutoutRaster;
                    encoder.setRasterCached(boundRaster);
                }
                if (cutoutPulled.depthState != boundDepth) {
                    boundDepth = cutoutPulled.depthState;
                    encoder.setDepthCached(boundDepth);
                }
                if (haveLodCutout) {
                    for (int step = 0; step < 2; step++) {
                        boolean doLod = (step == 0);
                        if (!doLod && cutoutInstances <= 0) continue;
                        for (int band = 0; band < bands; band++) {
                            int bOff = (doLod ? lodCutoutBucketOffset : cutoutBucketOffset) + band * bandStride;
                            if (!TerrainPages.rangeHasBuckets(bucketCounts, bOff, bandStride)) continue;
                            long tBand = (deep && bands > 1 && band < CUTOUT_BAND_LABELS.length) ? device.gpuTimers.beginSub() : 0L;
                            boolean bandNoFade = (fadingBandsMask & (1 << band)) == 0;
                            float bandDist = bandMaxDist(bands, band);
                            boolean bandNoFog = bandNoFade && bandDist <= noFogMaxDist;
                            boolean bandEnvOnly = bandNoFade && !bandNoFog && bandDist <= envOnlyMaxDist;
                            if (doLod) {
                                long curTgVs = bandNoFog ? tgVsNoFog : (bandEnvOnly ? tgVsEnvFog : (bandNoFade ? tgVsFogNoFade : tgVsFog));
                                long curTgPs = bandNoFog ? tgCutoutPsNoFog : tgCutoutPsFog;
                                long bandLodCutoutSamp = (DISTANT_POINT_CUTOUT && band >= 2 && lodCutoutPointSamp != NULL) ? lodCutoutPointSamp : lodCutoutSamp;
                                if (boundVs != curTgVs) { boundVs = curTgVs; encoder.setVsCached(boundVs); }
                                if (boundPs != curTgPs) { boundPs = curTgPs; encoder.setPsCached(boundPs); }
                                if (boundPsSrv0 != lodArrSrv) {
                                    boundPsSrv0 = lodArrSrv;
                                    memPutAddress(scratch, lodArrSrv);
                                    FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                                }
                                if (boundPsSamp0 != bandLodCutoutSamp) {
                                    boundPsSamp0 = bandLodCutoutSamp;
                                    memPutAddress(scratch, bandLodCutoutSamp);
                                    FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                                }
                            } else {
                                long curVs = bandNoFog ? vsNoFog : (bandEnvOnly ? vsEnvFog : (bandNoFade ? vsFogNoFade : vsFog));
                                long curPs = bandNoFog ? cutoutPsNoFog : cutoutPsFog;
                                long bandCutoutSamp = band >= 2 ? distantCutoutSamp : cutoutAtlasSamp;
                                if (boundVs != curVs) { boundVs = curVs; encoder.setVsCached(boundVs); }
                                if (boundPs != curPs) { boundPs = curPs; encoder.setPsCached(boundPs); }
                                if (boundPsSrv0 != atlasSrv) {
                                    boundPsSrv0 = atlasSrv;
                                    memPutAddress(scratch, atlasSrv);
                                    FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                                }
                                if (boundPsSamp0 != bandCutoutSamp) {
                                    boundPsSamp0 = bandCutoutSamp;
                                    memPutAddress(scratch, bandCutoutSamp);
                                    FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                                }
                            }
                            boundPageSrv = drawBandBucketsTracked(ctx, framePages, bucketCounts, bucketStarts,
                                    bOff, 0, 0L, boundPageSrv, true);
                            if (tBand != 0L) device.gpuTimers.endSub(CUTOUT_BAND_LABELS[band], tBand);
                        }
                    }
                } else {
                    if (boundPsSrv0 != atlasSrv) {
                        boundPsSrv0 = atlasSrv;
                        memPutAddress(scratch, atlasSrv);
                        FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                    }
                    for (int band = 0; band < bands; band++) {
                        int bOff = cutoutBucketOffset + band * bandStride;
                        if (!TerrainPages.rangeHasBuckets(bucketCounts, bOff, bandStride)) continue;
                        long tBand = (deep && bands > 1 && band < CUTOUT_BAND_LABELS.length) ? device.gpuTimers.beginSub() : 0L;
                        boolean bandNoFade = (fadingBandsMask & (1 << band)) == 0;
                        float bandDist = bandMaxDist(bands, band);
                        boolean bandNoFog = bandNoFade && bandDist <= noFogMaxDist;
                        boolean bandEnvOnly = bandNoFade && !bandNoFog && bandDist <= envOnlyMaxDist;
                        long curVs = bandNoFog ? vsNoFog : (bandEnvOnly ? vsEnvFog : (bandNoFade ? vsFogNoFade : vsFog));
                        long curPs = bandNoFog ? cutoutPsNoFog : cutoutPsFog;
                        long bandCutoutSamp = band >= 2 ? distantCutoutSamp : cutoutAtlasSamp;
                        if (boundVs != curVs) { boundVs = curVs; encoder.setVsCached(boundVs); }
                        if (boundPs != curPs) { boundPs = curPs; encoder.setPsCached(boundPs); }
                        if (boundPsSamp0 != bandCutoutSamp) {
                            boundPsSamp0 = bandCutoutSamp;
                            memPutAddress(scratch, bandCutoutSamp);
                            FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                        }
                        boundPageSrv = drawBandBucketsTracked(ctx, framePages, bucketCounts, bucketStarts,
                                bOff, 0, 0L, boundPageSrv, true);
                        if (tBand != 0L) device.gpuTimers.endSub(CUTOUT_BAND_LABELS[band], tBand);
                    }
                }
                device.gpuTimers.endSub("Cutout direct", tCutoutAll);
                dev.dx11mod.FrameStats.pulledBatches++;
            }
            return true;
        } finally {
            encoder.markVisResourceSlots(2, 1, psLm ? (useSections ? 2 : 1) : 3, psLm ? 2 : 1, psLm ? 0 : 1, psLm ? 2 : 1,
                    boundPsSrv0, psLm ? lightmapSrv : -1L, boundPsSamp0, psLm ? lightmapSampler : -1L);
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }
    }

    boolean drawFullDirectIndirect(D3D11RenderPass pass, D3D11Pipeline pulledTemplate, long sectionsSrv,
                                   List<TerrainPages.Page> framePages, long instanceBuffer,
                                   int[] bucketCounts, long argsBuffer, int bands,
                                   boolean cutout, boolean bindCommon, boolean bindTargets,
                                   long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler) {
        if (failed) return false;
        long c0 = FFI.callCount;
        try {
            ensureFullDirectShaders();
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }

        c0 = FFI.callCount;
        long ctx = device.context();
        try {
            long tSub = device.gpuTimers.beginSub();
            if (pass.depthTexture != null) pass.depthTexture.cleanUnitDepth = false;
            pass.encoder().ensureTargetsBound(pass);
            pass.encoder().flushPendingDepthClear(pass.depthTexture);
            if (bindTargets) {
                memPutAddress(scratch, pass.colorRtv);
                FFI.callV(fnOMSetRenderTargets, ctx, 1, scratch, pass.dsv);
            }
            boolean psLm = usePsLightmap();
            if (bindCommon) {
                setViewportAndScissor(ctx, pass.targetWidth, pass.targetHeight);
                FFI.callV(fnIASetInputLayout, ctx, prepassInputLayout);
                FFI.callV(fnIASetPrimitiveTopology, ctx, D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
                FFI.callV(fnOMSetBlendState, ctx, device.internal.opaqueBlend, NULL, 0xFFFFFFFFL);
                bindClusterInputs(ctx, pulledTemplate, instanceBuffer, pass.directBackBuffer);
                FFI.callV(fnOMSetDepthStencilState, ctx, pulledTemplate.depthState, 0);
                FFI.callV(fnVSSetShader, ctx, psLm ? fullDirectHizPslmVs : fullDirectHizVs, NULL, 0);
                memPutAddress(scratch, visConstants);
                memPutAddress(scratch + 8, cbFog);
                FFI.callV(fnVSSetCB, ctx, 0, 2, scratch);
                memPutAddress(scratch, cbFog);
                FFI.callV(fnPSSetCB, ctx, 0, 1, scratch);
                if (psLm) {
                    memPutAddress(scratch, sectionsSrv);
                    FFI.callV(fnVSSetSRV, ctx, 1, 1, scratch);
                    memPutAddress(scratch, atlasSrv);
                    memPutAddress(scratch + 8, lightmapSrv);
                    FFI.callV(fnPSSetSRV, ctx, 0, 2, scratch);
                    long samp = cutout && cutoutMipSampler != NULL ? cutoutMipSampler : (anisoSampler != NULL ? anisoSampler : atlasSampler);
                    memPutAddress(scratch, samp);
                    memPutAddress(scratch + 8, lightmapSampler);
                    FFI.callV(fnPSSetSamplers, ctx, 0, 2, scratch);
                } else {
                    memPutAddress(scratch, sectionsSrv);
                    memPutAddress(scratch + 8, lightmapSrv);
                    FFI.callV(fnVSSetSRV, ctx, 1, 2, scratch);
                    memPutAddress(scratch, lightmapSampler);
                    FFI.callV(fnVSSetSamplers, ctx, 0, 1, scratch);
                    memPutAddress(scratch, atlasSrv);
                    FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
                    long samp = cutout && cutoutMipSampler != NULL ? cutoutMipSampler : (anisoSampler != NULL ? anisoSampler : atlasSampler);
                    memPutAddress(scratch, samp);
                    FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
                }
            } else {
                memPutAddress(scratch, instanceBuffer);
                memPutInt(scratch + 8, TerrainPages.INSTANCE_BYTES);
                memPutInt(scratch + 12, 0);
                FFI.callV(fnIASetVertexBuffers, ctx, 0, 1, scratch, scratch + 8, scratch + 12);
                FFI.callV(fnRSSetState, ctx, pass.directBackBuffer ? pulledTemplate.rasterStateNative : pulledTemplate.rasterState);
                FFI.callV(fnOMSetDepthStencilState, ctx, pulledTemplate.depthState, 0);
                long samp = cutout && cutoutMipSampler != NULL ? cutoutMipSampler : (anisoSampler != NULL ? anisoSampler : atlasSampler);
                memPutAddress(scratch, samp);
                FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
            }
            long ps = psLm
                    ? (cutout ? cutoutDirectFastPslmPs : solidDirectFastPslmPs)
                    : (cutout ? cutoutDirectFastPs : solidDirectFastPs);
            FFI.callV(fnPSSetShader, ctx, ps, NULL, 0);
            drawClusterBuckets(ctx, framePages, bucketCounts, null, 0, bands, 0, argsBuffer);
            device.gpuTimers.endSub(cutout ? "Cutout direct" : "Solid direct", tSub);
            return true;
        } finally {
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }
    }

    private static final String[] SOLID_BAND_LABELS = {"Solid B0", "Solid B1", "Solid B2", "Solid B3", "Solid B4", "Solid B5"};
    private static final String[] CUTOUT_BAND_LABELS = {"Cutout B0", "Cutout B1", "Cutout B2", "Cutout B3", "Cutout B4", "Cutout B5"};

    private long drawBandBucketsTracked(long ctx, List<TerrainPages.Page> framePages, int[] bucketCounts,
                                        int[] bucketStarts, int bandBase, int streamMode,
                                        long argsBuffer, long boundPageSrv, boolean isCutout) {
        int clusters = TerrainPages.VIS_CLUSTER_COUNT;
        int pagesN = framePages.size();
        boolean deep = dev.dx11mod.DeepProfile.ENABLED;
        for (int p = 0; p < pagesN; p++) {
            TerrainPages.Page page = framePages.get(p);
            int base = bandBase + p * clusters;
            if (!TerrainPages.rangeHasBuckets(bucketCounts, base, clusters)) continue;
            long srv = streamMode != 0 ? page.posSrv : page.srv;
            if (srv != boundPageSrv) {
                boundPageSrv = srv;
                memPutAddress(scratch, srv);
                FFI.callV(fnVSSetSRV, ctx, 0, 1, scratch);
                if (deep) dev.dx11mod.DeepProfile.d3dSrvBinds++;
            }
            for (int c = 0; c < clusters; c++) {
                int b = base + c;
                if (bucketCounts[b] == 0) continue;
                if (argsBuffer != 0L) {
                    FFI.callV(fnDrawIndexedInstancedIndirect, ctx, argsBuffer, b * 20);
                } else {
                    FFI.callV(fnDrawIndexedInstanced, ctx,
                            TerrainPages.VIS_CLUSTERS[c] * 6, bucketCounts[b], 0, 0, bucketStarts[b]);
                }
                if (deep) {
                    dev.dx11mod.DeepProfile.passDraw();
                    if (isCutout) {
                        dev.dx11mod.DeepProfile.tdCutoutDraws++;
                        dev.dx11mod.DeepProfile.tdCutoutInsts += bucketCounts[b];
                    } else {
                        dev.dx11mod.DeepProfile.tdSolidDraws++;
                        dev.dx11mod.DeepProfile.tdSolidInsts += bucketCounts[b];
                    }
                }
            }
        }
        return boundPageSrv;
    }

    void resolveOpaque(D3D11RenderPass pass, long sectionsSrv, List<TerrainPages.Page> framePages,
                       long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler) {
        long c0 = FFI.callCount;
        D3D11CommandEncoder encoder = pass.encoder();
        long ctx = device.context();
        try {
            long tRes = device.gpuTimers.beginSub();

            boolean singlePage = framePages.size() == 1
                    && (framePages.get(0).globalSlot == 0 || framePages.get(0).globalSlot < 0);

            memPutAddress(scratch, pass.colorRtv);
            FFI.callV(fnOMSetRenderTargets, ctx, 1, scratch, pass.dsv);
            FFI.callV(fnIASetInputLayout, ctx, NULL);
            FFI.callV(fnIASetPrimitiveTopology, ctx, D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
            boolean useAniso = ANISO_RESOLVE && anisoSampler != NULL;
            long ps = useAniso
                    ? (singlePage ? resolvePsSingleAniso : resolvePsAniso)
                    : (singlePage ? resolvePsSingle : resolvePs);
            FFI.callV(fnVSSetShader, ctx, resolveVs, NULL, 0);
            FFI.callV(fnPSSetShader, ctx, ps, NULL, 0);
            FFI.callV(fnOMSetBlendState, ctx, device.internal.opaqueBlend, NULL, 0xFFFFFFFFL);
            FFI.callV(fnOMSetDepthStencilState, ctx, readOnlyDepthGreater, 0);
            FFI.callV(fnRSSetState, ctx, device.internal.noCullScissor);

            memPutAddress(scratch, visConstants);
            FFI.callV(fnVSSetCB, ctx, 0, 1, scratch);
            memPutAddress(scratch, visConstants);
            memPutAddress(scratch + 8, cbGlobals);
            memPutAddress(scratch + 16, cbFog);
            FFI.callV(fnPSSetCB, ctx, 0, 3, scratch);

            int totalSrvs = singlePage ? 5 : 4 + MAX_PAGES;
            memPutAddress(scratch, visSrv);
            memPutAddress(scratch + 8, sectionsSrv);
            memPutAddress(scratch + 16, atlasSrv);
            memPutAddress(scratch + 24, lightmapSrv);
            if (singlePage) {
                memPutAddress(scratch + 32, framePages.get(0).srv);
            } else {
                for (int p = 0; p < MAX_PAGES; p++) memPutAddress(scratch + (long) (4 + p) * 8, NULL);
                for (int p = 0; p < framePages.size(); p++) {
                    TerrainPages.Page page = framePages.get(p);
                    int slot = page.globalSlot >= 0 ? page.globalSlot : p;
                    if (slot < MAX_PAGES) memPutAddress(scratch + (long) (4 + slot) * 8, page.srv);
                }
            }
            FFI.callV(fnPSSetSRV, ctx, 0, totalSrvs, scratch);

            memPutAddress(scratch, ANISO_RESOLVE && anisoSampler != NULL ? anisoSampler : atlasSampler);
            memPutAddress(scratch + 8, lightmapSampler);
            FFI.callV(fnPSSetSamplers, ctx, 0, 2, scratch);

            FFI.callV(fnDraw, ctx, 3, 0);
            device.gpuTimers.endSub("Vis resolve", tRes);

            memPutAddress(scratch, NULL);
            FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
        } finally {
            encoder.invalidateVisTouchedState(true);
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }
    }

    boolean drawDirectCutout(D3D11RenderPass pass, D3D11Pipeline pulledTemplate, ByteBuffer frameScratch, long frameId,
                             long sectionsSrv, List<TerrainPages.Page> framePages, long instanceBuffer,
                             int[] bucketCounts, int[] bucketStarts, int bucketOffset, int bands,
                             long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler,
                             boolean afterResolve) {
        if (failed) return false;
        GpuBufferSlice globalsSlice = pass.uniforms.get("Globals");
        GpuBufferSlice projSlice = pass.uniforms.get("Projection");
        GpuBufferSlice fogSlice = pass.uniforms.get("Fog");
        if (globalsSlice == null || projSlice == null || fogSlice == null) return false;
        if (!(projSlice.buffer() instanceof D3D11Buffer projBuf) || projBuf.cpu == null) return false;
        if (!(globalsSlice.buffer() instanceof D3D11Buffer globalsBuf) || globalsBuf.cpu == null) return false;

        long c0 = FFI.callCount;
        try {
            ensureCommonResources();
            ensureCutoutDirectShaders();
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }

        D3D11CommandEncoder encoder = pass.encoder();
        if (!afterResolve) {
            cbGlobals = encoder.uploadConstant(1, globalsSlice);
            cbFog = encoder.uploadConstant(3, fogSlice);
        }

        c0 = FFI.callCount;
        long ctx = device.context();
        try {
            encoder.ensureTargetsBound(pass);
            encoder.flushPendingDepthClear(pass.depthTexture);
            long tSub = device.gpuTimers.beginSub();
            boolean flipY = !pass.directBackBuffer;
            if (constantsFrame != frameId || constantsWidth != pass.targetWidth || constantsHeight != pass.targetHeight
                    || constantsFlipY != flipY || !constantsResolveMatrices) {
                long fogAddr = (fogSlice.buffer() instanceof D3D11Buffer fb && fb.cpu != null)
                        ? memAddress(fb.cpu) + fogSlice.offset() : NULL;
                uploadConstants(memAddress(frameScratch), memAddress(projBuf.cpu) + projSlice.offset(),
                        memAddress(globalsBuf.cpu) + globalsSlice.offset(), fogAddr, pass.targetWidth, pass.targetHeight, true, flipY);
                constantsFrame = frameId;
                constantsWidth = pass.targetWidth;
                constantsHeight = pass.targetHeight;
                constantsResolveMatrices = true;
                constantsFlipY = flipY;
            }
            if (!afterResolve) {
                setViewportAndScissor(ctx, pass.targetWidth, pass.targetHeight);
                FFI.callV(fnIASetPrimitiveTopology, ctx, D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
                FFI.callV(fnOMSetBlendState, ctx, device.internal.opaqueBlend, NULL, 0xFFFFFFFFL);
                memPutAddress(scratch, visConstants);
                FFI.callV(fnVSSetCB, ctx, 0, 1, scratch);
                memPutAddress(scratch, visConstants);
                memPutAddress(scratch + 8, cbGlobals);
                memPutAddress(scratch + 16, cbFog);
                FFI.callV(fnPSSetCB, ctx, 0, 3, scratch);
            }
            memPutAddress(scratch, atlasSampler);
            FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);
            FFI.callV(fnIASetInputLayout, ctx, prepassInputLayout);
            bindClusterInputs(ctx, pulledTemplate, instanceBuffer, pass.directBackBuffer);
            FFI.callV(fnOMSetDepthStencilState, ctx, pulledTemplate.depthState, 0);
            FFI.callV(fnVSSetShader, ctx, cutoutDirectVs, NULL, 0);
            FFI.callV(fnPSSetShader, ctx, cutoutDirectPs, NULL, 0);

            memPutAddress(scratch, sectionsSrv);
            memPutAddress(scratch + 8, lightmapSrv);
            FFI.callV(fnVSSetSRV, ctx, 1, 2, scratch);
            memPutAddress(scratch, lightmapSampler);
            FFI.callV(fnVSSetSamplers, ctx, 0, 1, scratch);

            memPutAddress(scratch, atlasSrv);
            FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);

            drawClusterBuckets(ctx, framePages, bucketCounts, bucketStarts, bucketOffset, bands, 0, 0L);
            device.gpuTimers.endSub("Cutout direct", tSub);
            return true;
        } finally {
            encoder.invalidateVisTouchedState(true);
            dev.dx11mod.FrameStats.callsVis += FFI.callCount - c0;
        }
    }

    boolean drawSorted(D3D11RenderPass pass, D3D11Pipeline pulledTemplate, ByteBuffer frameScratch, long frameId,
                       long pageSrv, long instSrv, long sortedIb, int indexCount, boolean tripwire, boolean noFog,
                       long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler) {
        if (failed) return false;
        GpuBufferSlice globalsSlice = pass.uniforms.get("Globals");
        GpuBufferSlice projSlice = pass.uniforms.get("Projection");
        GpuBufferSlice fogSlice = pass.uniforms.get("Fog");
        if (globalsSlice == null || projSlice == null || fogSlice == null) return false;
        if (!(projSlice.buffer() instanceof D3D11Buffer projBuf) || projBuf.cpu == null) return false;
        if (!(globalsSlice.buffer() instanceof D3D11Buffer globalsBuf) || globalsBuf.cpu == null) return false;

        long c0 = FFI.callCount;
        try {
            ensureCommonResources();
            ensureSortedShaders();
        } catch (RuntimeException e) {
            fail(e);
            return false;
        } finally {
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }

        boolean useAniso = ANISO_RESOLVE && anisoSampler != NULL;
        D3D11CommandEncoder encoder = pass.encoder();
        long globalsCb = useAniso ? NULL : encoder.uploadConstant(1, globalsSlice);
        long fogCb = encoder.uploadConstant(3, fogSlice);

        c0 = FFI.callCount;
        long ctx = device.context();
        try {
            encoder.ensureTargetsBound(pass);
            encoder.flushPendingDepthClear(pass.depthTexture);
            if (pass.depthTexture != null && pulledTemplate.info.isWriteDepth()) pass.depthTexture.cleanUnitDepth = false;
            boolean needFull = !useAniso;
            boolean flipY = !pass.directBackBuffer;
            if (constantsFrame != frameId || constantsWidth != pass.targetWidth || constantsHeight != pass.targetHeight
                    || constantsFlipY != flipY || (needFull && !constantsResolveMatrices)) {
                long fogAddr = (fogSlice.buffer() instanceof D3D11Buffer fb && fb.cpu != null)
                        ? memAddress(fb.cpu) + fogSlice.offset() : NULL;
                uploadConstants(memAddress(frameScratch), memAddress(projBuf.cpu) + projSlice.offset(),
                        memAddress(globalsBuf.cpu) + globalsSlice.offset(), fogAddr, pass.targetWidth, pass.targetHeight, needFull, flipY);
                constantsFrame = frameId;
                constantsWidth = pass.targetWidth;
                constantsHeight = pass.targetHeight;
                constantsResolveMatrices = needFull;
                constantsFlipY = flipY;
            }
            encoder.setScissorCached(0, 0, pass.targetWidth, pass.targetHeight);

            boolean useNoFog = noFog && useAniso && !tripwire && sortedSingleNoFogVs != NULL && translucentNoFogPsAniso != NULL;
            encoder.setInputLayoutCached(NULL);
            encoder.setTopologyCached(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
            encoder.setIndexBufferCached(sortedIb, DXGI_FORMAT_R32_UINT);
            encoder.setVsCached(useNoFog ? sortedSingleNoFogVs : sortedSingleVs);
            encoder.setPsCached(useNoFog
                    ? translucentNoFogPsAniso
                    : (useAniso ? (tripwire ? tripwirePsAniso : translucentPsAniso) : (tripwire ? tripwirePs : translucentPs)));
            encoder.setBlendCached(pulledTemplate.blendState);
            encoder.setDepthCached(pulledTemplate.depthState);
            encoder.setRasterCached(pass.directBackBuffer ? pulledTemplate.rasterStateNative : pulledTemplate.rasterState);

            memPutAddress(scratch, visConstants);
            memPutAddress(scratch + 8, fogCb);
            FFI.callV(fnVSSetCB, ctx, 0, 2, scratch);
            if (useAniso) {
                memPutAddress(scratch, fogCb);
                FFI.callV(fnPSSetCB, ctx, 0, 1, scratch);
            } else {
                memPutAddress(scratch, visConstants);
                memPutAddress(scratch + 8, globalsCb);
                memPutAddress(scratch + 16, fogCb);
                FFI.callV(fnPSSetCB, ctx, 0, 3, scratch);
            }

            memPutAddress(scratch, pageSrv);
            memPutAddress(scratch + 8, instSrv);
            memPutAddress(scratch + 16, lightmapSrv);
            FFI.callV(fnVSSetSRV, ctx, 0, 3, scratch);
            memPutAddress(scratch, lightmapSampler);
            FFI.callV(fnVSSetSamplers, ctx, 0, 1, scratch);

            long psSamp = useAniso ? anisoSampler : atlasSampler;
            memPutAddress(scratch, atlasSrv);
            FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
            memPutAddress(scratch, psSamp);
            FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);

            long tSub = dev.dx11mod.DeepProfile.ENABLED ? device.gpuTimers.beginSub() : 0L;
            FFI.callV(fnDrawIndexed, ctx, indexCount, 0, 0);
            if (tSub != 0L) device.gpuTimers.endSub("Sorted single", tSub);
            if (dev.dx11mod.DeepProfile.ENABLED) {
                dev.dx11mod.DeepProfile.passDraw();
                dev.dx11mod.DeepProfile.tdSortedSingleDraws++;
                long q = indexCount / 6;
                dev.dx11mod.DeepProfile.tdSortedQuads += q;
                dev.dx11mod.DeepProfile.tdSortedIbQuads += q;
            }
            return true;
        } finally {
            encoder.markVisResourceSlots(2, useAniso ? 1 : 3, 3, 1, 1, 1,
                    atlasSrv, -1L, useAniso ? anisoSampler : atlasSampler, -1L);
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }
    }

    int drawSortedRuns(D3D11RenderPass pass, D3D11Pipeline pulledTemplate, ByteBuffer frameScratch, long frameId,
                       long[] pageSrvs, int pageCount, long instSrv, long sortedIb, long coplanarInstBuf,
                       int[] runOps, int runCount, boolean tripwire,
                       long atlasSrv, long atlasSampler, long lightmapSrv, long lightmapSampler) {
        if (failed || runCount <= 0 || pageSrvs == null || pageCount <= 0) return 0;
        GpuBufferSlice globalsSlice = pass.uniforms.get("Globals");
        GpuBufferSlice projSlice = pass.uniforms.get("Projection");
        GpuBufferSlice fogSlice = pass.uniforms.get("Fog");
        if (globalsSlice == null || projSlice == null || fogSlice == null) return 0;
        if (!(projSlice.buffer() instanceof D3D11Buffer projBuf) || projBuf.cpu == null) return 0;
        if (!(globalsSlice.buffer() instanceof D3D11Buffer globalsBuf) || globalsBuf.cpu == null) return 0;

        long c0 = FFI.callCount;
        try {
            ensureCommonResources();
            ensureSortedShaders();
        } catch (RuntimeException e) {
            fail(e);
            return 0;
        } finally {
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }

        boolean useAniso = ANISO_RESOLVE && anisoSampler != NULL;
        D3D11CommandEncoder encoder = pass.encoder();
        long globalsCb = useAniso ? NULL : encoder.uploadConstant(1, globalsSlice);
        long fogCb = encoder.uploadConstant(3, fogSlice);

        c0 = FFI.callCount;
        long ctx = device.context();
        boolean singlePage = pageCount == 1;
        try {
            encoder.ensureTargetsBound(pass);
            encoder.flushPendingDepthClear(pass.depthTexture);
            if (pass.depthTexture != null && pulledTemplate.info.isWriteDepth()) pass.depthTexture.cleanUnitDepth = false;
            boolean needFull = !useAniso;
            boolean flipY = !pass.directBackBuffer;
            if (constantsFrame != frameId || constantsWidth != pass.targetWidth || constantsHeight != pass.targetHeight
                    || constantsFlipY != flipY || (needFull && !constantsResolveMatrices)) {
                long fogAddr = (fogSlice.buffer() instanceof D3D11Buffer fb && fb.cpu != null)
                        ? memAddress(fb.cpu) + fogSlice.offset() : NULL;
                uploadConstants(memAddress(frameScratch), memAddress(projBuf.cpu) + projSlice.offset(),
                        memAddress(globalsBuf.cpu) + globalsSlice.offset(), fogAddr, pass.targetWidth, pass.targetHeight, needFull, flipY);
                constantsFrame = frameId;
                constantsWidth = pass.targetWidth;
                constantsHeight = pass.targetHeight;
                constantsResolveMatrices = needFull;
                constantsFlipY = flipY;
            }
            encoder.setScissorCached(0, 0, pass.targetWidth, pass.targetHeight);

            encoder.setTopologyCached(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
            encoder.setPsCached(useAniso
                    ? (tripwire ? tripwirePsAniso : translucentPsAniso)
                    : (tripwire ? tripwirePs : translucentPs));
            encoder.setBlendCached(pulledTemplate.blendState);
            encoder.setDepthCached(pulledTemplate.depthState);
            encoder.setRasterCached(pass.directBackBuffer ? pulledTemplate.rasterStateNative : pulledTemplate.rasterState);

            memPutAddress(scratch, visConstants);
            memPutAddress(scratch + 8, fogCb);
            FFI.callV(fnVSSetCB, ctx, 0, 2, scratch);
            if (useAniso) {
                memPutAddress(scratch, fogCb);
                FFI.callV(fnPSSetCB, ctx, 0, 1, scratch);
            } else {
                memPutAddress(scratch, visConstants);
                memPutAddress(scratch + 8, globalsCb);
                memPutAddress(scratch + 16, fogCb);
                FFI.callV(fnPSSetCB, ctx, 0, 3, scratch);
            }

            int curGroup = runOps[0] >>> 8;
            if (singlePage) {
                memPutAddress(scratch, pageSrvs[0]);
                memPutAddress(scratch + 8, instSrv);
                memPutAddress(scratch + 16, lightmapSrv);
                FFI.callV(fnVSSetSRV, ctx, 0, 3, scratch);
            } else {
                int pgBase = curGroup << 2;
                long p0 = pageSrvs[pgBase];
                long p1 = pgBase + 1 < pageCount ? pageSrvs[pgBase + 1] : p0;
                long p2 = pgBase + 2 < pageCount ? pageSrvs[pgBase + 2] : p0;
                long p3 = pgBase + 3 < pageCount ? pageSrvs[pgBase + 3] : p0;
                memPutAddress(scratch, p0);
                memPutAddress(scratch + 8, instSrv);
                memPutAddress(scratch + 16, lightmapSrv);
                memPutAddress(scratch + 24, p1);
                memPutAddress(scratch + 32, p2);
                memPutAddress(scratch + 40, p3);
                FFI.callV(fnVSSetSRV, ctx, 0, 6, scratch);
            }
            memPutAddress(scratch, lightmapSampler);
            FFI.callV(fnVSSetSamplers, ctx, 0, 1, scratch);

            long psSamp = useAniso ? anisoSampler : atlasSampler;
            memPutAddress(scratch, atlasSrv);
            FFI.callV(fnPSSetSRV, ctx, 0, 1, scratch);
            memPutAddress(scratch, psSamp);
            FFI.callV(fnPSSetSamplers, ctx, 0, 1, scratch);

            if (coplanarInstBuf != NULL) {
                encoder.setVertexBuffer0Cached(coplanarInstBuf, TerrainPages.INSTANCE_BYTES);
            }

            long tSub = dev.dx11mod.DeepProfile.ENABLED ? device.gpuTimers.beginSub() : 0L;
            long copVs = singlePage ? sortedCoplanarSingleVs : sortedCoplanarVs;
            long ibVs = singlePage ? sortedSingleVs : sortedVs;
            long fogPs = useAniso
                    ? (tripwire ? tripwirePsAniso : translucentPsAniso)
                    : (tripwire ? tripwirePs : translucentPs);
            boolean canNoFog = singlePage && useAniso && !tripwire
                    && sortedCoplanarSingleNoFogVs != NULL && sortedSingleNoFogVs != NULL && translucentNoFogPsAniso != NULL;
            long boundPs = fogPs;
            int mode = -1;
            int draws = 0;
            for (int r = 0; r < runCount; r++) {
                int o = r << 2;
                int packed = runOps[o];
                int kind = packed & 0x7F;
                boolean runNoFog = canNoFog && (packed & 0x80) != 0;
                int pageGroup = packed >>> 8;
                if (!singlePage && pageGroup != curGroup) {
                    curGroup = pageGroup;
                    int b = pageGroup << 2;
                    long g0 = pageSrvs[b];
                    long g1 = b + 1 < pageCount ? pageSrvs[b + 1] : g0;
                    long g2 = b + 2 < pageCount ? pageSrvs[b + 2] : g0;
                    long g3 = b + 3 < pageCount ? pageSrvs[b + 3] : g0;
                    memPutAddress(scratch, g0);
                    FFI.callV(fnVSSetSRV, ctx, 0, 1, scratch);
                    memPutAddress(scratch, g1);
                    memPutAddress(scratch + 8, g2);
                    memPutAddress(scratch + 16, g3);
                    FFI.callV(fnVSSetSRV, ctx, 3, 3, scratch);
                }
                int modeKey = (kind << 1) | (runNoFog ? 1 : 0);
                if (modeKey != mode) {
                    mode = modeKey;
                    if (kind == 0) {
                        encoder.setInputLayoutCached(prepassInputLayout);
                        encoder.setIndexBufferCached(clusterIndices16, DXGI_FORMAT_R16_UINT);
                        encoder.setVsCached(runNoFog ? sortedCoplanarSingleNoFogVs : copVs);
                    } else {
                        encoder.setInputLayoutCached(NULL);
                        encoder.setIndexBufferCached(sortedIb, DXGI_FORMAT_R32_UINT);
                        encoder.setVsCached(runNoFog ? sortedSingleNoFogVs : ibVs);
                    }
                    long wantPs = runNoFog ? translucentNoFogPsAniso : fogPs;
                    if (wantPs != boundPs) {
                        boundPs = wantPs;
                        encoder.setPsCached(boundPs);
                    }
                }
                if (kind == 0) {
                    FFI.callV(fnDrawIndexedInstanced, ctx, runOps[o + 1], runOps[o + 2], 0, 0, runOps[o + 3]);
                    if (dev.dx11mod.DeepProfile.ENABLED) {
                        dev.dx11mod.DeepProfile.tdSortedQuads += ((long) (runOps[o + 1] / 6) * runOps[o + 2]);
                    }
                } else {
                    FFI.callV(fnDrawIndexed, ctx, runOps[o + 1], runOps[o + 2], 0);
                    if (dev.dx11mod.DeepProfile.ENABLED) {
                        long q = runOps[o + 1] / 6;
                        dev.dx11mod.DeepProfile.tdSortedQuads += q;
                        dev.dx11mod.DeepProfile.tdSortedIbQuads += q;
                    }
                }
                if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.passDraw();
                draws++;
            }
            if (tSub != 0L) device.gpuTimers.endSub("Sorted runs", tSub);
            if (dev.dx11mod.DeepProfile.ENABLED) {
                dev.dx11mod.DeepProfile.tdSortedRuns += runCount;
                dev.dx11mod.DeepProfile.tdSortedRunDraws += draws;
            }
            return draws;
        } finally {
            encoder.markVisResourceSlots(2, useAniso ? 1 : 3, singlePage ? 3 : 6, 1, 1, 1,
                    atlasSrv, -1L, useAniso ? anisoSampler : atlasSampler, -1L);
            dev.dx11mod.FrameStats.callsTerrain += FFI.callCount - c0;
        }
    }

    private void ensureCommonResources() {
        ensureVtable(device.context());
        if (visConstants != NULL) return;
        long dev = device.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer p = stack.callocPointer(1);

            readOnlyDepthGreater = createDepthStencilState(dev, stack, false, D3D11_COMPARISON_GREATER, p, "vis resolve");
            depthLessWrite = createDepthStencilState(dev, stack, true, D3D11_COMPARISON_LESS, p, "vis prepass less");

            ByteBuffer sampDesc = stack.calloc(4, 52);
            sampDesc.putInt(0, D3D11_FILTER_MIN_MAG_MIP_POINT)
                    .putInt(4, D3D11_TEXTURE_ADDRESS_CLAMP)
                    .putInt(8, D3D11_TEXTURE_ADDRESS_CLAMP)
                    .putInt(12, D3D11_TEXTURE_ADDRESS_CLAMP)
                    .putFloat(16, 0f)
                    .putInt(20, 1)
                    .putInt(24, 1)
                    .putFloat(44, 0f)
                    .putFloat(48, Float.MAX_VALUE);
            check(FFI.com(dev, ID3D11Device_CreateSamplerState, "ippp", memAddress(sampDesc), memAddress(p)), "CreateSamplerState(vis cutout point)");
            cutoutPointSampler = p.get(0);

            sampDesc.putInt(0, D3D11_FILTER_MIN_MAG_POINT_MIP_LINEAR);
            check(FFI.com(dev, ID3D11Device_CreateSamplerState, "ippp", memAddress(sampDesc), memAddress(p)), "CreateSamplerState(vis cutout mip)");
            cutoutMipSampler = p.get(0);

            sampDesc.putInt(0, terrainSolidFilter())
                    .putInt(4, D3D11_TEXTURE_ADDRESS_CLAMP)
                    .putInt(8, D3D11_TEXTURE_ADDRESS_CLAMP)
                    .putInt(12, D3D11_TEXTURE_ADDRESS_CLAMP)
                    .putFloat(16, 0f)
                    .putInt(20, 1)
                    .putInt(24, 1)
                    .putFloat(44, 0f)
                    .putFloat(48, Float.MAX_VALUE);
            check(FFI.com(dev, ID3D11Device_CreateSamplerState, "ippp", memAddress(sampDesc), memAddress(p)), "CreateSamplerState(vis fast resolve)");
            anisoSampler = p.get(0);

            ByteBuffer cbDesc = stack.calloc(4, 24);
            cbDesc.putInt(0, 224).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, D3D11_BIND_CONSTANT_BUFFER).putInt(12, D3D11_CPU_ACCESS_WRITE);
            check(FFI.com(dev, ID3D11Device_CreateBuffer, "ipppp", memAddress(cbDesc), NULL, memAddress(p)), "CreateBuffer(vis constants)");
            visConstants = p.get(0);

            long ib = nmemAlloc(CLUSTER_QUADS * 12L);
            try {
                for (int q = 0; q < CLUSTER_QUADS; q++) {
                    int v = q * 4;
                    long o = ib + (long) q * 12L;
                    memPutShort(o, (short) v);
                    memPutShort(o + 2L, (short) (v + 1));
                    memPutShort(o + 4L, (short) (v + 2));
                    memPutShort(o + 6L, (short) (v + 2));
                    memPutShort(o + 8L, (short) (v + 3));
                    memPutShort(o + 10L, (short) v);
                }
                ByteBuffer ibDesc = stack.calloc(4, 24);
                ibDesc.putInt(0, CLUSTER_QUADS * 12).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, D3D11_BIND_INDEX_BUFFER);
                ByteBuffer ibData = stack.calloc(8, 24);
                ibData.putLong(0, ib);
                check(FFI.com(dev, ID3D11Device_CreateBuffer, "ipppp", memAddress(ibDesc), memAddress(ibData), memAddress(p)), "CreateBuffer(vis cluster indices16)");
                clusterIndices16 = p.get(0);
            } finally {
                nmemFree(ib);
            }
        }
    }

    private void ensurePrepassInputLayout(long dev, MemoryStack stack, ByteBuffer vsCode, PointerBuffer p) {
        if (prepassInputLayout != NULL) return;
        ByteBuffer semantic = stack.UTF8("TEXCOORD");
        ByteBuffer elem = stack.calloc(8, 32);
        elem.putLong(0, memAddress(semantic));
        elem.putInt(8, 0);
        elem.putInt(12, DXGI_FORMAT_R32G32B32A32_UINT);
        elem.putInt(16, 0);
        elem.putInt(20, 0);
        elem.putInt(24, 1);
        elem.putInt(28, 1);
        check(FFI.com(dev, ID3D11Device_CreateInputLayout, "ippippp", memAddress(elem), 1,
                memAddress(vsCode), vsCode.remaining(), memAddress(p)), "CreateInputLayout(vis prepass)");
        prepassInputLayout = p.get(0);
    }

    private void ensurePrepassResolveShaders() {
        ensureCommonResources();
        if (prepassVs != NULL) return;
        long dev = device.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer vsCode = ShaderCompiler.compileHlsl("dx11mod_vis_prepass.vs.hlsl", VisShaders.PREPASS_VS, "main", "vs_5_0");
            ByteBuffer psCode = ShaderCompiler.compileHlsl("dx11mod_vis_prepass.ps.hlsl", VisShaders.PREPASS_PS, "main", "ps_5_0");
            ByteBuffer cutVsCode = ShaderCompiler.compileHlsl("dx11mod_vis_cutout_prepass.vs.hlsl", VisShaders.CUTOUT_PREPASS_VS, "main", "vs_5_0");
            ByteBuffer cutPsCode = ShaderCompiler.compileHlsl("dx11mod_vis_cutout_prepass.ps.hlsl", VisShaders.CUTOUT_PREPASS_PS, "main", "ps_5_0");
            ByteBuffer resVsCode = ShaderCompiler.compileHlsl("dx11mod_vis_resolve.vs.hlsl", VisShaders.RESOLVE_VS, "main", "vs_5_0");
            ByteBuffer resPsCode = ShaderCompiler.compileHlsl("dx11mod_vis_resolve.ps.hlsl", VisShaders.RESOLVE_PS, "main", "ps_5_0");
            ByteBuffer resSinglePsCode = ShaderCompiler.compileHlsl("dx11mod_vis_resolve_single.ps.hlsl", VisShaders.RESOLVE_PS_SINGLE, "main", "ps_5_0");
            ByteBuffer resAnisoPsCode = ShaderCompiler.compileHlsl("dx11mod_vis_resolve_aniso.ps.hlsl", VisShaders.RESOLVE_PS_ANISO, "main", "ps_5_0");
            ByteBuffer resSingleAnisoPsCode = ShaderCompiler.compileHlsl("dx11mod_vis_resolve_single_aniso.ps.hlsl", VisShaders.RESOLVE_PS_SINGLE_ANISO, "main", "ps_5_0");

            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsCode), vsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(vis prepass)");
            prepassVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(psCode), psCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(vis prepass)");
            prepassPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(cutVsCode), cutVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(vis cutout prepass)");
            cutoutPrepassVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(cutPsCode), cutPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(vis cutout prepass)");
            cutoutPrepassPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(resVsCode), resVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(vis resolve)");
            resolveVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(resPsCode), resPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(vis resolve)");
            resolvePs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(resSinglePsCode), resSinglePsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(vis resolve single)");
            resolvePsSingle = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(resAnisoPsCode), resAnisoPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(vis resolve aniso)");
            resolvePsAniso = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(resSingleAnisoPsCode), resSingleAnisoPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(vis resolve single aniso)");
            resolvePsSingleAniso = p.get(0);
            ensurePrepassInputLayout(dev, stack, vsCode, p);
        } catch (ShaderCompiler.CompileException e) {
            throw new IllegalStateException("Failed to compile visibility buffer shaders", e);
        }
    }

    private static long createDepthStencilState(long dev, MemoryStack stack, boolean write, int comparisonFunc,
                                                PointerBuffer p, String label) {
        ByteBuffer depthDesc = stack.calloc(4, 52);
        depthDesc.putInt(0, 1);
        depthDesc.putInt(4, write ? 1 : 0);
        depthDesc.putInt(8, comparisonFunc);
        depthDesc.put(16, (byte) 0xFF).put(17, (byte) 0xFF);
        for (int face = 20; face <= 36; face += 16) {
            depthDesc.putInt(face, D3D11_STENCIL_OP_KEEP).putInt(face + 4, D3D11_STENCIL_OP_KEEP)
                    .putInt(face + 8, D3D11_STENCIL_OP_KEEP).putInt(face + 12, D3D11_COMPARISON_ALWAYS);
        }
        check(FFI.com(dev, ID3D11Device_CreateDepthStencilState, "ippp", memAddress(depthDesc), memAddress(p)),
                "CreateDepthStencilState(" + label + ")");
        return p.get(0);
    }

    private void ensureFullDirectShaders() {
        ensureCommonResources();
        if (usePsLightmap()) {
            ensureFullDirectPslmShaders();
            return;
        }
        if (fullDirectVs != NULL) return;
        long dev = device.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer vsCode = ShaderCompiler.compileHlsl("dx11mod_full_direct.vs.hlsl", VisShaders.FULL_DIRECT_VS, "main", "vs_5_0");
            ByteBuffer vsFogNoFadeCode = ShaderCompiler.compileHlsl("dx11mod_full_direct_fognofade.vs.hlsl", VisShaders.FULL_DIRECT_FOG_NOFADE_VS, "main", "vs_5_0");
            ByteBuffer vsEnvFogCode = ShaderCompiler.compileHlsl("dx11mod_full_direct_envfog.vs.hlsl", VisShaders.FULL_DIRECT_ENVFOG_VS, "main", "vs_5_0");
            ByteBuffer vsNoFogCode = ShaderCompiler.compileHlsl("dx11mod_full_direct_nofog.vs.hlsl", VisShaders.FULL_DIRECT_NOFOG_VS, "main", "vs_5_0");
            ByteBuffer hizVsCode = ShaderCompiler.compileHlsl("dx11mod_full_direct_hiz.vs.hlsl", VisShaders.FULL_DIRECT_HIZ_VS, "main", "vs_5_0");
            ByteBuffer solidPsCode = ShaderCompiler.compileHlsl("dx11mod_solid_direct_fast.ps.hlsl", VisShaders.SOLID_DIRECT_FAST_PS, "main", "ps_5_0");
            ByteBuffer solidNoFogPsCode = ShaderCompiler.compileHlsl("dx11mod_solid_direct_nofog.ps.hlsl", VisShaders.SOLID_DIRECT_NOFOG_PS, "main", "ps_5_0");
            ByteBuffer cutoutPsCode = ShaderCompiler.compileHlsl("dx11mod_cutout_direct_fast.ps.hlsl", VisShaders.CUTOUT_DIRECT_FAST_PS, "main", "ps_5_0");
            ByteBuffer cutoutNoFogPsCode = ShaderCompiler.compileHlsl("dx11mod_cutout_direct_nofog.ps.hlsl", VisShaders.CUTOUT_DIRECT_NOFOG_PS, "main", "ps_5_0");
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsCode), vsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(full direct)");
            fullDirectVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsFogNoFadeCode), vsFogNoFadeCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(full direct fog nofade)");
            fullDirectFogNoFadeVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsEnvFogCode), vsEnvFogCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(full direct envfog)");
            fullDirectEnvFogVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsNoFogCode), vsNoFogCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(full direct nofog)");
            fullDirectNoFogVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(hizVsCode), hizVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(full direct hiz)");
            fullDirectHizVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(solidPsCode), solidPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(solid direct fast)");
            solidDirectFastPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(solidNoFogPsCode), solidNoFogPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(solid direct nofog)");
            solidDirectNoFogPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(cutoutPsCode), cutoutPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(cutout direct fast)");
            cutoutDirectFastPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(cutoutNoFogPsCode), cutoutNoFogPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(cutout direct nofog)");
            cutoutDirectNoFogPs = p.get(0);
            ByteBuffer tgVsCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy.vs.hlsl", VisShaders.TEX_GREEDY_VS, "main", "vs_5_0");
            ByteBuffer tgFogNoFadeVsCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_fognofade.vs.hlsl", VisShaders.TEX_GREEDY_FOG_NOFADE_VS, "main", "vs_5_0");
            ByteBuffer tgEnvFogVsCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_envfog.vs.hlsl", VisShaders.TEX_GREEDY_ENVFOG_VS, "main", "vs_5_0");
            ByteBuffer tgNoFogVsCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_nofog.vs.hlsl", VisShaders.TEX_GREEDY_NOFOG_VS, "main", "vs_5_0");
            ByteBuffer tgHizVsCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_hiz.vs.hlsl", VisShaders.TEX_GREEDY_HIZ_VS, "main", "vs_5_0");
            ByteBuffer tgSolidPsCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_solid.ps.hlsl", VisShaders.TEX_GREEDY_SOLID_PS, "main", "ps_5_0");
            ByteBuffer tgSolidNoFogPsCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_solid_nofog.ps.hlsl", VisShaders.TEX_GREEDY_SOLID_NOFOG_PS, "main", "ps_5_0");
            ByteBuffer tgCutoutPsCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_cutout.ps.hlsl", VisShaders.TEX_GREEDY_CUTOUT_PS, "main", "ps_5_0");
            ByteBuffer tgCutoutNoFogPsCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_cutout_nofog.ps.hlsl", VisShaders.TEX_GREEDY_CUTOUT_NOFOG_PS, "main", "ps_5_0");
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(tgVsCode), tgVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(tex greedy)");
            texGreedyVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(tgFogNoFadeVsCode), tgFogNoFadeVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(tex greedy fog nofade)");
            texGreedyFogNoFadeVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(tgEnvFogVsCode), tgEnvFogVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(tex greedy envfog)");
            texGreedyEnvFogVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(tgNoFogVsCode), tgNoFogVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(tex greedy nofog)");
            texGreedyNoFogVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(tgHizVsCode), tgHizVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(tex greedy hiz)");
            texGreedyHizVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(tgSolidPsCode), tgSolidPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(tex greedy solid)");
            texGreedySolidPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(tgSolidNoFogPsCode), tgSolidNoFogPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(tex greedy solid nofog)");
            texGreedySolidNoFogPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(tgCutoutPsCode), tgCutoutPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(tex greedy cutout)");
            texGreedyCutoutPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(tgCutoutNoFogPsCode), tgCutoutNoFogPsCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(tex greedy cutout nofog)");
            texGreedyCutoutNoFogPs = p.get(0);
            ensurePrepassInputLayout(dev, stack, vsCode, p);
        } catch (ShaderCompiler.CompileException e) {
            throw new IllegalStateException("Failed to compile full direct opaque shaders", e);
        }
    }

    private void ensureFullDirectPslmShaders() {
        if (fullDirectPslmVs != NULL) return;
        long dev = device.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer vsPslmCode = ShaderCompiler.compileHlsl("dx11mod_full_direct_pslm.vs.hlsl", VisShaders.FULL_DIRECT_PSLM_VS, "main", "vs_5_0");
            ByteBuffer vsFogNoFadePslmCode = ShaderCompiler.compileHlsl("dx11mod_full_direct_fognofade_pslm.vs.hlsl", VisShaders.FULL_DIRECT_FOG_NOFADE_PSLM_VS, "main", "vs_5_0");
            ByteBuffer vsEnvFogPslmCode = ShaderCompiler.compileHlsl("dx11mod_full_direct_envfog_pslm.vs.hlsl", VisShaders.FULL_DIRECT_ENVFOG_PSLM_VS, "main", "vs_5_0");
            ByteBuffer vsNoFogPslmCode = ShaderCompiler.compileHlsl("dx11mod_full_direct_nofog_pslm.vs.hlsl", VisShaders.FULL_DIRECT_NOFOG_PSLM_VS, "main", "vs_5_0");
            ByteBuffer hizVsPslmCode = ShaderCompiler.compileHlsl("dx11mod_full_direct_hiz_pslm.vs.hlsl", VisShaders.FULL_DIRECT_HIZ_PSLM_VS, "main", "vs_5_0");
            ByteBuffer solidPsPslmCode = ShaderCompiler.compileHlsl("dx11mod_solid_direct_fast_pslm.ps.hlsl", VisShaders.SOLID_DIRECT_FAST_PSLM_PS, "main", "ps_5_0");
            ByteBuffer solidNoFogPsPslmCode = ShaderCompiler.compileHlsl("dx11mod_solid_direct_nofog_pslm.ps.hlsl", VisShaders.SOLID_DIRECT_NOFOG_PSLM_PS, "main", "ps_5_0");
            ByteBuffer cutoutPsPslmCode = ShaderCompiler.compileHlsl("dx11mod_cutout_direct_fast_pslm.ps.hlsl", VisShaders.CUTOUT_DIRECT_FAST_PSLM_PS, "main", "ps_5_0");
            ByteBuffer cutoutNoFogPsPslmCode = ShaderCompiler.compileHlsl("dx11mod_cutout_direct_nofog_pslm.ps.hlsl", VisShaders.CUTOUT_DIRECT_NOFOG_PSLM_PS, "main", "ps_5_0");
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsPslmCode), vsPslmCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(full direct pslm)");
            fullDirectPslmVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsFogNoFadePslmCode), vsFogNoFadePslmCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(full direct fog nofade pslm)");
            fullDirectFogNoFadePslmVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsEnvFogPslmCode), vsEnvFogPslmCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(full direct envfog pslm)");
            fullDirectEnvFogPslmVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsNoFogPslmCode), vsNoFogPslmCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(full direct nofog pslm)");
            fullDirectNoFogPslmVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(hizVsPslmCode), hizVsPslmCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(full direct hiz pslm)");
            fullDirectHizPslmVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(solidPsPslmCode), solidPsPslmCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(solid direct fast pslm)");
            solidDirectFastPslmPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(solidNoFogPsPslmCode), solidNoFogPsPslmCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(solid direct nofog pslm)");
            solidDirectNoFogPslmPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(cutoutPsPslmCode), cutoutPsPslmCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(cutout direct fast pslm)");
            cutoutDirectFastPslmPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(cutoutNoFogPsPslmCode), cutoutNoFogPsPslmCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(cutout direct nofog pslm)");
            cutoutDirectNoFogPslmPs = p.get(0);
            ByteBuffer tgVsPslmCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_pslm.vs.hlsl", VisShaders.TEX_GREEDY_PSLM_VS, "main", "vs_5_0");
            ByteBuffer tgFogNoFadeVsPslmCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_fognofade_pslm.vs.hlsl", VisShaders.TEX_GREEDY_FOG_NOFADE_PSLM_VS, "main", "vs_5_0");
            ByteBuffer tgEnvFogVsPslmCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_envfog_pslm.vs.hlsl", VisShaders.TEX_GREEDY_ENVFOG_PSLM_VS, "main", "vs_5_0");
            ByteBuffer tgNoFogVsPslmCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_nofog_pslm.vs.hlsl", VisShaders.TEX_GREEDY_NOFOG_PSLM_VS, "main", "vs_5_0");
            ByteBuffer tgHizVsPslmCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_hiz_pslm.vs.hlsl", VisShaders.TEX_GREEDY_HIZ_PSLM_VS, "main", "vs_5_0");
            ByteBuffer tgSolidPsPslmCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_solid_pslm.ps.hlsl", VisShaders.TEX_GREEDY_SOLID_PSLM_PS, "main", "ps_5_0");
            ByteBuffer tgSolidNoFogPsPslmCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_solid_nofog_pslm.ps.hlsl", VisShaders.TEX_GREEDY_SOLID_NOFOG_PSLM_PS, "main", "ps_5_0");
            ByteBuffer tgCutoutPsPslmCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_cutout_pslm.ps.hlsl", VisShaders.TEX_GREEDY_CUTOUT_PSLM_PS, "main", "ps_5_0");
            ByteBuffer tgCutoutNoFogPsPslmCode = ShaderCompiler.compileHlsl("dx11mod_tex_greedy_cutout_nofog_pslm.ps.hlsl", VisShaders.TEX_GREEDY_CUTOUT_NOFOG_PSLM_PS, "main", "ps_5_0");
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(tgVsPslmCode), tgVsPslmCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(tex greedy pslm)");
            texGreedyPslmVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(tgFogNoFadeVsPslmCode), tgFogNoFadeVsPslmCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(tex greedy fog nofade pslm)");
            texGreedyFogNoFadePslmVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(tgEnvFogVsPslmCode), tgEnvFogVsPslmCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(tex greedy envfog pslm)");
            texGreedyEnvFogPslmVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(tgNoFogVsPslmCode), tgNoFogVsPslmCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(tex greedy nofog pslm)");
            texGreedyNoFogPslmVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(tgHizVsPslmCode), tgHizVsPslmCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(tex greedy hiz pslm)");
            texGreedyHizPslmVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(tgSolidPsPslmCode), tgSolidPsPslmCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(tex greedy solid pslm)");
            texGreedySolidPslmPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(tgSolidNoFogPsPslmCode), tgSolidNoFogPsPslmCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(tex greedy solid nofog pslm)");
            texGreedySolidNoFogPslmPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(tgCutoutPsPslmCode), tgCutoutPsPslmCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(tex greedy cutout pslm)");
            texGreedyCutoutPslmPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(tgCutoutNoFogPsPslmCode), tgCutoutNoFogPsPslmCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(tex greedy cutout nofog pslm)");
            texGreedyCutoutNoFogPslmPs = p.get(0);
            ensurePrepassInputLayout(dev, stack, vsPslmCode, p);
        } catch (ShaderCompiler.CompileException e) {
            throw new IllegalStateException("Failed to compile full direct pslm shaders", e);
        }
    }

    private void ensureSolidDirectShaders() {
        ensureCommonResources();
        if (solidDirectVs != NULL) return;
        long dev = device.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer vsCode = ShaderCompiler.compileHlsl("dx11mod_solid_direct.vs.hlsl", VisShaders.SOLID_DIRECT_VS, "main", "vs_5_0");
            ByteBuffer psCode = ShaderCompiler.compileHlsl("dx11mod_solid_direct.ps.hlsl", VisShaders.SOLID_DIRECT_PS, "main", "ps_5_0");
            ByteBuffer psClearCode = ShaderCompiler.compileHlsl("dx11mod_solid_direct_clearvis.ps.hlsl", VisShaders.SOLID_DIRECT_PS_CLEAR_VIS, "main", "ps_5_0");
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsCode), vsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(solid direct)");
            solidDirectVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(psCode), psCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(solid direct)");
            solidDirectPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(psClearCode), psClearCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(solid direct clearVis)");
            solidDirectPsClearVis = p.get(0);
            ensurePrepassInputLayout(dev, stack, vsCode, p);
        } catch (ShaderCompiler.CompileException e) {
            throw new IllegalStateException("Failed to compile reverse hybrid solid shaders", e);
        }
    }

    private void ensureCutoutDirectShaders() {
        ensureCommonResources();
        if (cutoutDirectVs != NULL) return;
        long dev = device.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer vsCode = ShaderCompiler.compileHlsl("dx11mod_cutout_direct.vs.hlsl", VisShaders.CUTOUT_DIRECT_VS, "main", "vs_5_0");
            ByteBuffer psCode = ShaderCompiler.compileHlsl("dx11mod_cutout_direct.ps.hlsl", VisShaders.CUTOUT_DIRECT_PS, "main", "ps_5_0");
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsCode), vsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(cutout direct)");
            cutoutDirectVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(psCode), psCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(cutout direct)");
            cutoutDirectPs = p.get(0);
            ensurePrepassInputLayout(dev, stack, vsCode, p);
        } catch (ShaderCompiler.CompileException e) {
            throw new IllegalStateException("Failed to compile hybrid cutout shaders", e);
        }
    }

    private void ensureSortedShaders() {
        ensureCommonResources();
        if (sortedVs != NULL) return;
        long dev = device.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer singleVsCode = ShaderCompiler.compileHlsl("dx11mod_sorted_single.vs.hlsl", VisShaders.SORTED_SINGLE_VS, "main", "vs_5_0");
            ByteBuffer singleNoFogVsCode = ShaderCompiler.compileHlsl("dx11mod_sorted_single_nofog.vs.hlsl", VisShaders.SORTED_SINGLE_NOFOG_VS, "main", "vs_5_0");
            ByteBuffer vsCode = ShaderCompiler.compileHlsl("dx11mod_sorted.vs.hlsl", VisShaders.SORTED_VS, "main", "vs_5_0");
            ByteBuffer copSingleVsCode = ShaderCompiler.compileHlsl("dx11mod_sorted_coplanar_single.vs.hlsl", VisShaders.SORTED_COPLANAR_SINGLE_VS, "main", "vs_5_0");
            ByteBuffer copSingleNoFogVsCode = ShaderCompiler.compileHlsl("dx11mod_sorted_coplanar_single_nofog.vs.hlsl", VisShaders.SORTED_COPLANAR_SINGLE_NOFOG_VS, "main", "vs_5_0");
            ByteBuffer copVsCode = ShaderCompiler.compileHlsl("dx11mod_sorted_coplanar.vs.hlsl", VisShaders.SORTED_COPLANAR_VS, "main", "vs_5_0");
            ByteBuffer psCode = ShaderCompiler.compileHlsl("dx11mod_translucent.ps.hlsl", VisShaders.TRANSLUCENT_PS, "main", "ps_5_0");
            ByteBuffer psAnisoCode = ShaderCompiler.compileHlsl("dx11mod_translucent_aniso.ps.hlsl", VisShaders.TRANSLUCENT_PS_ANISO, "main", "ps_5_0");
            ByteBuffer psNoFogAnisoCode = ShaderCompiler.compileHlsl("dx11mod_translucent_nofog_aniso.ps.hlsl", VisShaders.TRANSLUCENT_NOFOG_PS_ANISO, "main", "ps_5_0");
            ByteBuffer twCode = ShaderCompiler.compileHlsl("dx11mod_tripwire.ps.hlsl", VisShaders.TRIPWIRE_PS, "main", "ps_5_0");
            ByteBuffer twAnisoCode = ShaderCompiler.compileHlsl("dx11mod_tripwire_aniso.ps.hlsl", VisShaders.TRIPWIRE_PS_ANISO, "main", "ps_5_0");
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(singleVsCode), singleVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(sorted single)");
            sortedSingleVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(singleNoFogVsCode), singleNoFogVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(sorted single nofog)");
            sortedSingleNoFogVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(vsCode), vsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(sorted)");
            sortedVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(copSingleVsCode), copSingleVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(sorted coplanar single)");
            sortedCoplanarSingleVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(copSingleNoFogVsCode), copSingleNoFogVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(sorted coplanar single nofog)");
            sortedCoplanarSingleNoFogVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreateVertexShader, "ippppp", memAddress(copVsCode), copVsCode.remaining(), NULL, memAddress(p)), "CreateVertexShader(sorted coplanar)");
            sortedCoplanarVs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(psCode), psCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(translucent)");
            translucentPs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(psAnisoCode), psAnisoCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(translucent aniso)");
            translucentPsAniso = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(psNoFogAnisoCode), psNoFogAnisoCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(translucent nofog aniso)");
            translucentNoFogPsAniso = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(twCode), twCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(tripwire)");
            tripwirePs = p.get(0);
            check(FFI.com(dev, ID3D11Device_CreatePixelShader, "ippppp", memAddress(twAnisoCode), twAnisoCode.remaining(), NULL, memAddress(p)), "CreatePixelShader(tripwire aniso)");
            tripwirePsAniso = p.get(0);
            ensurePrepassInputLayout(dev, stack, copVsCode, p);
        } catch (ShaderCompiler.CompileException e) {
            throw new IllegalStateException("Failed to compile sorted terrain shaders", e);
        }
    }

    private void ensureTarget(int width, int height) {
        if (visTex != NULL && texWidth == width && texHeight == height) return;
        D3D11.release(visSrv);
        D3D11.release(visRtv);
        D3D11.release(visTex);
        visSrv = visRtv = visTex = NULL;

        long dev = device.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 44);
            desc.putInt(0, width).putInt(4, height).putInt(8, 1).putInt(12, 1)
                    .putInt(16, DXGI_FORMAT_R32_UINT).putInt(20, 1).putInt(24, 0)
                    .putInt(28, D3D11_USAGE_DEFAULT)
                    .putInt(32, D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(dev, ID3D11Device_CreateTexture2D, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateTexture2D(visTex)");
            visTex = p.get(0);

            ByteBuffer rtvDesc = stack.calloc(4, 20);
            rtvDesc.putInt(0, DXGI_FORMAT_R32_UINT).putInt(4, D3D11_RTV_DIMENSION_TEXTURE2D).putInt(8, 0);
            check(FFI.com(dev, ID3D11Device_CreateRenderTargetView, "ipppp", visTex, memAddress(rtvDesc), memAddress(p)), "CreateRenderTargetView(visTex)");
            visRtv = p.get(0);

            ByteBuffer srvDesc = stack.calloc(4, 32);
            srvDesc.putInt(0, DXGI_FORMAT_R32_UINT).putInt(4, D3D11_SRV_DIMENSION_TEXTURE2D).putInt(8, 0).putInt(12, 1);
            check(FFI.com(dev, ID3D11Device_CreateShaderResourceView, "ipppp", visTex, memAddress(srvDesc), memAddress(p)), "CreateShaderResourceView(visTex)");
            visSrv = p.get(0);
        }
        texWidth = width;
        texHeight = height;
    }

    private void fail(RuntimeException e) {
        failed = true;
        DX11Mod.LOGGER.warn("Visibility buffer disabled", e);
    }

    void close() {
        D3D11.release(visSrv);
        D3D11.release(visRtv);
        D3D11.release(visTex);
        D3D11.release(visConstants);
        D3D11.release(clusterIndices16);
        D3D11.release(depthLessWrite);
        D3D11.release(readOnlyDepthGreater);
        D3D11.release(anisoSampler);
        D3D11.release(cutoutMipSampler);
        D3D11.release(cutoutPointSampler);
        D3D11.release(prepassInputLayout);
        D3D11.release(tripwirePsAniso);
        D3D11.release(tripwirePs);
        D3D11.release(translucentNoFogPsAniso);
        D3D11.release(translucentPsAniso);
        D3D11.release(translucentPs);
        D3D11.release(sortedCoplanarVs);
        D3D11.release(sortedCoplanarSingleNoFogVs);
        D3D11.release(sortedCoplanarSingleVs);
        D3D11.release(sortedVs);
        D3D11.release(sortedSingleNoFogVs);
        D3D11.release(sortedSingleVs);
        D3D11.release(solidDirectPsClearVis);
        D3D11.release(solidDirectPs);
        D3D11.release(solidDirectVs);
        D3D11.release(texGreedyCutoutNoFogPslmPs);
        D3D11.release(texGreedyCutoutPslmPs);
        D3D11.release(texGreedySolidNoFogPslmPs);
        D3D11.release(texGreedySolidPslmPs);
        D3D11.release(texGreedyHizPslmVs);
        D3D11.release(texGreedyNoFogPslmVs);
        D3D11.release(texGreedyEnvFogPslmVs);
        D3D11.release(texGreedyFogNoFadePslmVs);
        D3D11.release(texGreedyPslmVs);
        D3D11.release(texGreedyCutoutNoFogPs);
        D3D11.release(texGreedyCutoutPs);
        D3D11.release(texGreedySolidNoFogPs);
        D3D11.release(texGreedySolidPs);
        D3D11.release(texGreedyHizVs);
        D3D11.release(texGreedyNoFogVs);
        D3D11.release(texGreedyEnvFogVs);
        D3D11.release(texGreedyFogNoFadeVs);
        D3D11.release(texGreedyVs);
        D3D11.release(cutoutDirectNoFogPslmPs);
        D3D11.release(cutoutDirectFastPslmPs);
        D3D11.release(solidDirectNoFogPslmPs);
        D3D11.release(solidDirectFastPslmPs);
        D3D11.release(fullDirectHizPslmVs);
        D3D11.release(fullDirectNoFogPslmVs);
        D3D11.release(fullDirectEnvFogPslmVs);
        D3D11.release(fullDirectFogNoFadePslmVs);
        D3D11.release(fullDirectPslmVs);
        D3D11.release(cutoutDirectNoFogPs);
        D3D11.release(cutoutDirectFastPs);
        D3D11.release(solidDirectNoFogPs);
        D3D11.release(solidDirectFastPs);
        D3D11.release(fullDirectHizVs);
        D3D11.release(fullDirectNoFogVs);
        D3D11.release(fullDirectEnvFogVs);
        D3D11.release(fullDirectFogNoFadeVs);
        D3D11.release(fullDirectVs);
        D3D11.release(cutoutDirectPs);
        D3D11.release(cutoutDirectVs);
        D3D11.release(resolvePsSingleAniso);
        D3D11.release(resolvePsAniso);
        D3D11.release(resolvePsSingle);
        D3D11.release(resolvePs);
        D3D11.release(resolveVs);
        D3D11.release(cutoutPrepassPs);
        D3D11.release(cutoutPrepassVs);
        D3D11.release(prepassPs);
        D3D11.release(prepassVs);
        visSrv = visRtv = visTex = visConstants = clusterIndices16 = depthLessWrite = readOnlyDepthGreater = cutoutPointSampler = cutoutMipSampler = anisoSampler = prepassInputLayout = NULL;
        texGreedyCutoutNoFogPslmPs = texGreedyCutoutPslmPs = texGreedySolidNoFogPslmPs = texGreedySolidPslmPs = texGreedyHizPslmVs = texGreedyNoFogPslmVs = texGreedyEnvFogPslmVs = texGreedyFogNoFadePslmVs = texGreedyPslmVs = texGreedyCutoutNoFogPs = texGreedyCutoutPs = texGreedySolidNoFogPs = texGreedySolidPs = texGreedyHizVs = texGreedyNoFogVs = texGreedyEnvFogVs = texGreedyFogNoFadeVs = texGreedyVs = NULL;
        tripwirePsAniso = tripwirePs = translucentNoFogPsAniso = translucentPsAniso = translucentPs = sortedCoplanarVs = sortedCoplanarSingleNoFogVs = sortedCoplanarSingleVs = sortedVs = sortedSingleNoFogVs = sortedSingleVs = solidDirectPsClearVis = solidDirectPs = solidDirectVs = cutoutDirectNoFogPslmPs = cutoutDirectFastPslmPs = solidDirectNoFogPslmPs = solidDirectFastPslmPs = fullDirectHizPslmVs = fullDirectNoFogPslmVs = fullDirectEnvFogPslmVs = fullDirectFogNoFadePslmVs = fullDirectPslmVs = cutoutDirectNoFogPs = cutoutDirectFastPs = solidDirectNoFogPs = solidDirectFastPs = fullDirectHizVs = fullDirectNoFogVs = fullDirectEnvFogVs = fullDirectFogNoFadeVs = fullDirectVs = cutoutDirectPs = cutoutDirectVs = resolvePsSingleAniso = resolvePsAniso = resolvePsSingle = resolvePs = resolveVs = cutoutPrepassPs = cutoutPrepassVs = prepassPs = prepassVs = NULL;
        nmemFree(scratch);
    }
}
