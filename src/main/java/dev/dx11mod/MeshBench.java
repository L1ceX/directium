package dev.dx11mod;

import net.minecraft.client.Minecraft;

public final class MeshBench {
    private static final int REBUILDS = Integer.getInteger("dx11mod.meshBench", 0);
    private static final long WARMUP_NANOS = 30_000_000_000L, INTERVAL_NANOS = 10_000_000_000L;

    private static long joinedAt, lastRebuild;
    private static int done;
    private static final boolean BLOCKS = Boolean.getBoolean("dx11mod.meshBenchBlocks");
    private static int cameraX, cameraY, cameraZ, edits;

    private MeshBench() {}

    private static void daylight(Minecraft minecraft) {
        net.minecraft.client.server.IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) return;
        int x = (int) Math.floor(minecraft.player.getX()), z = (int) Math.floor(minecraft.player.getZ());
        int y = minecraft.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z) + 2;
        String tp = String.format(java.util.Locale.ROOT, "tp @p %d.5 %d %d.5 45 20", x, y, z);
        cameraX = x;
        cameraY = y;
        cameraZ = z;
        for (String command : new String[] {"gamerule advance_time false", "gamerule doDaylightCycle false", "time set 6000", "weather clear", "gamemode spectator @p", tp}) {
            server.executeIfPossible(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
        }
    }

    private static void editBlocks(Minecraft minecraft, int step) {
        net.minecraft.client.server.IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) return;
        int x0 = cameraX - 9, x1 = cameraX - 3, z0 = cameraZ + 3, z1 = cameraZ + 9, y0 = cameraY - 4, y1 = cameraY - 1;
        String block = step == 0 ? "minecraft:glass" : step == 1 ? "minecraft:stone" : "minecraft:air";
        if (step == 2) x1 = cameraX - 6;
        String command = String.format(java.util.Locale.ROOT, "fill %d %d %d %d %d %d %s", x0, y0, z0, x1, y1, z1, block);
        DX11Mod.LOGGER.info("[bench] block edit {}: {}", step, command);
        server.executeIfPossible(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
    }

    public static void frame() {
        if (REBUILDS <= 0) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.levelRenderer == null || minecraft.player == null) return;
        long now = System.nanoTime();
        if (done >= REBUILDS) {
            if (BLOCKS && edits < 3 && now - lastRebuild >= (edits + 1) * 2_000_000_000L) editBlocks(minecraft, edits++);
            return;
        }
        if (joinedAt == 0) joinedAt = now;
        if (now - joinedAt < WARMUP_NANOS || now - lastRebuild < INTERVAL_NANOS) return;
        lastRebuild = now;
        daylight(minecraft);
        done++;
        DX11Mod.LOGGER.info("[bench] mesh rebuild {}/{}", done, REBUILDS);
        minecraft.levelRenderer.allChanged();
    }
}
