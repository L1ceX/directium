package dev.dx11mod;

import java.util.Arrays;

public final class FrameStats {
    private static volatile boolean ENABLED = Boolean.getBoolean("dx11mod.logFps");
    private static final boolean VULKAN_MOD = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("vulkanmod");

    public static boolean isEnabled() {
        return ENABLED;
    }

    public static void reloadFlags() {
        ENABLED = Boolean.getBoolean("dx11mod.logFps");
        resetWindow();
        if (!ENABLED) {
            Thread w = watchdog;
            watchdog = null;
            if (w != null) w.interrupt();
        }
    }

    public static void resetWindow() {
        FlightReach.reset();
        windowStart = 0;
        frameStartNanos = 0;
        frames = 0;
        pulledBatches = regionBatches = culledBatches = 0;
        terrainGatherNanos = terrainOpaqueNanos = terrainOtherNanos = 0;
        callsVis = callsHiz = callsTerrain = callsEntities = callsPass = 0;
        sceneSolid = sceneCutout = sceneSorted = sortedDraws = entityDraws = 0;
        meshUploads = 0;
        meshUploadNanos = 0;
        builds.set(0);
        buildNanos.set(0);
        convertNanos.set(0);
        pollCalls = pollOver2 = pollOver5 = pollOver10 = 0;
        pollNanos = pollMax = 0;
        if (DeepProfile.ENABLED) DeepProfile.resetWindow();
    }
    private static final long WINDOW_NANOS = 5_000_000_000L;

    private static long windowStart;
    private static long lastFrame;
    private static long lastCalls, lastCpu;
    private static long lastGcRuns, lastGcMs;
    private static final java.lang.management.ThreadMXBean THREADS = java.lang.management.ManagementFactory.getThreadMXBean();
    private static final java.lang.management.GarbageCollectorMXBean[] GC_BEANS =
            java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()
                    .toArray(new java.lang.management.GarbageCollectorMXBean[0]);
    private static int windowsInLevel;
    private static long[] frameTimes = new long[8192];
    private static long[] sortScratch = new long[0];
    private static int frames;

    private FrameStats() {}

    private static long totalGcRuns() {
        long total = 0;
        for (int i = 0; i < GC_BEANS.length; i++) {
            long c = GC_BEANS[i].getCollectionCount();
            if (c > 0) total += c;
        }
        return total;
    }

    private static long totalGcMs() {
        long total = 0;
        for (int i = 0; i < GC_BEANS.length; i++) {
            long t = GC_BEANS[i].getCollectionTime();
            if (t > 0) total += t;
        }
        return total;
    }

    private static final long SPIKE_NANOS = Long.getLong("dx11mod.spikeMs", 100) * 1_000_000L;
    private static volatile long frameStartNanos;
    private static volatile long frameNumber;
    private static volatile Thread renderThread;
    private static Thread watchdog;

    private static void startWatchdog() {
        renderThread = Thread.currentThread();
        watchdog = new Thread(() -> {
            long dumpedFrame = -1, lastDump = 0;
            while (ENABLED) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    return;
                }
                if (!ENABLED) return;
                long frame = frameNumber, start = frameStartNanos, now = System.nanoTime();
                if (start == 0 || frame == dumpedFrame || now - start < SPIKE_NANOS || now - lastDump < 200_000_000L) continue;
                dumpedFrame = frame;
                lastDump = now;
                StackTraceElement[] stack = renderThread.getStackTrace();
                StringBuilder sb = new StringBuilder();
                int shown = 0;
                for (StackTraceElement e : stack) {
                    if (shown == 14) break;
                    sb.append("\n    at ").append(e.getClassName()).append('.').append(e.getMethodName()).append(':').append(e.getLineNumber());
                    shown++;
                }
                DX11Mod.LOGGER.info("[spike] frame running {} ms, render thread:{}", (now - start) / 1_000_000, sb);
            }
        }, "Directium spike watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    public static int pulledBatches, regionBatches, culledBatches;
    public static long terrainGatherNanos, terrainOpaqueNanos, terrainOtherNanos;
    public static long callsVis, callsHiz, callsTerrain, callsEntities, callsPass;
    public static int sceneSolid, sceneCutout, sceneSorted, sortedDraws, entityDraws;

