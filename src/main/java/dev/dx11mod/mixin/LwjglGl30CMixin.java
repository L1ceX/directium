package dev.dx11mod.mixin;

import dev.dx11mod.DX11Renderer;
import dev.dx11mod.backend.D3D11GlShim;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.JNI;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;

@Mixin(value = GL30C.class, remap = false)
public abstract class LwjglGl30CMixin {
    @Overwrite
    public static void glGenerateMipmap(int target) {
        if (DX11Renderer.isActive()) {
            D3D11GlShim.generateMipmap(target);
            return;
        }
        JNI.callV(target, GL.getCapabilities().glGenerateMipmap);
    }

    @Inject(method = "glMapBufferRange(IJJI)Ljava/nio/ByteBuffer;", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$mapRange4(int target, long offset, long length, int access, CallbackInfoReturnable<ByteBuffer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.mapBufferRange(target, offset, length, access));
    }

    @Inject(method = "glMapBufferRange(IJJILjava/nio/ByteBuffer;)Ljava/nio/ByteBuffer;", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$mapRange5(int target, long offset, long length, int access, @Nullable ByteBuffer oldBuffer, CallbackInfoReturnable<ByteBuffer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.mapBufferRange(target, offset, length, access));
    }
}
