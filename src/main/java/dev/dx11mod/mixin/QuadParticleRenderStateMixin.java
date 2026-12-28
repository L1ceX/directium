package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.dx11mod.ParticleQuads;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.feature.ParticleFeatureRenderer;
import net.minecraft.client.renderer.state.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.HashMap;
import java.util.Map;

@Mixin(QuadParticleRenderState.class)
public abstract class QuadParticleRenderStateMixin {
    @Shadow @Final private Map<SingleQuadParticle.Layer, QuadParticleRenderState.Storage> particles;
    @Shadow private int particleCount;

    @Unique private SingleQuadParticle.Layer dx11mod$lastLayer;
    @Unique private QuadParticleRenderState.Storage dx11mod$lastStorage;
    @Unique private final HashMap<SingleQuadParticle.Layer, QuadParticleRenderState.PreparedLayer> dx11mod$preparedLayers = new HashMap<>(4);

    @WrapMethod(method = "add")
    private void dx11mod$add(SingleQuadParticle.Layer layer, float x, float y, float z, float qx, float qy, float qz, float qw, float size,
                             float u0, float u1, float v0, float v1, int color, int light, Operation<Void> original) {
        if (!ParticleQuads.enabled()) {
            original.call(layer, x, y, z, qx, qy, qz, qw, size, u0, u1, v0, v1, color, light);
            return;
        }
        QuadParticleRenderState.Storage storage = dx11mod$lastStorage;
        if (layer != dx11mod$lastLayer || storage == null) {
            storage = particles.computeIfAbsent(layer, l -> new QuadParticleRenderState.Storage());
            dx11mod$lastLayer = layer;
            dx11mod$lastStorage = storage;
        }
        storage.add(x, y, z, qx, qy, qz, qw, size, u0, u1, v0, v1, color, light);
        particleCount++;
    }

    @WrapMethod(method = "prepare")
    private QuadParticleRenderState.PreparedBuffers dx11mod$prepare(ParticleFeatureRenderer.ParticleBufferCache cache,
                                                                    Operation<QuadParticleRenderState.PreparedBuffers> original) {
        if ((Object) this.getClass() != QuadParticleRenderState.class || !ParticleQuads.enabled()) {
            return original.call(cache);
        }
        return ParticleQuads.prepare(particles, particleCount, cache, dx11mod$preparedLayers);
    }
}
