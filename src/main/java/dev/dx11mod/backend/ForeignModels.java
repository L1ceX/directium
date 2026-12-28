package dev.dx11mod.backend;

import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.dx11mod.DX11Mod;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.model.geom.ModelPart;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

final class ForeignModels {
    private static final MethodType GET = MethodType.methodType(Object.class, Object.class);
    private static final MethodType TEST = MethodType.methodType(boolean.class, Object.class);

    private static final @Nullable MethodHandle INJECTED_MESH =
            find("skinlayers3d", "dev.tr7zw.skinlayers.accessor.ModelPartInjector", "getInjectedMesh", GET);
    static final boolean SKIN_LAYERS = INJECTED_MESH != null;

    private static final String ETF = "entity_texture_features", ETF_PACKAGE = "traben.entity_texture_features.";
    private static final @Nullable Class<?> ETF_CONSUMER = type(ETF, ETF_PACKAGE + "utils.ETFVertexConsumer");
    private static final @Nullable MethodHandle ETF_TEXTURE =
            find(ETF, ETF_PACKAGE + "utils.ETFVertexConsumer", "etf$getETFTexture", GET);
    private static final @Nullable MethodHandle ETF_EMISSIVE =
            find(ETF, ETF_PACKAGE + "features.texture_handlers.ETFTexture", "isEmissive", TEST);
    private static final @Nullable MethodHandle ETF_ENCHANTED =
            find(ETF, ETF_PACKAGE + "features.texture_handlers.ETFTexture", "isEnchanted", TEST);
    static final boolean TEXTURE_FEATURES = ETF_CONSUMER != null && ETF_TEXTURE != null && ETF_EMISSIVE != null && ETF_ENCHANTED != null;

    private ForeignModels() {}

    private static @Nullable Class<?> type(String mod, String name) {
        if (!FabricLoader.getInstance().isModLoaded(mod)) return null;
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException | LinkageError e) {
            DX11Mod.LOGGER.warn("{} is installed, but {} was not found: its additions to entity models may be missing", mod, name);
            return null;
        }
    }

    private static @Nullable MethodHandle find(String mod, String owner, String method, MethodType shape) {
        Class<?> type = type(mod, owner);
        if (type == null) return null;
        try {
            return MethodHandles.publicLookup().unreflect(type.getMethod(method)).asType(shape);
        } catch (ReflectiveOperationException e) {
            DX11Mod.LOGGER.warn("{} is installed, but {}.{} was not found: its additions to entity models may be missing", mod, owner, method);
            return null;
        }
    }

    static boolean hasRaisedLayers(ModelPart[] parts) {
        try {
            for (ModelPart part : parts) {
                if (part.visible && (Object) INJECTED_MESH.invokeExact((Object) part) != null) return true;
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    static boolean hasExtraPasses(VertexConsumer consumer) {
        if (!ETF_CONSUMER.isInstance(consumer)) return false;
        try {
            Object texture = (Object) ETF_TEXTURE.invokeExact((Object) consumer);
            return texture != null && ((boolean) ETF_EMISSIVE.invokeExact(texture) || (boolean) ETF_ENCHANTED.invokeExact(texture));
        } catch (Throwable t) {
            return true;
        }
    }
}
