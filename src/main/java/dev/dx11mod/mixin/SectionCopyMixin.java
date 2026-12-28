package dev.dx11mod.mixin;

import dev.dx11mod.SectionSnapshots;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionCopy")
public abstract class SectionCopyMixin {
    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/PalettedContainer;copy()Lnet/minecraft/world/level/chunk/PalettedContainer;"), require = 0)
    private PalettedContainer<BlockState> dx11mod$snapshotStates(PalettedContainer<BlockState> states) {
        return SectionSnapshots.copy(states);
    }
}
