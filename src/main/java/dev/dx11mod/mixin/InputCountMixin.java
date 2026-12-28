package dev.dx11mod.mixin;

import dev.dx11mod.FrameStats;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
public abstract class InputCountMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), require = 0)
    private void dx11mod$countKey(long window, int action, KeyEvent event, CallbackInfo ci) {
        if (FrameStats.isEnabled()) FrameStats.keyEvents++;
    }

    @Inject(method = "charTyped", at = @At("HEAD"), require = 0)
    private void dx11mod$countChar(long window, CharacterEvent event, CallbackInfo ci) {
        if (FrameStats.isEnabled()) FrameStats.charEvents++;
    }
}
