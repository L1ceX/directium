package dev.dx11mod;

public final class CullStats {
    private static final long LOG_INTERVAL = 10_000_000_000L;
    private static long windowStart = System.nanoTime();
    private static int fullCount, partialCount;
    private static long fullNanos, fullMax, partialNanos, fullNodes;

    public static volatile boolean FAST = !"false".equals(System.getProperty("dx11mod.fastCull"));

    private CullStats() {}

    public static void reloadFlags() {
        FAST = !"false".equals(System.getProperty("dx11mod.fastCull"));
    }

    public static void end(long nanos) {
        if (!FrameStats.isEnabled()) return;
        record(-1, nanos);
    }

    public static void record(int nodes, long nanos) {
        if (!FrameStats.isEnabled()) return;
        recordSynced(nodes, nanos);
    }

    private static synchronized void recordSynced(int nodes, long nanos) {
        boolean full = Thread.currentThread().getName().startsWith("Worker");
        if (full) {
            fullCount++;
            fullNanos += nanos;
            fullMax = Math.max(fullMax, nanos);
            if (nodes > 0) fullNodes += nodes;
        } else {
            partialCount++;
            partialNanos += nanos;
        }
        long now = System.nanoTime();
        if (now - windowStart >= LOG_INTERVAL) {
            DX11Mod.LOGGER.info("[cull] {} full={} avg={}ms max={}ms nodes/full={} partial={} partialTotal={}ms",
                    FAST ? "fast" : "vanilla",
                    fullCount, fullCount == 0 ? 0 : String.format("%.2f", fullNanos / 1e6 / fullCount),
                    String.format("%.2f", fullMax / 1e6), fullCount == 0 ? 0 : fullNodes / fullCount,
                    partialCount, String.format("%.2f", partialNanos / 1e6));
            windowStart = now;
            fullCount = partialCount = 0;
            fullNanos = fullMax = partialNanos = fullNodes = 0;
        }
    }
}
