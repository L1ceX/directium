package dev.dx11mod.mixin;

import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ViewArea.class)
public interface ViewAreaAccessor {
    @Accessor("sections")
    SectionRenderDispatcher.RenderSection[] dx11mod$sections();

    @Accessor("sectionGridSizeX")
    int dx11mod$gridX();

    @Accessor("sectionGridSizeY")
    int dx11mod$gridY();

    @Accessor("sectionGridSizeZ")
    int dx11mod$gridZ();
}
