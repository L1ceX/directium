package dev.dx11mod.mixin;

import dev.dx11mod.DX11Renderer;
import dev.dx11mod.backend.D3D11GlShim;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.system.JNI;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

@Mixin(value = GL15C.class, remap = false)
public abstract class LwjglGl15CMixin {
    @Overwrite
    public static void glBindBuffer(int target, int buffer) {
        if (DX11Renderer.isActive()) {
            D3D11GlShim.bindBuffer(target, buffer);
            return;
        }
        JNI.callV(target, buffer, GL.getCapabilities().glBindBuffer);
    }

    @Overwrite
    public static boolean glUnmapBuffer(int target) {
        if (DX11Renderer.isActive()) return D3D11GlShim.unmapBuffer(target);
        return JNI.callZ(target, GL.getCapabilities().glUnmapBuffer);
    }

    @Inject(method = "glGenBuffers()I", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$genBuffer(CallbackInfoReturnable<Integer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.genBuffer());
    }

    @Inject(method = "glGenBuffers(Ljava/nio/IntBuffer;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$genBuffers(IntBuffer buffers, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.genBuffers(buffers);
        ci.cancel();
    }

    @Inject(method = "glDeleteBuffers(I)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$deleteBuffer(int buffer, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.deleteBuffer(buffer);
        ci.cancel();
    }

    @Inject(method = "glDeleteBuffers(Ljava/nio/IntBuffer;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$deleteBuffers(IntBuffer buffers, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.deleteBuffers(buffers);
        ci.cancel();
    }

    @Inject(method = "glBufferData(IJI)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bufferDataSize(int target, long size, int usage, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.bufferData(target, size, usage);
        ci.cancel();
    }

    @Inject(method = "glBufferData(ILjava/nio/ByteBuffer;I)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bufferDataBuf(int target, @Nullable ByteBuffer data, int usage, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.bufferData(target, data, usage);
        ci.cancel();
    }

    @Inject(method = "glBufferSubData(IJLjava/nio/ByteBuffer;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bufferSubData(int target, long offset, ByteBuffer data, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.bufferSubData(target, offset, data);
        ci.cancel();
    }

    @Inject(method = "glMapBuffer(II)Ljava/nio/ByteBuffer;", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$mapBuffer2(int target, int access, CallbackInfoReturnable<ByteBuffer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.mapBuffer(target, access, 0L, null));
    }

    @Inject(method = "glMapBuffer(IILjava/nio/ByteBuffer;)Ljava/nio/ByteBuffer;", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$mapBuffer3(int target, int access, @Nullable ByteBuffer oldBuffer, CallbackInfoReturnable<ByteBuffer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.mapBuffer(target, access, 0L, oldBuffer));
    }

    @Inject(method = "glMapBuffer(IIJLjava/nio/ByteBuffer;)Ljava/nio/ByteBuffer;", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$mapBuffer4(int target, int access, long length, @Nullable ByteBuffer oldBuffer, CallbackInfoReturnable<ByteBuffer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.mapBuffer(target, access, length, oldBuffer));
    }
}
