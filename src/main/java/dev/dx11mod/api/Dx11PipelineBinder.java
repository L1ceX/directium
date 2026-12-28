package dev.dx11mod.api;

public interface Dx11PipelineBinder {
    void bindTargets(Dx11Gpu gpu);

    void bindResources(Dx11Gpu gpu, Dx11PipelineHandle pipeline, Dx11PassContext pass);

    default boolean ownsResources() {
        return true;
    }
}
