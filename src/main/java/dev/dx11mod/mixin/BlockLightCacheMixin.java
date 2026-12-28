package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.dx11mod.MeshCaches;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = "net.minecraft.client.renderer.block.ModelBlockRenderer$Cache")
public abstract class BlockLightCacheMixin {
    @Shadow private boolean enabled;

    @WrapMethod(method = "getLightColor")
    private int dx11mod$cachedLight(BlockState state, BlockAndTintGetter level, BlockPos pos, Operation<Integer> original) {
        if (!enabled || !(level instanceof MeshCaches.Region region)) return original.call(state, level, pos);
        MeshCaches.Caches caches = region.dx11mod$caches();
        int i = caches == null ? -1 : region.dx11mod$index(pos.getX(), pos.getY(), pos.getZ());
        if (i < 0) return original.call(state, level, pos);
        int generation = region.dx11mod$generation();
        int light;
        if (caches.lightStamp[i] == generation) {
            light = caches.light[i];
        } else {
            light = LevelRenderer.BrightnessGetter.DEFAULT.packedBrightness(level, pos);
            caches.light[i] = light;
            caches.lightStamp[i] = generation;
        }
        return MeshCaches.withEmission(light, state, level, pos);
    }

    @WrapMethod(method = "getShadeBrightness")
    private float dx11mod$cachedShade(BlockState state, BlockAndTintGetter level, BlockPos pos, Operation<Float> original) {
        if (!enabled || !(level instanceof MeshCaches.Region region)) return original.call(state, level, pos);
        MeshCaches.Caches caches = region.dx11mod$caches();
        int i = caches == null ? -1 : region.dx11mod$index(pos.getX(), pos.getY(), pos.getZ());
        if (i < 0) return original.call(state, level, pos);
        int generation = region.dx11mod$generation();
        if (caches.shadeStamp[i] == generation) return caches.shade[i];
        float shade = state.getShadeBrightness(level, pos);
        caches.shade[i] = shade;
        caches.shadeStamp[i] = generation;
        return shade;
    }
}
