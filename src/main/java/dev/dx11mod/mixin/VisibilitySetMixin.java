package dev.dx11mod.mixin;

import dev.dx11mod.FastVisibility;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.BitSet;
import java.util.Set;

@Mixin(VisibilitySet.class)
public abstract class VisibilitySetMixin implements FastVisibility {
    @Unique
    private static final BitSet DX11MOD$DUMMY_BITSET = new BitSet(0);
    @Unique
    private long dx11mod$mask;
    @Unique
    private int dx11mod$occluderBox;

    @Redirect(method = "<init>", at = @At(value = "NEW", target = "(I)Ljava/util/BitSet;"), require = 0)
    private BitSet dx11mod$skipBitSet(int nbits) {
        return DX11MOD$DUMMY_BITSET;
    }

    @Override
    public void dx11mod$addFaceMask(int faceMask) {
        if (faceMask == 0) return;
        long row = faceMask & 0x3FL;
        long m = 0L;
        for (int f = 0; f < 6; f++) {
            if ((faceMask & (1 << f)) != 0) m |= row << (f * 6);
        }
        dx11mod$mask |= m;
    }

    @Override
    public long dx11mod$mask() {
        return dx11mod$mask;
    }

    @Override
    public void dx11mod$setOccluderBox(int packedBox) {
        dx11mod$occluderBox = packedBox;
    }

    @Override
    public int dx11mod$occluderBox() {
        return dx11mod$occluderBox;
    }

    @Overwrite
    public void add(Set<Direction> directions) {
        int faceMask = 0;
        for (Direction d : directions) faceMask |= 1 << d.ordinal();
        dx11mod$addFaceMask(faceMask);
    }

    @Overwrite
    public void set(Direction a, Direction b, boolean visible) {
        int ia = a.ordinal(), ib = b.ordinal();
        long bits = (1L << (ia + ib * 6)) | (1L << (ib + ia * 6));
        if (visible) dx11mod$mask |= bits;
        else dx11mod$mask &= ~bits;
    }

    @Overwrite
    public void setAll(boolean visible) {
        dx11mod$mask = visible ? ALL_BITS : 0L;
    }

    @Overwrite
    public boolean visibilityBetween(Direction a, Direction b) {
        return (dx11mod$mask & (1L << (a.ordinal() + b.ordinal() * 6))) != 0L;
    }
}
