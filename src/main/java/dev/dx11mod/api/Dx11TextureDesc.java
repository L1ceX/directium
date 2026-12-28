package dev.dx11mod.api;

import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

public record Dx11TextureDesc(
        String label,
        Kind kind,
        int width,
        int height,
        int depthOrArraySize,
        int mipLevels,
        int resourceFormat,
        int viewFormat,
        int bindFlags,
        int miscFlags,
        @Nullable ByteBuffer initialData,
        int initialRowPitch,
        int initialSlicePitch
) {
    public enum Kind { TEXTURE_2D, TEXTURE_2D_ARRAY, TEXTURE_3D, CUBEMAP }

    public static Dx11TextureDesc tex2d(String label, int width, int height, int mipLevels, int format, int bindFlags) {
        return new Dx11TextureDesc(label, Kind.TEXTURE_2D, width, height, 1, mipLevels, format, format, bindFlags, 0, null, 0, 0);
    }

    public static Dx11TextureDesc tex2d(String label, int width, int height, int mipLevels, int format, int bindFlags, int miscFlags) {
        return new Dx11TextureDesc(label, Kind.TEXTURE_2D, width, height, 1, mipLevels, format, format, bindFlags, miscFlags, null, 0, 0);
    }

    public static Dx11TextureDesc tex2dTypeless(String label, int width, int height, int resourceFormat, int viewFormat, int bindFlags) {
        return new Dx11TextureDesc(label, Kind.TEXTURE_2D, width, height, 1, 1, resourceFormat, viewFormat, bindFlags, 0, null, 0, 0);
    }

    public static Dx11TextureDesc tex2dMipmapped(String label, int width, int height, int mipLevels, int format, int bindFlags) {
        return new Dx11TextureDesc(label, Kind.TEXTURE_2D, width, height, 1, mipLevels, format, format, bindFlags,
                Dx11Formats.MISC_GENERATE_MIPS, null, 0, 0);
    }

    public static Dx11TextureDesc tex2dData(String label, int width, int height, int format, ByteBuffer data, int rowPitch) {
        return new Dx11TextureDesc(label, Kind.TEXTURE_2D, width, height, 1, 1, format, format,
                Dx11Formats.BIND_SHADER_RESOURCE, 0, data, rowPitch, 0);
    }

    public static Dx11TextureDesc tex3d(String label, int width, int height, int depth, int mipLevels, int format, int bindFlags) {
        return new Dx11TextureDesc(label, Kind.TEXTURE_3D, width, height, depth, mipLevels, format, format, bindFlags, 0, null, 0, 0);
    }

    public static Dx11TextureDesc tex2dDepth(String label, int width, int height, int typelessFormat, int dsvFormat, int srvFormat, int extraBind) {
        return new Dx11TextureDesc(label, Kind.TEXTURE_2D, width, height, 1, 1, typelessFormat, srvFormat,
                Dx11Formats.BIND_DEPTH_STENCIL | Dx11Formats.BIND_SHADER_RESOURCE | extraBind, 0, null, 0, 0);
    }

    public static Dx11TextureDesc cubemap(String label, int size, int mipLevels, int format, int bindFlags) {
        return new Dx11TextureDesc(label, Kind.CUBEMAP, size, size, 6, mipLevels, format, format,
                bindFlags, Dx11Formats.MISC_TEXTURECUBE, null, 0, 0);
    }
}
