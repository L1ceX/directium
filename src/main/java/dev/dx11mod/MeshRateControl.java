package dev.dx11mod;

public final class MeshRateControl {
    private static volatile int balance;
    private static volatile int explicitMaxMeshPerSec;
    private static volatile int forwardMaxMeshPerSec;
    private static volatile long explicitUploadBudgetNs = -1L;
    private static volatile long cachedUploadBudgetNs = 1_500_000L;

    private static volatile boolean tickSmooth;
    private static final long TICK_SMOOTH_MAX_FRAME_NS = 5_000_000L;
    private static boolean tickedThisFrame, deferredLastFrame;
    private static long lastCompileNs;

    static {
        reloadFlags();
    }

    private MeshRateControl() {}

    public static void reloadFlags() {
        int b = Integer.getInteger("dx11mod.fpsChunksBalance", 0);
        balance = Math.max(-100, Math.min(100, b));
        tickSmooth = Boolean.getBoolean("dx11mod.tickSmooth");
        explicitMaxMeshPerSec = Math.max(0, Integer.getInteger("dx11mod.maxMeshPerSec", 0));
        forwardMaxMeshPerSec = Math.max(0, Integer.getInteger("dx11mod.forwardMaxMeshPerSec", 0));

        String rawBudget = System.getProperty("dx11mod.uploadBudgetMs");
        if (rawBudget != null && !rawBudget.isBlank()) {
            try {
                double ms = Double.parseDouble(rawBudget.trim());
                explicitUploadBudgetNs = ms <= 0.0 ? 0L : (long) (ms * 1_000_000.0);
            } catch (NumberFormatException ignored) {
                explicitUploadBudgetNs = -1L;
            }
        } else {
            explicitUploadBudgetNs = -1L;
        }
        if (explicitUploadBudgetNs >= 0L) {
            cachedUploadBudgetNs = explicitUploadBudgetNs;
        } else {
            double ms = balance < 0
                    ? 1.5 + (balance / 100.0) * 1.0
                    : (balance > 0 ? 1.5 + (balance / 100.0) * 5.0 : 1.5);
            cachedUploadBudgetNs = (long) (ms * 1_000_000.0);
        }
    }

    public static void onClientTick() {
        tickedThisFrame = true;
    }

    public static boolean deferChunkWork() {
        if (!tickSmooth) return false;
        long now = System.nanoTime();
        long frame = now - lastCompileNs;
        lastCompileNs = now;
        boolean defer = tickedThisFrame && !deferredLastFrame && frame < TICK_SMOOTH_MAX_FRAME_NS;
        tickedThisFrame = false;
        deferredLastFrame = defer;
        return defer;
    }

    public static int balance() {
        return balance;
    }

    public static int activeLimit() {
        int fwd = forwardMaxMeshPerSec;
        if (fwd > 0 && FlightBench.isForward()) return fwd;
        if (explicitMaxMeshPerSec > 0) return explicitMaxMeshPerSec;
        int b = balance;
        if (b < 0) {
            double t = (-b) / 100.0;
            return Math.max(40, (int) Math.round(260.0 - t * 210.0));
        }
        return 0;
    }

    public static long uploadBudgetNs() {
        return cachedUploadBudgetNs;
    }
}
