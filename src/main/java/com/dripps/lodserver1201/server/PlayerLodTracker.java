package com.dripps.lodserver1201.server;

import com.dripps.lodserver1201.util.PacketStatsTracker;
import com.dripps.lodserver1201.util.RateLimitedCounter;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import me.cortex.voxy.common.world.WorldEngine;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

import java.util.HashMap;
import java.util.Map;

public class PlayerLodTracker {
    public static final long NO_SECTION_KEY = -1L;

    // refreshed per session via resetForNewSession(), so "total" naturally means
    // "since this player last joined" for /lodserver status <player>
    private volatile PacketStatsTracker sentStats = new PacketStatsTracker();

    // throttles the "sent N LOD section(s) to <player>" debug log line (both the bulk-scan
    // and dirty-update paths feed into this same counter) to at most one summary line every 5s
    private final RateLimitedCounter debugSentLogThrottle = new RateLimitedCounter();

    private final Map<Identifier, Long2IntOpenHashMap> sentByDimension = new HashMap<>();
    private final Map<Identifier, Integer> dimEpochs = new HashMap<>();
    private volatile Identifier lastDimension;
    private volatile boolean stateDirty = false;

    private volatile boolean ready = false;
    private int lastChunkX;
    private int lastChunkZ;

    private volatile boolean lodEnabled = true;
    private volatile int preferredRadius = -1;
    private volatile int preferredMaxSections = -1;
    // reported by the client's own LOD_PREFERENCES packet - "unknown" until that first arrives
    private volatile String clientVersion = "unknown";

    private int scanCenterSecX;
    private int scanCenterSecZ;
    private int scanRadiusSections = -1;
    private int scanMinSectionY;
    private int scanMaxSectionY;
    private int scanCursorDist;
    private int scanCursorDx;
    private int scanCursorDz;
    private int scanCursorY;
    private boolean scanGeometryInitialized;
    private boolean scanCursorInitialized;
    private boolean scanExhausted;
    private long nextFullRescanTick;

    public PlayerLodTracker() {
    }

    public boolean isReady() {
        return ready;
    }

    public PacketStatsTracker getSentStats() {
        return sentStats;
    }

    public RateLimitedCounter getDebugSentLogThrottle() {
        return debugSentLogThrottle;
    }

    public void setReady(boolean ready) {
        this.ready = ready;
    }

    public boolean isStateDirty() {
        return stateDirty;
    }

    public Identifier getLastDimension() {
        return lastDimension;
    }

    public synchronized boolean hasSent(Identifier dim, long sectionKey, int version) {
        Long2IntOpenHashMap map = sentByDimension.get(dim);
        return map != null && map.get(sectionKey) == version;
    }

    public synchronized void markSent(Identifier dim, long sectionKey, int version, int dimEpoch) {
        Long2IntOpenHashMap map = sentByDimension.computeIfAbsent(dim, k -> newSectionMap());
        Integer prevEpoch = dimEpochs.put(dim, dimEpoch);
        int prevVersion = map.put(sectionKey, version);
        if (prevVersion != version || prevEpoch == null || prevEpoch != dimEpoch) {
            stateDirty = true;
        }
    }

    public synchronized void unmarkSentIfVersion(Identifier dim, long sectionKey, int expectedVersion) {
        Long2IntOpenHashMap map = sentByDimension.get(dim);
        if (map == null) {
            return;
        }
        if (map.get(sectionKey) == expectedVersion) {
            map.remove(sectionKey);
            stateDirty = true;
        }
    }

    public synchronized void resetScanState() {
        resetScanStateLocked();
    }

    public synchronized void resetForNewSession() {
        this.sentStats = new PacketStatsTracker();
        this.ready = false;
        resetScanStateLocked();
    }

    public synchronized int resetDimension(Identifier dim, int newEpoch) {
        Long2IntOpenHashMap removed = sentByDimension.remove(dim);
        int count = removed == null ? 0 : removed.size();
        Integer prevEpoch = dimEpochs.put(dim, newEpoch);
        resetScanStateLocked();
        if (count > 0 || prevEpoch == null || prevEpoch != newEpoch) {
            stateDirty = true;
        }
        return count;
    }

