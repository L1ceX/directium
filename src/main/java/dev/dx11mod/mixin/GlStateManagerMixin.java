package dev.dx11mod.mixin;

import com.mojang.blaze3d.opengl.GlStateManager;
import dev.dx11mod.DX11Renderer;
import dev.dx11mod.backend.D3D11GlShim;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;

@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {
    @Inject(method = "_disableScissorTest", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$disableScissor(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setScissorTest(false);
        ci.cancel();
    }

    @Inject(method = "_enableScissorTest", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$enableScissor(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setScissorTest(true);
        ci.cancel();
    }

    @Inject(method = "_scissorBox", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$scissorBox(int x, int y, int w, int h, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setScissorBox(x, y, w, h);
        ci.cancel();
    }

    @Inject(method = "_disableDepthTest", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$disableDepth(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setDepthTest(false);
        ci.cancel();
    }

    @Inject(method = "_enableDepthTest", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$enableDepth(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setDepthTest(true);
        ci.cancel();
    }

    @Inject(method = "_depthFunc", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$depthFunc(int func, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setDepthFunc(func);
        ci.cancel();
    }

    @Inject(method = "_depthMask", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$depthMask(boolean mask, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setDepthMask(mask);
        ci.cancel();
    }

    @Inject(method = "_disableBlend", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$disableBlend(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setBlend(false);
        ci.cancel();
    }

    @Inject(method = "_enableBlend", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$enableBlend(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setBlend(true);
        ci.cancel();
    }

    @Inject(method = "_blendFuncSeparate", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$blendFuncSeparate(int sRgb, int dRgb, int sA, int dA, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setBlendFuncSeparate(sRgb, dRgb, sA, dA);
        ci.cancel();
    }

    @Inject(method = "glBlendFuncSeparate", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$glBlendFuncSeparate(int sRgb, int dRgb, int sA, int dA, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setBlendFuncSeparate(sRgb, dRgb, sA, dA);
        ci.cancel();
    }

    @Inject(method = "_enableCull", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$enableCull(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setCull(true);
        ci.cancel();
    }

    @Inject(method = "_disableCull", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$disableCull(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setCull(false);
        ci.cancel();
    }

    @Inject(method = "_polygonMode", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$polygonMode(int face, int mode, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_enablePolygonOffset", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$enablePolyOffset(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setPolyOffset(true);
        ci.cancel();
    }

    @Inject(method = "_disablePolygonOffset", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$disablePolyOffset(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setPolyOffset(false);
        ci.cancel();
    }

    @Inject(method = "_polygonOffset", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$polyOffset(float factor, float units, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_enableColorLogicOp", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$enableLogicOp(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setLogicOp(true);
        ci.cancel();
    }

    @Inject(method = "_disableColorLogicOp", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$disableLogicOp(CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setLogicOp(false);
        ci.cancel();
    }

    @Inject(method = "_logicOp", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$logicOp(int op, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_activeTexture", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$activeTexture(int unit, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.activeTexture(unit);
        ci.cancel();
    }

    @Inject(method = "_genTexture", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$genTexture(CallbackInfoReturnable<Integer> cir) {
        if (!DX11Renderer.isActive()) return;
        cir.setReturnValue(D3D11GlShim.genTexture());
    }

    @Inject(method = "_deleteTexture", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$deleteTexture(int id, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.deleteTexture(id);
        ci.cancel();
    }

    @Inject(method = "_bindTexture", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bindTexture(int id, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.bindTexture2D(id);
        ci.cancel();
    }

    @Inject(method = "_texParameter", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$texParameter(int target, int pname, int param, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.texParameter(target, pname, param);
        ci.cancel();
    }

    @Inject(method = "_getTexLevelParameter", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getTexLevelParameter(int target, int level, int pname, CallbackInfoReturnable<Integer> cir) {
        if (!DX11Renderer.isActive()) return;
        cir.setReturnValue(D3D11GlShim.getTexLevelParameter(target, level, pname));
    }

    @Inject(method = "_texImage2D", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$texImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, @Nullable ByteBuffer pixels, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.texImage2D(target, level, internalFormat, width, height, border, format, type, pixels);
        ci.cancel();
    }

    @Inject(method = "_texSubImage2D(IIIIIIIIJ)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$texSubImage2DLong(int target, int level, int x, int y, int width, int height, int format, int type, long pixels, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.texSubImage2D(target, level, x, y, width, height, format, type, pixels);
        ci.cancel();
    }

    @Inject(method = "_texSubImage2D(IIIIIIIILjava/nio/ByteBuffer;)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$texSubImage2DBuf(int target, int level, int x, int y, int width, int height, int format, int type, @Nullable ByteBuffer pixels, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.texSubImage2D(target, level, x, y, width, height, format, type, pixels);
        ci.cancel();
    }

    @Inject(method = "_viewport", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$viewport(int x, int y, int w, int h, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setViewport(x, y, w, h);
        ci.cancel();
    }

    @Inject(method = "_colorMask", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$colorMask(boolean r, boolean g, boolean b, boolean a, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.setColorMask(r, g, b, a);
        ci.cancel();
    }

    @Inject(method = "_clear", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$clear(int mask, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_pixelStore", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$pixelStore(int pname, int param, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.pixelStore(pname, param);
        ci.cancel();
    }

    @Inject(method = "_readPixels", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$readPixels(int x, int y, int w, int h, int format, int type, long pixels, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_getError", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getError(CallbackInfoReturnable<Integer> cir) {
        if (!DX11Renderer.isActive()) return;
        cir.setReturnValue(D3D11GlShim.getError());
    }

    @Inject(method = "clearGlErrors", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$clearGlErrors(CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_getString", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getString(int pname, CallbackInfoReturnable<String> cir) {
        if (!DX11Renderer.isActive()) return;
        cir.setReturnValue(D3D11GlShim.getString(pname));
    }

    @Inject(method = "_getInteger", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getInteger(int pname, CallbackInfoReturnable<Integer> cir) {
        if (!DX11Renderer.isActive()) return;
        cir.setReturnValue(D3D11GlShim.getInteger(pname));
    }

    @Inject(method = "_glGenBuffers", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$genBuffers(CallbackInfoReturnable<Integer> cir) {
        if (!DX11Renderer.isActive()) return;
        cir.setReturnValue(D3D11GlShim.genBuffer());
    }

    @Inject(method = "_glBindBuffer", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bindBuffer(int target, int id, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.bindBuffer(target, id);
        ci.cancel();
    }

    @Inject(method = "_glBufferData(ILjava/nio/ByteBuffer;I)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bufferDataBuf(int target, ByteBuffer data, int usage, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.bufferData(target, data, usage);
        ci.cancel();
    }

    @Inject(method = "_glBufferData(IJI)V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bufferDataSize(int target, long size, int usage, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.bufferData(target, size, usage);
        ci.cancel();
    }

    @Inject(method = "_glBufferSubData", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bufferSubData(int target, long offset, ByteBuffer data, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.bufferSubData(target, offset, data);
        ci.cancel();
    }

    @Inject(method = "_glMapBufferRange", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$mapBufferRange(int target, long offset, long length, int access, CallbackInfoReturnable<ByteBuffer> cir) {
        if (!DX11Renderer.isActive()) return;
        cir.setReturnValue(D3D11GlShim.mapBufferRange(target, offset, length, access));
    }

    @Inject(method = "_glUnmapBuffer", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$unmapBuffer(int target, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.unmapBuffer(target);
        ci.cancel();
    }

    @Inject(method = "_glDeleteBuffers", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$deleteBuffers(int id, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.deleteBuffer(id);
        ci.cancel();
    }

    @Inject(method = "glGenFramebuffers", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$genFramebuffers(CallbackInfoReturnable<Integer> cir) {
        if (!DX11Renderer.isActive()) return;
        cir.setReturnValue(D3D11GlShim.genFramebuffer());
    }

    @Inject(method = "_glBindFramebuffer", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bindFramebuffer(int target, int fbo, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.bindFramebuffer(target, fbo);
        ci.cancel();
    }

    @Inject(method = "getFrameBuffer", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getFramebuffer(int target, CallbackInfoReturnable<Integer> cir) {
        if (!DX11Renderer.isActive()) return;
        cir.setReturnValue(D3D11GlShim.getFramebuffer(target));
    }

    @Inject(method = "_glDeleteFramebuffers", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$deleteFramebuffers(int fbo, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.deleteFramebuffer(fbo);
        ci.cancel();
    }

    @Inject(method = "_glFramebufferTexture2D", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$framebufferTexture2D(int target, int attachment, int textarget, int texture, int level, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.framebufferTexture2D(target, attachment, textarget, texture, level);
        ci.cancel();
    }

    @Inject(method = "_glBlitFrameBuffer", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$blitFramebuffer(int sx0, int sy0, int sx1, int sy1, int dx0, int dy0, int dx1, int dy1, int mask, int filter, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_glGenVertexArrays", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$genVertexArrays(CallbackInfoReturnable<Integer> cir) {
        if (!DX11Renderer.isActive()) return;
        cir.setReturnValue(D3D11GlShim.genVertexArray());
    }

    @Inject(method = "_glBindVertexArray", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bindVertexArray(int vao, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.bindVertexArray(vao);
        ci.cancel();
    }

    @Inject(method = "glCreateShader", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$createShader(int type, CallbackInfoReturnable<Integer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.createShader(type));
    }

    @Inject(method = "glShaderSource", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$shaderSource(int shader, String src, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "glCompileShader", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$compileShader(int shader, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "glGetShaderi", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getShaderi(int shader, int pname, CallbackInfoReturnable<Integer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(1);
    }

    @Inject(method = "glGetShaderInfoLog", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getShaderInfoLog(int shader, int maxLen, CallbackInfoReturnable<String> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue("");
    }

    @Inject(method = "glDeleteShader", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$deleteShader(int shader, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "glCreateProgram", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$createProgram(CallbackInfoReturnable<Integer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(D3D11GlShim.createProgram());
    }

    @Inject(method = "glAttachShader", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$attachShader(int program, int shader, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "glLinkProgram", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$linkProgram(int program, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "glGetProgrami", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getProgrami(int program, int pname, CallbackInfoReturnable<Integer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(1);
    }

    @Inject(method = "glGetProgramInfoLog", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getProgramInfoLog(int program, int maxLen, CallbackInfoReturnable<String> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue("");
    }

    @Inject(method = "glDeleteProgram", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$deleteProgram(int program, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_glUseProgram", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$useProgram(int program, CallbackInfo ci) {
        if (!DX11Renderer.isActive()) return;
        D3D11GlShim.useProgram(program);
        ci.cancel();
    }

    @Inject(method = "_glGetUniformLocation", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getUniformLocation(int program, CharSequence name, CallbackInfoReturnable<Integer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(-1);
    }

    @Inject(method = "_glUniform1i", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$uniform1i(int loc, int val, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_glBindAttribLocation", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$bindAttribLocation(int program, int index, CharSequence name, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_vertexAttribPointer", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$vertexAttribPointer(int index, int size, int type, boolean norm, int stride, long ptr, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_vertexAttribIPointer", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$vertexAttribIPointer(int index, int size, int type, int stride, long ptr, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_enableVertexAttribArray", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$enableVertexAttribArray(int index, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_drawElements", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$drawElements(int mode, int count, int type, long indices, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_drawArrays", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$drawArrays(int mode, int first, int count, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }

    @Inject(method = "_glFenceSync", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$fenceSync(int cond, int flags, CallbackInfoReturnable<Long> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(1L);
    }

    @Inject(method = "_glClientWaitSync", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$clientWaitSync(long sync, int flags, long timeout, CallbackInfoReturnable<Integer> cir) {
        if (DX11Renderer.isActive()) cir.setReturnValue(0x911A);
    }

    @Inject(method = "_glDeleteSync", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$deleteSync(long sync, CallbackInfo ci) {
        if (DX11Renderer.isActive()) ci.cancel();
    }
}
