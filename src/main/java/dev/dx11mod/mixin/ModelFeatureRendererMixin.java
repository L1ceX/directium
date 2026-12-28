package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.dx11mod.backend.D3D11Device;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Method;
import java.util.List;

@Mixin(ModelFeatureRenderer.class)
public abstract class ModelFeatureRendererMixin {
    @Unique
    private static final String DX11MOD$RENDER_TO_BUFFER_NAME = dx11mod$findRenderToBufferName();

    @Unique
    private static String dx11mod$findRenderToBufferName() {
        for (Method m : Model.class.getDeclaredMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 5 && p[0] == PoseStack.class && p[1] == VertexConsumer.class
                    && p[2] == int.class && p[3] == int.class && p[4] == int.class) {
                return m.getName();
            }
        }
        return null;
    }

    @Unique
    private static final ClassValue<Boolean> DX11MOD$CUSTOM_RENDER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            if (DX11MOD$RENDER_TO_BUFFER_NAME == null) return Boolean.FALSE;
            try {
                Method m = type.getMethod(DX11MOD$RENDER_TO_BUFFER_NAME,
                        PoseStack.class, VertexConsumer.class, int.class, int.class, int.class);
                return m.getDeclaringClass() != Model.class;
            } catch (NoSuchMethodException e) {
                return Boolean.FALSE;
            }
        }
    };

    @WrapOperation(method = "renderModel", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/client/model/Model;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"), require = 0)
    private void dx11mod$instanceModel(Model<?> model, PoseStack stack, VertexConsumer consumer, int light, int overlay, int color,
                                       Operation<Void> original, @Local(argsOnly = true) SubmitNodeStorage.ModelSubmit<?> submit,
                                       @Local(argsOnly = true) RenderType renderType) {
        if (DX11MOD$CUSTOM_RENDER.get(model.getClass())
                || !D3D11Device.submitEntityModel(model.root(), renderType, stack, consumer, light, overlay, color, submit.sprite())) {
            original.call(model, stack, consumer, light, overlay, color);
        }
    }

    @Inject(method = "renderBatch", at = @At("RETURN"), require = 0)
    private void dx11mod$drawInstances(CallbackInfo ci) {
        D3D11Device.flushEntityModels();
    }

    @Inject(method = "renderTranslucents", at = @At("HEAD"), require = 0)
    private void dx11mod$beginTranslucents(MultiBufferSource.BufferSource bufferSource, OutlineBufferSource outlineBufferSource,
                                           List<SubmitNodeStorage.TranslucentModelSubmit<?>> submits, MultiBufferSource.BufferSource crumbling,
                                           CallbackInfo ci) {
        D3D11Device.beginEntityTranslucents(bufferSource);
    }

    @Inject(method = "renderTranslucents", at = @At("RETURN"), require = 0)
    private void dx11mod$endTranslucents(CallbackInfo ci) {
        D3D11Device.endEntityTranslucents();
    }
}
