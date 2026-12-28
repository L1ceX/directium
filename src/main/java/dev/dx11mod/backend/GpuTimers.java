package dev.dx11mod.backend;

import dev.dx11mod.DX11Mod;
import dev.dx11mod.d3d.FFI;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import static dev.dx11mod.d3d.D3D11.*;
import static org.lwjgl.system.MemoryUtil.*;

final class GpuTimers {
    static volatile boolean ENABLED;
    static volatile int SAMPLE_STRIDE;
    static {
        reloadFlags();
    }

    static void reloadFlags() {
        ENABLED = "true".equals(System.getProperty("dx11mod.gpuTimers"));
        SAMPLE_STRIDE = Math.max(1, Integer.getInteger("dx11mod.gpuTimersStride", 64));
    }

    private static final int GETDATA_DONOTFLUSH = 1;
    private static final long LOG_NANOS = 5_000_000_000L;
    private static final int MAX_PENDING = 8;

    private final D3D11Device device;
    private final ArrayDeque<Long> freeQueries = new ArrayDeque<>();
    private final ArrayDeque<Long> freeDisjointQueries = new ArrayDeque<>();
    private final ArrayDeque<Long> freePipeQueries = new ArrayDeque<>();
    private final ArrayDeque<Frame> freeFrames = new ArrayDeque<>();
    private final Map<String, String> normalizedLabels = new HashMap<>();
    private final StringBuilder labelBuf = new StringBuilder(64);
    private long scratch = nmemCalloc(1, 112);
    private long cachedCtx, fnBegin, fnEnd, fnGetData;

    private static final class Frame {
        long disjoint, begin, end, pipeStats;
        int passCount;
        String[] passLabels = new String[64];
        long[] passStarts = new long[64];
        long[] passEnds = new long[64];
        int subCount;
        String[] subLabels = new String[32];
        long[] subStarts = new long[32];
        long[] subEnds = new long[32];

        void reset() {
            passCount = 0;
            subCount = 0;
            disjoint = begin = end = pipeStats = 0L;
        }

        void addPass(String label, long start) {
            if (passCount == passLabels.length) {
                int next = passLabels.length * 2;
                passLabels = Arrays.copyOf(passLabels, next);
                passStarts = Arrays.copyOf(passStarts, next);
                passEnds = Arrays.copyOf(passEnds, next);
            }
            passLabels[passCount] = label;
            passStarts[passCount] = start;
            passEnds[passCount] = 0L;
            passCount++;
        }

        void addSub(String label, long start, long end) {
            if (subCount == subLabels.length) {
                int next = subLabels.length * 2;
                subLabels = Arrays.copyOf(subLabels, next);
                subStarts = Arrays.copyOf(subStarts, next);
                subEnds = Arrays.copyOf(subEnds, next);
            }
            subLabels[subCount] = label;
            subStarts[subCount] = start;
            subEnds[subCount] = end;
            subCount++;
        }
    }

    private Frame current;
    private int openPassIndex = -1;
    private final ArrayDeque<Frame> pending = new ArrayDeque<>();
    private int frameSeq;
    private boolean sampleThisFrame = true;

    private final Map<String, Double> sums = new HashMap<>();
    private final Map<String, Double> subSums = new HashMap<>();
    private double frameSum, passSum;
    private int frames;
    private long pipeVerts, pipePrims, pipeVs, pipeCullIn, pipeCullOut, pipePs, pipeCs;
    private int pipeFrames;
    private int dbgNotReady, dbgHrErr, dbgDisjoint, dbgBadFreq, dbgBadStamp, dbgLastHr;
    private long dbgLastFreq, dbgLastBegin, dbgLastEnd;
    private long windowStart = System.nanoTime();

    GpuTimers(D3D11Device device) {
        this.device = device;
    }

    private long ensureVtable() {
        long ctx = device.context();
        if (cachedCtx != ctx) {
            cachedCtx = ctx;
            fnBegin = FFI.vtbl(ctx, ID3D11DeviceContext_Begin);
            fnEnd = FFI.vtbl(ctx, ID3D11DeviceContext_End);
            fnGetData = FFI.vtbl(ctx, ID3D11DeviceContext_GetData);
        }
        return ctx;
    }

