package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.DX11Renderer;
import dev.dx11mod.FrameScheduling;
import dev.dx11mod.MouseReset;
import dev.dx11mod.backend.D3D11Device;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.system.MemoryStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.IntBuffer;
import java.util.Optional;

@Mixin(Window.class)
public abstract class WindowMixin {
    @Unique
    private static final boolean DX11MOD$BORDERLESS = "true".equalsIgnoreCase(System.getProperty("dx11mod.borderlessFullscreen"));

    @Shadow @Final private long handle;
    @Shadow private boolean iconified;
    @Shadow private Optional<VideoMode> preferredFullscreenVideoMode;

    @Unique private boolean dx11mod$borderlessActive;
    @Unique private long dx11mod$borderlessMonitor;

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwWindowHint(II)V"))
    private void dx11mod$windowHint(int hint, int value, Operation<Void> original) {
        if (hint == GLFW.GLFW_CLIENT_API && DX11Mod.CONFIG.enabled) {
            value = GLFW.GLFW_NO_API;
        }
        original.call(hint, value);
    }

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J"), require = 0)
    private long dx11mod$createBorderlessFullscreen(int width, int height, CharSequence title, long monitor, long share, Operation<Long> original) {
        if (monitor != 0L && DX11Mod.CONFIG.enabled && DX11MOD$BORDERLESS) {
            GLFWVidMode mode = GLFW.glfwGetVideoMode(monitor);
            VideoMode pref = preferredFullscreenVideoMode != null ? preferredFullscreenVideoMode.orElse(null) : null;
            boolean matchesDesktop = mode != null && (pref == null
                    || (pref.getWidth() == mode.width() && pref.getHeight() == mode.height()));
            if (matchesDesktop) {
                GLFW.glfwWindowHint(GLFW.GLFW_DECORATED, GLFW.GLFW_FALSE);
                GLFW.glfwWindowHint(GLFW.GLFW_RESIZABLE, GLFW.GLFW_FALSE);
                GLFW.glfwWindowHint(GLFW.GLFW_AUTO_ICONIFY, GLFW.GLFW_FALSE);
                long h = original.call(mode.width(), mode.height(), title, 0L, share);
                GLFW.glfwWindowHint(GLFW.GLFW_DECORATED, GLFW.GLFW_TRUE);
                GLFW.glfwWindowHint(GLFW.GLFW_RESIZABLE, GLFW.GLFW_TRUE);
                if (h != 0L) {
                    int mx, my;
                    try (MemoryStack stack = MemoryStack.stackPush()) {
                        IntBuffer px = stack.mallocInt(1), py = stack.mallocInt(1);
                        GLFW.glfwGetMonitorPos(monitor, px, py);
                        mx = px.get(0);
                        my = py.get(0);
                    }
                    GLFW.glfwSetWindowPos(h, mx, my);
                    GLFW.glfwFocusWindow(h);
                    dx11mod$borderlessActive = true;
                    dx11mod$borderlessMonitor = monitor;
                    DX11Mod.detail("Borderless fullscreen active ({}x{} at {},{})", mode.width(), mode.height(), mx, my);
                    return h;
                }
            }
        }
        return original.call(width, height, title, monitor, share);
    }

