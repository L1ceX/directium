package dev.dx11mod;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public final class DX11Mod implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("Directium");
    public static final Config CONFIG = Config.load(FabricLoader.getInstance().getConfigDir().resolve("dx11mod.properties"));

    public static void detail(String message, Object... args) {
        if (Boolean.getBoolean("dx11mod.logFps")) LOGGER.info(message, args);
    }

    @Override
    public void onInitializeClient() {
        LOGGER.info("Directium loaded (enabled={})", CONFIG.enabled);
        if (CONFIG.enabled) FrameScheduling.renderThread();
    }

    public static final class Config {
        public boolean enabled = true;
        public boolean configuredEnabled = true;
        public boolean debug = false;

        static Config load(Path path) {
            DevLog.start();
            Config config = new Config();
            Properties props = new Properties();
            boolean needsSave = false;
            if (Files.exists(path)) {
                try (Reader reader = Files.newBufferedReader(path)) {
                    props.load(reader);
                } catch (IOException e) {
                    LOGGER.warn("Could not read {}, using defaults", path, e);
                }
                if (props.getProperty("enabled") == null || props.getProperty("debug") == null) {
                    needsSave = true;
                }
            } else {
                props.setProperty("pulled", "true");
                props.setProperty("visBuffer", "true");
                needsSave = true;
            }
            config.configuredEnabled = Boolean.parseBoolean(props.getProperty("enabled", String.valueOf(config.enabled)));
            config.enabled = config.configuredEnabled;
            config.debug = Boolean.parseBoolean(props.getProperty("debug", String.valueOf(config.debug)));
            for (String key : props.stringPropertyNames()) {
                if (key.equals("enabled") || key.equals("debug")) continue;
                String property = "dx11mod." + key;
                if (System.getProperty(property) == null) System.setProperty(property, props.getProperty(key).trim());
            }

            if (needsSave) {
                props.setProperty("enabled", String.valueOf(config.configuredEnabled));
                props.setProperty("debug", String.valueOf(config.debug));
                store(path, props);
            }
            String override = System.getProperty("dx11mod.enabled");
            if (override != null) config.enabled = Boolean.parseBoolean(override);
            if (config.enabled) {
                String hardReason = Compatibility.hardOpenGlReason();
                if (hardReason != null) {
                    LOGGER.warn("Directium: {}; using OpenGL for this launch", hardReason);
                    config.enabled = false;
                } else {
                    String glMods = Compatibility.directGlMods(path.getParent());
                    if (glMods != null) {
                        String prop = System.getProperty("dx11mod.glFallback");
                        boolean fallback = "on".equalsIgnoreCase(prop) || "true".equalsIgnoreCase(prop);
                        if (fallback) {
                            LOGGER.warn("Directium: mods call OpenGL directly: {}; glFallback=on, using OpenGL for this launch", glMods);
                            config.enabled = false;
                        } else {
                            detail("Directium: mods referencing OpenGL ({}) will run on Direct3D 11 via GL-shim (set glFallback=on to prefer OpenGL)", glMods);
                        }
                    }
                }
            }
            return config;
        }

        public static void set(String key, String value) {
            if ("enabled".equals(key)) {
                CONFIG.configuredEnabled = Boolean.parseBoolean(value);
            } else if (!"debug".equals(key)) {
                System.setProperty("dx11mod." + key, value);
            }
            Path path = FabricLoader.getInstance().getConfigDir().resolve("dx11mod.properties");
            Properties props = new Properties();
            if (Files.exists(path)) {
                try (Reader reader = Files.newBufferedReader(path)) {
                    props.load(reader);
                } catch (IOException e) {
                    LOGGER.warn("Could not read {}", path, e);
                    return;
                }
            }
            props.setProperty(key, value);
            store(path, props);
        }

        private static void store(Path path, Properties props) {
            try (Writer writer = Files.newBufferedWriter(path)) {
                props.store(writer, "Directium configuration (managed via Video Settings; any key maps to -Ddx11mod.<key>)");
            } catch (IOException e) {
                LOGGER.warn("Could not write {}", path, e);
            }
        }
    }
}