    public synchronized int resetAll() {
        int total = getTrackedSectionCount();
        boolean hadEpochs = !dimEpochs.isEmpty();
        sentByDimension.clear();
        dimEpochs.clear();
        resetScanStateLocked();
        if (total > 0 || hadEpochs) {
            stateDirty = true;
        }
        return total;
    }

    public synchronized void loadPersistedState(
            Map<Identifier, LodSyncStateStore.PlayerDimensionState> loaded,
            Map<Identifier, Integer> currentDimEpochs
    ) {
        sentByDimension.clear();
        dimEpochs.clear();
        for (var entry : loaded.entrySet()) {
            Identifier dim = entry.getKey();
            LodSyncStateStore.PlayerDimensionState dimState = entry.getValue();
            int currentEpoch = currentDimEpochs.getOrDefault(dim, 0);
            if (dimState.importEpoch() != currentEpoch) {
                continue;
            }
            Long2IntOpenHashMap copy = newSectionMap(dimState.sentVersions().size());
            copy.putAll(dimState.sentVersions());
            sentByDimension.put(dim, copy);
            dimEpochs.put(dim, currentEpoch);
        }
        stateDirty = false;
    }

    public synchronized Map<Identifier, LodSyncStateStore.PlayerDimensionState> snapshotForSave() {
        Map<Identifier, LodSyncStateStore.PlayerDimensionState> snapshot = new HashMap<>(sentByDimension.size());
        for (var entry : sentByDimension.entrySet()) {
            Identifier dim = entry.getKey();
            Long2IntOpenHashMap copy = newSectionMap(entry.getValue().size());
            copy.putAll(entry.getValue());
            snapshot.put(dim, new LodSyncStateStore.PlayerDimensionState(dimEpochs.getOrDefault(dim, 0), copy));
        }
        stateDirty = false;
        return snapshot;
    }

    public synchronized int getTrackedSectionCount() {
        int total = 0;
        for (Long2IntOpenHashMap map : sentByDimension.values()) {
            total += map.size();
        }
        return total;
    }

    private static Long2IntOpenHashMap newSectionMap() {
        Long2IntOpenHashMap map = new Long2IntOpenHashMap();
        map.defaultReturnValue(-1);
        return map;
    }

    private static Long2IntOpenHashMap newSectionMap(int expected) {
        Long2IntOpenHashMap map = new Long2IntOpenHashMap(Math.max(16, expected));
        map.defaultReturnValue(-1);
        return map;
    }

    public int getLastChunkX() {
        return lastChunkX;
    }

    public int getLastChunkZ() {
        return lastChunkZ;
    }

    public void updatePosition(ServerPlayerEntity player) {
        this.lastChunkX = player.getBlockX() >> 4;
        this.lastChunkZ = player.getBlockZ() >> 4;
        this.lastDimension = player.getServerWorld().getRegistryKey().getValue();
    }

    public synchronized boolean prepareScan(int centerSecX, int centerSecZ,
                                            int radiusSections,
                                            int minSectionY,
                                            int maxSectionY,
                                            long currentTick,
                                            long idleRescanIntervalTicks) {
        boolean geometryChanged = !scanGeometryInitialized
                || scanRadiusSections != radiusSections
                || scanMinSectionY != minSectionY
                || scanMaxSectionY != maxSectionY;

        boolean centerChanged = !scanGeometryInitialized
                || scanCenterSecX != centerSecX
                || scanCenterSecZ != centerSecZ;

        scanCenterSecX = centerSecX;
        scanCenterSecZ = centerSecZ;
        scanRadiusSections = radiusSections;
        scanMinSectionY = minSectionY;
        scanMaxSectionY = maxSectionY;
        scanGeometryInitialized = true;

        if (maxSectionY <= minSectionY) {
            markScanExhaustedLocked(currentTick, idleRescanIntervalTicks);
            return false;
        }

        if (geometryChanged || centerChanged) {
            resetScanCursorLocked();
            scanExhausted = false;
        }

        if (scanExhausted) {
            if (currentTick < nextFullRescanTick) {
                return false;
            }
            resetScanCursorLocked();
            scanExhausted = false;
        }

        if (!scanCursorInitialized) {
            resetScanCursorLocked();
        }

        return true;
    }

