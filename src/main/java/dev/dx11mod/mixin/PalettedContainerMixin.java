package dev.dx11mod.mixin;

import dev.dx11mod.SectionSnapshots;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PalettedContainer.class)
public abstract class PalettedContainerMixin<T> implements SectionSnapshots.Cacheable<T> {
    @Shadow
    public abstract PalettedContainer<T> copy();

    @Unique
    private volatile @Nullable PalettedContainer<T> dx11mod$cachedSnapshot;

    @Override
    public PalettedContainer<T> dx11mod$cachedCopy() {
        PalettedContainer<T> cached = dx11mod$cachedSnapshot;
        if (cached != null) return cached;
        PalettedContainer<T> snap = copy();
        dx11mod$cachedSnapshot = snap;
        return snap;
    }

    @Inject(method = "acquire", at = @At("HEAD"), require = 0)
    private void dx11mod$invAcquire(CallbackInfo ci) {
        if (dx11mod$cachedSnapshot != null) dx11mod$cachedSnapshot = null;
    }

    @Inject(method = "set(ILjava/lang/Object;)V", at = @At("HEAD"), require = 0)
    private void dx11mod$invSet(int index, T value, CallbackInfo ci) {
        if (dx11mod$cachedSnapshot != null) dx11mod$cachedSnapshot = null;
    }

    @Inject(method = "getAndSet(ILjava/lang/Object;)Ljava/lang/Object;", at = @At("HEAD"), require = 0)
    private void dx11mod$invGetAndSet(int index, T value, CallbackInfoReturnable<T> cir) {
        if (dx11mod$cachedSnapshot != null) dx11mod$cachedSnapshot = null;
    }

    @Inject(method = "read", at = @At("HEAD"), require = 0)
    private void dx11mod$invRead(FriendlyByteBuf buf, CallbackInfo ci) {
        if (dx11mod$cachedSnapshot != null) dx11mod$cachedSnapshot = null;
    }

    @Inject(method = "onResize", at = @At("HEAD"), require = 0)
    private void dx11mod$invResize(int bits, T value, CallbackInfoReturnable<Integer> cir) {
        if (dx11mod$cachedSnapshot != null) dx11mod$cachedSnapshot = null;
    }
}
