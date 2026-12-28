package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.dx11mod.TintSamples;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @Unique private boolean dx11mod$inAnimateTick;
    @Unique private final Biome[] dx11mod$ambientBiomes = new Biome[4];
    @Unique private final EnvironmentAttribute<?>[] dx11mod$ambientAttrs = new EnvironmentAttribute<?>[4];
    @Unique private final Object[] dx11mod$ambientParticles = new Object[4];
    @Unique private int dx11mod$ambientCount;

    @WrapMethod(method = "calculateBlockTint")
    private int dx11mod$calculateBlockTint(BlockPos pos, ColorResolver resolver, Operation<Integer> original) {
        if (!TintSamples.ENABLED) return original.call(pos, resolver);
        int radius = Minecraft.getInstance().options.biomeBlendRadius().get();
        if (radius == 0) return original.call(pos, resolver);
        return TintSamples.blend((ClientLevel) (Object) this, pos, resolver, radius);
    }

    @Inject(method = "onChunkLoaded", at = @At("HEAD"), require = 0)
    private void dx11mod$onChunkLoaded(ChunkPos chunkPos, CallbackInfo ci) {
        TintSamples.chunkLoaded(chunkPos.x, chunkPos.z);
    }

    @Inject(method = "clearTintCaches", at = @At("HEAD"), require = 0)
    private void dx11mod$clearTintCaches(CallbackInfo ci) {
        TintSamples.clearAll();
    }

    @Inject(method = "animateTick", at = @At("HEAD"), require = 0)
    private void dx11mod$beginAnimateTick(int posX, int posY, int posZ, CallbackInfo ci) {
        dx11mod$inAnimateTick = true;
        dx11mod$ambientCount = 0;
    }

    @Inject(method = "animateTick", at = @At("RETURN"), require = 0)
    private void dx11mod$endAnimateTick(int posX, int posY, int posZ, CallbackInfo ci) {
        dx11mod$inAnimateTick = false;
        int count = dx11mod$ambientCount;
        if (count > 0) {
            Arrays.fill(dx11mod$ambientBiomes, 0, count, null);
            Arrays.fill(dx11mod$ambientAttrs, 0, count, null);
            Arrays.fill(dx11mod$ambientParticles, 0, count, null);
            dx11mod$ambientCount = 0;
        }
    }

    @WrapOperation(method = "doAnimateTick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/attribute/EnvironmentAttributeSystem;getValue(Lnet/minecraft/world/attribute/EnvironmentAttribute;Lnet/minecraft/core/BlockPos;)Ljava/lang/Object;"),
            require = 0)
    private Object dx11mod$fastAmbientParticles(EnvironmentAttributeSystem system, EnvironmentAttribute<?> attr, BlockPos pos,
                                                Operation<Object> original) {
        if (!dx11mod$inAnimateTick) {
            return original.call(system, attr, pos);
        }
        BiomeManager biomeManager = ((ClientLevel) (Object) this).getBiomeManager();
        Biome biome = biomeManager.getNoiseBiomeAtQuart(pos.getX() >> 2, pos.getY() >> 2, pos.getZ() >> 2).value();
        int count = dx11mod$ambientCount;
        for (int i = 0; i < count; i++) {
            if (dx11mod$ambientBiomes[i] == biome && dx11mod$ambientAttrs[i] == attr) {
                return dx11mod$ambientParticles[i];
            }
        }
        Object value = original.call(system, attr, pos);
        if (value instanceof List<?> list && list.isEmpty()) {
            value = Collections.emptyList();
        }
        int slot = count < 4 ? count : 3;
        dx11mod$ambientBiomes[slot] = biome;
        dx11mod$ambientAttrs[slot] = attr;
        dx11mod$ambientParticles[slot] = value;
        if (count < 4) dx11mod$ambientCount = count + 1;
        return value;
    }
}
