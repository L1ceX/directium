package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.dx11mod.DX11Renderer;
import dev.dx11mod.DhCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.blaze.postProcessing.BlazeDhSsaoRenderer", remap = false)
public abstract class DhBlazeSsaoRendererMixin {
    @WrapOperation(
            method = "render",
            at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/common/render/blaze/wrappers/texture/BlazeTextureWrapper;tryCreateOrResizeToScreenSize()Z"),
            require = 0
    )
    private boolean dx11mod$halfResSsaoTargets(@Coerce Object wrapper, Operation<Boolean> original) {
        if (!DX11Renderer.isActive() || !DhCompat.HALF_RES_SSAO) {
            return original.call(wrapper);
        }
        if (DhCompat.tryResizeHalfRes(wrapper)) {
            return true;
        }
        return original.call(wrapper);
    }
}
