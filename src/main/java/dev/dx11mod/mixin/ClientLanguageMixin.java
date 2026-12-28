package dev.dx11mod.mixin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.locale.Language;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Mixin(ClientLanguage.class)
public abstract class ClientLanguageMixin {
    @Shadow @Final @Mutable private Map<String, String> storage;

    @Inject(method = "loadFrom", at = @At("RETURN"))
    private static void dx11mod$loadBuiltInLang(ResourceManager resourceManager, List<String> filenames,
                                                boolean defaultRightToLeft, CallbackInfoReturnable<ClientLanguage> cir) {
        ClientLanguage lang = cir.getReturnValue();
        ClientLanguageMixin accessor = (ClientLanguageMixin) (Object) lang;
        Map<String, String> merged = new HashMap<>();
        Map<String, String> english = new HashMap<>();
        dev.dx11mod.api.Dx11ModApi.discoverEntrypoints();
        for (String ns : dev.dx11mod.api.Dx11ModApi.langNamespaces()) {
            dx11mod$loadSingleFile(ns, "en_us", english);
            JsonObject bundle = null;
            boolean bundleChecked = false;
            for (String rawCode : filenames) {
                String code = rawCode.toLowerCase(Locale.ROOT);
                if (dx11mod$loadSingleFile(ns, code, merged)) continue;
                if (!bundleChecked) {
                    bundle = dx11mod$loadLocalesBundle(ns);
                    bundleChecked = true;
                }
                if (bundle != null) {
                    dx11mod$applyFromBundle(ns, bundle, code, merged);
                }
            }
        }
        for (Map.Entry<String, String> loaded : accessor.storage.entrySet()) {
            if (!loaded.getValue().equals(english.get(loaded.getKey()))) merged.put(loaded.getKey(), loaded.getValue());
            else merged.putIfAbsent(loaded.getKey(), loaded.getValue());
        }
        accessor.storage = Map.copyOf(merged);
    }

    @Unique
    private static boolean dx11mod$loadSingleFile(String ns, String code, Map<String, String> out) {
        String path = "/assets/" + ns + "/lang/" + code + ".json";
        try (InputStream in = ClientLanguageMixin.class.getResourceAsStream(path)) {
            if (in == null) return false;
            Language.loadFromJson(in, out::put);
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    @Unique
    private static JsonObject dx11mod$loadLocalesBundle(String ns) {
        String path = "/assets/" + ns + "/lang/locales.json";
        try (InputStream in = ClientLanguageMixin.class.getResourceAsStream(path)) {
            if (in == null) return null;
            try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                JsonElement root = JsonParser.parseReader(reader);
                return root.isJsonObject() ? root.getAsJsonObject() : null;
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    @Unique
    private static void dx11mod$applyFromBundle(String ns, JsonObject bundle, String code, Map<String, String> out) {
        String resolved = code;
        if (bundle.has("aliases") && bundle.get("aliases").isJsonObject()) {
            JsonObject aliases = bundle.getAsJsonObject("aliases");
            if (aliases.has(code) && aliases.get(code).isJsonPrimitive()) {
                resolved = aliases.get(code).getAsString().toLowerCase(Locale.ROOT);
            }
        }
        if (!resolved.equals(code) && dx11mod$loadSingleFile(ns, resolved, out)) {
            return;
        }
        if (bundle.has("locales") && bundle.get("locales").isJsonObject()) {
            JsonObject locales = bundle.getAsJsonObject("locales");
            JsonElement entry = locales.get(resolved);
            if (entry != null && entry.isJsonObject()) {
                for (Map.Entry<String, JsonElement> kv : entry.getAsJsonObject().entrySet()) {
                    if (kv.getValue().isJsonPrimitive()) {
                        out.put(kv.getKey(), kv.getValue().getAsString());
                    }
                }
            }
        }
    }
}
