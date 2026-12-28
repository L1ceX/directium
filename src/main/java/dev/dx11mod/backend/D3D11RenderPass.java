package dev.dx11mod.backend;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.jspecify.annotations.Nullable;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

public final class D3D11RenderPass implements RenderPass {
    private final D3D11CommandEncoder encoder;
    int targetWidth;
    int targetHeight;
    boolean hasDepth;
    @Nullable D3D11Pipeline pipeline;
    @Nullable D3D11Buffer vertexBuffer;
    @Nullable D3D11Buffer indexBuffer;
    VertexFormat.IndexType indexType = VertexFormat.IndexType.INT;
    final ScissorState scissor = new ScissorState();
    final FlatUniformMap flatUniforms = new FlatUniformMap();
    final FlatTextureMap flatTextures = new FlatTextureMap();
    final HashMap<String, GpuBufferSlice> uniforms = flatUniforms;
    final HashMap<String, TextureBinding> textures = flatTextures;
    private boolean closed;
    long colorRtv, colorRes, dsv, dsvRes;
    @Nullable D3D11Texture colorTexture;
    @Nullable D3D11TextureView colorView;
    @Nullable D3D11Texture depthTexture;
    boolean worldPass;
    boolean directBackBuffer;
    dev.dx11mod.api.@Nullable Dx11PipelineBinder packTargets;
    boolean targetsBound;
    int textureBindSeq;
    @Nullable Supplier<String> passLabel;

    static final class TextureBinding {
        D3D11TextureView view;
        D3D11Sampler sampler;

        D3D11TextureView view() { return view; }
        D3D11Sampler sampler() { return sampler; }
    }

    private static final int KNOWN_UNIFORMS = 10;
    private static final ConcurrentHashMap<String, Integer> EXTRA_UNIFORM_IDS = new ConcurrentHashMap<>();
    private static volatile String[] uniformIdToName = {
            "Projection", "DynamicTransforms", "Fog", "Globals", "Lighting",
            "ChunkSection", "CloudInfo", "CloudFaces", "BlurConfig", ShaderCompiler.REGION_FRAME_BLOCK
    };
    private static int nextUniformId = KNOWN_UNIFORMS;

    static int uniformId(String name) {
        return switch (name) {
            case "Projection" -> 0;
            case "DynamicTransforms" -> 1;
            case "Fog" -> 2;
            case "Globals" -> 3;
            case "Lighting" -> 4;
            case "ChunkSection" -> 5;
            case "CloudInfo" -> 6;
            case "CloudFaces" -> 7;
            case "BlurConfig" -> 8;
            case ShaderCompiler.REGION_FRAME_BLOCK -> 9;
            default -> extraUniformId(name);
        };
    }

    private static int extraUniformId(String name) {
        Integer existing = EXTRA_UNIFORM_IDS.get(name);
        if (existing != null) return existing;
        synchronized (EXTRA_UNIFORM_IDS) {
            existing = EXTRA_UNIFORM_IDS.get(name);
            if (existing != null) return existing;
            int id = nextUniformId++;
            String[] names = uniformIdToName;
            if (id >= names.length) {
                names = Arrays.copyOf(names, Math.max(id + 1, names.length * 2));
            }
            names[id] = name;
            uniformIdToName = names;
            EXTRA_UNIFORM_IDS.put(name, id);
            return id;
        }
    }

    static String uniformName(int id) {
        String[] names = uniformIdToName;
        return id >= 0 && id < names.length ? names[id] : "";
    }

    private static final int KNOWN_TEXTURES = 8;
    private static final ConcurrentHashMap<String, Integer> EXTRA_TEXTURE_IDS = new ConcurrentHashMap<>();
    private static volatile String[] textureIdToName = {
            "Sampler0", "Sampler1", "Sampler2", "Sampler3", "Sampler4",
            "InSampler", "DiffuseSampler", "MainSampler"
    };
    private static int nextTextureId = KNOWN_TEXTURES;

