package dev.dx11mod.api;

import dev.dx11mod.DX11Mod;
import dev.dx11mod.DX11Renderer;
import dev.dx11mod.backend.D3D11Device;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class Dx11ModApi {
    public static final String ENTRYPOINT_KEY = "dx11mod:shader_backend";

    private static final List<Dx11ShaderBackend> BACKENDS = new CopyOnWriteArrayList<>();
    private static final List<String> LANG_NAMESPACES = new CopyOnWriteArrayList<>(List.of("dx11mod"));
    private static volatile boolean entrypointsLoaded;
    private static volatile @Nullable Dx11ShaderBackend active;
    private static volatile @Nullable Dx11BlockIdProvider blockIds;

    private Dx11ModApi() {}

    public static void discoverEntrypoints() {
        if (entrypointsLoaded) return;
        synchronized (Dx11ModApi.class) {
            if (entrypointsLoaded) return;
            entrypointsLoaded = true;
            for (EntrypointContainer<Dx11ShaderBackend> container : FabricLoader.getInstance()
                    .getEntrypointContainers(ENTRYPOINT_KEY, Dx11ShaderBackend.class)) {
                try {
                    registerBackend(container.getEntrypoint());
                } catch (Throwable t) {
                    DX11Mod.LOGGER.error("Failed to initialize shader backend entrypoint from {}",
                            container.getProvider().getMetadata().getId(), t);
                }
            }
        }
    }

    public static void registerBackend(Dx11ShaderBackend backend) {
        if (backend == null) return;
        for (Dx11ShaderBackend existing : BACKENDS) {
            if (existing.id().equals(backend.id())) return;
        }
        BACKENDS.add(backend);
        if (active == null) {
            active = backend;
            blockIds = backend.blockIdProvider();
        }
        D3D11Device device = D3D11Device.active();
        if (device != null) {
            backend.onDeviceReady(device.gpuBridge());
        }
        DX11Mod.detail("[api] Registered shader backend: {} ({})", backend.displayName(), backend.id());
    }

    public static List<Dx11ShaderBackend> backends() {
        discoverEntrypoints();
        return Collections.unmodifiableList(BACKENDS);
    }

    public static boolean hasBackend() {
        return settingsBackend() != null;
    }

    public static @Nullable Dx11ShaderBackend settingsBackend() {
        discoverEntrypoints();
        Dx11ShaderBackend b = active;
        return b != null ? b : BACKENDS.isEmpty() ? null : BACKENDS.getFirst();
    }

    public static @Nullable Dx11ShaderBackend activeBackend() {
        discoverEntrypoints();
        return active;
    }

    public static void setActiveBackend(@Nullable Dx11ShaderBackend backend) {
        active = backend;
        blockIds = backend != null ? backend.blockIdProvider() : null;
    }

    public static @Nullable Dx11Gpu activeGpu() {
        D3D11Device device = D3D11Device.active();
        return device != null ? device.gpuBridge() : null;
    }

    public static void refreshBlockIds() {
        Dx11ShaderBackend b = active;
        blockIds = b != null ? b.blockIdProvider() : null;
    }

    public static @Nullable Dx11BlockIdProvider blockIdProvider() {
        return blockIds;
    }

    public static void registerLangNamespace(String namespace) {
        if (namespace != null && !namespace.isBlank() && !LANG_NAMESPACES.contains(namespace)) {
            LANG_NAMESPACES.add(namespace);
        }
    }

    public static List<String> langNamespaces() {
        return Collections.unmodifiableList(LANG_NAMESPACES);
    }

    public static KeyMapping[] allAddonKeyMappings() {
        discoverEntrypoints();
        List<KeyMapping> all = new ArrayList<>();
        for (Dx11ShaderBackend b : BACKENDS) {
            all.addAll(b.keyMappings());
        }
        return all.toArray(new KeyMapping[0]);
    }

    public static void handleKeybinds(Minecraft mc) {
        Dx11ShaderBackend b = active;
        if (b != null) b.handleKeybinds(mc);
    }

    public static void reloadShaders() {
        D3D11Device device = D3D11Device.active();
        if (device == null) return;
        boolean hadIds = blockIds != null;
        Dx11ShaderBackend b = active;
        if (b != null) b.reload();
        refreshBlockIds();
        device.invalidateEncoderState();
        Minecraft mc = Minecraft.getInstance();
        if ((hadIds || blockIds != null) && mc.level != null) {
            mc.levelRenderer.allChanged();
        }
    }

    public static void requestWorldRebuild() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null) mc.levelRenderer.allChanged();
    }

    public static boolean isDx11Active() {
        return DX11Renderer.isActive();
    }

    public static String activeGpuRenderer() {
        D3D11Device device = D3D11Device.active();
        return device != null ? device.getRenderer() : "";
    }

    public static String activeGpuVendor() {
        D3D11Device device = D3D11Device.active();
        return device != null ? device.getVendor() : "";
    }

    public static Path shaderPacksDir() {
        return FabricLoader.getInstance().getGameDir().resolve("shaderpacks");
    }

    public static String getConfig(String key, String fallback) {
        return System.getProperty("dx11mod." + key, fallback);
    }

    public static void setConfig(String key, String value) {
        System.setProperty("dx11mod." + key, value);
        DX11Mod.Config.set(key, value);
    }
}
