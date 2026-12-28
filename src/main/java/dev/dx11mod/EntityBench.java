package dev.dx11mod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

import java.util.Locale;

public final class EntityBench {
    private static final int SCENE = Integer.getInteger("dx11mod.entityBench", 0);
    private static final boolean ENABLED = SCENE > 0;
    private static final long SETUP_NANOS = 10_000_000_000L;
    private static final String[] MOBS = {"cow", "sheep", "zombie", "villager", "armor_stand"};
    private static final String[] LAYERED_MOBS = {"horse", "spider", "enderman", "slime", "cow"};
    private static final int ROWS = 12, COLUMNS = 25;

    private enum State { WAITING, RUNNING }

    private static State state = State.WAITING;
    private static long joinedAt, lastParticles, builtAt;
    private static boolean dumped;
    private static int baseX, baseY, baseZ;

    private EntityBench() {}

    public static void frame() {
        if (!ENABLED) return;
        Minecraft minecraft = Minecraft.getInstance();
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (minecraft.player == null || server == null) return;
        long now = System.nanoTime();
        if (state == State.WAITING) {
            if (joinedAt == 0) joinedAt = now;
            if (now - joinedAt < SETUP_NANOS) return;
            baseX = (int) Math.floor(minecraft.player.getX()) + 8;
            baseY = (int) Math.floor(minecraft.player.getY()) + 20;
            baseZ = (int) Math.floor(minecraft.player.getZ()) - COLUMNS;
            build(server);
            state = State.RUNNING;
            lastParticles = builtAt = now;
            DX11Mod.LOGGER.info("[bench] entity scene built at {} {} {}", baseX, baseY, baseZ);
            return;
        }
        if (!dumped && now - builtAt >= 56_000_000_000L) {
            dumped = true;
            FlightBench.dumpFlightRecording();
        }
        if (now - lastParticles >= 500_000_000L) {
            lastParticles = now;
            command(server, String.format(Locale.ROOT, "particle minecraft:flame %d %d %d 6 2 6 0.02 300 force",
                    baseX + ROWS, baseY + 3, baseZ + COLUMNS));
            command(server, String.format(Locale.ROOT, "particle minecraft:smoke %d %d %d 6 2 6 0.02 200 force",
                    baseX + ROWS, baseY + 3, baseZ + COLUMNS));
        }
    }

    private static void build(IntegratedServer server) {
        command(server, "gamemode spectator @p");
        command(server, "gamerule doMobSpawning false");
        command(server, "gamerule doDaylightCycle false");
        command(server, "time set 6000");
        command(server, String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:stone", baseX - 2, baseY - 1, baseZ - 2,
                baseX + ROWS * 2 + 12, baseY - 1, baseZ + COLUMNS * 2 + 2));
        for (int row = 0; row < ROWS; row++) {
            String[] mobs = SCENE == 2 ? LAYERED_MOBS : MOBS;
            String mob = mobs[row % mobs.length];
            String extra = mob.equals("horse") ? ",Variant:" + (row / mobs.length % 4 + 1) * 256 : mob.equals("slime") ? ",Size:1" : "";
            for (int column = 0; column < COLUMNS; column++) {
                command(server, String.format(Locale.ROOT, "summon minecraft:%s %d %d %d {NoAI:1b,PersistenceRequired:1b,Silent:1b,Rotation:[90f,0f]%s}",
                        mob, baseX + row * 2, baseY, baseZ + column * 2, extra));
            }
        }
        int rowX = baseX + ROWS * 2 + 2;
        command(server, String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:chest[facing=west]", rowX, baseY, baseZ, rowX, baseY, baseZ + COLUMNS * 2));
        command(server, String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:chest[facing=west]", rowX, baseY + 1, baseZ, rowX, baseY + 1, baseZ + COLUMNS * 2));
        command(server, String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:oak_sign[rotation=4]", rowX + 2, baseY, baseZ, rowX + 2, baseY, baseZ + COLUMNS * 2));
        command(server, String.format(Locale.ROOT, "tp @p %d %d %d -90 25", baseX - 10, baseY + 8, baseZ + COLUMNS));
    }

    private static void command(IntegratedServer server, String command) {
        server.executeIfPossible(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
    }
}
