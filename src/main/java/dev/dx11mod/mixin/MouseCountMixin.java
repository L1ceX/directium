package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.Window;
import dev.dx11mod.DX11Renderer;
import dev.dx11mod.FrameStats;
import dev.dx11mod.MouseReset;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public abstract class MouseCountMixin implements MouseReset {
    @Shadow @Final private Minecraft minecraft;
    @Shadow private double xpos;
    @Shadow private double ypos;
    @Shadow private double accumulatedDX;
    @Shadow private double accumulatedDY;
    @Shadow private boolean ignoreFirstMove;
    @Shadow private boolean mouseGrabbed;

    @Unique private volatile long dx11mod$ignoreUntilNanos;

    @Override
    public void dx11mod$resetDelta() {
        dx11mod$resetDelta(MouseReset.DEFAULT_SUPPRESS_NANOS);
    }

    @Override
    public void dx11mod$resetDelta(long suppressNanos) {
        accumulatedDX = 0.0;
        accumulatedDY = 0.0;
        ignoreFirstMove = true;
        long deadline = System.nanoTime() + Math.max(suppressNanos, 0L);
        if (deadline > dx11mod$ignoreUntilNanos) {
            dx11mod$ignoreUntilNanos = deadline;
        }
    }

    @Inject(method = "onMove", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$countMove(long window, double x, double y, CallbackInfo ci) {
        if (FrameStats.isEnabled()) FrameStats.mouseMoves++;
        long ignoreUntil = dx11mod$ignoreUntilNanos;
        if (ignoreUntil != 0L && mouseGrabbed) {
            if (System.nanoTime() < ignoreUntil) {
                xpos = x;
                ypos = y;
                accumulatedDX = 0.0;
                accumulatedDY = 0.0;
                ignoreFirstMove = true;
                ci.cancel();
            } else {
                dx11mod$ignoreUntilNanos = 0L;
            }
        }
    }

    @WrapOperation(method = "releaseMouse", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/InputConstants;grabOrReleaseMouse(Lcom/mojang/blaze3d/platform/Window;IDD)V"), require = 0)
    private void dx11mod$releaseWithoutWarpWhenUnfocused(Window window, int mode, double x, double y, Operation<Void> original) {
        if (DX11Renderer.isActive() && (!minecraft.isWindowActive() || window.isIconified() || window.isMinimized())) {
            MouseReset.setCursorMode(window.handle(), mode);
            dx11mod$resetDelta();
            return;
        }
        original.call(window, mode, x, y);
    }
}
