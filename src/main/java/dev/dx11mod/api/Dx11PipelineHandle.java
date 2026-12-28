package dev.dx11mod.api;

import com.mojang.blaze3d.pipeline.RenderPipeline;

public interface Dx11PipelineHandle extends AutoCloseable {
    RenderPipeline vanillaPipeline();
    Dx11CompiledProgram compiledProgram();
    boolean isValid();
    long vertexShader();
    long pixelShader();
    long inputLayout();
    long blendState();
    long depthState();
    long rasterState();

    @Override
    void close();
}
