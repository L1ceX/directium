package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ModelPart.Cube.class)
public abstract class ModelCubeMixin {
    @Shadow @Final public ModelPart.Polygon[] polygons;

    @Unique private float[] dx11mod$corners;
    @Unique private int[] dx11mod$cornerOf;

    @Unique private static final boolean dx11mod$ENABLED = !"false".equals(System.getProperty("dx11mod.fastModelCubes"));
    @Unique private static final Vector3f dx11mod$NORMAL = new Vector3f(), dx11mod$POSITION = new Vector3f();
    @Unique private static float[] dx11mod$transformed = new float[24];

    @Unique
    private static byte dx11mod$normal(float value) {
        return (byte) ((int) (net.minecraft.util.Mth.clamp(value, -1.0F, 1.0F) * 127.0F) & 255);
    }

    @Unique
    private void dx11mod$prepare() {
        int vertices = 0;
        for (ModelPart.Polygon polygon : polygons) vertices += polygon.vertices().length;
        float[] corners = new float[vertices * 3];
        int[] cornerOf = new int[vertices];
        int count = 0, v = 0;
        for (ModelPart.Polygon polygon : polygons) {
            for (ModelPart.Vertex vertex : polygon.vertices()) {
                float x = vertex.worldX(), y = vertex.worldY(), z = vertex.worldZ();
                int found = -1;
                for (int c = 0; c < count; c++) {
                    if (corners[c * 3] == x && corners[c * 3 + 1] == y && corners[c * 3 + 2] == z) {
                        found = c;
                        break;
                    }
                }
                if (found < 0) {
                    found = count++;
                    corners[found * 3] = x;
                    corners[found * 3 + 1] = y;
                    corners[found * 3 + 2] = z;
                }
                cornerOf[v++] = found;
            }
        }
        dx11mod$cornerOf = cornerOf;
        dx11mod$corners = java.util.Arrays.copyOf(corners, count * 3);
    }

    @WrapMethod(method = "compile")
    private void dx11mod$compile(PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay, int color, Operation<Void> original) {
        if (!dx11mod$ENABLED || !com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) {
            original.call(pose, consumer, light, overlay, color);
            return;
        }
        if (dx11mod$corners == null) dx11mod$prepare();
        float[] corners = dx11mod$corners;
        int count = corners.length / 3;
        if (dx11mod$transformed.length < corners.length) dx11mod$transformed = new float[corners.length];
        float[] transformed = dx11mod$transformed;
        Matrix4f matrix = pose.pose();
        Vector3f position = dx11mod$POSITION;
        for (int c = 0; c < count; c++) {
            matrix.transformPosition(corners[c * 3], corners[c * 3 + 1], corners[c * 3 + 2], position);
            transformed[c * 3] = position.x();
            transformed[c * 3 + 1] = position.y();
            transformed[c * 3 + 2] = position.z();
        }
        int[] cornerOf = dx11mod$cornerOf;
        Vector3f normal = dx11mod$NORMAL;
        int v = 0;
        long pointer = consumer instanceof dev.dx11mod.VertexBatch batch ? batch.dx11mod$reserveVertices(cornerOf.length) : 0;
        if (pointer != 0) {
            int stride = ((dev.dx11mod.VertexBatch) consumer).dx11mod$vertexSize();
            int abgr = net.minecraft.util.ARGB.toABGR(color);
            for (ModelPart.Polygon polygon : polygons) {
                pose.transformNormal(polygon.normal(), normal);
                int packedNormal = (dx11mod$normal(normal.x()) & 0xFF)
                        | ((dx11mod$normal(normal.y()) & 0xFF) << 8)
                        | ((dx11mod$normal(normal.z()) & 0xFF) << 16);
                for (ModelPart.Vertex vertex : polygon.vertices()) {
                    int c = cornerOf[v++] * 3;
                    org.lwjgl.system.MemoryUtil.memPutFloat(pointer, transformed[c]);
                    org.lwjgl.system.MemoryUtil.memPutFloat(pointer + 4, transformed[c + 1]);
                    org.lwjgl.system.MemoryUtil.memPutFloat(pointer + 8, transformed[c + 2]);
                    org.lwjgl.system.MemoryUtil.memPutInt(pointer + 12, abgr);
                    org.lwjgl.system.MemoryUtil.memPutFloat(pointer + 16, vertex.u());
                    org.lwjgl.system.MemoryUtil.memPutFloat(pointer + 20, vertex.v());
                    org.lwjgl.system.MemoryUtil.memPutInt(pointer + 24, overlay);
                    org.lwjgl.system.MemoryUtil.memPutInt(pointer + 28, light);
                    org.lwjgl.system.MemoryUtil.memPutInt(pointer + 32, packedNormal);
                    pointer += stride;
                }
            }
            return;
        }
        for (ModelPart.Polygon polygon : polygons) {
            pose.transformNormal(polygon.normal(), normal);
            float nx = normal.x(), ny = normal.y(), nz = normal.z();
            for (ModelPart.Vertex vertex : polygon.vertices()) {
                int c = cornerOf[v++] * 3;
                consumer.addVertex(transformed[c], transformed[c + 1], transformed[c + 2], color, vertex.u(), vertex.v(), overlay, light, nx, ny, nz);
            }
        }
    }
}
