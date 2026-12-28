package dev.dx11mod;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

public final class SessionSummary {
    private static final int BUCKETS = 20_001;
    private static final long[] histogram = new long[BUCKETS];
    private static long frames, frameNanos, over33, over50, over100, over250, worstNanos;
    private static long lastFrame, sessionStart, lastSummary;
    private static long cpuAtStart = -1, cpuNanos;
    private static final long SUMMARY_INTERVAL = Long.getLong("dx11mod.summarySeconds", 300) * 1_000_000_000L;
    private static final java.lang.management.ThreadMXBean THREADS = java.lang.management.ManagementFactory.getThreadMXBean();
    private static volatile String cachedCpuName;
    private static volatile long cachedTotalRamMb = initTotalRamMb();

    private static boolean probed;

    private static void probeHardware() {
        probed = true;
        Thread probe = new Thread(() -> {
            try {
                String name = new oshi.SystemInfo().getHardware().getProcessor().getProcessorIdentifier().getName();
                if (name != null && !name.isBlank()) cachedCpuName = name.trim();
            } catch (Throwable ignored) {
            }
            if (cachedTotalRamMb <= 0) {
                try {
                    cachedTotalRamMb = new oshi.SystemInfo().getHardware().getMemory().getTotal() >> 20;
                } catch (Throwable ignored) {
                }
            }
        }, "Directium-HWInfo");
        probe.setDaemon(true);
        probe.start();
    }

