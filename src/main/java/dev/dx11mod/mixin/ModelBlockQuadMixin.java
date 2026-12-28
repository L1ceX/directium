package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.dx11mod.FastQuads;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ModelBlockRenderer.class)
public abstract class ModelBlockQuadMixin {
    @WrapOperation(method = "putQuadData", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/renderer/block/model/BakedQuad;[FFFFF[II)V"), require = 0)
    private void dx11mod$putBulkData(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad, float[] brightness, float r, float g, float b,
                                     float a, int[] lightmap, int overlay, Operation<Void> original) {
        if (a >= 1.0F && dev.dx11mod.CutoutDowngrade.ENABLED) {
            consumer = dev.dx11mod.CutoutDowngrade.maybeDowngrade(consumer, quad);
        }
        if (FastQuads.ENABLED && consumer.getClass() == BufferBuilder.class) {
            FastQuads.putBulkData(consumer, pose, quad, brightness, r, g, b, a, lightmap, overlay);
        } else {
            original.call(consumer, pose, quad, brightness, r, g, b, a, lightmap, overlay);
        }
    }
}
