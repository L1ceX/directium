package dev.dx11mod.ui;

import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import dev.dx11mod.CullStats;
import dev.dx11mod.DX11Mod;
import dev.dx11mod.FastAo;
import dev.dx11mod.FastQuads;
import dev.dx11mod.FrameScheduling;
import dev.dx11mod.FrameStats;
import dev.dx11mod.LeafCull;
import dev.dx11mod.MeshCaches;
import dev.dx11mod.MeshRateControl;
import dev.dx11mod.ParticleQuads;
import dev.dx11mod.SectionSnapshots;
import dev.dx11mod.SpriteActivity;
import dev.dx11mod.TintSamples;
import dev.dx11mod.api.Dx11ModApi;
import dev.dx11mod.backend.VoxelLod;
import dev.dx11mod.api.Dx11ShaderBackend;
import dev.dx11mod.backend.D3D11Device;
import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.PrioritizeChunkUpdates;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

public final class DirectiumVideoScreen extends Screen {
    private static final int TILE_BG = 0xCC000000;
    private static final int TILE_HOVER = 0xE61C1C1C;
    private static final int TILE_DISABLED = 0x80000000;
    private static final int TOOLTIP_BG = 0xE6000000;

    private static final int BORDER_SUBTLE = 0x33FFFFFF;
    private static final int BORDER_FOCUS = 0x66FFFFFF;
    private static final int SCROLLBAR_TRACK = 0x22FFFFFF;
    private static final int SCROLLBAR_THUMB = 0x88FFFFFF;
    private static final int SCROLLBAR_DRAG = 0xDDFFFFFF;
    private static final int TEXT_WARN = 0xFFFFAA00;

    private static final int TEXT_WHITE = 0xFFFFFFFF;
    private static final int TEXT_MUTED = 0xFFAAAAAA;
    private static final int TEXT_DISABLED = 0xFF666666;
    private static final int TRACK_DIM = 0x55FFFFFF;

    private static final int ROW_H = 18;
    private static final int GROUP_GAP = 4;
    private static final int TAB_H = 18;
    private static final int MARGIN = 6;

    public static boolean allowVanillaOnce = false;

    private final @Nullable Screen lastScreen;
    private final List<VideoOption.Page> pages = new ArrayList<>();
    private final List<VideoOption<?>> allOptions = new ArrayList<>();

    private int activePageIndex;
    private String searchQuery = "";
    private @Nullable EditBox searchBox;
    private int searchBoxX, searchBoxY, searchBoxW;

    private double scrollOffset;
    private int contentHeight;
    private boolean draggingScrollbar;
    private int scrollbarDragOffset;

    private @Nullable VideoOption<?> hoveredOption;
    private int hoveredRowY;
    private @Nullable VideoOption<?> previewHoverOption;

    private @Nullable VideoOption<?> draggingSlider;
    private int draggingSliderTrackX;
    private int draggingSliderTrackW;

    private boolean restartBanner;
    private boolean pendingFullscreenModeChange;
    private @Nullable VideoOption<GraphicsPreset> graphicsPresetOpt;
    private @Nullable VideoOption<Integer> guiScaleOpt;
    private @Nullable VideoOption<TextureFilteringMethod> textureFilterOpt;
    private @Nullable VideoOption<Boolean> gpuTerrainOpt;
    private @Nullable VideoOption<Boolean> visBufferOpt;

    private int listX, listY, listW, listH;
    private final List<TabRect> tabRects = new ArrayList<>();
    private final List<RowLayout> visibleRows = new ArrayList<>();
    private final List<FlatButton> bottomButtons = new ArrayList<>();

    private record TabRect(int index, boolean isShaders, String label, int x, int y, int w, int h) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private record RowLayout(VideoOption<?> option, int y, int h) {}

    private record FlatButton(String id, Component label, int x, int y, int w, int h,
                              boolean enabled, boolean accent, Runnable onClick) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private enum SwapModeChoice {
        AUTO("auto", "directium.swap.auto"),
        FLIP("true", "directium.swap.flip"),
        BLIT("false", "directium.swap.blit");

        final String propValue;
        final String key;

        SwapModeChoice(String propValue, String key) {
            this.propValue = propValue;
            this.key = key;
        }

        static SwapModeChoice current() {
            String raw = System.getProperty("dx11mod.flipModel");
            if ("true".equalsIgnoreCase(raw)) return FLIP;
            if ("false".equalsIgnoreCase(raw)) return BLIT;
            return AUTO;
        }
    }

    public DirectiumVideoScreen(@Nullable Screen lastScreen) {
        this(lastScreen, 0);
    }

    public DirectiumVideoScreen(@Nullable Screen lastScreen, int initialPageIndex) {
        super(Component.translatable("options.videoTitle"));
        this.lastScreen = lastScreen;
        this.activePageIndex = Math.max(0, initialPageIndex);
    }

    @Override
    protected void init() {
        if (pages.isEmpty()) {
            buildPages();
        }
        if (activePageIndex >= pages.size()) activePageIndex = 0;
        if (guiScaleOpt != null) guiScaleOpt.max = maxGuiScale();
        refreshOptions();

        clearWidgets();
        recomputeLayout();

        EditBox box = new EditBox(font, searchBoxX + 5, searchBoxY + 5, searchBoxW - 18, 10, Component.translatable("directium.ui.search"));
        box.setValue(searchQuery);
        box.setHint(Component.translatable("directium.ui.search"));
        box.setBordered(false);
        box.setTextColor(TEXT_WHITE);
        box.setResponder(q -> {
            if (!q.equals(searchQuery)) {
                searchQuery = q;
                scrollOffset = 0;
                rebuildVisibleRows();
            }
        });
        this.searchBox = box;
        addRenderableWidget(box);

        rebuildVisibleRows();
        rebuildBottomButtons();
    }

    private static int maxGuiScale() {
        Minecraft mc = Minecraft.getInstance();
        return Math.max(1, mc.getWindow().calculateScale(0, mc.isEnforceUnicode()));
    }

    private void refreshOptions() {
        for (VideoOption<?> opt : allOptions) opt.refresh();
    }

    @Override
    public void tick() {
        super.tick();
        refreshOptions();
    }

