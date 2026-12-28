package dev.dx11mod.mixin;

import dev.dx11mod.backend.SectionRecords;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCacheMixin {
    @Unique private int dx11mod$lastCenterX = Integer.MIN_VALUE;
    @Unique private int dx11mod$lastCenterZ = Integer.MIN_VALUE;
    @Unique private int dx11mod$lastRadius = 16;

    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void dx11mod$onInit(CallbackInfo ci) {
        dx11mod$lastCenterX = Integer.MIN_VALUE;
        dx11mod$lastCenterZ = Integer.MIN_VALUE;
        SectionRecords.invalidateAllNeighborColumns();
    }

    @Inject(method = "replaceWithPacketData", at = @At("RETURN"), require = 0)
    private void dx11mod$onReplaceChunk(int x, int z,
                                        net.minecraft.network.FriendlyByteBuf buf,
                                        java.util.Map<?, ?> heightmaps,
                                        java.util.function.Consumer<?> blockEntities,
                                        CallbackInfoReturnable<LevelChunk> cir) {
        if (cir.getReturnValue() != null) {
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.nbInvChunk.increment();
            SectionRecords.invalidateNeighborRingMonotonic(x, z, true);
        }
    }

    @Inject(method = "drop", at = @At("RETURN"), require = 0)
    private void dx11mod$onDropChunk(ChunkPos pos, CallbackInfo ci) {
        if (pos != null) {
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.nbInvChunk.increment();
            SectionRecords.invalidateNeighborRingMonotonic(pos.x, pos.z, false);
        } else {
            SectionRecords.invalidateAllNeighborColumns();
        }
    }

    @Inject(method = "updateViewCenter", at = @At("RETURN"), require = 0)
    private void dx11mod$onUpdateViewCenter(int x, int z, CallbackInfo ci) {
        int ox = dx11mod$lastCenterX;
        int oz = dx11mod$lastCenterZ;
        dx11mod$lastCenterX = x;
        dx11mod$lastCenterZ = z;
        if (ox == Integer.MIN_VALUE) {
            SectionRecords.invalidateAllNeighborColumns();
        } else {
            SectionRecords.invalidateNeighborCenterShift(ox, oz, x, z, dx11mod$lastRadius);
        }
    }

    @Inject(method = "updateViewRadius", at = @At("RETURN"), require = 0)
    private void dx11mod$onUpdateViewRadius(int viewDistance, CallbackInfo ci) {
        dx11mod$lastRadius = Math.max(2, viewDistance) + 3;
        SectionRecords.invalidateAllNeighborColumns();
    }
}
