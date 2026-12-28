package dev.dx11mod.mixin;

import com.mojang.blaze3d.textures.GpuSampler;
import dev.dx11mod.backend.D3D11Device;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkSectionsToRender.class)
public abstract class ChunkSectionsToRenderMixin {
    @Inject(method = "renderGroup", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$renderGroup(ChunkSectionLayerGroup group, GpuSampler sampler, CallbackInfo ci) {
        if (D3D11Device.renderTerrainGroup(((ChunkSectionsToRender) (Object) this).textureView(), group, sampler)) {
            if (group == ChunkSectionLayerGroup.OPAQUE) {
                D3D11Device.onAfterOpaquePass();
            }
            ci.cancel();
        }
    }

    @Inject(method = "renderGroup", at = @At("RETURN"), require = 0)
    private void dx11mod$afterRenderGroup(ChunkSectionLayerGroup group, GpuSampler sampler, CallbackInfo ci) {
        if (group == ChunkSectionLayerGroup.OPAQUE) {
            D3D11Device.onAfterOpaquePass();
        }
    }
}
