package com.dripps.lodserver1201.config;

import com.dripps.lodserver1201.LodServer1201;
import com.dripps.lodserver1201.util.TextUtil;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.text.MutableText;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

// single config file shared by both sides (one file per install, not per side) - a dedicated
// server ignores the "client" section entirely, and a client only ever reads/writes "client".
// harmless either way since each side only touches the fields it understands.
public class LodServerConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "voxylodserver.json";

    public int lodStreamRadius = 256;
    public int maxSectionsPerTickPerPlayer = 100;
    public boolean generateOnChunkLoad = true;
    public int tickInterval = 5;
    public int workerThreads = 3;
    public boolean dirtyTrackingEnabled = true;
    public int dirtyTrackingInterval = 40;
    // how often (in seconds) the periodic Status log line is checked - it only actually
    // prints if the generated-section count or storage size changed since the last one
    public int debugStatusIntervalSeconds = 300;
    // how often (in seconds, minimum 1) the "generated"/"sent" Debug log lines are allowed to
    // print at most - each accumulates a count and prints one summary per interval instead of
    // one line per event
    public int debugLogThrottleSeconds = 5;
    // see com.dripps.lodserver1201.util.DebugLevel for what each number shows
    public int debugLevel = 0;

    public ClientSection client = new ClientSection();

    public static LodServerConfig load() {
        Path configPath = FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
        if (Files.exists(configPath)) {
            try {
                String json = Files.readString(configPath);
                LodServerConfig config = GSON.fromJson(json, LodServerConfig.class);
                if (config != null) {
                    config.sanitize();
                    config.save();
                    return config;
                }
            } catch (Exception e) {
                LodServer1201.LOGGER.warn("failed to load config, using defaults", e);
            }
        }
        LodServerConfig config = new LodServerConfig();
        config.save();
        return config;
    }

    public void save() {
        Path configPath = FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
        try {
            Files.createDirectories(configPath.getParent());
            Files.writeString(configPath, GSON.toJson(this));
        } catch (IOException e) {
            LodServer1201.LOGGER.warn("failed to save config", e);
        }
    }

    private void sanitize() {
        if (client == null) {
            client = new ClientSection();
        } else {
            client.sanitize();
        }
    }

    public MutableText describe() {
        return TextUtil.joinLines(
                TextUtil.line("lodStreamRadius", lodStreamRadius),
                TextUtil.line("maxSectionsPerTickPerPlayer", maxSectionsPerTickPerPlayer),
                TextUtil.line("generateOnChunkLoad", generateOnChunkLoad),
                TextUtil.line("tickInterval", tickInterval),
                TextUtil.line("workerThreads", workerThreads),
                TextUtil.line("dirtyTrackingEnabled", dirtyTrackingEnabled),
                TextUtil.line("dirtyTrackingInterval", dirtyTrackingInterval),
                TextUtil.line("debugStatusIntervalSeconds", debugStatusIntervalSeconds),
                TextUtil.line("debugLogThrottleSeconds", debugLogThrottleSeconds),
                TextUtil.line("debugLevel", debugLevel)
        );
    }

    public static class ClientSection {
        // see com.dripps.lodserver1201.util.DebugLevel for what each number shows
        public int debugLevel = 0;
        // how often (in seconds, minimum 1) the "received" Debug log line is allowed to print
        // at most - accumulates a count and prints one summary per interval instead of one
        // line per packet
        public int debugLogThrottleSeconds = 5;
        public Preferences defaults = new Preferences();
        public Map<String, Preferences> serverProfiles = new LinkedHashMap<>();

        public Preferences getPreferencesForServer(String serverKey) {
            if (serverKey == null) {
                return defaults.copy();
            }

            Preferences profile = serverProfiles.get(normalizeServerKey(serverKey));
            if (profile == null) {
                return defaults.copy();
            }

            return profile.copy();
        }

        public void savePreferencesForServer(String serverKey, Preferences preferences, Runnable onSave) {
            String normalizedKey = normalizeServerKey(serverKey);
            if (normalizedKey == null || preferences == null) {
                return;
            }

            Preferences stored = preferences.copy();
            stored.sanitize();
            serverProfiles.put(normalizedKey, stored);
            onSave.run();
        }

        void sanitize() {
            if (defaults == null) {
                defaults = new Preferences();
            } else {
                defaults.sanitize();
            }

            if (serverProfiles == null) {
                serverProfiles = new LinkedHashMap<>();
                return;
            }

            Map<String, Preferences> sanitizedProfiles = new LinkedHashMap<>();
            for (Map.Entry<String, Preferences> entry : serverProfiles.entrySet()) {
                String normalizedKey = normalizeServerKey(entry.getKey());
                if (normalizedKey == null) {
                    continue;
                }

                Preferences preferences = entry.getValue();
                if (preferences == null) {
                    preferences = new Preferences();
                } else {
                    preferences.sanitize();
                }

                sanitizedProfiles.put(normalizedKey, preferences);
            }

            serverProfiles = sanitizedProfiles;
        }

        private static String normalizeServerKey(String serverKey) {
            if (serverKey == null) {
                return null;
            }

            String normalized = serverKey.trim().toLowerCase(Locale.ROOT);
            if (normalized.isEmpty()) {
                return null;
            }

            return normalized;
        }
    }

    public static class Preferences {
        public boolean enabled = true;
        // when false (default), the stream radius automatically follows Voxy's own
        // configured view distance; when true, preferredRadius below is used instead
        public boolean overrideViewDistance = false;
        public int preferredRadius = 0;
        public int preferredMaxSections = 0;

        public Preferences copy() {
            Preferences copy = new Preferences();
            copy.enabled = enabled;
            copy.overrideViewDistance = overrideViewDistance;
            copy.preferredRadius = preferredRadius;
            copy.preferredMaxSections = preferredMaxSections;
            return copy;
        }

        public void sanitize() {
            if (preferredRadius < 0) {
                preferredRadius = 0;
            }
            if (preferredMaxSections < 0) {
                preferredMaxSections = 0;
            }
        }

        public MutableText describe() {
            return TextUtil.joinLines(
                    TextUtil.line("enabled", enabled),
                    TextUtil.line("overrideViewDistance", overrideViewDistance),
                    TextUtil.line("preferredRadius", preferredRadius),
                    TextUtil.line("preferredMaxSections", preferredMaxSections)
            );
        }
    }
}
