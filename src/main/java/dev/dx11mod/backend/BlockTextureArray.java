package dev.dx11mod.backend;

import com.mojang.blaze3d.platform.NativeImage;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.SpriteActivity;
import dev.dx11mod.SpriteAlpha;
import dev.dx11mod.d3d.D3D11;
import dev.dx11mod.d3d.FFI;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

public final class BlockTextureArray {
    static final int MAX_SLICES = 2047;
    private static final int MAX_TILE_SIZE = 64;

    static final byte FLAG_OPAQUE = 1 << 0;
    static final byte FLAG_ISOTROPIC = 1 << 1;
    static final byte FLAG_LEAF = 1 << 2;
    static final byte FLAG_OVERLAY = 1 << 3;
    static final byte FLAG_MICRO_FOLIAGE = 1 << 4;
    static final byte FLAG_ORE = 1 << 5;

    static final class Lookup {
        final int generation;
        final int cols, rows;
        final short[] cellSlice;
        final int[] u0, v0, u1, v1;
        final byte[] flags;
        final int sliceCount;
        final int tileSize;
        final int grassSideSlice;
        final int grassOverlaySlice;
        final int grassFusedSlice;

        Lookup(int generation, int cols, int rows, short[] cellSlice,
               int[] u0, int[] v0, int[] u1, int[] v1, byte[] flags,
               int sliceCount, int tileSize, int grassSideSlice, int grassOverlaySlice, int grassFusedSlice) {
            this.generation = generation;
            this.cols = cols;
            this.rows = rows;
            this.cellSlice = cellSlice;
            this.u0 = u0;
            this.v0 = v0;
            this.u1 = u1;
            this.v1 = v1;
            this.flags = flags;
            this.sliceCount = sliceCount;
            this.tileSize = tileSize;
            this.grassSideSlice = grassSideSlice;
            this.grassOverlaySlice = grassOverlaySlice;
            this.grassFusedSlice = grassFusedSlice;
        }
    }

    private static volatile @Nullable Lookup currentLookup;
    private static int generationCounter;

    private static long texture;
    private static long srv;
    private static long solidWrapSampler;
    private static long cutoutWrapSampler;
    private static long cutoutPointWrapSampler;
    private static long samplerDevice;

    private BlockTextureArray() {}

    static @Nullable Lookup lookup() {
        return currentLookup;
    }

    static long srv() {
        return srv;
    }

    static long solidSampler() {
        return solidWrapSampler;
    }

    static long cutoutSampler() {
        return cutoutWrapSampler;
    }

    static long cutoutPointSampler() {
        return cutoutPointWrapSampler;
    }

    static boolean ready() {
        return srv != NULL && currentLookup != null;
    }

