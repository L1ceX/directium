package dev.dx11mod.mixin;

import dev.dx11mod.SpriteActivity;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.AtlasManager;
import net.minecraft.client.resources.model.Material;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(AtlasManager.class)
public abstract class AtlasManagerMixin {
    @Inject(method = "get", at = @At("RETURN"), require = 0)
    private void dx11mod$spriteUsed(Material material, CallbackInfoReturnable<TextureAtlasSprite> cir) {
        SpriteActivity.used(cir.getReturnValue());
    }
}
