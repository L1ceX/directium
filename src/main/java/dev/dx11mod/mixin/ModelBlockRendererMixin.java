package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.dx11mod.LeafCull;
import dev.dx11mod.SpriteActivity;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelBlockRenderer.class)
public abstract class ModelBlockRendererMixin {
    @ModifyReturnValue(method = "shouldRenderFace", at = @At("RETURN"))
    private static boolean dx11mod$cullInteriorLeaves(boolean original, BlockAndTintGetter level, BlockState state,
                                                      boolean checkSides, Direction face, BlockPos neighborPos) {
        if (!original) return false;
        if (checkSides && LeafCull.ENABLED && state.getBlock() instanceof LeavesBlock
                && LeafCull.shouldCullLeafFace(level, state, face, neighborPos)) {
            return false;
        }
        return true;
    }

    @Inject(method = "putQuadData", at = @At("HEAD"))
    private void dx11mod$quadSprite(BlockAndTintGetter level, BlockState state, BlockPos pos, VertexConsumer consumer, PoseStack.Pose pose,
                                    BakedQuad quad, ModelBlockRenderer.CommonRenderStorage storage, int light,
                                    CallbackInfo ci) {
        SpriteActivity.used(quad.sprite());
    }

    @Unique
    private static final ThreadLocal<ModelBlockRenderer.AmbientOcclusionRenderStorage> DX11MOD$AO_STORAGE =
            ThreadLocal.withInitial(ModelBlockRenderer.AmbientOcclusionRenderStorage::new);
    @Unique
    private static final ThreadLocal<ModelBlockRenderer.CommonRenderStorage> DX11MOD$FLAT_STORAGE =
            ThreadLocal.withInitial(ModelBlockRenderer.CommonRenderStorage::new);

    @WrapOperation(method = "tesselateWithAO", at = @At(value = "NEW", target = "()Lnet/minecraft/client/renderer/block/ModelBlockRenderer$AmbientOcclusionRenderStorage;"), require = 0)
    private ModelBlockRenderer.AmbientOcclusionRenderStorage dx11mod$reuseAoStorage(
            Operation<ModelBlockRenderer.AmbientOcclusionRenderStorage> original) {
        ModelBlockRenderer.AmbientOcclusionRenderStorage storage = DX11MOD$AO_STORAGE.get();
        storage.tintCacheIndex = -1;
        return storage;
    }

    @WrapOperation(method = "tesselateWithoutAO", at = @At(value = "NEW", target = "()Lnet/minecraft/client/renderer/block/ModelBlockRenderer$CommonRenderStorage;"), require = 0)
    private ModelBlockRenderer.CommonRenderStorage dx11mod$reuseFlatStorage(
            Operation<ModelBlockRenderer.CommonRenderStorage> original) {
        ModelBlockRenderer.CommonRenderStorage storage = DX11MOD$FLAT_STORAGE.get();
        storage.tintCacheIndex = -1;
        return storage;
    }
}
