package com.dripps.lodserver1201;

import com.dripps.lodserver1201.config.LodServerConfig;
import com.dripps.lodserver1201.server.ChunkVoxelizer;
import com.dripps.lodserver1201.server.DirtyTracker;
import com.dripps.lodserver1201.server.LodServerCommands;
import com.dripps.lodserver1201.server.LodStreamingService;
import com.dripps.lodserver1201.server.ServerLodEngine;
import com.dripps.lodserver1201.server.WorldImportCoordinator;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.util.WorldSavePath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LodServer1201 implements ModInitializer {
    public static final String MOD_ID = "lodserver1201";
    public static final Logger LOGGER = LoggerFactory.getLogger("Voxy LOD Server");

    private static LodServerConfig config;
    private ServerLodEngine lodEngine;
    private ChunkVoxelizer chunkVoxelizer;
    private LodStreamingService streamingService;
    private DirtyTracker dirtyTracker;
    private WorldImportCoordinator importCoordinator;

    public static LodServerConfig getConfig() {
        return config;
    }

    // re-reads voxylodserver.json from disk and applies the values live wherever that's
    // actually safe (streaming radius/limits, tick interval, dirty tracking, chunk-load
    // ingestion, debug level, worker thread count). does not require a server restart.
    public String reloadConfig() {
        config = LodServerConfig.load();

        if (lodEngine == null || streamingService == null || chunkVoxelizer == null) {
            return "config reloaded (server engine not running yet, values will apply once it starts)";
        }

        lodEngine.updateDedicatedThreadsCount(config.workerThreads);
        streamingService.reload(config);
        chunkVoxelizer.reload(config);
        if (dirtyTracker != null) {
            dirtyTracker.reload(config);
        }

        return "config reloaded: lodStreamRadius=" + config.lodStreamRadius
                + ", maxSectionsPerTickPerPlayer=" + config.maxSectionsPerTickPerPlayer
                + ", tickInterval=" + config.tickInterval
                + ", workerThreads=" + config.workerThreads
                + ", generateOnChunkLoad=" + config.generateOnChunkLoad
                + ", dirtyTrackingEnabled=" + config.dirtyTrackingEnabled
                + ", dirtyTrackingInterval=" + config.dirtyTrackingInterval
                + ", debugStatusIntervalSeconds=" + config.debugStatusIntervalSeconds
                + ", debugLevel=" + config.debugLevel;
    }

    @Override
    public void onInitialize() {
        config = LodServerConfig.load();
        LOGGER.info("[Voxy LOD Server] initialized");

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                LodServerCommands.register(dispatcher, () -> importCoordinator, this::reloadConfig, () -> streamingService));

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (!server.isDedicated()) {
                LOGGER.info("[Voxy LOD Server] disabled in singleplayer.");
                return;
            }

            var worldPath = server.getSavePath(WorldSavePath.ROOT);
            lodEngine = new ServerLodEngine(worldPath);
            lodEngine.updateDedicatedThreadsCount(config.workerThreads);
            streamingService = new LodStreamingService(lodEngine, config);
            streamingService.register();
            chunkVoxelizer = new ChunkVoxelizer(lodEngine, streamingService, config);
            chunkVoxelizer.register();
            importCoordinator = new WorldImportCoordinator(lodEngine, streamingService);
            streamingService.setImportCoordinator(importCoordinator);
            // always constructed (rather than gated on dirtyTrackingEnabled) so that flag stays
            // live-toggleable via /lodserver reloadconfig without needing a restart
            dirtyTracker = new DirtyTracker(chunkVoxelizer, streamingService, config.dirtyTrackingInterval, config.dirtyTrackingEnabled);
            DirtyTracker.INSTANCE = dirtyTracker;
            ServerTickEvents.END_SERVER_TICK.register(dirtyTracker::tick);
            LOGGER.info("[Voxy LOD Server] engine started for world: {}", worldPath);
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (lodEngine != null) {
                LOGGER.info("[Voxy LOD Server] shutting down engine");
                DirtyTracker.INSTANCE = null;
                dirtyTracker = null;
                if (importCoordinator != null) importCoordinator.shutdown();
                if (streamingService != null) {
                    streamingService.logShutdownDebugStatus();
                    streamingService.shutdown();
                }
                lodEngine.shutdown();
                lodEngine = null;
                chunkVoxelizer = null;
                streamingService = null;
                importCoordinator = null;
            }
        });

        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((player, origin, destination) -> {
            if (streamingService != null) {
                streamingService.onDimensionChange(player, destination);
            }
        });
    }
}
