package com.dripps.lodserver1201.client;

import com.dripps.lodserver1201.config.LodServerConfig;
import com.dripps.lodserver1201.network.LODPreferencesPayload;
import com.dripps.lodserver1201.network.LodNetworking;
import com.dripps.lodserver1201.util.DebugLevel;
import com.dripps.lodserver1201.util.ModInfo;
import com.dripps.lodserver1201.util.PacketStatsTracker;
import com.dripps.lodserver1201.util.TextUtil;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.text.MutableText;

import java.util.Locale;

public class ClientLodSettings {
    private static LodServerConfig CONFIG = LodServerConfig.load();

    private static int serverMaxRadius = -1;
    private static int serverMaxSections = -1;

    private static String activeServerKey;
    private static LodServerConfig.Preferences activePreferences = CONFIG.client.getPreferencesForServer(null);

    // true only once the server has actually responded to LOD_READY with its settings -
    // stronger evidence of a working mod-to-mod connection than just "joined a world"
    private static boolean ready = false;

    // reset on every fresh connection, so "total" naturally means "since joining this server"
    private static PacketStatsTracker receivedStats = new PacketStatsTracker();

    public static void prepareForCurrentConnection() {
        serverMaxRadius = -1;
        serverMaxSections = -1;
        activeServerKey = resolveCurrentServerKey();
        activePreferences = CONFIG.client.getPreferencesForServer(activeServerKey);
        receivedStats = new PacketStatsTracker();
        ready = false;
    }

    public static void applyServerSettings(int maxRadius, int maxSections) {
        serverMaxRadius = maxRadius;
        serverMaxSections = maxSections;
        ready = true;
        sendPreferences();
    }

    public static void reset() {
        serverMaxRadius = -1;
        serverMaxSections = -1;
        activeServerKey = null;
        activePreferences = CONFIG.client.getPreferencesForServer(null);
        ready = false;
    }

    public static boolean hasActiveServerProfile() {
        return activeServerKey != null;
    }

    public static boolean isConnected() {
        return ready;
    }

    public static boolean isEnabled() {
        return activePreferences.enabled;
    }

    public static int getServerMaxRadius() {
        return serverMaxRadius;
    }

    public static int getServerMaxSections() {
        return serverMaxSections;
    }

    public static int getPreferredRadius() {
        return activePreferences.preferredRadius;
    }

    public static boolean isOverrideViewDistance() {
        return activePreferences.overrideViewDistance;
    }

    public static void setOverrideViewDistance(boolean value) {
        activePreferences.overrideViewDistance = value;
    }

    // resolves what actually gets sent to the server: the manual slider value if the
    // override toggle is on, otherwise voxy's own configured view distance if we can read
    // it, otherwise 0 (server decides).
    public static int getEffectivePreferredRadius() {
        if (activePreferences.overrideViewDistance) {
            return activePreferences.preferredRadius;
        }
        Integer fromVoxy = radiusFromVoxyViewDistance();
        return fromVoxy != null ? fromVoxy : 0;
    }

    // voxy's own lang file labels this field "Render distance of voxy in chunks" - it's
    // already in the same chunk-radius unit we use, no conversion needed. wrapped defensively
    // since this reaches into another mod's internals directly rather than a stable API.
    private static Integer radiusFromVoxyViewDistance() {
        try {
            var voxyConfig = me.cortex.voxy.client.config.VoxyConfig.CONFIG;
            if (voxyConfig == null) return null;
            float sectionRenderDistance = voxyConfig.sectionRenderDistance;
            if (sectionRenderDistance <= 0) return null;
            return Math.round(sectionRenderDistance);
        } catch (Throwable t) {
            return null;
        }
    }

    public static int getPreferredMaxSections() {
        return activePreferences.preferredMaxSections;
    }

    public static void setEnabled(boolean value) {
        activePreferences.enabled = value;
    }

    public static void setPreferredRadius(int radius) {
        activePreferences.preferredRadius = Math.max(0, radius);
    }

