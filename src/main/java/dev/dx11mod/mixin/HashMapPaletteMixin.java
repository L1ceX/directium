package dev.dx11mod.mixin;

import dev.dx11mod.SectionSnapshots;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.Palette;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(HashMapPalette.class)
public abstract class HashMapPaletteMixin<T> {
    @Inject(method = "copy", at = @At("HEAD"), cancellable = true, require = 0)
    @SuppressWarnings("unchecked")
    private void dx11mod$frozenCopy(CallbackInfoReturnable<Palette<T>> cir) {
        if (SectionSnapshots.snapshotting()) cir.setReturnValue(new SectionSnapshots.FrozenPalette<>((Palette<T>) (Object) this));
    }
}
