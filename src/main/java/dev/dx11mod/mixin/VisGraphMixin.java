package dev.dx11mod.mixin;

import dev.dx11mod.FastVisibility;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;
import java.util.BitSet;

@Mixin(VisGraph.class)
public abstract class VisGraphMixin {
    @Shadow @Final private static int[] INDEX_OF_EDGES;
    @Shadow private int empty;

    @Unique private static final int DX11MOD$WEST_BIT = 1 << Direction.WEST.ordinal();
    @Unique private static final int DX11MOD$EAST_BIT = 1 << Direction.EAST.ordinal();
    @Unique private static final int DX11MOD$NORTH_BIT = 1 << Direction.NORTH.ordinal();
    @Unique private static final int DX11MOD$SOUTH_BIT = 1 << Direction.SOUTH.ordinal();
    @Unique private static final int DX11MOD$DOWN_BIT = 1 << Direction.DOWN.ordinal();
    @Unique private static final int DX11MOD$UP_BIT = 1 << Direction.UP.ordinal();
    @Unique private static final ThreadLocal<int[]> DX11MOD$QUEUE = ThreadLocal.withInitial(() -> new int[4096]);
    @Unique private static final ThreadLocal<long[]> DX11MOD$WORDS_POOL = new ThreadLocal<>();
    @Unique private static final BitSet DX11MOD$DUMMY_BITSET = new BitSet(0);

    @Unique private long[] dx11mod$words;

    @Redirect(method = "<init>", at = @At(value = "NEW", target = "(I)Ljava/util/BitSet;"), require = 0)
    private BitSet dx11mod$skipBitSet(int nbits) {
        return DX11MOD$DUMMY_BITSET;
    }

    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void dx11mod$acquireWords(CallbackInfo ci) {
        long[] words = DX11MOD$WORDS_POOL.get();
        if (words != null) {
            DX11MOD$WORDS_POOL.set(null);
        } else {
            words = new long[64];
        }
        dx11mod$words = words;
    }

    @Unique
    private long[] dx11mod$words() {
        long[] words = dx11mod$words;
        if (words == null) {
            words = new long[64];
            dx11mod$words = words;
        }
        return words;
    }

    @Unique
    private void dx11mod$releaseWords(long[] words) {
        if (words == null) return;
        dx11mod$words = null;
        if (empty < 4096) Arrays.fill(words, 0L);
        if (DX11MOD$WORDS_POOL.get() == null) {
            DX11MOD$WORDS_POOL.set(words);
        }
    }

    @Overwrite
    public void setOpaque(BlockPos pos) {
        int idx = (pos.getX() & 15) | ((pos.getZ() & 15) << 4) | ((pos.getY() & 15) << 8);
        dx11mod$words()[idx >>> 6] |= 1L << idx;
        empty--;
    }

    @Overwrite
    public VisibilitySet resolve() {
        VisibilitySet result = new VisibilitySet();
        FastVisibility fast = (FastVisibility) result;
        long[] words = dx11mod$words;
        if (4096 - empty < 256) {
            result.setAll(true);
            if (words != null && 4096 - empty >= 64) {
                fast.dx11mod$setOccluderBox(dx11mod$computeOccluderBox(words));
            }
            dx11mod$releaseWords(words);
            return result;
        }
        if (empty == 0) {
            result.setAll(false);
            fast.dx11mod$setOccluderBox(dx11mod$packBox(0, 0, 0, 16, 16, 16));
            dx11mod$releaseWords(words);
            return result;
        }
        if (words == null) words = new long[64];
        fast.dx11mod$setOccluderBox(dx11mod$computeOccluderBox(words));
        int[] q = DX11MOD$QUEUE.get();
        for (int start : INDEX_OF_EDGES) {
            if ((words[start >>> 6] & (1L << start)) != 0L) continue;
            words[start >>> 6] |= 1L << start;
            int head = 0, tail = 0;
            q[tail++] = start;
            int faceMask = 0;
            while (head < tail) {
                int cur = q[head++];
                int x = cur & 15, z = (cur >>> 4) & 15, y = cur >>> 8;
                if (x == 0) faceMask |= DX11MOD$WEST_BIT;
                else if (x == 15) faceMask |= DX11MOD$EAST_BIT;
                if (z == 0) faceMask |= DX11MOD$NORTH_BIT;
                else if (z == 15) faceMask |= DX11MOD$SOUTH_BIT;
                if (y == 0) faceMask |= DX11MOD$DOWN_BIT;
                else if (y == 15) faceMask |= DX11MOD$UP_BIT;
                if (faceMask == 0x3F) {
                    result.setAll(true);
                    dx11mod$releaseWords(words);
                    return result;
                }

                if (x > 0) {
                    int n = cur - 1; long m = 1L << n; int w = n >>> 6;
                    if ((words[w] & m) == 0L) { words[w] |= m; q[tail++] = n; }
                }
                if (x < 15) {
                    int n = cur + 1; long m = 1L << n; int w = n >>> 6;
                    if ((words[w] & m) == 0L) { words[w] |= m; q[tail++] = n; }
                }
                if (z > 0) {
                    int n = cur - 16; long m = 1L << n; int w = n >>> 6;
                    if ((words[w] & m) == 0L) { words[w] |= m; q[tail++] = n; }
                }
                if (z < 15) {
                    int n = cur + 16; long m = 1L << n; int w = n >>> 6;
                    if ((words[w] & m) == 0L) { words[w] |= m; q[tail++] = n; }
                }
                if (y > 0) {
                    int n = cur - 256; long m = 1L << n; int w = n >>> 6;
                    if ((words[w] & m) == 0L) { words[w] |= m; q[tail++] = n; }
                }
                if (y < 15) {
                    int n = cur + 256; long m = 1L << n; int w = n >>> 6;
                    if ((words[w] & m) == 0L) { words[w] |= m; q[tail++] = n; }
                }
            }
            fast.dx11mod$addFaceMask(faceMask);
            if (fast.dx11mod$mask() == FastVisibility.ALL_BITS) break;
        }
        dx11mod$releaseWords(words);
        return result;
    }

