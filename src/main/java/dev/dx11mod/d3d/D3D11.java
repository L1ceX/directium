package dev.dx11mod.d3d;

import org.lwjgl.system.SharedLibrary;

import static org.lwjgl.system.APIUtil.apiCreateLibrary;
import static org.lwjgl.system.MemoryUtil.*;

public final class D3D11 {
    private D3D11() {}

    private static SharedLibrary d3d11;
    private static SharedLibrary d3dcompiler;

    public static synchronized long fn(String name) {
        if (d3d11 == null) d3d11 = apiCreateLibrary("d3d11.dll");
        long address = d3d11.getFunctionAddress(name);
        if (address == NULL) throw new IllegalStateException("d3d11.dll does not export " + name);
        return address;
    }

    public static synchronized long compilerFn(String name) {
        if (d3dcompiler == null) d3dcompiler = apiCreateLibrary("d3dcompiler_47.dll");
        long address = d3dcompiler.getFunctionAddress(name);
        if (address == NULL) throw new IllegalStateException("d3dcompiler_47.dll does not export " + name);
        return address;
    }

    public static final int D3D_DRIVER_TYPE_HARDWARE = 1;
    public static final int D3D11_CREATE_DEVICE_DEBUG = 0x2;
    public static final int D3D11_CREATE_DEVICE_BGRA_SUPPORT = 0x20;
    public static final int D3D11_SDK_VERSION = 7;
    public static final int D3D_FEATURE_LEVEL_11_0 = 0xb000;
    public static final int D3D_FEATURE_LEVEL_11_1 = 0xb100;

    public static final int DXGI_FORMAT_UNKNOWN = 0;
    public static final int DXGI_FORMAT_R32G32B32A32_FLOAT = 2;
    public static final int DXGI_FORMAT_R32G32B32A32_UINT = 3;
    public static final int DXGI_FORMAT_R16G16B16A16_FLOAT = 10;
    public static final int DXGI_FORMAT_R16G16B16A16_UNORM = 11;
    public static final int DXGI_FORMAT_R32G32_FLOAT = 16;
    public static final int DXGI_FORMAT_R11G11B10_FLOAT = 26;
    public static final int DXGI_FORMAT_R8G8B8A8_UNORM = 28;
    public static final int DXGI_FORMAT_R8G8B8A8_UNORM_SRGB = 29;
    public static final int DXGI_FORMAT_R8G8B8A8_SNORM = 31;
    public static final int DXGI_FORMAT_R16G16_FLOAT = 34;
    public static final int DXGI_FORMAT_R32_TYPELESS = 39;
    public static final int DXGI_FORMAT_D32_FLOAT = 40;
    public static final int DXGI_FORMAT_R32_FLOAT = 41;
    public static final int DXGI_FORMAT_R32_UINT = 42;
    public static final int DXGI_FORMAT_R32_SINT = 43;
    public static final int DXGI_FORMAT_R24G8_TYPELESS = 44;
    public static final int DXGI_FORMAT_D24_UNORM_S8_UINT = 45;
    public static final int DXGI_FORMAT_R24_UNORM_X8_TYPELESS = 46;
    public static final int DXGI_FORMAT_R16_FLOAT = 54;
    public static final int DXGI_FORMAT_R16_UINT = 57;
    public static final int DXGI_FORMAT_R8_UNORM = 61;
    public static final int DXGI_FORMAT_R8_SINT = 64;
    public static final int DXGI_FORMAT_B8G8R8A8_UNORM = 87;
    public static final int DXGI_USAGE_RENDER_TARGET_OUTPUT = 0x20;
    public static final int DXGI_SWAP_EFFECT_DISCARD = 0;
    public static final int DXGI_SWAP_EFFECT_FLIP_DISCARD = 4;
    public static final int DXGI_MWA_NO_WINDOW_CHANGES = 0x1;
    public static final int DXGI_MWA_NO_ALT_ENTER = 0x2;
    public static final int DXGI_SWAP_CHAIN_FLAG_ALLOW_TEARING = 2048;
    public static final int DXGI_PRESENT_ALLOW_TEARING = 0x200;
    public static final int DXGI_STATUS_OCCLUDED = 0x087A0001;

    public static final int D3D11_USAGE_DEFAULT = 0;
    public static final int D3D11_USAGE_DYNAMIC = 2;
    public static final int D3D11_USAGE_STAGING = 3;

    public static final int D3D11_BIND_VERTEX_BUFFER = 0x1;
    public static final int D3D11_BIND_INDEX_BUFFER = 0x2;
    public static final int D3D11_BIND_CONSTANT_BUFFER = 0x4;
    public static final int D3D11_BIND_SHADER_RESOURCE = 0x8;
    public static final int D3D11_BIND_RENDER_TARGET = 0x20;
    public static final int D3D11_BIND_DEPTH_STENCIL = 0x40;

