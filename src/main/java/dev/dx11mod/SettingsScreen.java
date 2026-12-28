package dev.dx11mod;

import dev.dx11mod.ui.DirectiumVideoScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public final class SettingsScreen extends Screen {
    private final @Nullable Screen lastScreen;

    public SettingsScreen(@Nullable Screen lastScreen) {
        super(Component.translatable("dx11mod.title"));
        this.lastScreen = lastScreen;
    }

    @Override
    protected void init() {
        if (minecraft != null) {
            if (lastScreen instanceof DirectiumVideoScreen) {
                minecraft.setScreen(lastScreen);
            } else {
                minecraft.setScreen(new DirectiumVideoScreen(lastScreen, 2));
            }
        }
    }
}
