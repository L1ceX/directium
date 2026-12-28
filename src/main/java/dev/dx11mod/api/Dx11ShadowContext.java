package dev.dx11mod.api;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.function.Function;

public interface Dx11ShadowContext {
    Dx11Gpu gpu();
    GpuTextureView terrainAtlas();
    GpuSampler terrainAtlasSampler();

    ByteBuffer frameHeader();

    void drawTerrainShadow(
            String passLabel,
            GpuTextureView colorTarget,
            int clearArgb,
            GpuTextureView depthTarget,
            double clearDepth,
            GpuBufferSlice shadowProjection,
            float[] shadowModelView16,
            double shadowDistance,
            Function<RenderPipeline, @Nullable Dx11PipelineHandle> pipelineForLayer,
            @Nullable Runnable afterOpaque
    );

    @FunctionalInterface
    interface SectionFilter {
        boolean test(double x, double y, double z);
    }

    default void drawTerrainShadow(
            String passLabel,
            GpuTextureView colorTarget,
            int clearArgb,
            GpuTextureView depthTarget,
            double clearDepth,
            GpuBufferSlice shadowProjection,
            float[] shadowModelView16,
            double shadowDistance,
            Function<RenderPipeline, @Nullable Dx11PipelineHandle> pipelineForLayer,
            @Nullable Runnable afterOpaque,
            SectionFilter filter
    ) {
        drawTerrainShadow(passLabel, colorTarget, clearArgb, depthTarget, clearDepth, shadowProjection,
                shadowModelView16, shadowDistance, pipelineForLayer, afterOpaque);
    }
}