    @Unique
    private static int dx11mod$packBox(int x0, int y0, int z0, int x1, int y1, int z1) {
        return (1 << 24)
                | (x0 & 15)
                | ((y0 & 15) << 4)
                | ((z0 & 15) << 8)
                | (((x1 - x0 - 1) & 15) << 12)
                | (((y1 - y0 - 1) & 15) << 16)
                | (((z1 - z0 - 1) & 15) << 20);
    }

    @Unique
    private static int dx11mod$computeOccluderBox(long[] words) {
        int curStart = -1, bestStart = 0, bestLen = 0;
        for (int y = 0; y < 16; y++) {
            int base = y << 2;
            boolean full = (words[base] & words[base + 1] & words[base + 2] & words[base + 3]) == -1L;
            if (full) {
                if (curStart < 0) curStart = y;
                int len = y - curStart + 1;
                if (len > bestLen) {
                    bestLen = len;
                    bestStart = curStart;
                }
            } else {
                curStart = -1;
            }
        }
        if (bestLen >= 1) {
            return dx11mod$packBox(0, bestStart, 0, 16, bestStart + bestLen, 16);
        }

        long solid4 = 0L;
        for (int sy = 0; sy < 4; sy++) {
            int yBase = sy << 4;
            for (int sz = 0; sz < 4; sz++) {
                int b = yBase + sz;
                long andY = words[b] & words[b + 4] & words[b + 8] & words[b + 12];
                if (andY == 0L) continue;
                int andYZ = (int) (andY & (andY >>> 16) & (andY >>> 32) & (andY >>> 48)) & 0xFFFF;
                if (andYZ == 0) continue;
                int shift = (sy << 4) | (sz << 2);
                if ((andYZ & 0x000F) == 0x000F) solid4 |= 1L << shift;
                if ((andYZ & 0x00F0) == 0x00F0) solid4 |= 1L << (shift + 1);
                if ((andYZ & 0x0F00) == 0x0F00) solid4 |= 1L << (shift + 2);
                if ((andYZ & 0xF000) == 0xF000) solid4 |= 1L << (shift + 3);
            }
        }
        if (solid4 == 0L) return 0;

        int bestVol = 0, bx0 = 0, by0 = 0, bz0 = 0, bx1 = 0, by1 = 0, bz1 = 0;
        for (int y0 = 0; y0 < 4; y0++) {
            int layerMask = (int) ((solid4 >>> (y0 << 4)) & 0xFFFFL);
            if (layerMask == 0) continue;
            int yMask = 0xFFFF;
            for (int y1 = y0; y1 < 4; y1++) {
                yMask &= (int) ((solid4 >>> (y1 << 4)) & 0xFFFFL);
                if (yMask == 0) break;
                int dy = y1 - y0 + 1;
                if (dy * 16 <= bestVol) continue;
                for (int z0 = 0; z0 < 4; z0++) {
                    int zMask = 0xF;
                    for (int z1 = z0; z1 < 4; z1++) {
                        zMask &= (yMask >>> (z1 << 2)) & 0xF;
                        if (zMask == 0) break;
                        int dz = z1 - z0 + 1;
                        int x0 = 0, dx = 0;
                        if (zMask == 0xF) { x0 = 0; dx = 4; }
                        else if ((zMask & 0x7) == 0x7) { x0 = 0; dx = 3; }
                        else if ((zMask & 0xE) == 0xE) { x0 = 1; dx = 3; }
                        else if ((zMask & 0x3) == 0x3) { x0 = 0; dx = 2; }
                        else if ((zMask & 0x6) == 0x6) { x0 = 1; dx = 2; }
                        else if ((zMask & 0xC) == 0xC) { x0 = 2; dx = 2; }
                        else { x0 = Integer.numberOfTrailingZeros(zMask); dx = 1; }
                        int vol = dx * dy * dz;
                        if (vol > bestVol) {
                            bestVol = vol;
                            bx0 = x0; by0 = y0; bz0 = z0;
                            bx1 = x0 + dx; by1 = y1 + 1; bz1 = z1 + 1;
                        }
                    }
                }
            }
        }
        return bestVol >= 2 ? dx11mod$packBox(bx0 << 2, by0 << 2, bz0 << 2, bx1 << 2, by1 << 2, bz1 << 2) : 0;
    }
}
