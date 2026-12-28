package dev.dx11mod.mixin;

import com.mojang.blaze3d.audio.Library;
import org.lwjgl.openal.ALC11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Library.class)
public abstract class AudioDeviceCheckMixin {
    @Shadow private long currentDevice;
    @Shadow private boolean supportsDisconnections;

    @Unique private static final boolean DX11MOD$ENABLED = !"false".equals(System.getProperty("dx11mod.asyncAudioCheck"));
    @Unique private static final Object DX11MOD$LOCK = new Object();
    @Unique private static long dx11mod$device;
    @Unique private static volatile boolean dx11mod$disconnected;
    @Unique private static Thread dx11mod$poller;

    @Inject(method = "init", at = @At("RETURN"), require = 0)
    private void dx11mod$publishDevice(CallbackInfo ci) {
        if (!DX11MOD$ENABLED) return;
        synchronized (DX11MOD$LOCK) {
            dx11mod$device = supportsDisconnections ? currentDevice : 0L;
            dx11mod$disconnected = false;
            if (dx11mod$poller == null) {
                dx11mod$poller = new Thread(AudioDeviceCheckMixin::dx11mod$poll, "DX11Mod audio device check");
                dx11mod$poller.setDaemon(true);
                dx11mod$poller.start();
            }
        }
    }

    @Inject(method = "cleanup", at = @At("HEAD"), require = 0)
    private void dx11mod$withdrawDevice(CallbackInfo ci) {
        synchronized (DX11MOD$LOCK) {
            dx11mod$device = 0L;
            dx11mod$disconnected = false;
        }
    }

    @Inject(method = "isCurrentDeviceDisconnected", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$lastAnswer(CallbackInfoReturnable<Boolean> cir) {
        if (DX11MOD$ENABLED && dx11mod$poller != null) cir.setReturnValue(dx11mod$disconnected);
    }

    @Unique
    private static void dx11mod$poll() {
        while (true) {
            synchronized (DX11MOD$LOCK) {
                if (dx11mod$device != 0L) dx11mod$disconnected = ALC11.alcGetInteger(dx11mod$device, 787 ) == 0;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                return;
            }
        }
    }
}