    public static final int D3D11_CPU_ACCESS_WRITE = 0x10000;
    public static final int D3D11_CPU_ACCESS_READ = 0x20000;
    public static final int D3D11_RESOURCE_MISC_GENERATE_MIPS = 0x1;
    public static final int D3D11_RESOURCE_MISC_TEXTURECUBE = 0x4;
    public static final int D3D11_BIND_UNORDERED_ACCESS = 0x80;
    public static final int D3D11_RESOURCE_MISC_DRAWINDIRECT_ARGS = 0x10;
    public static final int D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS = 0x20;
    public static final int D3D11_RESOURCE_MISC_BUFFER_STRUCTURED = 0x40;
    public static final int D3D11_SRV_DIMENSION_BUFFEREX = 11;
    public static final int D3D11_BUFFEREX_SRV_FLAG_RAW = 1;
    public static final int D3D11_UAV_DIMENSION_BUFFER = 1;
    public static final int D3D11_UAV_DIMENSION_TEXTURE2D = 4;
    public static final int D3D11_UAV_DIMENSION_TEXTURE2DARRAY = 5;
    public static final int D3D11_UAV_DIMENSION_TEXTURE3D = 8;
    public static final int D3D11_BUFFER_UAV_FLAG_RAW = 1;

    public static final int D3D11_MAP_READ = 1;
    public static final int D3D11_MAP_WRITE_DISCARD = 4;
    public static final int D3D11_MAP_WRITE_NO_OVERWRITE = 5;

    public static final int D3D11_SRV_DIMENSION_BUFFER = 1;
    public static final int D3D11_SRV_DIMENSION_TEXTURE2D = 4;
    public static final int D3D11_SRV_DIMENSION_TEXTURE2DARRAY = 5;
    public static final int D3D11_SRV_DIMENSION_TEXTURE3D = 8;
    public static final int D3D11_SRV_DIMENSION_TEXTURECUBE = 9;
    public static final int D3D11_RTV_DIMENSION_TEXTURE2D = 4;
    public static final int D3D11_RTV_DIMENSION_TEXTURE2DARRAY = 5;
    public static final int D3D11_RTV_DIMENSION_TEXTURE3D = 8;
    public static final int D3D11_DSV_DIMENSION_TEXTURE2D = 3;
    public static final int D3D11_CLEAR_DEPTH = 0x1;
    public static final int D3D11_CLEAR_STENCIL = 0x2;

    public static final int D3D11_COMPARISON_LESS = 2;
    public static final int D3D11_COMPARISON_EQUAL = 3;
    public static final int D3D11_COMPARISON_LESS_EQUAL = 4;
    public static final int D3D11_COMPARISON_GREATER = 5;
    public static final int D3D11_COMPARISON_ALWAYS = 8;

    public static final int D3D11_BLEND_ZERO = 1;
    public static final int D3D11_BLEND_ONE = 2;
    public static final int D3D11_BLEND_SRC_COLOR = 3;
    public static final int D3D11_BLEND_INV_SRC_COLOR = 4;
    public static final int D3D11_BLEND_SRC_ALPHA = 5;
    public static final int D3D11_BLEND_INV_SRC_ALPHA = 6;
    public static final int D3D11_BLEND_DEST_ALPHA = 7;
    public static final int D3D11_BLEND_INV_DEST_ALPHA = 8;
    public static final int D3D11_BLEND_DEST_COLOR = 9;
    public static final int D3D11_BLEND_INV_DEST_COLOR = 10;
    public static final int D3D11_BLEND_SRC_ALPHA_SAT = 11;
    public static final int D3D11_BLEND_BLEND_FACTOR = 14;
    public static final int D3D11_BLEND_INV_BLEND_FACTOR = 15;
    public static final int D3D11_BLEND_OP_ADD = 1;

    public static final int D3D11_FILL_WIREFRAME = 2;
    public static final int D3D11_FILL_SOLID = 3;
    public static final int D3D11_CULL_NONE = 1;
    public static final int D3D11_CULL_BACK = 3;
    public static final int D3D11_STENCIL_OP_KEEP = 1;

    public static final int D3D11_PRIMITIVE_TOPOLOGY_POINTLIST = 1;
    public static final int D3D11_PRIMITIVE_TOPOLOGY_LINELIST = 2;
    public static final int D3D11_PRIMITIVE_TOPOLOGY_LINESTRIP = 3;
    public static final int D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST = 4;
    public static final int D3D11_PRIMITIVE_TOPOLOGY_TRIANGLESTRIP = 5;

