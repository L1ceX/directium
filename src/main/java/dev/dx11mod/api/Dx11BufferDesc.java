package dev.dx11mod.api;

import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

public record Dx11BufferDesc(
        String label,
        int byteSize,
        int structureByteStride,
        int usage,
        int bindFlags,
        int cpuAccessFlags,
        int miscFlags,
        int viewFormat,
        @Nullable ByteBuffer initialData
) {
    public static Dx11BufferDesc constant(String label, int byteSize) {
        int aligned = (byteSize + 15) & ~15;
        return new Dx11BufferDesc(label, aligned, 0, Dx11Formats.USAGE_DYNAMIC,
                Dx11Formats.BIND_CONSTANT_BUFFER, 0x10000 , 0, 0, null);
    }

    public static Dx11BufferDesc vertex(String label, ByteBuffer initialData) {
        return new Dx11BufferDesc(label, initialData.remaining(), 0, Dx11Formats.USAGE_DEFAULT,
                Dx11Formats.BIND_VERTEX_BUFFER, 0, 0, 0, initialData);
    }

    public static Dx11BufferDesc rawStorage(String label, int byteSize, boolean uav) {
        int bind = Dx11Formats.BIND_SHADER_RESOURCE | (uav ? Dx11Formats.BIND_UNORDERED_ACCESS : 0);
        return new Dx11BufferDesc(label, byteSize, 0, Dx11Formats.USAGE_DEFAULT,
                bind, 0, Dx11Formats.MISC_BUFFER_RAW, 0, null);
    }

    public static Dx11BufferDesc structured(String label, int elementCount, int stride, boolean uav) {
        int bind = Dx11Formats.BIND_SHADER_RESOURCE | (uav ? Dx11Formats.BIND_UNORDERED_ACCESS : 0);
        return new Dx11BufferDesc(label, elementCount * stride, stride, Dx11Formats.USAGE_DEFAULT,
                bind, 0, Dx11Formats.MISC_BUFFER_STRUCTURED, 0, null);
    }

    public static Dx11BufferDesc indirectArgs(String label, int byteSize, boolean uav) {
        int bind = Dx11Formats.BIND_SHADER_RESOURCE | (uav ? Dx11Formats.BIND_UNORDERED_ACCESS : 0);
        return new Dx11BufferDesc(label, byteSize, 4, Dx11Formats.USAGE_DEFAULT,
                bind, 0, Dx11Formats.MISC_DRAWINDIRECT_ARGS | Dx11Formats.MISC_BUFFER_RAW, 0, null);
    }
}
