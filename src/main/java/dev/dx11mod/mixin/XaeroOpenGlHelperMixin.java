package dev.dx11mod.mixin;

import dev.dx11mod.DX11Renderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "xaero.common.graphics.OpenGlHelper", remap = false)
public abstract class XaeroOpenGlHelperMixin {
    @Inject(method = "isUsingOpenGL", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$allowXaeroShim(CallbackInfoReturnable<Boolean> cir) {
        if (DX11Renderer.isActive()) {
            cir.setReturnValue(true);
        }
    }
}
