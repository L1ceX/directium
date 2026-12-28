package dev.dx11mod.mixin;

import com.mojang.blaze3d.textures.GpuTexture;
import dev.dx11mod.DX11Renderer;
import dev.dx11mod.backend.D3D11GlShim;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "xaero.common.graphics.renderer.multitexture.MultiTextureRenderTypeRendererProvider", remap = false)
public abstract class XaeroMinimapMultiTexMixin {
    @Inject(method = "defaultTextureBind", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11$defaultTextureBind(GpuTexture texture, CallbackInfo ci) {
        if (DX11Renderer.isActive()) {
            D3D11GlShim.bindGpuTexture(0, texture);
            ci.cancel();
        }
    }
}
