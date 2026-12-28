package dev.dx11mod.mixin;

import dev.dx11mod.backend.D3D11Device;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @org.spongepowered.asm.mixin.Unique
    private long dx11mod$renderStartNs;
    @org.spongepowered.asm.mixin.Unique
    private long dx11mod$levelStartNs;
    @org.spongepowered.asm.mixin.Unique
    private long dx11mod$lastLevelNs;

    @Inject(method = "render(Lnet/minecraft/client/DeltaTracker;Z)V", at = @At("HEAD"), require = 0)
    private void dx11mod$renderStart(CallbackInfo ci) {
        if (dev.dx11mod.DeepProfile.ENABLED) {
            dx11mod$renderStartNs = System.nanoTime();
            dx11mod$lastLevelNs = 0L;
        }
    }

    @Inject(method = "render(Lnet/minecraft/client/DeltaTracker;Z)V", at = @At("RETURN"), require = 0)
    private void dx11mod$renderEnd(CallbackInfo ci) {
        if (dev.dx11mod.DeepProfile.ENABLED && dx11mod$renderStartNs != 0L) {
            long total = System.nanoTime() - dx11mod$renderStartNs;
            dev.dx11mod.DeepProfile.recordGuiRender(Math.max(0L, total - dx11mod$lastLevelNs));
            dx11mod$renderStartNs = 0L;
        }
    }

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V", at = @At("HEAD"), require = 0)
    private void dx11mod$levelBegin(CallbackInfo ci) {
        if (dev.dx11mod.DeepProfile.ENABLED) dx11mod$levelStartNs = System.nanoTime();
    }

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/CommandEncoder;clearDepthTexture(Lcom/mojang/blaze3d/textures/GpuTexture;D)V"), require = 0)
    private void dx11mod$levelRendered(CallbackInfo ci) {
        D3D11Device.onLevelRendered();
    }

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderItemInHand(FZLorg/joml/Matrix4f;)V", shift = At.Shift.AFTER), require = 0)
    private void dx11mod$handRendered(CallbackInfo ci) {
        D3D11Device.onHandRendered();
    }

    @Inject(method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V", at = @At("RETURN"), require = 0)
    private void dx11mod$levelEnd(CallbackInfo ci) {
        D3D11Device.onLevelEnd();
        if (dev.dx11mod.DeepProfile.ENABLED && dx11mod$levelStartNs != 0L) {
            long dur = System.nanoTime() - dx11mod$levelStartNs;
            dx11mod$lastLevelNs = dur;
            dev.dx11mod.DeepProfile.recordRenderLevel(dur);
            dx11mod$levelStartNs = 0L;
        }
    }
}