    private static final ThreadLocal<long[]> BUILD_START = ThreadLocal.withInitial(() -> new long[1]);
    private static final java.util.concurrent.atomic.AtomicLong buildNanos = new java.util.concurrent.atomic.AtomicLong(), convertNanos = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicInteger builds = new java.util.concurrent.atomic.AtomicInteger();

    public static void beginBuild() {
        if (!ENABLED) return;
        BUILD_START.get()[0] = System.nanoTime();
    }

    public static void endBuild(long convert) {
        if (!ENABLED) return;
        long start = BUILD_START.get()[0];
        if (start == 0) return;
        buildNanos.addAndGet(System.nanoTime() - start);
        convertNanos.addAndGet(convert);
        builds.incrementAndGet();
    }
    private static int pollCalls, pollOver2, pollOver5, pollOver10;
    private static long pollNanos, pollMax;
    public static int keyEvents, charEvents, mouseMoves;

    public static void pollEvents(long nanos) {
        if (!ENABLED) return;
        pollCalls++;
        pollNanos += nanos;
        pollMax = Math.max(pollMax, nanos);
        if (nanos > 2_000_000L) pollOver2++;
        if (nanos > 5_000_000L) pollOver5++;
        if (nanos > 10_000_000L) pollOver10++;
    }

    public static int meshUploads;
    public static long meshUploadNanos;

