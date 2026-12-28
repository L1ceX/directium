package dev.dx11mod.mixin;

import dev.dx11mod.FastVisibility;
import dev.dx11mod.SectionSprites;
import dev.dx11mod.backend.SectionRecords;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompiledSectionMesh.class)
public abstract class CompiledSectionMeshMixin implements SectionSprites, SectionRecords.Versioned, FastVisibility.MeshVisibility {
    @Shadow @Final private VisibilitySet visibilitySet;
    @Unique
    private SpriteContents[] dx11mod$sprites;
    @Unique
    private int dx11mod$version;
    @Unique
    private volatile SectionRecords.Holder dx11mod$owner;
    @Unique
    private boolean dx11mod$hasBlockEntities;

    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void dx11mod$copySprites(TranslucencyPointOfView pointOfView, SectionCompiler.Results results, CallbackInfo ci) {
        dx11mod$sprites = ((SectionSprites) (Object) results).dx11mod$sprites();
        if (!((CompiledSectionMesh) (Object) this).getRenderableBlockEntities().isEmpty()) {
            dx11mod$hasBlockEntities = true;
            SectionRecords.BE_MESH_COUNT.incrementAndGet();
        }
    }

    @Inject(method = {"uploadMeshLayer", "uploadLayerIndexBuffer", "close"}, at = @At("HEAD"), require = 0)
    private void dx11mod$bumpVersionBefore(CallbackInfo ci) {
        dx11mod$version++;
        SectionRecords.Holder owner = dx11mod$owner;
        if (owner != null) {
            owner.dx11mod$bumpLocalEpoch();
            SectionRecords.bumpMeshEpoch();
        }
    }

    @Inject(method = "close", at = @At("HEAD"), require = 0)
    private void dx11mod$untrackBlockEntities(CallbackInfo ci) {
        if (dx11mod$hasBlockEntities) {
            dx11mod$hasBlockEntities = false;
            SectionRecords.BE_MESH_COUNT.updateAndGet(v -> v > 0 ? v - 1 : 0);
        }
    }

    @Inject(method = {"uploadMeshLayer", "uploadLayerIndexBuffer", "close"}, at = @At("RETURN"), require = 0)
    private void dx11mod$bumpVersionAfter(CallbackInfo ci) {
        dx11mod$version++;
        SectionRecords.Holder owner = dx11mod$owner;
        if (owner != null) {
            owner.dx11mod$bumpLocalEpoch();
            SectionRecords.bumpMeshEpoch();
        }
    }

    @Override
    public int dx11mod$meshVersion() {
        return dx11mod$version;
    }

    @Override
    public void dx11mod$setOwner(SectionRecords.Holder owner) {
        dx11mod$owner = owner;
    }

    @Override
    public SpriteContents[] dx11mod$sprites() {
        return dx11mod$sprites;
    }

    @Override
    public void dx11mod$setSprites(SpriteContents[] sprites) {
        dx11mod$sprites = sprites;
    }

    @Override
    public long dx11mod$visibilityMask() {
        return ((FastVisibility) (Object) visibilitySet).dx11mod$mask();
    }

    @Override
    public int dx11mod$occluderBox() {
        return ((FastVisibility) (Object) visibilitySet).dx11mod$occluderBox();
    }
}
