package dev.dx11mod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public final class FlightBench {
    private static final int SECONDS = Integer.getInteger("dx11mod.flight", 0);
    private static final double SPEED = Double.parseDouble(System.getProperty("dx11mod.flightSpeed", "20"));
    private static final double ALTITUDE = 30.0;
    private static final boolean ORBIT = "orbit".equals(System.getProperty("dx11mod.flightPath"));
    private static final boolean ULTIMATE = "ultimate".equals(System.getProperty("dx11mod.flightPath"));
    private static final boolean ELYTRA = "elytra".equals(System.getProperty("dx11mod.flightPath"));
    private static final boolean QUIT = Boolean.getBoolean("dx11mod.flightQuit");
    private static final boolean DAY_CLEAR = Boolean.getBoolean("dx11mod.flightDay");
    private static final double LEG_SECONDS = 20.0;
    private static final double ORBIT_RADIUS = 48.0;
    private static final double ULTIMATE_ORBIT_SPEED = 20.0;
    private static final double ULTIMATE_FORWARD_ORIGIN = 10000.0;
    private static final long WARMUP_NANOS = Math.max(5, Math.min(300, Integer.getInteger("dx11mod.flightWarmup", 15))) * 1_000_000_000L;
    private static final long SETTLE_NANOS = 1_000_000_000L;
    private static final int[] SHOT_TIMES = parseShotTimes(System.getProperty("dx11mod.benchShots", ""));
    private static int nextShotIdx = 0;

    private enum State { WAITING, FLYING, FLYING_ORBIT, SETTLING_FORWARD, FLYING_FORWARD, DONE }

    private static State state = State.WAITING;
    private static long joinedAt;
    private static long flightStart;
    private static long lastTeleport;
    private static long settleStart;
    private static long endedAt;
    private static double startX, startY, startZ;
    private static final AtomicBoolean tpPending = new AtomicBoolean();

    private FlightBench() {}

    public static boolean enabled() {
        return SECONDS > 0;
    }

    public static boolean flying() {
        return state == State.FLYING || state == State.FLYING_ORBIT || state == State.FLYING_FORWARD;
    }

    public static boolean isForward() {
        return state == State.SETTLING_FORWARD || state == State.FLYING_FORWARD;
    }

    public static String stageName() {
        if (state == State.FLYING_ORBIT) return "stage=orbit";
        if (state == State.FLYING_FORWARD) return "stage=forward";
        return "";
    }

    public static void frame() {
        if (!enabled()) return;
        if (state == State.DONE) {
            long quitDelay = QUIT ? 1_000_000_000L : 2_000_000_000L;
            if (QUIT && endedAt != 0 && System.nanoTime() - endedAt >= quitDelay) {
                endedAt = 0;
                Minecraft.getInstance().stop();
            }
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (minecraft.player == null || server == null) return;
        if (minecraft.screen instanceof net.minecraft.client.gui.screens.PauseScreen) {
            minecraft.setScreen(null);
        }
        long now = System.nanoTime();

        if (state == State.WAITING) {
            if (minecraft.screen != null || server.getTickCount() <= 0) return;
            if (joinedAt == 0) joinedAt = now;
            if (now - joinedAt < WARMUP_NANOS) return;
            startX = minecraft.player.getX();
            startY = minecraft.player.getY();
            startZ = minecraft.player.getZ();
            command(server, "gamemode spectator @p");
            if (DAY_CLEAR) {
                command(server, "time set 6000");
                command(server, "weather clear");
            }
            flightStart = lastTeleport = now;
            FrameStats.resetWindow();
            if (ULTIMATE) {
                state = State.FLYING_ORBIT;
                DX11Mod.LOGGER.info("[bench] flight start (ultimate) at {} {} {}", (int) startX, (int) startY, (int) startZ);
                DX11Mod.LOGGER.info("[bench] stage=orbit start");
            } else {
                state = State.FLYING;
                DX11Mod.LOGGER.info("[bench] flight start at {} {} {}", (int) startX, (int) startY, (int) startZ);
            }
            return;
        }

        if (state == State.SETTLING_FORWARD) {
            if (now - settleStart >= SETTLE_NANOS) {
                flightStart = lastTeleport = now;
                state = State.FLYING_FORWARD;
                FrameStats.resetWindow();
                double fwdSpeed = SPEED > 20.5 ? SPEED : 33.0;
                DX11Mod.LOGGER.info("[bench] stage=forward start at {} {} {} speed={}",
                        (int) ULTIMATE_FORWARD_ORIGIN, (int) Math.max(startY + 45.0, 118.0), (int) ULTIMATE_FORWARD_ORIGIN, fwdSpeed);
            }
            return;
        }

        FlightReach.sample(minecraft, now);
        double t = (now - flightStart) / 1e9;
        if (nextShotIdx < SHOT_TIMES.length && t >= SHOT_TIMES[nextShotIdx]) {
            int sec = SHOT_TIMES[nextShotIdx++];
            String name = "bench_t" + sec + "s.png";
            try {
                net.minecraft.client.Screenshot.grab(minecraft.gameDirectory, name, minecraft.getMainRenderTarget(), 1,
                        msg -> DX11Mod.LOGGER.info("[bench] screenshot saved: {}", name));
            } catch (Throwable ex) {
                DX11Mod.LOGGER.warn("[bench] screenshot failed: {}", name, ex);
            }
        }
        if (state == State.FLYING_ORBIT) {
            double orbitSeconds = Math.max(15.0, SECONDS * 0.5);
            if (DeepProfile.ENABLED) DeepProfile.tickFlightJfr("orbit", t, orbitSeconds);
            if (t >= orbitSeconds) {
                double fy = Math.max(startY + 45.0, 118.0);
                command(server, String.format(Locale.ROOT, "tp @p %.2f %.2f %.2f -90 12",
                        ULTIMATE_FORWARD_ORIGIN, fy, ULTIMATE_FORWARD_ORIGIN));
                DX11Mod.LOGGER.info("[bench] stage=orbit end");
                if (DeepProfile.ENABLED) DeepProfile.finishStageJfr("orbit");
                state = State.SETTLING_FORWARD;
                settleStart = System.nanoTime();
                FrameStats.resetWindow();
                return;
            }
            if (now - lastTeleport >= 50_000_000L) {
                lastTeleport = now;
                double a = ULTIMATE_ORBIT_SPEED * t / ORBIT_RADIUS;
                commandTp(server, String.format(Locale.ROOT, "tp @p %.2f %.2f %.2f %.1f 15",
                        startX + Math.cos(a) * ORBIT_RADIUS, startY + ALTITUDE, startZ + Math.sin(a) * ORBIT_RADIUS, Math.toDegrees(a) % 360));
            }
            return;
        }

        if (state == State.FLYING_FORWARD) {
            double orbitSeconds = Math.max(15.0, SECONDS * 0.5);
            double forwardSeconds = Math.max(15.0, SECONDS - orbitSeconds);
            double fwdSpeed = SPEED > 20.5 ? SPEED : 33.0;
            if (DeepProfile.ENABLED) DeepProfile.tickFlightJfr("forward", t, forwardSeconds);
            if (t >= forwardSeconds) {
                command(server, String.format(Locale.ROOT, "tp @p %.2f %.2f %.2f", startX, startY, startZ));
                if (!QUIT) command(server, "save-all flush");
                command(server, "tellraw @p {\"text\":\"[Directium Bench] Ultimate Orbit+Forward complete!\",\"color\":\"green\"}");
                state = State.DONE;
                DX11Mod.LOGGER.info("[bench] stage=forward end");
                if (DeepProfile.ENABLED) DeepProfile.finishAndSummarizeAllJfr();
                DX11Mod.LOGGER.info("[bench] flight end");
                endedAt = System.nanoTime();
                dumpFlightRecording();
                return;
            }
            if (now - lastTeleport >= 50_000_000L) {
                lastTeleport = now;
                double fy = Math.max(startY + 45.0, 118.0);
                commandTp(server, String.format(Locale.ROOT, "tp @p %.2f %.2f %.2f -90 12",
                        ULTIMATE_FORWARD_ORIGIN + fwdSpeed * t, fy, ULTIMATE_FORWARD_ORIGIN));
            }
            return;
        }

        if (DeepProfile.ENABLED) DeepProfile.tickFlightJfr(ORBIT ? "orbit" : "forward", t, SECONDS);
        if (t >= SECONDS) {
            command(server, String.format(Locale.ROOT, "tp @p %.2f %.2f %.2f", startX, startY, startZ));
            if (!QUIT) command(server, "save-all flush");
            command(server, "tellraw @p {\"text\":\"[Directium Bench] Orbit complete!\",\"color\":\"green\"}");
            state = State.DONE;
            if (DeepProfile.ENABLED) DeepProfile.finishAndSummarizeAllJfr();
            DX11Mod.LOGGER.info("[bench] flight end");
            endedAt = System.nanoTime();
            dumpFlightRecording();
            return;
        }
        if (now - lastTeleport >= 50_000_000L) {
            lastTeleport = now;
            if (ORBIT) {
                double a = SPEED * t / ORBIT_RADIUS;
                commandTp(server, String.format(Locale.ROOT, "tp @p %.2f %.2f %.2f %.1f 15",
                        startX + Math.cos(a) * ORBIT_RADIUS, startY + ALTITUDE, startZ + Math.sin(a) * ORBIT_RADIUS, Math.toDegrees(a) % 360));
            } else if (ELYTRA) {
                double x = startX, z = startZ, left = t;
                int[][] dirs = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};
                int leg = 0;
                while (true) {
                    double length = LEG_SECONDS * (leg / 2 + 1);
                    int[] d = dirs[leg % 4];
                    double step = Math.min(left, length) * SPEED;
                    x += d[0] * step;
                    z += d[1] * step;
                    if (left <= length) {
                        double yaw = Math.toDegrees(Math.atan2(-d[0], d[1]));
                        commandTp(server, String.format(Locale.ROOT, "tp @p %.2f %.2f %.2f %.1f 10", x, startY + ALTITUDE, z, yaw));
                        break;
                    }
                    left -= length;
                    leg++;
                }
            } else {
                commandTp(server, String.format(Locale.ROOT, "tp @p %.2f %.2f %.2f -90 15", startX + SPEED * t, startY + ALTITUDE, startZ));
            }
        }
    }

    private static int[] parseShotTimes(String prop) {
        if (prop == null || prop.isBlank()) return new int[0];
        String[] parts = prop.split(",");
        int[] out = new int[parts.length];
        int n = 0;
        for (String p : parts) {
            try {
                int v = Integer.parseInt(p.trim());
                if (v >= 0) out[n++] = v;
            } catch (NumberFormatException ignored) {}
        }
        return java.util.Arrays.copyOf(out, n);
    }

    private static void command(IntegratedServer server, String command) {
        server.executeIfPossible(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
    }

    private static void commandTp(IntegratedServer server, String command) {
        if (!tpPending.compareAndSet(false, true)) return;
        server.executeIfPossible(() -> {
            try {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command);
            } finally {
                tpPending.set(false);
            }
        });
    }

    static void dumpFlightRecording() {
        String file = System.getProperty("dx11mod.jfrDump");
        if (file == null) return;
        try {
            for (jdk.jfr.Recording recording : jdk.jfr.FlightRecorder.getFlightRecorder().getRecordings()) {
                recording.dump(java.nio.file.Path.of(file));
            }
            DX11Mod.LOGGER.info("[bench] flight recording written to {}", file);
        } catch (Exception e) {
            DX11Mod.LOGGER.warn("Could not write flight recording {}", file, e);
        }
    }
}
