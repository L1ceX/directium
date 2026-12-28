package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.dx11mod.SpriteActivity;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(TextureAtlas.class)
public abstract class TextureAtlasMixin {
    @Shadow @Final private Identifier location;
    @Shadow private int width;
    @Shadow private int height;
    @Shadow private java.util.List<net.minecraft.client.renderer.texture.TextureAtlasSprite> sprites;

    @org.spongepowered.asm.mixin.injection.Inject(method = "upload", at = @At("RETURN"), require = 0)
    private void dx11mod$registerLodAtlas(org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (location.equals(TextureAtlas.LOCATION_BLOCKS)) SpriteActivity.atlasLoads++;
        if (location.equals(TextureAtlas.LOCATION_BLOCKS) && sprites != null && width > 0 && height > 0) {
            dev.dx11mod.backend.BlockTextureArray.rebuild(width, height, sprites);
            dev.dx11mod.backend.VoxelLod.registerBlocksAtlas(width, height, sprites);
        }
    }

    @WrapOperation(method = "uploadAnimationFrames", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/texture/SpriteContents$AnimationState;needsToDraw()Z"))
    private boolean dx11mod$onlyVisible(SpriteContents.AnimationState state, Operation<Boolean> original) {
        return original.call(state) && (!location.equals(TextureAtlas.LOCATION_BLOCKS) || SpriteActivity.shouldDraw(state));
    }
}
