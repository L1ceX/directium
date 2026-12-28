package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.dx11mod.CutoutDowngrade;
import dev.dx11mod.backend.TerrainMesh;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

@Mixin(SectionCompiler.class)
public abstract class SectionCompilerMixin implements CutoutDowngrade.LayerProvider {
    @Unique
    private static final class CompileCtx {
        dev.dx11mod.MeshCaches.Region cachedRegion;
        SectionBufferBuilderPack pack;
        Map<ChunkSectionLayer, BufferBuilder> builders;
        BufferBuilder cutoutBuilder;
        int bx, by, bz;
        final int[] counts = new int[DX11MOD$LAYERS.length];
        dev.dx11mod.api.Dx11BlockIdProvider ids;
    }

    @Unique
    private static final ChunkSectionLayer[] DX11MOD$LAYERS = ChunkSectionLayer.values();
    @Unique
    private static final boolean DX11MOD$INDIGO = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("fabric-renderer-indigo");

    @Unique
    private static final ThreadLocal<CompileCtx> DX11MOD$CTX = ThreadLocal.withInitial(CompileCtx::new);

    @Shadow
    private BufferBuilder getOrBeginLayer(Map<ChunkSectionLayer, BufferBuilder> builders,
                                          SectionBufferBuilderPack pack, ChunkSectionLayer layer) {
        throw new AssertionError();
    }

    @Override
    public BufferBuilder dx11mod$getOrBeginSolid(Map<ChunkSectionLayer, BufferBuilder> builders,
                                               SectionBufferBuilderPack pack) {
        return getOrBeginLayer(builders, pack, ChunkSectionLayer.SOLID);
    }

    @Inject(method = "compile", at = @At("HEAD"), require = 0)
    private void dx11mod$beginSprites(SectionPos sectionPos, RenderSectionRegion region,
                                      com.mojang.blaze3d.vertex.VertexSorting sorting,
                                      SectionBufferBuilderPack pack,
                                      CallbackInfoReturnable<SectionCompiler.Results> cir) {
        CompileCtx ctx = DX11MOD$CTX.get();
        ctx.cachedRegion = region instanceof dev.dx11mod.MeshCaches.Region r ? r : null;
        ctx.pack = pack;
        ctx.builders = null;
        ctx.cutoutBuilder = null;
        ctx.ids = dev.dx11mod.api.Dx11ModApi.blockIdProvider();
        dev.dx11mod.SpriteActivity.beginSection();
        dev.dx11mod.FrameStats.beginBuild();
    }

    @Inject(method = "getOrBeginLayer", at = @At("RETURN"), require = 0)
    private void dx11mod$trackLayerBuilder(Map<ChunkSectionLayer, BufferBuilder> builders,
                                           SectionBufferBuilderPack pack, ChunkSectionLayer layer,
                                           CallbackInfoReturnable<BufferBuilder> cir) {
        CompileCtx ctx = DX11MOD$CTX.get();
        ctx.builders = builders;
        BufferBuilder builder = cir.getReturnValue();
        if (layer == ChunkSectionLayer.CUTOUT) {
            ctx.cutoutBuilder = builder;
        }
        if ((layer == ChunkSectionLayer.SOLID || layer == ChunkSectionLayer.CUTOUT)
                && TerrainMesh.active()
                && ctx.ids == null
                && builder instanceof dev.dx11mod.VertexBatch batch
                && !batch.dx11mod$hasCompactSink()
                && batch.dx11mod$vertexCount() == 0) {
            batch.dx11mod$enableCompactSink(layer == ChunkSectionLayer.SOLID ? TerrainMesh.solidSink() : TerrainMesh.cutoutSink());
        }
    }

