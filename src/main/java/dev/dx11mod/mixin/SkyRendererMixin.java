package dev.dx11mod.mixin;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.dx11mod.backend.D3D11Device;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.level.MoonPhase;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.OptionalDouble;
import java.util.OptionalInt;

@Mixin(SkyRenderer.class)
public abstract class SkyRendererMixin {
    @Unique
    private @Nullable GpuBuffer dx11mod$horizonCone;

    @Inject(method = "renderSun", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$skipInvisibleSun(float rainBrightness, PoseStack poseStack, CallbackInfo ci) {
        if (rainBrightness <= 0.001f && !D3D11Device.isPackFrameActive()) {
            ci.cancel();
        }
    }

    @Inject(method = "renderMoon", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$beginMoon(MoonPhase phase, float rainBrightness, PoseStack poseStack, CallbackInfo ci) {
        if (rainBrightness <= 0.001f && !D3D11Device.isPackFrameActive()) {
            ci.cancel();
            return;
        }
        D3D11Device.setPackRenderStage(5);
    }

    @Inject(method = "renderMoon", at = @At("RETURN"), require = 0)
    private void dx11mod$endMoon(MoonPhase phase, float rainBrightness, PoseStack poseStack, CallbackInfo ci) {
        D3D11Device.setPackRenderStage(-1);
    }

    @Inject(method = "renderDarkDisc", at = @At("HEAD"), require = 0)
    private void dx11mod$beginVoidDisc(CallbackInfo ci) {
        D3D11Device.setPackRenderStage(7);
    }

    @Inject(method = "renderDarkDisc", at = @At("RETURN"), require = 0)
    private void dx11mod$endVoidDisc(CallbackInfo ci) {
        D3D11Device.setPackRenderStage(-1);
    }

    @Inject(method = "renderSkyDisc", at = @At("RETURN"), require = 0)
    private void dx11mod$renderHorizonCone(int skyColor, CallbackInfo ci) {
        if (!D3D11Device.isPackFrameActive()) return;
        if (dx11mod$horizonCone == null) dx11mod$horizonCone = dx11mod$buildHorizonCone();
        var transforms = RenderSystem.getDynamicUniforms().writeTransform(
                RenderSystem.getModelViewMatrix(), ARGB.vector4fFromARGB32(skyColor), new Vector3f(), new Matrix4f());
        var target = Minecraft.getInstance().getMainRenderTarget();
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "dx11mod horizon sky cone", target.getColorTextureView(), OptionalInt.empty(),
                target.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(RenderPipelines.SKY);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", transforms);
            pass.setVertexBuffer(0, dx11mod$horizonCone);
            pass.draw(0, 10);
        }
    }

    @Inject(method = "close", at = @At("RETURN"), require = 0)
    private void dx11mod$closeHorizonCone(CallbackInfo ci) {
        if (dx11mod$horizonCone != null) {
            dx11mod$horizonCone.close();
            dx11mod$horizonCone = null;
        }
    }

    @Unique
    private static GpuBuffer dx11mod$buildHorizonCone() {
        int stride = DefaultVertexFormat.POSITION.getVertexSize();
        try (ByteBufferBuilder allocator = ByteBufferBuilder.exactlySized(10 * stride)) {
            BufferBuilder builder = new BufferBuilder(allocator, VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION);
            builder.addVertex(0.0F, -64.0F, 0.0F);
            for (int deg = -180; deg <= 180; deg += 45) {
                float rad = deg * 0.017453292F;
                builder.addVertex(-64.0F * Mth.cos(rad), 4.0F, 64.0F * Mth.sin(rad));
            }
            try (MeshData mesh = builder.buildOrThrow()) {
                return RenderSystem.getDevice().createBuffer(() -> "DX11Mod horizon sky cone", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
            }
        }
    }
}
