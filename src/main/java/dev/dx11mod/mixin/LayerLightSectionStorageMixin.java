package dev.dx11mod.mixin;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.atomic.AtomicLongArray;

@Mixin(LayerLightSectionStorage.class)
public abstract class LayerLightSectionStorageMixin {
    @Shadow @Final private LongSet columnsWithSources;

    @Unique private static final int DX11MOD$COL_MASK = 127;
    @Unique private final AtomicLongArray dx11mod$enabledCols = new AtomicLongArray(16384);
    @Unique private volatile boolean dx11mod$overflowed;

    @Inject(method = "setLightEnabled", at = @At("RETURN"), require = 0)
    private void dx11mod$trackLightEnabled(long columnPos, boolean enabled, CallbackInfo ci) {
        long key = (columnPos & ~0xFFFFFL) | 1L;
        int slot = ((SectionPos.x(columnPos) & DX11MOD$COL_MASK) << 7) | (SectionPos.z(columnPos) & DX11MOD$COL_MASK);
        if (enabled) {
            long prev = dx11mod$enabledCols.get(slot);
            if (prev == 0L || prev == key) {
                dx11mod$enabledCols.set(slot, key);
            } else {
                dx11mod$overflowed = true;
            }
        } else {
            if (dx11mod$enabledCols.get(slot) == key) {
                dx11mod$enabledCols.set(slot, 0L);
            }
            if (dx11mod$overflowed && columnsWithSources.isEmpty()) {
                dx11mod$overflowed = false;
            }
        }
    }

    @Redirect(method = {"lightOnInColumn", "lightOnInSection"},
            at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/LongSet;contains(J)Z"),
            require = 0)
    private boolean dx11mod$fastLightOnContains(LongSet set, long columnPos) {
        long key = (columnPos & ~0xFFFFFL) | 1L;
        int slot = ((SectionPos.x(columnPos) & DX11MOD$COL_MASK) << 7) | (SectionPos.z(columnPos) & DX11MOD$COL_MASK);
        long cached = dx11mod$enabledCols.get(slot);
        if (cached == key) return true;
        if (!dx11mod$overflowed) return false;
        return set.contains(columnPos);
    }
}
