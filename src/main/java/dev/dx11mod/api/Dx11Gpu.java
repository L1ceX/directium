package dev.dx11mod.api;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

public interface Dx11Gpu {
    String adapterName();
    String vendor();
    String renderer();
    long dedicatedVideoMemoryBytes();
    int featureLevel();
    int backBufferWidth();
    int backBufferHeight();
    long nativeDevice();
    long nativeContext();
    long nativeContext1();

    Dx11TextureResource createTexture(Dx11TextureDesc desc);
    Dx11BufferResource createBuffer(Dx11BufferDesc desc);

    long createSampler(int filter, int addressU, int addressV, int addressW, int comparisonFunc, int maxAnisotropy, float maxLod);
    default long createSampler(int filter, int address, int comparisonFunc) {
        return createSampler(filter, address, address, address, comparisonFunc, 1, Float.MAX_VALUE);
    }

    long createBlendState(boolean enabled, int srcBlend, int dstBlend, int blendOp,
                          int srcAlpha, int dstAlpha, int blendOpAlpha, int writeMask);

    long createIndependentBlendState(boolean[] enabled, int[] srcColor, int[] dstColor, int[] opColor,
                                     int[] srcAlpha, int[] dstAlpha, int[] opAlpha, int[] writeMasks);

    long createDepthStencilState(boolean depthEnable, boolean depthWrite, int depthFunc);
    long createRasterizerState(int fillMode, int cullMode, boolean scissorEnable, boolean depthClip);

    void addRefNative(long comPointer);
    void releaseNative(long comPointer);

    Dx11ShaderService newShaderCompiler();
    Dx11CompiledProgram compileProgramForFormat(Dx11CompiledProgram base, VertexFormat format);

    Dx11PipelineHandle createPipeline(RenderPipeline vanilla, Dx11CompiledProgram program,
                                      long customBlendState, @Nullable Dx11PipelineBinder binder);

    Dx11PipelineHandle createVanillaPassWrapper(RenderPipeline vanilla, @Nullable Dx11PipelineBinder binder);

    Dx11PipelineHandle createSuppressedPipeline(RenderPipeline vanilla);

    void drawFullscreenCopy(long srcSrv, long targetRtv, int width, int height, long customBlendState);

    void drawHandDepthMerge(long baseDepthSrv, long handDepthSrv, long targetRtv, int width, int height);

    void invalidateEncoderState();
    void rebindMainRenderTarget();
    void setFullscreenState();

    void setRenderTargets(long[] rtvs, long dsv);
    void clearRtv(long rtv, float r, float g, float b, float a);
    void clearDsv(long dsv, int clearFlags, float depth, int stencil);
    void setViewport(float x, float y, float width, float height);
    void setScissor(int left, int top, int right, int bottom);

    void setGraphicsShaders(long vertexShader, long pixelShader, long geometryShader, long inputLayout);
    void setBlendState(long blendState, float blendR, float blendG, float blendB, float blendA, int sampleMask);
    void setDepthStencilState(long depthStencilState, int stencilRef);
    void setRasterizerState(long rasterizerState);
    void setTopology(int d3dTopology);
    void setVertexBuffer(int slot, long nativeBuffer, int stride, int offset);
    void setIndexBuffer(long nativeBuffer, int dxgiFormat, int offset);

    void bindVsConstantBuffers(int startSlot, long[] buffers);
    void bindPsConstantBuffers(int startSlot, long[] buffers);
    void bindVsShaderResources(int startSlot, long[] srvs);
    void bindPsShaderResources(int startSlot, long[] srvs);
    void bindVsSamplers(int startSlot, long[] samplers);
    void bindPsSamplers(int startSlot, long[] samplers);

    void drawFullscreenTriangle();
    void draw(int vertexCount, int startVertex);
    void drawIndexed(int indexCount, int startIndex, int baseVertex);

    void setComputeShader(@Nullable Dx11ComputeShader shader);
    void bindCsConstantBuffers(int startSlot, long[] buffers);
    void bindCsShaderResources(int startSlot, long[] srvs);
    void bindCsSamplers(int startSlot, long[] samplers);
    void bindCsUnorderedAccess(int startSlot, long[] uavs, int @Nullable [] initialCounts);
    void clearUavUint(long uav, int v0, int v1, int v2, int v3);
    void clearUavFloat(long uav, float v0, float v1, float v2, float v3);
    void dispatch(int groupsX, int groupsY, int groupsZ);
    void dispatchIndirect(Dx11BufferResource argsBuffer, int alignedByteOffset);
    void unbindCompute();

    void copyResource(long dstResource, long srcResource);
    void copySubresourceRegion(long dstResource, int dstSubresource, int dstX, int dstY, int dstZ,
                               long srcResource, int srcSubresource);
    void generateMips(long srv);

    long mainColorNativeResource();
    long mainColorRtv();
    long mainColorSrv();
    long mainDepthNativeResource();
    long mainDepthDsv();
    long mainDepthSrv();

    int mainColorWidth();
    int mainColorHeight();

    long nativeResource(GpuTexture texture);
    long nativeSrv(GpuTextureView view);
    long nativeRtv(GpuTextureView view);
    long nativeDsv(GpuTextureView view);
    long nativeSampler(GpuSampler sampler);

    long terrainAtlasSrv();
    long lightmapSrv();

    ByteBuffer terrainFrameHeader();

    int terrainPageCount();

    long terrainPageSrv(int index);

    long terrainSectionTableSrv();

    int terrainSectionCapacity();
}