    public static final int D3D11_TEXTURE_ADDRESS_WRAP = 1;
    public static final int D3D11_TEXTURE_ADDRESS_CLAMP = 3;
    public static final int D3D11_FILTER_MIN_MAG_MIP_POINT = 0x0;
    public static final int D3D11_FILTER_MIN_MAG_POINT_MIP_LINEAR = 0x1;
    public static final int D3D11_FILTER_MIN_LINEAR_MAG_POINT_MIP_POINT = 0x10;
    public static final int D3D11_FILTER_MIN_LINEAR_MAG_POINT_MIP_LINEAR = 0x11;
    public static final int D3D11_FILTER_MIN_MAG_MIP_LINEAR = 0x15;
    public static final int D3D11_FILTER_ANISOTROPIC = 0x55;

    public static final int D3D11_QUERY_EVENT = 0;
    public static final int D3D11_QUERY_TIMESTAMP = 2;
    public static final int D3D11_QUERY_TIMESTAMP_DISJOINT = 3;
    public static final int D3D11_QUERY_PIPELINE_STATISTICS = 4;

    public static final int E_INVALIDARG = 0x80070057;
    public static final int S_FALSE = 1;

    public static final int IUnknown_QueryInterface = 0;
    public static final int IUnknown_AddRef = 1;
    public static final int IUnknown_Release = 2;

    public static final int IDXGIObject_GetParent = 6;
    public static final int IDXGIDevice_GetAdapter = 7;
    public static final int IDXGIDevice1_SetMaximumFrameLatency = 12;
    public static final int IDXGIAdapter_GetDesc = 8;
    public static final int IDXGIFactory_MakeWindowAssociation = 8;
    public static final int IDXGIFactory_CreateSwapChain = 10;
    public static final int IDXGIFactory2_CreateSwapChainForHwnd = 15;
    public static final int IDXGISwapChain_Present = 8;
    public static final int IDXGISwapChain_GetBuffer = 9;
    public static final int IDXGISwapChain_ResizeBuffers = 13;

    public static final int ID3DBlob_GetBufferPointer = 3;
    public static final int ID3DBlob_GetBufferSize = 4;

    public static final int ID3D11Device_CreateBuffer = 3;
    public static final int ID3D11Device_CreateTexture2D = 5;
    public static final int ID3D11Device_CreateTexture3D = 6;
    public static final int ID3D11Device_CreateShaderResourceView = 7;
    public static final int ID3D11Device_CreateUnorderedAccessView = 8;
    public static final int ID3D11Device_CreateRenderTargetView = 9;
    public static final int ID3D11Device_CreateDepthStencilView = 10;
    public static final int ID3D11Device_CreateInputLayout = 11;
    public static final int ID3D11Device_CreateVertexShader = 12;
    public static final int ID3D11Device_CreateGeometryShader = 13;
    public static final int ID3D11Device_CreatePixelShader = 15;
    public static final int ID3D11Device_CreateComputeShader = 18;
    public static final int ID3D11Device_CreateBlendState = 20;
    public static final int ID3D11Device_CreateDepthStencilState = 21;
    public static final int ID3D11Device_CreateRasterizerState = 22;
    public static final int ID3D11Device_CreateSamplerState = 23;
    public static final int ID3D11Device_CreateQuery = 24;
    public static final int ID3D11Device_CheckFeatureSupport = 33;
    public static final int ID3D11Device_GetFeatureLevel = 37;
    public static final int ID3D11Device_GetDeviceRemovedReason = 39;

