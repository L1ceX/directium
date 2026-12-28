package dev.dx11mod.mixin;

import dev.dx11mod.StaticModels;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.indigo.renderer.render.TerrainRenderContext", remap = false)
public abstract class IndigoTerrainModelMixin {
    @ModifyVariable(method = "bufferModel", at = @At("HEAD"), argsOnly = true, ordinal = 0, remap = false, require = 0)
    private BlockStateModel dx11mod$staticModel(BlockStateModel model, BlockStateModel original, BlockState state, BlockPos pos) {
        return StaticModels.ACTIVE ? StaticModels.at(model, pos) : model;
    }
}
