package dev.dx11mod;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.jspecify.annotations.Nullable;

public final class SpriteAlpha {
    private SpriteAlpha() {}

    public interface Tracked {
        boolean dx11mod$isOpaque();
        NativeImage @Nullable [] dx11mod$mipLevels();
        @Nullable NativeImage dx11mod$originalImage();
    }

    public static boolean isOpaque(@Nullable TextureAtlasSprite sprite) {
        return sprite != null && sprite.contents() instanceof Tracked tracked && tracked.dx11mod$isOpaque();
    }

    public static NativeImage @Nullable [] mipLevels(@Nullable TextureAtlasSprite sprite) {
        return sprite != null && sprite.contents() instanceof Tracked tracked ? tracked.dx11mod$mipLevels() : null;
    }

    public static @Nullable NativeImage originalImage(@Nullable TextureAtlasSprite sprite) {
        return sprite != null && sprite.contents() instanceof Tracked tracked ? tracked.dx11mod$originalImage() : null;
    }

    public static boolean scanOpaque(@Nullable NativeImage image) {
        if (image == null) return false;
        NativeImage.Format fmt = image.format();
        if (!fmt.hasAlpha()) return true;
        if (fmt != NativeImage.Format.RGBA) return false;
        int w = image.getWidth();
        int h = image.getHeight();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((image.getPixel(x, y) >>> 24) != 255) return false;
            }
        }
        return true;
    }
}
