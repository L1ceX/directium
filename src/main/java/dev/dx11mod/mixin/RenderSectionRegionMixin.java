package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.dx11mod.MeshCaches;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(RenderSectionRegion.class)
public abstract class RenderSectionRegionMixin implements MeshCaches.Region {
    @Shadow @Final private int minSectionX;
    @Shadow @Final private int minSectionY;
    @Shadow @Final private int minSectionZ;
    @Shadow @Final private Level level;

    @Shadow
    private SectionCopy getSection(int sectionX, int sectionY, int sectionZ) {
        throw new AssertionError();
    }

    @Unique private MeshCaches.Caches dx11mod$caches;
    @Unique private Thread dx11mod$owner;
    @Unique private int dx11mod$generation;
    @Unique private int dx11mod$biomeBlendRadius = -1;

    @Override
    public int dx11mod$index(int x, int y, int z) {
        int lx = x - ((minSectionX << 4) + MeshCaches.ORIGIN_OFFSET);
        int ly = y - ((minSectionY << 4) + MeshCaches.ORIGIN_OFFSET);
        int lz = z - ((minSectionZ << 4) + MeshCaches.ORIGIN_OFFSET);
        if ((lx | ly | lz) < 0 || lx >= MeshCaches.SIZE || ly >= MeshCaches.SIZE || lz >= MeshCaches.SIZE) return -1;
        return (ly * MeshCaches.SIZE + lz) * MeshCaches.SIZE + lx;
    }

    @Override
    public int dx11mod$subSection(int x, int y, int z) {
        int sx = (x >> 4) - minSectionX, sy = (y >> 4) - minSectionY, sz = (z >> 4) - minSectionZ;
        if ((sx | sy | sz) < 0 || sx >= 3 || sy >= 3 || sz >= 3) return -1;
        return (sy * 3 + sz) * 3 + sx;
    }

    @Override
    public MeshCaches.Caches dx11mod$caches() {
        if (!MeshCaches.ENABLED) return null;
        Thread thread = Thread.currentThread();
        if (dx11mod$owner == null) {
            dx11mod$owner = thread;
            dx11mod$caches = MeshCaches.bind();
            dx11mod$generation = dx11mod$caches.generation;
            if (!MeshCaches.FOREIGN_STATES) dx11mod$decodeCenter();
        }
        return dx11mod$owner == thread ? dx11mod$caches : null;
    }

    @Unique
    private void dx11mod$decodeCenter() {
        SectionCopy copy = getSection(minSectionX + 1, minSectionY + 1, minSectionZ + 1);
        if (copy == null || copy.debug) return;
        Object[] states = dx11mod$caches.states;
        int[] stamps = dx11mod$caches.stateStamp;
        int generation = dx11mod$generation;
        int base = (MeshCaches.MARGIN * MeshCaches.SIZE + MeshCaches.MARGIN) * MeshCaches.SIZE + MeshCaches.MARGIN;
        if (copy.section == null) {
            dx11mod$fillCenter(states, stamps, base, generation, Blocks.AIR.defaultBlockState());
            return;
        }
        PalettedContainer.Data<BlockState> data = copy.section.data;
        if (data.palette().getSize() == 1) {
            dx11mod$fillCenter(states, stamps, base, generation, data.palette().valueFor(0));
            return;
        }
        MeshCaches.Caches caches = dx11mod$caches;
        caches.decodeCursor = 0;
        caches.decodeBase = base;
        caches.decodePalette = data.palette();
        data.storage().getAll(caches.decodeConsumer);
        caches.decodePalette = null;
    }

    @Unique
    private static void dx11mod$fillCenter(Object[] states, int[] stamps, int base, int generation, BlockState value) {
        for (int y = 0; y < 16; y++) {
            int yBase = base + y * (MeshCaches.SIZE * MeshCaches.SIZE);
            for (int z = 0; z < 16; z++) {
                int row = yBase + z * MeshCaches.SIZE;
                java.util.Arrays.fill(states, row, row + 16, value);
                java.util.Arrays.fill(stamps, row, row + 16, generation);
            }
        }
    }

    @Override
    public boolean dx11mod$allNeighborsSolid(int x, int y, int z) {
        MeshCaches.Caches caches = dx11mod$caches();
        if (caches == null) return false;
        int lx = x - ((minSectionX << 4) + MeshCaches.ORIGIN_OFFSET);
        int ly = y - ((minSectionY << 4) + MeshCaches.ORIGIN_OFFSET);
        int lz = z - ((minSectionZ << 4) + MeshCaches.ORIGIN_OFFSET);
        if (lx <= 0 || lx >= MeshCaches.SIZE - 1 || ly <= 0 || ly >= MeshCaches.SIZE - 1 || lz <= 0 || lz >= MeshCaches.SIZE - 1) {
            return false;
        }
        int idx = (ly * MeshCaches.SIZE + lz) * MeshCaches.SIZE + lx;
        int gen = dx11mod$generation;
        int[] stamps = caches.stateStamp;
        Object[] states = caches.states;
        int strideY = MeshCaches.SIZE * MeshCaches.SIZE;
        return dx11mod$solidAt(caches, states, stamps, gen, idx - 1, x - 1, y, z)
                && dx11mod$solidAt(caches, states, stamps, gen, idx + 1, x + 1, y, z)
                && dx11mod$solidAt(caches, states, stamps, gen, idx - MeshCaches.SIZE, x, y, z - 1)
                && dx11mod$solidAt(caches, states, stamps, gen, idx + MeshCaches.SIZE, x, y, z + 1)
                && dx11mod$solidAt(caches, states, stamps, gen, idx - strideY, x, y - 1, z)
                && dx11mod$solidAt(caches, states, stamps, gen, idx + strideY, x, y + 1, z);
    }

