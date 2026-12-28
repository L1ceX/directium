package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.dx11mod.backend.SectionRecords;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.atomic.AtomicReference;

@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection")
public abstract class RenderSectionMixin implements SectionRecords.Holder {
    @Shadow @Final public AtomicReference<SectionMesh> sectionMesh;
    @Shadow public abstract long getSectionNode();

    @Unique private Object dx11mod$terrainRecord;
    @Unique private volatile int dx11mod$localEpoch = 2;

    @Inject(method = "reset", at = @At("HEAD"), require = 0)
    private void dx11mod$onResetHead(CallbackInfo ci) {
        dx11mod$bumpLocalEpoch();
        SectionMesh cur = sectionMesh.get();
        if (cur instanceof SectionRecords.Versioned prev) {
            prev.dx11mod$setOwner(null);
        }
        SectionRecords.bumpMeshEpoch();
    }

    @Inject(method = "reset", at = @At("RETURN"), require = 0)
    private void dx11mod$onResetReturn(CallbackInfo ci) {
        dx11mod$bumpLocalEpoch();
        SectionRecords.bumpMeshEpoch();
    }

    @Inject(method = "setSectionNode", at = @At("HEAD"), require = 0)
    private void dx11mod$onSetSectionNode(long sectionNode, CallbackInfo ci) {
        synchronized (SectionRecords.LOCAL_EPOCH_LOCK) {
            dx11mod$localEpoch += 2;
        }
        SectionRecords.bumpMeshEpoch();
    }

    @WrapMethod(method = "hasAllNeighbors", require = 0)
    private boolean dx11mod$cachedHasAllNeighbors(Operation<Boolean> original) {
        if (dev.dx11mod.DeepProfile.ENABLED) {
            long totalT0 = System.nanoTime();
            try {
                long node = getSectionNode();
                int cx = SectionPos.x(node);
                int cz = SectionPos.z(node);
                if (!SectionRecords.isCacheableChunkCoord(cx, cz)) {
                    dev.dx11mod.DeepProfile.nbMissRange.increment();
                    return original.call();
                }
                int slot = SectionRecords.neighborColumnSlot(cx, cz);
                long raw = SectionRecords.readNeighborColumnRaw(slot);
                int hit = SectionRecords.matchNeighborColumn(raw, cx, cz);
                if (hit != 0) {
                    dev.dx11mod.DeepProfile.nbHits.increment();
                    return hit == 1;
                }
                if ((raw & 3L) == 0L) dev.dx11mod.DeepProfile.nbMissEmpty.increment();
                else dev.dx11mod.DeepProfile.nbMissCoord.increment();
                long t0 = System.nanoTime();
                boolean res = original.call();
                dev.dx11mod.DeepProfile.nbMissNs.add(System.nanoTime() - t0);
                SectionRecords.storeNeighborColumn(slot, raw, cx, cz, res);
                return res;
            } finally {
                dev.dx11mod.DeepProfile.nbTotalNs.add(System.nanoTime() - totalT0);
            }
        }
        long node = getSectionNode();
        int cx = SectionPos.x(node);
        int cz = SectionPos.z(node);
        if (!SectionRecords.isCacheableChunkCoord(cx, cz)) {
            return original.call();
        }
        int slot = SectionRecords.neighborColumnSlot(cx, cz);
        long raw = SectionRecords.readNeighborColumnRaw(slot);
        int hit = SectionRecords.matchNeighborColumn(raw, cx, cz);
        if (hit != 0) {
            return hit == 1;
        }
        boolean res = original.call();
        SectionRecords.storeNeighborColumn(slot, raw, cx, cz, res);
        return res;
    }

    @Inject(method = "setSectionMesh", at = @At("HEAD"), require = 0)
    private void dx11mod$onSetMeshHead(SectionMesh mesh, CallbackInfo ci) {
        dx11mod$bumpLocalEpoch();
        if (mesh instanceof SectionRecords.Versioned next) {
            next.dx11mod$setOwner(this);
        }
        SectionMesh cur = sectionMesh.get();
        if (cur != mesh && cur instanceof SectionRecords.Versioned prev) {
            prev.dx11mod$setOwner(null);
        }
        SectionRecords.bumpMeshEpoch();
    }

    @Inject(method = "setSectionMesh", at = @At("RETURN"), require = 0)
    private void dx11mod$onSetMeshReturn(SectionMesh mesh, CallbackInfo ci) {
        dx11mod$bumpLocalEpoch();
        SectionRecords.bumpMeshEpoch();
    }

    @Override
    public Object dx11mod$terrainRecord() {
        return dx11mod$terrainRecord;
    }

    @Override
    public void dx11mod$setTerrainRecord(Object record) {
        dx11mod$terrainRecord = record;
    }

    @Override
    public int dx11mod$localEpoch() {
        return dx11mod$localEpoch;
    }

    @Override
    public void dx11mod$bumpLocalEpoch() {
        synchronized (SectionRecords.LOCAL_EPOCH_LOCK) {
            dx11mod$localEpoch++;
        }
    }
}
