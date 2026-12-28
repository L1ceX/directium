package dev.dx11mod.mixin;

import dev.dx11mod.CutoutDowngrade;
import dev.dx11mod.SpriteActivity;
import dev.dx11mod.SpriteAlpha;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.indigo.renderer.mesh.MutableQuadViewImpl", remap = false)
public abstract class IndigoQuadMixin {
    @Inject(method = "clear", at = @At("HEAD"), remap = false, require = 0)
    private void dx11mod$clearQuadState(CallbackInfo ci) {
        CutoutDowngrade.setIndigoOpaqueSprite(false);
    }

    @Inject(
            method = {
                    "fromBakedQuad(Lnet/minecraft/class_777;)Lnet/fabricmc/fabric/impl/client/indigo/renderer/mesh/MutableQuadViewImpl;",
                    "fromBakedQuad(Lnet/minecraft/client/renderer/block/model/BakedQuad;)Lnet/fabricmc/fabric/impl/client/indigo/renderer/mesh/MutableQuadViewImpl;"
            },
            at = @At("HEAD"),
            remap = false,
            require = 0
    )
    private void dx11mod$recordBakedQuad(BakedQuad quad, CallbackInfoReturnable<?> cir) {
        TextureAtlasSprite sprite = quad.sprite();
        if (sprite != null) {
            SpriteActivity.used(sprite);
            CutoutDowngrade.setIndigoOpaqueSprite(CutoutDowngrade.ENABLED && SpriteAlpha.isOpaque(sprite));
        } else {
            CutoutDowngrade.setIndigoOpaqueSprite(false);
        }
    }
}
