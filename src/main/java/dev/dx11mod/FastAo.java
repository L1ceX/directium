package dev.dx11mod;

import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LevelLightEngine;

public final class FastAo {
    public static volatile boolean ENABLED;
    static {
        reloadFlags();
    }

    public static void reloadFlags() {
        ENABLED = !"false".equals(System.getProperty("dx11mod.fastAo"));
    }

    private static final int S = MeshCaches.SIZE, SS = S * S;
    private static final int[][] STEP = new int[6][3];
    private static final int[][][] CORNER = new int[6][4][];
    private static final int[][][] WEIGHTS = new int[6][4][8];
    private static final int[][] REMAP = new int[6][4];
    private static final boolean[] NON_CUBIC = new boolean[6];

    static {
        for (Direction direction : Direction.values()) {
            int d = direction.get3DDataValue();
            STEP[d] = new int[] {direction.getStepX(), direction.getStepY(), direction.getStepZ()};
            ModelBlockRenderer.AdjacencyInfo info = ModelBlockRenderer.AdjacencyInfo.fromFacing(direction);
            for (int k = 0; k < 4; k++) {
                Direction c = info.corners[k];
                CORNER[d][k] = new int[] {c.getStepX(), c.getStepY(), c.getStepZ()};
            }
            ModelBlockRenderer.SizeInfo[][] weights = {info.vert0Weights, info.vert1Weights, info.vert2Weights, info.vert3Weights};
            for (int v = 0; v < 4; v++) {
                for (int w = 0; w < 8; w++) WEIGHTS[d][v][w] = weights[v][w].index;
            }
            NON_CUBIC[d] = info.doNonCubicWeight;
            ModelBlockRenderer.AmbientVertexRemap remap = ModelBlockRenderer.AmbientVertexRemap.fromFacing(direction);
            REMAP[d] = new int[] {remap.vert0, remap.vert1, remap.vert2, remap.vert3};
        }
    }

    private static final class Lookup {
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        MeshCaches.Region region;
        BlockAndTintGetter level;
        MeshCaches.Caches caches;
        int generation, base, x, y, z;

        BlockState state(int ox, int oy, int oz) {
            int i = base + oy * SS + oz * S + ox;
            if (caches.stateStamp[i] == generation) return (BlockState) caches.states[i];
            return level.getBlockState(pos.set(x + ox, y + oy, z + oz));
        }

        int light(int ox, int oy, int oz) {
            int i = base + oy * SS + oz * S + ox;
            int wx = x + ox, wy = y + oy, wz = z + oz;
            BlockState state = state(ox, oy, oz);
            BlockPos.MutableBlockPos p = pos.set(wx, wy, wz);
            int light;
            if (caches.lightStamp[i] == generation) {
                light = caches.light[i];
            } else {
                int sub = region.dx11mod$subSection(wx, wy, wz);
                if (caches.lightLayerGen[sub] != generation) {
                    LevelLightEngine le = level.getLightEngine();
                    SectionPos sp = SectionPos.of(wx >> 4, wy >> 4, wz >> 4);
                    caches.skyLayers[sub] = le.getLayerListener(LightLayer.SKY).getDataLayerData(sp);
                    caches.blockLayers[sub] = le.getLayerListener(LightLayer.BLOCK).getDataLayerData(sp);
                    caches.lightLayerGen[sub] = generation;
                }
                DataLayer skyL = caches.skyLayers[sub];
                DataLayer blkL = caches.blockLayers[sub];
                int sky = skyL != null ? skyL.get(wx & 15, wy & 15, wz & 15) : level.getBrightness(LightLayer.SKY, p);
                int blk = blkL != null ? blkL.get(wx & 15, wy & 15, wz & 15) : 0;
                light = (blk << 4) | (sky << 20);
                caches.light[i] = light;
                caches.lightStamp[i] = generation;
            }
            return MeshCaches.withEmission(light, state, level, p);
        }

        float shade(int ox, int oy, int oz) {
            int i = base + oy * SS + oz * S + ox;
            if (caches.shadeStamp[i] == generation) return caches.shade[i];
            BlockState state = state(ox, oy, oz);
            float shade = state.getShadeBrightness(level, pos.set(x + ox, y + oy, z + oz));
            caches.shade[i] = shade;
            caches.shadeStamp[i] = generation;
            return shade;
        }

        boolean open(int ox, int oy, int oz) {
            BlockState state = state(ox, oy, oz);
            return state.getLightBlock() == 0 || !state.isViewBlocking(level, pos.set(x + ox, y + oy, z + oz));
        }
    }

