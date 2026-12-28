package dev.dx11mod;

import com.mojang.blaze3d.shaders.ShaderSource;
import dev.dx11mod.backend.D3D11Device;
import dev.dx11mod.d3d.D3D11Context;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;

import java.util.concurrent.locks.LockSupport;

public final class DX11Renderer {
    private static final long CHUNKGEN_YIELD_TARGET_NANOS = computeChunkGenTargetNanos();
    @Nullable private static D3D11Context ctx;
    @Nullable private static D3D11Device device;
    private static boolean vsync = true;
    private static long lastPresentNanos;
    private static long yieldDebtNanos;

    private static long computeChunkGenTargetNanos() {
        int fps = Integer.getInteger("dx11mod.chunkGenFpsTarget", 1350);
        return fps > 0 ? 1_000_000_000L / fps : 0L;
    }

    private DX11Renderer() {}

    @Nullable
    public static D3D11Device createDevice(long glfwWindow, ShaderSource shaderSource) {
        if (!DX11Mod.CONFIG.enabled) return null;
        try {
            long hwnd = GLFWNativeWin32.glfwGetWin32Window(glfwWindow);
            int[] w = new int[1], h = new int[1];
            GLFW.glfwGetFramebufferSize(glfwWindow, w, h);
            ctx = new D3D11Context(hwnd, w[0], h[0], DX11Mod.CONFIG.debug);
            device = new D3D11Device(ctx, shaderSource);
            DX11Mod.LOGGER.info("Rendering with Direct3D 11: {}", ctx.describe());
            DevLog.device(ctx.device(), ctx.context(), ctx.describe());
            return device;
        } catch (Throwable t) {
            shutdown();
            throw new IllegalStateException("Failed to initialize Direct3D 11. Set enabled=false in config/dx11mod.properties to use OpenGL.", t);
        }
    }

    public static boolean present() {
        if (ctx == null) return false;
        DevLog.alive();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.options != null) vsync = minecraft.options.enableVsync().get();
        dev.dx11mod.backend.D3D11Device.onFrameEnd();
        var window = minecraft != null ? minecraft.getWindow() : null;
        boolean iconified = window != null && (window.isIconified() || window.isMinimized() || window.getWidth() <= 0 || window.getHeight() <= 0);
        boolean bench = FlightBench.enabled();
        boolean actualFocused = !iconified && (minecraft == null || minecraft.isWindowActive());
        boolean schedulingFocused = actualFocused || (bench && FlightBench.flying());
        FrameScheduling.onWindowFocus(schedulingFocused, iconified);
        if (iconified) {
            ctx.flush();
            lastPresentNanos = 0L;
            yieldDebtNanos = 0L;
            LockSupport.parkNanos(16_000_000L);
            return true;
        }
        if (window != null) {
            MouseReset.tickRestoreSync(minecraft, window.handle(), actualFocused, false, window.getWidth(), window.getHeight());
        }
        boolean occluded = ctx.present(vsync, actualFocused);
        dev.dx11mod.backend.D3D11Device.onPostPresent();
        if (!actualFocused && !bench) {
            lastPresentNanos = 0L;
            yieldDebtNanos = 0L;
            if (occluded) {
                LockSupport.parkNanos(16_000_000L);
            }
            return true;
        }
        if (!vsync && CHUNKGEN_YIELD_TARGET_NANOS > 0L && minecraft != null) {
            yieldForSingleplayerChunkGen(minecraft);
        }
        return true;
    }

    private static void yieldForSingleplayerChunkGen(Minecraft minecraft) {
        var server = minecraft.getSingleplayerServer();
        if (server == null || minecraft.level == null || minecraft.options == null) {
            lastPresentNanos = 0L;
            yieldDebtNanos = 0L;
            return;
        }
        int rd = minecraft.options.getEffectiveRenderDistance();
        int side = 2 * rd + 1;
        int rdTarget = side * side;
        int loaded = minecraft.level.getChunkSource().getLoadedChunksCount();
        boolean starving = loaded < ((rdTarget * 3) >> 2) || server.getCurrentSmoothedTickTime() > 35.0f;
        long now = System.nanoTime();
        if (starving && lastPresentNanos != 0L) {
            long frameNanos = now - lastPresentNanos;
            yieldDebtNanos += CHUNKGEN_YIELD_TARGET_NANOS - frameNanos;
            if (yieldDebtNanos < -2_000_000L) {
                yieldDebtNanos = 0L;
            } else if (yieldDebtNanos >= 1_100_000L) {
                long sleepReq = Math.min(yieldDebtNanos - 400_000L, 4_000_000L);
                LockSupport.parkNanos(Math.max(100_000L, sleepReq));
                long after = System.nanoTime();
                if (DeepProfile.ENABLED) DeepProfile.recordChunkYield(after - now);
                yieldDebtNanos -= (after - now);
                now = after;
            }
        } else {
            yieldDebtNanos = 0L;
        }
        lastPresentNanos = now;
    }

    public static void setVsync(boolean enabled) {
        vsync = enabled;
    }

    public static boolean isActive() {
        return device != null;
    }

    public static void shutdown() {
        MouseReset.cancelRestoreSync();
        DevLog.deviceClosing();
        if (device != null) {
            device.close();
            device = null;
        }
        if (ctx != null) {
            ctx.close();
            ctx = null;
        }
    }
}
