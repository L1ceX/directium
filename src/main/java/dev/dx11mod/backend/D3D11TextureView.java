package dev.dx11mod.backend;

import com.mojang.blaze3d.textures.GpuTextureView;
import dev.dx11mod.d3d.FFI;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

public final class D3D11TextureView extends GpuTextureView {
    private final D3D11Device device;
    private long srv;
    private long srvRes;
    private boolean closed;

    D3D11TextureView(D3D11Device device, D3D11Texture texture, int baseMip, int mipLevels) {
        super(texture, baseMip, mipLevels);
        this.device = device;
    }

    @Override
    public D3D11Texture texture() {
        return (D3D11Texture) super.texture();
    }

    long shaderResourceView() {
        D3D11Texture texture = texture();
        long curRes = texture.resource;
        if (srv != NULL && srvRes != curRes) {
            long old = srv;
            srv = NULL;
            srvRes = NULL;
            device.encoder.onSrvReleased(old);
            release(old);
        }
        if (srv == NULL) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer desc = stack.calloc(8, 40);
                desc.putInt(0, texture.dhUint4Packed ? 3  : D3D11Texture.viewFormat(texture.getFormat()));
                desc.putInt(4, texture.cubemap ? D3D11_SRV_DIMENSION_TEXTURECUBE : D3D11_SRV_DIMENSION_TEXTURE2D);
                int base = Math.min(baseMipLevel(), texture.d3dMips - 1);
                desc.putInt(8, base);
                desc.putInt(12, Math.max(1, Math.min(mipLevels(), texture.d3dMips - base)));
                PointerBuffer pView = stack.callocPointer(1);
                check(FFI.com(device.device(), ID3D11Device_CreateShaderResourceView, "ipppp", curRes, memAddress(desc), memAddress(pView)),
                        "CreateShaderResourceView(" + texture.getLabel() + ")");
                srv = pView.get(0);
                srvRes = curRes;
            }
        }
        return srv;
    }

    void swapSrvWith(D3D11TextureView other) {
        long s = this.srv; this.srv = other.srv; other.srv = s;
        long r = this.srvRes; this.srvRes = other.srvRes; other.srvRes = r;
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (srv != NULL) {
            long old = srv;
            srv = NULL;
            srvRes = NULL;
            device.encoder.onSrvReleased(old);
            release(old);
        }
    }
}
