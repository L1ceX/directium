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
@Mixin(targets = "com.seibel.distanthorizons.common.render.blaze.postProcessing.BlazeVanillaFadeRenderer", remap = false)
public abstract class DhVanillaFadeMixin {
    @WrapOperation(
            method = "render",
            at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/common/render/blaze/apply/BlazeDhCopyRenderer;render(Lcom/seibel/distanthorizons/common/render/blaze/wrappers/texture/IDhBlazeTexture;Lcom/seibel/distanthorizons/common/render/blaze/wrappers/texture/IDhBlazeTexture;)V"),
            require = 0
    )
    private void dx11mod$markDiscardableCopy(@Coerce Object copyRenderer, @Coerce Object src, @Coerce Object dst, Operation<Void> original) {
        if (!DX11Renderer.isActive() || !DhCompat.ZERO_COPY) {
            original.call(copyRenderer, src, dst);
            return;
        }
        DhCompat.beginDiscardableCopy();
        try {
            original.call(copyRenderer, src, dst);
        } finally {
            DhCompat.endDiscardableCopy();
        }
    }
}