    static int textureId(String name) {
        return switch (name) {
            case "Sampler0" -> 0;
            case "Sampler1" -> 1;
            case "Sampler2" -> 2;
            case "Sampler3" -> 3;
            case "Sampler4" -> 4;
            case "InSampler" -> 5;
            case "DiffuseSampler" -> 6;
            case "MainSampler" -> 7;
            default -> extraTextureId(name);
        };
    }

    private static int extraTextureId(String name) {
        Integer existing = EXTRA_TEXTURE_IDS.get(name);
        if (existing != null) return existing;
        synchronized (EXTRA_TEXTURE_IDS) {
            existing = EXTRA_TEXTURE_IDS.get(name);
            if (existing != null) return existing;
            int id = nextTextureId++;
            String[] names = textureIdToName;
            if (id >= names.length) {
                names = Arrays.copyOf(names, Math.max(id + 1, names.length * 2));
            }
            names[id] = name;
            textureIdToName = names;
            EXTRA_TEXTURE_IDS.put(name, id);
            return id;
        }
    }

    static String textureName(int id) {
        String[] names = textureIdToName;
        return id >= 0 && id < names.length ? names[id] : "";
    }

    static final class FlatUniformMap extends HashMap<String, GpuBufferSlice> {
        private static final int INIT_CAP = 32;
        private GpuBufferSlice[] slots = new GpuBufferSlice[INIT_CAP];
        private int[] activeIds = new int[INIT_CAP];
        private int count;

        FlatUniformMap() {
            super(0);
        }

        @Nullable GpuBufferSlice getById(int id) {
            return (id >= 0 && id < slots.length) ? slots[id] : null;
        }

        @Override public int size() { return count; }
        @Override public boolean isEmpty() { return count == 0; }

        @Override
        public @Nullable GpuBufferSlice get(Object key) {
            if (!(key instanceof String s)) return null;
            int id = uniformId(s);
            return id < slots.length ? slots[id] : null;
        }

        @Override
        public boolean containsKey(Object key) {
            return get(key) != null;
        }

        @Override
        public @Nullable GpuBufferSlice put(String key, GpuBufferSlice value) {
            if (value == null) return remove(key);
            int id = uniformId(key);
            if (id >= slots.length) {
                int next = Math.max(id + 1, slots.length * 2);
                slots = Arrays.copyOf(slots, next);
            }
            GpuBufferSlice prev = slots[id];
            slots[id] = value;
            if (prev == null) {
                if (count == activeIds.length) {
                    activeIds = Arrays.copyOf(activeIds, activeIds.length * 2);
                }
                activeIds[count++] = id;
            }
            return prev;
        }

        @Override
        public @Nullable GpuBufferSlice remove(Object key) {
            if (!(key instanceof String s)) return null;
            int id = uniformId(s);
            if (id >= slots.length) return null;
            GpuBufferSlice prev = slots[id];
            if (prev == null) return null;
            slots[id] = null;
            for (int i = 0; i < count; i++) {
                if (activeIds[i] == id) {
                    activeIds[i] = activeIds[--count];
                    break;
                }
            }
            return prev;
        }

        @Override
        public void clear() {
            for (int i = 0; i < count; i++) {
                slots[activeIds[i]] = null;
            }
            count = 0;
        }

        @Override
        public java.util.Set<Map.Entry<String, GpuBufferSlice>> entrySet() {
            return new AbstractSet<>() {
                @Override public int size() { return count; }
                @Override public Iterator<Map.Entry<String, GpuBufferSlice>> iterator() {
                    return new Iterator<>() {
                        int i;
                        @Override public boolean hasNext() { return i < count; }
                        @Override public Map.Entry<String, GpuBufferSlice> next() {
                            if (i >= count) throw new NoSuchElementException();
                            int id = activeIds[i++];
                            return new AbstractMap.SimpleImmutableEntry<>(uniformName(id), slots[id]);
                        }
                    };
                }
            };
        }
    }

    static final class FlatTextureMap extends HashMap<String, TextureBinding> {
        private static final int INIT_CAP = 32;
        private TextureBinding[] slots = initPool(INIT_CAP);
        private boolean[] present = new boolean[INIT_CAP];
        private int[] activeIds = new int[INIT_CAP];
        private int count;

        FlatTextureMap() {
            super(0);
        }

