package dev.dx11mod.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.dx11mod.SpriteActivity;
import net.minecraft.client.renderer.block.LiquidBlockRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LiquidBlockRenderer.class)
public abstract class LiquidBlockRendererMixin {
    @Shadow @Final private TextureAtlasSprite lavaStill;
    @Shadow @Final private TextureAtlasSprite lavaFlowing;
    @Shadow @Final private TextureAtlasSprite waterStill;
    @Shadow @Final private TextureAtlasSprite waterFlowing;
    @Shadow @Final private TextureAtlasSprite waterOverlay;

    @Inject(method = "tesselate", at = @At("HEAD"), require = 0)
    private void dx11mod$liquidSprites(BlockAndTintGetter level, BlockPos pos, VertexConsumer consumer, BlockState block, FluidState fluid, CallbackInfo ci) {
        if (fluid.is(FluidTags.LAVA)) {
            SpriteActivity.used(lavaStill);
            SpriteActivity.used(lavaFlowing);
        } else {
            SpriteActivity.used(waterStill);
            SpriteActivity.used(waterFlowing);
            SpriteActivity.used(waterOverlay);
        }
        String namespace = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(fluid.getType()).getNamespace();
        if (!namespace.equals("minecraft")) SpriteActivity.usedNamespace(namespace);
    }
}