    private void buildPages() {
        Minecraft mc = Minecraft.getInstance();
        Options opts = mc.options;
        Window window = mc.getWindow();

        pages.clear();
        allOptions.clear();

        List<VideoOption<?>> viewOpts = new ArrayList<>();
        viewOpts.add(register(VideoOption.slider(
                "render_distance", "options.renderDistance", "directium.desc.render_distance",
                "render distance rd chunks view дальность прорисовки чанки",
                VideoOption.Impact.HIGH, VideoOption.ApplyMode.LIVE,
                2, 32, 1,
                () -> opts.renderDistance().get(),
                v -> opts.renderDistance().set(v),
                v -> Component.translatable("options.chunks", v)
        )));
        viewOpts.add(register(VideoOption.slider(
                "simulation_distance", "options.simulationDistance", "directium.desc.simulation_distance",
                "simulation distance ticks mobs ai симуляция чанки мобы",
                VideoOption.Impact.MEDIUM, VideoOption.ApplyMode.LIVE,
                5, 32, 1,
                () -> opts.simulationDistance().get(),
                v -> opts.simulationDistance().set(v),
                v -> Component.translatable("options.chunks", v)
        )));
        viewOpts.add(register(VideoOption.slider(
                "brightness", "options.gamma", "directium.desc.brightness",
                "brightness gamma dark light яркость гамма темнота",
                VideoOption.Impact.NONE, VideoOption.ApplyMode.LIVE,
                0, 100, 1,
                () -> (int) Math.round(opts.gamma().get() * 100.0),
                v -> opts.gamma().set(v / 100.0),
                v -> {
                    if (v == 0) return Component.translatable("options.gamma.min");
                    if (v == 50) return Component.translatable("options.gamma.default");
                    if (v == 100) return Component.translatable("options.gamma.max");
                    return Component.literal(v + "%");
                }
        )));

        List<VideoOption<?>> displayOpts = new ArrayList<>();
        guiScaleOpt = register(VideoOption.slider(
                "gui_scale", "options.guiScale", "directium.desc.gui_scale",
                "gui interface scale hud size интерфейс масштаб размер",
                VideoOption.Impact.NONE, VideoOption.ApplyMode.LIVE,
                0, maxGuiScale(), 1,
                () -> opts.guiScale().get(),
                v -> opts.guiScale().set(v),
                v -> v == 0 ? Component.translatable("options.guiScale.auto") : Component.literal(v + "x")
        ));
        displayOpts.add(guiScaleOpt);
        displayOpts.add(register(VideoOption.toggle(
                "fullscreen", "options.fullscreen", "directium.desc.fullscreen",
                "fullscreen f11 borderless window полный экран фуллскрин",
                VideoOption.Impact.NONE, VideoOption.ApplyMode.LIVE,
                () -> opts.fullscreen().get(),
                v -> opts.fullscreen().set(v)
        )));

        Monitor monitor = window.findBestMonitor();
        if (monitor != null && monitor.getModeCount() > 0) {
            int modeCount = monitor.getModeCount();
            displayOpts.add(register(VideoOption.slider(
                    "fullscreen_res", "options.fullscreen.resolution", "directium.desc.fullscreen_res",
                    "resolution monitor hz refresh разрешение экран монитор герцовка",
                    VideoOption.Impact.MEDIUM, VideoOption.ApplyMode.LIVE,
                    -1, modeCount - 1, 1,
                    () -> window.getPreferredFullscreenVideoMode().map(monitor::getVideoModeIndex).orElse(-1),
                    idx -> {
                        if (idx < 0 || idx >= monitor.getModeCount()) {
                            window.setPreferredFullscreenVideoMode(Optional.empty());
                        } else {
                            window.setPreferredFullscreenVideoMode(Optional.of(monitor.getMode(idx)));
                        }
                        pendingFullscreenModeChange = true;
                    },
                    idx -> {
                        if (idx < 0 || idx >= monitor.getModeCount()) {
                            return Component.translatable("options.fullscreen.current");
                        }
                        VideoMode m = monitor.getMode(idx);
                        return Component.literal(m.getWidth() + "x" + m.getHeight() + " @" + m.getRefreshRate() + "Hz");
                    }
            )));
        }

        displayOpts.add(register(VideoOption.toggle(
                "vsync", "options.vsync", "directium.desc.vsync",
                "vsync vertical sync tearing refresh синхронизация разрывы",
                VideoOption.Impact.NONE, VideoOption.ApplyMode.LIVE,
                () -> opts.enableVsync().get(),
                v -> opts.enableVsync().set(v)
        )));
        displayOpts.add(register(VideoOption.slider(
                "max_fps", "options.framerateLimit", "directium.desc.max_fps",
                "fps framerate limit cap unlimited кадры фпс лимит",
                VideoOption.Impact.NONE, VideoOption.ApplyMode.LIVE,
                10, 260, 10,
                () -> opts.framerateLimit().get(),
                v -> opts.framerateLimit().set(v),
                v -> v >= 260
                        ? Component.translatable("options.framerateLimit.max")
                        : Component.translatable("options.framerate", v)
        )));
        displayOpts.add(register(VideoOption.cycler(
                "inactivity_fps", "options.inactivityFpsLimit", "directium.desc.inactivity_fps",
                "inactivity afk minimized background power fps неактивность фон",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.LIVE,
                List.of(InactivityFpsLimit.values()),
                () -> opts.inactivityFpsLimit().get(),
                v -> opts.inactivityFpsLimit().set(v),
                InactivityFpsLimit::caption
        )));

        List<VideoOption<?>> uiOpts = new ArrayList<>();
        uiOpts.add(register(VideoOption.cycler(
                "attack_indicator", "options.attackIndicator", "directium.desc.attack_indicator",
                "attack indicator crosshair hotbar индикатор атаки прицел",
                VideoOption.Impact.NONE, VideoOption.ApplyMode.LIVE,
                List.of(AttackIndicatorStatus.values()),
                () -> opts.attackIndicator().get(),
                v -> opts.attackIndicator().set(v),
                AttackIndicatorStatus::caption
        )));
        uiOpts.add(register(VideoOption.toggle(
                "autosave_indicator", "options.autosaveIndicator", "directium.desc.autosave_indicator",
                "autosave save icon автосохранение индикатор",
                VideoOption.Impact.NONE, VideoOption.ApplyMode.LIVE,
                () -> opts.showAutosaveIndicator().get(),
                v -> opts.showAutosaveIndicator().set(v)
        )));

        pages.add(new VideoOption.Page("general", "directium.tab.general", List.of(
                new VideoOption.Group(viewOpts),
                new VideoOption.Group(displayOpts),
                new VideoOption.Group(uiOpts)
        )));

        List<VideoOption<?>> gfxOpts = new ArrayList<>();
        graphicsPresetOpt = register(VideoOption.cycler(
                "graphics_preset", "options.graphics.preset", "directium.desc.graphics_preset",
                "graphics preset fast fancy fabulous custom графика пресет",
                VideoOption.Impact.HIGH, VideoOption.ApplyMode.LIVE,
                List.of(GraphicsPreset.FAST, GraphicsPreset.FANCY, GraphicsPreset.FABULOUS, GraphicsPreset.CUSTOM),
                () -> opts.graphicsPreset().get(),
                v -> {
                    opts.graphicsPreset().set(v);
                    if (v != GraphicsPreset.CUSTOM) opts.applyGraphicsPreset(v);
                },
                v -> Component.translatable(v.getKey())
        ));
        gfxOpts.add(graphicsPresetOpt);
        gfxOpts.add(register(VideoOption.cycler(
                "clouds", "options.renderClouds", "directium.desc.clouds",
                "clouds sky облака небо",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.LIVE,
                List.of(CloudStatus.values()),
                () -> opts.cloudStatus().get(),
                v -> opts.cloudStatus().set(v),
                CloudStatus::caption
        )));
        gfxOpts.add(register(VideoOption.slider(
                "cloud_range", "options.renderCloudsDistance", "directium.desc.cloud_range",
                "cloud distance range дальность облаков",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.LIVE,
                2, 128, 2,
                () -> opts.cloudRange().get(),
                v -> opts.cloudRange().set(v),
                v -> Component.translatable("options.chunks", v)
        )));
        gfxOpts.add(register(VideoOption.slider(
                "weather_radius", "options.weatherRadius", "directium.desc.weather_radius",
                "weather rain snow distance погода дождь снег",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.LIVE,
                3, 10, 1,
                () -> opts.weatherRadius().get(),
                v -> opts.weatherRadius().set(v),
                v -> Component.translatable("options.blocks", v)
        )));
        gfxOpts.add(register(VideoOption.toggle(
                "cutout_leaves", "options.cutoutLeaves", "directium.desc.cutout_leaves",
                "leaves transparent fancy trees листва деревья прозрачность",
                VideoOption.Impact.MEDIUM, VideoOption.ApplyMode.REBUILD,
                () -> opts.cutoutLeaves().get(),
                v -> opts.cutoutLeaves().set(v)
        )));
        gfxOpts.add(register(VideoOption.toggle(
                "cull_leaves", "directium.opt.cull_leaves", "directium.desc.cull_leaves",
                "smart leaf culling leaves trees fps умное отсечение листвы деревья",
                VideoOption.Impact.MEDIUM, VideoOption.ApplyMode.REBUILD,
                () -> readBoolFlag("cullLeaves", true),
                v -> writeFlag("cullLeaves", String.valueOf(v))
        )));
        gfxOpts.add(register(VideoOption.toggle(
                "smooth_lighting", "options.ao", "directium.desc.smooth_lighting",
                "smooth lighting ambient occlusion ao мягкое освещение тени",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.REBUILD,
                () -> opts.ambientOcclusion().get(),
                v -> opts.ambientOcclusion().set(v)
        )));
        gfxOpts.add(register(VideoOption.slider(
                "biome_blend", "options.biomeBlendRadius", "directium.desc.biome_blend",
                "biome blend grass foliage smooth переход биомов трава",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.REBUILD,
                0, 7, 1,
                () -> opts.biomeBlendRadius().get(),
                v -> opts.biomeBlendRadius().set(v),
                v -> {
                    if (v == 0) return Component.translatable("options.off");
                    int d = v * 2 + 1;
                    return Component.literal(d + "x" + d);
                }
        )));
        gfxOpts.add(register(VideoOption.toggle(
                "improved_transparency", "options.improvedTransparency", "directium.desc.improved_transparency",
                "improved transparency fabulous water glass прозрачность вода стекло",
                VideoOption.Impact.HIGH, VideoOption.ApplyMode.LIVE,
                () -> opts.improvedTransparency().get(),
                v -> opts.improvedTransparency().set(v)
        )));

        List<VideoOption<?>> detailOpts = new ArrayList<>();
        detailOpts.add(register(VideoOption.slider(
                "entity_distance", "options.entityDistanceScaling", "directium.desc.entity_distance",
                "entity distance mobs дальность сущностей мобов",
                VideoOption.Impact.MEDIUM, VideoOption.ApplyMode.LIVE,
                50, 500, 25,
                () -> (int) Math.round(opts.entityDistanceScaling().get() * 100.0),
                v -> opts.entityDistanceScaling().set(v / 100.0),
                v -> Component.literal(v + "%")
        )));
        detailOpts.add(register(VideoOption.toggle(
                "entity_shadows", "options.entityShadows", "directium.desc.entity_shadows",
                "entity shadows mobs тени сущностей мобов",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.LIVE,
                () -> opts.entityShadows().get(),
                v -> opts.entityShadows().set(v)
        )));
        detailOpts.add(register(VideoOption.cycler(
                "particles", "options.particles", "directium.desc.particles",
                "particles effects частицы эффекты",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.LIVE,
                List.of(ParticleStatus.values()),
                () -> opts.particles().get(),
                v -> opts.particles().set(v),
                ParticleStatus::caption
        )));
        detailOpts.add(register(VideoOption.slider(
                "mipmap_levels", "options.mipmapLevels", "directium.desc.mipmap_levels",
                "mipmap texture sharpness aliasing мипмапы текстуры",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.TEXTURE_RELOAD,
                0, 4, 1,
                () -> opts.mipmapLevels().get(),
                v -> opts.mipmapLevels().set(v),
                v -> v == 0 ? Component.translatable("options.off") : Component.literal(v + "x")
        )));
        textureFilterOpt = register(VideoOption.cycler(
                "texture_filtering", "options.textureFiltering", "directium.desc.texture_filtering",
                "texture filtering anisotropic rgss фильтрация текстур анизотропная",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.TEXTURE_RELOAD,
                List.of(TextureFilteringMethod.values()),
                () -> opts.textureFiltering().get(),
                v -> opts.textureFiltering().set(v),
                TextureFilteringMethod::caption
        ));
        detailOpts.add(textureFilterOpt);
        detailOpts.add(register(VideoOption.slider(
                "anisotropy", "options.maxAnisotropy", "directium.desc.anisotropy",
                "anisotropic filtering sharpness анизотропная фильтрация",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.TEXTURE_RELOAD,
                1, 3, 1,
                () -> opts.maxAnisotropyBit().get(),
                v -> opts.maxAnisotropyBit().set(v),
                () -> textureFilterOpt != null && textureFilterOpt.pending() == TextureFilteringMethod.ANISOTROPIC,
                v -> Component.literal((1 << v) + "x")
        )));
        detailOpts.add(register(VideoOption.toggle(
                "vignette", "options.vignette", "directium.desc.vignette",
                "vignette dark corners виньетка края",
                VideoOption.Impact.NONE, VideoOption.ApplyMode.LIVE,
                () -> opts.vignette().get(),
                v -> opts.vignette().set(v)
        )));
        detailOpts.add(register(VideoOption.slider(
                "menu_blur", "options.accessibility.menu_background_blurriness", "directium.desc.menu_blur",
                "menu blur background размытие меню фона",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.LIVE,
                0, 10, 1,
                () -> opts.menuBackgroundBlurriness().get(),
                v -> opts.menuBackgroundBlurriness().set(v),
                v -> v == 0 ? Component.translatable("options.off") : Component.literal(String.valueOf(v))
        )));
        detailOpts.add(register(VideoOption.slider(
                "chunk_fade", "options.chunkFade", "directium.desc.chunk_fade",
                "chunk fade animation smooth плавное появление чанков",
                VideoOption.Impact.NONE, VideoOption.ApplyMode.LIVE,
                0, 20, 1,
                () -> (int) Math.round(opts.chunkSectionFadeInTime().get() * 10.0),
                v -> opts.chunkSectionFadeInTime().set(v / 10.0),
                v -> v == 0 ? Component.translatable("options.off") : Component.literal(String.format(Locale.ROOT, "%.1fs", v / 10.0))
        )));

        pages.add(new VideoOption.Page("quality", "directium.tab.quality", List.of(
                new VideoOption.Group(gfxOpts),
                new VideoOption.Group(detailOpts)
        )));

        gpuTerrainOpt = register(VideoOption.toggle(
                "pulled", "directium.opt.gpu_terrain", "directium.desc.gpu_terrain",
                "gpu terrain pulled pages directium террейн видеокарта",
                VideoOption.Impact.HIGH, VideoOption.ApplyMode.REBUILD,
                () -> readBoolFlag("pulled", true),
                v -> writeFlag("pulled", String.valueOf(v))
        ).withCaution());

        List<VideoOption<?>> engineOpts = new ArrayList<>();
        engineOpts.add(register(VideoOption.bipolarSlider(
                "fps_chunks_balance", "directium.opt.fps_chunks", "directium.desc.fps_chunks",
                "fps chunks priority balance speed loading приоритет фпс чанки баланс скорость прогрузка",
                VideoOption.Impact.MEDIUM, VideoOption.ApplyMode.LIVE,
                -100, 100, 10,
                MeshRateControl::balance,
                v -> writeFlag("fpsChunksBalance", String.valueOf(v)),
                v -> {
                    if (v < 0) return Component.translatable("directium.balance.fps", -v);
                    if (v > 0) return Component.translatable("directium.balance.chunks", v);
                    return Component.translatable("directium.balance.center");
                }
        ).withCaution()));
        engineOpts.add(register(VideoOption.toggle(
                "hiz", "directium.opt.hiz", "directium.desc.hiz",
                "hiz occlusion culling gpu depth pyramid отсечение закрытых чанков горы",
                VideoOption.Impact.HIGH, VideoOption.ApplyMode.LIVE,
                () -> readBoolFlag("hiz", false),
                v -> writeFlag("hiz", String.valueOf(v)),
                () -> gpuTerrainOpt != null && Boolean.TRUE.equals(gpuTerrainOpt.pending())
        )));
        visBufferOpt = register(VideoOption.toggle(
                "vis_buffer", "directium.opt.vis_buffer", "directium.desc.vis_buffer",
                "visibility buffer terrain shading буфер видимости фпс",
                VideoOption.Impact.HIGH, VideoOption.ApplyMode.LIVE,
                () -> readBoolFlag("visBuffer", true),
                v -> writeFlag("visBuffer", String.valueOf(v)),
                () -> gpuTerrainOpt != null && Boolean.TRUE.equals(gpuTerrainOpt.pending())
        ).withCaution());
        engineOpts.add(visBufferOpt);
        List<Integer> lodValues = List.of(VoxelLod.AUTO, 0, VoxelLod.ON);
        engineOpts.add(register(VideoOption.cycler(
                "voxel_lod", "directium.opt.voxel_lod", "directium.desc.voxel_lod",
                "voxel lod distant chunks greedy textured detail level of detail лод дальние чанки фпс",
                VideoOption.Impact.HIGH, VideoOption.ApplyMode.REBUILD,
                lodValues,
                () -> VoxelLod.LOD_CHUNKS > 0 ? VoxelLod.ON : VoxelLod.LOD_CHUNKS,
                v -> writeFlag("lodChunks", String.valueOf(v)),
                () -> gpuTerrainOpt != null && Boolean.TRUE.equals(gpuTerrainOpt.pending())
                        && visBufferOpt != null && Boolean.TRUE.equals(visBufferOpt.pending()),
                v -> Component.translatable(v == 0 ? "options.off" : v == VoxelLod.ON ? "options.on" : "directium.val.auto")
        )));
        engineOpts.add(register(VideoOption.cycler(
                "chunk_builder", "options.prioritizeChunkUpdates", "directium.desc.chunk_builder",
                "chunk update priority nearby threaded обновление чанков приоритет",
                VideoOption.Impact.VARIES, VideoOption.ApplyMode.LIVE,
                List.of(PrioritizeChunkUpdates.values()),
                () -> opts.prioritizeChunkUpdates().get(),
                v -> opts.prioritizeChunkUpdates().set(v),
                PrioritizeChunkUpdates::caption
        )));

        List<VideoOption<?>> worldPerfOpts = new ArrayList<>();
        worldPerfOpts.add(register(VideoOption.toggle(
                "face_cull", "directium.opt.face_cull", "directium.desc.face_cull",
                "backface chunk culling отсечение обратных граней",
                VideoOption.Impact.MEDIUM, VideoOption.ApplyMode.LIVE,
                () -> readBoolFlag("faceCull", true),
                v -> writeFlag("faceCull", String.valueOf(v))
        )));
        worldPerfOpts.add(register(VideoOption.toggle(
                "fog_cull", "directium.opt.fog_cull", "directium.desc.fog_cull",
                "fog culling distance туман отсечение",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.LIVE,
                () -> readBoolFlag("fogCull", true),
                v -> writeFlag("fogCull", String.valueOf(v))
        )));
        worldPerfOpts.add(register(VideoOption.toggle(
                "entity_instancing", "directium.opt.entity_instancing", "directium.desc.entity_instancing",
                "entity instancing mobs fast entities мобы сущности оптимизация",
                VideoOption.Impact.MEDIUM, VideoOption.ApplyMode.LIVE,
                () -> readBoolFlag("entityInstancing", true),
                v -> writeFlag("entityInstancing", String.valueOf(v))
        )));
        worldPerfOpts.add(register(VideoOption.toggle(
                "fast_particles", "directium.opt.fast_particles", "directium.desc.fast_particles",
                "fast particles оптимизация частиц",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.LIVE,
                () -> readBoolFlag("fastParticles", true),
                v -> writeFlag("fastParticles", String.valueOf(v))
        )));
        worldPerfOpts.add(register(VideoOption.toggle(
                "animate_visible", "directium.opt.animate_visible", "directium.desc.animate_visible",
                "animated textures water lava fire visible анимация текстур вода лава",
                VideoOption.Impact.MEDIUM, VideoOption.ApplyMode.REBUILD,
                () -> readBoolFlag("animateVisibleOnly", true),
                v -> writeFlag("animateVisibleOnly", String.valueOf(v))
        )));

        pages.add(new VideoOption.Page("performance", "directium.tab.performance", List.of(
                new VideoOption.Group(engineOpts),
                new VideoOption.Group(worldPerfOpts)
        )));

        List<VideoOption<?>> compatOpts = new ArrayList<>();
        compatOpts.add(register(VideoOption.toggle(
                "dx11_enabled", "directium.opt.dx11_enabled", "directium.desc.dx11_enabled",
                "direct3d 11 dx11 opengl renderer backend рендер движок",
                VideoOption.Impact.HIGH, VideoOption.ApplyMode.RESTART,
                () -> DX11Mod.CONFIG.configuredEnabled,
                v -> DX11Mod.Config.set("enabled", String.valueOf(v))
        ).withCaution()));
        compatOpts.add(register(VideoOption.cycler(
                "swap_mode", "directium.opt.swap_mode", "directium.desc.swap_mode",
                "swapchain flip blit sync present синхронизация вывод кадра",
                VideoOption.Impact.VARIES, VideoOption.ApplyMode.RESTART,
                List.of(SwapModeChoice.values()),
                SwapModeChoice::current,
                v -> writeFlag("flipModel", v.propValue),
                v -> Component.translatable(v.key)
        ).withCaution()));
        compatOpts.add(register(VideoOption.toggle(
                "thread_priorities", "directium.opt.thread_priorities", "directium.desc.thread_priorities",
                "render thread priority cpu поток приоритет",
                VideoOption.Impact.VARIES, VideoOption.ApplyMode.LIVE,
                () -> readBoolFlag("threadPriorities", false),
                v -> writeFlag("threadPriorities", String.valueOf(v))
        ).withCaution()));

        List<VideoOption<?>> gpuAdvOpts = new ArrayList<>();
        gpuAdvOpts.add(gpuTerrainOpt);
        gpuAdvOpts.add(register(VideoOption.toggle(
                "compact_terrain", "directium.opt.compact_terrain", "directium.desc.compact_terrain",
                "compact terrain memory vram память видеопамять",
                VideoOption.Impact.LOW, VideoOption.ApplyMode.RESTART,
                () -> readBoolFlag("compactTerrain", true),
                v -> writeFlag("compactTerrain", String.valueOf(v))
        ).withCaution()));
        gpuAdvOpts.add(register(VideoOption.toggle(
                "log_fps", "directium.opt.log_fps", "directium.desc.log_fps",
                "log fps bench diagnostics статистика журнал лог фпс",
                VideoOption.Impact.NONE, VideoOption.ApplyMode.LIVE,
                () -> readBoolFlag("logFps", false),
                v -> writeFlag("logFps", String.valueOf(v))
        )));

        pages.add(new VideoOption.Page("advanced", "directium.tab.advanced", List.of(
                new VideoOption.Group(compatOpts),
                new VideoOption.Group(gpuAdvOpts)
        )));
    }