        private static TextureBinding[] initPool(int n) {
            TextureBinding[] arr = new TextureBinding[n];
            for (int i = 0; i < n; i++) arr[i] = new TextureBinding();
            return arr;
        }

        @Nullable TextureBinding getById(int id) {
            return (id >= 0 && id < present.length && present[id]) ? slots[id] : null;
        }

        @Override public int size() { return count; }
        @Override public boolean isEmpty() { return count == 0; }

        @Override
        public @Nullable TextureBinding get(Object key) {
            if (!(key instanceof String s)) return null;
            int id = textureId(s);
            return (id < present.length && present[id]) ? slots[id] : null;
        }

        @Override
        public boolean containsKey(Object key) {
            return get(key) != null;
        }

        void putBinding(String key, D3D11TextureView view, D3D11Sampler sampler) {
            int id = textureId(key);
            if (id >= slots.length) {
                int oldLen = slots.length;
                int next = Math.max(id + 1, oldLen * 2);
                slots = Arrays.copyOf(slots, next);
                for (int i = oldLen; i < next; i++) slots[i] = new TextureBinding();
                present = Arrays.copyOf(present, next);
            }
            TextureBinding b = slots[id];
            b.view = view;
            b.sampler = sampler;
            if (!present[id]) {
                present[id] = true;
                if (count == activeIds.length) {
                    activeIds = Arrays.copyOf(activeIds, activeIds.length * 2);
                }
                activeIds[count++] = id;
            }
        }

        @Override
        public @Nullable TextureBinding put(String key, TextureBinding value) {
            putBinding(key, value.view, value.sampler);
            return null;
        }

        @Override
        public @Nullable TextureBinding remove(Object key) {
            if (!(key instanceof String s)) return null;
            int id = textureId(s);
            if (id >= present.length || !present[id]) return null;
            present[id] = false;
            slots[id].view = null;
            slots[id].sampler = null;
            for (int i = 0; i < count; i++) {
                if (activeIds[i] == id) {
                    activeIds[i] = activeIds[--count];
                    break;
                }
            }
            return null;
        }

        @Override
        public void clear() {
            for (int i = 0; i < count; i++) {
                int id = activeIds[i];
                present[id] = false;
                slots[id].view = null;
                slots[id].sampler = null;
            }
            count = 0;
        }

        @Override
        public java.util.Set<Map.Entry<String, TextureBinding>> entrySet() {
            return new AbstractSet<>() {
                @Override public int size() { return count; }
                @Override public Iterator<Map.Entry<String, TextureBinding>> iterator() {
                    return new Iterator<>() {
                        int i;
                        @Override public boolean hasNext() { return i < count; }
                        @Override public Map.Entry<String, TextureBinding> next() {
                            if (i >= count) throw new NoSuchElementException();
                            int id = activeIds[i++];
                            return new AbstractMap.SimpleImmutableEntry<>(textureName(id), slots[id]);
                        }
                    };
                }
            };
        }
    }

    D3D11RenderPass(D3D11CommandEncoder encoder) {
        this.encoder = encoder;
    }

    void reset(int targetWidth, int targetHeight, long colorRtv, long colorRes, long dsv, long dsvRes,
               @Nullable D3D11Texture colorTexture, @Nullable D3D11TextureView colorView,
               @Nullable D3D11Texture depthTexture, boolean worldPass, boolean directBackBuffer, @Nullable Supplier<String> passLabel) {
        this.targetWidth = targetWidth;
        this.targetHeight = targetHeight;
        this.hasDepth = dsv != 0L;
        this.colorRtv = colorRtv;
        this.colorRes = colorRes;
        this.dsv = dsv;
        this.dsvRes = dsvRes;
        this.colorTexture = colorTexture;
        this.colorView = colorView;
        this.depthTexture = depthTexture;
        this.worldPass = worldPass;
        this.directBackBuffer = directBackBuffer;
        this.targetsBound = false;
        this.textureBindSeq++;
        this.passLabel = passLabel;
        this.pipeline = null;
        this.vertexBuffer = null;
        this.indexBuffer = null;
        this.indexType = VertexFormat.IndexType.INT;
        this.scissor.disable();
        this.uniforms.clear();
        this.textures.clear();
        this.packTargets = null;
        this.multiDrawUniforms = null;
        this.multiDrawPrepared = false;
        this.multiDrawIndexBuffer = null;
        this.multiDrawIndexType = VertexFormat.IndexType.SHORT;
        this.closed = false;
    }

