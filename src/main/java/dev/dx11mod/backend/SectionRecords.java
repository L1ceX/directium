package dev.dx11mod.backend;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

public final class SectionRecords {
    public static final AtomicInteger BE_MESH_COUNT = new AtomicInteger();
    public static final AtomicLong GLOBAL_MESH_EPOCH = new AtomicLong(1L);
    public static final AtomicLong COMPILED_BUFFER_EPOCH = new AtomicLong(1L);
    public static final AtomicLong CHUNK_LIGHT_EPOCH = new AtomicLong(1L);
    public static long visListEpoch = 1L;
    public static final Object LOCAL_EPOCH_LOCK = new Object();

    private static final int COL_SIDE = 128;
    private static final int COL_MASK = COL_SIDE - 1;
    private static final int COL_SLOTS = COL_SIDE * COL_SIDE;
    private static final long GEN_MASK = 0xFFFFFL;
    private static final long COORD_MASK = 0x1FFFFFL;
    private static final int COORD_MIN = -(1 << 20);
    private static final int COORD_MAX = (1 << 20) - 1;
    private static final AtomicLongArray NEIGHBOR_COLS = new AtomicLongArray(COL_SLOTS);

    public static void bumpMeshEpoch() {
        GLOBAL_MESH_EPOCH.incrementAndGet();
    }

    public static void bumpCompiledEpoch() {
        COMPILED_BUFFER_EPOCH.incrementAndGet();
    }

    public static void bumpChunkLightEpoch() {
        CHUNK_LIGHT_EPOCH.incrementAndGet();
        invalidateAllNeighborColumns();
    }

    public static boolean isCacheableChunkCoord(int cx, int cz) {
        return cx >= COORD_MIN && cx <= COORD_MAX && cz >= COORD_MIN && cz <= COORD_MAX;
    }

    public static int neighborColumnSlot(int cx, int cz) {
        return ((cx & COL_MASK) << 7) | (cz & COL_MASK);
    }

    public static long readNeighborColumnRaw(int slot) {
        return NEIGHBOR_COLS.get(slot);
    }

    public static int matchNeighborColumn(long raw, int cx, int cz) {
        int state = (int) (raw & 3L);
        if (state == 0) return 0;
        long expectedCoords = ((long) (cx & COORD_MASK) << 22) | ((long) (cz & COORD_MASK) << 43);
        return ((raw & ~0x3FFFFFL) == expectedCoords) ? state : 0;
    }

    public static void storeNeighborColumn(int slot, long beforeRaw, int cx, int cz, boolean value) {
        long gen = (beforeRaw >>> 2) & GEN_MASK;
        long packed = (value ? 1L : 2L)
                | (gen << 2)
                | ((long) (cx & COORD_MASK) << 22)
                | ((long) (cz & COORD_MASK) << 43);
        boolean ok = NEIGHBOR_COLS.compareAndSet(slot, beforeRaw, packed);
        if (dev.dx11mod.DeepProfile.ENABLED && !ok) {
            dev.dx11mod.DeepProfile.nbCasFail.increment();
        }
    }

    private static void invalidateSlot(int slot) {
        long cur, next;
        do {
            cur = NEIGHBOR_COLS.get(slot);
            long nextGen = ((cur >>> 2) + 1L) & GEN_MASK;
            next = nextGen << 2;
        } while (!NEIGHBOR_COLS.compareAndSet(slot, cur, next));
    }

    private static void invalidateSlotIfState(int slot, int targetState) {
        long cur, next;
        do {
            cur = NEIGHBOR_COLS.get(slot);
            int state = (int) (cur & 3L);
            if (state != 0 && state != targetState) return;
            long nextGen = ((cur >>> 2) + 1L) & GEN_MASK;
            next = nextGen << 2;
        } while (!NEIGHBOR_COLS.compareAndSet(slot, cur, next));
    }

    public static void invalidateNeighborColumnAndNeighbors(int cx, int cz) {
        for (int dx = -1; dx <= 1; dx++) {
            int row = ((cx + dx) & COL_MASK) << 7;
            for (int dz = -1; dz <= 1; dz++) {
                invalidateSlot(row | ((cz + dz) & COL_MASK));
            }
        }
    }

    public static void invalidateNeighborRingMonotonic(int cx, int cz, boolean becameAvailable) {
        int targetState = becameAvailable ? 2 : 1;
        for (int dx = -1; dx <= 1; dx++) {
            int row = ((cx + dx) & COL_MASK) << 7;
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                invalidateSlotIfState(row | ((cz + dz) & COL_MASK), targetState);
            }
        }
    }

    public static void invalidateNeighborCenterShift(int oldX, int oldZ, int newX, int newZ, int radius) {
        int dx = newX - oldX;
        int dz = newZ - oldZ;
        if (dx == 0 && dz == 0) return;
        int adx = Math.abs(dx), adz = Math.abs(dz);
        if (radius <= 0 || radius > 60 || adx > 2 || adz > 2) {
            invalidateAllNeighborColumns();
            return;
        }
        if (dev.dx11mod.DeepProfile.ENABLED) {
            dev.dx11mod.DeepProfile.nbInvShift.increment();
        }
        int minZ = Math.min(oldZ, newZ) - radius - 1;
        int maxZ = Math.max(oldZ, newZ) + radius + 1;
        if (dx != 0) {
            int edgeOld = dx > 0 ? oldX - radius : oldX + radius;
            int edgeNew = dx > 0 ? newX + radius : newX - radius;
            for (int t = -adx - 1; t <= adx + 1; t++) {
                int r1 = ((edgeOld + t) & COL_MASK) << 7;
                int r2 = ((edgeNew + t) & COL_MASK) << 7;
                for (int z = minZ; z <= maxZ; z++) {
                    int zm = z & COL_MASK;
                    invalidateSlot(r1 | zm);
                    invalidateSlot(r2 | zm);
                }
            }
        }
        int minX = Math.min(oldX, newX) - radius - 1;
        int maxX = Math.max(oldX, newX) + radius + 1;
        if (dz != 0) {
            int edgeOld = dz > 0 ? oldZ - radius : oldZ + radius;
            int edgeNew = dz > 0 ? newZ + radius : newZ - radius;
            for (int x = minX; x <= maxX; x++) {
                int row = (x & COL_MASK) << 7;
                for (int t = -adz - 1; t <= adz + 1; t++) {
                    invalidateSlot(row | ((edgeOld + t) & COL_MASK));
                    invalidateSlot(row | ((edgeNew + t) & COL_MASK));
                }
            }
        }
    }

    public static void invalidateAllNeighborColumns() {
        if (dev.dx11mod.DeepProfile.ENABLED) {
            dev.dx11mod.DeepProfile.nbInvAll.increment();
        }
        for (int i = 0; i < COL_SLOTS; i++) {
            long cur = NEIGHBOR_COLS.get(i);
            if ((cur & 3L) != 0L) {
                invalidateSlot(i);
            }
        }
    }

    private SectionRecords() {}

    public interface Versioned {
        int dx11mod$meshVersion();

        void dx11mod$setOwner(Holder owner);
    }

    public interface Holder {
        Object dx11mod$terrainRecord();

        void dx11mod$setTerrainRecord(Object record);

        int dx11mod$localEpoch();

        void dx11mod$bumpLocalEpoch();
    }
}
