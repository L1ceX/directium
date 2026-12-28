package dev.dx11mod;

import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.windows.User32;

import java.nio.IntBuffer;

public interface MouseReset {
    long DEFAULT_SUPPRESS_NANOS = 100_000_000L;
    long RESTORE_SUPPRESS_NANOS = 250_000_000L;

    void dx11mod$resetDelta();

    void dx11mod$resetDelta(long suppressNanos);

    final class DeferredSync {
        static int pendingFrames;

        private DeferredSync() {}
    }

    static void releaseCursorCleanly(long handle) {
        if (handle != 0L && GLFW.glfwGetInputMode(handle, GLFW.GLFW_CURSOR) != GLFW.GLFW_CURSOR_NORMAL) {
            GLFW.glfwSetInputMode(handle, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_NORMAL);
        }
        User32.nClipCursor(0L);
        long arrow = User32.nLoadCursor(0L, User32.IDC_ARROW);
        if (arrow != 0L) {
            User32.SetCursor(arrow);
        }
    }

    static void setCursorMode(long handle, int mode) {
        if (mode == GLFW.GLFW_CURSOR_NORMAL) {
            releaseCursorCleanly(handle);
            return;
        }
        if (GLFW.glfwGetInputMode(handle, GLFW.GLFW_CURSOR) == mode) {
            return;
        }
        if (mode == GLFW.GLFW_CURSOR_DISABLED) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer w = stack.mallocInt(1);
                IntBuffer h = stack.mallocInt(1);
                GLFW.glfwGetWindowSize(handle, w, h);
                if (w.get(0) > 0 && h.get(0) > 0) {
                    GLFW.glfwSetCursorPos(handle, w.get(0) * 0.5, h.get(0) * 0.5);
                }
            }
            GLFW.glfwSetInputMode(handle, GLFW.GLFW_CURSOR, mode);
            return;
        }
        GLFW.glfwSetInputMode(handle, GLFW.GLFW_CURSOR, mode);
    }

    static void scheduleRestoreSync(int frames) {
        DeferredSync.pendingFrames = Math.max(DeferredSync.pendingFrames, frames);
    }

    static void cancelRestoreSync() {
        DeferredSync.pendingFrames = 0;
    }

    static void tickRestoreSync(Minecraft mc, long handle, boolean focused, boolean iconified, int width, int height) {
        int pending = DeferredSync.pendingFrames;
        if (pending <= 0) return;
        if (!focused || iconified || width <= 0 || height <= 0 || handle == 0L || mc == null || mc.mouseHandler == null) {
            return;
        }
        if (pending > 1) {
            DeferredSync.pendingFrames = pending - 1;
            return;
        }
        DeferredSync.pendingFrames = 0;
        if (mc.screen == null && mc.mouseHandler.isMouseGrabbed()) {
            setCursorMode(handle, GLFW.GLFW_CURSOR_DISABLED);
            if (mc.mouseHandler instanceof MouseReset reset) {
                reset.dx11mod$resetDelta(150_000_000L);
            } else {
                mc.mouseHandler.setIgnoreFirstMove();
            }
        } else {
            releaseCursorCleanly(handle);
        }
    }
}