    @WrapOperation(method = "setMode", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwGetWindowMonitor(J)J"), require = 0)
    private long dx11mod$reportBorderlessAsFullscreen(long window, Operation<Long> original) {
        if (dx11mod$borderlessActive) {
            return dx11mod$borderlessMonitor != 0L ? dx11mod$borderlessMonitor : 1L;
        }
        return original.call(window);
    }

    @WrapOperation(method = "setMode", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwSetWindowMonitor(JJIIIII)V"), require = 0)
    private void dx11mod$setModeBorderless(long window, long monitor, int xpos, int ypos, int width, int height, int refreshRate, Operation<Void> original) {
        if (monitor != 0L && DX11Mod.CONFIG.enabled && DX11MOD$BORDERLESS) {
            GLFWVidMode mode = GLFW.glfwGetVideoMode(monitor);
            if (mode != null && width == mode.width() && height == mode.height()) {
                int mx, my;
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer px = stack.mallocInt(1), py = stack.mallocInt(1);
                    GLFW.glfwGetMonitorPos(monitor, px, py);
                    mx = px.get(0);
                    my = py.get(0);
                }
                if (dx11mod$borderlessActive && dx11mod$borderlessMonitor == monitor && GLFW.glfwGetWindowMonitor(window) == 0L) {
                    GLFW.glfwSetWindowPos(window, mx, my);
                    GLFW.glfwSetWindowSize(window, width, height);
                    return;
                }
                if (GLFW.glfwGetWindowMonitor(window) != 0L) {
                    original.call(window, 0L, mx, my, width, height, GLFW.GLFW_DONT_CARE);
                }
                GLFW.glfwSetWindowAttrib(window, GLFW.GLFW_DECORATED, GLFW.GLFW_FALSE);
                GLFW.glfwSetWindowAttrib(window, GLFW.GLFW_RESIZABLE, GLFW.GLFW_FALSE);
                GLFW.glfwSetWindowAttrib(window, GLFW.GLFW_AUTO_ICONIFY, GLFW.GLFW_FALSE);
                GLFW.glfwSetWindowPos(window, mx, my);
                GLFW.glfwSetWindowSize(window, width, height);
                GLFW.glfwFocusWindow(window);
                dx11mod$borderlessActive = true;
                dx11mod$borderlessMonitor = monitor;
                DX11Mod.detail("Borderless fullscreen active ({}x{} at {},{})", width, height, mx, my);
                return;
            }
        }
        if (dx11mod$borderlessActive) {
            GLFW.glfwSetWindowAttrib(window, GLFW.GLFW_DECORATED, GLFW.GLFW_TRUE);
            GLFW.glfwSetWindowAttrib(window, GLFW.GLFW_RESIZABLE, GLFW.GLFW_TRUE);
            dx11mod$borderlessActive = false;
            dx11mod$borderlessMonitor = 0L;
        }
        original.call(window, monitor, xpos, ypos, width, height, refreshRate);
    }

    @WrapOperation(method = "updateVsync", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapInterval(I)V"))
    private void dx11mod$swapInterval(int interval, Operation<Void> original) {
        if (!DX11Mod.CONFIG.enabled) original.call(interval);
    }

    @Inject(method = "updateVsync", at = @At("TAIL"))
    private void dx11mod$vsync(boolean enabled, CallbackInfo ci) {
        DX11Renderer.setVsync(enabled);
    }

    @Inject(method = "onFocus", at = @At("TAIL"), require = 0)
    private void dx11mod$onFocus(long window, boolean focused, CallbackInfo ci) {
        if (window != handle || !DX11Renderer.isActive()) return;
        FrameScheduling.onWindowFocus(focused, iconified);
        if (focused) {
            D3D11Device.invalidateHiZ();
        }
        dx11mod$syncCursor(window, focused);
    }

    @Inject(method = "onIconify", at = @At("TAIL"), require = 0)
    private void dx11mod$onIconify(long window, boolean iconified, CallbackInfo ci) {
        if (window != handle || !DX11Renderer.isActive()) return;
        Minecraft mc = Minecraft.getInstance();
        boolean focused = !iconified && (mc == null || mc.isWindowActive());
        FrameScheduling.onWindowFocus(focused, iconified);
        if (!iconified) {
            D3D11Device.invalidateHiZ();
        }
        dx11mod$syncCursor(window, !iconified);
    }

    @Unique
    private void dx11mod$syncCursor(long window, boolean restoreIfActive) {
        if (window != handle || !DX11Renderer.isActive()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.mouseHandler == null) return;
        if (mc.mouseHandler instanceof MouseReset reset) reset.dx11mod$resetDelta(MouseReset.RESTORE_SUPPRESS_NANOS);
        else mc.mouseHandler.setIgnoreFirstMove();

        if (restoreIfActive && mc.isWindowActive() && !iconified) {
            if (mc.screen != null || !mc.mouseHandler.isMouseGrabbed()) {
                MouseReset.releaseCursorCleanly(handle);
            }
            MouseReset.scheduleRestoreSync(2);
        } else {
            MouseReset.cancelRestoreSync();
            MouseReset.releaseCursorCleanly(handle);
        }
        if (mc.mouseHandler instanceof MouseReset reset) reset.dx11mod$resetDelta(MouseReset.RESTORE_SUPPRESS_NANOS);
        else mc.mouseHandler.setIgnoreFirstMove();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void dx11mod$close(CallbackInfo ci) {
        dev.dx11mod.SessionSummary.exit();
        DX11Renderer.shutdown();
    }
}
