package dev.dx11mod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.textures.GpuTextureView;
import dev.dx11mod.backend.D3D11Device;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.EnumMap;
import java.util.List;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections;
    @Shadow @Final private LevelRenderState levelRenderState;
    @Shadow private @Nullable ClientLevel level;
    @Shadow private @Nullable SkyRenderer skyRenderer;
    @Shadow private boolean doesMobEffectBlockSky(Camera camera) { throw new AssertionError(); }

    @Unique
    private static final EnumMap<ChunkSectionLayer, List<RenderPass.Draw<GpuBufferSlice[]>>> DX11MOD$EMPTY_DRAWS = dx11mod$createEmptyDraws();
    @Unique
    private static final GpuBufferSlice[] DX11MOD$EMPTY_SLICES = new GpuBufferSlice[0];

    @Unique
    private final Matrix4f dx11mod$sectionMatrix = new Matrix4f();
    @Unique
    private GpuTextureView dx11mod$cachedAtlas;
    @Unique
    private ChunkSectionsToRender dx11mod$cachedSections;
    @Unique
    private long dx11mod$lastMeshRefillNs;
    @Unique
    private double dx11mod$meshTokens = 4.0;
    @Unique
    private int dx11mod$activeMeshRate;
    @Unique
    private int dx11mod$queuedNonPlayerAsync;
    @Unique
    private SectionRenderDispatcher.@Nullable RenderSection dx11mod$skippedNotDirtySection;
    @Unique
    private @Nullable ObjectArrayList<SectionRenderDispatcher.RenderSection> dx11mod$frameBeSections;
    @Unique
    private boolean dx11mod$nothingGlowed;
    @Unique
    private long dx11mod$cullStartNs, dx11mod$compileStartNs, dx11mod$prepStartNs;

    @Inject(method = "cullTerrain", at = @At("HEAD"), require = 0)
    private void dx11mod$cullStart(CallbackInfo ci) {
        if (dev.dx11mod.DeepProfile.ENABLED) dx11mod$cullStartNs = System.nanoTime();
    }

    @Inject(method = "cullTerrain", at = @At("RETURN"), require = 0)
    private void dx11mod$cullEnd(CallbackInfo ci) {
        if (dev.dx11mod.DeepProfile.ENABLED && dx11mod$cullStartNs != 0L) {
            dev.dx11mod.DeepProfile.recordSetupRender(System.nanoTime() - dx11mod$cullStartNs);
            dx11mod$cullStartNs = 0L;
        }
    }

    @Inject(method = "applyFrustum", at = @At("RETURN"), require = 0)
    private void dx11mod$onApplyFrustum(CallbackInfo ci) {
        dev.dx11mod.backend.SectionRecords.visListEpoch++;
    }

    @Inject(method = "clearVisibleSections", at = @At("RETURN"), require = 0)
    private void dx11mod$onClearVisibleSections(CallbackInfo ci) {
        dev.dx11mod.backend.SectionRecords.visListEpoch++;
    }

    @Inject(method = "addRecentlyCompiledSection", at = @At("RETURN"), require = 0)
    private void dx11mod$onAddCompiledSection(CallbackInfo ci) {
        dev.dx11mod.backend.SectionRecords.visListEpoch++;
    }

    @Unique
    private static EnumMap<ChunkSectionLayer, List<RenderPass.Draw<GpuBufferSlice[]>>> dx11mod$createEmptyDraws() {
        EnumMap<ChunkSectionLayer, List<RenderPass.Draw<GpuBufferSlice[]>>> map = new EnumMap<>(ChunkSectionLayer.class);
        for (ChunkSectionLayer layer : ChunkSectionLayer.values()) map.put(layer, List.of());
        return map;
    }

    @Inject(method = "addSkyPass", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$deferSkyAfterOpaque(com.mojang.blaze3d.framegraph.FrameGraphBuilder frameGraphBuilder,
                                             Camera camera, GpuBufferSlice fogBuffer, CallbackInfo ci) {
        if (!dev.dx11mod.DX11Renderer.isActive()) return;
        if (!D3D11Device.SKY_AFTER_OPAQUE || D3D11Device.isPackFrameActive() || dev.dx11mod.Compatibility.hasDistantHorizons()) return;
        net.minecraft.world.level.material.FogType fogType = camera.getFluidInCamera();
        if (fogType == net.minecraft.world.level.material.FogType.POWDER_SNOW
                || fogType == net.minecraft.world.level.material.FogType.LAVA
                || this.doesMobEffectBlockSky(camera)) {
            return;
        }
        net.minecraft.client.renderer.state.SkyRenderState skyState = this.levelRenderState.skyRenderState;
        if (skyState.skybox == net.minecraft.world.level.dimension.DimensionType.Skybox.NONE) return;
        net.minecraft.client.renderer.SkyRenderer sr = this.skyRenderer;
        if (sr == null) return;
        D3D11Device.setDeferredSkyTask(() -> {
            GpuBufferSlice prevFog = com.mojang.blaze3d.systems.RenderSystem.getShaderFog();
            com.mojang.blaze3d.systems.RenderSystem.setShaderFog(fogBuffer);
            try {
                if (skyState.skybox == net.minecraft.world.level.dimension.DimensionType.Skybox.END) {
                    sr.renderEndSky();
                    if (skyState.endFlashIntensity > 1.0E-5f) {
                        sr.renderEndFlash(new com.mojang.blaze3d.vertex.PoseStack(),
                                skyState.endFlashIntensity, skyState.endFlashXAngle, skyState.endFlashYAngle);
                    }
                    return;
                }
                com.mojang.blaze3d.vertex.PoseStack poseStack = new com.mojang.blaze3d.vertex.PoseStack();
                sr.renderSkyDisc(skyState.skyColor);
                sr.renderSunriseAndSunset(poseStack, skyState.sunAngle, skyState.sunriseAndSunsetColor);
                sr.renderSunMoonAndStars(poseStack, skyState.sunAngle, skyState.moonAngle, skyState.starAngle,
                        skyState.moonPhase, skyState.rainBrightness, skyState.starBrightness);
                if (skyState.shouldRenderDarkDisc) {
                    sr.renderDarkDisc();
                }
            } finally {
                com.mojang.blaze3d.systems.RenderSystem.setShaderFog(prevFog);
            }
        });
        ci.cancel();
    }

    @Inject(method = "renderLevel", at = @At("HEAD"), require = 0)
    private void dx11mod$renderLevelStart(GraphicsResourceAllocator resourcePool, DeltaTracker deltaTracker, boolean renderBlockOutline,
                                        Camera camera, Matrix4f modelView, Matrix4f projection, Matrix4f cullingProjection,
                                        GpuBufferSlice fogBuffer, Vector4f fogColor, boolean shouldRenderFog, CallbackInfo ci) {
        D3D11Device.onLevelStart(modelView, projection, fogColor);
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/state/LevelRenderState;reset()V"), require = 0)
    private void dx11mod$rememberGlowing(CallbackInfo ci) {
        dx11mod$nothingGlowed = !levelRenderState.haveGlowingEntities;
    }

    @Inject(method = "doEntityOutline", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$skipEmptyEntityOutline(CallbackInfo ci) {
        if (dx11mod$nothingGlowed) ci.cancel();
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "extractVisibleBlockEntities", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$skipEmptyBlockEntities(Camera camera, float partialTick, LevelRenderState renderState, CallbackInfo ci) {
        dx11mod$frameBeSections = null;
        boolean noGlobal = level == null || level.getGloballyRenderedBlockEntities().isEmpty();
        if (dev.dx11mod.backend.SectionRecords.BE_MESH_COUNT.get() <= 0 && noGlobal) {
            ci.cancel();
            return;
        }
        Object compact = D3D11Device.visibleBlockEntitySections(visibleSections);
        if (compact instanceof ObjectArrayList<?> list) {
            if (list.isEmpty() && noGlobal) {
                ci.cancel();
                return;
            }
            dx11mod$frameBeSections = (ObjectArrayList<SectionRenderDispatcher.RenderSection>) list;
        }
    }

    @WrapOperation(method = "extractVisibleBlockEntities", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;iterator()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"),
            require = 0)
    private it.unimi.dsi.fastutil.objects.ObjectListIterator<SectionRenderDispatcher.RenderSection> dx11mod$iterateCompactBeSections(
            ObjectArrayList<SectionRenderDispatcher.RenderSection> instance,
            Operation<it.unimi.dsi.fastutil.objects.ObjectListIterator<SectionRenderDispatcher.RenderSection>> original) {
        ObjectArrayList<SectionRenderDispatcher.RenderSection> compact = dx11mod$frameBeSections;
        dx11mod$frameBeSections = null;
        if (compact != null && instance == visibleSections) {
            return compact.iterator();
        }
        return original.call(instance);
    }

    @Inject(method = "setLevel", at = @At("HEAD"), require = 0)
    private void dx11mod$resetBeCountOnUnload(@Nullable ClientLevel newLevel, CallbackInfo ci) {
        if (newLevel != level) {
            dx11mod$frameBeSections = null;
            dev.dx11mod.backend.SectionRecords.BE_MESH_COUNT.set(0);
            dev.dx11mod.backend.SectionRecords.bumpChunkLightEpoch();
            D3D11Device.onLevelChanged();
        }
    }

    @Inject(method = "prepareChunkRenders", at = @At("HEAD"), cancellable = true, order = 1500, require = 0)
    private void dx11mod$prepareChunkRenders(Matrix4fc modelView, double camX, double camY, double camZ,
                                             CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        if (dev.dx11mod.DeepProfile.ENABLED) dx11mod$prepStartNs = System.nanoTime();
        GpuTextureView atlas = minecraft.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
        if (!D3D11Device.gatherTerrain(visibleSections, modelView, camX, camY, camZ, atlas.getWidth(0), atlas.getHeight(0))) {
            if (dev.dx11mod.SpriteActivity.ENABLED) {
                for (int i = 0, n = visibleSections.size(); i < n; i++) {
                    if (visibleSections.get(i).getSectionMesh() instanceof dev.dx11mod.SectionSprites sprites) {
                        dev.dx11mod.SpriteActivity.visible(sprites.dx11mod$sprites());
                    }
                }
            }
            return;
        }
        ChunkSectionsToRender cached = dx11mod$cachedSections;
        if (cached == null || dx11mod$cachedAtlas != atlas) {
            dx11mod$cachedAtlas = atlas;
            dx11mod$cachedSections = cached = new ChunkSectionsToRender(atlas, DX11MOD$EMPTY_DRAWS, 0, DX11MOD$EMPTY_SLICES);
        }
        if (dev.dx11mod.DeepProfile.ENABLED && dx11mod$prepStartNs != 0L) {
            dev.dx11mod.DeepProfile.recordPrepareChunks(System.nanoTime() - dx11mod$prepStartNs);
            dx11mod$prepStartNs = 0L;
        }
        cir.setReturnValue(cached);
    }

    @Inject(method = "prepareChunkRenders", at = @At("RETURN"), require = 0)
    private void dx11mod$prepareChunkRendersEnd(CallbackInfoReturnable<ChunkSectionsToRender> cir) {
        if (dev.dx11mod.DeepProfile.ENABLED && dx11mod$prepStartNs != 0L) {
            dev.dx11mod.DeepProfile.recordPrepareChunks(System.nanoTime() - dx11mod$prepStartNs);
            dx11mod$prepStartNs = 0L;
        }
    }

    @Unique
    private boolean dx11mod$tryConsumeMeshToken() {
        if (dx11mod$activeMeshRate <= 0) return true;
        if (dx11mod$meshTokens >= 1.0) {
            dx11mod$meshTokens -= 1.0;
            return true;
        }
        return false;
    }

    @Inject(method = "compileSections", at = @At("HEAD"), cancellable = true, order = 500, require = 0)
    private void dx11mod$deferAfterTick(Camera camera, CallbackInfo ci) {
        if (dev.dx11mod.MeshRateControl.deferChunkWork()) ci.cancel();
    }

    @Inject(method = "compileSections", at = @At("HEAD"), require = 0)
    private void dx11mod$refillMeshTokens(Camera camera, CallbackInfo ci) {
        if (dev.dx11mod.DeepProfile.ENABLED) dx11mod$compileStartNs = System.nanoTime();
        dx11mod$skippedNotDirtySection = null;
        dx11mod$queuedNonPlayerAsync = 0;
        int rate = dev.dx11mod.MeshRateControl.activeLimit();
        dx11mod$activeMeshRate = rate;
        if (rate <= 0) return;
        long now = System.nanoTime();
        if (dx11mod$lastMeshRefillNs == 0L) {
            dx11mod$lastMeshRefillNs = now;
            dx11mod$meshTokens = 4.0;
            return;
        }
        double dt = Math.min(0.25, Math.max(0.0, (now - dx11mod$lastMeshRefillNs) * 1e-9));
        dx11mod$lastMeshRefillNs = now;
        dx11mod$meshTokens = Math.min(4.0, dx11mod$meshTokens + dt * rate);
    }

    @Inject(method = "compileSections", at = @At("RETURN"), require = 0)
    private void dx11mod$compileSectionsEnd(CallbackInfo ci) {
        if (dev.dx11mod.DeepProfile.ENABLED && dx11mod$compileStartNs != 0L) {
            dev.dx11mod.DeepProfile.recordCompileSections(System.nanoTime() - dx11mod$compileStartNs);
            dx11mod$compileStartNs = 0L;
        }
    }

    @WrapOperation(method = "compileSections", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;isDirty()Z"),
            require = 0)
    private boolean dx11mod$skipThrottledDirtyCheck(SectionRenderDispatcher.RenderSection section, Operation<Boolean> original) {
        if (!original.call(section)) return false;
        if (dx11mod$activeMeshRate > 0
                && (dx11mod$meshTokens - dx11mod$queuedNonPlayerAsync) < 1.0
                && !section.isDirtyFromPlayer()) {
            if (dev.dx11mod.DeepProfile.ENABLED) dev.dx11mod.DeepProfile.nbThrottledSkips++;
            return false;
        }
        return true;
    }

    @WrapOperation(method = "compileSections", at = @At(value = "INVOKE",
            target = "Ljava/util/List;add(Ljava/lang/Object;)Z"),
            require = 0)
    private boolean dx11mod$countQueuedAsync(List<Object> list, Object element, Operation<Boolean> original) {
        if (dx11mod$activeMeshRate > 0
                && element instanceof SectionRenderDispatcher.RenderSection sec
                && !sec.isDirtyFromPlayer()) {
            dx11mod$queuedNonPlayerAsync++;
        }
        return original.call(list, element);
    }

    @WrapOperation(method = "compileSections", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;rebuildSectionSync(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;Lnet/minecraft/client/renderer/chunk/RenderRegionCache;)V"),
            require = 0)
    private void dx11mod$deferNonPlayerSyncCompile(SectionRenderDispatcher dispatcher,
                                                   SectionRenderDispatcher.RenderSection section,
                                                   RenderRegionCache cache,
                                                   Operation<Void> original) {
        if (!section.isDirtyFromPlayer()) {
            if (!dx11mod$tryConsumeMeshToken()) {
                dx11mod$skippedNotDirtySection = section;
                return;
            }
            section.rebuildSectionAsync(cache);
            return;
        }
        original.call(dispatcher, section, cache);
    }

    @WrapOperation(method = "compileSections", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;rebuildSectionAsync(Lnet/minecraft/client/renderer/chunk/RenderRegionCache;)V"),
            require = 0)
    private void dx11mod$throttleAsyncCompile(SectionRenderDispatcher.RenderSection section,
                                              RenderRegionCache cache,
                                              Operation<Void> original) {
        if (!section.isDirtyFromPlayer() && !dx11mod$tryConsumeMeshToken()) {
            dx11mod$skippedNotDirtySection = section;
            return;
        }
        original.call(section, cache);
    }

    @WrapOperation(method = "compileSections", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;setNotDirty()V"),
            require = 0)
    private void dx11mod$maybeSkipNotDirty(SectionRenderDispatcher.RenderSection section, Operation<Void> original) {
        if (dx11mod$skippedNotDirtySection == section) {
            dx11mod$skippedNotDirtySection = null;
            return;
        }
        original.call(section);
    }

    @Inject(method = "scheduleTranslucentSectionResort", at = @At("HEAD"), cancellable = true, require = 0)
    private void dx11mod$skipRedundantTranslucentResort(Vec3 cameraPos, CallbackInfo ci) {
        if (D3D11Device.directTerrainActive()) {
            ci.cancel();
        }
    }

    @WrapOperation(method = "prepareChunkRenders", at = @At(value = "NEW", target = "(Lorg/joml/Matrix4fc;)Lorg/joml/Matrix4f;"), require = 0)
    private Matrix4f dx11mod$shareSectionMatrix(Matrix4fc source, Operation<Matrix4f> original) {
        return dx11mod$sectionMatrix.set(source);
    }
}