    @Override
    public void pushDebugGroup(Supplier<String> label) {
    }

    @Override
    public void popDebugGroup() {
    }

    @Override
    public void setPipeline(RenderPipeline renderPipeline) {
        pipeline = encoder.device().getOrCompilePipeline(renderPipeline);
        if (worldPass) {
            dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
            if (backend != null) {
                if (backend.isVanillaPipelineSuppressed(renderPipeline)) {
                    pipeline = new D3D11Pipeline(renderPipeline);
                    return;
                }
                dev.dx11mod.api.Dx11PipelineHandle redirected = backend.resolveGeometryPipeline(renderPipeline);
                if (redirected instanceof D3D11Pipeline p) pipeline = p;
            }
        }
    }

    @Override
    public void bindTexture(String name, @Nullable GpuTextureView view, @Nullable GpuSampler sampler) {
        textureBindSeq++;
        if (view == null || sampler == null) {
            flatTextures.remove(name);
        } else {
            flatTextures.putBinding(name, (D3D11TextureView) view, (D3D11Sampler) sampler);
        }
    }

    @Override
    public void setUniform(String name, GpuBuffer buffer) {
        uniforms.put(name, buffer.slice());
    }

    @Override
    public void setUniform(String name, GpuBufferSlice slice) {
        uniforms.put(name, slice);
    }

    @Override
    public void enableScissor(int x, int y, int width, int height) {
        scissor.enable(x, y, width, height);
    }

    @Override
    public void disableScissor() {
        scissor.disable();
    }

    @Override
    public void setVertexBuffer(int slot, GpuBuffer buffer) {
        if (slot != 0) throw new IllegalArgumentException("Vertex buffer slot is out of range: " + slot);
        vertexBuffer = (D3D11Buffer) buffer;
    }

    @Override
    public void setIndexBuffer(@Nullable GpuBuffer buffer, VertexFormat.IndexType type) {
        indexBuffer = (D3D11Buffer) buffer;
        indexType = type;
    }

    @Override
    public void drawIndexed(int baseVertex, int firstIndex, int indexCount, int instanceCount) {
        if (!closed) encoder.drawIndexed(this, baseVertex, firstIndex, indexCount, instanceCount);
    }

    @Override
    public <T> void drawMultipleIndexed(Collection<Draw<T>> draws, @Nullable GpuBuffer defaultIndexBuffer,
                                        VertexFormat.@Nullable IndexType defaultIndexType, Collection<String> dynamicUniforms, T userData) {
        if (closed) return;
        VertexFormat.IndexType fallbackType = defaultIndexType != null ? defaultIndexType : VertexFormat.IndexType.SHORT;
        multiDrawIndexBuffer = defaultIndexBuffer;
        multiDrawIndexType = fallbackType;
        if (encoder.device().terrainPages.tryDraw(this, draws, userData)) return;
        if (encoder.device().regionRenderer.tryDraw(this, draws, userData)) return;
        multiDrawUniforms = dynamicUniforms;
        multiDrawPrepared = false;
        for (Draw<T> draw : draws) {
            setIndexBuffer(draw.indexBuffer() != null ? draw.indexBuffer() : defaultIndexBuffer,
                    draw.indexType() != null ? draw.indexType() : fallbackType);
            setVertexBuffer(draw.slot(), draw.vertexBuffer());
            BiConsumer<T, UniformUploader> uploader = draw.uniformUploaderConsumer();
            int glTexGenBefore = D3D11GlShim.textureBindGeneration();
            if (uploader != null) uploader.accept(userData, uniforms::put);
            if (D3D11GlShim.textureBindGeneration() != glTexGenBefore) {
                D3D11Texture glTex = D3D11GlShim.getBoundTexture2D(0);
                if (glTex != null && !glTex.isClosed()) {
                    TextureBinding existing = flatTextures.get("Sampler0");
                    D3D11Sampler sampler = (existing != null && existing.sampler != null)
                            ? existing.sampler
                            : D3D11GlShim.defaultSampler(encoder.device());
                    if (sampler != null) {
                        textureBindSeq++;
                        flatTextures.putBinding("Sampler0", glTex.getOrCreateDefaultView(), sampler);
                        multiDrawPrepared = false;
                    }
                }
            }
            GpuBufferSlice section = uniforms.get("ChunkSection");
            D3D11Buffer vertices = (D3D11Buffer) draw.vertexBuffer();
            int[] groups = vertices.faceGroups;
            if (TerrainMesh.FACE_CULLING && groups != null && section != null && draw.indexBuffer() == null
                    && draw.firstIndex() == 0 && draw.indexCount() == groups[TerrainMesh.GROUPS] * 6) {
                drawVisibleFaces(section, groups);
            } else {
                drawRange(section, draw.firstIndex(), draw.indexCount());
            }
        }
        multiDrawUniforms = null;
    }

