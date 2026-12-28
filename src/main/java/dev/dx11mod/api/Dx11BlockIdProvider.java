package dev.dx11mod.api;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

public interface Dx11BlockIdProvider {
    int blockCode(BlockState state);

    default int fluidCode(FluidState fluid) {
        return blockCode(fluid.createLegacyBlock());
    }
}
