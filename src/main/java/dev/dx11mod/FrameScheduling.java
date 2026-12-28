package dev.dx11mod;

public final class FrameScheduling {
    public static volatile boolean NO_YIELD, PRIORITIES;
    public static volatile int RENDER_PRIORITY;
    static {
        reloadFlags();
    }

    private static volatile Thread renderThread;
    private static volatile boolean windowFocused = true;
    private static volatile boolean windowIconified;

    private FrameScheduling() {}

    public static void reloadFlags() {
        NO_YIELD = !"false".equals(System.getProperty("dx11mod.noYield"));
        PRIORITIES = "true".equals(System.getProperty("dx11mod.threadPriorities"));
        RENDER_PRIORITY = Math.max(Thread.MIN_PRIORITY, Math.min(Thread.MAX_PRIORITY, Integer.getInteger("dx11mod.renderPriority", 7)));
        applyPriority();
    }

    public static void renderThread() {
        renderThread = Thread.currentThread();
        applyPriority();
    }

    public static void onWindowFocus(boolean focused, boolean iconified) {
        boolean nextFocused = focused && !iconified;
        if (windowFocused == nextFocused && windowIconified == iconified) return;
        windowFocused = nextFocused;
        windowIconified = iconified;
        applyPriority();
    }

    public static boolean isWindowFocused() {
        return windowFocused;
    }

    private static void applyPriority() {
        Thread rt = renderThread;
        if (rt == null) return;
        int target;
        if (windowIconified) {
            target = Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1);
        } else if (!windowFocused) {
            target = Thread.NORM_PRIORITY;
        } else {
            target = PRIORITIES ? Thread.MAX_PRIORITY : RENDER_PRIORITY;
        }
        if (rt.getPriority() != target) {
            rt.setPriority(target);
        }
    }
}
