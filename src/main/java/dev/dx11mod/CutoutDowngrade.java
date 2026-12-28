package dev.dx11mod;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.jspecify.annotations.Nullable;

import java.util.Map;

public final class CutoutDowngrade {
    public static final boolean ENABLED = !"false".equals(System.getProperty("dx11mod.cutoutDowngrade"));

    private CutoutDowngrade() {}

    public interface LayerProvider {
        BufferBuilder dx11mod$getOrBeginSolid(Map<ChunkSectionLayer, BufferBuilder> builders,
                                              SectionBufferBuilderPack pack);
    }

    private static final class Context {
        @Nullable VertexConsumer activeCutout;
        @Nullable BufferBuilder solid;
        @Nullable LayerProvider provider;
        @Nullable Map<ChunkSectionLayer, BufferBuilder> builders;
        @Nullable SectionBufferBuilderPack pack;
        boolean indigoOpaqueSprite;
    }

    private static final ThreadLocal<Context> CTX = ThreadLocal.withInitial(Context::new);

    public static void setIndigoOpaqueSprite(boolean opaque) {
        CTX.get().indigoOpaqueSprite = opaque;
    }

    public static boolean consumeIndigoOpaqueSprite() {
        Context ctx = CTX.get();
        boolean v = ctx.indigoOpaqueSprite;
        ctx.indigoOpaqueSprite = false;
        return v;
    }

    public static void beginBlock(VertexConsumer cutoutConsumer, LayerProvider provider,
                                  Map<ChunkSectionLayer, BufferBuilder> builders,
                                  SectionBufferBuilderPack pack) {
        Context ctx = CTX.get();
        ctx.activeCutout = cutoutConsumer;
        ctx.provider = provider;
        ctx.builders = builders;
        ctx.pack = pack;
        ctx.solid = builders.get(ChunkSectionLayer.SOLID);
    }

    public static void endBlock() {
        Context ctx = CTX.get();
        ctx.activeCutout = null;
        ctx.solid = null;
        ctx.provider = null;
        ctx.builders = null;
        ctx.pack = null;
    }

    public static VertexConsumer maybeDowngrade(VertexConsumer consumer, BakedQuad quad) {
        Context ctx = CTX.get();
        if (ctx.activeCutout != consumer) return consumer;
        if (!SpriteAlpha.isOpaque(quad.sprite())) return consumer;
        BufferBuilder solid = ctx.solid;
        if (solid == null) {
            solid = ctx.provider.dx11mod$getOrBeginSolid(ctx.builders, ctx.pack);
            ctx.solid = solid;
        }
        return solid;
    }
}
