package dev.dx11mod.mixin;

import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SectionOcclusionGraph.Node.class)
public interface SectionOcclusionNodeAccessor {
    @Accessor("sourceDirections")
    byte dx11mod$sourceDirections();
}
