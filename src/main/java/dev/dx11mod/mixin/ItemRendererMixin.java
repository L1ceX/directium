package dev.dx11mod.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.dx11mod.SpriteActivity;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(ItemRenderer.class)
public abstract class ItemRendererMixin {
    @Inject(method = "renderQuadList", at = @At("HEAD"), require = 0)
    private static void dx11mod$quadSprites(PoseStack poseStack, VertexConsumer consumer, List<BakedQuad> quads, int[] tints, int light,
                                            int overlay, CallbackInfo ci) {
        for (int i = 0, n = quads.size(); i < n; i++) SpriteActivity.used(quads.get(i).sprite());
    }
}