    public static final int ID3D11DeviceContext_VSSetConstantBuffers = 7;
    public static final int ID3D11DeviceContext_PSSetShaderResources = 8;
    public static final int ID3D11DeviceContext_PSSetShader = 9;
    public static final int ID3D11DeviceContext_PSSetSamplers = 10;
    public static final int ID3D11DeviceContext_VSSetShader = 11;
    public static final int ID3D11DeviceContext_DrawIndexed = 12;
    public static final int ID3D11DeviceContext_Draw = 13;
    public static final int ID3D11DeviceContext_Map = 14;
    public static final int ID3D11DeviceContext_Unmap = 15;
    public static final int ID3D11DeviceContext_PSSetConstantBuffers = 16;
    public static final int ID3D11DeviceContext_IASetInputLayout = 17;
    public static final int ID3D11DeviceContext_IASetVertexBuffers = 18;
    public static final int ID3D11DeviceContext_IASetIndexBuffer = 19;
    public static final int ID3D11DeviceContext_DrawIndexedInstanced = 20;
    public static final int ID3D11DeviceContext_DrawInstanced = 21;
    public static final int ID3D11DeviceContext_IASetPrimitiveTopology = 24;
    public static final int ID3D11DeviceContext_VSSetShaderResources = 25;
    public static final int ID3D11DeviceContext_VSSetSamplers = 26;
    public static final int ID3D11DeviceContext_Begin = 27;
    public static final int ID3D11DeviceContext_End = 28;
    public static final int ID3D11DeviceContext_GetData = 29;
    public static final int ID3D11DeviceContext_OMSetRenderTargets = 33;
    public static final int ID3D11DeviceContext_OMSetRenderTargetsAndUnorderedAccessViews = 34;
    public static final int ID3D11DeviceContext_OMSetBlendState = 35;
    public static final int ID3D11DeviceContext_OMSetDepthStencilState = 36;
    public static final int ID3D11DeviceContext_GSSetConstantBuffers = 22;
    public static final int ID3D11DeviceContext_GSSetShader = 23;
    public static final int ID3D11DeviceContext_GSSetShaderResources = 31;
    public static final int ID3D11DeviceContext_GSSetSamplers = 32;
    public static final int ID3D11DeviceContext_RSSetState = 43;
    public static final int ID3D11DeviceContext_RSSetViewports = 44;
    public static final int ID3D11DeviceContext_RSSetScissorRects = 45;
    public static final int ID3D11DeviceContext_CopySubresourceRegion = 46;
    public static final int ID3D11DeviceContext_CopyResource = 47;
    public static final int ID3D11DeviceContext_GenerateMips = 54;
    public static final int ID3D11DeviceContext_UpdateSubresource = 48;
    public static final int ID3D11DeviceContext_ClearRenderTargetView = 50;
    public static final int ID3D11DeviceContext_ClearUnorderedAccessViewUint = 51;
    public static final int ID3D11DeviceContext_ClearUnorderedAccessViewFloat = 52;
    public static final int ID3D11DeviceContext_ClearDepthStencilView = 53;
    public static final int ID3D11DeviceContext_Dispatch = 41;
    public static final int ID3D11DeviceContext_DispatchIndirect = 42;
    public static final int ID3D11DeviceContext_DrawIndexedInstancedIndirect = 39;
    public static final int ID3D11DeviceContext_CSSetShaderResources = 67;
    public static final int ID3D11DeviceContext_CSSetUnorderedAccessViews = 68;
    public static final int ID3D11DeviceContext_CSSetShader = 69;
    public static final int ID3D11DeviceContext_CSSetSamplers = 70;
    public static final int ID3D11DeviceContext_CSSetConstantBuffers = 71;
    public static final int ID3D11DeviceContext_ClearState = 110;
    public static final int ID3D11DeviceContext_Flush = 111;
    public static final int ID3D11DeviceContext1_UpdateSubresource1 = 116;
    public static final int ID3D11DeviceContext1_VSSetConstantBuffers1 = 119;
    public static final int ID3D11DeviceContext1_PSSetConstantBuffers1 = 123;
    public static final int D3D11_FEATURE_D3D11_OPTIONS = 2;

    public static final long IID_ID3D11Texture2D = guid(0x6f15aaf2, 0xd208, 0x4e89, 0x9a, 0xb4, 0x48, 0x95, 0x35, 0xd3, 0x4f, 0x9c);
    public static final long IID_IDXGIDevice = guid(0x54ec77fa, 0x1377, 0x44e6, 0x8c, 0x32, 0x88, 0xfd, 0x5f, 0x44, 0xc8, 0x4c);
    public static final long IID_IDXGIDevice1 = guid(0x77db970f, 0x6276, 0x48ba, 0xba, 0x28, 0x07, 0x01, 0x43, 0xb4, 0x39, 0x2c);
    public static final long IID_IDXGIFactory = guid(0x7b7166ec, 0x21c7, 0x44ae, 0xb2, 0x1a, 0xc9, 0xae, 0x32, 0x1a, 0xe3, 0x69);
    public static final long IID_IDXGIFactory2 = guid(0x50c83a1c, 0xe072, 0x4c48, 0x87, 0xb0, 0x36, 0x30, 0xfa, 0x36, 0xa6, 0xd0);
    public static final long IID_ID3D11DeviceContext1 = guid(0xbb2c6faa, 0xb5fb, 0x4082, 0x8e, 0x6b, 0x38, 0x8b, 0x8c, 0xfa, 0x90, 0xe1);

    private static long guid(int d1, int d2, int d3, int... d4) {
        long p = nmemAlloc(16);
        memPutInt(p, d1);
        memPutShort(p + 4, (short) d2);
        memPutShort(p + 6, (short) d3);
        for (int i = 0; i < 8; i++) memPutByte(p + 8 + i, (byte) d4[i]);
        return p;
    }

    public static void check(long hr, String what) {
        if ((int) hr < 0) {
            throw new D3DException(what + " failed: HRESULT 0x" + Integer.toHexString((int) hr).toUpperCase());
        }
    }

    public static void release(long obj) {
        if (obj != NULL) FFI.com(obj, IUnknown_Release, "ip");
    }

    public static final class D3DException extends RuntimeException {
        public D3DException(String message) {
            super(message);
        }
    }
}
