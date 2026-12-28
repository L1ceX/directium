package dev.dx11mod.mixin;

import dev.dx11mod.CutoutDowngrade;
import dev.dx11mod.LeafCull;
import dev.dx11mod.api.Dx11ModApi;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.indigo.renderer.render.BlockRenderInfo", remap = false)
public abstract class IndigoBlockRenderInfoMixin {
    @Shadow(remap = false) public BlockAndTintGetter blockView;
    @Shadow(remap = false) public BlockPos blockPos;
    @Shadow(remap = false) public BlockState blockState;
    @Shadow(remap = false) private BlockPos.MutableBlockPos searchPos;
    @Shadow(remap = false) private boolean enableCulling;

    @Inject(method = "shouldDrawSide", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void dx11mod$cullInteriorLeaves(Direction face, CallbackInfoReturnable<Boolean> cir) {
        if (face != null && enableCulling && LeafCull.ENABLED && blockState.getBlock() instanceof LeavesBlock) {
            searchPos.setWithOffset(blockPos, face);
            if (LeafCull.shouldCullLeafFace(blockView, blockState, face, searchPos)) {
                cir.setReturnValue(false);
            }
        }
    }

    @Inject(method = "effectiveRenderLayer", at = @At("RETURN"), cancellable = true, remap = false, require = 0)
    private void dx11mod$downgradeCutout(ChunkSectionLayer quadLayer, CallbackInfoReturnable<ChunkSectionLayer> cir) {
        boolean opaque = CutoutDowngrade.consumeIndigoOpaqueSprite();
        if (opaque && cir.getReturnValue() == ChunkSectionLayer.CUTOUT
                && CutoutDowngrade.ENABLED
                && Dx11ModApi.blockIdProvider() == null) {
            cir.setReturnValue(ChunkSectionLayer.SOLID);
        }
    }
}
