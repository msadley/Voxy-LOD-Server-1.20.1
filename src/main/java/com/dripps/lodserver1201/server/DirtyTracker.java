package com.dripps.lodserver1201.server;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.world.chunk.WorldChunk;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

// waits a few ticks before pushing dirty updates to avoid thrashing
public class DirtyTracker {
    public static volatile DirtyTracker INSTANCE;

    private final ConcurrentHashMap<DirtySection, Boolean> dirtySections = new ConcurrentHashMap<>();
    private final ChunkVoxelizer voxelizer;
    private final LodStreamingService streamingService;
    private volatile int flushInterval;
    private volatile boolean enabled;
    private int tickCounter = 0;

    private record DirtySection(Identifier dimension, int chunkX, int sectionY, int chunkZ) {}
    private record ChunkPosDim(Identifier dimension, int chunkX, int chunkZ) {}

    public DirtyTracker(ChunkVoxelizer voxelizer, LodStreamingService streamingService, int flushInterval, boolean enabled) {
        this.voxelizer = voxelizer;
        this.streamingService = streamingService;
        this.flushInterval = flushInterval;
        this.enabled = enabled;
    }

    public void reload(com.dripps.lodserver1201.config.LodServerConfig config) {
        this.flushInterval = Math.max(1, config.dirtyTrackingInterval);
        this.enabled = config.dirtyTrackingEnabled;
        if (!this.enabled) {
            dirtySections.clear();
        }
    }

    public void markDirty(ServerWorld level, int chunkX, int blockY, int chunkZ) {
        if (!enabled) {
            return;
        }
        Identifier dim = level.getRegistryKey().getValue();
        int sectionY = blockY >> 5;
        DirtySection dirtySection = new DirtySection(dim, chunkX, sectionY, chunkZ);
        dirtySections.put(dirtySection, Boolean.TRUE);
    }

    public void tick(MinecraftServer server) {
        if (!enabled) {
            return;
        }
        if (++tickCounter < flushInterval) {
            return;
        }
        tickCounter = 0;

        if (dirtySections.isEmpty()) {
            return;
        }

        Set<DirtySection> toProcess = ConcurrentHashMap.newKeySet();
        var iter = dirtySections.keySet().iterator();
        while (iter.hasNext()) {
            toProcess.add(iter.next());
            iter.remove();
        }

        HashMap<ChunkPosDim, Set<Integer>> sectionsByChunk = new HashMap<>();
        for (DirtySection ds : toProcess) {
            ChunkPosDim cpd = new ChunkPosDim(ds.dimension, ds.chunkX, ds.chunkZ);
            sectionsByChunk.computeIfAbsent(cpd, ignored -> new HashSet<>()).add(ds.sectionY);
        }

        for (var entry : sectionsByChunk.entrySet()) {
            ChunkPosDim chunkPos = entry.getKey();
            ServerWorld level = findLevel(server, chunkPos.dimension);
            if (level == null) continue;

            WorldChunk chunk = level.getChunkManager().getWorldChunk(chunkPos.chunkX, chunkPos.chunkZ, false);
            if (chunk == null) continue;

            for (int sectionY : entry.getValue()) {
                streamingService.markChunkPendingDirty(chunkPos.dimension, chunkPos.chunkX, sectionY, chunkPos.chunkZ);
            }

            if (!voxelizer.revoxelizeChunk(level, chunk)) {
                for (int sectionY : entry.getValue()) {
                    streamingService.clearChunkPendingDirty(chunkPos.dimension, chunkPos.chunkX, sectionY, chunkPos.chunkZ);
                }
            }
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
