package dev.dx11mod;

import dev.dx11mod.d3d.D3D11;
import dev.dx11mod.d3d.FFI;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.lwjgl.system.MemoryUtil.*;

public final class Compatibility {
    private static final List<String> RENDERER_MODS = List.of(
            "sodium", "embeddium", "iris", "oculus", "vulkanmod", "voxy", "nvidium",
            "optifabric", "canvas", "immersive_portals");
    private static final List<String> TRUSTED_PREFIXES = List.of("fabric-", "fabric_", "dx11mod", "minecraft", "java", "fabricloader", "mixinextras");
    private static final java.util.Set<String> VERIFIED_D3D11_SAFE = java.util.Set.of(
            "error_notifier",
            "polytone",
            "resourcify",
            "resourcefullib",
            "asyncparticles",
            "fpsreducer",
            "gpu_booster", "toadlib",
            "dark-loading-screen",
            "midnightcontrols",
            "cpm",
            "elementa", "universalcraft",
            "odin",
            "skyblockaddons",
            "ears",
            "morecosmetics",
            "grassiergrass",
            "customglint",
            "e33chat", "talium", "bura", "rinku",
            "fancymenu",
            "journeymap",
            "worldeditcui",
            "xaerolib", "xaerominimap", "xaeroworldmap",
            "distanthorizons"
    );
    private static final boolean DISTANT_HORIZONS_LOADED = FabricLoader.getInstance().isModLoaded("distanthorizons");

    public static boolean hasDistantHorizons() {
        return DISTANT_HORIZONS_LOADED;
    }
    private static final byte[] GL_REFERENCE = "org/lwjgl/opengl/GL".getBytes(StandardCharsets.US_ASCII);

    private Compatibility() {}

    public static boolean hasIncompatibleRendererMod() {
        for (String id : RENDERER_MODS) {
            if (FabricLoader.getInstance().isModLoaded(id)) return true;
        }
        return false;
    }

    static @Nullable String hardOpenGlReason() {
        for (String id : RENDERER_MODS) {
            if (FabricLoader.getInstance().isModLoaded(id)) return "the renderer mod '" + id + "' is installed";
        }
        if (!d3d11Available()) return "no Direct3D 11 (feature level 11_0) device could be created";
        return null;
    }

    static @Nullable String directGlMods(Path configDir) {
        return scanDirectGl(configDir);
    }

    private static @Nullable String scanDirectGl(Path configDir) {
        List<ModContainer> mods = new ArrayList<>(FabricLoader.getInstance().getAllMods());
        mods.sort(Comparator.comparing(m -> m.getMetadata().getId()));
        StringBuilder key = new StringBuilder();
        for (ModContainer mod : mods) key.append(mod.getMetadata().getId()).append('@').append(mod.getMetadata().getVersion().getFriendlyString()).append(';');
        String cacheKey = "v3:" + Integer.toHexString(key.toString().hashCode()) + ":" + key.length();
        Path cache = configDir.resolve("dx11mod-compat.cache");
        try {
            if (Files.isRegularFile(cache)) {
                List<String> lines = Files.readAllLines(cache, StandardCharsets.UTF_8);
                if (lines.size() >= 2 && lines.get(0).equals(cacheKey)) {
                    return lines.get(1).isEmpty() ? null : lines.get(1);
                }
            }
        } catch (IOException ignored) {
        }
        List<String> offenders = new ArrayList<>();
        for (ModContainer mod : mods) {
            String id = mod.getMetadata().getId();
            if (TRUSTED_PREFIXES.stream().anyMatch(id::startsWith) || VERIFIED_D3D11_SAFE.contains(id) || "builtin".equals(mod.getMetadata().getType())) continue;
            for (Path root : mod.getRootPaths()) {
                if (referencesGl(root)) {
                    offenders.add(id);
                    break;
                }
            }
        }
        String result = offenders.isEmpty() ? null : String.join(", ", offenders);
        try {
            Files.writeString(cache, cacheKey + "\n" + (result == null ? "" : result) + "\n", StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
        return result;
    }

    private static boolean uiOnly(Path file) {
        String path = file.toString().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        return path.contains("/gui/") || path.contains("/screen") || path.contains("/config");
    }

    private static boolean referencesGl(Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            boolean[] uiHit = {false};
            boolean hit = files.filter(p -> p.toString().endsWith(".class")).filter(Compatibility::classReferencesGl).anyMatch(p -> {
                if (!uiOnly(p)) return true;
                if (!uiHit[0]) DX11Mod.LOGGER.warn("DX11Mod: {} calls OpenGL in a GUI class ({}); that screen may not work with Direct3D 11", root, p);
                uiHit[0] = true;
                return false;
            });
            return hit;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static boolean classReferencesGl(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] bytes = in.readAllBytes();
            outer:
            for (int i = 0; i + GL_REFERENCE.length <= bytes.length; i++) {
                for (int j = 0; j < GL_REFERENCE.length; j++) {
                    if (bytes[i + j] != GL_REFERENCE[j]) continue outer;
                }
                return true;
            }
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    static boolean d3d11Available() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long create = D3D11.fn("D3D11CreateDevice");
            java.nio.IntBuffer levels = stack.ints(0xb100, 0xb000);
            PointerBuffer device = stack.callocPointer(1), context = stack.callocPointer(1);
            java.nio.IntBuffer level = stack.callocInt(1);
            int hr = (int) FFI.call(create, "ipipipiippp", NULL, 1, NULL, 0x20, memAddress(levels), 2, 7,
                    memAddress(device), memAddress(level), memAddress(context));
            D3D11.release(context.get(0));
            D3D11.release(device.get(0));
            return hr >= 0;
        } catch (Throwable t) {
            return false;
        }
    }
}
