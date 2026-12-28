package dev.dx11mod.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.textures.GpuTextureView;
import dev.dx11mod.backend.D3D11Device;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.client.gui.components.spectator.SpectatorGui;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.border.WorldBorder;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.InputStream;

@Mixin(Gui.class)
public abstract class GuiMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private DebugScreenOverlay debugOverlay;
    @Shadow @Final private SpectatorGui spectatorGui;
    @Shadow public float vignetteBrightness;

    @Unique private static final Identifier DX11MOD$VIGNETTE_TEX = Identifier.withDefaultNamespace("textures/misc/vignette.png");
    @Unique private static final boolean DX11MOD$STRIP_VIGNETTE = !"false".equalsIgnoreCase(System.getProperty("dx11mod.stripVignette"));

    @Unique private int dx11mod$vignetteLoad = -1;
    @Unique private int dx11mod$texW, dx11mod$texH, dx11mod$globalMaxRgb = 255;
    @Unique private int @Nullable [] dx11mod$innerBoxes;

    @Inject(method = "renderVignette", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$skipZeroVignette(GuiGraphics graphics, @Nullable Entity entity, CallbackInfo ci) {
        if (this.minecraft.level == null) return;
        if (entity != null) {
            WorldBorder border = this.minecraft.level.getWorldBorder();
            float dist = (float) border.getDistanceToBorder(entity);
            double lerpWarn = Math.min(Math.abs(border.getLerpTarget() - border.getSize()),
                    border.getLerpSpeed() * (double) border.getWarningTime());
            double warnDist = Math.max((double) border.getWarningBlocks(), lerpWarn);
            if ((double) dist < warnDist) return;
        }

        float b = Mth.clamp(this.vignetteBrightness, 0.0F, 1.0F);
        int bByte = Math.min(255, (int) Math.ceil(b * 255.0F));
        if (bByte <= 0) {
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.recordVignette(b, 100.0f);
            ci.cancel();
            return;
        }

        dx11mod$ensureVignetteBounds();
        int maxNoopTex = Math.min(255, 126 / bByte);
        if (maxNoopTex >= dx11mod$globalMaxRgb) {
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.recordVignette(b, 100.0f);
            ci.cancel();
            return;
        }

        if (this.minecraft.screen == null && !this.debugOverlay.showDebugScreen()
                && (this.minecraft.options.hideGui
                || (this.minecraft.player != null && this.minecraft.player.isSpectator() && !this.spectatorGui.isMenuActive()))) {
            AbstractTexture vigTex = this.minecraft.getTextureManager().getTexture(DX11MOD$VIGNETTE_TEX);
            if (vigTex != null) {
                GpuTextureView vigView = vigTex.getTextureView();
                int color = ARGB.colorFromFloat(1.0F, b, b, b);
                float bExact = (color & 0xFF) / 255.0F;
                float u0 = 0.0F, v0 = 0.0F, u1 = 0.0F, v1 = 0.0F;
                int[] boxes = dx11mod$innerBoxes;
                if (DX11MOD$STRIP_VIGNETTE && boxes != null && dx11mod$texW > 0 && dx11mod$texH > 0) {
                    int bi = maxNoopTex << 2;
                    int tx0 = boxes[bi], ty0 = boxes[bi + 1], tx1 = boxes[bi + 2], ty1 = boxes[bi + 3];
                    if (tx1 - tx0 > 2 && ty1 - ty0 > 2) {
                        u0 = (tx0 + 1.0F) / dx11mod$texW;
                        v0 = (ty0 + 1.0F) / dx11mod$texH;
                        u1 = (tx1 - 1.0F) / dx11mod$texW;
                        v1 = (ty1 - 1.0F) / dx11mod$texH;
                    }
                }
                if (D3D11Device.tryFuseVignette(bExact, vigView, u0, v0, u1, v1)) {
                    if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.recordVignette(b, 100.0f);
                    ci.cancel();
                    return;
                }
            }
        }

        if (!DX11MOD$STRIP_VIGNETTE) {
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.recordVignette(b, 0.0f);
            return;
        }

        int[] boxes = dx11mod$innerBoxes;
        if (boxes == null || dx11mod$texW <= 0 || dx11mod$texH <= 0) {
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.recordVignette(b, 0.0f);
            return;
        }

        int guiW = graphics.guiWidth();
        int guiH = graphics.guiHeight();
        if (guiW <= 0 || guiH <= 0) {
            ci.cancel();
            return;
        }

        int bi = maxNoopTex << 2;
        int tx0 = boxes[bi], ty0 = boxes[bi + 1], tx1 = boxes[bi + 2], ty1 = boxes[bi + 3];
        if (tx1 <= tx0 || ty1 <= ty0) {
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.recordVignette(b, 0.0f);
            return;
        }

        int padX = Math.max(2, (int) Math.ceil((double) guiW / dx11mod$texW) + 1);
        int padY = Math.max(2, (int) Math.ceil((double) guiH / dx11mod$texH) + 1);
        int rx0 = (int) Math.ceil((double) tx0 * guiW / dx11mod$texW) + padX;
        int ry0 = (int) Math.ceil((double) ty0 * guiH / dx11mod$texH) + padY;
        int rx1 = (int) Math.floor((double) tx1 * guiW / dx11mod$texW) - padX;
        int ry1 = (int) Math.floor((double) ty1 * guiH / dx11mod$texH) - padY;
        if (rx1 <= rx0 || ry1 <= ry0) {
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.recordVignette(b, 0.0f);
            return;
        }

        int color = ARGB.colorFromFloat(1.0F, b, b, b);
        int midH = ry1 - ry0;
        graphics.blit(RenderPipelines.VIGNETTE, DX11MOD$VIGNETTE_TEX, 0, 0, 0.0F, 0.0F, guiW, ry0, guiW, guiH, color);
        graphics.blit(RenderPipelines.VIGNETTE, DX11MOD$VIGNETTE_TEX, 0, ry1, 0.0F, (float) ry1, guiW, guiH - ry1, guiW, guiH, color);
        graphics.blit(RenderPipelines.VIGNETTE, DX11MOD$VIGNETTE_TEX, 0, ry0, 0.0F, (float) ry0, rx0, midH, guiW, guiH, color);
        graphics.blit(RenderPipelines.VIGNETTE, DX11MOD$VIGNETTE_TEX, rx1, ry0, (float) rx1, (float) ry0, guiW - rx1, midH, guiW, guiH, color);

        if (dev.dx11mod.DeepProfile.ENABLED) {
            float skipPct = 100.0f * (rx1 - rx0) * (ry1 - ry0) / ((float) guiW * guiH);
            dev.dx11mod.DeepProfile.recordVignette(b, skipPct);
        }
        ci.cancel();
    }

    @Unique
    private void dx11mod$ensureVignetteBounds() {
        ResourceManager rm = this.minecraft.getResourceManager();
        if (dx11mod$vignetteLoad == dev.dx11mod.SpriteActivity.atlasLoads) return;
        dx11mod$vignetteLoad = dev.dx11mod.SpriteActivity.atlasLoads;
        dx11mod$innerBoxes = null;
        dx11mod$globalMaxRgb = 255;
        dx11mod$texW = dx11mod$texH = 0;

        try (InputStream in = rm.open(DX11MOD$VIGNETTE_TEX); NativeImage img = NativeImage.read(in)) {
            int w = img.getWidth();
            int h = img.getHeight();
            if (w <= 0 || h <= 0) return;
            dx11mod$texW = w;
            dx11mod$texH = h;

            int[] rgb = new int[w * h];
            int maxAll = 0;
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int px = img.getPixel(x, y);
                    int r = (px >>> 16) & 0xFF;
                    int g = (px >>> 8) & 0xFF;
                    int bl = px & 0xFF;
                    int m = Math.max(r, Math.max(g, bl));
                    rgb[row + x] = m;
                    if (m > maxAll) maxAll = m;
                }
            }
            dx11mod$globalMaxRgb = maxAll;

            int cx = w / 2, cy = h / 2;
            int maxR = Math.min(cx, cy);
            int[] boxes = new int[256 * 4];
            int curR = 0;
            for (int thr = 0; thr < 256; thr++) {
                while (curR < maxR) {
                    int nx0 = cx - (curR + 1), ny0 = cy - (curR + 1);
                    int nx1 = cx + (curR + 1), ny1 = cy + (curR + 1);
                    boolean ok = true;
                    for (int x = nx0; x < nx1 && ok; x++) {
                        if (rgb[ny0 * w + x] > thr || rgb[(ny1 - 1) * w + x] > thr) ok = false;
                    }
                    for (int y = ny0; y < ny1 && ok; y++) {
                        if (rgb[y * w + nx0] > thr || rgb[y * w + (nx1 - 1)] > thr) ok = false;
                    }
                    if (!ok) break;
                    curR++;
                }
                int bi = thr << 2;
                if (curR > 0) {
                    boxes[bi] = cx - curR;
                    boxes[bi + 1] = cy - curR;
                    boxes[bi + 2] = cx + curR;
                    boxes[bi + 3] = cy + curR;
                }
            }
            dx11mod$innerBoxes = boxes;
        } catch (Throwable ignored) {
            dx11mod$innerBoxes = null;
            dx11mod$globalMaxRgb = 255;
        }
    }
}
