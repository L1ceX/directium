package dev.dx11mod.d3d;

import org.lwjgl.system.APIUtil;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.SharedLibrary;

import java.util.Locale;

import static org.lwjgl.system.MemoryUtil.*;

public final class DevProbe {
    private static final int QUERY_INTERFACE = 0, GET_REMOVED_REASON = 39, CREATE_FENCE = 68, SIGNAL = 147, GET_COMPLETED = 8;
    private static final int GET_ADAPTER = 7, ENUM_OUTPUTS = 7, WAIT_FOR_VBLANK = 10, GET_DESC = 8, CHECK_INTERFACE = 9, QUERY_VIDEO_MEMORY = 14;
    private static final int NODE_PERF = 61, ADAPTER_PERF = 62;

    private final long device;
    private long context4, fence, adapter, adapter3, monitor;
    private int kernelAdapter;
    private long queryAdapterInfo, flushWindows, asyncKeyState;
    private String driver = "unknown";

    public DevProbe(long device, long context) {
        this.device = device;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long device5 = query(stack, device, 0x8ffde202, 0xa0e7, 0x45df, 0x9e01e837801b5ea0L);
            if (device5 != NULL) {
                context4 = query(stack, context, 0x917600da, 0xf58c, 0x4c33, 0x98d83e15b390fa24L);
                long out = stack.ncalloc(8, 1, 8);
                long iid = guid(stack, 0xaffde9d1, 0x1df7, 0x4bb7, 0x8a340f46251dab80L);
                if (context4 != NULL && JNI.callPJPPI(device5, 0L, 0, iid, out, method(device5, CREATE_FENCE)) >= 0) {
                    fence = memGetAddress(out);
                }
                D3D11.release(device5);
            }
        } catch (Throwable ignored) {
            fence = NULL;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            openAdapter(stack);
        } catch (Throwable ignored) {
        }
        try {
            SharedLibrary dwm = APIUtil.apiCreateLibrary("dwmapi.dll"), user = APIUtil.apiCreateLibrary("user32.dll");
            flushWindows = dwm.getFunctionAddress("DwmFlush");
            asyncKeyState = user.getFunctionAddress("GetAsyncKeyState");
        } catch (Throwable ignored) {
        }
    }

    private void openAdapter(MemoryStack stack) {
        long dxgi = query(stack, device, 0x54ec77fa, 0x1377, 0x44e6, 0x8c3288fd5f44c84cL);
        if (dxgi == NULL) return;
        long out = stack.ncalloc(8, 1, 8);
        int hr = JNI.callPPI(dxgi, out, method(dxgi, GET_ADAPTER));
        D3D11.release(dxgi);
        if (hr < 0) return;
        adapter = memGetAddress(out);
        long version = stack.ncalloc(8, 1, 8);
        if (JNI.callPPPI(adapter, D3D11.IID_IDXGIDevice, version, method(adapter, CHECK_INTERFACE)) >= 0) {
            long v = memGetLong(version);
            driver = (v >>> 48) + "." + (v >>> 32 & 0xFFFF) + "." + (v >>> 16 & 0xFFFF) + "." + (v & 0xFFFF);
        }
        if (JNI.callPPI(adapter, 0, out, method(adapter, ENUM_OUTPUTS)) >= 0) monitor = memGetAddress(out);
        adapter3 = query(stack, adapter, 0x645967a4, 0x1392, 0x4310, 0xa7988053ce3e93fdL);
        long desc = stack.ncalloc(8, 304, 1);
        if (JNI.callPPI(adapter, desc, method(adapter, GET_DESC)) < 0) return;
        SharedLibrary gdi = APIUtil.apiCreateLibrary("gdi32.dll");
        long open = gdi.getFunctionAddress("D3DKMTOpenAdapterFromLuid");
        queryAdapterInfo = gdi.getFunctionAddress("D3DKMTQueryAdapterInfo");
        if (open == NULL || queryAdapterInfo == NULL) return;
        long arguments = stack.ncalloc(8, 16, 1);
        memPutLong(arguments, memGetLong(desc + 296));
        if (JNI.callPI(arguments, open) == 0) kernelAdapter = memGetInt(arguments + 8);
    }

    public String driver() { return driver; }
    public boolean hasFence() { return fence != NULL; }

    public void signal(long value) {
        if (fence != NULL) JNI.callPPJI(context4, fence, value, method(context4, SIGNAL));
    }

    public long completed() {
        return fence == NULL ? -1 : JNI.callPJ(fence, method(fence, GET_COMPLETED));
    }

    public int removedReason() {
        return JNI.callPI(device, method(device, GET_REMOVED_REASON));
    }

    public String memory() {
        if (adapter3 == NULL) return "";
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long info = stack.ncalloc(8, 32, 1);
            if (JNI.callPPI(adapter3, 0, 0, info, method(adapter3, QUERY_VIDEO_MEMORY)) < 0) return "";
            return String.format(Locale.ROOT, " vram=%d/%dMB", memGetLong(info + 8) >> 20, memGetLong(info) >> 20);
        }
    }

    public String clocks() {
        if (kernelAdapter == 0) return "";
        StringBuilder out = new StringBuilder();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long node = stack.ncalloc(8, 64, 1);
            if ((info(stack, NODE_PERF, node, 64) || info(stack, NODE_PERF, node, 56)) && memGetLong(node + 8) > 0) {
                out.append(String.format(Locale.ROOT, " gpuClock=%d/%dMHz", memGetLong(node + 8) / 1_000_000, memGetLong(node + 16) / 1_000_000));
            }
            long card = stack.ncalloc(8, 64, 1);
            if (info(stack, ADAPTER_PERF, card, 64)) {
                if (memGetLong(card + 8) > 0) out.append(String.format(Locale.ROOT, " memClock=%d/%dMHz", memGetLong(card + 8) / 1_000_000, memGetLong(card + 16) / 1_000_000));
                if (memGetInt(card + 56) > 0) out.append(String.format(Locale.ROOT, " temp=%.0fC", memGetInt(card + 56) / 10.0));
                if (memGetInt(card + 52) > 0) out.append(String.format(Locale.ROOT, " power=%.0f%%", memGetInt(card + 52) / 10.0));
                if (memGetInt(card + 48) > 0) out.append(" fan=").append(memGetInt(card + 48));
            }
        }
        return out.toString();
    }

    private boolean info(MemoryStack stack, int kind, long data, int size) {
        long arguments = stack.ncalloc(8, 24, 1);
        memPutInt(arguments, kernelAdapter);
        memPutInt(arguments + 4, kind);
        memPutAddress(arguments + 8, data);
        memPutInt(arguments + 16, size);
        return JNI.callPI(arguments, queryAdapterInfo) == 0;
    }

    public int waitForMonitor() {
        return monitor == NULL ? -1 : JNI.callPI(monitor, method(monitor, WAIT_FOR_VBLANK));
    }

    public int waitForWindows() {
        return flushWindows == NULL ? -1 : JNI.callI(flushWindows);
    }

    public boolean driverResetKeys() {
        return asyncKeyState != NULL && (down(0x5B) || down(0x5C)) && down(0x11) && down(0x10) && down(0x42);
    }

    private boolean down(int key) {
        return (JNI.callI(key, asyncKeyState) & 0x8000) != 0;
    }

    private static long method(long object, int index) { return FFI.vtbl(object, index); }

    private static long query(MemoryStack stack, long object, int d1, int d2, int d3, long d4) {
        long out = stack.ncalloc(8, 1, 8);
        int hr = JNI.callPPPI(object, guid(stack, d1, d2, d3, d4), out, method(object, QUERY_INTERFACE));
        return hr < 0 ? NULL : memGetAddress(out);
    }

    private static long guid(MemoryStack stack, int d1, int d2, int d3, long d4) {
        long p = stack.nmalloc(8, 16);
        memPutInt(p, d1);
        memPutShort(p + 4, (short) d2);
        memPutShort(p + 6, (short) d3);
        memPutLong(p + 8, Long.reverseBytes(d4));
        return p;
    }
}
