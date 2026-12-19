package com.dripps.lodserver1201.server;

import com.dripps.lodserver1201.LodServer1201;
import com.dripps.lodserver1201.config.LodServerConfig;
import com.dripps.lodserver1201.network.LODBulkPayload;
import com.dripps.lodserver1201.network.LODClearPayload;
import com.dripps.lodserver1201.network.LODPreferencesPayload;
import com.dripps.lodserver1201.network.LODReadyPayload;
import com.dripps.lodserver1201.network.LODSectionPayload;
import com.dripps.lodserver1201.network.LODServerSettingsPayload;
import com.dripps.lodserver1201.network.LodNetworking;
import com.dripps.lodserver1201.network.PreSerializedLodPayload;
import com.dripps.lodserver1201.util.DebugLevel;
import com.dripps.lodserver1201.util.IdRemapper;
import com.dripps.lodserver1201.util.ModInfo;
import com.dripps.lodserver1201.util.PacketStatsTracker;
import com.dripps.lodserver1201.util.RateLimitedCounter;
import com.dripps.lodserver1201.util.TextUtil;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ShortOpenHashMap;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldSection;
import me.cortex.voxy.common.world.other.Mapper;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.world.biome.Biome;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class LodStreamingService {
    private static final long IDLE_SCAN_RESTART_TICKS = 100L;
    private static final long INITIAL_LOAD_GRACE_TICKS = 20L;
    private static final int INITIAL_LOAD_MIN_CHUNKS_AT_DEADLINE = 3;
    private static final int MAX_DIRTY_SECTIONS_PER_DRAIN = 64;
    // fabric's play packet cap is 1_048_576 bytes; stay well under that
    private static final int MAX_BULK_PACKET_BYTES = 900_000;
    private static final long SYNC_STATE_SAVE_INTERVAL_TICKS = 6000L;

    private final ServerLodEngine engine;
    private final LodSyncStateStore syncStateStore;
    private final ConcurrentHashMap<Identifier, Integer> dimImportEpochs = new ConcurrentHashMap<>();
    private final AtomicBoolean serverVersionsDirty = new AtomicBoolean(false);
    private final ExecutorService syncSaveExecutor = createSyncSaveExecutor();
    private long lastSyncStateSaveTick = 0L;
    private volatile int lodStreamRadius;
    private volatile int maxSectionsPerTick;
    private volatile int tickInterval;
    private volatile long pendingDirtyTimeoutTicks;
    private final DimensionOrdinals dimOrdinals = new DimensionOrdinals();
    private final ConcurrentHashMap<UUID, PlayerLodTracker> trackers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Integer> sectionVersions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> pendingDirtySections = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> initialLoadSections = new ConcurrentHashMap<>();
    private final Set<Long> loadedChunks = ConcurrentHashMap.newKeySet();
    private final Set<Long> queuedDirtySections = ConcurrentHashMap.newKeySet();
    private final AtomicReference<SnapshotBatch> pendingSnapshotBatch = new AtomicReference<>();
    private final AtomicBoolean streamWorkerScheduled = new AtomicBoolean();
    private volatile WorldImportCoordinator importCoordinator;
    private volatile ExecutorService streamExecutor = createStreamExecutor();
    private volatile MinecraftServer server;
    private int tickCounter = 0;
    private volatile long currentTick = 0L;

    private final IdentityHashMap<Mapper, int[]> biomeIdCaches = new IdentityHashMap<>();

    private final Set<Identifier> corruptedDimensions = ConcurrentHashMap.newKeySet();
    private volatile long lastStreamHeartbeat = System.nanoTime();
    private volatile Identifier currentStreamDimension;
    private static final long STREAM_WORKER_STUCK_NANOS = TimeUnit.SECONDS.toNanos(30);

    // debug-mode status reporting only, not used for anything functional
    private final java.util.concurrent.atomic.AtomicLong sectionsGeneratedThisSession = new java.util.concurrent.atomic.AtomicLong();
    // checked on this cadence (from config's debugStatusIntervalSeconds) but only logged if changed
    private volatile long debugStatusIntervalTicks;
    private long lastDebugStatusTick = 0L;
    // sentinel values so the very first check always counts as "changed"
    private long lastLoggedSectionsCount = -1L;
    private long lastLoggedStorageBytes = Long.MIN_VALUE;

    // throttles the per-section "generated" debug log line to at most one summary line per
    // config's debugLogThrottleSeconds instead of one line per section - this is global, not
    // per-player, since generation happens once regardless of how many players receive it
    private final RateLimitedCounter generatedLogThrottle = new RateLimitedCounter();

    // packets actually sent via ServerPlayNetworking.send(..., LOD_BULK, ...), never reset -
    // backs /lodserver status (global) and PlayerLodTracker's own tracker backs the per-player form
    private final PacketStatsTracker globalSentStats = new PacketStatsTracker();

    private record SnapshotBatch(MinecraftServer server, List<PlayerSnapshot> snapshots) {}

    private static final class DimensionOrdinals {
        private final ConcurrentHashMap<Identifier, Integer> dimToOrdinal = new ConcurrentHashMap<>();
        private volatile Identifier[] ordinalToDim = new Identifier[0];

        int getOrdinal(Identifier dim) {
            Integer ord = dimToOrdinal.get(dim);
            if (ord != null) return ord;
            return register(dim);
        }

        private synchronized int register(Identifier dim) {
            Integer ord = dimToOrdinal.get(dim);
            if (ord != null) return ord;
            int o = ordinalToDim.length;
            if (o >= 16) throw new IllegalStateException("too many dimensions for key encoding (max 16)");
            Identifier[] newArr = Arrays.copyOf(ordinalToDim, o + 1);
            newArr[o] = dim;
            ordinalToDim = newArr;
            dimToOrdinal.put(dim, o);
            return o;
        }

        Identifier getDimension(int ordinal) {
            return ordinalToDim[ordinal];
        }
    }

    private static long composeSectionKey(int dimOrdinal, long sectionKey) {
        return sectionKey | ((long) (dimOrdinal & 0xF) << 60);
    }

    private static long extractSectionKey(long compositeKey) {
        return compositeKey & 0x0FFFFFFFFFFFFFFFL;
    }

    private static int extractSectionDimOrdinal(long compositeKey) {
        return (int) (compositeKey >>> 60) & 0xF;
    }

    private static long composeChunkKey(int dimOrdinal, int chunkX, int chunkZ) {
        return ((long) (dimOrdinal & 0xFF) << 56) | ((long) (chunkX & 0x0FFFFFFF) << 28) | (chunkZ & 0x0FFFFFFFL);
    }

    public LodStreamingService(ServerLodEngine engine, LodServerConfig config) {
        this.engine = engine;
        this.lodStreamRadius = config.lodStreamRadius;
        this.maxSectionsPerTick = config.maxSectionsPerTickPerPlayer;
        this.tickInterval = config.tickInterval;
        this.pendingDirtyTimeoutTicks = Math.max(config.dirtyTrackingInterval * 2L, 40L);
        this.debugStatusIntervalTicks = Math.max(1, config.debugStatusIntervalSeconds) * 20L;
        this.syncStateStore = new LodSyncStateStore(engine.getBasePath().resolve("sync-state"));
        loadServerSyncState();
        this.engine.setDirtySectionListener(this::onWorldSectionDirty);
    }

    private void loadServerSyncState() {
        LodSyncStateStore.ServerState loaded = syncStateStore.loadServerState();
        int loadedEntries = 0;
        for (var entry : loaded.dimImportEpochs().entrySet()) {
            Identifier dim = entry.getKey();
            dimOrdinals.getOrdinal(dim);
            dimImportEpochs.put(dim, entry.getValue());
        }
        for (var entry : loaded.sectionVersions().entrySet()) {
            Identifier dim = entry.getKey();
            int dimOrd = dimOrdinals.getOrdinal(dim);
            dimImportEpochs.putIfAbsent(dim, 0);
            Long2IntOpenHashMap map = entry.getValue();
            for (var kv : map.long2IntEntrySet()) {
                long compositeKey = composeSectionKey(dimOrd, kv.getLongKey());
                sectionVersions.put(compositeKey, kv.getIntValue());
                loadedEntries++;
            }
        }
        if (loadedEntries > 0 || !dimImportEpochs.isEmpty()) {
            LodServer1201.LOGGER.info(
                    "[Voxy LOD Server] Loaded {} persisted LOD section version(s) across {} dimension(s)",
                    loadedEntries, dimImportEpochs.size());
        }
    }

    private int bumpSectionVersion(long compositeKey) {
        serverVersionsDirty.set(true);
        return sectionVersions.compute(compositeKey, (ignored, currentVersion) -> {
            if (currentVersion == null || currentVersion == Integer.MAX_VALUE) {
                return 1;
            }
            return currentVersion + 1;
        });
    }

    private LodSyncStateStore.ServerState snapshotServerState() {
        Map<Identifier, Integer> epochs = new HashMap<>(dimImportEpochs);
        Map<Identifier, Long2IntOpenHashMap> byDim = new HashMap<>();
        for (var entry : sectionVersions.entrySet()) {
            long compositeKey = entry.getKey();
            int dimOrd = extractSectionDimOrdinal(compositeKey);
            Identifier dim = dimOrdinals.getDimension(dimOrd);
            if (dim == null) continue;
            long sectionKey = extractSectionKey(compositeKey);
            Long2IntOpenHashMap map = byDim.computeIfAbsent(dim, k -> {
                Long2IntOpenHashMap m = new Long2IntOpenHashMap();
                m.defaultReturnValue(0);
                return m;
            });
            map.put(sectionKey, entry.getValue().intValue());
        }
        return new LodSyncStateStore.ServerState(epochs, byDim);
    }

    private void saveServerStateAsync() {
        if (!serverVersionsDirty.compareAndSet(true, false)) {
            return;
        }
        LodSyncStateStore.ServerState snapshot = snapshotServerState();
        try {
            syncSaveExecutor.execute(() -> syncStateStore.saveServerState(snapshot));
        } catch (RejectedExecutionException e) {
            serverVersionsDirty.set(true);
        }
    }

    private void savePlayerStateAsync(UUID playerId, PlayerLodTracker tracker) {
        if (tracker == null || !tracker.isStateDirty()) {
            return;
        }
        Map<Identifier, LodSyncStateStore.PlayerDimensionState> snapshot = tracker.snapshotForSave();
        try {
            syncSaveExecutor.execute(() -> syncStateStore.savePlayerState(playerId, snapshot));
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void saveDirtyStatesAsync() {
        saveServerStateAsync();
        for (var entry : trackers.entrySet()) {
            savePlayerStateAsync(entry.getKey(), entry.getValue());
        }
    }

    private void saveDirtyStatesSync() {
        if (serverVersionsDirty.compareAndSet(true, false)) {
            syncStateStore.saveServerState(snapshotServerState());
        }
        for (var entry : trackers.entrySet()) {
            PlayerLodTracker tracker = entry.getValue();
            if (tracker != null && tracker.isStateDirty()) {
                syncStateStore.savePlayerState(entry.getKey(), tracker.snapshotForSave());
            }
        }
    }

    public int getPlayerCachedSectionCount(UUID playerId) {
        PlayerLodTracker tracker = trackers.get(playerId);
        return tracker == null ? 0 : tracker.getTrackedSectionCount();
    }

    public int resyncPlayerCurrentDimension(ServerPlayerEntity player) {
        UUID playerId = player.getUuid();
        Identifier dim = player.getServerWorld().getRegistryKey().getValue();
        int currentEpoch = dimImportEpochs.getOrDefault(dim, 0);
        PlayerLodTracker tracker = trackers.get(playerId);
        if (tracker == null) {
            return 0;
        }
        int cleared = tracker.resetDimension(dim, currentEpoch);
        tracker.updatePosition(player);
        PacketByteBuf buf = PacketByteBufs.create();
        LODClearPayload.write(buf, LODClearPayload.clearDimension(dim));
        ServerPlayNetworking.send(player, LodNetworking.LOD_CLEAR, buf);
        savePlayerStateAsync(playerId, tracker);
        return cleared;
    }

    public int resyncPlayerAllDimensions(UUID playerId) {
        PlayerLodTracker tracker = trackers.get(playerId);
        int cleared = 0;
        if (tracker != null) {
            cleared = tracker.resetAll();
            if (server != null && tracker.isReady()) {
                ServerPlayerEntity online = server.getPlayerManager().getPlayer(playerId);
                if (online != null) {
                    Identifier dim = online.getServerWorld().getRegistryKey().getValue();
                    PacketByteBuf buf = PacketByteBufs.create();
                    LODClearPayload.write(buf, LODClearPayload.clearDimension(dim));
                    ServerPlayNetworking.send(online, LodNetworking.LOD_CLEAR, buf);
                }
            }
        }
        boolean deletedFile = syncStateStore.deletePlayerState(playerId);
        if (cleared == 0 && deletedFile) {
            return -1;
        }
        return cleared;
    }

    public void setImportCoordinator(WorldImportCoordinator importCoordinator) {
        this.importCoordinator = importCoordinator;
    }

    public PacketStatsTracker getGlobalSentStats() {
        return globalSentStats;
    }

    // returns null if the player isn't currently tracked (not connected / not ready yet)
    public PacketStatsTracker getPlayerSentStats(UUID playerId) {
        PlayerLodTracker tracker = trackers.get(playerId);
        return tracker == null ? null : tracker.getSentStats();
    }

    // "connected" here means the LOD_READY/LOD_SERVER_SETTINGS handshake finished, not just
    // that the vanilla player connection exists (a tracker is created on JOIN before that)
    public boolean isPlayerLodReady(UUID playerId) {
        PlayerLodTracker tracker = trackers.get(playerId);
        return tracker != null && tracker.isReady();
    }

    // the player's own client-reported version (from its LOD_PREFERENCES packet), not this
    // server's version - "unknown" if that packet hasn't arrived yet
    public String getPlayerClientVersion(UUID playerId) {
        PlayerLodTracker tracker = trackers.get(playerId);
        return tracker == null ? "unknown" : tracker.getClientVersion();
    }

    public int getReadyPlayerCount() {
        int count = 0;
        for (PlayerLodTracker tracker : trackers.values()) {
            if (tracker.isReady()) {
                count++;
            }
        }
        return count;
    }

    // applies newly-reloaded config values live and re-pushes server settings to already
    // connected players so their radius/section caps update without needing to reconnect
    public void reload(LodServerConfig config) {
        this.lodStreamRadius = config.lodStreamRadius;
        this.maxSectionsPerTick = config.maxSectionsPerTickPerPlayer;
        this.tickInterval = config.tickInterval;
        this.pendingDirtyTimeoutTicks = Math.max(config.dirtyTrackingInterval * 2L, 40L);
        this.debugStatusIntervalTicks = Math.max(1, config.debugStatusIntervalSeconds) * 20L;
        pushServerSettingsToReadyPlayers();
    }

    private void pushServerSettingsToReadyPlayers() {
        MinecraftServer server = this.server;
        if (server == null) return;

        int radius = lodStreamRadius;
        int maxSections = maxSectionsPerTick;
        for (var entry : trackers.entrySet()) {
            PlayerLodTracker tracker = entry.getValue();
            if (tracker == null || !tracker.isReady()) continue;

            UUID playerId = entry.getKey();
            server.execute(() -> {
                ServerPlayerEntity player = server.getPlayerManager().getPlayer(playerId);
                if (player == null) return;
                PacketByteBuf settingsBuf = PacketByteBufs.create();
                LODServerSettingsPayload.write(settingsBuf, new LODServerSettingsPayload(radius, maxSections));
                ServerPlayNetworking.send(player, LodNetworking.LOD_SERVER_SETTINGS, settingsBuf);
            });
        }
    }

    public void register() {
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            UUID playerId = handler.getPlayer().getUuid();
            PlayerLodTracker tracker = trackers.computeIfAbsent(playerId, id -> {
                PlayerLodTracker t = new PlayerLodTracker();
                Map<Identifier, LodSyncStateStore.PlayerDimensionState> loaded = syncStateStore.loadPlayerState(id);
                if (!loaded.isEmpty()) {
                    t.loadPersistedState(loaded, dimImportEpochs);
                    LodServer1201.LOGGER.info(
                            "[Voxy LOD Server] Restored {} cached LOD section(s) for {}",
                            t.getTrackedSectionCount(), handler.getPlayer().getGameProfile().getName());
                }
                return t;
            });
            tracker.resetForNewSession();
            tracker.updatePosition(handler.getPlayer());
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID playerId = handler.getPlayer().getUuid();
            PlayerLodTracker tracker = trackers.get(playerId);
            if (tracker != null) {
                tracker.setReady(false);
                tracker.resetScanState();
                savePlayerStateAsync(playerId, tracker);
            }
        });

        ServerPlayNetworking.registerGlobalReceiver(LodNetworking.LOD_READY, (server, player, handler, buf, responseSender) -> {
            LODReadyPayload payload = LODReadyPayload.read(buf);
            server.execute(() -> {
                var tracker = trackers.get(player.getUuid());
                if (tracker == null) return;
                tracker.setClientVersion(payload.clientVersion());

                if (!ModInfo.isCompatibleWithLocal(payload.clientVersion())) {
                    LodServer1201.LOGGER.warn("player {} has an incompatible Voxy LOD Server client version: {} (server: {})",
                            player.getGameProfile().getName(), payload.clientVersion(), ModInfo.getVersion());
                    player.sendMessage(TextUtil.joinLines(
                            Text.literal("[Voxy LOD Server] - Error!").setStyle(Style.EMPTY.withBold(true).withColor(Formatting.RED)),
                            Text.literal("Your client mod version (" + payload.clientVersion()
                                    + ") is incompatible with the server (" + ModInfo.getVersion()
                                    + "). Please update Voxy LOD Server.").setStyle(Style.EMPTY.withBold(false).withColor(Formatting.RED))
                    ));
                    return;
                }

                tracker.setReady(true);
                LodServer1201.LOGGER.info("player {} is ready for LOD streaming", player.getName().getString());
                PacketByteBuf settingsBuf = PacketByteBufs.create();
                LODServerSettingsPayload.write(settingsBuf, new LODServerSettingsPayload(lodStreamRadius, maxSectionsPerTick));
                ServerPlayNetworking.send(player, LodNetworking.LOD_SERVER_SETTINGS, settingsBuf);
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(LodNetworking.LOD_PREFERENCES, (server, player, handler, buf, responseSender) -> {
            LODPreferencesPayload payload = LODPreferencesPayload.read(buf);
            server.execute(() -> {
                var tracker = trackers.get(player.getUuid());
                if (tracker == null) return;
                tracker.setLodEnabled(payload.enabled());
                tracker.setPreferredRadius(payload.lodStreamRadius());
                tracker.setPreferredMaxSections(payload.maxSectionsPerTick());
                tracker.setClientVersion(payload.clientVersion());
                if (!payload.enabled()) {
                    tracker.resetScanState();
                }
            });
        });

        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);
    }

    public void markChunkPendingDirty(Identifier dimension, int chunkX, int sectionY, int chunkZ) {
        long key = WorldEngine.getWorldSectionId(0, chunkX >> 1, sectionY, chunkZ >> 1);
        long blockUntilTick = currentTick + pendingDirtyTimeoutTicks;
        pendingDirtySections.put(composeSectionKey(dimOrdinals.getOrdinal(dimension), key), blockUntilTick);
    }

    public void markChunkPendingInitialLoad(Identifier dimension, int chunkX, int sectionY, int chunkZ) {
        long key = WorldEngine.getWorldSectionId(0, chunkX >> 1, sectionY, chunkZ >> 1);
        long compositeKey = composeSectionKey(dimOrdinals.getOrdinal(dimension), key);
        long blockUntilTick = currentTick + pendingDirtyTimeoutTicks;
        pendingDirtySections.put(compositeKey, blockUntilTick);
        long graceUntilTick = currentTick + INITIAL_LOAD_GRACE_TICKS;
        initialLoadSections.compute(compositeKey, (ignored, currentDeadline) ->
                currentDeadline == null ? graceUntilTick : Math.max(currentDeadline, graceUntilTick));
    }

    public void clearChunkPendingDirty(Identifier dimension, int chunkX, int sectionY, int chunkZ) {
        long key = WorldEngine.getWorldSectionId(0, chunkX >> 1, sectionY, chunkZ >> 1);
        long compositeKey = composeSectionKey(dimOrdinals.getOrdinal(dimension), key);
        pendingDirtySections.remove(compositeKey);
        initialLoadSections.remove(compositeKey);
    }

    public void onChunkLoadStateChanged(Identifier dimension, int chunkX, int chunkZ, boolean loaded) {
        long chunkKey = composeChunkKey(dimOrdinals.getOrdinal(dimension), chunkX, chunkZ);
        if (loaded) {
            loadedChunks.add(chunkKey);
        } else {
            loadedChunks.remove(chunkKey);
        }
    }

    public void shutdown() {
        streamExecutor.shutdownNow();
        try {
            streamExecutor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        syncSaveExecutor.shutdown();
        try {
            if (!syncSaveExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                syncSaveExecutor.shutdownNow();
            }
        } catch (InterruptedException ignored) {
            syncSaveExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        try {
            saveDirtyStatesSync();
        } catch (Exception e) {
            LodServer1201.LOGGER.warn("Error flushing LOD sync state on shutdown", e);
        }
    }

    private record PlayerSnapshot(UUID uuid, int chunkX, int chunkZ,
                                   WorldIdentifier worldId, Identifier dimension,
                                   int minY, int maxY,
                                   Registry<Biome> biomeRegistry) {}

    private void onServerTick(MinecraftServer server) {
        this.server = server;
        currentTick++;
        flushReadyInitialLoadSections();
        expirePendingDirtySections();
        checkStreamWorkerHealth();
        maybeLogDebugStatus();

        if (currentTick - lastSyncStateSaveTick >= SYNC_STATE_SAVE_INTERVAL_TICKS) {
            lastSyncStateSaveTick = currentTick;
            saveDirtyStatesAsync();
        }

        if (++tickCounter < tickInterval) return;
        tickCounter = 0;

        List<PlayerSnapshot> snapshots = new ArrayList<>();
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            var tracker = trackers.get(player.getUuid());
            if (tracker == null || !tracker.isReady() || !tracker.isLodEnabled()) continue;

            tracker.updatePosition(player);
            ServerWorld level = player.getServerWorld();
            WorldIdentifier worldId = WorldIdentifier.of(level);
            if (worldId == null) continue;

            snapshots.add(new PlayerSnapshot(
                    player.getUuid(),
                    tracker.getLastChunkX(),
                    tracker.getLastChunkZ(),
                    worldId,
                    level.getRegistryKey().getValue(),
                    level.getBottomSectionCoord() >> 1,
                    (level.getTopSectionCoord() >> 1) + 1,
                    level.getRegistryManager().get(RegistryKeys.BIOME)
            ));
        }

        if (!snapshots.isEmpty()) {
            pendingSnapshotBatch.set(new SnapshotBatch(server, List.copyOf(snapshots)));
            scheduleStreamWorker();
        }
    }

    private void processSnapshots(MinecraftServer server, List<PlayerSnapshot> snapshots) {
        for (PlayerSnapshot snap : snapshots) {
            lastStreamHeartbeat = System.nanoTime();
            drainQueuedDirtySections(server, MAX_DIRTY_SECTIONS_PER_DRAIN / 2);

            var tracker = trackers.get(snap.uuid);
            if (tracker == null || !tracker.isReady()) continue;

            try {
                streamForSnapshot(server, snap, tracker);
            } catch (Exception e) {
                LodServer1201.LOGGER.error("error streaming LODs for player {}", snap.uuid, e);
            }
        }

        drainQueuedDirtySections(server, MAX_DIRTY_SECTIONS_PER_DRAIN / 2);
    }

    public void onDimensionChange(ServerPlayerEntity player, ServerWorld newLevel) {
        var tracker = trackers.get(player.getUuid());
        if (tracker == null || !tracker.isReady()) return;

        tracker.resetScanState();
        tracker.updatePosition(player);
        Identifier dim = newLevel.getRegistryKey().getValue();
        PacketByteBuf buf = PacketByteBufs.create();
        LODClearPayload.write(buf, LODClearPayload.clearDimension(dim));
        ServerPlayNetworking.send(player, LodNetworking.LOD_CLEAR, buf);
    }

    // used after a bulk import finishes, so all players (online and offline) re-scan the freshly imported dimension
    public void clearDimensionForReadyPlayers(ServerWorld level) {
        Identifier dim = level.getRegistryKey().getValue();
        int newEpoch = dimImportEpochs.merge(dim, 1, Integer::sum);
        serverVersionsDirty.set(true);
        for (var entry : trackers.entrySet()) {
            PlayerLodTracker tracker = entry.getValue();
            if (tracker == null) continue;

            tracker.resetDimension(dim, newEpoch);
            if (!tracker.isReady()) continue;

            ServerPlayerEntity player = server != null ? server.getPlayerManager().getPlayer(entry.getKey()) : null;
            if (player == null || player.getServerWorld() != level) continue;

            PacketByteBuf buf = PacketByteBufs.create();
            LODClearPayload.write(buf, LODClearPayload.clearDimension(dim));
            ServerPlayNetworking.send(player, LodNetworking.LOD_CLEAR, buf);
        }
        saveServerStateAsync();
    }

    private void streamForSnapshot(MinecraftServer server, PlayerSnapshot snap, PlayerLodTracker tracker) {
        if (corruptedDimensions.contains(snap.dimension)) return;
        if (isImportActiveFor(snap.dimension)) return;
        currentStreamDimension = snap.dimension;
        WorldEngine world = engine.getOrCreate(snap.worldId, snap.dimension);
        if (world == null) return;

        int playerWorldSecX = snap.chunkX >> 1;
        int playerWorldSecZ = snap.chunkZ >> 1;

        int effectiveRadius = tracker.getEffectiveRadius(lodStreamRadius);
        int effectiveMaxSections = tracker.getEffectiveMaxSections(maxSectionsPerTick);
        int radiusSections = effectiveRadius >> 1;
        Mapper mapper = world.getMapper();
        long scanTick = currentTick;
        int dimOrd = dimOrdinals.getOrdinal(snap.dimension);

        if (!tracker.prepareScan(
                playerWorldSecX,
                playerWorldSecZ,
                radiusSections,
                snap.minY,
                snap.maxY,
                scanTick,
                IDLE_SCAN_RESTART_TICKS
        )) {
            return;
        }

        List<LODSectionPayload> batch = new ArrayList<>();
        long[] batchKeys = new long[effectiveMaxSections];
        int[] batchVersions = new int[effectiveMaxSections];
        int batchKeyCount = 0;
        int dimEpoch = dimImportEpochs.getOrDefault(snap.dimension, 0);
        int sent = 0;

        while (sent < effectiveMaxSections) {
            long key = tracker.nextSectionKeyToScan(scanTick, IDLE_SCAN_RESTART_TICKS);
            if (key == PlayerLodTracker.NO_SECTION_KEY) {
                break;
            }

            int version = getSectionVersion(dimOrd, key);
            if (tracker.hasSent(snap.dimension, key, version)) continue;
            if (isSectionPendingDirty(dimOrd, key)) continue;

            WorldSection section = world.acquireIfExists(key);
            if (section == null) continue;

            try {
                LODSectionPayload payload = serializeSection(section, snap.dimension, mapper, snap.biomeRegistry);
                if (payload != null) {
                    batch.add(payload);
                    if (batchKeyCount < batchKeys.length) {
                        batchKeys[batchKeyCount] = key;
                        batchVersions[batchKeyCount] = version;
                        batchKeyCount++;
                    }
                    sent++;
                }
                tracker.markSent(snap.dimension, key, version, dimEpoch);
            } finally {
                section.release();
            }
        }

        if (!batch.isEmpty()) {
            List<LODSectionPayload> toSend = List.copyOf(batch);
            final long[] rollbackKeys = Arrays.copyOf(batchKeys, batchKeyCount);
            final int[] rollbackVersions = Arrays.copyOf(batchVersions, batchKeyCount);
            Identifier dim = snap.dimension;
            UUID playerId = snap.uuid;

            List<SentPacket> preEncoded = packSectionsIntoBulkPackets(toSend, dim);

            server.execute(() -> {
                ServerPlayerEntity player = server.getPlayerManager().getPlayer(playerId);
                if (player == null || !player.getServerWorld().getRegistryKey().getValue().equals(dim)) {
                    for (int i = 0; i < rollbackKeys.length; i++) {
                        tracker.unmarkSentIfVersion(dim, rollbackKeys[i], rollbackVersions[i]);
                    }
                    return;
                }
                if (com.dripps.lodserver1201.LodServer1201.getConfig().debugLevel >= DebugLevel.VERBOSE.level) {
                    long throttleMillis = debugLogThrottleMillis();
                    long flushed = tracker.getDebugSentLogThrottle().addAndMaybeFlush(toSend.size(), throttleMillis);
                    if (flushed >= 0) {
                        com.dripps.lodserver1201.LodServer1201.LOGGER.info(
                                "[Voxy LOD Server] Debug {}: sent {} LOD section(s) to {} in the last {}s",
                                DebugLevel.VERBOSE.level, flushed, player.getGameProfile().getName(), throttleMillis / 1000L);
                    }
                }
                for (SentPacket pkt : preEncoded) {
                    PacketByteBuf buf = PacketByteBufs.create();
                    PreSerializedLodPayload.write(buf, pkt.payload());
                    ServerPlayNetworking.send(player, LodNetworking.LOD_BULK, buf);
                    globalSentStats.recordEvent(pkt.sectionCount());
                    tracker.getSentStats().recordEvent(pkt.sectionCount());
                }
            });
        }
    }

    // pairs a pre-encoded packet with how many LOD sections it actually contains, so callers can
    // record accurate section counts in stats instead of counting 1 per packet
    private record SentPacket(PreSerializedLodPayload payload, int sectionCount) {}

    // groups sections into packets bounded only by MAX_BULK_PACKET_BYTES, since that's the only
    // actual constraint (fabric's 1MB payload cap) - a section's serialized size varies a lot
    // with its block/biome diversity, so there's no need for a separate fixed-count cap on top
    private List<SentPacket> packSectionsIntoBulkPackets(List<LODSectionPayload> sections, Identifier dim) {
        List<SentPacket> packets = new ArrayList<>();
        List<LODSectionPayload> currentGroup = new ArrayList<>();
        int currentGroupBytes = 0;

        for (LODSectionPayload section : sections) {
            int sectionBytes = estimateSectionPayloadSize(section);
            boolean groupFull = !currentGroup.isEmpty() && currentGroupBytes + sectionBytes > MAX_BULK_PACKET_BYTES;
            if (groupFull) {
                packets.add(new SentPacket(PreSerializedLodPayload.fromBulk(new LODBulkPayload(dim, List.copyOf(currentGroup))), currentGroup.size()));
                currentGroup = new ArrayList<>();
                currentGroupBytes = 0;
            }
            currentGroup.add(section);
            currentGroupBytes += sectionBytes;
        }
        if (!currentGroup.isEmpty()) {
            packets.add(new SentPacket(PreSerializedLodPayload.fromBulk(new LODBulkPayload(dim, currentGroup)), currentGroup.size()));
        }
        return List.copyOf(packets);
    }

    private static int estimateSectionPayloadSize(LODSectionPayload payload) {
        PacketByteBuf scratch = new PacketByteBuf(Unpooled.buffer());
        try {
            LODSectionPayload.write(scratch, payload);
            return scratch.readableBytes();
        } finally {
            scratch.release();
        }
    }

    private LODSectionPayload serializeSection(WorldSection section, Identifier dimension,
                                                Mapper mapper, Registry<Biome> biomeRegistry) {
        long[] data = section.copyData();

        Long2ShortOpenHashMap lutMap = new Long2ShortOpenHashMap();
        lutMap.defaultReturnValue((short) -1);
        short lutIndex = 0;

        short[] indexArray = new short[data.length];
        for (int i = 0; i < data.length; i++) {
            long id = data[i];
            short idx = lutMap.putIfAbsent(id, lutIndex);
            if (idx == -1) {
                idx = lutIndex++;
            }
            indexArray[i] = idx;
        }

        int[] lutBlockStateIds = new int[lutIndex];
        int[] lutBiomeIds = new int[lutIndex];
        byte[] lutLight = new byte[lutIndex];

        for (var entry : lutMap.long2ShortEntrySet()) {
            long mappingId = entry.getLongKey();
            short idx = entry.getShortValue();
            lutBlockStateIds[idx] = IdRemapper.toVanillaBlockStateId(mapper, mappingId);
            lutBiomeIds[idx] = getCachedBiomeId(mapper, mappingId, biomeRegistry);
            lutLight[idx] = (byte) IdRemapper.getLightFromMapping(mappingId);
        }

        return new LODSectionPayload(dimension, section.key, lutBlockStateIds, lutBiomeIds, lutLight, indexArray);
    }

    private int getCachedBiomeId(Mapper mapper, long mappingId, Registry<Biome> biomeRegistry) {
        int biomeId = Mapper.getBiomeId(mappingId);
        int[] cache = biomeIdCaches.get(mapper);
        if (cache != null && biomeId < cache.length && cache[biomeId] != -1) {
            return cache[biomeId];
        }
        int vanillaId = IdRemapper.toVanillaBiomeIdFromMapper(mapper, mappingId, biomeRegistry);
        if (cache == null || biomeId >= cache.length) {
            int newLen = Math.max(biomeId + 1, cache == null ? 16 : cache.length * 2);
            int[] newCache = new int[newLen];
            Arrays.fill(newCache, -1);
            if (cache != null) System.arraycopy(cache, 0, newCache, 0, cache.length);
            cache = newCache;
            biomeIdCaches.put(mapper, cache);
        }
        cache[biomeId] = vanillaId;
        return vanillaId;
    }

    private void onWorldSectionDirty(Identifier dimension, long sectionKey) {
        if (WorldEngine.getLevel(sectionKey) != 0) {
            return;
        }

        long compositeKey = composeSectionKey(dimOrdinals.getOrdinal(dimension), sectionKey);
        if (!pendingDirtySections.containsKey(compositeKey)) {
            return;
        }

        MinecraftServer currentServer = this.server;
        if (currentServer == null) {
            return;
        }

        Long initialLoadDeadline = initialLoadSections.get(compositeKey);
        if (initialLoadDeadline != null && !isInitialLoadReady(compositeKey, initialLoadDeadline)) {
            return;
        }

        try {
            queuedDirtySections.add(compositeKey);
            scheduleStreamWorker();
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void processDirtySection(MinecraftServer server, long compositeKey) {
        if (shouldDeferInitialLoad(compositeKey)) {
            return;
        }

        if (pendingDirtySections.remove(compositeKey) == null) {
            return;
        }

        initialLoadSections.remove(compositeKey);

        Identifier dimension = dimOrdinals.getDimension(extractSectionDimOrdinal(compositeKey));
        long sectionKey = extractSectionKey(compositeKey);

        int version = bumpSectionVersion(compositeKey);

        ServerWorld level = findLevel(server, dimension);
        if (level == null) return;

        pushDirtySection(server, level, dimension, sectionKey, version);
    }

    private void pushDirtySection(MinecraftServer server, ServerWorld level, Identifier dimension, long sectionKey, int version) {
        if (corruptedDimensions.contains(dimension)) return;
        if (isImportActiveFor(dimension)) return;
        currentStreamDimension = dimension;
        WorldIdentifier worldId = WorldIdentifier.of(level);
        if (worldId == null) {
            return;
        }

        WorldEngine world = engine.getOrCreate(worldId, dimension);
        if (world == null) {
            return;
        }

        Mapper mapper = world.getMapper();
        WorldSection section = world.acquireIfExists(sectionKey);
        if (section == null) return;

        Registry<Biome> biomeRegistry = level.getRegistryManager().get(RegistryKeys.BIOME);
        LODSectionPayload payload;
        try {
            payload = serializeSection(section, dimension, mapper, biomeRegistry);
        } finally {
            section.release();
        }
        if (payload == null) {
            return;
        }

        sectionsGeneratedThisSession.incrementAndGet();
        if (com.dripps.lodserver1201.LodServer1201.getConfig().debugLevel >= DebugLevel.TRACE.level) {
            long throttleMillis = debugLogThrottleMillis();
            long flushed = generatedLogThrottle.addAndMaybeFlush(1, throttleMillis);
            if (flushed >= 0) {
                com.dripps.lodserver1201.LodServer1201.LOGGER.info(
                        "[Voxy LOD Server] Debug {}: generated {} LOD section(s) in the last {}s",
                        DebugLevel.TRACE.level, flushed, throttleMillis / 1000L);
            }
        }

        int worldSecX = WorldEngine.getX(sectionKey);
        int worldSecZ = WorldEngine.getZ(sectionKey);

        PreSerializedLodPayload preSerialized = PreSerializedLodPayload.fromBulk(
                new LODBulkPayload(dimension, List.of(payload)));

        int dimEpoch = dimImportEpochs.getOrDefault(dimension, 0);
        for (var entry : trackers.entrySet()) {
            PlayerLodTracker tracker = entry.getValue();
            if (!tracker.isReady() || !tracker.isLodEnabled()) {
                continue;
            }
            if (!dimension.equals(tracker.getLastDimension())) {
                continue;
            }

            int playerWorldSecX = tracker.getLastChunkX() >> 1;
            int playerWorldSecZ = tracker.getLastChunkZ() >> 1;
            int effectiveRadius = tracker.getEffectiveRadius(lodStreamRadius);
            int radiusSections = effectiveRadius >> 1;
            if (Math.abs(worldSecX - playerWorldSecX) > radiusSections
                    || Math.abs(worldSecZ - playerWorldSecZ) > radiusSections) {
                continue;
            }

            tracker.markSent(dimension, sectionKey, version, dimEpoch);

            UUID playerId = entry.getKey();
            server.execute(() -> {
                ServerPlayerEntity player = server.getPlayerManager().getPlayer(playerId);
                if (player == null || player.getServerWorld() != level) {
                    tracker.unmarkSentIfVersion(dimension, sectionKey, version);
                    return;
                }
                if (com.dripps.lodserver1201.LodServer1201.getConfig().debugLevel >= DebugLevel.VERBOSE.level) {
                    long throttleMillis = debugLogThrottleMillis();
                    long flushed = tracker.getDebugSentLogThrottle().addAndMaybeFlush(1, throttleMillis);
                    if (flushed >= 0) {
                        com.dripps.lodserver1201.LodServer1201.LOGGER.info(
                                "[Voxy LOD Server] Debug {}: sent {} LOD section(s) to {} in the last {}s",
                                DebugLevel.VERBOSE.level, flushed, player.getGameProfile().getName(), throttleMillis / 1000L);
                    }
                }
                PacketByteBuf buf = PacketByteBufs.create();
                PreSerializedLodPayload.write(buf, preSerialized);
                ServerPlayNetworking.send(player, LodNetworking.LOD_BULK, buf);
                globalSentStats.recordEvent(1);
                tracker.getSentStats().recordEvent(1);
            });
        }
    }

    private boolean isSectionPendingDirty(int dimOrdinal, long sectionKey) {
        Long blockUntilTick = pendingDirtySections.get(composeSectionKey(dimOrdinal, sectionKey));
        return blockUntilTick != null && blockUntilTick > currentTick;
    }

    private int getSectionVersion(int dimOrdinal, long sectionKey) {
        return sectionVersions.getOrDefault(composeSectionKey(dimOrdinal, sectionKey), 0);
    }

    private void expirePendingDirtySections() {
        if (pendingDirtySections.isEmpty()) {
            return;
        }

        for (var entry : pendingDirtySections.entrySet()) {
            if (entry.getValue() > currentTick) {
                continue;
            }

            if (!pendingDirtySections.remove(entry.getKey(), entry.getValue())) {
                continue;
            }

            initialLoadSections.remove(entry.getKey());

            bumpSectionVersion(entry.getKey());
        }
    }

    private static ServerWorld findLevel(MinecraftServer server, Identifier dimension) {
        for (ServerWorld level : server.getWorlds()) {
            if (level.getRegistryKey().getValue().equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    private void flushReadyInitialLoadSections() {
        if (initialLoadSections.isEmpty() || pendingDirtySections.isEmpty()) {
            return;
        }

        MinecraftServer currentServer = this.server;
        if (currentServer == null) {
            return;
        }

        for (var entry : initialLoadSections.entrySet()) {
            Long compositeKey = entry.getKey();
            long deadline = entry.getValue();
            int dimOrd = extractSectionDimOrdinal(compositeKey);
            long sectionKey = extractSectionKey(compositeKey);
            int loadedChunkCount = loadedChunkCountForSection(dimOrd, sectionKey);
            boolean readyByFootprint = loadedChunkCount == 4;
            boolean readyByDeadline = currentTick >= deadline && loadedChunkCount >= INITIAL_LOAD_MIN_CHUNKS_AT_DEADLINE;
            if (!readyByDeadline && !readyByFootprint) {
                continue;
            }

            if (!initialLoadSections.remove(compositeKey, deadline)) {
                continue;
            }

            if (pendingDirtySections.remove(compositeKey) == null) {
                continue;
            }

            bumpSectionVersion(compositeKey);
        }
    }

    private void scheduleStreamWorker() {
        if (!streamWorkerScheduled.compareAndSet(false, true)) {
            return;
        }

        try {
            streamExecutor.execute(this::runStreamWorker);
        } catch (RejectedExecutionException ignored) {
            streamWorkerScheduled.set(false);
        }
    }

    private void runStreamWorker() {
        try {
            while (true) {
                lastStreamHeartbeat = System.nanoTime();
                boolean didWork = drainQueuedDirtySections(server, MAX_DIRTY_SECTIONS_PER_DRAIN) > 0;

                SnapshotBatch snapshotBatch = pendingSnapshotBatch.getAndSet(null);
                if (snapshotBatch != null) {
                    didWork = true;
                    processSnapshots(snapshotBatch.server(), snapshotBatch.snapshots());
                }

                if (!didWork && queuedDirtySections.isEmpty() && pendingSnapshotBatch.get() == null) {
                    return;
                }
            }
        } finally {
            lastStreamHeartbeat = System.nanoTime();
            currentStreamDimension = null;
            streamWorkerScheduled.set(false);
            if (!queuedDirtySections.isEmpty() || pendingSnapshotBatch.get() != null) {
                scheduleStreamWorker();
            }
        }
    }

    private static ExecutorService createStreamExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "LodServer Streaming");
            t.setDaemon(true);
            return t;
        });
    }

    private static ExecutorService createSyncSaveExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "LodServer Sync Saver");
            t.setDaemon(true);
            return t;
        });
    }

    private void checkStreamWorkerHealth() {
        if (!streamWorkerScheduled.get()) {
            lastStreamHeartbeat = System.nanoTime();
            return;
        }
        long elapsed = System.nanoTime() - lastStreamHeartbeat;
        if (elapsed > STREAM_WORKER_STUCK_NANOS) {
            Identifier dim = currentStreamDimension;
            if (dim != null) {
                handleVoxyCorruption(dim, "stuck stream worker (no heartbeat for "
                        + TimeUnit.NANOSECONDS.toSeconds(elapsed) + "s)");
            }
            LodServer1201.LOGGER.error(
                    "stream worker unresponsive for {}s, replacing stream executor. a daemon thread has been leaked.",
                    TimeUnit.NANOSECONDS.toSeconds(elapsed));

            ExecutorService oldExecutor = streamExecutor;
            streamExecutor = createStreamExecutor();
            lastStreamHeartbeat = System.nanoTime();
            currentStreamDimension = null;
            streamWorkerScheduled.set(false);
            oldExecutor.shutdownNow();

            if (!queuedDirtySections.isEmpty() || pendingSnapshotBatch.get() != null) {
                scheduleStreamWorker();
            }
        }
    }

    private void maybeLogDebugStatus() {
        if (com.dripps.lodserver1201.LodServer1201.getConfig().debugLevel < DebugLevel.SUMMARY.level) {
            return;
        }
        if (currentTick - lastDebugStatusTick < debugStatusIntervalTicks) {
            return;
        }
        lastDebugStatusTick = currentTick;

        long sections = sectionsGeneratedThisSession.get();
        long storageBytes = computeStorageSizeBytes();
        if (sections == lastLoggedSectionsCount && storageBytes == lastLoggedStorageBytes) {
            return;
        }
        logDebugStatus(sections, storageBytes);
    }

    // always logs regardless of whether anything changed since the last periodic log - meant
    // to be called once as the server is stopping, so the session always ends with a summary
    public void logShutdownDebugStatus() {
        if (com.dripps.lodserver1201.LodServer1201.getConfig().debugLevel < DebugLevel.SUMMARY.level) {
            return;
        }
        logDebugStatus(sectionsGeneratedThisSession.get(), computeStorageSizeBytes());
    }

    private void logDebugStatus(long sections, long storageBytes) {
        lastLoggedSectionsCount = sections;
        lastLoggedStorageBytes = storageBytes;
        String storageInfo = formatStorageSize(storageBytes);
        LodServer1201.LOGGER.info(
                "[Voxy LOD Server] Status: {} LOD section(s) generated this session, storage used: {}",
                sections, storageInfo);
    }

    public long getSectionsGeneratedThisSession() {
        return sectionsGeneratedThisSession.get();
    }

    // best-effort formatted disk usage of the whole lodserver1201 storage folder, shown by
    // /lodserver status when no player is given
    public String getFormattedStorageUsed() {
        return formatStorageSize(computeStorageSizeBytes());
    }

    private static long debugLogThrottleMillis() {
        return Math.max(1, com.dripps.lodserver1201.LodServer1201.getConfig().debugLogThrottleSeconds) * 1000L;
    }

    // best-effort disk usage of the whole lodserver1201 storage folder (all dimensions).
    // returns -1 if it can't be determined, e.g. path doesn't exist yet.
    private long computeStorageSizeBytes() {
        try (var stream = java.nio.file.Files.walk(engine.getBasePath())) {
            return stream
                    .filter(java.nio.file.Files::isRegularFile)
                    .mapToLong(p -> {
                        try {
                            return java.nio.file.Files.size(p);
                        } catch (java.io.IOException e) {
                            return 0L;
                        }
                    })
                    .sum();
        } catch (Exception e) {
            return -1L;
        }
    }

    private static String formatStorageSize(long bytes) {
        if (bytes < 0) return "unknown";
        double mb = bytes / (1024.0 * 1024.0);
        return String.format("%.1f MB", mb);
    }

    // a bulk import saturates the same voxy service manager/storage that live streaming reads
    // from; skipping our own work for that dimension while an import is running avoids
    // contending with it (and avoids tripping the stream worker watchdog below). players just
    // get their view refreshed once the import finishes via clearDimensionForReadyPlayers.
    private boolean isImportActiveFor(Identifier dimension) {
        WorldImportCoordinator coordinator = this.importCoordinator;
        return coordinator != null && coordinator.isImportActive(dimension);
    }

    private void handleVoxyCorruption(Identifier dimension, String context) {
        if (!corruptedDimensions.add(dimension)) return;
        LodServer1201.LOGGER.error(
                "lod state issue ({}) for dimension '{}'. lod streaming disabled for this dimension until server restart.",
                context, dimension);
    }

    private int drainQueuedDirtySections(MinecraftServer server, int maxSections) {
        if (server == null || queuedDirtySections.isEmpty()) {
            return 0;
        }

        int drained = 0;
        while (!queuedDirtySections.isEmpty() && drained < maxSections) {
            Iterator<Long> iterator = queuedDirtySections.iterator();
            if (!iterator.hasNext()) {
                return drained;
            }

            Long compositeKey = iterator.next();
            if (!queuedDirtySections.remove(compositeKey)) {
                continue;
            }

            processDirtySection(server, compositeKey);
            drained++;
        }
        return drained;
    }

    private boolean shouldDeferInitialLoad(long compositeKey) {
        Long deadline = initialLoadSections.get(compositeKey);
        if (deadline == null) {
            return false;
        }

        int dimOrd = extractSectionDimOrdinal(compositeKey);
        long sectionKey = extractSectionKey(compositeKey);
        int loadedChunkCount = loadedChunkCountForSection(dimOrd, sectionKey);
        return !isInitialLoadReady(deadline, loadedChunkCount);
    }

    private boolean isInitialLoadReady(long compositeKey, long deadline) {
        int dimOrd = extractSectionDimOrdinal(compositeKey);
        long sectionKey = extractSectionKey(compositeKey);
        return isInitialLoadReady(deadline, loadedChunkCountForSection(dimOrd, sectionKey));
    }

    private boolean isInitialLoadReady(long deadline, int loadedChunkCount) {
        return loadedChunkCount == 4
                || (currentTick >= deadline && loadedChunkCount >= INITIAL_LOAD_MIN_CHUNKS_AT_DEADLINE);
    }

    private int loadedChunkCountForSection(int dimOrdinal, long sectionKey) {
        int baseChunkX = WorldEngine.getX(sectionKey) << 1;
        int baseChunkZ = WorldEngine.getZ(sectionKey) << 1;
        int loaded = 0;
        if (loadedChunks.contains(composeChunkKey(dimOrdinal, baseChunkX, baseChunkZ))) loaded++;
        if (loadedChunks.contains(composeChunkKey(dimOrdinal, baseChunkX + 1, baseChunkZ))) loaded++;
        if (loadedChunks.contains(composeChunkKey(dimOrdinal, baseChunkX, baseChunkZ + 1))) loaded++;
        if (loadedChunks.contains(composeChunkKey(dimOrdinal, baseChunkX + 1, baseChunkZ + 1))) loaded++;
        return loaded;
    }
}
