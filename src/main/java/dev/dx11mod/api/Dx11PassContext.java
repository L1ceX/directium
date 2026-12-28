package dev.dx11mod.api;

import org.jspecify.annotations.Nullable;

import java.util.Map;

public interface Dx11PassContext {
    int width();
    int height();
    long defaultColorRtv();
    long defaultDsv();

    long boundTextureSrv(String name);

    long boundSampler(String name);

    @Nullable Map<String, Long> directShaderResources();

    boolean copyUniformSlice(String name, long dstAddress, int maxBytes);
}