    public static void rebuild(int atlasW, int atlasH, List<TextureAtlasSprite> sprites) {
        if (atlasW < 16 || atlasH < 16 || sprites == null || sprites.isEmpty()) return;
        D3D11Device device = D3D11Device.active();
        if (device == null) return;

        int tileSize = detectTileSize(sprites);
        if (tileSize < 8 || tileSize > MAX_TILE_SIZE || (tileSize & (tileSize - 1)) != 0) {
            DX11Mod.detail("[texarray] skipped: unsupported dominant tileSize={}", tileSize);
            releaseGpu();
            currentLookup = null;
            return;
        }

        List<TextureAtlasSprite> eligible = new ArrayList<>(Math.min(sprites.size(), MAX_SLICES - 2));
        int grassSideIdx = -1, grassOverlayIdx = -1;
        for (int i = 0, n = sprites.size(); i < n; i++) {
            TextureAtlasSprite s = sprites.get(i);
            SpriteContents c = s.contents();
            if (eligible.size() >= MAX_SLICES - 2) break;
            if (c.width() != tileSize || c.height() != tileSize) continue;
            if (c instanceof SpriteActivity.Tracked t && t.dx11mod$isAnimated()) continue;
            NativeImage orig = SpriteAlpha.originalImage(s);
            if (orig == null || orig.format() != NativeImage.Format.RGBA) continue;
            if (orig.getWidth() < tileSize || orig.getHeight() < tileSize) continue;
            String p = c.name().getPath();
            if ("block/grass_block_side".equals(p)) grassSideIdx = eligible.size();
            else if ("block/grass_block_side_overlay".equals(p)) grassOverlayIdx = eligible.size();
            eligible.add(s);
        }
        if (eligible.isEmpty()) {
            releaseGpu();
            currentLookup = null;
            return;
        }

        boolean hasFusedGrass = grassSideIdx >= 0 && grassOverlayIdx >= 0;
        int nextExtra = eligible.size() + 1;
        int grassSideSlice = hasFusedGrass ? grassSideIdx + 1 : 0;
        int grassOverlaySlice = hasFusedGrass ? grassOverlayIdx + 1 : 0;
        int grassFusedSlice = hasFusedGrass ? nextExtra++ : 0;
        int sliceCount = nextExtra;
        int mips = 32 - Integer.numberOfLeadingZeros(tileSize);

        int cols = Math.max(1, atlasW >> 3);
        int rows = Math.max(1, atlasH >> 3);
        short[] cellSlice = new short[cols * rows];
        int[] u0Arr = new int[sliceCount];
        int[] v0Arr = new int[sliceCount];
        int[] u1Arr = new int[sliceCount];
        int[] v1Arr = new int[sliceCount];
        byte[] flagsArr = new byte[sliceCount];

        long newTex = NULL;
        long newSrv = NULL;
        long mipScratch = NULL;
        long mipScratch2 = NULL;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long dev = device.device();
            long ctx = device.context();
            ensureSamplers(dev);

            ByteBuffer desc = stack.calloc(4, 44);
            desc.putInt(0, tileSize)
                .putInt(4, tileSize)
                .putInt(8, mips)
                .putInt(12, sliceCount)
                .putInt(16, DXGI_FORMAT_R8G8B8A8_UNORM)
                .putInt(20, 1).putInt(24, 0)
                .putInt(28, D3D11_USAGE_DEFAULT)
                .putInt(32, D3D11_BIND_SHADER_RESOURCE)
                .putInt(36, 0)
                .putInt(40, 0);
            PointerBuffer pTex = stack.callocPointer(1);
            check(FFI.com(dev, ID3D11Device_CreateTexture2D, "ipppp", memAddress(desc), NULL, memAddress(pTex)),
                    "CreateTexture2D(BlockTextureArray " + tileSize + "x" + tileSize + "x" + sliceCount + ")");
            newTex = pTex.get(0);

            ByteBuffer srvDesc = stack.calloc(4, 24);
            srvDesc.putInt(0, DXGI_FORMAT_R8G8B8A8_UNORM)
                   .putInt(4, D3D11_SRV_DIMENSION_TEXTURE2DARRAY)
                   .putInt(8, 0)
                   .putInt(12, mips)
                   .putInt(16, 0)
                   .putInt(20, sliceCount);
            PointerBuffer pSrv = stack.callocPointer(1);
            check(FFI.com(dev, ID3D11Device_CreateShaderResourceView, "ipppp", newTex, memAddress(srvDesc), memAddress(pSrv)),
                    "CreateShaderResourceView(BlockTextureArray)");
            newSrv = pSrv.get(0);

            int maxMipBytes = tileSize * tileSize * 4;
            mipScratch = nmemAlloc(maxMipBytes);
            mipScratch2 = nmemAlloc(maxMipBytes);

            memSet(mipScratch, 0xFF, maxMipBytes);
            for (int m = 0; m < mips; m++) {
                int dim = Math.max(1, tileSize >> m);
                FFI.com(ctx, ID3D11DeviceContext_UpdateSubresource, "vppippii",
                        newTex, m, NULL, mipScratch, dim * 4, 0);
            }

            long fnUpdate = FFI.vtbl(ctx, ID3D11DeviceContext_UpdateSubresource);
            int leafCount = 0;
            int isoCount = 0;
            for (int i = 0; i < eligible.size(); i++) {
                int slice = i + 1;
                TextureAtlasSprite s = eligible.get(i);
                SpriteContents c = s.contents();
                String path = c.name().getPath();

                byte fl = 0;
                boolean opaque = SpriteAlpha.isOpaque(s);
                if (opaque) fl |= FLAG_OPAQUE;
                if (isLeafPath(path)) {
                    fl |= FLAG_LEAF | FLAG_ISOTROPIC;
                    leafCount++;
                } else if (isIsotropicPath(path)) {
                    fl |= FLAG_ISOTROPIC;
                    isoCount++;
                }
                if (isOverlayPath(path)) {
                    fl |= FLAG_OVERLAY;
                }
                if (isMicroFoliagePath(path)) {
                    fl |= FLAG_MICRO_FOLIAGE;
                }
                if (isOrePath(path)) {
                    fl |= FLAG_ORE;
                }
                flagsArr[slice] = fl;
                u0Arr[slice] = Math.round(s.getU0() * 65535.0f);
                v0Arr[slice] = Math.round(s.getV0() * 65535.0f);
                u1Arr[slice] = Math.round(s.getU1() * 65535.0f);
                v1Arr[slice] = Math.round(s.getV1() * 65535.0f);

                int tx0 = Math.max(0, Math.min(cols - 1, (int) Math.floor(s.getU0() * cols)));
                int ty0 = Math.max(0, Math.min(rows - 1, (int) Math.floor(s.getV0() * rows)));
                int tx1 = Math.max(tx0, Math.min(cols - 1, (int) Math.ceil(s.getU1() * cols) - 1));
                int ty1 = Math.max(ty0, Math.min(rows - 1, (int) Math.ceil(s.getV1() * rows) - 1));
                for (int ty = ty0; ty <= ty1; ty++) {
                    int row = ty * cols;
                    for (int tx = tx0; tx <= tx1; tx++) {
                        cellSlice[row + tx] = (short) slice;
                    }
                }

                NativeImage[] byMip = SpriteAlpha.mipLevels(s);
                NativeImage orig = SpriteAlpha.originalImage(s);
                long prevPtr = NULL;
                int prevDim = 0;
                int prevRowPitch = 0;
                for (int m = 0; m < mips; m++) {
                    int dim = Math.max(1, tileSize >> m);
                    int subres = m + slice * mips;
                    NativeImage img = (byMip != null && m < byMip.length) ? byMip[m] : (m == 0 ? orig : null);
                    if (img != null && img.format() == NativeImage.Format.RGBA
                            && img.getWidth() >= dim && img.getHeight() >= dim) {
                        long ptr = img.getPointer();
                        int pitch = img.getWidth() * 4;
                        FFI.callV(fnUpdate, ctx, newTex, subres, NULL, ptr, pitch, 0);
                        prevPtr = ptr;
                        prevDim = dim;
                        prevRowPitch = pitch;
                    } else if (prevPtr != NULL && prevDim == dim * 2) {
                        long dstPtr = (prevPtr == mipScratch) ? mipScratch2 : mipScratch;
                        downsampleMip2x(prevPtr, prevRowPitch, dstPtr, dim, !opaque);
                        FFI.callV(fnUpdate, ctx, newTex, subres, NULL, dstPtr, dim * 4, 0);
                        prevPtr = dstPtr;
                        prevDim = dim;
                        prevRowPitch = dim * 4;
                    }
                }
            }

            if (hasFusedGrass) {
                NativeImage sideImg = SpriteAlpha.originalImage(eligible.get(grassSideIdx));
                NativeImage overImg = SpriteAlpha.originalImage(eligible.get(grassOverlayIdx));
                if (sideImg != null && overImg != null) {
                    long sidePtr = sideImg.getPointer();
                    long overPtr = overImg.getPointer();
                    int sidePitch = sideImg.getWidth() * 4;
                    int overPitch = overImg.getWidth() * 4;
                    for (int y = 0; y < tileSize; y++) {
                        long sRow = sidePtr + (long) y * sidePitch;
                        long oRow = overPtr + (long) y * overPitch;
                        long dRow = mipScratch + (long) y * tileSize * 4L;
                        for (int x = 0; x < tileSize; x++) {
                            int sp = memGetInt(sRow + (long) x * 4L);
                            int op = memGetInt(oRow + (long) x * 4L);
                            int oa = (op >>> 24) & 0xFF;
                            int outPx = oa >= 128 ? (0xFF000000 | (op & 0x00FFFFFF)) : (sp & 0x00FFFFFF);
                            memPutInt(dRow + (long) x * 4L, outPx);
                        }
                    }
                    FFI.callV(fnUpdate, ctx, newTex, grassFusedSlice * mips, NULL, mipScratch, tileSize * 4, 0);
                    long prevPtr = mipScratch;
                    for (int m = 1; m < mips; m++) {
                        int dim = Math.max(1, tileSize >> m);
                        long dstPtr = (prevPtr == mipScratch) ? mipScratch2 : mipScratch;
                        downsampleMip2x(prevPtr, (dim * 2) * 4, dstPtr, dim, false);
                        FFI.callV(fnUpdate, ctx, newTex, m + grassFusedSlice * mips, NULL, dstPtr, dim * 4, 0);
                        prevPtr = dstPtr;
                    }
                    flagsArr[grassFusedSlice] = FLAG_OPAQUE;
                } else {
                    grassFusedSlice = 0;
                }
            }

            releaseTextureOnly();
            texture = newTex;
            srv = newSrv;
            newTex = NULL;
            newSrv = NULL;
            int gen = ++generationCounter;
            currentLookup = new Lookup(gen, cols, rows, cellSlice, u0Arr, v0Arr, u1Arr, v1Arr,
                    flagsArr, sliceCount, tileSize,
                    grassSideSlice, grassOverlaySlice, grassFusedSlice);

            long vramKb = ((long) tileSize * tileSize * 4 * 4 / 3 * sliceCount) >> 10;
            DX11Mod.detail("[texarray] built {}x{}x{} ({} mips, ~{} KB VRAM, {} isotropic, {} leaves, fusedGrass={}, gen={})",
                    tileSize, tileSize, sliceCount, mips, vramKb, isoCount, leafCount, grassFusedSlice, gen);
        } catch (Throwable t) {
            DX11Mod.LOGGER.warn("[texarray] failed to build BlockTextureArray; falling back to vanilla atlas", t);
            D3D11.release(newSrv);
            D3D11.release(newTex);
            currentLookup = null;
        } finally {
            if (mipScratch != NULL) nmemFree(mipScratch);
            if (mipScratch2 != NULL) nmemFree(mipScratch2);
        }
    }

    private static int detectTileSize(List<TextureAtlasSprite> sprites) {
        Map<Integer, Integer> hist = new HashMap<>();
        for (int i = 0, n = sprites.size(); i < n; i++) {
            SpriteContents c = sprites.get(i).contents();
            int w = c.width();
            if (w == c.height() && w >= 8 && w <= MAX_TILE_SIZE && (w & (w - 1)) == 0) {
                hist.merge(w, 1, Integer::sum);
            }
        }
        int bestSize = 0, bestCount = 0;
        for (Map.Entry<Integer, Integer> e : hist.entrySet()) {
            if (e.getValue() > bestCount) {
                bestCount = e.getValue();
                bestSize = e.getKey();
            }
        }
        return bestSize;
    }

    private static void downsampleMip2x(long src, int srcPitch, long dst, int dstDim, boolean cutout) {
        for (int y = 0; y < dstDim; y++) {
            long row0 = src + (long) (y * 2) * srcPitch;
            long row1 = row0 + srcPitch;
            long outRow = dst + (long) y * dstDim * 4L;
            for (int x = 0; x < dstDim; x++) {
                int ox = x * 8;
                int p00 = memGetInt(row0 + ox);
                int p10 = memGetInt(row0 + ox + 4);
                int p01 = memGetInt(row1 + ox);
                int p11 = memGetInt(row1 + ox + 4);
                int a00 = (p00 >>> 24) & 0xFF, a10 = (p10 >>> 24) & 0xFF;
                int a01 = (p01 >>> 24) & 0xFF, a11 = (p11 >>> 24) & 0xFF;
                int aSum = a00 + a10 + a01 + a11;
                int outA;
                if (cutout) {
                    int opaqueCount = (a00 >= 128 ? 1 : 0) + (a10 >= 128 ? 1 : 0)
                            + (a01 >= 128 ? 1 : 0) + (a11 >= 128 ? 1 : 0);
                    outA = opaqueCount >= 2 ? 255 : (aSum >>> 2);
                } else {
                    outA = aSum >>> 2;
                }
                int r, g, b;
                if (cutout && aSum > 0) {
                    r = (((p00 & 0xFF) * a00) + ((p10 & 0xFF) * a10) + ((p01 & 0xFF) * a01) + ((p11 & 0xFF) * a11)) / aSum;
                    g = ((((p00 >>> 8) & 0xFF) * a00) + (((p10 >>> 8) & 0xFF) * a10) + (((p01 >>> 8) & 0xFF) * a01) + (((p11 >>> 8) & 0xFF) * a11)) / aSum;
                    b = ((((p00 >>> 16) & 0xFF) * a00) + (((p10 >>> 16) & 0xFF) * a10) + (((p01 >>> 16) & 0xFF) * a01) + (((p11 >>> 16) & 0xFF) * a11)) / aSum;
                } else {
                    r = ((p00 & 0xFF) + (p10 & 0xFF) + (p01 & 0xFF) + (p11 & 0xFF)) >>> 2;
                    g = (((p00 >>> 8) & 0xFF) + ((p10 >>> 8) & 0xFF) + ((p01 >>> 8) & 0xFF) + ((p11 >>> 8) & 0xFF)) >>> 2;
                    b = (((p00 >>> 16) & 0xFF) + ((p10 >>> 16) & 0xFF) + ((p01 >>> 16) & 0xFF) + ((p11 >>> 16) & 0xFF)) >>> 2;
                }
                memPutInt(outRow + (long) x * 4L, (outA << 24) | (b << 16) | (g << 8) | r);
            }
        }
    }

    private static void ensureSamplers(long dev) {
        if (samplerDevice == dev && solidWrapSampler != NULL && cutoutWrapSampler != NULL && cutoutPointWrapSampler != NULL) return;
        D3D11.release(solidWrapSampler);
        D3D11.release(cutoutWrapSampler);
        D3D11.release(cutoutPointWrapSampler);
        solidWrapSampler = cutoutWrapSampler = cutoutPointWrapSampler = NULL;
        samplerDevice = dev;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 52);
            PointerBuffer p = stack.callocPointer(1);

            desc.putInt(0, VisBuffer.terrainSolidFilter())
                .putInt(4, D3D11_TEXTURE_ADDRESS_WRAP)
                .putInt(8, D3D11_TEXTURE_ADDRESS_WRAP)
                .putInt(12, D3D11_TEXTURE_ADDRESS_CLAMP)
                .putFloat(16, 0.0f)
                .putInt(20, 1)
                .putInt(24, D3D11_COMPARISON_ALWAYS)
                .putFloat(44, 0.0f)
                .putFloat(48, Float.MAX_VALUE);
            check(FFI.com(dev, ID3D11Device_CreateSamplerState, "ippp", memAddress(desc), memAddress(p)),
                    "CreateSamplerState(texarray solid wrap)");
            solidWrapSampler = p.get(0);

            desc.putInt(0, D3D11_FILTER_MIN_MAG_POINT_MIP_LINEAR);
            check(FFI.com(dev, ID3D11Device_CreateSamplerState, "ippp", memAddress(desc), memAddress(p)),
                    "CreateSamplerState(texarray cutout wrap)");
            cutoutWrapSampler = p.get(0);

            desc.putInt(0, D3D11_FILTER_MIN_MAG_MIP_POINT);
            check(FFI.com(dev, ID3D11Device_CreateSamplerState, "ippp", memAddress(desc), memAddress(p)),
                    "CreateSamplerState(texarray cutout point wrap)");
            cutoutPointWrapSampler = p.get(0);
        }
    }

    private static boolean isLeafPath(String path) {
        return path.endsWith("_leaves");
    }

    private static boolean isOverlayPath(String path) {
        return path.endsWith("_overlay");
    }

    private static boolean isOrePath(String path) {
        return path.endsWith("_ore") || path.endsWith("ancient_debris_side") || path.endsWith("ancient_debris_top");
    }

    private static boolean isMicroFoliagePath(String path) {
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        return switch (name) {
            case "leaf_litter", "wildflowers", "wildflowers_stem", "pink_petals", "pink_petals_stem",
                 "short_grass", "tall_grass_bottom", "tall_grass_top",
                 "short_dry_grass", "tall_dry_grass",
                 "fern", "large_fern_bottom", "large_fern_top",
                 "seagrass", "tall_seagrass_bottom", "tall_seagrass_top",
                 "kelp", "kelp_plant", "bush", "firefly_bush", "dead_bush",
                 "mangrove_propagule_hanging", "hanging_roots", "glow_lichen", "sculk_vein",
                 "cave_vines", "cave_vines_plant", "cave_vines_lit", "cave_vines_plant_lit" -> true;
            default -> name.startsWith("pointed_dripstone_");
        };
    }

    private static boolean isIsotropicPath(String path) {
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        return switch (name) {
            case "grass_block_top", "stone", "dirt", "coarse_dirt", "rooted_dirt",
                 "sand", "red_sand", "gravel", "snow", "powder_snow",
                 "granite", "diorite", "andesite", "tuff", "calcite", "dripstone_block",
                 "deepslate", "deepslate_top", "cobblestone", "mossy_cobblestone",
                 "clay", "mud", "packed_mud", "moss_block", "pale_moss_block",
                 "mycelium_top", "podzol_top", "netherrack", "end_stone",
                 "soul_sand", "soul_soil", "blackstone", "blackstone_top",
                 "basalt_top", "smooth_basalt", "ice", "packed_ice", "blue_ice",
                 "terracotta", "bedrock", "sandstone_top", "sandstone_bottom",
                 "red_sandstone_top", "red_sandstone_bottom", "sculk", "sponge", "wet_sponge",
                 "mangrove_roots_side", "mangrove_roots_top" -> true;
            default -> name.endsWith("_concrete_powder") || name.endsWith("_concrete")
                    || name.endsWith("_wool") || name.endsWith("_terracotta") && !name.endsWith("_glazed_terracotta");
        };
    }

    private static void releaseTextureOnly() {
        long oldSrv = srv, oldTex = texture;
        srv = NULL;
        texture = NULL;
        D3D11.release(oldSrv);
        D3D11.release(oldTex);
    }

    static void releaseGpu() {
        releaseTextureOnly();
        long s1 = solidWrapSampler, s2 = cutoutWrapSampler, s3 = cutoutPointWrapSampler;
        solidWrapSampler = cutoutWrapSampler = cutoutPointWrapSampler = samplerDevice = NULL;
        D3D11.release(s1);
        D3D11.release(s2);
        D3D11.release(s3);
    }

    static void close() {
        currentLookup = null;
        releaseGpu();
    }
}
