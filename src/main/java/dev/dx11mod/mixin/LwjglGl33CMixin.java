package dev.dx11mod.mixin;

import dev.dx11mod.DX11Renderer;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.JNI;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

@Mixin(value = GL33C.class, remap = false)
public abstract class LwjglGl33CMixin {
    @Overwrite
    public static void glBindSampler(int unit, int sampler) {
        if (DX11Renderer.isActive()) return;
        JNI.callV(unit, sampler, GL.getCapabilities().glBindSampler);
    }
}