    public static void setPreferredMaxSections(int maxSections) {
        activePreferences.preferredMaxSections = Math.max(0, maxSections);
    }

    public static int getDebugLevel() {
        return CONFIG.client.debugLevel;
    }

    public static boolean isDebugLevelAtLeast(DebugLevel level) {
        return CONFIG.client.debugLevel >= level.level;
    }

    public static void setDebugLevel(int level) {
        CONFIG.client.debugLevel = DebugLevel.clamp(level);
        CONFIG.save();
    }

    public static long getDebugLogThrottleMillis() {
        return Math.max(1, CONFIG.client.debugLogThrottleSeconds) * 1000L;
    }

    public static PacketStatsTracker getReceivedStats() {
        return receivedStats;
    }

    // best-effort formatted disk usage of voxy's own client-side ".voxy/saves" cache folder
    // (all servers combined - voxy doesn't expose a stable way to isolate just the current one)
    public static String getFormattedStorageUsed() {
        try {
            java.nio.file.Path path = MinecraftClient.getInstance().runDirectory.toPath().resolve(".voxy").resolve("saves");
            try (var stream = java.nio.file.Files.walk(path)) {
                long bytes = stream
                        .filter(java.nio.file.Files::isRegularFile)
                        .mapToLong(p -> {
                            try {
                                return java.nio.file.Files.size(p);
                            } catch (java.io.IOException e) {
                                return 0L;
                            }
                        })
                        .sum();
                return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
            }
        } catch (Exception e) {
            return "unknown";
        }
    }

    public static MutableText describeConfig() {
        return TextUtil.joinLines(
                TextUtil.line("debugLevel", CONFIG.client.debugLevel),
                TextUtil.line("debugLogThrottleSeconds", CONFIG.client.debugLogThrottleSeconds),
                activePreferences.describe()
        );
    }

    // re-reads the shared config file from disk and applies it: replaces the loaded config
    // object, refreshes this connection's active preferences, and (if connected) re-sends
    // preferences to the server so a manual edit takes effect without reconnecting
    public static String reloadConfig() {
        CONFIG = LodServerConfig.load();
        activePreferences = CONFIG.client.getPreferencesForServer(activeServerKey);
        if (hasActiveServerProfile()) {
            sendPreferences();
        }
        return "config reloaded: debugLevel=" + CONFIG.client.debugLevel
                + ", enabled=" + activePreferences.enabled
                + ", overrideViewDistance=" + activePreferences.overrideViewDistance
                + ", preferredRadius=" + activePreferences.preferredRadius
                + ", preferredMaxSections=" + activePreferences.preferredMaxSections;
    }

    public static void saveAndSendPreferences() {
        saveActiveProfile();
        sendPreferences();
    }

    public static void sendPreferences() {
        if (MinecraftClient.getInstance().getNetworkHandler() == null) {
            return;
        }

        PacketByteBuf buf = PacketByteBufs.create();
        LODPreferencesPayload.write(buf, new LODPreferencesPayload(
                activePreferences.enabled,
                getEffectivePreferredRadius(),
                activePreferences.preferredMaxSections,
                ModInfo.getVersion()));
        ClientPlayNetworking.send(LodNetworking.LOD_PREFERENCES, buf);
    }

    private static void saveActiveProfile() {
        if (activeServerKey == null) {
            return;
        }

        CONFIG.client.savePreferencesForServer(activeServerKey, activePreferences, CONFIG::save);
    }

    private static String resolveCurrentServerKey() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.isIntegratedServerRunning()) {
            return null;
        }

        ServerInfo currentServer = client.getCurrentServerEntry();
        if (currentServer == null || currentServer.isLocal() || currentServer.address == null || currentServer.address.isBlank()) {
            return null;
        }

        ServerAddress address = ServerAddress.parse(currentServer.address);
        String host = address.getAddress();
        if (host == null || host.isBlank()) {
            return null;
        }

        return host.toLowerCase(Locale.ROOT) + ":" + address.getPort();
    }
}
