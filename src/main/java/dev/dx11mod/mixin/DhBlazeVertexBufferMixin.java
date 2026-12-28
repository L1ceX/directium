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
@Mixin(targets = "com.seibel.distanthorizons.common.render.blaze.wrappers.buffer.BlazeVertexBufferWrapper", remap = false)
public abstract class DhBlazeVertexBufferMixin {
    @WrapOperation(
            method = "uploadVertexBuffer",
            at = @At(value = "INVOKE", target = "Lcom/seibel/distanthorizons/common/render/blaze/wrappers/texture/BlazeTextureWrapper;tryCreateOrResize(II)Z"),
            require = 0
    )
    private boolean dx11mod$tagQuadRecordTexture(@Coerce Object wrapper, int width, int height, Operation<Boolean> original) {
        if (!DX11Renderer.isActive()) return original.call(wrapper, width, height);
        DhCompat.beginQuadRecordUpload();
        try {
            return original.call(wrapper, width, height);
        } finally {
            DhCompat.endQuadRecordUpload();
        }
    }
}
