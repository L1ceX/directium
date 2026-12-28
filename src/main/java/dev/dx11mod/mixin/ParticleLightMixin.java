package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.dx11mod.ParticleQuads;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(Particle.class)
public abstract class ParticleLightMixin {
    @Shadow @Final protected ClientLevel level;
    @Shadow protected double x;
    @Shadow protected double y;
    @Shadow protected double z;

    @Unique private long dx11mod$lightPos = Long.MIN_VALUE;
    @Unique private long dx11mod$lightTick;
    @Unique private int dx11mod$light;

    @WrapMethod(method = "getLightColor")
    private int dx11mod$cachedLight(float partialTick, Operation<Integer> original) {
        if (!ParticleQuads.enabled()) return original.call(partialTick);
        long pos = BlockPos.asLong(Mth.floor(x), Mth.floor(y), Mth.floor(z));
        long tick = level.getGameTime();
        if (pos == dx11mod$lightPos && tick == dx11mod$lightTick) {
            return dx11mod$light;
        }
        int light = original.call(partialTick);
        dx11mod$lightPos = pos;
        dx11mod$lightTick = tick;
        dx11mod$light = light;
        return light;
    }
}
