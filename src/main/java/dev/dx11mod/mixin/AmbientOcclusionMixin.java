package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.dx11mod.FastAo;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(targets = "net.minecraft.client.renderer.block.ModelBlockRenderer$AmbientOcclusionRenderStorage")
public abstract class AmbientOcclusionMixin {
    @WrapMethod(method = "calculate")
    private void dx11mod$calculate(BlockAndTintGetter level, BlockState state, BlockPos pos, Direction direction, boolean shade,
                                   Operation<Void> original) {
        if (FastAo.ENABLED && FastAo.calculate((ModelBlockRenderer.AmbientOcclusionRenderStorage) (Object) this, level, state, pos, direction, shade)) {
            return;
        }
        original.call(level, state, pos, direction, shade);
    }
}
