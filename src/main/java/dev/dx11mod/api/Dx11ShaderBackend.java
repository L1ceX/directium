package dev.dx11mod.api;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.joml.Matrix4fc;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

import java.util.List;

public interface Dx11ShaderBackend {
    String id();
    String displayName();

    default void onDeviceReady(Dx11Gpu gpu) {}
    default void reload() {}
    default void close() {}

    default boolean isEnabled() { return false; }

    default boolean wantsFrameHooks() { return isEnabled(); }

    default boolean isFrameActive() { return false; }

    default String statusTranslationKey() { return "dx11mod.status.off"; }

    default @Nullable String activePackName() { return null; }
    default List<String> availableProfiles() { return List.of(); }

    default @Nullable Screen createConfigScreen(Screen parent) { return null; }

    default @Nullable Screen createOptionsScreen(Screen parent) { return null; }

    default List<KeyMapping> keyMappings() { return List.of(); }

    default void handleKeybinds(Minecraft minecraft) {}

    default @Nullable Dx11BlockIdProvider blockIdProvider() { return null; }

    default void onLevelStart(Dx11Gpu gpu, Matrix4fc modelView, Matrix4fc projection, Vector4fc fogColor) {}
    default void onBeforeDepthClear(Dx11Gpu gpu, GpuTexture depthTexture) {}
    default void afterOpaqueTerrain(Dx11Gpu gpu) {}
    default void beforeTranslucentTerrain(Dx11Gpu gpu) {}
    default void renderShadows(Dx11ShadowContext shadow) {}
    default void onLevelRendered(Dx11Gpu gpu) {}
    default void onHandRendered(Dx11Gpu gpu) {}
    default void onRenderStage(int stage) {}

    default boolean isVanillaPipelineSuppressed(RenderPipeline pipeline) { return false; }

    default @Nullable Dx11PipelineHandle resolveTerrainPipeline(RenderPipeline vanilla, boolean translucent) { return null; }
    default @Nullable Dx11PipelineHandle resolveEntityPipeline(RenderPipeline vanilla) { return null; }
    default @Nullable Dx11PipelineHandle resolveGeometryPipeline(RenderPipeline vanilla) { return null; }
}