    public synchronized long nextSectionKeyToScan(long currentTick, long idleRescanIntervalTicks) {
        if (scanExhausted || !scanGeometryInitialized) {
            return NO_SECTION_KEY;
        }

        if (!scanCursorInitialized) {
            if (scanCursorDist > scanRadiusSections || scanMaxSectionY <= scanMinSectionY) {
                markScanExhaustedLocked(currentTick, idleRescanIntervalTicks);
                return NO_SECTION_KEY;
            }
            resetScanCursorLocked();
        }

        if (scanCursorDist > scanRadiusSections || scanMaxSectionY <= scanMinSectionY) {
            markScanExhaustedLocked(currentTick, idleRescanIntervalTicks);
            return NO_SECTION_KEY;
        }

        long sectionKey = WorldEngine.getWorldSectionId(
                0,
                scanCenterSecX + scanCursorDx,
                scanCursorY,
                scanCenterSecZ + scanCursorDz
        );

        advanceScanCursorLocked();
        return sectionKey;
    }

    public boolean isLodEnabled() {
        return lodEnabled;
    }

    public void setLodEnabled(boolean enabled) {
        this.lodEnabled = enabled;
    }

    public void setPreferredRadius(int radius) {
        this.preferredRadius = radius;
    }

    public void setPreferredMaxSections(int maxSections) {
        this.preferredMaxSections = maxSections;
    }

    public String getClientVersion() {
        return clientVersion;
    }

    public void setClientVersion(String clientVersion) {
        this.clientVersion = clientVersion;
    }

    public int getEffectiveRadius(int serverMax) {
        return (preferredRadius <= 0) ? serverMax : Math.min(preferredRadius, serverMax);
    }

    public int getEffectiveMaxSections(int serverMax) {
        return (preferredMaxSections <= 0) ? serverMax : Math.min(preferredMaxSections, serverMax);
    }

    private void resetScanStateLocked() {
        scanGeometryInitialized = false;
        scanExhausted = false;
        nextFullRescanTick = 0L;
        resetScanCursorLocked();
    }

    private void resetScanCursorLocked() {
        scanCursorDist = 0;
        scanCursorDx = 0;
        scanCursorDz = 0;
        scanCursorY = scanMinSectionY;
        scanCursorInitialized = true;
    }

    private void advanceScanCursorLocked() {
        scanCursorY++;
        if (scanCursorY < scanMaxSectionY) {
            return;
        }

        advanceScanColumnLocked();
    }

    private void advanceScanColumnLocked() {
        if (scanCursorDist == 0) {
            scanCursorDist = 1;
            if (scanCursorDist > scanRadiusSections) {
                scanCursorInitialized = false;
                return;
            }

            scanCursorDx = -scanCursorDist;
            scanCursorDz = -scanCursorDist;
            scanCursorY = scanMinSectionY;
            return;
        }

        while (true) {
            scanCursorDz++;
            while (scanCursorDx <= scanCursorDist) {
                while (scanCursorDz <= scanCursorDist) {
                    if (Math.abs(scanCursorDx) == scanCursorDist || Math.abs(scanCursorDz) == scanCursorDist) {
                        scanCursorY = scanMinSectionY;
                        return;
                    }
                    scanCursorDz++;
                }
                scanCursorDx++;
                scanCursorDz = -scanCursorDist;
            }

            scanCursorDist++;
            if (scanCursorDist > scanRadiusSections) {
                scanCursorInitialized = false;
                return;
            }

            scanCursorDx = -scanCursorDist;
            scanCursorDz = -scanCursorDist;
            scanCursorY = scanMinSectionY;
            return;
        }
    }

    private void markScanExhaustedLocked(long currentTick, long idleRescanIntervalTicks) {
        scanExhausted = true;
        scanCursorInitialized = false;
        nextFullRescanTick = currentTick + idleRescanIntervalTicks;
    }
}