    private long query(int type) {
        if (type == D3D11_QUERY_TIMESTAMP) {
            Long pooled = freeQueries.pollLast();
            if (pooled != null) return pooled;
        } else if (type == D3D11_QUERY_TIMESTAMP_DISJOINT) {
            Long pooled = freeDisjointQueries.pollLast();
            if (pooled != null) return pooled;
        } else if (type == D3D11_QUERY_PIPELINE_STATISTICS) {
            Long pooled = freePipeQueries.pollLast();
            if (pooled != null) return pooled;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer desc = stack.calloc(4, 8);
            desc.putInt(0, type);
            PointerBuffer p = stack.callocPointer(1);
            check(FFI.com(device.device(), ID3D11Device_CreateQuery, "ippp", memAddress(desc), memAddress(p)), "CreateQuery(timer)");
            return p.get(0);
        }
    }

    private long stamp() {
        long q = query(D3D11_QUERY_TIMESTAMP);
        long ctx = ensureVtable();
        FFI.callV(fnEnd, ctx, q);
        return q;
    }

    private void beginFrame() {
        Frame frame = freeFrames.pollLast();
        if (frame == null) frame = new Frame();
        else frame.reset();
        frame.disjoint = query(D3D11_QUERY_TIMESTAMP_DISJOINT);
        long ctx = ensureVtable();
        FFI.callV(fnBegin, ctx, frame.disjoint);
        if (dev.dx11mod.DeepProfile.ENABLED) {
            frame.pipeStats = query(D3D11_QUERY_PIPELINE_STATISTICS);
            FFI.callV(fnBegin, ctx, frame.pipeStats);
        }
        frame.begin = stamp();
        current = frame;
        openPassIndex = -1;
    }

    private String normalizeLabel(String raw) {
        String cached = normalizedLabels.get(raw);
        if (cached != null) return cached;
        String normalized = stripDigits(raw);
        if (normalizedLabels.size() < 256) normalizedLabels.put(raw, normalized);
        return normalized;
    }