    private <T> VideoOption<T> register(VideoOption<T> opt) {
        allOptions.add(opt);
        return opt;
    }

    private static boolean readBoolFlag(String key, boolean byDefault) {
        String raw = System.getProperty("dx11mod." + key);
        if (raw == null) return byDefault;
        return byDefault ? !"false".equalsIgnoreCase(raw) : "true".equalsIgnoreCase(raw);
    }

    private static void writeFlag(String key, String value) {
        System.setProperty("dx11mod." + key, value);
        DX11Mod.Config.set(key, value);
    }

    private void recomputeLayout() {
        listX = MARGIN;
        listW = Math.min(268, Math.max(210, width - MARGIN * 2 - 10));

        tabRects.clear();
        boolean hasShaders = Dx11ModApi.hasBackend();
        List<String> labels = new ArrayList<>();
        int totalTabsW = 0;
        for (VideoOption.Page p : pages) {
            String lbl = I18n.get(p.titleKey());
            labels.add(lbl);
            totalTabsW += font.width(lbl) + 14 + 1;
        }
        String shadersLbl = hasShaders ? I18n.get("directium.tab.shaders") : null;
        if (shadersLbl != null) {
            totalTabsW += font.width(shadersLbl) + 14 + 1;
        }

        searchBoxX = MARGIN;
        searchBoxY = MARGIN;
        int minSearchW = 130;
        boolean singleTopRow = (MARGIN + minSearchW + 6 + totalTabsW + MARGIN) <= width;

        int tabStartX;
        int tabY;
        if (singleTopRow) {
            searchBoxW = Math.min(listW, Math.max(minSearchW, width - MARGIN * 2 - totalTabsW - 6));
            tabStartX = searchBoxX + searchBoxW + 6;
            tabY = MARGIN;
            listY = MARGIN + TAB_H + 6;
        } else {
            searchBoxW = listW;
            tabStartX = MARGIN;
            tabY = MARGIN + TAB_H + 4;
            listY = tabY + TAB_H + 6;
        }

        int tx = tabStartX;
        for (int i = 0; i < pages.size(); i++) {
            String lbl = labels.get(i);
            int tw = font.width(lbl) + 14;
            tabRects.add(new TabRect(i, false, lbl, tx, tabY, tw, TAB_H));
            tx += tw + 1;
        }
        if (shadersLbl != null) {
            int tw = font.width(shadersLbl) + 14;
            tabRects.add(new TabRect(-1, true, shadersLbl, tx, tabY, tw, TAB_H));
        }

        listH = Math.max(60, height - listY - 30);
    }