    private static long initTotalRamMb() {
        try {
            var os = java.lang.management.ManagementFactory.getOperatingSystemMXBean();
            if (os instanceof com.sun.management.OperatingSystemMXBean sunOs) {
                long bytes = sunOs.getTotalMemorySize();
                if (bytes > 0) return bytes >> 20;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private SessionSummary() {}

    public static void frame() {
        if (!FrameStats.isEnabled()) {
            lastFrame = 0;
            cpuAtStart = -1;
            return;
        }
        if (!probed) probeHardware();
        long now = System.nanoTime();
        if (sessionStart == 0) sessionStart = lastSummary = now;
        long previous = lastFrame;
        lastFrame = now;
        Minecraft mc = Minecraft.getInstance();
        boolean counted = mc != null && mc.level != null && mc.isWindowActive();
        if (!counted || previous == 0) {
            if (cpuAtStart >= 0) {
                cpuNanos += THREADS.getCurrentThreadCpuTime() - cpuAtStart;
                cpuAtStart = -1;
            }
        } else {
            if (cpuAtStart < 0) cpuAtStart = THREADS.getCurrentThreadCpuTime();
            long nanos = now - previous;
            histogram[(int) Math.min(BUCKETS - 1, nanos / 100_000L)]++;
            frames++;
            frameNanos += nanos;
            worstNanos = Math.max(worstNanos, nanos);
            if (nanos > 33_333_333L) over33++;
            if (nanos > 50_000_000L) over50++;
            if (nanos > 100_000_000L) over100++;
            if (nanos > 250_000_000L) over250++;
        }
        if (now - lastSummary >= SUMMARY_INTERVAL) {
            lastSummary = now;
            log("periodic");
        }
    }

    public static void exit() {
        if (FrameStats.isEnabled()) log("exit");
    }

    private static double percentileMs(double fraction) {
        long target = (long) Math.ceil(frames * fraction);
        long seen = 0;
        for (int i = 0; i < BUCKETS; i++) {
            seen += histogram[i];
            if (seen >= target) return (i + 1) / 10.0;
        }
        return BUCKETS / 10.0;
    }

    private static void log(String reason) {
        try {
            List<String> lines = new ArrayList<>();
            Minecraft mc = Minecraft.getInstance();
            long cpu = cpuNanos + (cpuAtStart >= 0 ? THREADS.getCurrentThreadCpuTime() - cpuAtStart : 0);
            double seconds = frameNanos / 1e9;
            lines.add(String.format(Locale.ROOT, "==== Directium session summary (%s) ====", reason));
            if (frames > 0) {
                lines.add(String.format(Locale.ROOT, "time in world %.0f s, %d frames, avg %.1f FPS (%.2f ms)",
                        seconds, frames, frames / seconds, frameNanos / 1e6 / frames));
                lines.add(String.format(Locale.ROOT, "1%% low %.1f FPS (p99 %.1f ms), 0.1%% low %.1f FPS (p99.9 %.1f ms), median %.1f ms, worst %.0f ms",
                        1000 / percentileMs(0.99), percentileMs(0.99), 1000 / percentileMs(0.999), percentileMs(0.999),
                        percentileMs(0.5), worstNanos / 1e6));
                lines.add(String.format(Locale.ROOT, "frames over 33 ms: %d, over 50 ms: %d, over 100 ms: %d, over 250 ms: %d (%.2f per minute over 50 ms)",
                        over33, over50, over100, over250, over50 / Math.max(seconds / 60, 1e-9)));
                lines.add(String.format(Locale.ROOT, "render thread CPU %.2f ms per frame (%.0f%% of the frame time)",
                        cpu / 1e6 / frames, cpu * 100.0 / frameNanos));
            } else {
                lines.add("no frames in a world yet");
            }
            lines.add("renderer: " + renderer());
            lines.add(String.format(Locale.ROOT, "cpu: %s, %d threads | ram %d MB, java heap max %d MB | %s %s | java %s",
                    cpuName(), Runtime.getRuntime().availableProcessors(), totalRamMb(), Runtime.getRuntime().maxMemory() >> 20,
                    System.getProperty("os.name"), System.getProperty("os.version"), System.getProperty("java.version")));
            if (mc != null && mc.options != null) {
                lines.add(String.format(Locale.ROOT, "settings: render distance %d, simulation %d, %dx%d %s, vsync %s, max fps %d, %s",
                        mc.options.renderDistance().get(), mc.options.simulationDistance().get(),
                        mc.getWindow().getWidth(), mc.getWindow().getHeight(), mc.getWindow().isFullscreen() ? "fullscreen" : "windowed",
                        mc.options.enableVsync().get(), mc.options.framerateLimit().get(),
                        mc.isLocalServer() ? "singleplayer" : mc.getCurrentServer() != null ? "multiplayer" : "no world"));
            }
            Map<String, String> switches = new TreeMap<>();
            for (String key : System.getProperties().stringPropertyNames()) {
                if (key.startsWith("dx11mod.")) switches.put(key.substring(8), System.getProperty(key));
            }
            lines.add("switches: " + switches);
            List<String> mods = new ArrayList<>();
            for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
                String id = mod.getMetadata().getId();
                if (id.equals("minecraft") || id.equals("java") || id.startsWith("fabric") || id.equals("mixinextras")) continue;
                mods.add(id + " " + mod.getMetadata().getVersion().getFriendlyString());
            }
            lines.add("mods (" + mods.size() + "): " + String.join(", ", mods));
            lines.add("==== end of summary ====");
            for (String line : lines) DX11Mod.LOGGER.info("[summary] {}", line);
        } catch (RuntimeException e) {
            DX11Mod.LOGGER.warn("Could not write the session summary", e);
        }
    }

    private static String renderer() {
        try {
            com.mojang.blaze3d.systems.GpuDevice device = com.mojang.blaze3d.systems.RenderSystem.tryGetDevice();
            if (device == null) return "unknown";
            return device.getBackendName() + " | " + device.getRenderer() + " | " + device.getVendor() + " | " + device.getVersion();
        } catch (RuntimeException e) {
            return "unknown (" + e + ")";
        }
    }

    private static String cpuName() {
        String name = cachedCpuName;
        if (name != null) return name;
        String id = System.getenv("PROCESSOR_IDENTIFIER");
        return id != null && !id.isBlank() ? id.trim() : "unknown";
    }

    private static long totalRamMb() {
        return cachedTotalRamMb;
    }
}
