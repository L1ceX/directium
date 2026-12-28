package dev.dx11mod;

import net.minecraft.client.renderer.texture.SpriteContents;
import org.jspecify.annotations.Nullable;

public interface SectionSprites {
    SpriteContents @Nullable [] dx11mod$sprites();

    void dx11mod$setSprites(SpriteContents[] sprites);
}