    public static void frame() {
        if (!ENABLED) return;
        if (watchdog == null) startWatchdog();
        frameNumber++;
        FlightBench.frame();
        MeshBench.frame();
        EntityBench.frame();
        dev.dx11mod.ui.DirectiumVideoScreen.tickUiCapture();
        long now = System.nanoTime();
        frameStartNanos = now;
        if (windowStart == 0) {
            windowStart = lastFrame = now;
            frames = 0;
            lastCalls = dev.dx11mod.d3d.FFI.callCount;
            lastCpu = THREADS.getCurrentThreadCpuTime();
            callsVis = callsHiz = callsTerrain = callsEntities = callsPass = 0;
            sceneSolid = sceneCutout = sceneSorted = sortedDraws = entityDraws = 0;
            lastGcRuns = totalGcRuns();
            lastGcMs = totalGcMs();
            return;
        }
        if (frames == frameTimes.length) frameTimes = Arrays.copyOf(frameTimes, frames * 2);
        frameTimes[frames++] = now - lastFrame;
        lastFrame = now;
        long elapsed = now - windowStart;
        if (elapsed >= WINDOW_NANOS) {
            long[] sorted;
            if (FRAME_LOG != null) {
                if (sortScratch.length < frames) sortScratch = new long[frameTimes.length];
                System.arraycopy(frameTimes, 0, sortScratch, 0, frames);
                sorted = sortScratch;
            } else {
                sorted = frameTimes;
            }
            Arrays.sort(sorted, 0, frames);
            long p99 = sorted[Math.min(frames - 1, (int) (frames * 0.99))];
            int spikes = 0;
            for (int i = frames - 1; i >= 0 && sorted[i] > 50_000_000L; i--) spikes++;
            long calls = dev.dx11mod.d3d.FFI.callCount;
            long totalWindowCalls = calls - lastCalls;
            int f = Math.max(frames, 1);
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            int sections = 0;
            if (mc.level != null && mc.levelRenderer != null) {
                try {
                    sections = mc.levelRenderer.countRenderedSections();
                } catch (RuntimeException ignored) {
                }
            }
            DX11Mod.LOGGER.info("[bench] terrain=pulled:{}/hiz:{}/regions:{} per frame",
                    String.format("%.1f", pulledBatches / (double) f),
                    String.format("%.1f", culledBatches / (double) f),
                    String.format("%.1f", regionBatches / (double) f));
            pulledBatches = regionBatches = culledBatches = 0;
            double perFrame = 1e6 * f;
            DX11Mod.LOGGER.info("[bench] terrain cpu: gather={}ms opaque={}ms other={}ms per frame",
                    String.format("%.3f", terrainGatherNanos / perFrame), String.format("%.3f", terrainOpaqueNanos / perFrame),
                    String.format("%.3f", terrainOtherNanos / perFrame));
            terrainGatherNanos = terrainOpaqueNanos = terrainOtherNanos = 0;
            long otherCalls = totalWindowCalls - (callsVis + callsHiz + callsTerrain + callsEntities + callsPass);
            DX11Mod.LOGGER.info("[bench] calls detail: vis={} hiz={} terrain={} entities={} pass={} other={} per frame",
                    callsVis / f, callsHiz / f, callsTerrain / f, callsEntities / f, callsPass / f, otherCalls / f);
            callsVis = callsHiz = callsTerrain = callsEntities = callsPass = 0;
            long gcRuns = totalGcRuns(), gcMs = totalGcMs();
            DX11Mod.LOGGER.info("[bench] scene: solid={} cutout={} sorted={} (draws={}) entities={} | gc: {} runs {}ms per window",
                    sceneSolid / f, sceneCutout / f, sceneSorted / f, sortedDraws / f, entityDraws / f,
                    gcRuns - lastGcRuns, gcMs - lastGcMs);
            sceneSolid = sceneCutout = sceneSorted = sortedDraws = entityDraws = 0;
            lastGcRuns = gcRuns;
            lastGcMs = gcMs;
            if (mc.level != null && mc.levelRenderer != null) {
                String sectionStats = "";
                String dispatcherStats = "";
                try {
                    String s = mc.levelRenderer.getSectionStatistics();
                    if (s != null) sectionStats = s;
                } catch (RuntimeException ignored) {
                }
                try {
                    var disp = mc.levelRenderer.getSectionRenderDispatcher();
                    if (disp != null) {
                        String ds = disp.getStats();
                        if (ds != null) dispatcherStats = ds;
                    }
                } catch (RuntimeException ignored) {
                }
                DX11Mod.LOGGER.info("[bench] chunks={} {} | {} | uploads={}/frame {}ms/frame",
                        mc.level.getChunkSource().getLoadedChunksCount(),
                        sectionStats,
                        dispatcherStats,
                        String.format("%.1f", meshUploads / (double) Math.max(frames, 1)),
                        String.format("%.2f", meshUploadNanos / 1e6 / Math.max(frames, 1)));
            }
            meshUploads = 0;
            meshUploadNanos = 0;
            int built = builds.getAndSet(0);
            long built_ns = buildNanos.getAndSet(0), convert_ns = convertNanos.getAndSet(0);
            DX11Mod.LOGGER.info("[bench] meshing: {} sections built ({}/s), {} ms worker time per section ({} ms converting)",
                    built, String.format("%.0f", built / (elapsed / 1e9)), String.format("%.2f", built_ns / 1e6 / Math.max(built, 1)),
                    String.format("%.3f", convert_ns / 1e6 / Math.max(built, 1)));
            DX11Mod.LOGGER.info("[bench] input: pollEvents {} calls avg {}ms max {}ms, >2ms {} >5ms {} >10ms {} | keys {} chars {} mouse moves {}",
                    pollCalls, String.format("%.3f", pollNanos / 1e6 / Math.max(pollCalls, 1)), String.format("%.1f", pollMax / 1e6),
                    pollOver2, pollOver5, pollOver10, keyEvents, charEvents, mouseMoves);
            pollCalls = pollOver2 = pollOver5 = pollOver10 = keyEvents = charEvents = mouseMoves = 0;
            pollNanos = pollMax = 0;
            FlightReach.log();
            String stage = FlightBench.stageName();
            DX11Mod.LOGGER.info("[bench] backend={} {}{}fps={} avg={}ms low1={} worst={}ms spikes50={} sections={} calls/frame={}",
                    DX11Renderer.isActive() ? "D3D11" : (VULKAN_MOD ? "Vulkan" : "OpenGL"),
                    FlightBench.flying() ? "flight " : "",
                    stage.isEmpty() ? "" : stage + " ",
                    String.format("%.1f", frames * 1e9 / elapsed),
                    String.format("%.2f", elapsed / 1e6 / frames),
                    String.format("%.1f", 1e9 / p99),
                    String.format("%.1f", sorted[frames - 1] / 1e6),
                    spikes,
                    sections,
                    (calls - lastCalls) / Math.max(frames, 1));
            lastCalls = calls;
            long cpu = THREADS.getCurrentThreadCpuTime();
            if (lastCpu > 0) {
                DX11Mod.LOGGER.info("[bench] render thread cpu={}ms/frame ({}% of the frame time)",
                        String.format("%.2f", (cpu - lastCpu) / 1e6 / frames), String.format("%.0f", (cpu - lastCpu) * 100.0 / elapsed));
            }
            if (DeepProfile.ENABLED) DeepProfile.logWindow(frames, elapsed);
            if (dev.dx11mod.backend.VoxelLod.enabled()) {
                dev.dx11mod.backend.VoxelLod.logStats();
            }
            dev.dx11mod.backend.SoftwareOccluder.logStats();
            lastCpu = cpu;
            Integer benchTime = Integer.getInteger("dx11mod.benchTime");
            if (benchTime != null && mc.level != null && windowsInLevel == 0 && mc.getSingleplayerServer() != null) {
                net.minecraft.client.server.IntegratedServer server = mc.getSingleplayerServer();
                for (String command : new String[] {"gamerule advance_time false", "gamerule doDaylightCycle false", "time set " + benchTime, "weather clear"}) {
                    server.executeIfPossible(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
                }
                String item = System.getProperty("dx11mod.benchItem");
                if (item != null) {
                    for (String command : new String[] {"gamemode creative @a", "item replace entity @a weapon.mainhand with " + item}) {
                        server.executeIfPossible(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
                    }
                }
                String commands = System.getProperty("dx11mod.benchCommands");
                if (commands != null) {
                    for (String command : commands.split(";")) {
                        if (command.isBlank()) continue;
                        server.executeIfPossible(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command.trim()));
                    }
                }
            }
            int shotSeconds = Integer.getInteger("dx11mod.benchShotSeconds", 0);
            if (!VULKAN_MOD && shotSeconds > 0 && mc.level != null && ++windowsInLevel == Math.max(1, shotSeconds / 5)) {
                try {
                    net.minecraft.client.Screenshot.grab(mc.gameDirectory, "dx11mod-bench.png", mc.getMainRenderTarget(), 1, message -> {});
                } catch (RuntimeException ignored) {
                }
            }
            if (FRAME_LOG != null) writeFrameLog(windowStart, FlightBench.flying());
            windowStart = now;
            frames = 0;
        }
    }

    private static final String FRAME_LOG = System.getProperty("dx11mod.frameLog");
    private static final java.nio.file.Path FRAME_LOG_PATH = FRAME_LOG != null ? java.nio.file.Path.of(FRAME_LOG) : null;
    private static final long EPOCH_OFFSET_NANOS = System.currentTimeMillis() * 1_000_000L - System.nanoTime();
    private static final StringBuilder FRAME_LOG_BUF = FRAME_LOG != null ? new StringBuilder(8192 * 24) : null;

    private static void writeFrameLog(long start, boolean flight) {
        StringBuilder out = FRAME_LOG_BUF;
        out.setLength(0);
        out.ensureCapacity(frames * 24);
        long end = start;
        String suffix = flight ? " 1\n" : " 0\n";
        for (int i = 0; i < frames; i++) {
            end += frameTimes[i];
            out.append((end + EPOCH_OFFSET_NANOS) / 1000).append(' ').append(frameTimes[i] / 1000).append(suffix);
        }
        try {
            java.nio.file.Files.writeString(FRAME_LOG_PATH, out,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (java.io.IOException e) {
            DX11Mod.LOGGER.warn("Could not write frame log {}", FRAME_LOG, e);
        }
    }
}
