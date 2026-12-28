package dev.dx11mod;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.Palette;

import java.util.function.IntConsumer;

public final class MeshCaches {
    public static volatile boolean ENABLED = !"false".equals(System.getProperty("dx11mod.fastMeshCaches"));

    public static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.fastMeshCaches"));
    }

    public static final boolean FOREIGN_STATES = foreignStates();

    private static boolean foreignStates() {
        try {
            for (java.lang.reflect.Method m : net.minecraft.client.renderer.chunk.RenderSectionRegion.class.getDeclaredMethods()) {
                var merged = m.getAnnotation(org.spongepowered.asm.mixin.transformer.meta.MixinMerged.class);
                if (merged == null || merged.mixin().startsWith("dev.dx11mod.") || merged.mixin().startsWith("net.fabricmc.")) continue;
                Class<?>[] p = m.getParameterTypes();
                boolean handler = p.length > 1 && p[0] == BlockPos.class
                        && p[1] == org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable.class;
                if (!handler && m.getReturnType() != BlockState.class) continue;
                DX11Mod.detail("Chunk meshing asks {} for every block state", merged.mixin());
                return true;
            }
            return false;
        } catch (RuntimeException | LinkageError e) {
            DX11Mod.LOGGER.warn("Could not check which mods change block states while chunks are built", e);
            return true;
        }
    }

    public static final int MARGIN = 3;
    public static final int ORIGIN_OFFSET = 16 - MARGIN;
    public static final int SIZE = 16 + 2 * MARGIN;
    public static final int VOLUME = SIZE * SIZE * SIZE;
    private static final int TINT_SLOTS = 4;

    public interface Region {
        int dx11mod$index(int x, int y, int z);

        Caches dx11mod$caches();

        int dx11mod$generation();

        boolean dx11mod$allNeighborsSolid(int x, int y, int z);

        boolean dx11mod$allNeighborsSameFluid(int x, int y, int z, BlockState selfState,
                                              net.minecraft.world.level.material.Fluid fluidType);

        int dx11mod$subSection(int x, int y, int z);
    }

    public static final class Caches {
        public int generation;
        public final Object[] states = new Object[VOLUME];
        public final int[] stateStamp = new int[VOLUME];
        public final int[] light = new int[VOLUME];
        public final int[] lightStamp = new int[VOLUME];
        public final float[] shade = new float[VOLUME];
        public final int[] shadeStamp = new int[VOLUME];
        public final DataLayer[] skyLayers = new DataLayer[27];
        public final DataLayer[] blockLayers = new DataLayer[27];
        public final int[] lightLayerGen = new int[27];
        public final float[] dirShades = new float[12];
        public int dirShadesGen = -1;
        public int dirShadesMask;
        public final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();
        public int decodeCursor;
        public int decodeBase;
        public Palette<BlockState> decodePalette;
        public final IntConsumer decodeConsumer = id -> {
            int i = decodeCursor++;
            int j = decodeBase + ((i >> 8) * SIZE + (i >> 4 & 15)) * SIZE + (i & 15);
            states[j] = decodePalette.valueFor(id);
            stateStamp[j] = generation;
        };
        private final ColorResolver[] resolvers = new ColorResolver[TINT_SLOTS];
        private final int[][] tint = new int[TINT_SLOTS][VOLUME];
        private final int[][] tintStamp = new int[TINT_SLOTS][VOLUME];
        private int tintGeneration = -1;

        public int tintSlot(ColorResolver resolver, int generation) {
            if (tintGeneration != generation) {
                java.util.Arrays.fill(resolvers, null);
                tintGeneration = generation;
            }
            for (int s = 0; s < TINT_SLOTS; s++) {
                if (resolvers[s] == resolver) return s;
                if (resolvers[s] == null) {
                    resolvers[s] = resolver;
                    return s;
                }
            }
            return -1;
        }

        public int[] tint(int slot) {
            return tint[slot];
        }

        public int[] tintStamp(int slot) {
            return tintStamp[slot];
        }
    }

    private static final ThreadLocal<Caches> CACHES = ThreadLocal.withInitial(Caches::new);

    private MeshCaches() {}

    public static Caches bind() {
        Caches caches = CACHES.get();
        caches.generation++;
        if (caches.generation == 0) caches.generation = 1;
        return caches;
    }

    public static int withEmission(int light, net.minecraft.world.level.block.state.BlockState state,
                                   net.minecraft.world.level.BlockAndTintGetter level, net.minecraft.core.BlockPos pos) {
        if (state.emissiveRendering(level, pos)) return 15728880;
        int emission = state.getLightEmission();
        return ((light >> 4) & 15) < emission ? (light & ~0xF0) | (emission << 4) : light;
    }
}
