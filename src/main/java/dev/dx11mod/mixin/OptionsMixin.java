package dev.dx11mod.mixin;

import dev.dx11mod.api.Dx11ModApi;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;

@Mixin(Options.class)
public abstract class OptionsMixin {
    @Shadow @Final @Mutable public KeyMapping[] keyMappings;

    @Inject(method = "<init>",
            at = @At(value = "FIELD", target = "Lnet/minecraft/client/Options;keyMappings:[Lnet/minecraft/client/KeyMapping;",
                    opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER))
    private void dx11mod$registerKeybinds(CallbackInfo ci) {
        KeyMapping[] extra = Dx11ModApi.allAddonKeyMappings();
        if (extra.length == 0) return;
        KeyMapping[] combined = Arrays.copyOf(keyMappings, keyMappings.length + extra.length);
        System.arraycopy(extra, 0, combined, keyMappings.length, extra.length);
        keyMappings = combined;
    }
}
