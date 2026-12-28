package dev.dx11mod.mixin;

import dev.dx11mod.DX11Renderer;
import dev.dx11mod.DhCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftRenderWrapper", remap = false)
public abstract class DhMinecraftRenderWrapperMixin {
    @Inject(method = "getMcRenderingApi", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$reportD3d11Api(CallbackInfoReturnable<Object> cir) {
        if (!DX11Renderer.isActive()) return;
        Object unknown = DhCompat.unknownApi();
        if (unknown != null) {
            cir.setReturnValue(unknown);
        }
    }
}
