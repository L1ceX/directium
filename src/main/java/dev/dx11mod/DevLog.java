package dev.dx11mod;

import dev.dx11mod.d3d.DevProbe;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class DevLog {
    public static final boolean ENABLED = Boolean.getBoolean("dx11mod.devLog") || DevLog.class.getResource("/directium-dev.txt") != null;

    private static final long FREEZE = 400_000_000L, SECOND = 1_000_000_000L;
    private static final int KEEP_FILES = 12;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final Pattern USER_FOLDER = Pattern.compile("(?i)([\\\\/]users[\\\\/])[^\\\\/\\s\"']+");
    private static final LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>(20_000);

    private static volatile long beat, submitted;
    private static volatile boolean presenting, inWorld, focused, closing;
    private static volatile Thread renderThread;
    private static volatile String scene = "starting", output = "";
    private static volatile DevProbe probe;
    private static volatile long probeAt, completed = -1, screenAsked;
    private static volatile String screenStep = "", screen = "";
    private static volatile int removed;
    private static volatile String hardware = "";

    private static long secondStart, lastFrame, frames, worst, presentSum, presentMax, presentNow, behindSum, behindMax, lastGc;
    private static int freezes, byGame, byCard, byWindows, resets;
    private static long frozen, longest;

    private DevLog() {}

    static void start() {
        if (!ENABLED) return;
        System.setProperty("dx11mod.logFps", "true");
        System.setProperty("dx11mod.gpuTimers", "true");
        Path folder = FabricLoader.getInstance().getGameDir().resolve("directium-dev-logs");
        String name = "directium-dev_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) + ".txt";
        FileChannel file;
        try {
            Files.createDirectories(folder);
            try (var old = Files.list(folder)) {
                List<Path> ours = old.filter(p -> p.getFileName().toString().matches("directium-dev_.*\\.txt")).sorted(Comparator.reverseOrder()).toList();
                for (int i = KEEP_FILES - 1; i < ours.size(); i++) Files.deleteIfExists(ours.get(i));
            }
            file = FileChannel.open(folder.resolve(name), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            DX11Mod.LOGGER.warn("No developer log", e);
            return;
        }
        Thread writer = daemon("Directium dev log", () -> write(file));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            closing = true;
            summary("game closed");
            try {
                writer.join(3000);
            } catch (InterruptedException ignored) {
            }
        }, "Directium dev log end"));
        line("==== Directium developer log, build " + build() + " ====");
        copyLog();
        daemon("Directium dev watch", DevLog::watch);
        daemon("Directium dev system info", () -> system("at start", 3 * 24 * 60));
    }

    static void device(long device, long context, String description) {
        if (!ENABLED) return;
        renderThread = Thread.currentThread();
        output = description;
        DevProbe p = new DevProbe(device, context);
        line("[device] " + description + ", driver " + p.driver() + ", gpu progress " + (p.hasFence() ? "known" : "NOT known (old driver)"));
        beat = System.nanoTime();
        probe = p;
        daemon("Directium dev probe", DevLog::ask);
        daemon("Directium dev screen", DevLog::askScreen);
    }

    static void deviceClosing() {
        if (!ENABLED) return;
        probe = null;
        beat = 0;
        LockSupportPause.millis(60);
    }

    static void alive() {
        if (ENABLED) beat = System.nanoTime();
    }

    public static void beforePresent() {
        DevProbe p = probe;
        if (!ENABLED || p == null) return;
        p.signal(submitted + 1);
        submitted++;
        beat = System.nanoTime();
        presenting = true;
        if (FAKE > 0) fake();
    }

    public static void afterPresent(long nanos, int result) {
        DevProbe p = probe;
        if (!ENABLED || p == null) return;
        long now = System.nanoTime();
        presenting = false;
        beat = now;
        presentNow = nanos;
        if (result != 0 && result != lastResult) line("[present] result 0x" + Integer.toHexString(result) + (result < 0 ? ", device state 0x" + Integer.toHexString(p.removedReason()) : ""));
        lastResult = result;
        long done = p.completed();
        long behind = done < 0 ? 0 : submitted - done;
        long frame = lastFrame == 0 ? 0 : now - lastFrame;
        lastFrame = now;
        frames++;
        worst = Math.max(worst, frame);
        presentSum += nanos;
        presentMax = Math.max(presentMax, nanos);
        behindSum += behind;
        behindMax = Math.max(behindMax, behind);
        if (frame > 100_000_000L && inWorld) {
            line(String.format(Locale.ROOT, "[long frame] %d ms, of it showing the frame %d ms, gpu %d frames behind", frame / 1_000_000, nanos / 1_000_000, behind));
        }
        if (secondStart == 0) secondStart = now;
        if (now - secondStart >= SECOND) second(now);
    }

    private static int lastResult;

    private static void second(long now) {
        Minecraft mc = Minecraft.getInstance();
        String where = "menu";
        if (mc != null) {
            inWorld = mc.level != null;
            focused = mc.isWindowActive();
            var window = mc.getWindow();
            if (inWorld) {
                where = mc.level.dimension().identifier().getPath() + " rd=" + mc.options.renderDistance().get();
                try {
                    where += " sections=" + mc.levelRenderer.countRenderedSections();
                } catch (RuntimeException ignored) {
                }
            }
            if (mc.screen != null) where += " screen=" + mc.screen.getClass().getSimpleName();
            where += " " + window.getWidth() + "x" + window.getHeight() + (window.isFullscreen() ? " fullscreen" : " window") + (focused ? "" : " NOT FOCUSED")
                    + (mc.options.enableVsync().get() ? " vsync" : "") + " cap=" + mc.options.framerateLimit().get();
        }
        try {
            var pack = dev.dx11mod.api.Dx11ModApi.activeBackend();
            where += pack != null && pack.isEnabled() ? " shaders=" + pack.activePackName() : " shaders=off";
        } catch (RuntimeException ignored) {
        }
        scene = where;
        long gc = 0;
        for (var bean : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) gc += Math.max(0, bean.getCollectionTime());
        Runtime memory = Runtime.getRuntime();
        line(String.format(Locale.ROOT, "[second] fps=%.0f worst=%.1fms present avg=%.2f max=%.1fms gpuBehind avg=%.1f max=%d gc=%dms heap=%d/%dMB%s%s | %s",
                frames * 1e9 / (now - secondStart), worst / 1e6, presentSum / 1e6 / frames, presentMax / 1e6, (double) behindSum / frames, behindMax,
                gc - lastGc, memory.totalMemory() - memory.freeMemory() >> 20, memory.maxMemory() >> 20, screen, hardware, where));
        lastGc = gc;
        secondStart = now;
        frames = worst = presentSum = presentMax = behindSum = behindMax = 0;
    }

    private static void ask() {
        long clocks = 0;
        while (!closing) {
            DevProbe p = probe;
            if (p == null) return;
            try {
                completed = p.completed();
                removed = p.removedReason();
                long now = System.nanoTime();
                if (now - clocks > SECOND) {
                    hardware = p.memory() + p.clocks();
                    clocks = now;
                }
                probeAt = now;
            } catch (Throwable t) {
                line("[probe] failed, going on without: " + t);
                return;
            }
            LockSupportPause.millis(25);
        }
    }

    private static void askScreen() {
        while (!closing) {
            DevProbe p = probe;
            if (p == null) return;
            long start = System.nanoTime();
            screenStep = "THE MONITOR DOES NOT REFRESH";
            screenAsked = start;
            int monitor = p.waitForMonitor();
            long middle = System.nanoTime();
            screenStep = "WINDOWS MAKES NO PICTURES";
            screenAsked = middle;
            int windows = p.waitForWindows();
            long end = System.nanoTime();
            screenAsked = 0;
            screen = " monitor=" + (monitor < 0 ? "0x" + Integer.toHexString(monitor) : (middle - start) / 1_000_000 + "ms")
                    + " windows=" + (windows < 0 ? "0x" + Integer.toHexString(windows) : (end - middle) / 1_000_000 + "ms");
            if (end - start > 300_000_000L) line("[screen] stood still:" + screen + ", the game " + (System.nanoTime() - beat > 200_000_000L ? "too" : "was running"));
            LockSupportPause.millis(250);
        }
    }

    private static void watch() {
        long frozenBeat = 0, nextReport = 0, lastSystem = 0, frozenAt = 0, doneAtStart = 0;
        long freezeEnd = 0;
        boolean inPresent = false, cardBusy = false, world = false, dumped = false, keys = false;
        while (!closing) {
            LockSupportPause.millis(10);
            long last = beat, now = System.nanoTime();
            DevProbe p = probe;
            if (p == null || last == 0) continue;
            boolean pressed = p.driverResetKeys();
            if (pressed && !keys) {
                resets++;
                boolean frozenNow = frozenBeat != 0;
                line("[RESET KEYS] Win+Ctrl+Shift+B pressed; the game " + (frozenNow ? "has been frozen for " + (now - frozenAt) / 1_000_000 + " ms"
                        : now - freezeEnd < 5 * SECOND && freezeEnd != 0 ? "froze " + (now - freezeEnd) / 1_000_000 + " ms ago" : "IS RUNNING: only the picture on the screen stands still")
                        + state(now));
            }
            keys = pressed;

            if (frozenBeat != 0 && last != frozenBeat) {
                long length = last - frozenBeat;
                freezeEnd = now;
                String who = cardBusy ? "the graphics card had not finished the frames it was given" : inPresent ? "the card was done, Windows / the driver did not take the frame"
                        : "the game itself (see the stack above)";
                line(String.format(Locale.ROOT, "[FREEZE END] %d ms, %s%s", length / 1_000_000, who, state(now)));
                if (world) {
                    freezes++;
                    frozen += length;
                    longest = Math.max(longest, length);
                    if (cardBusy) byCard++;
                    else if (inPresent) byWindows++;
                    else byGame++;
                }
                if (length > 1500_000_000L && now - lastSystem > 60 * SECOND) {
                    lastSystem = now;
                    daemon("Directium dev system info", () -> system("after a freeze", 5));
                }
                frozenBeat = 0;
            }
            if (now - last < FREEZE) continue;
            if (frozenBeat == 0) {
                frozenBeat = last;
                frozenAt = last;
                inPresent = presenting;
                world = inWorld;
                dumped = false;
                doneAtStart = completed;
                cardBusy = doneAtStart >= 0 && doneAtStart < submitted;
                line("[FREEZE] no frame for " + (now - last) / 1_000_000 + " ms, " + (inPresent ? "stuck while showing the frame (Present)" : "stuck while making the frame")
                        + (world ? "" : ", not in a world (loading is normal here)") + state(now) + " | " + scene + stack(renderThread, 24));
                nextReport = now + 600_000_000L;
            } else if (now >= nextReport) {
                line(String.format(Locale.ROOT, "[FREEZE] still, %d ms; since the start: gpu finished %d frames%s",
                        (now - last) / 1_000_000, completed - doneAtStart, state(now)));
                if (!dumped && now - last > 2 * SECOND) {
                    dumped = true;
                    threads();
                }
                nextReport = now + (now - last > 10 * SECOND ? 5 * SECOND : SECOND);
            }
        }
    }

    private static String state(long now) {
        long silent = probeAt == 0 ? 0 : now - probeAt;
        long asked = screenAsked;
        String screenNow = asked != 0 && now - asked > 200_000_000L ? ", " + screenStep + " for " + (now - asked) / 1_000_000 + " ms" : "," + screen;
        return String.format(Locale.ROOT, " [gpu reached frame %d of %d, device 0x%x%s%s%s]", completed, submitted, removed,
                silent > 300_000_000L ? ", DRIVER DOES NOT ANSWER for " + silent / 1_000_000 + " ms" : "", screenNow, hardware);
    }

    private static String stack(Thread thread, int depth) {
        if (thread == null) return "";
        StringBuilder out = new StringBuilder();
        StackTraceElement[] all = thread.getStackTrace();
        for (int i = 0; i < Math.min(depth, all.length); i++) out.append("\n    at ").append(all[i]);
        return out.toString();
    }

    private static void threads() {
        StringBuilder out = new StringBuilder("[threads] render thread now:").append(stack(renderThread, 12));
        long[] deadlocked = java.lang.management.ManagementFactory.getThreadMXBean().findDeadlockedThreads();
        if (deadlocked != null) out.append("\n  DEADLOCK between threads ").append(java.util.Arrays.toString(deadlocked));
        int shown = 0;
        for (var entry : Thread.getAllStackTraces().entrySet()) {
            Thread t = entry.getKey();
            boolean server = t.getName().equals("Server thread");
            if (t == renderThread || t.getName().startsWith("Directium dev") || shown >= 12 && !server) continue;
            if (!server && t.getState() != Thread.State.BLOCKED && t.getState() != Thread.State.RUNNABLE || entry.getValue().length < 4) continue;
            shown++;
            out.append("\n  ").append(t.getName()).append(' ').append(t.getState());
            for (int i = 0; i < Math.min(6, entry.getValue().length); i++) out.append("\n    at ").append(entry.getValue()[i]);
        }
        line(out.toString());
    }

    private static void system(String when, int minutes) {
        String script = "$ErrorActionPreference='SilentlyContinue'; [Console]::OutputEncoding=[Text.Encoding]::UTF8; "
                + (when.equals("at start") ? "$w=Get-ItemProperty 'HKLM:\\SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion'; 'windows: '+$w.ProductName+' '+$w.DisplayVersion+' build '+$w.CurrentBuild+'.'+$w.UBR; "
                + "Get-CimInstance Win32_VideoController | % { 'card: '+$_.Name+' driver '+$_.DriverVersion+' of '+$_.DriverDate.ToString('yyyy-MM-dd')+' '+$_.CurrentHorizontalResolution+'x'+$_.CurrentVerticalResolution+'@'+$_.CurrentRefreshRate }; "
                + "$g=Get-ItemProperty 'HKLM:\\SYSTEM\\CurrentControlSet\\Control\\GraphicsDrivers'; 'HwSchMode='+$g.HwSchMode+' TdrDelay='+$g.TdrDelay+' TdrLevel='+$g.TdrLevel; "
                + "'OverlayTestMode='+(Get-ItemProperty 'HKLM:\\SOFTWARE\\Microsoft\\Windows\\Dwm').OverlayTestMode; "
                + "'DirectX settings: '+(Get-ItemProperty 'HKCU:\\SOFTWARE\\Microsoft\\DirectX\\UserGpuPreferences').DirectXUserGlobalSettings; "
                + "'GameDVR='+(Get-ItemProperty 'HKCU:\\System\\GameConfigStore').GameDVR_Enabled; "
                + "'overlays running: '+((Get-Process RTSS,MSIAfterburner,Discord,RadeonSoftware,AMDRSServ,obs64,obs32,wallpaper32,wallpaper64,GameBar,Overwolf,steam,GameOverlayUI,'NVIDIA*',Medal,Action | % Name | Sort-Object -Unique) -join ', '); " : "")
                + "$t=(Get-Date).AddMinutes(-" + minutes + "); "
                + "$e=@(Get-WinEvent -FilterHashtable @{LogName='System';StartTime=$t;Level=1,2,3} | ? { $_.ProviderName -match 'Display|amdkm|amdwddm|atikm|nvlddm|DxgKrnl|WHEA|Kernel-Power' }); "
                + "$e+=@(Get-WinEvent -FilterHashtable @{LogName='Application';StartTime=$t} | ? { $_.Message -match 'LiveKernelEvent|dwm\\.exe|atiumd|amdxx' }); "
                + "'driver errors in the Windows log: '+$e.Count; "
                + "$e | Sort-Object TimeCreated -Descending | Select-Object -First 25 | % { $m=($_.Message -replace '\\s+',' '); $_.TimeCreated.ToString('MM-dd HH:mm:ss')+' '+$_.ProviderName+' '+$_.Id+': '+$m.Substring(0,[Math]::Min(220,$m.Length)) }";
        try {
            Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script)
                    .redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("NUL"))).start();
            StringBuilder out = new StringBuilder("[system] ").append(when);
            Thread guard = daemon("Directium dev system limit", () -> {
                try {
                    if (!process.waitFor(60, TimeUnit.SECONDS)) process.destroyForcibly();
                } catch (InterruptedException ignored) {
                }
            });
            try (var reader = process.inputReader(StandardCharsets.UTF_8)) {
                for (String s; (s = reader.readLine()) != null; ) if (!s.isBlank()) out.append("\n    ").append(s);
            }
            guard.interrupt();
            line(out.toString());
        } catch (IOException e) {
            line("[system] not available: " + e.getMessage());
        }
    }

    private static void copyLog() {
        try {
            var appender = new AbstractAppender("DirectiumDev", null, null, true, Property.EMPTY_ARRAY) {
                private long window;
                private int foreign;

                @Override
                public synchronized void append(LogEvent event) {
                    String logger = String.valueOf(event.getLoggerName());
                    boolean ours = logger.toLowerCase(Locale.ROOT).contains("directium");
                    if (!ours) {
                        if (!event.getLevel().isMoreSpecificThan(Level.WARN)) return;
                        long now = System.nanoTime();
                        if (now - window > 10 * SECOND) {
                            window = now;
                            foreign = 0;
                        }
                        if (++foreign > 30) return;
                    }
                    StringBuilder out = new StringBuilder("[").append(event.getLevel()).append("] ").append(ours ? "" : logger + ": ").append(event.getMessage().getFormattedMessage());
                    int depth = 0;
                    for (Throwable t = event.getThrown(); t != null && depth < 4; t = t.getCause(), depth++) {
                        out.append("\n  ").append(t);
                        for (int i = 0; i < Math.min(12, t.getStackTrace().length); i++) out.append("\n    at ").append(t.getStackTrace()[i]);
                    }
                    line(out.toString());
                }
            };
            appender.start();
            ((LoggerContext) LogManager.getContext(false)).getRootLogger().addAppender(appender);
        } catch (Throwable t) {
            line("[log] the game log is not copied: " + t);
        }
    }

    private static void summary(String why) {
        line(String.format(Locale.ROOT, "==== %s: %d freezes in a world (longest %d ms, %d s together): game %d, graphics card %d, Windows/driver %d; reset keys pressed %d times; output: %s ====",
                why, freezes, longest / 1_000_000, frozen / SECOND, byGame, byCard, byWindows, resets, output));
    }

    private static void line(String text) {
        lines.offer(LocalTime.now().format(TIME) + " " + USER_FOLDER.matcher(text).replaceAll("$1*") + System.lineSeparator());
    }

    private static void write(FileChannel file) {
        long forced = System.nanoTime();
        while (true) {
            try {
                String text = closing ? lines.poll() : lines.poll(200, TimeUnit.MILLISECONDS);
                if (text != null) {
                    ByteBuffer bytes = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
                    while (bytes.hasRemaining()) file.write(bytes);
                }
                if (closing && text == null || text != null && text.contains("[FREEZE") || System.nanoTime() - forced > 5 * SECOND) {
                    file.force(false);
                    forced = System.nanoTime();
                }
                if (closing && text == null) {
                    file.close();
                    return;
                }
            } catch (InterruptedException ignored) {
            } catch (IOException e) {
                return;
            }
        }
    }

    private static String build() {
        try (InputStream in = DevLog.class.getResourceAsStream("/directium-dev.txt")) {
            return in == null ? "(switched on by hand)" : new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "?";
        }
    }

    private static Thread daemon(String name, Runnable work) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static final class LockSupportPause {
        static void millis(long ms) {
            java.util.concurrent.locks.LockSupport.parkNanos(ms * 1_000_000L);
        }
    }

    private static final int FAKE = ENABLED ? Integer.getInteger("dx11mod.devLogFake", 0) : 0;
    private static long fakeStart;
    private static int faked;

    private static void fake() {
        if (!inWorld) return;
        if (fakeStart == 0) fakeStart = System.nanoTime();
        long seconds = (System.nanoTime() - fakeStart) / SECOND;
        if (faked == 0 && seconds >= FAKE) {
            faked = 1;
            LockSupportPause.millis(3000);
        } else if (faked == 1 && seconds >= FAKE + 8) {
            faked = 2;
            presenting = false;
            LockSupportPause.millis(3000);
            presenting = true;
        }
    }
}