    private @Nullable Collection<String> multiDrawUniforms;
    private boolean multiDrawPrepared;
    private @Nullable GpuBuffer multiDrawIndexBuffer;
    private VertexFormat.IndexType multiDrawIndexType = VertexFormat.IndexType.SHORT;

    D3D11CommandEncoder encoder() {
        return encoder;
    }

    @Nullable GpuBuffer multiDrawIndexBuffer() {
        return multiDrawIndexBuffer;
    }

    VertexFormat.IndexType multiDrawIndexType() {
        return multiDrawIndexType;
    }

    void drawSectionFallback(D3D11Buffer vertices, GpuBufferSlice section, int indexCount) {
        setIndexBuffer(multiDrawIndexBuffer, multiDrawIndexType);
        vertexBuffer = vertices;
        uniforms.put("ChunkSection", section);
        encoder.drawIndexed(this, 0, 0, indexCount, 1);
    }

    private void drawRange(@Nullable GpuBufferSlice section, int firstIndex, int indexCount) {
        if (indexCount <= 0) return;
        if (pipeline != null && pipeline.batchedChunkSections && section != null) {
            encoder.drawSection(this, section, firstIndex, indexCount);
        } else if (multiDrawUniforms != null && multiDrawPrepared) {
            encoder.drawIndexedFast(this, multiDrawUniforms, firstIndex, indexCount);
        } else {
            encoder.drawIndexed(this, 0, firstIndex, indexCount, 1);
            multiDrawPrepared = true;
        }
    }

    private void drawVisibleFaces(GpuBufferSlice section, int[] groups) {
        D3D11Buffer sectionData = (D3D11Buffer) section.buffer();
        if (sectionData.cpu == null) {
            drawRange(section, 0, groups[TerrainMesh.GROUPS] * 6);
            return;
        }
        long block = org.lwjgl.system.MemoryUtil.memAddress(sectionData.cpu) + section.offset();
        int ox = org.lwjgl.system.MemoryUtil.memGetInt(block + 80);
        int oy = org.lwjgl.system.MemoryUtil.memGetInt(block + 84);
        int oz = org.lwjgl.system.MemoryUtil.memGetInt(block + 88);
        net.minecraft.world.phys.Vec3 cam = net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera().position();
        int runStart = -1;
        for (int g = 0; g <= TerrainMesh.GROUPS; g++) {
            boolean draw = g < TerrainMesh.GROUPS && groups[g + 1] > groups[g]
                    && TerrainMesh.visible(g, cam.x, cam.y, cam.z, ox, oy, oz);
            boolean empty = g < TerrainMesh.GROUPS && groups[g + 1] == groups[g];
            if (draw) {
                if (runStart < 0) runStart = groups[g];
            } else if (!empty && runStart >= 0) {
                drawRange(section, runStart * 6, (groups[g] - runStart) * 6);
                runStart = -1;
            }
        }
    }

    @Override
    public void draw(int firstVertex, int vertexCount) {
        if (!closed) encoder.draw(this, firstVertex, vertexCount);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        encoder.finishRenderPass();
    }
}