    private String stripDigits(String raw) {
        int len = raw.length();
        boolean hasDigit = false;
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
                break;
            }
        }
        if (!hasDigit) return len > 48 ? raw.substring(0, 48) : raw;
        labelBuf.setLength(0);
        boolean inDigits = false;
        for (int i = 0; i < len && labelBuf.length() < 48; i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                if (!inDigits) {
                    labelBuf.append('#');
                    inDigits = true;
                }
            } else {
                labelBuf.append(c);
                inDigits = false;
            }
        }
        return labelBuf.toString();
    }

    void passOpened(Supplier<String> label) {
        if (!ENABLED || !sampleThisFrame) return;
        if (current == null) beginFrame();
        String name = normalizeLabel(label.get());
        openPassIndex = current.passCount;
        current.addPass(name, stamp());
    }

    void passClosed() {
        if (openPassIndex < 0 || current == null) return;
        current.passEnds[openPassIndex] = stamp();
        openPassIndex = -1;
    }

    long beginSub() {
        if (!ENABLED || !sampleThisFrame) return 0;
        if (current == null) beginFrame();
        return stamp();
    }

    void endSub(String label, long start) {
        if (!ENABLED || current == null || start == 0) return;
        current.addSub(label, start, stamp());
    }

    void frameEnd() {
        if (!ENABLED && current == null && pending.isEmpty()) return;
        if (current != null) {
            current.end = stamp();
            long ctx = ensureVtable();
            if (current.pipeStats != 0L) FFI.callV(fnEnd, ctx, current.pipeStats);
            FFI.callV(fnEnd, ctx, current.disjoint);
            pending.addLast(current);
            current = null;
            openPassIndex = -1;
        }
        collect();
        if (ENABLED) {
            sampleThisFrame = (++frameSeq % SAMPLE_STRIDE) == 0;
        } else {
            frameSeq = 0;
            sampleThisFrame = true;
        }
        if (!ENABLED && pending.isEmpty()) return;
        long now = System.nanoTime();
        if (now - windowStart >= LOG_NANOS) {
            if (frames > 0) {
                StringBuilder line = new StringBuilder();
                line.append(String.format("[gpu] frame=%.2fms outsidePasses=%.2fms |", frameSum / frames, (frameSum - passSum) / frames));
                sums.entrySet().stream().sorted((a, b) -> Double.compare(b.getValue(), a.getValue())).limit(14)
                        .forEach(e -> line.append(String.format(" %s=%.2f", e.getKey(), e.getValue() / frames)));
                DX11Mod.LOGGER.info(line.toString());
                if (!subSums.isEmpty()) {
                    StringBuilder sub = new StringBuilder("[gpu-sub]");
                    subSums.entrySet().stream().sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                            .forEach(e -> sub.append(String.format(" %s=%.2f", e.getKey(), e.getValue() / frames)));
                    DX11Mod.LOGGER.info(sub.toString());
                }
                logPipeStats();
                sums.clear();
                subSums.clear();
                frameSum = passSum = 0;
                frames = 0;
                pipeVerts = pipePrims = pipeVs = pipeCullIn = pipeCullOut = pipePs = pipeCs = 0;
                pipeFrames = 0;
                resetDbg();
                windowStart = now;
            } else if (ENABLED && (dbgNotReady + dbgHrErr + dbgDisjoint + dbgBadFreq + dbgBadStamp > 0 || pipeFrames > 0)) {
                DX11Mod.LOGGER.info(String.format(java.util.Locale.ROOT,
                        "[gpu] no valid samples (notReady=%d hrErr=%d disjoint=%d badFreq=%d badStamp=%d pipeOk=%d lastHr=0x%x lastFreq=%d lastBegin=%d lastEnd=%d)",
                        dbgNotReady, dbgHrErr, dbgDisjoint, dbgBadFreq, dbgBadStamp, pipeFrames,
                        dbgLastHr, dbgLastFreq, dbgLastBegin, dbgLastEnd));
                logPipeStats();
                pipeVerts = pipePrims = pipeVs = pipeCullIn = pipeCullOut = pipePs = pipeCs = 0;
                pipeFrames = 0;
                resetDbg();
                windowStart = now;
            }
        }
    }

    private void logPipeStats() {
        if (pipeFrames <= 0) return;
        double pf = pipeFrames;
        long fbPixels = Math.max(1L, (long) device.swapchain().width() * (long) device.swapchain().height());
        double overdraw = (pipePs / pf) / (double) fbPixels;
        DX11Mod.LOGGER.info(String.format(java.util.Locale.ROOT,
                "[gpu-pipe] verts=%.1fK prims=%.1fK vs=%.1fK cullIn=%.1fK cullOut=%.1fK ps=%.2fM (overdraw=%.2fx @%dx%d) cs=%.1fK",
                pipeVerts / (1000.0 * pf), pipePrims / (1000.0 * pf), pipeVs / (1000.0 * pf),
                pipeCullIn / (1000.0 * pf), pipeCullOut / (1000.0 * pf),
                pipePs / (1_000_000.0 * pf), overdraw, device.swapchain().width(), device.swapchain().height(),
                pipeCs / (1000.0 * pf)));
    }

    private void resetDbg() {
        dbgNotReady = dbgHrErr = dbgDisjoint = dbgBadFreq = dbgBadStamp = dbgLastHr = 0;
        dbgLastFreq = dbgLastBegin = dbgLastEnd = 0L;
    }

    private void collect() {
        if (pending.isEmpty() || scratch == NULL) return;
        long ctx = ensureVtable();
        long disjointPtr = scratch;
        long valuePtr = scratch + 16;
        while (!pending.isEmpty()) {
            Frame frame = pending.peekFirst();
            int hr = FFI.callI(fnGetData, ctx, frame.disjoint, disjointPtr, 16, GETDATA_DONOTFLUSH);
            if (hr != 0 && pending.size() <= MAX_PENDING) return;
            pending.pollFirst();
            long frequency = memGetLong(disjointPtr);
            int disjointFlag = memGetInt(disjointPtr + 8);
            boolean ok = hr == 0 && disjointFlag == 0;
            long begin = ok ? read(ctx, frame.begin, valuePtr) : -1;
            long end = ok ? read(ctx, frame.end, valuePtr) : -1;
            if (ok && begin >= 0 && end >= begin && frequency > 0) {
                double total = (end - begin) * 1000.0 / frequency, inPasses = 0;
                for (int i = 0; i < frame.passCount; i++) {
                    long a = read(ctx, frame.passStarts[i], valuePtr);
                    long b = frame.passEnds[i] != 0 ? read(ctx, frame.passEnds[i], valuePtr) : -1;
                    if (a >= 0 && b >= a) {
                        double ms = (b - a) * 1000.0 / frequency;
                        sums.merge(frame.passLabels[i], ms, Double::sum);
                        inPasses += ms;
                    }
                }
                for (int i = 0; i < frame.subCount; i++) {
                    long a = read(ctx, frame.subStarts[i], valuePtr);
                    long b = frame.subEnds[i] != 0 ? read(ctx, frame.subEnds[i], valuePtr) : -1;
                    if (a >= 0 && b >= a) {
                        subSums.merge(frame.subLabels[i], (b - a) * 1000.0 / frequency, Double::sum);
                    }
                }
                frameSum += total;
                passSum += inPasses;
                frames++;
            } else if (ENABLED) {
                if (hr == S_FALSE) {
                    dbgNotReady++;
                    dbgLastHr = hr;
                } else if (hr != 0) {
                    dbgHrErr++;
                    dbgLastHr = hr;
                } else if (disjointFlag != 0) {
                    dbgDisjoint++;
                } else if (frequency <= 0) {
                    dbgBadFreq++;
                    dbgLastFreq = frequency;
                } else {
                    dbgBadStamp++;
                    dbgLastBegin = begin;
                    dbgLastEnd = end;
                }
            }
            if (frame.pipeStats != 0L) {
                long pipePtr = scratch + 24;
                int phr = FFI.callI(fnGetData, ctx, frame.pipeStats, pipePtr, 88, GETDATA_DONOTFLUSH);
                if (phr == 0) {
                    pipeVerts += memGetLong(pipePtr);
                    pipePrims += memGetLong(pipePtr + 8);
                    pipeVs += memGetLong(pipePtr + 16);
                    pipeCullIn += memGetLong(pipePtr + 40);
                    pipeCullOut += memGetLong(pipePtr + 48);
                    pipePs += memGetLong(pipePtr + 56);
                    pipeCs += memGetLong(pipePtr + 80);
                    pipeFrames++;
                }
            }
            recycle(frame);
        }
    }

    private long read(long ctx, long query, long valuePtr) {
        int hr = FFI.callI(fnGetData, ctx, query, valuePtr, 8, GETDATA_DONOTFLUSH);
        return hr == 0 ? memGetLong(valuePtr) : -1;
    }

    private void recycle(Frame frame) {
        freeQueries.addLast(frame.begin);
        freeQueries.addLast(frame.end);
        for (int i = 0; i < frame.passCount; i++) {
            freeQueries.addLast(frame.passStarts[i]);
            if (frame.passEnds[i] != 0) freeQueries.addLast(frame.passEnds[i]);
            frame.passLabels[i] = null;
        }
        for (int i = 0; i < frame.subCount; i++) {
            freeQueries.addLast(frame.subStarts[i]);
            if (frame.subEnds[i] != 0) freeQueries.addLast(frame.subEnds[i]);
            frame.subLabels[i] = null;
        }
        if (frame.disjoint != 0) freeDisjointQueries.addLast(frame.disjoint);
        if (frame.pipeStats != 0) freePipeQueries.addLast(frame.pipeStats);
        frame.reset();
        freeFrames.addLast(frame);
    }

    void close() {
        while (!pending.isEmpty()) recycle(pending.pollFirst());
        if (current != null) {
            recycle(current);
            current = null;
        }
        for (long q : freeQueries) release(q);
        freeQueries.clear();
        for (long q : freeDisjointQueries) release(q);
        freeDisjointQueries.clear();
        for (long q : freePipeQueries) release(q);
        freePipeQueries.clear();
        freeFrames.clear();
        cachedCtx = NULL;
        if (scratch != NULL) {
            nmemFree(scratch);
            scratch = NULL;
        }
    }
}
