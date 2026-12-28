package dev.dx11mod;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

public final class TintSamples {
    public static volatile boolean ENABLED = !"false".equals(System.getProperty("dx11mod.fastTint"));

    public static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.fastTint"));
        clearAll();
    }

    private static final int BITS = 14, SIZE = 1 << BITS, MASK = SIZE - 1;
    private static final int EPOCH_SLOTS = 1 << 12;
    private static final AtomicIntegerArray CHUNK_EPOCH = new AtomicIntegerArray(EPOCH_SLOTS);
    private static final AtomicInteger GENERATION = new AtomicInteger();

    private static final ThreadLocal<TintSamples> CACHE = ThreadLocal.withInitial(TintSamples::new);

    private final long[] keys = new long[SIZE];
    private final ColorResolver[] resolvers = new ColorResolver[SIZE];
    private final int[] colors = new int[SIZE];
    private final int[] epochs = new int[SIZE];
    private java.lang.ref.WeakReference<Level> levelRef;
    private int generation = -1;

    private TintSamples() {
        for (int i = 0; i < grids.length; i++) grids[i] = new Grid();
    }

    private static int epochSlot(int chunkX, int chunkZ) {
        int h = chunkX * 0x9E3779B1 ^ chunkZ * 0x85EBCA77;
        return (h ^ (h >>> 15)) & (EPOCH_SLOTS - 1);
    }

    public static void chunkLoaded(int chunkX, int chunkZ) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) CHUNK_EPOCH.incrementAndGet(epochSlot(chunkX + dx, chunkZ + dz));
        }
    }

    public static void clearAll() {
        GENERATION.incrementAndGet();
    }

    private static TintSamples cacheFor(Level level) {
        TintSamples cache = CACHE.get();
        int gen = GENERATION.get();
        Level cachedLevel = cache.levelRef != null ? cache.levelRef.get() : null;
        if (cachedLevel != level || cache.generation != gen) {
            java.util.Arrays.fill(cache.resolvers, null);
            java.util.Arrays.fill(cache.quartBiomes, null);
            cache.lastGrid = null;
            for (Grid g : cache.grids) g.key = -1;
            cache.levelRef = new java.lang.ref.WeakReference<>(level);
            cache.fiddleManagerRef = null;
            cache.generation = gen;
        }
        return cache;
    }

    private static final class Grid {
        ColorResolver resolver;
        int y, minX, minZ, radius, key = -1, stamp;
        int hits;
        boolean baked;
        int[] r = new int[0], g = new int[0], b = new int[0], stamps = new int[0];
        final int[] bakedColors = new int[256];
    }

    private final Grid[] grids = new Grid[16];
    private Grid lastGrid;
    private int nextGrid;
    private int[] sepR = new int[0], sepG = new int[0], sepB = new int[0];

    public static int blendInLayer(Level level, ColorResolver resolver, int radius, int x, int y, int z, int key) {
        TintSamples cache = cacheFor(level);
        int minX = x & ~15, minZ = z & ~15;
        Grid grid = cache.lastGrid;
        if (grid == null || grid.resolver != resolver || grid.key != key || grid.y != y
                || grid.minX != minX || grid.minZ != minZ || grid.radius != radius) {
            grid = null;
            for (Grid candidate : cache.grids) {
                if (candidate.resolver == resolver && candidate.key == key && candidate.y == y && candidate.minX == minX
                        && candidate.minZ == minZ && candidate.radius == radius) {
                    grid = candidate;
                    break;
                }
            }
            int w = 16 + 2 * radius;
            if (grid == null) {
                grid = cache.grids[cache.nextGrid];
                cache.nextGrid = (cache.nextGrid + 1) % cache.grids.length;
                grid.resolver = resolver;
                grid.key = key;
                grid.y = y;
                grid.minX = minX;
                grid.minZ = minZ;
                grid.radius = radius;
                grid.hits = 0;
                grid.baked = false;
                if (grid.stamps.length < w * w) {
                    grid.r = new int[w * w];
                    grid.g = new int[w * w];
                    grid.b = new int[w * w];
                    grid.stamps = new int[w * w];
                    grid.stamp = 0;
                }
                grid.stamp++;
            }
            cache.lastGrid = grid;
        }
        int lx = x - minX, lz = z - minZ;
        if (grid.baked) {
            return grid.bakedColors[(lz << 4) | lx];
        }
        if (grid.hits >= 2) {
            cache.bakeLayer(level, grid);
            return grid.bakedColors[(lz << 4) | lx];
        }
        grid.hits++;
        int w = 16 + 2 * radius;
        int span = 2 * radius + 1, samples = span * span;
        int stamp = grid.stamp;
        int[] gr = grid.r, gg = grid.g, gb = grid.b, gstamps = grid.stamps;
        int r = 0, g = 0, b = 0;
        for (int dz = 0; dz < span; dz++) {
            int row = (lz + dz) * w + lx;
            int wz = z - radius + dz;
            for (int dx = 0; dx < span; dx++) {
                int i = row + dx;
                if (gstamps[i] != stamp) {
                    int color = cache.sample(level, resolver, x - radius + dx, y, wz);
                    gr[i] = (color & 0xFF0000) >> 16;
                    gg[i] = (color & 0xFF00) >> 8;
                    gb[i] = color & 0xFF;
                    gstamps[i] = stamp;
                }
                r += gr[i];
                g += gg[i];
                b += gb[i];
            }
        }
        return (r / samples & 0xFF) << 16 | (g / samples & 0xFF) << 8 | b / samples & 0xFF;
    }

    private void bakeLayer(Level level, Grid grid) {
        ColorResolver resolver = grid.resolver;
        int radius = grid.radius;
        int y = grid.y;
        int baseX = grid.minX - radius;
        int baseZ = grid.minZ - radius;
        int w = 16 + 2 * radius;
        int span = 2 * radius + 1;
        int samples = span * span;
        int stamp = grid.stamp;
        int[] gr = grid.r, gg = grid.g, gb = grid.b, gstamps = grid.stamps;

        int sepSize = w << 4;
        if (sepR.length < sepSize) {
            sepR = new int[sepSize];
            sepG = new int[sepSize];
            sepB = new int[sepSize];
        }
        int[] rowR = sepR, rowG = sepG, rowB = sepB;

        for (int rz = 0; rz < w; rz++) {
            int row = rz * w;
            int wz = baseZ + rz;
            int sr = 0, sg = 0, sb = 0;
            for (int dx = 0; dx < span; dx++) {
                int i = row + dx;
                if (gstamps[i] != stamp) {
                    int color = sample(level, resolver, baseX + dx, y, wz);
                    gr[i] = (color & 0xFF0000) >> 16;
                    gg[i] = (color & 0xFF00) >> 8;
                    gb[i] = color & 0xFF;
                    gstamps[i] = stamp;
                }
                sr += gr[i];
                sg += gg[i];
                sb += gb[i];
            }
            int outRow = rz << 4;
            rowR[outRow] = sr;
            rowG[outRow] = sg;
            rowB[outRow] = sb;
            for (int lx = 1; lx < 16; lx++) {
                int outIdx = row + lx - 1;
                int inIdx = row + lx + span - 1;
                if (gstamps[inIdx] != stamp) {
                    int color = sample(level, resolver, baseX + lx + span - 1, y, wz);
                    gr[inIdx] = (color & 0xFF0000) >> 16;
                    gg[inIdx] = (color & 0xFF00) >> 8;
                    gb[inIdx] = color & 0xFF;
                    gstamps[inIdx] = stamp;
                }
                sr += gr[inIdx] - gr[outIdx];
                sg += gg[inIdx] - gg[outIdx];
                sb += gb[inIdx] - gb[outIdx];
                rowR[outRow + lx] = sr;
                rowG[outRow + lx] = sg;
                rowB[outRow + lx] = sb;
            }
        }

        int[] out = grid.bakedColors;
        for (int lx = 0; lx < 16; lx++) {
            int sr = 0, sg = 0, sb = 0;
            for (int dz = 0; dz < span; dz++) {
                int idx = (dz << 4) + lx;
                sr += rowR[idx];
                sg += rowG[idx];
                sb += rowB[idx];
            }
            out[lx] = (sr / samples & 0xFF) << 16 | (sg / samples & 0xFF) << 8 | sb / samples & 0xFF;
            for (int lz = 1; lz < 16; lz++) {
                int outIdx = ((lz - 1) << 4) + lx;
                int inIdx = ((lz + span - 1) << 4) + lx;
                sr += rowR[inIdx] - rowR[outIdx];
                sg += rowG[inIdx] - rowG[outIdx];
                sb += rowB[inIdx] - rowB[outIdx];
                out[(lz << 4) | lx] = (sr / samples & 0xFF) << 16 | (sg / samples & 0xFF) << 8 | sb / samples & 0xFF;
            }
        }
        grid.baked = true;
    }

    public static int blend(Level level, BlockPos center, ColorResolver resolver, int radius) {
        TintSamples cache = cacheFor(level);
        int samples = (radius * 2 + 1) * (radius * 2 + 1);
        int y = center.getY();
        int r = 0, g = 0, b = 0;
        for (int x = center.getX() - radius; x <= center.getX() + radius; x++) {
            for (int z = center.getZ() - radius; z <= center.getZ() + radius; z++) {
                int color = cache.sample(level, resolver, x, y, z);
                r += (color & 0xFF0000) >> 16;
                g += (color & 0xFF00) >> 8;
                b += color & 0xFF;
            }
        }
        return (r / samples & 0xFF) << 16 | (g / samples & 0xFF) << 8 | b / samples & 0xFF;
    }

    private int sample(Level level, ColorResolver resolver, int x, int y, int z) {
        long key = BlockPos.asLong(x, y, z);
        int epoch = CHUNK_EPOCH.get(epochSlot(x >> 4, z >> 4));
        long h = key * 0x9E3779B97F4A7C15L ^ System.identityHashCode(resolver);
        int i = (int) (h ^ (h >>> 29)) & MASK;
        if (resolvers[i] == resolver && keys[i] == key && epochs[i] == epoch) return colors[i];
        int color = resolver.getColor(biome(level, x, y, z), x, z);
        resolvers[i] = resolver;
        keys[i] = key;
        epochs[i] = epoch;
        colors[i] = color;
        return color;
    }

    private static final int FIDDLE_SLOTS = 1 << 12;
    private final long[] fiddleKeys = new long[FIDDLE_SLOTS];
    private final double[] fiddles = new double[FIDDLE_SLOTS * 3];
    private final boolean[] fiddleSet = new boolean[FIDDLE_SLOTS];
    private long fiddleSeed;
    private java.lang.ref.WeakReference<net.minecraft.world.level.biome.BiomeManager> fiddleManagerRef;
    private static final int QUART_SLOTS = 128;
    private final long[] quartKeys = new long[QUART_SLOTS];
    private final int[] quartEpochs = new int[QUART_SLOTS];
    private final Biome[] quartBiomes = new Biome[QUART_SLOTS];

    private static final boolean FAST_BIOME = !"false".equals(System.getProperty("dx11mod.fastBiome"));

    private Biome biome(Level level, int x, int y, int z) {
        if (!FAST_BIOME) return level.getBiome(new BlockPos(x, y, z)).value();
        net.minecraft.world.level.biome.BiomeManager manager = level.getBiomeManager();
        net.minecraft.world.level.biome.BiomeManager cachedMgr = fiddleManagerRef != null ? fiddleManagerRef.get() : null;
        if (manager != cachedMgr) {
            fiddleManagerRef = new java.lang.ref.WeakReference<>(manager);
            fiddleSeed = manager.biomeZoomSeed;
            java.util.Arrays.fill(fiddleSet, false);
            java.util.Arrays.fill(quartBiomes, null);
        }
        int i = x - 2, j = y - 2, k = z - 2;
        int l = i >> 2, m = j >> 2, n = k >> 2;
        double d = (i & 3) / 4.0, e = (j & 3) / 4.0, f = (k & 3) / 4.0;
        int best = 0;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int p = 0; p < 8; p++) {
            boolean bx = (p & 4) == 0, by = (p & 2) == 0, bz = (p & 1) == 0;
            int q = bx ? l : l + 1, r = by ? m : m + 1, s = bz ? n : n + 1;
            double h = bx ? d : d - 1.0, t = by ? e : e - 1.0, u = bz ? f : f - 1.0;
            int slot = fiddleSlot(q, r, s);
            double distance = net.minecraft.util.Mth.square(u + fiddles[slot + 2]) + net.minecraft.util.Mth.square(t + fiddles[slot + 1])
                    + net.minecraft.util.Mth.square(h + fiddles[slot]);
            if (bestDistance > distance) {
                best = p;
                bestDistance = distance;
            }
        }
        int qx = (best & 4) == 0 ? l : l + 1, qy = (best & 2) == 0 ? m : m + 1, qz = (best & 1) == 0 ? n : n + 1;
        long qKey = BlockPos.asLong(qx, qy, qz);
        long qHash = qKey * 0x9E3779B97F4A7C15L;
        int qSlot = (int) (qHash ^ (qHash >>> 32)) & (QUART_SLOTS - 1);
        int qEpoch = CHUNK_EPOCH.get(epochSlot(qx >> 2, qz >> 2));
        Biome cachedBiome = quartBiomes[qSlot];
        if (cachedBiome != null && quartKeys[qSlot] == qKey && quartEpochs[qSlot] == qEpoch) return cachedBiome;
        cachedBiome = manager.getNoiseBiomeAtQuart(qx, qy, qz).value();
        quartKeys[qSlot] = qKey;
        quartEpochs[qSlot] = qEpoch;
        quartBiomes[qSlot] = cachedBiome;
        return cachedBiome;
    }

    private int fiddleSlot(int q, int r, int s) {
        long key = BlockPos.asLong(q, r, s);
        long h = key * 0x9E3779B97F4A7C15L;
        int slot = (int) (h ^ (h >>> 32)) & (FIDDLE_SLOTS - 1);
        if (!fiddleSet[slot] || fiddleKeys[slot] != key) {
            long seed = fiddleSeed;
            long v = net.minecraft.util.LinearCongruentialGenerator.next(seed, q);
            v = net.minecraft.util.LinearCongruentialGenerator.next(v, r);
            v = net.minecraft.util.LinearCongruentialGenerator.next(v, s);
            v = net.minecraft.util.LinearCongruentialGenerator.next(v, q);
            v = net.minecraft.util.LinearCongruentialGenerator.next(v, r);
            v = net.minecraft.util.LinearCongruentialGenerator.next(v, s);
            fiddles[slot * 3] = fiddle(v);
            v = net.minecraft.util.LinearCongruentialGenerator.next(v, seed);
            fiddles[slot * 3 + 1] = fiddle(v);
            v = net.minecraft.util.LinearCongruentialGenerator.next(v, seed);
            fiddles[slot * 3 + 2] = fiddle(v);
            fiddleKeys[slot] = key;
            fiddleSet[slot] = true;
        }
        return slot * 3;
    }

    private static double fiddle(long v) {
        double d = ((v >> 24) & 1023L) * (1.0 / 1024.0);
        return (d - 0.5) * 0.9;
    }
}
