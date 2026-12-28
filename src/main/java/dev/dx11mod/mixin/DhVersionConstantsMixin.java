package dev.dx11mod.mixin;

import dev.dx11mod.DX11Renderer;
import dev.dx11mod.DhCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.VersionConstants", remap = false)
public abstract class DhVersionConstantsMixin {
    @Inject(method = "getDefaultRenderingEngine", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$defaultToBlaze3d(CallbackInfoReturnable<Object> cir) {
        if (!DX11Renderer.isActive()) return;
        Object blaze = DhCompat.blaze3dEngine();
        if (blaze != null) {
            cir.setReturnValue(blaze);
        }
    }

    @Inject(method = "getOpenGlRenderingEngineSupported", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$disableOpenGlEngine(CallbackInfoReturnable<Boolean> cir) {
        if (DX11Renderer.isActive()) {
            cir.setReturnValue(false);
        }
    }
}
