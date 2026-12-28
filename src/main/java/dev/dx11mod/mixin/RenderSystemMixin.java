package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.SamplerCache;
import dev.dx11mod.DX11Renderer;
import dev.dx11mod.FrameStats;
import dev.dx11mod.backend.D3D11Device;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {
    @Shadow private static GpuDevice DEVICE;
    @Shadow private static String apiDescription;
    @Shadow private static DynamicUniforms dynamicUniforms;
    @Shadow private static SamplerCache samplerCache;

    @Inject(method = "initRenderer", at = @At("HEAD"), cancellable = true)
    private static void dx11mod$initRenderer(long window, int debugVerbosity, boolean sync, ShaderSource shaderSource, boolean renderDebugLabels, CallbackInfo ci) {
        D3D11Device device = DX11Renderer.createDevice(window, shaderSource);
        if (device == null) return;
        DEVICE = device;
        apiDescription = device.getImplementationInformation();
        dynamicUniforms = new DynamicUniforms();
        samplerCache.initialize();
        ci.cancel();
    }

    @WrapOperation(method = "pollEvents", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwPollEvents()V"), require = 0)
    private static void dx11mod$timePollEvents(Operation<Void> original) {
        if (!FrameStats.isEnabled()) {
            original.call();
            return;
        }
        long start = System.nanoTime();
        original.call();
        FrameStats.pollEvents(System.nanoTime() - start);
    }

    @WrapOperation(method = "flipFrame", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
    private static void dx11mod$present(long handle, Operation<Void> original) {
        dev.dx11mod.SessionSummary.frame();
        FrameStats.frame();
        dev.dx11mod.ui.DirectiumVideoScreen.tickUiCapture();
        if (!DX11Renderer.present()) {
            original.call(handle);
        }
    }

    @WrapOperation(method = "flipFrame", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;pollEvents()V", ordinal = 1), require = 0)
    private static void dx11mod$skipSecondPollEvents(Operation<Void> original) {
        Minecraft mc = Minecraft.getInstance();
        if (!DX11Renderer.isActive() || mc == null || (!mc.isWindowActive() && !dev.dx11mod.FlightBench.enabled())) {
            original.call();
        }
    }
}
