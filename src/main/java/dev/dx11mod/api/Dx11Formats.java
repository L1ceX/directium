package dev.dx11mod.api;

import dev.dx11mod.d3d.D3D11;

public final class Dx11Formats {
    private Dx11Formats() {}

    public static final int FORMAT_UNKNOWN = D3D11.DXGI_FORMAT_UNKNOWN;
    public static final int FORMAT_RGBA32_FLOAT = D3D11.DXGI_FORMAT_R32G32B32A32_FLOAT;
    public static final int FORMAT_RGBA32_UINT = D3D11.DXGI_FORMAT_R32G32B32A32_UINT;
    public static final int FORMAT_RGBA16_FLOAT = D3D11.DXGI_FORMAT_R16G16B16A16_FLOAT;
    public static final int FORMAT_RGBA16_UNORM = D3D11.DXGI_FORMAT_R16G16B16A16_UNORM;
    public static final int FORMAT_RG32_FLOAT = D3D11.DXGI_FORMAT_R32G32_FLOAT;
    public static final int FORMAT_R11G11B10_FLOAT = D3D11.DXGI_FORMAT_R11G11B10_FLOAT;
    public static final int FORMAT_RGBA8_UNORM = D3D11.DXGI_FORMAT_R8G8B8A8_UNORM;
    public static final int FORMAT_RGBA8_UNORM_SRGB = D3D11.DXGI_FORMAT_R8G8B8A8_UNORM_SRGB;
    public static final int FORMAT_RGBA8_SNORM = D3D11.DXGI_FORMAT_R8G8B8A8_SNORM;
    public static final int FORMAT_RG16_FLOAT = D3D11.DXGI_FORMAT_R16G16_FLOAT;
    public static final int FORMAT_R32_TYPELESS = D3D11.DXGI_FORMAT_R32_TYPELESS;
    public static final int FORMAT_D32_FLOAT = D3D11.DXGI_FORMAT_D32_FLOAT;
    public static final int FORMAT_R32_FLOAT = D3D11.DXGI_FORMAT_R32_FLOAT;
    public static final int FORMAT_R32_UINT = D3D11.DXGI_FORMAT_R32_UINT;
    public static final int FORMAT_R32_SINT = D3D11.DXGI_FORMAT_R32_SINT;
    public static final int FORMAT_D24_UNORM_S8_UINT = D3D11.DXGI_FORMAT_D24_UNORM_S8_UINT;
    public static final int FORMAT_R16_FLOAT = D3D11.DXGI_FORMAT_R16_FLOAT;
    public static final int FORMAT_R16_UINT = D3D11.DXGI_FORMAT_R16_UINT;
    public static final int FORMAT_R8_UNORM = D3D11.DXGI_FORMAT_R8_UNORM;
    public static final int FORMAT_R8_SINT = D3D11.DXGI_FORMAT_R8_SINT;
    public static final int FORMAT_BGRA8_UNORM = D3D11.DXGI_FORMAT_B8G8R8A8_UNORM;

    public static final int USAGE_DEFAULT = D3D11.D3D11_USAGE_DEFAULT;
    public static final int USAGE_DYNAMIC = D3D11.D3D11_USAGE_DYNAMIC;
    public static final int USAGE_STAGING = D3D11.D3D11_USAGE_STAGING;

    public static final int BIND_VERTEX_BUFFER = D3D11.D3D11_BIND_VERTEX_BUFFER;
    public static final int BIND_INDEX_BUFFER = D3D11.D3D11_BIND_INDEX_BUFFER;
    public static final int BIND_CONSTANT_BUFFER = D3D11.D3D11_BIND_CONSTANT_BUFFER;
    public static final int BIND_SHADER_RESOURCE = D3D11.D3D11_BIND_SHADER_RESOURCE;
    public static final int BIND_RENDER_TARGET = D3D11.D3D11_BIND_RENDER_TARGET;
    public static final int BIND_DEPTH_STENCIL = D3D11.D3D11_BIND_DEPTH_STENCIL;
    public static final int BIND_UNORDERED_ACCESS = D3D11.D3D11_BIND_UNORDERED_ACCESS;

