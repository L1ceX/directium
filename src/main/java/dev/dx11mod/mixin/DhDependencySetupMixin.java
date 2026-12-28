package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.DX11Renderer;
import dev.dx11mod.DhCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.DependencySetup", remap = false)
public abstract class DhDependencySetupMixin {
    @WrapOperation(
            method = "setRenderingApiBindingsFromConfigAsync",
            at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/core/config/types/ConfigEntry;get()Ljava/lang/Object;"),
            require = 0
    )
    private Object dx11mod$forceBlaze3dOverOpenGl(@Coerce Object entry, Operation<Object> original) {
        Object value = original.call(entry);
        if (DX11Renderer.isActive() && value instanceof Enum<?> e && "OPEN_GL".equals(e.name())) {
            Object blaze = DhCompat.blaze3dEngine();
            if (blaze != null) {
                DX11Mod.LOGGER.info("[Directium] Overriding Distant Horizons renderingEngine OPEN_GL -> BLAZE_3D for D3D11");
                return blaze;
            }
        }
        return value;
    }
}
