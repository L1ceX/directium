package dev.dx11mod.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.platform.NativeImage;
import dev.dx11mod.SpriteActivity;
import dev.dx11mod.SpriteAlpha;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SpriteContents.class)
public abstract class SpriteContentsMixin implements SpriteActivity.Tracked, SpriteAlpha.Tracked {
    @Shadow @Final private SpriteContents.@Nullable AnimatedTexture animatedTexture;
    @Shadow @Final private NativeImage originalImage;
    @Shadow private NativeImage[] byMipLevel;

    @Unique
    private volatile long dx11mod$active;
    @Unique
    private boolean dx11mod$opaque;

    @Inject(method = "<init>(Lnet/minecraft/resources/Identifier;Lnet/minecraft/client/resources/metadata/animation/FrameSize;Lcom/mojang/blaze3d/platform/NativeImage;Ljava/util/Optional;Ljava/util/List;Ljava/util/Optional;)V",
            at = @At("RETURN"), require = 0)
    private void dx11mod$scanOpaque(CallbackInfo ci) {
        dx11mod$opaque = SpriteAlpha.scanOpaque(originalImage);
    }

    @Override
    public boolean dx11mod$isOpaque() {
        return dx11mod$opaque;
    }

    @Override
    public NativeImage[] dx11mod$mipLevels() {
        return byMipLevel;
    }

    @Override
    public NativeImage dx11mod$originalImage() {
        return originalImage;
    }

    @Override
    public boolean dx11mod$isAnimated() {
        return animatedTexture != null;
    }

    @Override
    public long dx11mod$activeFrame() {
        return dx11mod$active;
    }

    @Override
    public void dx11mod$setActiveFrame(long frame) {
        dx11mod$active = frame;
    }

    @Inject(method = "createAnimationState", at = @At("RETURN"), require = 0)
    private void dx11mod$track(GpuBufferSlice ubo, int size, CallbackInfoReturnable<SpriteContents.AnimationState> cir) {
        SpriteActivity.registerAnimation(cir.getReturnValue(), (SpriteContents) (Object) this);
    }
}
