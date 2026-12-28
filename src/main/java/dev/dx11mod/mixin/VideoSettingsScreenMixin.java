package dev.dx11mod.mixin;

import dev.dx11mod.api.Dx11ModApi;
import dev.dx11mod.api.Dx11ShaderBackend;
import dev.dx11mod.ui.DirectiumVideoScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VideoSettingsScreen.class)
public abstract class VideoSettingsScreenMixin extends OptionsSubScreen {
    protected VideoSettingsScreenMixin(Screen lastScreen, net.minecraft.client.Options options, Component title) {
        super(lastScreen, options, title);
    }

    @Inject(method = "addOptions", at = @At("HEAD"))
    private void dx11mod$addDirectiumShortcut(CallbackInfo ci) {
        if (dev.dx11mod.Compatibility.hasIncompatibleRendererMod()) return;
        list.addHeader(Component.translatable("dx11mod.video.header"));
        Dx11ShaderBackend backend = Dx11ModApi.settingsBackend();
        Screen parentForDirectium = lastScreen instanceof DirectiumVideoScreen ? null : lastScreen;
        Runnable openDirectium = () -> {
            minecraft.getWindow().changeFullscreenVideoMode();
            if (lastScreen instanceof DirectiumVideoScreen) {
                minecraft.setScreen(lastScreen);
            } else {
                minecraft.setScreen(new DirectiumVideoScreen(parentForDirectium));
            }
        };
        if (backend != null) {
            list.addSmall(
                    Button.builder(Component.translatable("dx11mod.menu.settings"), b -> openDirectium.run()).width(150).build(),
                    Button.builder(Component.translatable("dx11mod.menu.shaders"), b -> {
                        Screen screen = backend.createConfigScreen(this);
                        if (screen != null) minecraft.setScreen(screen);
                    }).width(150).build()
            );
        } else {
            list.addSmall(
                    Button.builder(Component.translatable("dx11mod.menu.settings"), b -> openDirectium.run()).width(150).build(),
                    null
            );
        }
    }
}