    @Unique
    private BlockState dx11mod$readState(MeshCaches.Caches caches, int x, int y, int z) {
        BlockPos pos = caches.scratchPos.set(x, y, z);
        return MeshCaches.FOREIGN_STATES ? ((RenderSectionRegion) (Object) this).getBlockState(pos)
                : getSection(x >> 4, y >> 4, z >> 4).getBlockState(pos);
    }

    @Unique
    private boolean dx11mod$solidAt(MeshCaches.Caches caches, Object[] states, int[] stamps, int gen,
                                    int idx, int x, int y, int z) {
        if (stamps[idx] == gen) return ((BlockState) states[idx]).isSolidRender();
        BlockState state = dx11mod$readState(caches, x, y, z);
        states[idx] = state;
        stamps[idx] = gen;
        return state.isSolidRender();
    }

    @Override
    public boolean dx11mod$allNeighborsSameFluid(int x, int y, int z, BlockState selfState,
                                                 net.minecraft.world.level.material.Fluid fluidType) {
        MeshCaches.Caches caches = dx11mod$caches();
        if (caches == null) return false;
        int lx = x - ((minSectionX << 4) + MeshCaches.ORIGIN_OFFSET);
        int ly = y - ((minSectionY << 4) + MeshCaches.ORIGIN_OFFSET);
        int lz = z - ((minSectionZ << 4) + MeshCaches.ORIGIN_OFFSET);
        if (lx <= 0 || lx >= MeshCaches.SIZE - 1 || ly <= 0 || ly >= MeshCaches.SIZE - 1 || lz <= 0 || lz >= MeshCaches.SIZE - 1) {
            return false;
        }
        int idx = (ly * MeshCaches.SIZE + lz) * MeshCaches.SIZE + lx;
        int gen = dx11mod$generation;
        int[] stamps = caches.stateStamp;
        Object[] states = caches.states;
        int strideY = MeshCaches.SIZE * MeshCaches.SIZE;
        return dx11mod$sameFluidAt(caches, states, stamps, gen, idx + strideY, x, y + 1, z, selfState, fluidType)
                && dx11mod$sameFluidAt(caches, states, stamps, gen, idx - strideY, x, y - 1, z, selfState, fluidType)
                && dx11mod$sameFluidAt(caches, states, stamps, gen, idx - 1, x - 1, y, z, selfState, fluidType)
                && dx11mod$sameFluidAt(caches, states, stamps, gen, idx + 1, x + 1, y, z, selfState, fluidType)
                && dx11mod$sameFluidAt(caches, states, stamps, gen, idx - MeshCaches.SIZE, x, y, z - 1, selfState, fluidType)
                && dx11mod$sameFluidAt(caches, states, stamps, gen, idx + MeshCaches.SIZE, x, y, z + 1, selfState, fluidType);
    }

    @Unique
    private boolean dx11mod$sameFluidAt(MeshCaches.Caches caches, Object[] states, int[] stamps, int gen,
                                        int idx, int x, int y, int z, BlockState selfState,
                                        net.minecraft.world.level.material.Fluid fluidType) {
        BlockState state;
        if (stamps[idx] == gen) {
            state = (BlockState) states[idx];
        } else {
            state = dx11mod$readState(caches, x, y, z);
            states[idx] = state;
            stamps[idx] = gen;
        }
        return state == selfState || state.getFluidState().getType().isSame(fluidType);
    }

    @Override
    public int dx11mod$generation() {
        return dx11mod$generation;
    }

    @WrapMethod(method = "getBlockState")
    private BlockState dx11mod$cachedState(BlockPos pos, Operation<BlockState> original) {
        MeshCaches.Caches caches = dx11mod$caches();
        int i = caches == null ? -1 : dx11mod$index(pos.getX(), pos.getY(), pos.getZ());
        if (i < 0) return original.call(pos);
        if (caches.stateStamp[i] == dx11mod$generation) {
            return (BlockState) caches.states[i];
        }
        BlockState state = MeshCaches.FOREIGN_STATES ? original.call(pos)
                : getSection(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4).getBlockState(pos);
        caches.states[i] = state;
        caches.stateStamp[i] = dx11mod$generation;
        return state;
    }

    @WrapMethod(method = "getBlockTint")
    private int dx11mod$cachedTint(BlockPos pos, ColorResolver resolver, Operation<Integer> original) {
        MeshCaches.Caches caches = dx11mod$caches();
        int i = caches == null ? -1 : dx11mod$index(pos.getX(), pos.getY(), pos.getZ());
        int slot = i < 0 ? -1 : caches.tintSlot(resolver, dx11mod$generation);
        if (slot < 0) return original.call(pos, resolver);
        int[] stamps = caches.tintStamp(slot);
        if (stamps[i] == dx11mod$generation) {
            return caches.tint(slot)[i];
        }
        int radius = dx11mod$biomeBlendRadius;
        if (radius < 0) {
            radius = dev.dx11mod.TintSamples.ENABLED ? net.minecraft.client.Minecraft.getInstance().options.biomeBlendRadius().get() : 0;
            dx11mod$biomeBlendRadius = radius;
        }
        int tint = radius > 0
                ? dev.dx11mod.TintSamples.blendInLayer(level, resolver, radius, pos.getX(), pos.getY(), pos.getZ(), dx11mod$generation)
                : level.getBlockTint(pos, resolver);
        caches.tint(slot)[i] = tint;
        stamps[i] = dx11mod$generation;
        return tint;
    }
}