    private void rebuildVisibleRows() {
        visibleRows.clear();
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);
        int y = 0;

        if (!q.isEmpty()) {
            for (VideoOption.Page page : pages) {
                boolean anyInPage = false;
                for (VideoOption.Group g : page.groups()) {
                    for (VideoOption<?> opt : g.options()) {
                        if (matchesSearch(opt, q)) {
                            visibleRows.add(new RowLayout(opt, y, ROW_H));
                            y += ROW_H;
                            anyInPage = true;
                        }
                    }
                }
                if (anyInPage) y += GROUP_GAP;
            }
        } else if (activePageIndex >= 0 && activePageIndex < pages.size()) {
            VideoOption.Page page = pages.get(activePageIndex);
            for (int gi = 0; gi < page.groups().size(); gi++) {
                VideoOption.Group g = page.groups().get(gi);
                for (VideoOption<?> opt : g.options()) {
                    visibleRows.add(new RowLayout(opt, y, ROW_H));
                    y += ROW_H;
                }
                if (gi + 1 < page.groups().size()) y += GROUP_GAP;
            }
        }

        contentHeight = Math.max(0, y);
        clampScroll();
    }

    private boolean matchesSearch(VideoOption<?> opt, String q) {
        if (opt.name().getString().toLowerCase(Locale.ROOT).contains(q)) return true;
        if (opt.description().getString().toLowerCase(Locale.ROOT).contains(q)) return true;
        return opt.searchKeywords.toLowerCase(Locale.ROOT).contains(q);
    }

    private void rebuildBottomButtons() {
        bottomButtons.clear();
        int by = height - 26;
        int bh = 20;
        boolean dirty = hasDirtyChanges();

        Component closeLbl = Component.translatable("directium.ui.close");
        Component applyLbl = Component.translatable("directium.ui.apply");
        Component undoLbl = Component.translatable("directium.ui.undo");
        Component vanillaLbl = Component.translatable("directium.ui.vanilla");

        int closeW = Math.max(64, font.width(closeLbl) + 18);
        int applyW = Math.max(68, font.width(applyLbl) + 18);
        int undoW = Math.max(64, font.width(undoLbl) + 18);
        int vanillaW = Math.max(60, font.width(vanillaLbl) + 16);

        int closeX = width - MARGIN - closeW;
        int applyX = closeX - 4 - applyW;
        int undoX = applyX - 4 - undoW;

        bottomButtons.add(new FlatButton("vanilla", vanillaLbl, MARGIN, by, vanillaW, bh,
                true, false, this::openVanillaVideoSettings));
        bottomButtons.add(new FlatButton("undo", undoLbl, undoX, by, undoW, bh,
                dirty, false, this::undoAll));
        bottomButtons.add(new FlatButton("apply", applyLbl, applyX, by, applyW, bh,
                dirty, dirty, this::applyAll));
        bottomButtons.add(new FlatButton("close", closeLbl, closeX, by, closeW, bh,
                true, false, this::onClose));
    }

    private boolean hasDirtyChanges() {
        for (VideoOption<?> opt : allOptions) {
            if (opt.isDirty()) return true;
        }
        return false;
    }

    private void undoAll() {
        for (VideoOption<?> opt : allOptions) opt.undo();
        rebuildBottomButtons();
    }

    private void applyAll() {
        Minecraft mc = Minecraft.getInstance();
        boolean needsRebuild = false;
        boolean needsTextureReload = false;
        boolean needsRestart = false;
        int mipmaps = mc.options.mipmapLevels().get(), anisotropy = mc.options.maxAnisotropyBit().get();
        TextureFilteringMethod filtering = mc.options.textureFiltering().get();

        if (graphicsPresetOpt != null && graphicsPresetOpt.isDirty()) {
            graphicsPresetOpt.commit();
        }

        for (VideoOption<?> opt : allOptions) {
            if (opt == graphicsPresetOpt || !opt.isDirty()) continue;
            if (opt.applyMode == VideoOption.ApplyMode.REBUILD) needsRebuild = true;
            if (opt.applyMode == VideoOption.ApplyMode.TEXTURE_RELOAD) needsTextureReload = true;
            if (opt.applyMode == VideoOption.ApplyMode.RESTART) needsRestart = true;
            opt.commit();
        }

        if (mc.options.mipmapLevels().get() != mipmaps || mc.options.maxAnisotropyBit().get() != anisotropy
                || mc.options.textureFiltering().get() != filtering) {
            needsTextureReload = true;
        }

        mc.options.save();
        if (pendingFullscreenModeChange) {
            pendingFullscreenModeChange = false;
            mc.getWindow().changeFullscreenVideoMode();
        }
        if (needsTextureReload) {
            mc.updateMaxMipLevel(mc.options.mipmapLevels().get());
            mc.delayTextureReload();
        }

        D3D11Device.reloadFlags();
        MeshRateControl.reloadFlags();
        TintSamples.reloadFlags();
        SpriteActivity.reloadFlags();
        FrameStats.reloadFlags();
        CullStats.reloadFlags();
        SectionSnapshots.reloadFlags();
        MeshCaches.reloadFlags();
        LeafCull.reloadFlags();
        ParticleQuads.reloadFlags();
        FastQuads.reloadFlags();
        FastAo.reloadFlags();
        FrameScheduling.reloadFlags();

        if (needsRebuild && mc.level != null) {
            mc.levelRenderer.allChanged();
        }
        if (needsRestart) {
            restartBanner = true;
        }

        for (VideoOption<?> opt : allOptions) opt.syncFromLive();
        rebuildBottomButtons();
    }

    private void openVanillaVideoSettings() {
        Minecraft mc = Minecraft.getInstance();
        allowVanillaOnce = true;
        mc.setScreen(new VideoSettingsScreen(this, mc, mc.options));
    }

    private void openShaderPacks() {
        Dx11ShaderBackend backend = Dx11ModApi.settingsBackend();
        if (backend == null) return;
        if (hasDirtyChanges()) applyAll();
        Screen shaderScreen = backend.createConfigScreen(this);
        if (shaderScreen != null && minecraft != null) {
            minecraft.setScreen(shaderScreen);
        }
    }

    private void clampScroll() {
        int maxScroll = Math.max(0, contentHeight - listH);
        if (scrollOffset < 0) scrollOffset = 0;
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;
    }

    private void playClick() {
        if (minecraft != null) {
            minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderSearchBarBg(g, mouseX, mouseY);
        renderTabs(g, mouseX, mouseY);
        renderOptionList(g, mouseX, mouseY);
        renderBottomButtons(g, mouseX, mouseY);

        super.render(g, mouseX, mouseY, partialTick);

        if (searchBox != null && !searchQuery.isEmpty()) {
            int cx = searchBoxX + searchBoxW - 11;
            int cy = searchBoxY + 5;
            boolean chov = mouseX >= cx - 3 && mouseX <= searchBoxX + searchBoxW
                    && mouseY >= searchBoxY && mouseY < searchBoxY + TAB_H;
            g.drawString(font, "x", cx, cy, chov ? TEXT_WHITE : TEXT_MUTED, false);
        }

        if (hoveredOption != null) {
            renderTooltipCard(g, hoveredOption, hoveredRowY);
        }
    }

    private void renderSearchBarBg(GuiGraphics g, int mouseX, int mouseY) {
        boolean focused = searchBox != null && searchBox.isFocused();
        boolean hov = mouseX >= searchBoxX && mouseX < searchBoxX + searchBoxW
                && mouseY >= searchBoxY && mouseY < searchBoxY + TAB_H;
        g.fill(searchBoxX, searchBoxY, searchBoxX + searchBoxW, searchBoxY + TAB_H, hov || focused ? TILE_HOVER : TILE_BG);
        if (focused) {
            g.renderOutline(searchBoxX, searchBoxY, searchBoxW, TAB_H, BORDER_FOCUS);
        }
    }

    private void renderTabs(GuiGraphics g, int mouseX, int mouseY) {
        for (TabRect tab : tabRects) {
            boolean selected = !tab.isShaders() && searchQuery.trim().isEmpty() && tab.index() == activePageIndex;
            boolean hov = tab.contains(mouseX, mouseY);

            g.fill(tab.x(), tab.y(), tab.x() + tab.w(), tab.y() + tab.h(), hov ? TILE_HOVER : TILE_BG);
            if (selected) {
                g.fill(tab.x(), tab.y() + tab.h() - 1, tab.x() + tab.w(), tab.y() + tab.h(), TEXT_WHITE);
            }

            int txtColor = selected ? TEXT_WHITE : (hov ? TEXT_WHITE : TEXT_MUTED);
            int tx = tab.x() + (tab.w() - font.width(tab.label())) / 2;
            int ty = tab.y() + (tab.h() - font.lineHeight) / 2 + 1;
            g.drawString(font, tab.label(), tx, ty, txtColor, false);
        }
    }

    private void renderOptionList(GuiGraphics g, int mouseX, int mouseY) {
        hoveredOption = null;
        hoveredRowY = listY;
        boolean insideList = mouseX >= listX && mouseX < listX + listW && mouseY >= listY && mouseY < listY + listH;

        g.enableScissor(listX, listY, listX + listW, listY + listH);

        if (visibleRows.isEmpty()) {
            g.fill(listX, listY, listX + listW, listY + 24, TILE_BG);
            g.drawCenteredString(font, Component.translatable("directium.ui.no_results"),
                    listX + listW / 2, listY + 8, TEXT_MUTED);
        } else {
            for (RowLayout row : visibleRows) {
                int ry = listY + row.y() - (int) Math.round(scrollOffset);
                if (ry + row.h() < listY || ry > listY + listH) continue;

                VideoOption<?> opt = row.option();
                boolean enabled = opt.isEnabled();
                boolean hov = (insideList && mouseX >= listX && mouseX < listX + listW && mouseY >= ry && mouseY < ry + row.h())
                        || previewHoverOption == opt;
                if (hov || draggingSlider == opt) {
                    hoveredOption = opt;
                    hoveredRowY = ry;
                }
                renderOptionRow(g, opt, listX, ry, listW, row.h(), enabled, hov || draggingSlider == opt);
            }
        }

        g.disableScissor();

        if (contentHeight > listH) {
            int sbX = listX + listW + 2;
            int sbY = listY;
            int sbH = listH;
            g.fill(sbX, sbY, sbX + 2, sbY + sbH, SCROLLBAR_TRACK);
            int thumbH = Math.max(18, (int) ((double) listH / contentHeight * sbH));
            int maxScroll = Math.max(1, contentHeight - listH);
            int thumbY = sbY + (int) ((scrollOffset / maxScroll) * (sbH - thumbH));
            g.fill(sbX, thumbY, sbX + 2, thumbY + thumbH, draggingScrollbar ? SCROLLBAR_DRAG : SCROLLBAR_THUMB);
        }
    }

    private void renderOptionRow(GuiGraphics g, VideoOption<?> opt, int x, int y, int w, int h, boolean enabled, boolean hovered) {
        int bg = !enabled ? TILE_DISABLED : (hovered ? TILE_HOVER : TILE_BG);
        g.fill(x, y, x + w, y + h, bg);

        int ctrlSpace = switch (opt.kind) {
            case TOGGLE -> 24;
            case INT_SLIDER, BIPOLAR_SLIDER -> Math.max(114, (int) (w * 0.48));
            case CYCLER -> Math.max(76, Math.min(118, font.width(opt.formattedValue()) + 14));
        };

        int labelMaxW = w - ctrlSpace - 18;
        String rawName = (opt.isDirty() ? "* " : "") + opt.name().getString();
        String clipped = font.width(rawName) > labelMaxW
                ? font.plainSubstrByWidth(rawName, Math.max(12, labelMaxW - 8)) + "..."
                : rawName;
        int textY = y + (h - font.lineHeight) / 2 + 1;
        int nameColor = !enabled ? TEXT_DISABLED : TEXT_WHITE;
        g.drawString(font, clipped, x + 6, textY, nameColor, false);

        switch (opt.kind) {
            case TOGGLE -> renderCheckbox(g, opt, x, y, w, h, enabled);
            case INT_SLIDER -> renderSlider(g, opt, x + w - ctrlSpace - 6, y, ctrlSpace, h, enabled, false);
            case BIPOLAR_SLIDER -> renderSlider(g, opt, x + w - ctrlSpace - 6, y, ctrlSpace, h, enabled, true);
            case CYCLER -> renderCycler(g, opt, x, y, w, h, enabled, hovered);
        }
    }

    private void renderCheckbox(GuiGraphics g, VideoOption<?> opt, int x, int y, int w, int h, boolean enabled) {
        boolean on = Boolean.TRUE.equals(opt.pending());
        int size = 10;
        int bx = x + w - size - 6;
        int by = y + (h - size) / 2;
        int col = enabled ? TEXT_WHITE : TEXT_DISABLED;
        g.renderOutline(bx, by, size, size, col);
        if (on) {
            g.fill(bx + 2, by + 2, bx + size - 2, by + size - 2, col);
        }
    }

    private void renderSlider(GuiGraphics g, VideoOption<?> opt, int x, int y, int w, int h, boolean enabled, boolean bipolar) {
        String val = opt.formattedValue().getString();
        int maxValW = Math.max(38, w - 50);
        if (font.width(val) > maxValW) {
            val = font.plainSubstrByWidth(val, Math.max(12, maxValW - 6)) + "...";
        }
        int valW = font.width(val);
        int trackX = x;
        int trackW = Math.max(42, w - valW - 8);
        int trackY = y + h / 2;

        g.fill(trackX, trackY, trackX + trackW, trackY + 1, TRACK_DIM);

        double frac = opt.sliderFraction();
        int thumbCenter = trackX + (int) Math.round(frac * trackW);
        int fillCol = enabled ? TEXT_WHITE : TEXT_DISABLED;

        if (bipolar) {
            int center = trackX + trackW / 2;
            g.fill(center, trackY - 2, center + 1, trackY + 3, 0x77FFFFFF);
            int curVal = opt.pending() instanceof Integer i ? i : 0;
            if (curVal < 0) {
                g.fill(thumbCenter, trackY, center, trackY + 1, fillCol);
            } else if (curVal > 0) {
                g.fill(center, trackY, thumbCenter, trackY + 1, fillCol);
            }
        } else if (thumbCenter > trackX) {
            g.fill(trackX, trackY, thumbCenter, trackY + 1, fillCol);
        }

        int tx = Math.max(trackX, Math.min(trackX + trackW - 2, thumbCenter - 1));
        g.fill(tx, trackY - 3, tx + 2, trackY + 4, fillCol);

        int vy = y + (h - font.lineHeight) / 2 + 1;
        int vx = x + w - valW;
        g.drawString(font, val, vx, vy, fillCol, false);
    }

    private void renderCycler(GuiGraphics g, VideoOption<?> opt, int x, int y, int w, int h, boolean enabled, boolean hovered) {
        String val = opt.formattedValue().getString();
        int maxW = Math.max(60, (int) (w * 0.45));
        if (font.width(val) > maxW) {
            val = font.plainSubstrByWidth(val, maxW - 6) + "...";
        }
        int vy = y + (h - font.lineHeight) / 2 + 1;
        int vx = x + w - font.width(val) - 6;
        g.drawString(font, val, vx, vy, enabled ? TEXT_WHITE : TEXT_DISABLED, false);
    }

    private void renderTooltipCard(GuiGraphics g, VideoOption<?> opt, int anchorY) {
        int sideX = listX + listW + 8;
        int availW = width - sideX - MARGIN;
        boolean sideLayout = availW >= 120;
        int cardW = sideLayout ? Math.min(220, availW) : Math.min(220, Math.max(110, width - MARGIN * 2));
        if (cardW < 80) return;
        int cardX = sideLayout ? sideX : Math.max(MARGIN, width - MARGIN - cardW);
        int pad = 5;
        int wrapW = cardW - pad * 2;

        List<FormattedCharSequence> descLines = font.split(opt.description(), wrapW);
        Component impactComp = Component.translatable("directium.ui.impact")
                .append(": ")
                .withStyle(s -> s.withColor(TEXT_MUTED))
                .append(Component.translatable(opt.impact.key).withStyle(s -> s.withColor(opt.impact.color)));
        List<FormattedCharSequence> impactLines = font.split(impactComp, wrapW);
        boolean showApply = opt.applyMode != VideoOption.ApplyMode.LIVE;
        List<FormattedCharSequence> applyLines = showApply
                ? font.split(Component.translatable(opt.applyMode.key), wrapW)
                : List.of();
        List<FormattedCharSequence> cautionLines = opt.isCaution()
                ? font.split(Component.translatable("directium.ui.caution"), wrapW)
                : List.of();

        int lineStep = font.lineHeight + 1;
        int cardH = pad * 2
                + descLines.size() * lineStep
                + 4 + impactLines.size() * lineStep
                + (!applyLines.isEmpty() ? 1 + applyLines.size() * lineStep : 0)
                + (!cautionLines.isEmpty() ? 3 + cautionLines.size() * lineStep : 0);

        int bottomLimit = height - 30;
        int cardY;
        if (sideLayout) {
            cardY = Math.min(bottomLimit - cardH, anchorY);
            if (cardY < MARGIN) cardY = MARGIN;
            else if (cardY < listY && cardY + cardH <= bottomLimit) cardY = Math.min(listY, bottomLimit - cardH);
        } else {
            int below = anchorY + ROW_H + 4;
            int above = anchorY - cardH - 4;
            if (below + cardH <= bottomLimit) cardY = below;
            else if (above >= MARGIN) cardY = above;
            else cardY = Math.max(MARGIN, bottomLimit - cardH);
        }

        g.fill(cardX, cardY, cardX + cardW, cardY + cardH, TOOLTIP_BG);
        g.renderOutline(cardX, cardY, cardW, cardH, BORDER_SUBTLE);

        int tx = cardX + pad;
        int ty = cardY + pad;

        for (FormattedCharSequence line : descLines) {
            g.drawString(font, line, tx, ty, TEXT_WHITE, false);
            ty += lineStep;
        }
        ty += 4;

        for (FormattedCharSequence line : impactLines) {
            g.drawString(font, line, tx, ty, TEXT_MUTED, false);
            ty += lineStep;
        }

        if (!applyLines.isEmpty()) {
            ty += 1;
            for (FormattedCharSequence line : applyLines) {
                g.drawString(font, line, tx, ty, opt.applyMode.color, false);
                ty += lineStep;
            }
        }

        if (!cautionLines.isEmpty()) {
            ty += 3;
            for (FormattedCharSequence line : cautionLines) {
                g.drawString(font, line, tx, ty, TEXT_MUTED, false);
                ty += lineStep;
            }
        }
    }

    private void renderBottomButtons(GuiGraphics g, int mouseX, int mouseY) {
        for (FlatButton btn : bottomButtons) {
            boolean hov = btn.enabled() && btn.contains(mouseX, mouseY);
            int bg = !btn.enabled() ? TILE_DISABLED : (hov ? TILE_HOVER : TILE_BG);
            g.fill(btn.x(), btn.y(), btn.x() + btn.w(), btn.y() + btn.h(), bg);
            if (btn.accent() && btn.enabled()) {
                g.renderOutline(btn.x(), btn.y(), btn.w(), btn.h(), BORDER_FOCUS);
            }
            int txtCol = btn.enabled() ? TEXT_WHITE : TEXT_DISABLED;
            int tx = btn.x() + (btn.w() - font.width(btn.label())) / 2;
            int ty = btn.y() + (btn.h() - font.lineHeight) / 2 + 1;
            g.drawString(font, btn.label(), tx, ty, txtCol, false);
        }

        if (restartBanner && bottomButtons.size() >= 2) {
            FlatButton leftBtn = bottomButtons.get(0);
            FlatButton undoBtn = bottomButtons.get(1);
            int ax = leftBtn.x() + leftBtn.w() + 8;
            int aw = undoBtn.x() - ax - 8;
            if (aw > 60) {
                String msg = I18n.get("directium.ui.restart_banner");
                if (font.width(msg) > aw) msg = font.plainSubstrByWidth(msg, aw - 6) + "...";
                g.drawString(font, msg, ax, leftBtn.y() + 6, TEXT_WARN, false);
            }
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x();
        double my = event.y();
        int button = event.button();

        if (searchBox != null && !searchQuery.isEmpty() && button == 0) {
            int cx = searchBoxX + searchBoxW - 14;
            if (mx >= cx && mx <= searchBoxX + searchBoxW && my >= searchBoxY && my < searchBoxY + TAB_H) {
                searchBox.setValue("");
                playClick();
                return true;
            }
        }

        if (searchBox != null && mx >= searchBoxX && mx < searchBoxX + searchBoxW
                && my >= searchBoxY && my < searchBoxY + TAB_H) {
            setFocused(searchBox);
            searchBox.setFocused(true);
            searchBox.mouseClicked(event, doubleClick);
            return true;
        } else if (searchBox != null && searchBox.isFocused()) {
            searchBox.setFocused(false);
        }

        if (button == 0) {
            for (TabRect tab : tabRects) {
                if (tab.contains(mx, my)) {
                    playClick();
                    if (tab.isShaders()) {
                        openShaderPacks();
                    } else {
                        if (!searchQuery.isEmpty() && searchBox != null) searchBox.setValue("");
                        if (activePageIndex != tab.index()) {
                            activePageIndex = tab.index();
                            scrollOffset = 0;
                            rebuildVisibleRows();
                        }
                    }
                    return true;
                }
            }
        }

        if (button == 0) {
            for (FlatButton btn : bottomButtons) {
                if (btn.enabled() && btn.contains(mx, my)) {
                    playClick();
                    btn.onClick().run();
                    return true;
                }
            }
        }

        if (button == 0 && contentHeight > listH) {
            int sbX = listX + listW;
            if (mx >= sbX && mx <= sbX + 7 && my >= listY && my < listY + listH) {
                int thumbH = Math.max(18, (int) ((double) listH / contentHeight * listH));
                int maxScroll = Math.max(1, contentHeight - listH);
                int thumbY = listY + (int) ((scrollOffset / maxScroll) * (listH - thumbH));
                draggingScrollbar = true;
                if (my >= thumbY && my <= thumbY + thumbH) {
                    scrollbarDragOffset = (int) my - thumbY;
                } else {
                    scrollbarDragOffset = thumbH / 2;
                    updateScrollbarFromY(my);
                }
                return true;
            }
        }

        if (mx >= listX && mx < listX + listW && my >= listY && my < listY + listH) {
            for (RowLayout row : visibleRows) {
                int ry = listY + row.y() - (int) Math.round(scrollOffset);
                if (my >= ry && my < ry + row.h()) {
                    VideoOption<?> opt = row.option();
                    if (!opt.isEnabled()) return true;
                    handleOptionClick(opt, mx, button);
                    return true;
                }
            }
        }

        return super.mouseClicked(event, doubleClick);
    }

    private void handleOptionClick(VideoOption<?> opt, double mx, int button) {
        switch (opt.kind) {
            case TOGGLE -> {
                if (button == 0 || button == 1) {
                    opt.toggleValue();
                    playClick();
                    rebuildBottomButtons();
                }
            }
            case CYCLER -> {
                opt.cycle(button == 1 ? -1 : 1);
                playClick();
                rebuildBottomButtons();
            }
            case INT_SLIDER, BIPOLAR_SLIDER -> {
                if (button == 0) {
                    int ctrlSpace = Math.max(114, (int) (listW * 0.48));
                    int ctrlX = listX + listW - ctrlSpace - 6;
                    String val = opt.formattedValue().getString();
                    int maxValW = Math.max(38, ctrlSpace - 50);
                    int valW = Math.min(maxValW, font.width(val));
                    int trackW = Math.max(42, ctrlSpace - valW - 8);
                    if (mx < ctrlX - 4 || mx > ctrlX + trackW + 4) return;
                    draggingSlider = opt;
                    draggingSliderTrackX = ctrlX;
                    draggingSliderTrackW = trackW;
                    double frac = (mx - ctrlX) / (double) trackW;
                    opt.setSliderFraction(frac);
                    playClick();
                    rebuildBottomButtons();
                } else if (button == 1) {
                    if (opt.kind == VideoOption.Kind.BIPOLAR_SLIDER) {
                        @SuppressWarnings("unchecked")
                        VideoOption<Integer> intOpt = (VideoOption<Integer>) opt;
                        intOpt.setPending(0);
                    } else {
                        opt.nudgeSlider(-1);
                    }
                    playClick();
                    rebuildBottomButtons();
                }
            }
        }
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingScrollbar) {
            updateScrollbarFromY(event.y());
            return true;
        }
        if (draggingSlider != null) {
            boolean wasDirty = hasDirtyChanges();
            double frac = (event.x() - draggingSliderTrackX) / (double) Math.max(1, draggingSliderTrackW);
            draggingSlider.setSliderFraction(frac);
            if (hasDirtyChanges() != wasDirty) rebuildBottomButtons();
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingScrollbar || draggingSlider != null) {
            draggingScrollbar = false;
            draggingSlider = null;
            return true;
        }
        return super.mouseReleased(event);
    }

    private void updateScrollbarFromY(double my) {
        int thumbH = Math.max(18, (int) ((double) listH / Math.max(1, contentHeight) * listH));
        int trackRange = Math.max(1, listH - thumbH);
        double frac = (my - listY - scrollbarDragOffset) / (double) trackRange;
        scrollOffset = frac * Math.max(0, contentHeight - listH);
        clampScroll();
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        if (mx >= listX && mx < listX + listW + 10 && my >= listY && my < listY + listH) {
            scrollOffset -= scrollY * 22.0;
            clampScroll();
            return true;
        }
        return super.mouseScrolled(mx, my, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == GLFW.GLFW_KEY_F && (event.modifiers() & GLFW.GLFW_MOD_CONTROL) != 0 && searchBox != null) {
            setFocused(searchBox);
            searchBox.setFocused(true);
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (searchBox != null && !searchQuery.isEmpty()) {
                searchBox.setValue("");
                searchBox.setFocused(false);
                return true;
            }
            onClose();
            return true;
        }
        if (searchBox != null && searchBox.isFocused()) {
            return searchBox.keyPressed(event);
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (searchBox != null && searchBox.isFocused()) {
            return searchBox.charTyped(event);
        }
        return super.charTyped(event);
    }

    @Override
    public void onClose() {
        if (minecraft != null) {
            minecraft.setScreen(lastScreen);
        }
    }

    private static final String UI_CAPTURE_DIR = System.getProperty("dx11mod.uiCaptureDir");
    private static int uiCaptureStep;
    private static int uiCaptureDelay;

    public static void tickUiCapture() {
        String captureDir = UI_CAPTURE_DIR;
        if (captureDir == null || captureDir.isBlank() || uiCaptureStep < 0) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.getOverlay() != null) return;
        if (uiCaptureDelay > 0) {
            uiCaptureDelay--;
            return;
        }
        java.io.File dir = new java.io.File(captureDir);
        String prefix = mc.options.languageCode + "_";
        switch (uiCaptureStep) {
            case 0 -> {
                if (!(mc.screen instanceof net.minecraft.client.gui.screens.TitleScreen)) return;
                mc.setScreen(new DirectiumVideoScreen(mc.screen, 0));
                uiCaptureDelay = 8;
                uiCaptureStep = 1;
            }
            case 1 -> {
                grabShot(mc, dir, prefix + "0_general.png");
                if (mc.screen instanceof DirectiumVideoScreen s) {
                    s.activePageIndex = 1;
                    s.scrollOffset = 0;
                    s.rebuildVisibleRows();
                    s.previewHoverOption = s.findOptionById("cull_leaves");
                }
                uiCaptureDelay = 6;
                uiCaptureStep = 2;
            }
            case 2 -> {
                grabShot(mc, dir, prefix + "1_quality.png");
                if (mc.screen instanceof DirectiumVideoScreen s) {
                    s.activePageIndex = 2;
                    s.scrollOffset = 0;
                    s.rebuildVisibleRows();
                    VideoOption<?> bal = s.findOptionById("fps_chunks_balance");
                    if (bal != null) {
                        @SuppressWarnings("unchecked")
                        VideoOption<Integer> intBal = (VideoOption<Integer>) bal;
                        intBal.setPending(-40);
                    }
                    s.rebuildBottomButtons();
                    s.previewHoverOption = bal;
                }
                uiCaptureDelay = 6;
                uiCaptureStep = 3;
            }
            case 3 -> {
                grabShot(mc, dir, prefix + "2_performance.png");
                if (mc.screen instanceof DirectiumVideoScreen s) {
                    s.activePageIndex = 3;
                    s.scrollOffset = 0;
                    s.rebuildVisibleRows();
                    s.previewHoverOption = s.findOptionById("swap_mode");
                }
                uiCaptureDelay = 6;
                uiCaptureStep = 4;
            }
            case 4 -> {
                grabShot(mc, dir, prefix + "3_advanced.png");
                if (mc.screen instanceof DirectiumVideoScreen s) {
                    s.previewHoverOption = null;
                    if (s.searchBox != null) s.searchBox.setValue("fps");
                }
                uiCaptureDelay = 6;
                uiCaptureStep = 5;
            }
            case 5 -> {
                grabShot(mc, dir, prefix + "4_search.png");
                uiCaptureStep = -1;
                mc.stop();
            }
        }
    }

    private @Nullable VideoOption<?> findOptionById(String id) {
        for (VideoOption<?> opt : allOptions) {
            if (opt.id.equals(id)) return opt;
        }
        return null;
    }

    private static void grabShot(Minecraft mc, java.io.File dir, String name) {
        try {
            dir.mkdirs();
            net.minecraft.client.Screenshot.grab(dir, name, mc.getMainRenderTarget(), 1, msg -> {});
        } catch (RuntimeException e) {
            DX11Mod.LOGGER.warn("UI capture failed for {}", name, e);
        }
    }
}
