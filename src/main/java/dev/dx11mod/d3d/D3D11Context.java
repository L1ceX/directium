package dev.dx11mod.d3d;

import dev.dx11mod.DX11Mod;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

public final class D3D11Context implements AutoCloseable {
    private final long hwnd;
    private long device;
    private long context;
    private long swapChain;
    private long backBufferTexture;
    private long backBufferRtv;
    private int width;
    private int height;
    private int featureLevel;
    private boolean flipModel;
    private int bufferCount;
    private int swapChainFlags;
    private boolean createdViaHwnd;
    private int appliedMaxLatency;
    private boolean tearingDisabledByStall;
    private long fnPresent;
    private String adapterName = "unknown";
    private int vendorId;
    private static final int VENDOR_NVIDIA = 0x10DE;
    private static final int VENDOR_AMD = 0x1002;
    private static final int VENDOR_AMD_CPU = 0x1022;
    private long dedicatedVideoMemory;
    private long lastSlowPresentLogNanos;

    public D3D11Context(long hwnd, int width, int height, boolean debug) {
        this.hwnd = hwnd;
        this.width = Math.max(width, 1);
        this.height = Math.max(height, 1);

        String flipProp = System.getProperty("dx11mod.flipModel");
        boolean forceFlip = "true".equalsIgnoreCase(flipProp);
        boolean forceBlit = "false".equalsIgnoreCase(flipProp);
        String tearingProp = System.getProperty("dx11mod.tearing");
        boolean forceTearing = "true".equalsIgnoreCase(tearingProp);

        int preferredFlipBuffers = Math.max(2, Math.min(16, Integer.getInteger("dx11mod.flipBuffers", 4)));
        int requestedLatency = Integer.getInteger("dx11mod.maxFrameLatency", 3);
        createDevice(debug);
        try {
            long factory = queryAdapterAndFactory();
            try {
                boolean useFlip = forceFlip || (!forceBlit && autoPrefersFlip(featureLevel, vendorId));
                if (useFlip) {
                    boolean allowTearing = forceTearing && !needsNoTearing(featureLevel, adapterName);
                    createPreferredFlip(factory, allowTearing, preferredFlipBuffers);
                    if (flipModel && requestedLatency > 0) {
                        applyMaxFrameLatency(Math.min(16, requestedLatency));
                    }
                } else {
                    createSwapChain(factory, DXGI_SWAP_EFFECT_DISCARD, 1, 0);
                    flipModel = false;
                    bufferCount = 1;
                    swapChainFlags = 0;
                    if (dev.dx11mod.Compatibility.hasDistantHorizons()) {
                        applyMaxFrameLatency(1);
                    }
                }
                FFI.com(factory, IDXGIFactory_MakeWindowAssociation, "ippi", hwnd, DXGI_MWA_NO_WINDOW_CHANGES | DXGI_MWA_NO_ALT_ENTER);
            } finally {
                release(factory);
            }
            fnPresent = FFI.vtbl(swapChain, IDXGISwapChain_Present);
            createBackBufferView();
        } catch (Throwable t) {
            close();
            throw t;
        }
    }

    static boolean autoPrefersFlip(int featureLevel, int vendorId) {
        return featureLevel >= D3D_FEATURE_LEVEL_11_1
                && vendorId != VENDOR_NVIDIA && vendorId != VENDOR_AMD && vendorId != VENDOR_AMD_CPU;
    }

    private static boolean needsNoTearing(int featureLevel, String adapterName) {
        if (featureLevel < D3D_FEATURE_LEVEL_11_1) return true;
        String name = adapterName.toUpperCase(java.util.Locale.ROOT);
        if (name.contains("RADEON") || name.contains("AMD")) {
            if (name.matches(".*\\bRX\\s*[45]\\d\\d.*")
                    || name.matches(".*\\bR[579]\\b.*")
                    || name.matches(".*\\bHD\\s*[78]\\d\\d\\d.*")
                    || name.contains("VEGA")) {
                return true;
            }
        }
        return false;
    }

    private void createDevice(boolean debug) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int flags = D3D11_CREATE_DEVICE_BGRA_SUPPORT | (debug ? D3D11_CREATE_DEVICE_DEBUG : 0);
            IntBuffer levels = stack.ints(D3D_FEATURE_LEVEL_11_1, D3D_FEATURE_LEVEL_11_0);
            PointerBuffer pDevice = stack.callocPointer(1);
            PointerBuffer pContext = stack.callocPointer(1);
            IntBuffer pLevel = stack.callocInt(1);

