package dev.dx11mod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.Heightmap;

final class FlightReach {
    private static final long INTERVAL_NANOS = 500_000_000L;
    private static final int HALF_WIDTH = 2;
    private static final double STEEPEST = 0.9;
    private static final int MISSING = 0, RECEIVED = 1, READY = 2, BELOW = 3;

    private static long lastSample;
    private static int samples, aheadSum, aheadMin, loadedSum;
    private static long frontReady, frontTotal;

    private FlightReach() {}

    static void reset() {
        samples = aheadSum = loadedSum = 0;
        aheadMin = Integer.MAX_VALUE;
        frontReady = frontTotal = 0;
    }

    static void sample(Minecraft mc, long now) {
        if (now - lastSample < INTERVAL_NANOS || mc.level == null || mc.player == null) return;
        lastSample = now;
        int distance = mc.options.getEffectiveRenderDistance();
        double yaw = Math.toRadians(mc.player.getYRot());
        double dx = -Math.sin(yaw), dz = Math.cos(yaw);
        int ahead = 0, loaded = 0;
        boolean aheadOpen = true, loadedOpen = true;
        long ready = 0, total = 0;
        for (int d = 1; d <= distance; d++) {
            int stripReady = 0, stripLoaded = 0;
            for (int side = -d; side <= d; side++) {
                if (d * d + side * side > distance * distance) continue;
                int state = column(mc, mc.level, d * dx - side * dz, d * dz + side * dx);
                if (state != BELOW) total++;
                if (state == READY) ready++;
                if (Math.abs(side) <= HALF_WIDTH) {
                    if (state >= READY) stripReady++;
                    if (state >= RECEIVED) stripLoaded++;
                }
            }
            int width = 0;
            for (int side = -Math.min(d, HALF_WIDTH); side <= Math.min(d, HALF_WIDTH); side++) {
                if (d * d + side * side <= distance * distance) width++;
            }
            aheadOpen &= stripReady * 2 > width;
            loadedOpen &= stripLoaded * 2 > width;
            if (aheadOpen) ahead = d;
            if (loadedOpen) loaded = d;
        }
        if (samples == 0) aheadMin = ahead;
        samples++;
        aheadSum += ahead;
        aheadMin = Math.min(aheadMin, ahead);
        loadedSum += loaded;
        frontReady += ready;
        frontTotal += total;
    }

    private static int column(Minecraft mc, ClientLevel level, double chunksX, double chunksZ) {
        int x = Mth.floor(mc.player.getX() + chunksX * 16), z = Mth.floor(mc.player.getZ() + chunksZ * 16);
        if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) return MISSING;
        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
        if (mc.player.getEyeY() - y > STEEPEST * 16 * Math.hypot(chunksX, chunksZ)) return BELOW;
        return mc.levelRenderer.isSectionCompiledAndVisible(new BlockPos(x, y, z)) ? READY : RECEIVED;
    }

    static void log() {
        if (samples == 0) return;
        DX11Mod.LOGGER.info("[bench] reach: ahead={} min={} loaded={} front={}% samples={}",
                String.format(java.util.Locale.ROOT, "%.1f", aheadSum / (double) samples), aheadMin,
                String.format(java.util.Locale.ROOT, "%.1f", loadedSum / (double) samples),
                String.format(java.util.Locale.ROOT, "%.0f", 100.0 * frontReady / Math.max(frontTotal, 1)), samples);
        reset();
    }
}
