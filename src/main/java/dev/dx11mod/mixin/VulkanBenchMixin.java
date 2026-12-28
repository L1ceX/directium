package dev.dx11mod.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderSystem.class)
public abstract class VulkanBenchMixin {
    @Inject(method = "flipFrame", at = @At("HEAD"), require = 0)
    private static void dx11mod$vulkanFrame(CallbackInfo ci) {
        dev.dx11mod.SessionSummary.frame();
        dev.dx11mod.FrameStats.frame();
    }
}