            long createFn = fn("D3D11CreateDevice");
            long hr = callCreateDevice(createFn, flags, memAddress(levels), 2, pDevice, pLevel, pContext);
            if ((int) hr == E_INVALIDARG) {
                hr = callCreateDevice(createFn, flags, memAddress(levels) + 4, 1, pDevice, pLevel, pContext);
            }
            check(hr, "D3D11CreateDevice");

            device = pDevice.get(0);
            context = pContext.get(0);
            featureLevel = pLevel.get(0);
        }
    }

    private static long callCreateDevice(long fn, int flags, long levels, int levelCount,
                                         PointerBuffer dev, IntBuffer lvl, PointerBuffer ctx) {
        return FFI.call(fn, "ipipipiippp",
                NULL, D3D_DRIVER_TYPE_HARDWARE, NULL, flags, levels, levelCount, D3D11_SDK_VERSION,
                memAddress(dev), memAddress(lvl), memAddress(ctx));
    }

    private long queryAdapterAndFactory() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pDxgiDevice = stack.callocPointer(1);
            check(FFI.com(device, IUnknown_QueryInterface, "ippp", IID_IDXGIDevice, memAddress(pDxgiDevice)),
                    "QueryInterface(IDXGIDevice)");
            long dxgiDevice = pDxgiDevice.get(0);
            long adapter = NULL;
            try {
                PointerBuffer pAdapter = stack.callocPointer(1);
                check(FFI.com(dxgiDevice, IDXGIDevice_GetAdapter, "ipp", memAddress(pAdapter)),
                        "IDXGIDevice::GetAdapter");
                adapter = pAdapter.get(0);
                ByteBuffer desc = stack.calloc(8, 304);
                if ((int) FFI.com(adapter, IDXGIAdapter_GetDesc, "ipp", memAddress(desc)) >= 0) {
                    adapterName = memUTF16(memAddress(desc));
                    vendorId = desc.getInt(256);
                    dedicatedVideoMemory = desc.getLong(272);
                }
                PointerBuffer pFactory = stack.callocPointer(1);
                check(FFI.com(adapter, IDXGIObject_GetParent, "ippp", IID_IDXGIFactory, memAddress(pFactory)),
                        "IDXGIAdapter::GetParent(IDXGIFactory)");
                return pFactory.get(0);
            } finally {
                release(adapter);
                release(dxgiDevice);
            }
        }
    }

    private void applyMaxFrameLatency(int maxLatency) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pDev1 = stack.callocPointer(1);
            int hr = (int) FFI.com(device, IUnknown_QueryInterface, "ippp", IID_IDXGIDevice1, memAddress(pDev1));
            if (hr < 0) return;
            long dxgiDev1 = pDev1.get(0);
            try {
                int sHr = (int) FFI.com(dxgiDev1, IDXGIDevice1_SetMaximumFrameLatency, "ipi", maxLatency);
                if (sHr >= 0) {
                    appliedMaxLatency = maxLatency;
                }
            } finally {
                release(dxgiDev1);
            }
        } catch (Throwable ignored) {
        }
    }

    private void createPreferredFlip(long factory, boolean allowTearing, int preferredBuffers) {
        int[] counts = preferredBuffers > 3
                ? new int[] {preferredBuffers, 3, 2}
                : (preferredBuffers == 3 ? new int[] {3, 2} : new int[] {2});
        if (allowTearing) {
            for (int c : counts) {
                try {
                    createSwapChain(factory, DXGI_SWAP_EFFECT_FLIP_DISCARD, c, DXGI_SWAP_CHAIN_FLAG_ALLOW_TEARING);
                    flipModel = true;
                    bufferCount = c;
                    swapChainFlags = DXGI_SWAP_CHAIN_FLAG_ALLOW_TEARING;
                    return;
                } catch (D3DException ignored) {}
            }
        }
        for (int c : counts) {
            try {
                createSwapChain(factory, DXGI_SWAP_EFFECT_FLIP_DISCARD, c, 0);
                flipModel = true;
                bufferCount = c;
                swapChainFlags = 0;
                return;
            } catch (D3DException ignored) {}
        }
        createSwapChain(factory, DXGI_SWAP_EFFECT_DISCARD, 1, 0);
        flipModel = false;
        bufferCount = 1;
        swapChainFlags = 0;
    }

    private void createSwapChain(long factory, int swapEffect, int bufferCount, int swapFlags) {
        if (Boolean.getBoolean("dx11mod.swapChainHwnd") && tryCreateSwapChainForHwnd(factory, swapEffect, bufferCount, swapFlags)) {
            createdViaHwnd = true;
            return;
        }
        createdViaHwnd = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(8, 72);
            long d = memAddress(desc);
            memPutInt(d, width);
            memPutInt(d + 4, height);
            memPutInt(d + 16, DXGI_FORMAT_B8G8R8A8_UNORM);
            memPutInt(d + 28, 1);
            memPutInt(d + 36, DXGI_USAGE_RENDER_TARGET_OUTPUT);
            memPutInt(d + 40, bufferCount);
            memPutAddress(d + 48, hwnd);
            memPutInt(d + 56, 1);
            memPutInt(d + 60, swapEffect);
            memPutInt(d + 64, swapFlags);

            PointerBuffer pSwapChain = stack.callocPointer(1);
            check(FFI.com(factory, IDXGIFactory_CreateSwapChain, "ipppp", device, d, memAddress(pSwapChain)),
                    "IDXGIFactory::CreateSwapChain(swapEffect=" + swapEffect + ")");
            swapChain = pSwapChain.get(0);
        }
    }

    private boolean tryCreateSwapChainForHwnd(long factory, int swapEffect, int bufferCount, int swapFlags) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pFactory2 = stack.callocPointer(1);
            int qHr = (int) FFI.com(factory, IUnknown_QueryInterface, "ippp", IID_IDXGIFactory2, memAddress(pFactory2));
            if (qHr < 0 || pFactory2.get(0) == NULL) return false;
            long factory2 = pFactory2.get(0);
            try {
                ByteBuffer desc1 = stack.calloc(8, 48);
                long d = memAddress(desc1);
                memPutInt(d, width);
                memPutInt(d + 4, height);
                memPutInt(d + 8, DXGI_FORMAT_B8G8R8A8_UNORM);
                memPutInt(d + 12, 0);
                memPutInt(d + 16, 1);
                memPutInt(d + 20, 0);
                memPutInt(d + 24, DXGI_USAGE_RENDER_TARGET_OUTPUT);
                memPutInt(d + 28, bufferCount);
                memPutInt(d + 32, 0);
                memPutInt(d + 36, swapEffect);
                memPutInt(d + 40, 0);
                memPutInt(d + 44, swapFlags);

                PointerBuffer pSwapChain = stack.callocPointer(1);
                int hr = (int) FFI.com(factory2, IDXGIFactory2_CreateSwapChainForHwnd, "ippppppp",
                        device, hwnd, d, NULL, NULL, memAddress(pSwapChain));
                if (hr < 0 || pSwapChain.get(0) == NULL) return false;
                swapChain = pSwapChain.get(0);
                return true;
            } finally {
                release(factory2);
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void createBackBufferView() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pTexture = stack.callocPointer(1);
            check(FFI.com(swapChain, IDXGISwapChain_GetBuffer, "ipipp", 0, IID_ID3D11Texture2D, memAddress(pTexture)), "IDXGISwapChain::GetBuffer");
            long texture = pTexture.get(0);
            PointerBuffer pRtv = stack.callocPointer(1);
            try {
                check(FFI.com(device, ID3D11Device_CreateRenderTargetView, "ipppp", texture, NULL, memAddress(pRtv)), "CreateRenderTargetView");
            } catch (Throwable t) {
                release(texture);
                throw t;
            }
            backBufferTexture = texture;
            backBufferRtv = pRtv.get(0);
        }
    }

    public boolean resize(int newWidth, int newHeight) {
        if (newWidth <= 0 || newHeight <= 0 || (newWidth == width && newHeight == height)) return false;
        FFI.com(context, ID3D11DeviceContext_OMSetRenderTargets, "vpipp", 0, NULL, NULL);
        release(backBufferRtv);
        release(backBufferTexture);
        backBufferRtv = NULL;
        backBufferTexture = NULL;
        FFI.com(context, ID3D11DeviceContext_Flush, "vp");
        check(FFI.com(swapChain, IDXGISwapChain_ResizeBuffers, "ipiiiii", 0, newWidth, newHeight, 0, swapChainFlags), "IDXGISwapChain::ResizeBuffers");
        width = newWidth;
        height = newHeight;
        createBackBufferView();
        return true;
    }

    public void clearBackBuffer(float r, float g, float b, float a) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer rtvs = stack.pointers(backBufferRtv);
            FFI.com(context, ID3D11DeviceContext_OMSetRenderTargets, "vpipp", 1, memAddress(rtvs), NULL);
            FloatBuffer color = stack.floats(r, g, b, a);
            FFI.com(context, ID3D11DeviceContext_ClearRenderTargetView, "vppp", backBufferRtv, memAddress(color));
        }
    }

    public void flush() {
        if (context != NULL) {
            FFI.com(context, ID3D11DeviceContext_Flush, "vp");
        }
    }

    public boolean present(boolean vsync) {
        return present(vsync, true);
    }

    public boolean present(boolean vsync, boolean allowTearing) {
        boolean useTearing = !vsync && allowTearing && swapChainFlags != 0 && !tearingDisabledByStall;
        int flags = useTearing ? DXGI_PRESENT_ALLOW_TEARING : 0;
        if (dev.dx11mod.DevLog.ENABLED) dev.dx11mod.DevLog.beforePresent();
        long t0 = System.nanoTime();
        int hr = FFI.callI(fnPresent, swapChain, vsync ? 1 : 0, flags);
        long elapsedNs = System.nanoTime() - t0;
        if (dev.dx11mod.DevLog.ENABLED) dev.dx11mod.DevLog.afterPresent(elapsedNs, hr);
        if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.recordPresent(elapsedNs);
        long elapsedMs = elapsedNs / 1_000_000L;
        if (elapsedMs >= 500L) {
            if (useTearing) {
                tearingDisabledByStall = true;
                DX11Mod.LOGGER.warn("[Directium] Slow Present ({} ms) with ALLOW_TEARING — disabling ALLOW_TEARING for this session (keeping FLIP_DISCARD)", elapsedMs);
            }
            long now = System.nanoTime();
            if (now - lastSlowPresentLogNanos >= 5_000_000_000L) {
                lastSlowPresentLogNanos = now;
                DX11Mod.LOGGER.warn("[Directium] Slow Present: {} ms (vsync={}, flags=0x{}, hr=0x{}, occluded={})",
                        elapsedMs, vsync, Integer.toHexString(flags), Integer.toHexString(hr), hr == DXGI_STATUS_OCCLUDED);
            }
        }
        check(hr, "IDXGISwapChain::Present");
        return hr == DXGI_STATUS_OCCLUDED;
    }

    public String describe() {
        String lat = appliedMaxLatency > 0 ? " lat=" + appliedMaxLatency : "";
        return String.format("%s, feature level %d_%d, %d MB VRAM, %s swapchain",
                adapterName, featureLevel >> 12, (featureLevel >> 8) & 0xF,
                dedicatedVideoMemory / (1024 * 1024),
                (flipModel ? "flip-discard x" + bufferCount : "blit-discard") + lat
                        + (createdViaHwnd ? " hwnd" : "")
                        + (swapChainFlags != 0 ? " + tearing" : ""));
    }

    public String adapterName() { return adapterName; }
    public String vendorName() {
        return switch (vendorId) {
            case VENDOR_NVIDIA -> "NVIDIA";
            case VENDOR_AMD, VENDOR_AMD_CPU -> "AMD";
            case 0x8086 -> "Intel";
            case 0x1414 -> "Microsoft";
            case 0 -> "unknown";
            default -> String.format(java.util.Locale.ROOT, "0x%04X", vendorId);
        };
    }
    public long dedicatedVideoMemory() { return dedicatedVideoMemory; }
    public int featureLevel() { return featureLevel; }
    public String featureLevelString() { return (featureLevel >> 12) + "_" + ((featureLevel >> 8) & 0xF); }
    public boolean isFlipModel() { return flipModel; }
    public boolean hasTearing() { return swapChainFlags != 0 && !tearingDisabledByStall; }
    public long backBufferView() { return backBufferRtv; }
    public long backBufferTexture() { return backBufferTexture; }
    public long device() { return device; }
    public long context() { return context; }
    public int width() { return width; }
    public int height() { return height; }

    @Override
    public void close() {
        if (context != NULL) {
            FFI.com(context, ID3D11DeviceContext_ClearState, "vp");
            FFI.com(context, ID3D11DeviceContext_Flush, "vp");
        }
        release(backBufferRtv);
        release(backBufferTexture);
        release(swapChain);
        release(context);
        release(device);
        backBufferRtv = backBufferTexture = swapChain = context = device = NULL;
    }
}
