package dev.dx11mod.backend;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.d3d.D3D11Context;
import dev.dx11mod.d3d.FFI;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.Supplier;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

public final class D3D11Device implements GpuDevice {
    static final int MAX_TEXTURE_SIZE = 16384;
    private static final int UNIFORM_OFFSET_ALIGNMENT = 256;
    private static final int MAX_ANISOTROPY = 16;

    private final D3D11Context ctx;
    private final ShaderSource defaultShaderSource;
    private final ShaderCompiler compiler = new ShaderCompiler();
    D3D11CommandEncoder encoder;
    private final Map<RenderPipeline, D3D11Pipeline> pipelines = new IdentityHashMap<>();
    InternalShaders internal;
    private D3D11GpuBridge gpuBridge;
    long zeroVertexBuffer;

    public D3D11Device(D3D11Context ctx, ShaderSource shaderSource) {
        this.ctx = ctx;
        this.defaultShaderSource = shaderSource;
        try {
            this.encoder = new D3D11CommandEncoder(this);
            this.internal = new InternalShaders(this);
            this.gpuBridge = new D3D11GpuBridge(this);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer desc = stack.calloc(4, 24);
                desc.putInt(0, 16).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, D3D11_BIND_VERTEX_BUFFER);
                ByteBuffer zeros = stack.calloc(16, 16);
                ByteBuffer data = stack.calloc(8, 24);
                data.putLong(0, memAddress(zeros));
                PointerBuffer p = stack.callocPointer(1);
                check(FFI.com(device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), memAddress(data), memAddress(p)), "CreateBuffer(zero)");
                zeroVertexBuffer = p.get(0);
            }
            context1 = detectConstantBufferOffsets();
            DX11Mod.detail("Constant buffer offsets (D3D11.1): {}", context1 != NULL ? "enabled" : "not available");
            dev.dx11mod.api.Dx11ModApi.discoverEntrypoints();
            dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
            if (backend != null) {
                backend.onDeviceReady(gpuBridge);
            }
        } catch (Throwable t) {
            close();
            throw t;
        }
    }

    public D3D11GpuBridge gpuBridge() { return gpuBridge; }

    public void invalidateEncoderState() { encoder.invalidateState(); }

    public void invalidateEncoderVisState(boolean targetsPreserved) { encoder.invalidateVisTouchedState(targetsPreserved); }

    long context1;

    private long detectConstantBufferOffsets() {
        if ("false".equals(System.getProperty("dx11mod.cbOffsets"))) return NULL;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer options = stack.calloc(4, 56);
            long hr = FFI.com(device(), ID3D11Device_CheckFeatureSupport, "ipipi", D3D11_FEATURE_D3D11_OPTIONS, memAddress(options), 56);
            boolean partialUpdate = options.getInt(24) != 0;
            boolean offsetting = options.getInt(28) != 0;
            if ((int) hr < 0 || !partialUpdate || !offsetting) return NULL;
            PointerBuffer p = stack.callocPointer(1);
            if ((int) FFI.com(context(), IUnknown_QueryInterface, "ippp", IID_ID3D11DeviceContext1, memAddress(p)) < 0) return NULL;
            return p.get(0);
        }
    }

    public long device() { return ctx.device(); }
    public long context() { return ctx.context(); }
    public D3D11Context swapchain() { return ctx; }

    @Override
    public CommandEncoder createCommandEncoder() {
        return encoder;
    }

    @Override
    public GpuSampler createSampler(AddressMode addressU, AddressMode addressV, FilterMode minFilter, FilterMode magFilter, int maxAnisotropy, OptionalDouble maxLod) {
        if (maxAnisotropy < 1 || maxAnisotropy > MAX_ANISOTROPY) {
            throw new IllegalArgumentException("maxAnisotropy out of range; must be >= 1 and <= " + MAX_ANISOTROPY + ", but was " + maxAnisotropy);
        }
        return new D3D11Sampler(this, addressU, addressV, minFilter, magFilter, maxAnisotropy, maxLod);
    }

    @Override
    public GpuTexture createTexture(@Nullable Supplier<String> label, int usage, TextureFormat format, int width, int height, int layers, int mips) {
        return createTexture(label != null ? label.get() : null, usage, format, width, height, layers, mips);
    }

    @Override
    public GpuTexture createTexture(@Nullable String label, int usage, TextureFormat format, int width, int height, int layers, int mips) {
        if (mips < 1) throw new IllegalArgumentException("mipLevels must be at least 1");
        if (layers < 1) throw new IllegalArgumentException("depthOrLayers must be at least 1");
        boolean cubemap = (usage & GpuTexture.USAGE_CUBEMAP_COMPATIBLE) != 0;
        if (cubemap) {
            if (width != height) throw new IllegalArgumentException("Cubemap compatible textures must be square, but size is " + width + "x" + height);
            if (layers != 6) throw new UnsupportedOperationException("Array textures are not yet supported");
        } else if (layers > 1) {
            throw new UnsupportedOperationException("Array or 3D textures are not yet supported");
        }
        return new D3D11Texture(this, usage, label != null ? label : "unnamed", format, width, height, layers, mips);
    }

    @Override
    public GpuTextureView createTextureView(GpuTexture texture) {
        return createTextureView(texture, 0, texture.getMipLevels());
    }

    D3D11Texture resolveTexture(GpuTexture texture) {
        if (texture instanceof D3D11Texture t) return t;
        if (texture instanceof com.mojang.blaze3d.opengl.GlTexture glt) {
            return D3D11GlShim.resolveOrCreateForGlTexture(this, glt);
        }
        throw new IllegalArgumentException("Unsupported GpuTexture implementation: " + texture.getClass().getName());
    }

    @Override
    public GpuTextureView createTextureView(GpuTexture texture, int baseMip, int mipLevels) {
        if (texture.isClosed()) throw new IllegalArgumentException("Can't create texture view with closed texture");
        if (baseMip < 0 || baseMip + mipLevels > texture.getMipLevels()) {
            throw new IllegalArgumentException(mipLevels + " mip levels starting from " + baseMip
                    + " would be out of range for texture with only " + texture.getMipLevels() + " mip levels");
        }
        return new D3D11TextureView(this, resolveTexture(texture), baseMip, mipLevels);
    }

    @Override
    public GpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, long size) {
        if (size <= 0) throw new IllegalArgumentException("Buffer size must be greater than zero");
        return new D3D11Buffer(this, label != null ? label.get() : "unnamed", usage, size, null);
    }

    @Override
    public GpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, ByteBuffer data) {
        if (!data.hasRemaining()) throw new IllegalArgumentException("Buffer source must not be empty");
        return new D3D11Buffer(this, label != null ? label.get() : "unnamed", usage, data.remaining(), data);
    }

    @Override
    public String getImplementationInformation() {
        return "Direct3D 11 (" + ctx.describe() + ")";
    }

    @Override
    public List<String> getLastDebugMessages() {
        return Collections.emptyList();
    }

    @Override
    public boolean isDebuggingEnabled() {
        return false;
    }

    @Override
    public String getVendor() {
        return ctx.vendorName();
    }

    @Override
    public String getBackendName() {
        return "Direct3D 11";
    }

    @Override
    public String getVersion() {
        return "D3D11 feature level " + ctx.featureLevelString();
    }

    @Override
    public String getRenderer() {
        return ctx.adapterName();
    }

    @Override
    public int getMaxTextureSize() {
        return MAX_TEXTURE_SIZE;
    }

    @Override
    public int getUniformOffsetAlignment() {
        return UNIFORM_OFFSET_ALIGNMENT;
    }

    @Override
    public CompiledRenderPipeline precompilePipeline(RenderPipeline pipeline, @Nullable ShaderSource shaderSource) {
        D3D11Pipeline compiled = pipelines.get(pipeline);
        if (compiled != null) return compiled;
        compiled = compilePipeline(pipeline, shaderSource != null ? shaderSource : defaultShaderSource);
        pipelines.put(pipeline, compiled);
        return compiled;
    }

    D3D11Pipeline getOrCompilePipeline(RenderPipeline pipeline) {
        D3D11Pipeline compiled = pipelines.get(pipeline);
        if (compiled != null) return compiled;
        compiled = compilePipeline(pipeline, defaultShaderSource, false);
        pipelines.put(pipeline, compiled);
        return compiled;
    }

    private final Map<RenderPipeline, D3D11Pipeline> regionPipelines = new IdentityHashMap<>();

    D3D11Pipeline getOrCompileRegionPipeline(RenderPipeline pipeline) {
        D3D11Pipeline compiled = regionPipelines.get(pipeline);
        if (compiled != null) return compiled;
        compiled = compilePipeline(pipeline, defaultShaderSource, true);
        regionPipelines.put(pipeline, compiled);
        return compiled;
    }

    private final Map<RenderPipeline, D3D11Pipeline> pulledPipelines = new IdentityHashMap<>();

    D3D11Pipeline getOrCompilePulledPipeline(RenderPipeline pipeline) {
        D3D11Pipeline compiled = pulledPipelines.get(pipeline);
        if (compiled != null) return compiled;
        compiled = compilePipeline(pipeline, defaultShaderSource, false, true);
        pulledPipelines.put(pipeline, compiled);
        return compiled;
    }

    final RegionRenderer regionRenderer = new RegionRenderer(this);
    final TerrainPages terrainPages = new TerrainPages(this);
    final HiZCuller hiZ = new HiZCuller(this);
    final VisBuffer visBuffer = new VisBuffer(this);
    final UploadRing uploadRing = new UploadRing(this);
    final EntityInstancer entityInstancer = new EntityInstancer(this);
    final GpuTimers gpuTimers = new GpuTimers(this);
    private int gpuTimersDrain;

    private static final int INDEX_POOL_BUCKETS = 10, INDEX_POOL_DEPTH = 8;
    private final long[][] indexPool = new long[INDEX_POOL_BUCKETS][INDEX_POOL_DEPTH];
    private final int[] indexPoolCount = new int[INDEX_POOL_BUCKETS];

    long acquireIndexBuffer(int bucket) {
        int n = indexPoolCount[bucket];
        if (n == 0) return 0L;
        indexPoolCount[bucket] = --n;
        long h = indexPool[bucket][n];
        indexPool[bucket][n] = 0L;
        return h;
    }

    boolean releaseIndexBuffer(int bucket, long handle) {
        if (closed) return false;
        int n = indexPoolCount[bucket];
        if (n >= INDEX_POOL_DEPTH) return false;
        indexPool[bucket][n] = handle;
        indexPoolCount[bucket] = n + 1;
        return true;
    }

    public static void onFrameEnd() {
        D3D11Device device = active();
        if (device == null) return;
        if (GpuTimers.ENABLED) {
            device.gpuTimersDrain = Math.max(16, GpuTimers.SAMPLE_STRIDE + 8);
        } else if (device.gpuTimersDrain <= 0) {
            return;
        } else {
            device.gpuTimersDrain--;
        }
        try {
            device.gpuTimers.frameEnd();
        } catch (RuntimeException e) {
            System.setProperty("dx11mod.gpuTimers", "false");
            GpuTimers.reloadFlags();
            device.gpuTimersDrain = 0;
            DX11Mod.LOGGER.error("GPU timers failed; disabled", e);
        }
    }

    public static void onPostPresent() {
        D3D11Device device = active();
        if (device != null) device.encoder.onPostPresent();
    }

    public static boolean submitEntityModel(net.minecraft.client.model.geom.ModelPart root, net.minecraft.client.renderer.rendertype.RenderType type,
                                            com.mojang.blaze3d.vertex.PoseStack stack, com.mojang.blaze3d.vertex.VertexConsumer consumer, int light, int overlay, int color,
                                            net.minecraft.client.renderer.texture.@org.jspecify.annotations.Nullable TextureAtlasSprite sprite) {
        D3D11Device device = active();
        if (device == null) return false;
        if (!EntityInstancer.ENABLED) {
            device.entityInstancer.flush();
            return false;
        }
        if (ForeignModels.TEXTURE_FEATURES && ForeignModels.hasExtraPasses(consumer)) device.entityInstancer.keepVanilla(root);
        if (sprite == null) return device.entityInstancer.add(root, type, stack, light, overlay, color);
        return device.entityInstancer.add(root, type, stack, light, overlay, color,
                sprite.getU0(), sprite.getV0(), sprite.getU1() - sprite.getU0(), sprite.getV1() - sprite.getV0());
    }

    public static void beginEntityTranslucents(net.minecraft.client.renderer.MultiBufferSource.BufferSource source) {
        D3D11Device device = active();
        if (device != null) device.entityInstancer.beginTranslucents(source);
    }

    public static void endEntityTranslucents() {
        D3D11Device device = active();
        if (device != null) device.entityInstancer.endTranslucents();
    }

    public static void flushEntityModels() {
        D3D11Device device = active();
        if (device != null) device.entityInstancer.flush();
    }

    public static @org.jspecify.annotations.Nullable D3D11Device active() {
        return com.mojang.blaze3d.systems.RenderSystem.tryGetDevice() instanceof D3D11Device device ? device : null;
    }

    public static void reloadFlags() {
        TerrainPages.reloadFlags();
        RegionRenderer.reloadFlags();
        HiZCuller.reloadFlags();
        VisBuffer.reloadFlags();
        VoxelLod.reloadFlags();
        SoftwareOccluder.reloadFlags();
        UploadRing.reloadFlags();
        EntityInstancer.reloadFlags();
        GpuTimers.reloadFlags();
        D3D11Device device = active();
        if (device != null) device.hiZ.invalidate();
    }

    public static @Nullable Object visibleBlockEntitySections(
            it.unimi.dsi.fastutil.objects.ObjectArrayList<net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection> visible) {
        if (!TerrainPages.DIRECT) return null;
        D3D11Device device = active();
        return device != null ? device.terrainPages.visibleBlockEntitySections(visible) : null;
    }

    public static boolean gatherTerrain(java.util.List<net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection> visible,
                                        org.joml.Matrix4fc modelView, double camX, double camY, double camZ, int atlasWidth, int atlasHeight) {
        if (!TerrainPages.DIRECT) return false;
        D3D11Device device = active();
        if (device == null) return false;
        boolean timing = dev.dx11mod.FrameStats.isEnabled();
        long start = timing ? System.nanoTime() : 0L;
        boolean gathered = device.terrainPages.gather(visible, modelView, camX, camY, camZ, atlasWidth, atlasHeight);
        if (timing) dev.dx11mod.FrameStats.terrainGatherNanos += System.nanoTime() - start;
        return gathered;
    }

    public static boolean renderTerrainGroup(com.mojang.blaze3d.textures.GpuTextureView atlas,
                                             net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup group,
                                             com.mojang.blaze3d.textures.GpuSampler sampler) {
        if (!TerrainPages.DIRECT) return false;
        D3D11Device device = active();
        if (device == null || !device.terrainPages.frameReady()) return false;
        if (net.minecraft.SharedConstants.DEBUG_HOTKEYS && net.minecraft.client.Minecraft.getInstance().wireframe) return false;
        boolean timing = dev.dx11mod.FrameStats.isEnabled();
        long start = timing ? System.nanoTime() : 0L;
        device.terrainPages.renderGroup(atlas, group, sampler);
        if (timing) {
            long spent = System.nanoTime() - start;
            if (group == net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup.OPAQUE) {
                dev.dx11mod.FrameStats.terrainOpaqueNanos += spent;
            } else {
                dev.dx11mod.FrameStats.terrainOtherNanos += spent;
            }
        }
        return true;
    }

    public static final boolean SKY_AFTER_OPAQUE = !"false".equals(System.getProperty("dx11mod.skyAfterOpaque"));
    private static @Nullable Runnable deferredSkyTask;

    public static void setDeferredSkyTask(@Nullable Runnable task) {
        deferredSkyTask = task;
    }

    public static void onAfterOpaquePass() {
        D3D11Device device = active();
        if (device != null) {
            device.encoder.onOpaqueFinished();
        }
        Runnable task = deferredSkyTask;
        if (task != null) {
            deferredSkyTask = null;
            if (device != null) {
                device.encoder.setForceSkyAtFarPlane(true);
                try {
                    task.run();
                } finally {
                    device.encoder.setForceSkyAtFarPlane(false);
                }
            }
        }
    }

    public static void onLevelStart(org.joml.Matrix4fc modelView, org.joml.Matrix4fc projection, org.joml.Vector4fc fogColor) {
        deferredSkyTask = null;
        D3D11Device activeDev = active();
        if (activeDev != null) {
            activeDev.encoder.onLevelStart();
        }
        dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
        if (backend == null || !backend.wantsFrameHooks()) return;
        if (activeDev != null) {
            backend.onLevelStart(activeDev.gpuBridge, modelView, projection, fogColor);
        }
    }

    public static java.util.List<String> shaderPackProfiles() {
        dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
        return backend != null ? backend.availableProfiles() : java.util.List.of();
    }

    public static String shaderPackStatus() {
        dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
        return backend != null ? backend.statusTranslationKey() : "dx11mod.status.off";
    }

    public static String activeGpuVendor() {
        D3D11Device device = active();
        return device != null ? device.getVendor() : "";
    }

    public static String activeGpuRenderer() {
        D3D11Device device = active();
        return device != null ? device.getRenderer() : "";
    }

    public static long activeGpuVramMb() {
        D3D11Device device = active();
        return device != null ? device.ctx.dedicatedVideoMemory() / (1024L * 1024L) : 0L;
    }

    public static String activeFeatureLevel() {
        D3D11Device device = active();
        return device != null ? device.ctx.featureLevelString().replace('_', '.') : "";
    }

    public static String activeSwapModeKey() {
        D3D11Device device = active();
        if (device == null) return "";
        return device.ctx.isFlipModel()
                ? (device.ctx.hasTearing() ? "directium.swap.flip_tearing" : "directium.swap.flip")
                : "directium.swap.blit";
    }

    public static void reloadShaderPack() {
        dev.dx11mod.api.Dx11ModApi.reloadShaders();
    }

    public static final boolean EARLY_FLUSH = Boolean.getBoolean("dx11mod.earlyFlush");

    public static void onLevelEnd() {
        onAfterOpaquePass();
        D3D11Device activeDev = active();
        if (activeDev != null) {
            activeDev.encoder.onLevelEnd();
        }
        onHandRendered();
        if (EARLY_FLUSH && activeDev != null) {
            activeDev.uploadRing.flush();
            activeDev.swapchain().flush();
        }
    }

    public static void onHandRendered() {
        dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
        if (backend == null || !backend.wantsFrameHooks()) return;
        D3D11Device device = active();
        if (device != null) backend.onHandRendered(device.gpuBridge);
    }

    public static void setPackRenderStage(int stage) {
        dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
        if (backend != null) backend.onRenderStage(stage);
    }

    public static boolean hasActivePack() {
        dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
        return backend != null && backend.isEnabled();
    }

    public static boolean directTerrainActive() {
        return TerrainPages.ENABLED && TerrainPages.DIRECT && !hasActivePack() && active() != null;
    }

    public static boolean isPackFrameActive() {
        dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
        return backend != null && backend.isFrameActive();
    }

    public static void onLevelRendered() {
        dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
        if (backend == null || !backend.wantsFrameHooks()) return;
        D3D11Device device = active();
        if (device != null) {
            backend.onLevelRendered(device.gpuBridge);
        }
    }

    private D3D11Pipeline compilePipeline(RenderPipeline pipeline, ShaderSource source) {
        return compilePipeline(pipeline, source, false);
    }

    private D3D11Pipeline compilePipeline(RenderPipeline pipeline, ShaderSource source, boolean region) {
        return compilePipeline(pipeline, source, region, false);
    }

    private final Map<RenderPipeline, D3D11Pipeline> entityPipelines = new IdentityHashMap<>();

    D3D11Pipeline getOrCompileEntityPipeline(RenderPipeline pipeline) {
        D3D11Pipeline compiled = entityPipelines.get(pipeline);
        if (compiled != null) return compiled;
        compiled = compilePipeline(pipeline, defaultShaderSource, false, false, true);
        entityPipelines.put(pipeline, compiled);
        return compiled;
    }

    private D3D11Pipeline compilePipeline(RenderPipeline pipeline, ShaderSource source, boolean region, boolean pulled) {
        return compilePipeline(pipeline, source, region, pulled, false);
    }

    private final Map<String, String> startupSources = new java.util.HashMap<>();

    private @Nullable String shaderText(ShaderSource source, net.minecraft.resources.Identifier id, ShaderType type) {
        String text = source.get(id, type);
        if (text == null) return startupSources.get(type + ":" + id);
        if (source != defaultShaderSource) startupSources.put(type + ":" + id, text);
        return text;
    }

    private D3D11Pipeline compilePipeline(RenderPipeline pipeline, ShaderSource source, boolean region, boolean pulled, boolean entity) {
        String vertex = shaderText(source, pipeline.getVertexShader(), ShaderType.VERTEX);
        String fragment = shaderText(source, pipeline.getFragmentShader(), ShaderType.FRAGMENT);
        if (vertex == null || fragment == null) {
            DX11Mod.LOGGER.error("Couldn't find shader source for pipeline {} ({} / {})", pipeline.getLocation(), pipeline.getVertexShader(), pipeline.getFragmentShader());
            return new D3D11Pipeline(pipeline);
        }
        vertex = GlslPreprocessor.injectDefines(vertex, pipeline.getShaderDefines());
        fragment = GlslPreprocessor.injectDefines(fragment, pipeline.getShaderDefines());
        try {
            ShaderCompiler.Program program = compiler.compile(pipeline.getLocation().toString(), vertex, fragment, pipeline.getVertexFormat(), region, pulled, entity);
            return new D3D11Pipeline(this, pipeline, program);
        } catch (ShaderCompiler.CompileException | D3DException e) {
            DX11Mod.LOGGER.error("Couldn't compile pipeline {}: {}", pipeline.getLocation(), e.getMessage());
            return new D3D11Pipeline(pipeline);
        }
    }

    @Override
    public void clearPipelineCache() {
        pipelines.values().forEach(D3D11Pipeline::close);
        pipelines.clear();
        regionPipelines.values().forEach(D3D11Pipeline::close);
        regionPipelines.clear();
        pulledPipelines.values().forEach(D3D11Pipeline::close);
        pulledPipelines.clear();
        entityPipelines.values().forEach(D3D11Pipeline::close);
        entityPipelines.clear();
        VisBuffer.onShadersReloaded();
        entityInstancer.close();
        if (encoder != null) encoder.invalidateState();
    }

    public static void invalidateHiZ() {
        D3D11Device device = active();
        if (device != null) device.hiZ.invalidate();
    }

    public static boolean tryFuseVignette(float brightness, com.mojang.blaze3d.textures.GpuTextureView vigView,
                                          float u0, float v0, float u1, float v1) {
        D3D11Device device = active();
        return device != null && device.encoder.tryFuseVignette(brightness, vigView, u0, v0, u1, v1);
    }

    public static void onLevelChanged() {
        D3D11Device device = active();
        if (device != null) {
            device.encoder.clearPendingVignette();
            device.terrainPages.onLevelChanged();
        }
    }

    @Override
    public List<String> getEnabledExtensions() {
        return List.of();
    }

    @Override
    public int getMaxSupportedAnisotropy() {
        return MAX_ANISOTROPY;
    }

    private boolean closed;

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        clearPipelineCache();
        regionRenderer.close();
        terrainPages.close();
        hiZ.close();
        visBuffer.close();
        uploadRing.close();
        entityInstancer.close();
        gpuTimers.close();
        if (encoder != null) encoder.close();
        dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
        if (backend != null) backend.close();
        for (int b = 0; b < INDEX_POOL_BUCKETS; b++) {
            for (int i = 0; i < indexPoolCount[b]; i++) {
                release(indexPool[b][i]);
                indexPool[b][i] = 0L;
            }
            indexPoolCount[b] = 0;
        }
        if (internal != null) internal.close();
        D3D11GlShim.reset();
        D3D11Buffer.releaseScratch();
        BlockTextureArray.close();
        dev.dx11mod.ParticleQuads.releaseBuffer();
        TerrainMesh.releaseScratch();
        release(zeroVertexBuffer);
        zeroVertexBuffer = NULL;
        release(context1);
        context1 = NULL;
        compiler.close();
    }

    void readbackBuffer(long buffer, long offset, int length, long dst) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 24);
            desc.putInt(0, length).putInt(4, D3D11_USAGE_STAGING).putInt(8, 0).putInt(12, D3D11_CPU_ACCESS_READ);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(p)), "CreateBuffer(staging)");
            long staging = p.get(0);
            try {
                ByteBuffer box = stack.calloc(4, 24);
                box.putInt(0, (int) offset).putInt(4, 0).putInt(8, 0).putInt(12, (int) offset + length).putInt(16, 1).putInt(20, 1);
                FFI.com(context(), ID3D11DeviceContext_CopySubresourceRegion, "vppiiiipip",
                        staging, 0, 0, 0, 0, buffer, 0, memAddress(box));
                ByteBuffer mapped = stack.calloc(8, 16);
                check(FFI.com(context(), ID3D11DeviceContext_Map, "ippiiip", staging, 0, D3D11_MAP_READ, 0, memAddress(mapped)), "Map(staging)");
                memCopy(mapped.getLong(0), dst, length);
                FFI.com(context(), ID3D11DeviceContext_Unmap, "vppi", staging, 0);
            } finally {
                release(staging);
            }
        }
    }
}
