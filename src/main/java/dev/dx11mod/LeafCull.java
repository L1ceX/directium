package dev.dx11mod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

public final class LeafCull {
    public static volatile boolean ENABLED;
    public static volatile int DEPTH;

    static {
        reloadFlags();
    }

    private LeafCull() {}

    public static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.cullLeaves"));
        int d = Integer.getInteger("dx11mod.cullLeavesDepth", 1);
        DEPTH = Math.max(1, Math.min(4, d));
    }

    public static boolean shouldCullLeafFace(BlockAndTintGetter level, BlockState state, Direction face, BlockPos neighborPos) {
        if (!ENABLED || !(state.getBlock() instanceof LeavesBlock)) return false;
        BlockState neighbor = level.getBlockState(neighborPos);
        if (!(neighbor.getBlock() instanceof LeavesBlock)) return false;
        int depth = DEPTH;
        if (depth <= 1) return true;

        int dx = face.getStepX();
        int dy = face.getStepY();
        int dz = face.getStepZ();
        int nx = neighborPos.getX();
        int ny = neighborPos.getY();
        int nz = neighborPos.getZ();

        if (level instanceof MeshCaches.Region region) {
            MeshCaches.Caches caches = region.dx11mod$caches();
            if (caches != null) {
                int gen = region.dx11mod$generation();
                int[] stamps = caches.stateStamp;
                Object[] states = caches.states;
                BlockPos.MutableBlockPos scratch = caches.scratchPos;
                for (int step = 1; step < depth; step++) {
                    int x = nx + dx * step;
                    int y = ny + dy * step;
                    int z = nz + dz * step;
                    int idx = region.dx11mod$index(x, y, z);
                    BlockState s = (idx >= 0 && stamps[idx] == gen)
                            ? (BlockState) states[idx]
                            : level.getBlockState(scratch.set(x, y, z));
                    if (!(s.getBlock() instanceof LeavesBlock) && !s.isSolidRender()) return false;
                }
                return true;
            }
        }

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(nx, ny, nz);
        for (int step = 1; step < depth; step++) {
            pos.move(dx, dy, dz);
            BlockState s = level.getBlockState(pos);
            if (!(s.getBlock() instanceof LeavesBlock) && !s.isSolidRender()) return false;
        }
        return true;
    }
}
