package dev.dx11mod.backend;

import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import dev.dx11mod.d3d.FFI;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.OptionalDouble;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

public final class D3D11Sampler extends GpuSampler {
    private final D3D11Device device;
    private final AddressMode addressU;
    private final AddressMode addressV;
    private final FilterMode minFilter;
    private final FilterMode magFilter;
    private final int maxAnisotropy;
    private final OptionalDouble maxLod;
    final long state;
    private boolean closed;

    D3D11Sampler(D3D11Device device, AddressMode addressU, AddressMode addressV, FilterMode minFilter, FilterMode magFilter,
                 int maxAnisotropy, OptionalDouble maxLod) {
        this.device = device;
        this.addressU = addressU;
        this.addressV = addressV;
        this.minFilter = minFilter;
        this.magFilter = magFilter;
        this.maxAnisotropy = maxAnisotropy;
        this.maxLod = maxLod;

        int filter = maxAnisotropy > 1 && magFilter == FilterMode.LINEAR && minFilter == FilterMode.LINEAR
                ? D3D11_FILTER_ANISOTROPIC
                : 0x1 | (magFilter == FilterMode.LINEAR ? 0x4 : 0) | (minFilter == FilterMode.LINEAR ? 0x10 : 0);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 52);
            desc.putInt(0, filter)
                .putInt(4, address(addressU))
                .putInt(8, address(addressV))
                .putInt(12, D3D11_TEXTURE_ADDRESS_CLAMP)
                .putFloat(16, 0f)
                .putInt(20, Math.max(1, maxAnisotropy))
                .putInt(24, 1)
                .putFloat(44, 0f)
                .putFloat(48, maxLod.isPresent() ? (float) maxLod.getAsDouble() : Float.MAX_VALUE);
            PointerBuffer pState = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateSamplerState, "ippp", memAddress(desc), memAddress(pState)), "CreateSamplerState");
            state = pState.get(0);
        }
    }

    private static int address(AddressMode mode) {
        return mode == AddressMode.REPEAT ? D3D11_TEXTURE_ADDRESS_WRAP : D3D11_TEXTURE_ADDRESS_CLAMP;
    }

    @Override public AddressMode getAddressModeU() { return addressU; }
    @Override public AddressMode getAddressModeV() { return addressV; }
    @Override public FilterMode getMinFilter() { return minFilter; }
    @Override public FilterMode getMagFilter() { return magFilter; }
    @Override public int getMaxAnisotropy() { return maxAnisotropy; }
    @Override public OptionalDouble getMaxLod() { return maxLod; }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        device.encoder.onSamplerReleased(state);
        release(state);
    }
}
