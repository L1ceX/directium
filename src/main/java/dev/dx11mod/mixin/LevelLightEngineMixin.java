package dev.dx11mod.mixin;

import dev.dx11mod.backend.SectionRecords;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelLightEngine.class)
public abstract class LevelLightEngineMixin {
    @Shadow @Final protected LevelHeightAccessor levelHeightAccessor;

    @Inject(method = "setLightEnabled", at = @At("RETURN"), require = 0)
    private void dx11mod$onSetLightEnabled(ChunkPos chunkPos, boolean enabled, CallbackInfo ci) {
        if (levelHeightAccessor instanceof ClientLevel) {
            if (chunkPos != null) {
                if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.nbInvLight.increment();
                SectionRecords.invalidateNeighborRingMonotonic(chunkPos.x, chunkPos.z, enabled);
            } else {
                SectionRecords.invalidateAllNeighborColumns();
            }
        }
    }
}
