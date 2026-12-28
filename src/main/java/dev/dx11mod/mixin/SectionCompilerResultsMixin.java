package dev.dx11mod.mixin;

import dev.dx11mod.SectionSprites;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SectionCompiler.Results.class)
public abstract class SectionCompilerResultsMixin implements SectionSprites {
    @Unique
    private SpriteContents[] dx11mod$sprites;

    @Override
    public SpriteContents[] dx11mod$sprites() {
        return dx11mod$sprites;
    }

    @Override
    public void dx11mod$setSprites(SpriteContents[] sprites) {
        dx11mod$sprites = sprites;
    }
}