    private static final ThreadLocal<Lookup> LOOKUP = ThreadLocal.withInitial(Lookup::new);

    private FastAo() {}

    public static boolean calculate(ModelBlockRenderer.AmbientOcclusionRenderStorage storage, BlockAndTintGetter level, BlockState blockState,
                                    BlockPos blockPos, Direction direction, boolean shadeFlag) {
        if (!(level instanceof MeshCaches.Region region)) return false;
        MeshCaches.Caches caches = region.dx11mod$caches();
        if (caches == null) return false;
        int bx = blockPos.getX(), by = blockPos.getY(), bz = blockPos.getZ();
        if (region.dx11mod$index(bx - 3, by - 3, bz - 3) < 0 || region.dx11mod$index(bx + 3, by + 3, bz + 3) < 0) return false;
        Lookup a = LOOKUP.get();
        a.region = region;
        a.level = level;
        a.caches = caches;
        a.generation = region.dx11mod$generation();
        a.base = region.dx11mod$index(bx, by, bz);
        a.x = bx;
        a.y = by;
        a.z = bz;

        int d = direction.get3DDataValue();
        int[] step = STEP[d];
        int[][] corner = CORNER[d];
        int px = storage.faceCubic ? step[0] : 0, py = storage.faceCubic ? step[1] : 0, pz = storage.faceCubic ? step[2] : 0;
        int[] c0 = corner[0], c1 = corner[1], c2 = corner[2], c3 = corner[3];
        int i = a.light(px + c0[0], py + c0[1], pz + c0[2]);
        float f = a.shade(px + c0[0], py + c0[1], pz + c0[2]);
        int j = a.light(px + c1[0], py + c1[1], pz + c1[2]);
        float g = a.shade(px + c1[0], py + c1[1], pz + c1[2]);
        int k = a.light(px + c2[0], py + c2[1], pz + c2[2]);
        float h = a.shade(px + c2[0], py + c2[1], pz + c2[2]);
        int l = a.light(px + c3[0], py + c3[1], pz + c3[2]);
        float m = a.shade(px + c3[0], py + c3[1], pz + c3[2]);
        boolean bl2 = a.open(px + c0[0] + step[0], py + c0[1] + step[1], pz + c0[2] + step[2]);
        boolean bl3 = a.open(px + c1[0] + step[0], py + c1[1] + step[1], pz + c1[2] + step[2]);
        boolean bl4 = a.open(px + c2[0] + step[0], py + c2[1] + step[1], pz + c2[2] + step[2]);
        boolean bl5 = a.open(px + c3[0] + step[0], py + c3[1] + step[1], pz + c3[2] + step[2]);
        float n;
        int o;
        if (!bl4 && !bl2) {
            n = f;
            o = i;
        } else {
            n = a.shade(px + c0[0] + c2[0], py + c0[1] + c2[1], pz + c0[2] + c2[2]);
            o = a.light(px + c0[0] + c2[0], py + c0[1] + c2[1], pz + c0[2] + c2[2]);
        }
        float p;
        int q;
        if (!bl5 && !bl2) {
            p = f;
            q = i;
        } else {
            p = a.shade(px + c0[0] + c3[0], py + c0[1] + c3[1], pz + c0[2] + c3[2]);
            q = a.light(px + c0[0] + c3[0], py + c0[1] + c3[1], pz + c0[2] + c3[2]);
        }
        float r;
        int s;
        if (!bl4 && !bl3) {
            r = f;
            s = i;
        } else {
            r = a.shade(px + c1[0] + c2[0], py + c1[1] + c2[1], pz + c1[2] + c2[2]);
            s = a.light(px + c1[0] + c2[0], py + c1[1] + c2[1], pz + c1[2] + c2[2]);
        }
        float t;
        int u;
        if (!bl5 && !bl3) {
            t = f;
            u = i;
        } else {
            t = a.shade(px + c1[0] + c3[0], py + c1[1] + c3[1], pz + c1[2] + c3[2]);
            u = a.light(px + c1[0] + c3[0], py + c1[1] + c3[1], pz + c1[2] + c3[2]);
        }
        int v = (storage.faceCubic || !a.state(step[0], step[1], step[2]).isSolidRender())
                ? a.light(step[0], step[1], step[2])
                : a.light(0, 0, 0);
        float w = storage.faceCubic ? a.shade(px, py, pz) : a.shade(0, 0, 0);
        int[] remap = REMAP[d];
        float[] brightness = storage.brightness;
        int[] lightmap = storage.lightmap;
        if (storage.facePartial && NON_CUBIC[d]) {
            float[] shape = storage.faceShape;
            int[][] weights = WEIGHTS[d];
            float x = (m + f + p + w) * 0.25F;
            float y = (h + f + n + w) * 0.25F;
            float z = (h + g + r + w) * 0.25F;
            float aa = (m + g + t + w) * 0.25F;
            int[] w0 = weights[0], w1 = weights[1], w2 = weights[2], w3 = weights[3];
            float ab = shape[w0[0]] * shape[w0[1]];
            float ac = shape[w0[2]] * shape[w0[3]];
            float ad = shape[w0[4]] * shape[w0[5]];
            float ae = shape[w0[6]] * shape[w0[7]];
            float af = shape[w1[0]] * shape[w1[1]];
            float ag = shape[w1[2]] * shape[w1[3]];
            float ah = shape[w1[4]] * shape[w1[5]];
            float ai = shape[w1[6]] * shape[w1[7]];
            float aj = shape[w2[0]] * shape[w2[1]];
            float ak = shape[w2[2]] * shape[w2[3]];
            float al = shape[w2[4]] * shape[w2[5]];
            float am = shape[w2[6]] * shape[w2[7]];
            float an = shape[w3[0]] * shape[w3[1]];
            float ao = shape[w3[2]] * shape[w3[3]];
            float ap = shape[w3[4]] * shape[w3[5]];
            float aq = shape[w3[6]] * shape[w3[7]];
            brightness[remap[0]] = Math.clamp(x * ab + y * ac + z * ad + aa * ae, 0.0F, 1.0F);
            brightness[remap[1]] = Math.clamp(x * af + y * ag + z * ah + aa * ai, 0.0F, 1.0F);
            brightness[remap[2]] = Math.clamp(x * aj + y * ak + z * al + aa * am, 0.0F, 1.0F);
            brightness[remap[3]] = Math.clamp(x * an + y * ao + z * ap + aa * aq, 0.0F, 1.0F);
            int ar = blend(l, i, q, v);
            int as = blend(k, i, o, v);
            int at = blend(k, j, s, v);
            int au = blend(l, j, u, v);
            lightmap[remap[0]] = blend(ar, as, at, au, ab, ac, ad, ae);
            lightmap[remap[1]] = blend(ar, as, at, au, af, ag, ah, ai);
            lightmap[remap[2]] = blend(ar, as, at, au, aj, ak, al, am);
            lightmap[remap[3]] = blend(ar, as, at, au, an, ao, ap, aq);
        } else {
            float x = (m + f + p + w) * 0.25F;
            float y = (h + f + n + w) * 0.25F;
            float z = (h + g + r + w) * 0.25F;
            float aa = (m + g + t + w) * 0.25F;
            lightmap[remap[0]] = blend(l, i, q, v);
            lightmap[remap[1]] = blend(k, i, o, v);
            lightmap[remap[2]] = blend(k, j, s, v);
            lightmap[remap[3]] = blend(l, j, u, v);
            brightness[remap[0]] = x;
            brightness[remap[1]] = y;
            brightness[remap[2]] = z;
            brightness[remap[3]] = aa;
        }
        if (caches.dirShadesGen != a.generation) {
            caches.dirShadesGen = a.generation;
            caches.dirShadesMask = 0;
        }
        int sIdx = (shadeFlag ? 6 : 0) + direction.ordinal();
        int sBit = 1 << sIdx;
        float x;
        if ((caches.dirShadesMask & sBit) != 0) {
            x = caches.dirShades[sIdx];
        } else {
            x = level.getShade(direction, shadeFlag);
            caches.dirShades[sIdx] = x;
            caches.dirShadesMask |= sBit;
        }
        brightness[0] *= x;
        brightness[1] *= x;
        brightness[2] *= x;
        brightness[3] *= x;
        a.region = null;
        a.level = null;
        a.caches = null;
        return true;
    }

    private static int blend(int i, int j, int k, int l) {
        if (i == 0) i = l;
        if (j == 0) j = l;
        if (k == 0) k = l;
        return i + j + k + l >> 2 & 16711935;
    }

    private static int blend(int i, int j, int k, int l, float f, float g, float h, float m) {
        int n = (int) ((i >> 16 & 0xFF) * f + (j >> 16 & 0xFF) * g + (k >> 16 & 0xFF) * h + (l >> 16 & 0xFF) * m) & 0xFF;
        int o = (int) ((i & 0xFF) * f + (j & 0xFF) * g + (k & 0xFF) * h + (l & 0xFF) * m) & 0xFF;
        return n << 16 | o;
    }
}