    public static final int MISC_GENERATE_MIPS = D3D11.D3D11_RESOURCE_MISC_GENERATE_MIPS;
    public static final int MISC_TEXTURECUBE = D3D11.D3D11_RESOURCE_MISC_TEXTURECUBE;
    public static final int MISC_DRAWINDIRECT_ARGS = D3D11.D3D11_RESOURCE_MISC_DRAWINDIRECT_ARGS;
    public static final int MISC_BUFFER_RAW = D3D11.D3D11_RESOURCE_MISC_BUFFER_ALLOW_RAW_VIEWS;
    public static final int MISC_BUFFER_STRUCTURED = D3D11.D3D11_RESOURCE_MISC_BUFFER_STRUCTURED;

    public static final int FILTER_POINT = 0;
    public static final int FILTER_MIN_MAG_POINT_MIP_LINEAR = 0x1;
    public static final int FILTER_LINEAR = 0x15;
    public static final int FILTER_ANISOTROPIC = D3D11.D3D11_FILTER_ANISOTROPIC;
    public static final int FILTER_COMPARISON_LINEAR_MIP_POINT = 0x94;

    public static final int ADDRESS_WRAP = D3D11.D3D11_TEXTURE_ADDRESS_WRAP;
    public static final int ADDRESS_CLAMP = D3D11.D3D11_TEXTURE_ADDRESS_CLAMP;

    public static final int COMPARISON_LESS = D3D11.D3D11_COMPARISON_LESS;
    public static final int COMPARISON_EQUAL = D3D11.D3D11_COMPARISON_EQUAL;
    public static final int COMPARISON_LESS_EQUAL = D3D11.D3D11_COMPARISON_LESS_EQUAL;
    public static final int COMPARISON_GREATER = D3D11.D3D11_COMPARISON_GREATER;
    public static final int COMPARISON_ALWAYS = D3D11.D3D11_COMPARISON_ALWAYS;

    public static final int BLEND_ZERO = D3D11.D3D11_BLEND_ZERO;
    public static final int BLEND_ONE = D3D11.D3D11_BLEND_ONE;
    public static final int BLEND_SRC_COLOR = D3D11.D3D11_BLEND_SRC_COLOR;
    public static final int BLEND_INV_SRC_COLOR = D3D11.D3D11_BLEND_INV_SRC_COLOR;
    public static final int BLEND_SRC_ALPHA = D3D11.D3D11_BLEND_SRC_ALPHA;
    public static final int BLEND_INV_SRC_ALPHA = D3D11.D3D11_BLEND_INV_SRC_ALPHA;
    public static final int BLEND_DEST_ALPHA = D3D11.D3D11_BLEND_DEST_ALPHA;
    public static final int BLEND_INV_DEST_ALPHA = D3D11.D3D11_BLEND_INV_DEST_ALPHA;
    public static final int BLEND_DEST_COLOR = D3D11.D3D11_BLEND_DEST_COLOR;
    public static final int BLEND_INV_DEST_COLOR = D3D11.D3D11_BLEND_INV_DEST_COLOR;
    public static final int BLEND_SRC_ALPHA_SAT = D3D11.D3D11_BLEND_SRC_ALPHA_SAT;
    public static final int BLEND_OP_ADD = D3D11.D3D11_BLEND_OP_ADD;

    public static final int CULL_NONE = D3D11.D3D11_CULL_NONE;
    public static final int CULL_FRONT = 2;
    public static final int CULL_BACK = D3D11.D3D11_CULL_BACK;

    public static final int STAGE_NONE = -1;
    public static final int STAGE_SKY = 1;
    public static final int STAGE_SUNSET = 2;
    public static final int STAGE_CUSTOM_SKY = 3;
    public static final int STAGE_SUN = 4;
    public static final int STAGE_MOON = 5;
    public static final int STAGE_STARS = 6;
    public static final int STAGE_VOID = 7;
    public static final int STAGE_ENTITIES = 11;
    public static final int STAGE_BLOCK_ENTITIES = 12;
    public static final int STAGE_DESTROY = 13;
    public static final int STAGE_PARTICLES = 19;
    public static final int STAGE_RAIN_SNOW = 21;
    public static final int STAGE_WORLD_BORDER = 22;
}
