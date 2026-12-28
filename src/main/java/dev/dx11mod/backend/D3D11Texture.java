package dev.dx11mod.backend;

import com.mojang.blaze3d.opengl.DirectStateAccess;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.TextureFormat;
import dev.dx11mod.d3d.FFI;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

public final class D3D11Texture extends GlTexture {
    private final D3D11Device device;
    long resource;
    final boolean cubemap;
    final int d3dMips;
    final boolean canGenerateMips;
    final boolean dhUint4Packed;
    private long[] rtvs;
    private long[] dsvs;
    boolean cleanUnitDepth;
    boolean pendingDepthClear;
    double pendingDepthClearValue;
    private int syntheticFboId = -1;
    private @org.jspecify.annotations.Nullable D3D11TextureView defaultView;

    D3D11Texture(D3D11Device device, int usage, String label, TextureFormat format, int width, int height, int layers, int mips) {
        this(device, usage, label, format, width, height, layers, mips, D3D11GlShim.allocTextureId(), false);
    }

    D3D11Texture(D3D11Device device, int usage, String label, TextureFormat format, int width, int height, int layers, int mips, int glId, boolean shimOwned) {
        super(usage, label, format, width, height, layers, mips, glId);
        this.device = device;
        this.cubemap = (usage & USAGE_CUBEMAP_COMPATIBLE) != 0;
        this.d3dMips = Math.min(mips, 32 - Integer.numberOfLeadingZeros(Math.max(width, height)));
        this.dhUint4Packed = !cubemap && d3dMips == 1 && format == TextureFormat.RGBA8
                && (usage & USAGE_RENDER_ATTACHMENT) == 0 && (width & 3) == 0 && width >= 4
                && dev.dx11mod.DhCompat.inQuadRecordUpload();
        this.canGenerateMips = !cubemap && d3dMips > 1
                && (shimOwned || (usage & USAGE_RENDER_ATTACHMENT) != 0)
                && (format == TextureFormat.RGBA8 || format == TextureFormat.RED8);
        this.rtvs = new long[d3dMips];
        this.dsvs = new long[d3dMips];

        int bind = D3D11_BIND_SHADER_RESOURCE;
        if ((usage & USAGE_RENDER_ATTACHMENT) != 0) {
            bind |= format.hasDepthAspect() ? D3D11_BIND_DEPTH_STENCIL : D3D11_BIND_RENDER_TARGET;
        }
        if (canGenerateMips) {
            bind |= D3D11_BIND_RENDER_TARGET;
        }
        int misc = (cubemap ? D3D11_RESOURCE_MISC_TEXTURECUBE : 0)
                | (canGenerateMips ? D3D11_RESOURCE_MISC_GENERATE_MIPS : 0);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 44);
            desc.putInt(0, dhUint4Packed ? (width >>> 2) : width).putInt(4, height).putInt(8, d3dMips)
                .putInt(12, cubemap ? 6 : 1)
                .putInt(16, dhUint4Packed ? 3  : resourceFormat(format))
                .putInt(20, 1).putInt(24, 0)
                .putInt(28, D3D11_USAGE_DEFAULT)
                .putInt(32, bind)
                .putInt(36, 0)
                .putInt(40, misc);
            PointerBuffer pTexture = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateTexture2D, "ipppp", memAddress(desc), NULL, memAddress(pTexture)),
                    "CreateTexture2D(" + label + ", " + width + "x" + height + ", " + format + ", mips " + mips + ", usage " + usage + ")");
            resource = pTexture.get(0);
        }
        D3D11GlShim.attachTexture(glId, this, shimOwned);
    }

    static int resourceFormat(TextureFormat format) {
        return switch (format) {
            case RGBA8 -> DXGI_FORMAT_R8G8B8A8_UNORM;
            case RED8 -> DXGI_FORMAT_R8_UNORM;
            case RED8I -> DXGI_FORMAT_R8_SINT;
            case DEPTH32 -> DXGI_FORMAT_R32_TYPELESS;
        };
    }

    static int viewFormat(TextureFormat format) {
        return format == TextureFormat.DEPTH32 ? DXGI_FORMAT_R32_FLOAT : resourceFormat(format);
    }

    int subresource(int mip, int layer) {
        return mip + layer * d3dMips;
    }

    boolean hasMip(int mip) {
        return mip < d3dMips;
    }

    long renderTargetView(int mip) {
        if (rtvs[mip] == NULL) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer desc = stack.calloc(4, 20);
                desc.putInt(0, viewFormat(getFormat())).putInt(4, D3D11_RTV_DIMENSION_TEXTURE2D).putInt(8, mip);
                PointerBuffer pView = stack.callocPointer(1);
                check(FFI.com(device.device(), ID3D11Device_CreateRenderTargetView, "ipppp", resource, memAddress(desc), memAddress(pView)), "CreateRenderTargetView(" + getLabel() + ")");
                rtvs[mip] = pView.get(0);
            }
        }
        return rtvs[mip];
    }

    long depthStencilView(int mip) {
        if (dsvs[mip] == NULL) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer desc = stack.calloc(4, 24);
                desc.putInt(0, DXGI_FORMAT_D32_FLOAT).putInt(4, D3D11_DSV_DIMENSION_TEXTURE2D).putInt(8, 0).putInt(12, mip);
                PointerBuffer pView = stack.callocPointer(1);
                check(FFI.com(device.device(), ID3D11Device_CreateDepthStencilView, "ipppp", resource, memAddress(desc), memAddress(pView)), "CreateDepthStencilView(" + getLabel() + ")");
                dsvs[mip] = pView.get(0);
            }
        }
        return dsvs[mip];
    }

    @Override
    public int getFbo(DirectStateAccess dsa, @org.jspecify.annotations.Nullable GpuTexture depth) {
        if (syntheticFboId < 0) {
            syntheticFboId = D3D11GlShim.genFramebuffer();
        }
        return syntheticFboId;
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    D3D11TextureView getOrCreateDefaultView() {
        if (defaultView == null || defaultView.isClosed()) {
            defaultView = new D3D11TextureView(device, this, 0, d3dMips);
        }
        return defaultView;
    }

    void generateMips() {
        if (!canGenerateMips || closed) return;
        FFI.com(device.context(), ID3D11DeviceContext_GenerateMips, "vpp", getOrCreateDefaultView().shaderResourceView());
    }

    static boolean canSwapBacking(D3D11Texture a, D3D11Texture b) {
        return a != b && !a.closed && !b.closed
                && a.resource != NULL && b.resource != NULL
                && a.resource != b.resource
                && !a.cubemap && !b.cubemap
                && !a.dhUint4Packed && !b.dhUint4Packed
                && !a.canGenerateMips && !b.canGenerateMips
                && a.d3dMips == 1 && b.d3dMips == 1
                && a.getFormat() == b.getFormat()
                && a.getFormat() == TextureFormat.RGBA8
                && a.getWidth(0) == b.getWidth(0)
                && a.getHeight(0) == b.getHeight(0)
                && (a.usage() & USAGE_RENDER_ATTACHMENT) != 0 && (b.usage() & USAGE_RENDER_ATTACHMENT) != 0
                && (a.usage() & USAGE_TEXTURE_BINDING) != 0 && (b.usage() & USAGE_TEXTURE_BINDING) != 0;
    }

    static void swapBacking(D3D11Texture a, D3D11Texture b,
                            @org.jspecify.annotations.Nullable D3D11TextureView aView,
                            @org.jspecify.annotations.Nullable D3D11TextureView bView) {
        long res = a.resource; a.resource = b.resource; b.resource = res;
        long[] rtv = a.rtvs; a.rtvs = b.rtvs; b.rtvs = rtv;
        long[] dsv = a.dsvs; a.dsvs = b.dsvs; b.dsvs = dsv;
        boolean cu = a.cleanUnitDepth; a.cleanUnitDepth = b.cleanUnitDepth; b.cleanUnitDepth = cu;
        boolean pdc = a.pendingDepthClear; a.pendingDepthClear = b.pendingDepthClear; b.pendingDepthClear = pdc;
        double pdcv = a.pendingDepthClearValue; a.pendingDepthClearValue = b.pendingDepthClearValue; b.pendingDepthClearValue = pdcv;
        if (aView != null && bView != null
                && aView.texture() == a && bView.texture() == b
                && aView.baseMipLevel() == 0 && bView.baseMipLevel() == 0
                && aView.mipLevels() == 1 && bView.mipLevels() == 1) {
            aView.swapSrvWith(bView);
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (defaultView != null && !defaultView.isClosed()) {
            defaultView.close();
            defaultView = null;
        }
        D3D11GlShim.detachTexture(glId(), this);
        if (syntheticFboId >= 0) {
            D3D11GlShim.deleteFramebuffer(syntheticFboId);
            syntheticFboId = -1;
        }
        device.encoder.onTextureReleased(resource, rtvs, dsvs);
        for (int i = 0; i < rtvs.length; i++) {
            release(rtvs[i]);
            release(dsvs[i]);
            rtvs[i] = dsvs[i] = NULL;
        }
        release(resource);
    }
}
