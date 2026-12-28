package dev.dx11mod.backend;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.FrameStats;
import dev.dx11mod.d3d.FFI;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import org.jspecify.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

final class EntityInstancer {
    static volatile boolean ENABLED;
    static {
        reloadFlags();
    }

    static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.entityInstancing"));
    }

    static final int SLOT_BYTES = 16;
    private static final int INSTANCE_INTS = 8;
    private static final int PART_FLOATS = 28;
    private static final int VERTEX_BYTES = 48;
    private static final int SORT_SLOTS = 1 << 14;
    private static final int NO_SPRITE_ONE = Float.floatToRawIntBits(1f);

    private final D3D11Device device;
    private boolean failed;

    EntityInstancer(D3D11Device device) {
        this.device = device;
    }

    private static final class Mesh {
        final List<ModelPart> parts = new ArrayList<>();
        ModelPart[] partArray;
        int[] subtree;
        int quads;
        int[] quadPart;
        float[] centroids;
        long buffer, srv;
    }

    private static final class MeshRef extends java.lang.ref.WeakReference<ModelPart> {
        long buffer, srv;

        MeshRef(ModelPart root, java.lang.ref.ReferenceQueue<ModelPart> queue, long buffer, long srv) {
            super(root, queue);
            this.buffer = buffer;
            this.srv = srv;
        }

        void releaseGpu(D3D11Device device) {
            long s = srv;
            long b = buffer;
            srv = NULL;
            buffer = NULL;
            if (s != NULL) {
                device.encoder.onSrvReleased(s);
                release(s);
            }
            if (b != NULL) {
                device.uploadRing.flushIfPending(b);
                release(b);
            }
        }
    }

    private final Map<ModelPart, Mesh> meshes = new WeakHashMap<>();
    private final java.lang.ref.ReferenceQueue<ModelPart> meshQueue = new java.lang.ref.ReferenceQueue<>();
    private final java.util.Set<MeshRef> liveMeshRefs = new java.util.HashSet<>();
    private final Mesh unusable = new Mesh();

    private void reapCollectedMeshes() {
        MeshRef ref;
        while ((ref = (MeshRef) meshQueue.poll()) != null) {
            liveMeshRefs.remove(ref);
            ref.releaseGpu(device);
        }
    }

    private @Nullable Mesh meshFor(ModelPart root) {
        reapCollectedMeshes();
        Mesh mesh = meshes.get(root);
        if (mesh != null) return mesh == unusable ? null : mesh;
        mesh = build(root);
        meshes.put(root, mesh == null ? unusable : mesh);
        if (mesh != null) {
            liveMeshRefs.add(new MeshRef(root, meshQueue, mesh.buffer, mesh.srv));
        }
        return mesh;
    }

    private @Nullable Mesh build(ModelPart root) {
        Mesh mesh = new Mesh();
        collect(root, mesh.parts);
        for (ModelPart part : mesh.parts) {
            if (part.getClass() != ModelPart.class) return null;
        }
        mesh.partArray = mesh.parts.toArray(new ModelPart[0]);
        mesh.subtree = new int[mesh.partArray.length];
        subtree(root, mesh, 0);
        int quads = 0;
        for (ModelPart part : mesh.parts) {
            for (ModelPart.Cube cube : part.cubes) {
                for (ModelPart.Polygon polygon : cube.polygons) {
                    if (polygon.vertices().length != 4) return null;
                    quads++;
                }
            }
        }
        if (quads == 0 || quads > TerrainPages.MAX_QUADS) return null;
        mesh.quads = quads;
        mesh.quadPart = new int[quads];
        mesh.centroids = new float[quads * 3];
        long bytes = (long) quads * 4 * VERTEX_BYTES;
        ByteBuffer data = memAlloc((int) bytes + 256);
        try {
            long p = memAddress(data);
            int quad = 0;
            for (int i = 0; i < mesh.parts.size(); i++) {
                for (ModelPart.Cube cube : mesh.parts.get(i).cubes) {
                    for (ModelPart.Polygon polygon : cube.polygons) {
                        Vector3f normal = new Vector3f(polygon.normal());
                        ModelPart.Vertex[] vertices = polygon.vertices();
                        mesh.quadPart[quad] = i;
                        mesh.centroids[quad * 3] = (vertices[0].worldX() + vertices[2].worldX()) / 2.0F;
                        mesh.centroids[quad * 3 + 1] = (vertices[0].worldY() + vertices[2].worldY()) / 2.0F;
                        mesh.centroids[quad * 3 + 2] = (vertices[0].worldZ() + vertices[2].worldZ()) / 2.0F;
                        quad++;
                        for (ModelPart.Vertex vertex : vertices) {
                            memPutFloat(p, vertex.worldX());
                            memPutFloat(p + 4, vertex.worldY());
                            memPutFloat(p + 8, vertex.worldZ());
                            memPutFloat(p + 12, i);
                            memPutFloat(p + 16, vertex.u());
                            memPutFloat(p + 20, vertex.v());
                            memPutFloat(p + 24, 0);
                            memPutFloat(p + 28, 0);
                            memPutFloat(p + 32, normal.x());
                            memPutFloat(p + 36, normal.y());
                            memPutFloat(p + 40, normal.z());
                            memPutFloat(p + 44, 0);
                            p += VERTEX_BYTES;
                        }
                    }
                }
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long c0 = FFI.callCount;
                try {
                    mesh.buffer = device.terrainPages.createRawBuffer(stack, bytes, D3D11_BIND_SHADER_RESOURCE, "entity model");
                    if (!device.uploadRing.upload(mesh.buffer, 0, memAddress(data), (int) bytes)) {
                        FFI.com(device.context(), ID3D11DeviceContext_UpdateSubresource, "vppippii",
                                mesh.buffer, 0, NULL, memAddress(data), 0, 0);
                    }
                    mesh.srv = device.terrainPages.createRawView(stack, mesh.buffer, bytes);
                } catch (Throwable t) {
                    release(mesh.srv);
                    release(mesh.buffer);
                    mesh.srv = mesh.buffer = NULL;
                    throw t;
                } finally {
                    FrameStats.callsEntities += FFI.callCount - c0;
                }
            }
        } finally {
            memFree(data);
        }
        return mesh;
    }

    private static void collect(ModelPart part, List<ModelPart> out) {
        out.add(part);
        for (ModelPart child : part.children.values()) collect(child, out);
    }

    private static int subtree(ModelPart part, Mesh mesh, int index) {
        int size = 1;
        for (ModelPart child : part.children.values()) size += subtree(child, mesh, index + size);
        mesh.subtree[index] = size;
        return size;
    }

    private static final Vector4f ONE_COLOR = new Vector4f(1.0F, 1.0F, 1.0F, 1.0F);
    private static final Vector3f ZERO_OFFSET = new Vector3f();
    private static final Matrix4f IDENTITY_MATRIX = new Matrix4f();
    private static final Supplier<String> PASS_LABEL = () -> "dx11mod instanced entities";

    private float[] parts = new float[PART_FLOATS * 1024];
    private int partCount;
    private int[] instances = new int[INSTANCE_INTS * 256];
    private Mesh[] instanceMesh = new Mesh[256];
    private int instanceCount;
    private final Map<RenderType, IntArrayList> groups = new LinkedHashMap<>();
    private final ArrayList<IntArrayList> listPool = new ArrayList<>();
    private final Map<RenderPipeline, Boolean> pipelineOk = new IdentityHashMap<>();
    private MultiBufferSource.@Nullable BufferSource translucentSource;

    private boolean eligible(RenderType type) {
        RenderPipeline pipeline = type.state.pipeline;
        if (pipeline.getVertexFormat() != DefaultVertexFormat.NEW_ENTITY || pipeline.getVertexFormatMode() != VertexFormat.Mode.QUADS) {
            return false;
        }
        Boolean cached = pipelineOk.get(pipeline);
        if (cached != null) return cached;
        boolean ok = device.getOrCompileEntityPipeline(pipeline).isValid();
        if (!ok) DX11Mod.LOGGER.warn("Instanced entity shader unavailable for {}; using vanilla entity rendering for it", pipeline.getLocation());
        pipelineOk.put(pipeline, ok);
        return ok;
    }

    private final Map<ModelPart, Boolean> mixed = new WeakHashMap<>();

    void keepVanilla(ModelPart root) {
        mixed.putIfAbsent(root, Boolean.TRUE);
    }

    void beginTranslucents(MultiBufferSource.BufferSource source) {
        flush();
        translucentSource = source;
    }

    void endTranslucents() {
        flush();
        translucentSource = null;
    }

    boolean add(ModelPart root, RenderType type, PoseStack stack, int light, int overlay, int color, float u0, float v0, float du, float dv) {
        MultiBufferSource.BufferSource translucent = translucentSource;
        Mesh mesh = null;
        if (!failed && !mixed.containsKey(root)) {
            boolean ordered = translucent != null ? !translucent.fixedBuffers.containsKey(type) : type.state.pipeline.getBlendFunction().isEmpty();
            if (ordered && eligible(type)) mesh = meshFor(root);
            if (mesh == null) mixed.put(root, Boolean.TRUE);
            else if (ForeignModels.SKIN_LAYERS && ForeignModels.hasRaisedLayers(mesh.partArray)) mesh = null;
        }
        if (mesh == null) {
            if (translucent != null) flush();
            return false;
        }
        if (translucent != null) {
            if (!groups.isEmpty() && (!groups.containsKey(type) || instanceCount >= SORT_SLOTS)) flush();
            if (groups.isEmpty()) translucent.endLastBatch();
        }
        int base = partCount;
        int partLen = mesh.partArray.length;
        int needed = (base + partLen) * PART_FLOATS;
        if (needed > parts.length) parts = Arrays.copyOf(parts, Math.max(needed, parts.length * 2));
        partCount += partLen;
        PoseStack.Pose rootPose = stack.last();
        posePool[0].set(rootPose.pose());
        normalPool[0].set(rootPose.normal());
        trustedPool[0] = rootPose.trustedNormals;
        walkPooled(mesh, 0, base, 0);
        if (instanceCount == instanceMesh.length) {
            instances = Arrays.copyOf(instances, instances.length * 2);
            instanceMesh = Arrays.copyOf(instanceMesh, instanceMesh.length * 2);
        }
        int i = instanceCount++;
        int o = i * INSTANCE_INTS;
        instances[o] = base;
        instances[o + 1] = light;
        instances[o + 2] = overlay;
        instances[o + 3] = color;
        instances[o + 4] = Float.floatToRawIntBits(u0);
        instances[o + 5] = Float.floatToRawIntBits(v0);
        instances[o + 6] = Float.floatToRawIntBits(du);
        instances[o + 7] = Float.floatToRawIntBits(dv);
        instanceMesh[i] = mesh;
        IntArrayList list = groups.get(type);
        if (list == null) {
            list = listPool.isEmpty() ? new IntArrayList() : listPool.remove(listPool.size() - 1);
            groups.put(type, list);
        }
        list.add(i);
        return true;
    }

    boolean add(ModelPart root, RenderType type, PoseStack stack, int light, int overlay, int color) {
        return add(root, type, stack, light, overlay, color, 0f, 0f, 1f, 1f);
    }

    private static final int MAX_WALK_DEPTH = 32;
    private final Matrix4f[] posePool = initPosePool();
    private final Matrix3f[] normalPool = initNormalPool();
    private final boolean[] trustedPool = new boolean[MAX_WALK_DEPTH];
    private final Quaternionf rotScratch = new Quaternionf();

    private static Matrix4f[] initPosePool() {
        Matrix4f[] arr = new Matrix4f[MAX_WALK_DEPTH];
        for (int i = 0; i < arr.length; i++) arr[i] = new Matrix4f();
        return arr;
    }

    private static Matrix3f[] initNormalPool() {
        Matrix3f[] arr = new Matrix3f[MAX_WALK_DEPTH];
        for (int i = 0; i < arr.length; i++) arr[i] = new Matrix3f();
        return arr;
    }

    private void walkPooled(Mesh mesh, int index, int base, int depth) {
        ModelPart part = mesh.partArray[index];
        int sub = mesh.subtree[index];
        if (!part.visible || (part.cubes.isEmpty() && sub == 1)) {
            Arrays.fill(parts, (base + index) * PART_FLOATS, (base + index + sub) * PART_FLOATS, 0f);
            return;
        }
        int nextDepth = depth + 1;
        if (nextDepth >= MAX_WALK_DEPTH) {
            Arrays.fill(parts, (base + index) * PART_FLOATS, (base + index + sub) * PART_FLOATS, 0f);
            return;
        }
        Matrix4f pose = posePool[nextDepth].set(posePool[depth]);
        Matrix3f normal = normalPool[nextDepth].set(normalPool[depth]);
        boolean trusted = trustedPool[depth];

        if (part.x != 0f || part.y != 0f || part.z != 0f) {
            pose.translate(part.x * (1.0f / 16.0f), part.y * (1.0f / 16.0f), part.z * (1.0f / 16.0f));
        }
        if (part.xRot != 0f || part.yRot != 0f || part.zRot != 0f) {
            rotScratch.rotationZYX(part.zRot, part.yRot, part.xRot);
            pose.rotate(rotScratch);
            normal.rotate(rotScratch);
        }
        float sx = part.xScale, sy = part.yScale, sz = part.zScale;
        if (sx != 1.0f || sy != 1.0f || sz != 1.0f) {
            pose.scale(sx, sy, sz);
            if (Math.abs(sx) == Math.abs(sy) && Math.abs(sy) == Math.abs(sz)) {
                if (sx < 0.0f || sy < 0.0f || sz < 0.0f) {
                    normal.scale(Math.signum(sx), Math.signum(sy), Math.signum(sz));
                }
            } else {
                normal.scale(1.0f / sx, 1.0f / sy, 1.0f / sz);
                trusted = false;
            }
        }
        trustedPool[nextDepth] = trusted;

        int o = (base + index) * PART_FLOATS;
        if (part.skipDraw) {
            Arrays.fill(parts, o, o + PART_FLOATS, 0f);
        } else {
            pose.get(parts, o);
            parts[o + 16] = normal.m00();
            parts[o + 17] = normal.m01();
            parts[o + 18] = normal.m02();
            parts[o + 19] = trusted ? 1f : 0f;
            parts[o + 20] = normal.m10();
            parts[o + 21] = normal.m11();
            parts[o + 22] = normal.m12();
            parts[o + 23] = 0f;
            parts[o + 24] = normal.m20();
            parts[o + 25] = normal.m21();
            parts[o + 26] = normal.m22();
            parts[o + 27] = 0f;
        }
        int end = index + sub;
        for (int child = index + 1; child < end; child += mesh.subtree[child]) {
            walkPooled(mesh, child, base, nextDepth);
        }
    }

    private long partsBuffer, partsSrv, instanceBuffer, instanceSrv, slotBuffer, indexBuffer;
    private int partsCapacity, instanceCapacity, slotCapacity, indexCapacity;
    private long mapScratch;
    private long cachedCtx, fnMap, fnUnmap;

    private Mesh[] drawMesh = new Mesh[64];
    private int[] drawArgs = new int[64 * 3];
    private int drawCount;
    private int[] groupDraws = new int[16];
    private RenderType[] batchTypes = new RenderType[16];
    private int[] batchFirst = new int[16];
    private int[] batchCount = new int[16];
    private int[] batchOrder = new int[16];
    private GpuTextureView[] batchColor = new GpuTextureView[16];
    private GpuTextureView[] batchDepth = new GpuTextureView[16];
    private GpuBufferSlice[] batchTransforms = new GpuBufferSlice[16];
    @SuppressWarnings("unchecked")
    private Map<String, RenderSetup.TextureAndSampler>[] batchTextures = new Map[16];
    private int[] slotData = new int[INSTANCE_INTS * 256];
    private Mesh[] slotMesh = new Mesh[256];
    private int[] indexData = new int[6 * 1024];
    private int indexCount;
    private long[] keys = new long[1024];

    void flush() {
        if (instanceCount == 0) return;
        try {
            draw();
        } catch (RuntimeException e) {
            failed = true;
            DX11Mod.LOGGER.error("Instanced entity rendering failed; using vanilla entity rendering", e);
        } finally {
            Arrays.fill(instanceMesh, 0, instanceCount, null);
            Arrays.fill(slotMesh, 0, Math.min(instanceCount, slotMesh.length), null);
            partCount = 0;
            instanceCount = 0;
            for (IntArrayList list : groups.values()) {
                list.clear();
                listPool.add(list);
            }
            groups.clear();
        }
    }

    private void growBatchArrays(int capacity) {
        batchTypes = Arrays.copyOf(batchTypes, capacity);
        batchFirst = Arrays.copyOf(batchFirst, capacity);
        batchCount = Arrays.copyOf(batchCount, capacity);
        batchOrder = Arrays.copyOf(batchOrder, capacity);
        batchColor = Arrays.copyOf(batchColor, capacity);
        batchDepth = Arrays.copyOf(batchDepth, capacity);
        batchTransforms = Arrays.copyOf(batchTransforms, capacity);
        batchTextures = Arrays.copyOf(batchTextures, capacity);
    }

    private void draw() {
        if (slotMesh.length < instanceCount) {
            slotMesh = new Mesh[instanceMesh.length];
            slotData = new int[instances.length];
        }
        if (groupDraws.length < groups.size()) groupDraws = new int[groups.size() * 2];
        drawCount = 0;
        indexCount = 0;
        int slots = 0, group = 0;
        VertexSorting sorting = RenderSystem.getProjectionType().vertexSorting();
        for (Map.Entry<RenderType, IntArrayList> entry : groups.entrySet()) {
            int before = drawCount;
            IntArrayList list = entry.getValue();
            if (entry.getKey().sortOnUpload()) {
                for (int from = 0; from < list.size(); from += SORT_SLOTS) {
                    slots = layoutSorted(list, from, Math.min(list.size(), from + SORT_SLOTS), slots, sorting);
                }
            } else {
                slots = layoutByMesh(list, slots);
            }
            groupDraws[group++] = drawCount - before;
        }

        long quadIndices;
        long c0 = FFI.callCount;
        try {
            int partBytes = partCount * PART_FLOATS * 4;
            int instanceBytes = slots * INSTANCE_INTS * 4;
            int indexBytes = indexCount * 4;
            if (partsCapacity < partBytes || instanceCapacity < instanceBytes || slotCapacity < slots || indexCapacity < indexBytes) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    if (partsCapacity < partBytes) {
                        long oldSrv = partsSrv, oldBuf = partsBuffer;
                        int prevCap = partsCapacity;
                        partsSrv = partsBuffer = NULL;
                        partsCapacity = 0;
                        if (oldSrv != NULL) device.encoder.onSrvReleased(oldSrv);
                        release(oldSrv);
                        release(oldBuf);
                        int nextCap = (Math.max(partBytes, Math.max(16384, prevCap * 2)) + 15) & ~15;
                        partsBuffer = createDynamicBuffer(stack, nextCap, D3D11_BIND_SHADER_RESOURCE,
                                D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS, "entity parts");
                        partsSrv = device.terrainPages.createRawView(stack, partsBuffer, nextCap);
                        partsCapacity = nextCap;
                    }
                    if (instanceCapacity < instanceBytes) {
                        long oldSrv = instanceSrv, oldBuf = instanceBuffer;
                        int prevCap = instanceCapacity;
                        instanceSrv = instanceBuffer = NULL;
                        instanceCapacity = 0;
                        if (oldSrv != NULL) device.encoder.onSrvReleased(oldSrv);
                        release(oldSrv);
                        release(oldBuf);
                        int nextCap = (Math.max(instanceBytes, Math.max(8192, prevCap * 2)) + 15) & ~15;
                        instanceBuffer = createDynamicBuffer(stack, nextCap, D3D11_BIND_SHADER_RESOURCE,
                                D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS, "entity instances");
                        instanceSrv = device.terrainPages.createRawView(stack, instanceBuffer, nextCap);
                        instanceCapacity = nextCap;
                    }
                    if (slotCapacity < slots) createSlots(stack, Math.max(slots, Math.max(1024, slotCapacity * 2)));
                    if (indexCapacity < indexBytes) {
                        long oldIdx = indexBuffer;
                        int prevCap = indexCapacity;
                        indexBuffer = NULL;
                        indexCapacity = 0;
                        if (oldIdx != NULL) device.encoder.onBufferReleased(null, oldIdx, NULL, NULL);
                        release(oldIdx);
                        int nextCap = Math.max(indexBytes, Math.max(1 << 16, prevCap * 2));
                        indexBuffer = createDynamicBuffer(stack, nextCap, D3D11_BIND_INDEX_BUFFER, 0, "entity sorted indices");
                        indexCapacity = nextCap;
                    }
                }
            }
            if (partBytes > 0) {
                mapWriteDiscardFloats(partsBuffer, parts, partCount * PART_FLOATS);
            }
            if (instanceBytes > 0) {
                mapWriteDiscardInts(instanceBuffer, slotData, slots * INSTANCE_INTS);
            }
            if (indexBytes > 0) {
                mapWriteDiscardInts(indexBuffer, indexData, indexCount);
            }
            quadIndices = device.terrainPages.quadIndices();
        } finally {
            FrameStats.callsEntities += FFI.callCount - c0;
        }
        drawGroups(quadIndices);
    }

    private int layoutByMesh(IntArrayList list, int slots) {
        int start = drawCount;
        for (int k = 0; k < list.size(); k++) {
            Mesh mesh = instanceMesh[list.getInt(k)];
            int d = start;
            while (d < drawCount && drawMesh[d] != mesh) d++;
            if (d == drawCount) addDraw(mesh, mesh.quads, 0, 0);
            drawArgs[d * 3 + 1]++;
        }
        for (int d = start; d < drawCount; d++) {
            drawArgs[d * 3 + 2] = slots;
            int placed = slots;
            slots += drawArgs[d * 3 + 1];
            Mesh mesh = drawMesh[d];
            for (int k = 0; k < list.size(); k++) {
                int i = list.getInt(k);
                if (instanceMesh[i] == mesh) placeSlot(i, placed++);
            }
        }
        return slots;
    }

    private int layoutSorted(IntArrayList list, int from, int to, int baseSlot, VertexSorting sorting) {
        boolean orthographic = sorting == VertexSorting.ORTHOGRAPHIC_Z;
        int keyCount = 0;
        for (int k = from; k < to; k++) {
            int i = list.getInt(k);
            int slot = baseSlot + k - from;
            placeSlot(i, slot);
            Mesh mesh = instanceMesh[i];
            if (keys.length < keyCount + mesh.quads) keys = Arrays.copyOf(keys, Math.max(keyCount + mesh.quads, keys.length * 2));
            int partBase = instances[i * INSTANCE_INTS];
            long high = (long) (slot - baseSlot) << 17;
            float[] c = mesh.centroids;
            for (int q = 0; q < mesh.quads; q++) {
                int o = (partBase + mesh.quadPart[q]) * PART_FLOATS;
                if (parts[o + 15] == 0f) continue;
                float cx = c[q * 3], cy = c[q * 3 + 1], cz = c[q * 3 + 2];
                float x = parts[o] * cx + parts[o + 4] * cy + parts[o + 8] * cz + parts[o + 12];
                float y = parts[o + 1] * cx + parts[o + 5] * cy + parts[o + 9] * cz + parts[o + 13];
                float z = parts[o + 2] * cx + parts[o + 6] * cy + parts[o + 10] * cz + parts[o + 14];
                float distance = orthographic ? -z : x * x + y * y + z * z;
                int bits = Float.floatToRawIntBits(distance);
                bits ^= (bits >> 31) & 0x7FFFFFFF;
                keys[keyCount++] = ((long) ~bits << 32) | high | (q * 4L);
            }
        }
        Arrays.sort(keys, 0, keyCount);
        if (indexData.length < indexCount + keyCount * 6) indexData = Arrays.copyOf(indexData, Math.max(indexCount + keyCount * 6, indexData.length * 2));
        Mesh current = null;
        int segmentStart = indexCount;
        for (int k = 0; k < keyCount; k++) {
            int low = (int) keys[k];
            Mesh mesh = slotMesh[baseSlot + (low >>> 17)];
            if (mesh != current) {
                if (current != null) addDraw(current, -1 - segmentStart, indexCount - segmentStart, baseSlot);
                current = mesh;
                segmentStart = indexCount;
            }
            int[] d = indexData;
            int n = indexCount;
            d[n] = low;
            d[n + 1] = low + 1;
            d[n + 2] = low + 2;
            d[n + 3] = low + 2;
            d[n + 4] = low + 3;
            d[n + 5] = low;
            indexCount = n + 6;
        }
        if (current != null) addDraw(current, -1 - segmentStart, indexCount - segmentStart, baseSlot);
        return baseSlot + (to - from);
    }

    private void placeSlot(int instance, int slot) {
        System.arraycopy(instances, instance * INSTANCE_INTS, slotData, slot * INSTANCE_INTS, INSTANCE_INTS);
        slotMesh[slot] = instanceMesh[instance];
    }

    private void addDraw(Mesh mesh, int a, int b, int c) {
        if (drawCount == drawMesh.length) {
            drawMesh = Arrays.copyOf(drawMesh, drawCount * 2);
            drawArgs = Arrays.copyOf(drawArgs, drawCount * 6);
        }
        drawMesh[drawCount] = mesh;
        drawArgs[drawCount * 3] = a;
        drawArgs[drawCount * 3 + 1] = b;
        drawArgs[drawCount * 3 + 2] = c;
        drawCount++;
    }

    private void createSlots(MemoryStack stack, int capacity) {
        long oldSlot = slotBuffer;
        slotBuffer = NULL;
        slotCapacity = 0;
        if (oldSlot != NULL) device.encoder.onBufferReleased(null, oldSlot, NULL, NULL);
        release(oldSlot);
        ByteBuffer data = memCalloc(capacity, SLOT_BYTES);
        try {
            for (int k = 0; k < capacity; k++) data.putInt(k * SLOT_BYTES, k);
            ByteBuffer initial = stack.calloc(8, 16);
            initial.putLong(0, memAddress(data));
            slotBuffer = createBuffer(stack, capacity * SLOT_BYTES, D3D11_BIND_VERTEX_BUFFER, memAddress(initial), "entity slots");
            slotCapacity = capacity;
        } finally {
            memFree(data);
        }
    }

    private long createBuffer(MemoryStack stack, int bytes, int bind, long initial, String what) {
        ByteBuffer desc = stack.calloc(4, 24);
        desc.putInt(0, bytes).putInt(4, D3D11_USAGE_DEFAULT).putInt(8, bind);
        org.lwjgl.PointerBuffer out = stack.callocPointer(1);
        check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), initial, memAddress(out)), "CreateBuffer(" + what + ")");
        return out.get(0);
    }

    private long createDynamicBuffer(MemoryStack stack, int bytes, int bind, int misc, String what) {
        ByteBuffer desc = stack.calloc(4, 24);
        desc.putInt(0, bytes).putInt(4, D3D11_USAGE_DYNAMIC).putInt(8, bind)
                .putInt(12, D3D11_CPU_ACCESS_WRITE).putInt(16, misc);
        org.lwjgl.PointerBuffer out = stack.callocPointer(1);
        check(FFI.com(device.device(), ID3D11Device_CreateBuffer, "ipppp", memAddress(desc), NULL, memAddress(out)), "CreateBuffer(" + what + ")");
        return out.get(0);
    }

    private void ensureVtable(long ctx) {
        if (cachedCtx == ctx) return;
        cachedCtx = ctx;
        fnMap = FFI.vtbl(ctx, ID3D11DeviceContext_Map);
        fnUnmap = FFI.vtbl(ctx, ID3D11DeviceContext_Unmap);
    }

    private void mapWriteDiscardFloats(long buffer, float[] src, int floatCount) {
        if (mapScratch == NULL) mapScratch = nmemAlloc(16);
        long ctx = device.context();
        ensureVtable(ctx);
        check(FFI.callI(fnMap, ctx, buffer, 0, D3D11_MAP_WRITE_DISCARD, 0, mapScratch), "Map(entity parts)");
        memFloatBuffer(memGetAddress(mapScratch), floatCount).put(src, 0, floatCount);
        FFI.callV(fnUnmap, ctx, buffer, 0);
    }

    private void mapWriteDiscardInts(long buffer, int[] src, int intCount) {
        if (mapScratch == NULL) mapScratch = nmemAlloc(16);
        long ctx = device.context();
        ensureVtable(ctx);
        check(FFI.callI(fnMap, ctx, buffer, 0, D3D11_MAP_WRITE_DISCARD, 0, mapScratch), "Map(entity dynamic)");
        memIntBuffer(memGetAddress(mapScratch), intCount).put(src, 0, intCount);
        FFI.callV(fnUnmap, ctx, buffer, 0);
    }

    private void drawGroups(long quadIndices) {
        int batchSize = 0;
        int first = 0;
        int group = 0;
        boolean anySorted = translucentSource != null;
        for (RenderType type : groups.keySet()) {
            int count = groupDraws[group++];
            if (count > 0) {
                if (batchSize == batchTypes.length) growBatchArrays(batchSize * 2);
                batchTypes[batchSize] = type;
                batchFirst[batchSize] = first;
                batchCount[batchSize] = count;
                batchOrder[batchSize] = batchSize;
                if (type.sortOnUpload()) anySorted = true;
                batchSize++;
            }
            first += count;
        }
        if (batchSize == 0) return;

        Matrix4fStack modelView = RenderSystem.getModelViewStack();
        GpuBufferSlice defaultTransform = null;
        net.minecraft.client.renderer.rendertype.LayeringTransform lastLayering = null;
        GpuBufferSlice lastLayeringTransform = null;
        try {
            for (int b = 0; b < batchSize; b++) {
                RenderSetup setup = batchTypes[b].state;
                net.minecraft.client.renderer.rendertype.LayeringTransform layeringObj = setup.layeringTransform;
                Consumer<Matrix4fStack> layering = layeringObj.getModifier();
                TextureTransform texTransform = setup.textureTransform;
                GpuBufferSlice transforms;
                if (layering == null && texTransform == TextureTransform.DEFAULT_TEXTURING) {
                    if (defaultTransform == null) {
                        defaultTransform = RenderSystem.getDynamicUniforms().writeTransform(
                                RenderSystem.getModelViewMatrix(), ONE_COLOR, ZERO_OFFSET, IDENTITY_MATRIX);
                    }
                    transforms = defaultTransform;
                } else if (layeringObj == lastLayering && texTransform == TextureTransform.DEFAULT_TEXTURING) {
                    transforms = lastLayeringTransform;
                } else {
                    if (layering != null) {
                        modelView.pushMatrix();
                        layering.accept(modelView);
                    }
                    try {
                        Matrix4f texMat = texTransform == TextureTransform.DEFAULT_TEXTURING ? IDENTITY_MATRIX : texTransform.getMatrix();
                        transforms = RenderSystem.getDynamicUniforms().writeTransform(
                                RenderSystem.getModelViewMatrix(), ONE_COLOR, ZERO_OFFSET, texMat);
                    } finally {
                        if (layering != null) modelView.popMatrix();
                    }
                    if (texTransform == TextureTransform.DEFAULT_TEXTURING) {
                        lastLayering = layeringObj;
                        lastLayeringTransform = transforms;
                    }
                }
                batchTransforms[b] = transforms;
                batchTextures[b] = setup.getTextures();
                RenderTarget target = setup.outputTarget.getRenderTarget();
                batchColor[b] = RenderSystem.outputColorTextureOverride != null
                        ? RenderSystem.outputColorTextureOverride : target.getColorTextureView();
                batchDepth[b] = target.useDepth
                        ? (RenderSystem.outputDepthTextureOverride != null ? RenderSystem.outputDepthTextureOverride : target.getDepthTextureView())
                        : null;
            }

            if (!anySorted && batchSize > 1) {
                sortOpaqueBatch(batchSize);
            }

            ScissorState scissor = RenderSystem.getScissorStateForRenderTypeDraws();
            dev.dx11mod.api.Dx11ShaderBackend backend = dev.dx11mod.api.Dx11ModApi.activeBackend();
            int pos = 0;
            while (pos < batchSize) {
                int b0 = batchOrder[pos];
                GpuTextureView color = batchColor[b0];
                GpuTextureView depth = batchDepth[b0];
                int runEnd = pos + 1;
                while (runEnd < batchSize
                        && batchColor[batchOrder[runEnd]] == color
                        && batchDepth[batchOrder[runEnd]] == depth) {
                    runEnd++;
                }
                try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                        PASS_LABEL, color, OptionalInt.empty(), depth, OptionalDouble.empty())) {
                    if (scissor.enabled()) pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
                    RenderSystem.bindDefaultUniforms(pass);
                    D3D11RenderPass d3d = (D3D11RenderPass) pass;
                    D3D11CommandEncoder encoder = d3d.encoder();
                    GpuBufferSlice boundTransform = null;
                    Map<String, RenderSetup.TextureAndSampler> prevTextures = null;
                    long c0 = FFI.callCount;
                    try {
                        for (int r = pos; r < runEnd; r++) {
                            int b = batchOrder[r];
                            RenderSetup setup = batchTypes[b].state;
                            GpuBufferSlice transforms = batchTransforms[b];
                            if (transforms != boundTransform) {
                                pass.setUniform("DynamicTransforms", transforms);
                                boundTransform = transforms;
                            }
                            Map<String, RenderSetup.TextureAndSampler> textures = batchTextures[b];
                            if (prevTextures != null) {
                                for (String name : prevTextures.keySet()) {
                                    if (!textures.containsKey(name)) pass.bindTexture(name, null, null);
                                }
                            }
                            for (Map.Entry<String, RenderSetup.TextureAndSampler> texture : textures.entrySet()) {
                                String name = texture.getKey();
                                RenderSetup.TextureAndSampler next = texture.getValue();
                                RenderSetup.TextureAndSampler prev = prevTextures != null ? prevTextures.get(name) : null;
                                if (prev == null || prev.textureView() != next.textureView() || prev.sampler() != next.sampler()) {
                                    pass.bindTexture(name, next.textureView(), next.sampler());
                                }
                            }
                            prevTextures = textures;
                            D3D11Pipeline variant = device.getOrCompileEntityPipeline(setup.pipeline);
                            if (d3d.worldPass && backend != null
                                    && backend.resolveEntityPipeline(setup.pipeline) instanceof D3D11Pipeline p) {
                                variant = p;
                            }
                            int firstDraw = batchFirst[b];
                            int drawLen = batchCount[b];
                            if (encoder.beginEntities(d3d, variant, drawMesh[firstDraw].srv, partsSrv, instanceSrv, slotBuffer)) {
                                FrameStats.entityDraws += drawLen;
                                for (int d = firstDraw; d < firstDraw + drawLen; d++) {
                                    encoder.setEntityVertices(variant, drawMesh[d].srv);
                                    int a = drawArgs[d * 3], cnt = drawArgs[d * 3 + 1], c = drawArgs[d * 3 + 2];
                                    if (a >= 0) {
                                        encoder.drawEntities(quadIndices, a, cnt, c);
                                    } else {
                                        encoder.drawEntitiesSorted(indexBuffer, -1 - a, cnt, c);
                                    }
                                }
                            }
                        }
                    } finally {
                        encoder.endRegion(d3d);
                        FrameStats.callsEntities += FFI.callCount - c0;
                    }
                }
                pos = runEnd;
            }
        } finally {
            Arrays.fill(batchTypes, 0, batchSize, null);
            Arrays.fill(batchColor, 0, batchSize, null);
            Arrays.fill(batchDepth, 0, batchSize, null);
            Arrays.fill(batchTransforms, 0, batchSize, null);
            Arrays.fill(batchTextures, 0, batchSize, null);
        }
    }

    private void sortOpaqueBatch(int n) {
        int[] order = batchOrder;
        for (int i = 1; i < n; i++) {
            int key = order[i];
            int j = i - 1;
            while (j >= 0 && compareBatch(order[j], key) > 0) {
                order[j + 1] = order[j];
                j--;
            }
            order[j + 1] = key;
        }
    }

    private int compareBatch(int a, int b) {
        if (batchColor[a] != batchColor[b]) {
            int cmp = Integer.compare(System.identityHashCode(batchColor[a]), System.identityHashCode(batchColor[b]));
            if (cmp != 0) return cmp;
        }
        if (batchDepth[a] != batchDepth[b]) {
            int cmp = Integer.compare(System.identityHashCode(batchDepth[a]), System.identityHashCode(batchDepth[b]));
            if (cmp != 0) return cmp;
        }
        RenderPipeline pa = batchTypes[a].state.pipeline, pb = batchTypes[b].state.pipeline;
        if (pa != pb) {
            int cmp = Integer.compare(System.identityHashCode(pa), System.identityHashCode(pb));
            if (cmp != 0) return cmp;
        }
        if (batchTransforms[a] != batchTransforms[b]) {
            return Integer.compare(System.identityHashCode(batchTransforms[a]), System.identityHashCode(batchTransforms[b]));
        }
        return 0;
    }

    void close() {
        reapCollectedMeshes();
        for (MeshRef ref : liveMeshRefs) {
            ref.releaseGpu(device);
        }
        liveMeshRefs.clear();
        meshes.clear();
        pipelineOk.clear();
        mixed.clear();
        listPool.clear();
        if (partsSrv != NULL) device.encoder.onSrvReleased(partsSrv);
        if (instanceSrv != NULL) device.encoder.onSrvReleased(instanceSrv);
        if (slotBuffer != NULL) device.encoder.onBufferReleased(null, slotBuffer, NULL, NULL);
        if (indexBuffer != NULL) device.encoder.onBufferReleased(null, indexBuffer, NULL, NULL);
        release(partsSrv);
        release(partsBuffer);
        release(instanceSrv);
        release(instanceBuffer);
        release(slotBuffer);
        release(indexBuffer);
        partsSrv = partsBuffer = instanceSrv = instanceBuffer = slotBuffer = indexBuffer = NULL;
        partsCapacity = instanceCapacity = slotCapacity = indexCapacity = 0;
        cachedCtx = fnMap = fnUnmap = NULL;
        if (mapScratch != NULL) {
            nmemFree(mapScratch);
            mapScratch = NULL;
        }
    }
}
