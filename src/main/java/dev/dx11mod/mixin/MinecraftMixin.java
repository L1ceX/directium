package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.dx11mod.Compatibility;
import dev.dx11mod.FrameScheduling;
import dev.dx11mod.api.Dx11ModApi;
import dev.dx11mod.ui.DirectiumVideoScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @WrapOperation(method = "runTick", at = @At(value = "INVOKE", target = "Ljava/lang/Thread;yield()V"), require = 0)
    private void dx11mod$yield(Operation<Void> original) {
        if (!FrameScheduling.NO_YIELD || !FrameScheduling.isWindowFocused()) original.call();
    }

    @org.spongepowered.asm.mixin.Unique
    private long dx11mod$tickStartNs;

    @Inject(method = "tick", at = @At("HEAD"), require = 0)
    private void dx11mod$tickStart(CallbackInfo ci) {
        dev.dx11mod.MeshRateControl.onClientTick();
        if (dev.dx11mod.DeepProfile.ENABLED) dx11mod$tickStartNs = System.nanoTime();
    }

    @Inject(method = "tick", at = @At("RETURN"), require = 0)
    private void dx11mod$tickEnd(CallbackInfo ci) {
        if (dev.dx11mod.DeepProfile.ENABLED && dx11mod$tickStartNs != 0L) {
            dev.dx11mod.DeepProfile.recordRunTick(System.nanoTime() - dx11mod$tickStartNs);
            dx11mod$tickStartNs = 0L;
        }
    }

    @Inject(method = "handleKeybinds", at = @At("TAIL"), require = 0)
    private void dx11mod$handleKeybinds(CallbackInfo ci) {
        Dx11ModApi.handleKeybinds((Minecraft) (Object) this);
    }

    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true, require = 0)
    private Screen dx11mod$replaceVideoSettings(Screen target) {
        if (target instanceof VideoSettingsScreen vss && !Compatibility.hasIncompatibleRendererMod()) {
            if (DirectiumVideoScreen.allowVanillaOnce) {
                DirectiumVideoScreen.allowVanillaOnce = false;
                return target;
            }
            Minecraft mc = (Minecraft) (Object) this;
            if (!mc.hasShiftDown()) {
                Screen parent = vss.lastScreen != null ? vss.lastScreen : mc.screen;
                return new DirectiumVideoScreen(parent);
            }
        }
        return target;
    }
}
