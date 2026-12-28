package dev.dx11mod.mixin;

import dev.dx11mod.DX11Renderer;
import dev.dx11mod.backend.D3D11GlShim;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.system.JNI;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.lwjgl.system.MemoryUtil.memAddressSafe;

@Mixin(value = GL11C.class, remap = false)
public abstract class LwjglGl11CMixin {
    @Overwrite
    public static void glBindTexture(int target, int texture) {
        if (DX11Renderer.isActive()) {
            D3D11GlShim.bindTexture(target, texture);
            return;
        }
        JNI.callV(target, texture, GL.getCapabilities().glBindTexture);
    }

    @Overwrite
    public static int glGetError() {
        if (DX11Renderer.isActive()) return D3D11GlShim.getError();
        return JNI.callI(GL.getCapabilities().glGetError);
    }

    @Overwrite
    public static void glFinish() {
        if (DX11Renderer.isActive()) return;
        JNI.callV(GL.getCapabilities().glFinish);
    }

    @Overwrite
    public static void glClear(int mask) {
        if (DX11Renderer.isActive()) return;
        JNI.callV(mask, GL.getCapabilities().glClear);
    }

    @Overwrite
    public static void glClearColor(float r, float g, float b, float a) {
        if (DX11Renderer.isActive()) {
            D3D11GlShim.setClearColor(r, g, b, a);
            return;
        }
        JNI.callV(r, g, b, a, GL.getCapabilities().glClearColor);
    }

    @Overwrite
    public static void glClearDepth(double depth) {
        if (DX11Renderer.isActive()) {
            D3D11GlShim.setClearDepth(depth);
            return;
        }
        JNI.callV(depth, GL.getCapabilities().glClearDepth);
    }

    @Overwrite
    public static void glDrawBuffer(int buf) {
        if (DX11Renderer.isActive()) return;
        JNI.callV(buf, GL.getCapabilities().glDrawBuffer);
    }

    @Overwrite
    public static boolean glIsEnabled(int cap) {
        if (DX11Renderer.isActive()) return D3D11GlShim.isEnabled(cap);
        return JNI.callZ(cap, GL.getCapabilities().glIsEnabled);
    }

    @Overwrite
    public static void glLineWidth(float width) {
        if (DX11Renderer.isActive()) {
            D3D11GlShim.setLineWidth(width);
            return;
        }
        JNI.callV(width, GL.getCapabilities().glLineWidth);
    }

    @Overwrite
    public static void glTexParameteri(int target, int pname, int param) {
        if (DX11Renderer.isActive()) {
            D3D11GlShim.texParameter(target, pname, param);
            return;
        }
        JNI.callV(target, pname, param, GL.getCapabilities().glTexParameteri);
    }

    @Overwrite
    public static void glTexParameterf(int target, int pname, float param) {
        if (DX11Renderer.isActive()) {
            D3D11GlShim.texParameterf(target, pname, param);
            return;
        }
        JNI.callV(target, pname, param, GL.getCapabilities().glTexParameterf);
    }

    @Inject(method = "glGetInteger(I)I", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getInteger(int pname, CallbackInfoReturnable<Integer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.getInteger(pname));
    }

    @Inject(method = "glGetIntegerv(ILjava/nio/IntBuffer;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getIntegervBuf(int pname, IntBuffer dst, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.getIntegerv(pname, dst);
        ci.cancel();
    }

    @Inject(method = "glGetIntegerv(I[I)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getIntegervArr(int pname, int[] dst, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.getIntegerv(pname, dst);
        ci.cancel();
    }

    @Inject(method = "glGetBoolean(I)Z", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getBoolean(int pname, CallbackInfoReturnable<Boolean> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.getBoolean(pname));
    }

    @Inject(method = "glGetBooleanv(ILjava/nio/ByteBuffer;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getBooleanv(int pname, ByteBuffer dst, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.getBooleanv(pname, dst);
        ci.cancel();
    }

    @Inject(method = "glGetFloat(I)F", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getFloat(int pname, CallbackInfoReturnable<Float> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.getFloat(pname));
    }

    @Inject(method = "glGetFloatv(ILjava/nio/FloatBuffer;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getFloatvBuf(int pname, FloatBuffer dst, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.getFloatv(pname, dst);
        ci.cancel();
    }

    @Inject(method = "glGetFloatv(I[F)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getFloatvArr(int pname, float[] dst, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.getFloatv(pname, dst);
        ci.cancel();
    }

    @Inject(method = "glTexImage2D(IIIIIIIILjava/nio/ByteBuffer;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$texImage2DBuf(int target, int level, int internalFormat, int width, int height, int border, int format, int type, @Nullable ByteBuffer pixels, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.texImage2D(target, level, internalFormat, width, height, border, format, type, pixels);
        ci.cancel();
    }

    @Inject(method = "glTexImage2D(IIIIIIIIJ)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$texImage2DLong(int target, int level, int internalFormat, int width, int height, int border, int format, int type, long pixels, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.texImage2D(target, level, internalFormat, width, height, border, format, type, pixels);
        ci.cancel();
    }

    @Inject(method = "glTexSubImage2D(IIIIIIIILjava/nio/ByteBuffer;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$texSubImage2DBuf(int target, int level, int x, int y, int width, int height, int format, int type, @Nullable ByteBuffer pixels, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.texSubImage2D(target, level, x, y, width, height, format, type, pixels);
        ci.cancel();
    }

    @Inject(method = "glTexSubImage2D(IIIIIIIIJ)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$texSubImage2DLong(int target, int level, int x, int y, int width, int height, int format, int type, long pixels, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.texSubImage2D(target, level, x, y, width, height, format, type, pixels);
        ci.cancel();
    }

    @Inject(method = "glGetTexImage(IIIILjava/nio/ByteBuffer;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getTexImageBuf(int target, int level, int format, int type, @Nullable ByteBuffer pixels, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.getTexImage(target, level, format, type, memAddressSafe(pixels), false);
        ci.cancel();
    }

    @Inject(method = "glGetTexImage(IIIIJ)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getTexImageLong(int target, int level, int format, int type, long pixels, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.getTexImage(target, level, format, type, pixels, true);
        ci.cancel();
    }
}
