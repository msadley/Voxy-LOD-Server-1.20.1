package com.dripps.lodserver1201.server;

import com.dripps.lodserver1201.config.LodServerConfig;
import me.cortex.voxy.common.world.WorldEngine;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class ChunkVoxelizer {
    private static final long RETRY_INTERVAL_TICKS = 2L;

    private final ServerLodEngine engine;
    private final LodStreamingService streamingService;
    private volatile boolean generateOnChunkLoad;
    private volatile boolean ingestOnChunkUnload;
    private final ConcurrentHashMap<PendingChunk, Long> pendingChunkRetries = new ConcurrentHashMap<>();
    private long currentTick;

    private record PendingChunk(Identifier dimension, int chunkX, int chunkZ) {}

    public ChunkVoxelizer(ServerLodEngine engine, LodStreamingService streamingService, LodServerConfig config) {
        this.engine = engine;
        this.streamingService = streamingService;
        this.generateOnChunkLoad = config.generateOnChunkLoad;
        this.ingestOnChunkUnload = !config.dirtyTrackingEnabled;
    }

    public void reload(LodServerConfig config) {
        this.generateOnChunkLoad = config.generateOnChunkLoad;
        this.ingestOnChunkUnload = !config.dirtyTrackingEnabled;
    }

    public void register() {
        // always registered (rather than gated on generateOnChunkLoad at registration time) so
        // that flag stays live-toggleable via reload() without needing a restart
        ServerChunkEvents.CHUNK_LOAD.register(this::onChunkLoad);
        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);
        ServerChunkEvents.CHUNK_UNLOAD.register(this::onChunkUnload);
    }

    private void onChunkLoad(ServerWorld level, WorldChunk chunk) {
        if (!generateOnChunkLoad) {
            return;
        }

        Identifier dim = level.getRegistryKey().getValue();
        streamingService.onChunkLoadStateChanged(dim, chunk.getPos().x, chunk.getPos().z, true);
        if (ingestChunk(level, chunk, true)) {
            pendingChunkRetries.remove(new PendingChunk(dim, chunk.getPos().x, chunk.getPos().z));
            return;
        }

        scheduleRetry(level, chunk);
    }

    private void onChunkUnload(ServerWorld level, WorldChunk chunk) {
        Identifier dim = level.getRegistryKey().getValue();
        streamingService.onChunkLoadStateChanged(dim, chunk.getPos().x, chunk.getPos().z, false);
        pendingChunkRetries.remove(new PendingChunk(dim, chunk.getPos().x, chunk.getPos().z));
        if (ingestOnChunkUnload) {
            ingestChunk(level, chunk, false);
        }
    }

    private boolean ingestChunk(ServerWorld level, WorldChunk chunk, boolean markPendingResend) {
        WorldEngine world = engine.getOrCreate(level);
        if (world == null) return false;

        List<Integer> pendingSectionYs = markPendingResend ? markPendingChunkSections(level, chunk) : List.of();

        boolean enqueued = engine.getIngestService().enqueueIngest(world, chunk);
        if (!enqueued && !pendingSectionYs.isEmpty()) {
            clearPendingChunkSections(level.getRegistryKey().getValue(), chunk, pendingSectionYs);
        }
        return enqueued;
    }

    public boolean revoxelizeChunk(ServerWorld level, WorldChunk chunk) {
        return ingestChunk(level, chunk, false);
    }

    private List<Integer> markPendingChunkSections(ServerWorld level, WorldChunk chunk) {
        Identifier dim = level.getRegistryKey().getValue();
        List<Integer> pendingSectionYs = new ArrayList<>();
        int chunkSectionY = chunk.getBottomSectionCoord() - 1;
        int lastWorldSecY = Integer.MIN_VALUE;
        for (var ignored : chunk.getSectionArray()) {
            chunkSectionY++;
            int worldSecY = chunkSectionY >> 1;
            if (worldSecY == lastWorldSecY) {
                continue;
            }

            lastWorldSecY = worldSecY;
            pendingSectionYs.add(worldSecY);
            streamingService.markChunkPendingInitialLoad(dim, chunk.getPos().x, worldSecY, chunk.getPos().z);
        }
        return pendingSectionYs;
    }

    private void clearPendingChunkSections(Identifier dimension, WorldChunk chunk, List<Integer> pendingSectionYs) {
        for (int worldSecY : pendingSectionYs) {
            streamingService.clearChunkPendingDirty(dimension, chunk.getPos().x, worldSecY, chunk.getPos().z);
        }
    }

    private void scheduleRetry(ServerWorld level, WorldChunk chunk) {
        pendingChunkRetries.put(
                new PendingChunk(level.getRegistryKey().getValue(), chunk.getPos().x, chunk.getPos().z),
                currentTick + RETRY_INTERVAL_TICKS
        );
    }

    private void onServerTick(MinecraftServer server) {
        currentTick++;
        if (pendingChunkRetries.isEmpty()) {
            return;
        }

        for (Map.Entry<PendingChunk, Long> entry : pendingChunkRetries.entrySet()) {
            if (entry.getValue() > currentTick) {
                continue;
            }

            PendingChunk pendingChunk = entry.getKey();
            ServerWorld level = findLevel(server, pendingChunk.dimension());
            if (level == null) {
                pendingChunkRetries.remove(pendingChunk, entry.getValue());
                continue;
            }

            WorldChunk chunk = level.getChunkManager().getWorldChunk(pendingChunk.chunkX(), pendingChunk.chunkZ(), false);
            if (chunk == null) {
                pendingChunkRetries.remove(pendingChunk, entry.getValue());
                continue;
            }

            if (ingestChunk(level, chunk, true)) {
                pendingChunkRetries.remove(pendingChunk, entry.getValue());
                continue;
            }

            pendingChunkRetries.replace(pendingChunk, entry.getValue(), currentTick + RETRY_INTERVAL_TICKS);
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
}