    @Inject(method = "compile", at = @At("RETURN"))
    private void dx11mod$compactMeshes(CallbackInfoReturnable<SectionCompiler.Results> cir) {
        CompileCtx ctx = DX11MOD$CTX.get();
        ctx.cachedRegion = null;
        ctx.pack = null;
        ctx.ids = null;
        ctx.builders = null;
        ctx.cutoutBuilder = null;
        ((dev.dx11mod.SectionSprites) (Object) cir.getReturnValue()).dx11mod$setSprites(dev.dx11mod.SpriteActivity.endSection());
        boolean stats = dev.dx11mod.FrameStats.isEnabled();
        long converted = stats ? System.nanoTime() : 0L;
        if (TerrainMesh.active()) dx11mod$compact(cir.getReturnValue());
        if (stats) dev.dx11mod.FrameStats.endBuild(System.nanoTime() - converted);
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"),
            require = 0)
    private BlockState dx11mod$trackBlockPos(RenderSectionRegion region, BlockPos pos, Operation<BlockState> original) {
        CompileCtx ctx = DX11MOD$CTX.get();
        ctx.bx = pos.getX();
        ctx.by = pos.getY();
        ctx.bz = pos.getZ();
        return original.call(region, pos);
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;getRenderShape()Lnet/minecraft/world/level/block/RenderShape;"),
            require = 0)
    private RenderShape dx11mod$skipOccludedModel(BlockState state, Operation<RenderShape> original) {
        if (state.isSolidRender()) {
            CompileCtx ctx = DX11MOD$CTX.get();
            dev.dx11mod.MeshCaches.Region cached = ctx.cachedRegion;
            if (cached != null && cached.dx11mod$allNeighborsSolid(ctx.bx, ctx.by, ctx.bz)) {
                return RenderShape.INVISIBLE;
            }
        }
        dev.dx11mod.api.Dx11BlockIdProvider ids = DX11MOD$INDIGO ? DX11MOD$CTX.get().ids : null;
        int code = ids == null ? -1 : ids.blockCode(state);
        if (code < 0) return original.call(state);
        CompileCtx ctx = DX11MOD$CTX.get();
        for (int i = 0; i < ctx.counts.length; i++) {
            ctx.counts[i] = ctx.builders != null && ctx.builders.get(DX11MOD$LAYERS[i]) instanceof dev.dx11mod.VertexBatch batch ? batch.dx11mod$vertexCount() : 0;
        }
        RenderShape shape = original.call(state);
        if (ctx.builders != null) {
            for (int i = 0; i < ctx.counts.length; i++) {
                if (ctx.builders.get(DX11MOD$LAYERS[i]) instanceof dev.dx11mod.VertexBatch batch) dx11mod$stamp(batch, ctx.counts[i], code);
            }
        }
        return shape;
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/block/BlockRenderDispatcher;renderBatched(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/BlockAndTintGetter;Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;ZLjava/util/List;)V"),
            require = 0)
    private void dx11mod$blockIds(BlockRenderDispatcher dispatcher, BlockState state,
                                  BlockPos pos, BlockAndTintGetter level, PoseStack pose,
                                  VertexConsumer consumer, boolean checkSides, java.util.List<BlockModelPart> parts,
                                  Operation<Void> original) {
        dev.dx11mod.api.Dx11BlockIdProvider ids = DX11MOD$CTX.get().ids;
        if (ids == null) {
            if (CutoutDowngrade.ENABLED) {
                CompileCtx ctx = DX11MOD$CTX.get();
                if (consumer == ctx.cutoutBuilder && ctx.builders != null && ctx.pack != null) {
                    CutoutDowngrade.beginBlock(consumer, this, ctx.builders, ctx.pack);
                    try {
                        original.call(dispatcher, state, pos, level, pose, consumer, checkSides, parts);
                    } finally {
                        CutoutDowngrade.endBlock();
                    }
                    return;
                }
            }
            original.call(dispatcher, state, pos, level, pose, consumer, checkSides, parts);
            return;
        }
        int code = ids.blockCode(state);
        int before = code >= 0 && consumer instanceof dev.dx11mod.VertexBatch batch ? batch.dx11mod$vertexCount() : -1;
        original.call(dispatcher, state, pos, level, pose, consumer, checkSides, parts);
        if (before >= 0) dx11mod$stamp((dev.dx11mod.VertexBatch) consumer, before, code);
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/block/BlockRenderDispatcher;renderLiquid(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/BlockAndTintGetter;Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"),
            require = 0)
    private void dx11mod$liquidIds(BlockRenderDispatcher dispatcher, BlockPos pos,
                                   BlockAndTintGetter level, VertexConsumer consumer,
                                   BlockState state, FluidState fluid, Operation<Void> original) {
        CompileCtx ctx = DX11MOD$CTX.get();
        dev.dx11mod.MeshCaches.Region cached = ctx.cachedRegion;
        if (cached != null && cached.dx11mod$allNeighborsSameFluid(ctx.bx, ctx.by, ctx.bz, state, fluid.getType())) {
            return;
        }
        dev.dx11mod.api.Dx11BlockIdProvider ids = ctx.ids;
        if (ids == null) {
            original.call(dispatcher, pos, level, consumer, state, fluid);
            return;
        }
        int code = ids.fluidCode(fluid);
        int before = code >= 0 && consumer instanceof dev.dx11mod.VertexBatch batch ? batch.dx11mod$vertexCount() : -1;
        original.call(dispatcher, pos, level, consumer, state, fluid);
        if (before >= 0) dx11mod$stamp((dev.dx11mod.VertexBatch) consumer, before, code);
    }

    @org.spongepowered.asm.mixin.Unique
    private static void dx11mod$stamp(dev.dx11mod.VertexBatch batch, int before, int code) {
        if (batch.dx11mod$hasCompactSink()) return;
        int after = batch.dx11mod$vertexCount();
        long last = batch.dx11mod$lastVertex();
        int size = batch.dx11mod$vertexSize();
        if (after <= before || last == 0 || size != DefaultVertexFormat.BLOCK.getVertexSize()) return;
        for (int v = before; v < after; v++) {
            int corner = v & 3;
            byte b = corner == 0 ? (byte) code : corner == 1 ? (byte) (code >> 8) : (byte) 255;
            MemoryUtil.memPutByte(last - (long) (after - 1 - v) * size + 15, b);
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private static void dx11mod$compact(SectionCompiler.Results results) {
        long solidAddr = 0L, cutoutAddr = 0L;
        int solidVerts = 0, cutoutVerts = 0;
        int[] solidGroups = null, cutoutGroups = null;
        for (Map.Entry<ChunkSectionLayer, MeshData> entry : results.renderedLayers.entrySet()) {
            MeshData mesh = entry.getValue();
            if (mesh.drawState().format() != DefaultVertexFormat.BLOCK) continue;
            ChunkSectionLayer layer = entry.getKey();
            boolean groupFaces = layer == ChunkSectionLayer.SOLID || layer == ChunkSectionLayer.CUTOUT;
            java.nio.ByteBuffer vb = mesh.vertexBuffer();
            long addr = MemoryUtil.memAddress(vb);
            int verts = mesh.drawState().vertexCount();
            boolean direct = vb.remaining() == verts * TerrainMesh.COMPACT_STRIDE;
            TerrainMesh.Prepared prepared = direct ? TerrainMesh.peekPrepared(addr, vb.remaining()) : null;
            int[] groups = prepared != null ? prepared.groups() : TerrainMesh.prepareInPlace(addr, verts, groupFaces);
            if (layer == ChunkSectionLayer.SOLID) {
                solidAddr = addr;
                solidVerts = verts;
                solidGroups = groups;
            } else if (layer == ChunkSectionLayer.CUTOUT) {
                cutoutAddr = addr;
                cutoutVerts = verts;
                cutoutGroups = groups;
            }
        }
        long primary = solidAddr != 0L ? solidAddr : cutoutAddr;
        if (primary != 0L && dev.dx11mod.backend.VoxelLod.enabled()) {
            dev.dx11mod.backend.VoxelLod.buildForSection(primary, solidAddr, solidVerts, solidGroups, cutoutAddr, cutoutVerts, cutoutGroups);
        }
    }
}
