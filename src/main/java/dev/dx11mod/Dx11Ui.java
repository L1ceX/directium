package dev.dx11mod;

import dev.dx11mod.api.Dx11ModApi;
import dev.dx11mod.api.Dx11ShaderBackend;
import dev.dx11mod.backend.D3D11Device;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

public final class Dx11Ui {
    public static final int HEADER_HEIGHT = 48;
    public static final int FOOTER_HEIGHT = 36;

    public static final int BAR_BG = 0xCC000000;
    public static final int CARD_BG = 0xCC000000;
    public static final int BORDER = 0x44FFFFFF;
    public static final int ACCENT = 0xFF94E4D3;

    public static final int TEXT_PRIMARY = 0xFFFFFFFF;
    public static final int TEXT_MUTED = 0xFFAAAAAA;
    public static final int STATUS_READY = 0xFF55FF55;
    public static final int STATUS_WAIT = 0xFFFFFF55;
    public static final int STATUS_ERR = 0xFFFF5555;

    private Dx11Ui() {}

    public static void addTabs(int width, Screen parent, boolean shadersTab, Runnable onBeforeSwitch,
                               Consumer<Button> registrar) {
        Minecraft mc = Minecraft.getInstance();
        Dx11ShaderBackend backend = Dx11ModApi.settingsBackend();
        int tabW = 128;
        int gap = 8;
        if (backend == null) {
            Button rendererBtn = Button.builder(Component.translatable("dx11mod.tab.renderer"), b -> {})
                    .bounds((width - tabW) / 2, 6, tabW, 20).build();
            rendererBtn.active = false;
            registrar.accept(rendererBtn);
            return;
        }
        int startX = (width - (tabW * 2 + gap)) / 2;
        int y = 6;

        Button rendererBtn = Button.builder(Component.translatable("dx11mod.tab.renderer"), b -> {
            if (!shadersTab) return;
            onBeforeSwitch.run();
            mc.setScreen(new SettingsScreen(parent));
        }).bounds(startX, y, tabW, 20).build();
        rendererBtn.active = shadersTab;

        Button shadersBtn = Button.builder(Component.translatable("dx11mod.tab.shaders"), b -> {
            if (shadersTab) return;
            onBeforeSwitch.run();
            Screen screen = backend.createConfigScreen(parent);
            if (screen != null) mc.setScreen(screen);
        }).bounds(startX + tabW + gap, y, tabW, 20).build();
        shadersBtn.active = !shadersTab;

        registrar.accept(rendererBtn);
        registrar.accept(shadersBtn);
    }

    public static void drawChrome(GuiGraphics graphics, int width, int height, int contentTop, int contentBottom,
                                  int panelMaxW, boolean drawTabs, boolean shadersTab) {
        graphics.fill(0, 0, width, contentTop - 4, BAR_BG);
        graphics.fill(0, contentTop - 4, width, contentTop - 3, BORDER);
        graphics.fill(0, contentBottom + 4, width, height, BAR_BG);
        graphics.fill(0, contentBottom + 3, width, contentBottom + 4, BORDER);

        if (drawTabs) {
            int tabW = 128;
            int gap = 8;
            boolean hasAddon = Dx11ModApi.hasBackend();
            int startX = hasAddon ? (width - (tabW * 2 + gap)) / 2 : (width - tabW) / 2;
            int activeX = (hasAddon && shadersTab) ? startX + tabW + gap : startX;
            graphics.fill(activeX + 4, 27, activeX + tabW - 4, 29, ACCENT);
        }

        int cardW = Math.min(panelMaxW, width - 24);
        int x0 = (width - cardW) / 2;
        int x1 = x0 + cardW;
        int y0 = contentTop;
        int y1 = contentBottom;
        graphics.fill(x0, y0, x1, y1, CARD_BG);
        graphics.fill(x0, y0, x1, y0 + 1, BORDER);
        graphics.fill(x0, y1 - 1, x1, y1, BORDER);
        graphics.fill(x0, y0, x0 + 1, y1, BORDER);
        graphics.fill(x1 - 1, y0, x1, y1, BORDER);
    }

    public static void drawSubtitleStatus(GuiGraphics graphics, Font font, int width, int y, @org.jspecify.annotations.Nullable String leftInfo) {
        if (!Dx11ModApi.hasBackend()) {
            String text = (leftInfo != null && !leftInfo.isEmpty()) ? leftInfo : I18n.get("dx11mod.title");
            graphics.drawCenteredString(font, text, width / 2, y, TEXT_MUTED);
            return;
        }
        String key = D3D11Device.shaderPackStatus();
        String statusText = I18n.get("dx11mod.status.label", I18n.get(key));
        int statusColor = switch (key) {
            case "dx11mod.status.ready" -> STATUS_READY;
            case "dx11mod.status.compiling", "dx11mod.status.waiting" -> STATUS_WAIT;
            case "dx11mod.status.error" -> STATUS_ERR;
            default -> TEXT_MUTED;
        };
        if (leftInfo != null && !leftInfo.isEmpty()) {
            String full = leftInfo + "  •  ";
            int totalW = font.width(full) + font.width(statusText);
            int x = (width - totalW) / 2;
            graphics.drawString(font, full, x, y, TEXT_MUTED);
            graphics.drawString(font, statusText, x + font.width(full), y, statusColor);
        } else {
            graphics.drawCenteredString(font, statusText, width / 2, y, statusColor);
        }
    }

    public static void drawBadge(GuiGraphics graphics, Font font, String label, int rightX, int y, int bgColor, int textColor) {
        int pad = 4;
        int w = font.width(label) + pad * 2;
        int x0 = rightX - w;
        graphics.fill(x0, y - 1, rightX, y + font.lineHeight + 1, bgColor);
        graphics.drawString(font, label, x0 + pad, y, textColor, false);
    }
}
