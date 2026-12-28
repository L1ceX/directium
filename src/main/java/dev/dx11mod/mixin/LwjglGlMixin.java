package dev.dx11mod.mixin;

import dev.dx11mod.DX11Mod;
import dev.dx11mod.DX11Renderer;
import org.lwjgl.BufferUtils;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.FunctionProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Constructor;
import java.nio.ByteBuffer;
import java.util.Set;
import java.util.function.IntFunction;

@Mixin(value = GL.class, remap = false)
public abstract class LwjglGlMixin {
    @Unique
    private static volatile GLCapabilities dx11mod$shimCaps;

    @Inject(method = "getCapabilities()Lorg/lwjgl/opengl/GLCapabilities;", at = @At("HEAD"), cancellable = true, require = 0)
    private static void dx11mod$getCapabilities(CallbackInfoReturnable<GLCapabilities> cir) {
        if (!DX11Renderer.isActive()) return;
        GLCapabilities caps = dx11mod$shimCaps;
        if (caps == null) {
            caps = dx11mod$createShimCaps();
            dx11mod$shimCaps = caps;
        }
        if (caps != null) {
            cir.setReturnValue(caps);
        }
    }

    @Unique
    private static GLCapabilities dx11mod$createShimCaps() {
        try {
            Constructor<GLCapabilities> ctor = GLCapabilities.class.getDeclaredConstructor(
                    FunctionProvider.class, Set.class, boolean.class, IntFunction.class);
            ctor.setAccessible(true);
            FunctionProvider nullProvider = new FunctionProvider() {
                @Override public long getFunctionAddress(CharSequence name) { return 0L; }
                @Override public long getFunctionAddress(ByteBuffer name) { return 0L; }
            };
            Set<String> exts = Set.of(
                    "OpenGL11", "OpenGL12", "OpenGL13", "OpenGL14", "OpenGL15",
                    "OpenGL20", "OpenGL21", "OpenGL30", "OpenGL31", "OpenGL32", "OpenGL33",
                    "GL_ARB_pixel_buffer_object", "GL_ARB_framebuffer_object",
                    "GL_ARB_vertex_array_object", "GL_ARB_sampler_objects"
            );
            IntFunction<PointerBuffer> alloc = BufferUtils::createPointerBuffer;
            GLCapabilities caps = ctor.newInstance(nullProvider, exts, false, alloc);
            for (String ext : exts) {
                try {
                    java.lang.reflect.Field f = GLCapabilities.class.getField(ext);
                    f.setAccessible(true);
                    f.setBoolean(caps, true);
                } catch (ReflectiveOperationException ignored) {
                }
            }
            return caps;
        } catch (Throwable t) {
            DX11Mod.LOGGER.warn("Failed to create synthetic GLCapabilities for D3D11 GL shim: {}", t.toString());
            return null;
        }
    }
}
