package com.dripps.lodserver1201.server;

import com.dripps.lodserver1201.LodServer1201;
import me.cortex.voxy.common.StorageConfigUtil;
import me.cortex.voxy.common.config.ConfigBuildCtx;
import me.cortex.voxy.common.config.section.SectionSerializationStorage;
import me.cortex.voxy.common.config.section.SectionStorage;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.commonImpl.VoxyInstance;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;

import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

public class ServerLodEngine extends VoxyInstance {
    public interface DirtySectionListener {
        void onSectionDirty(Identifier dimension, long sectionKey);
    }

    private final Path basePath;
    private final SectionSerializationStorage.Config storageConfig;
    private final ConcurrentHashMap<WorldIdentifier, Identifier> dimensionsByWorld = new ConcurrentHashMap<>();
    private volatile DirtySectionListener dirtySectionListener;

    public ServerLodEngine(Path worldFolder) {
        super();
        this.basePath = worldFolder.resolve("lodserver1201");
        this.storageConfig = StorageConfigUtil.createDefaultSerializer();
        this.updateDedicatedThreads();
        LodServer1201.LOGGER.info("server lod engine started, storage at {}", this.basePath);
    }

    public void updateDedicatedThreadsCount(int threads) {
        this.setNumThreads(threads);
    }

    // used by debug status logging to report disk usage - best effort only
    public Path getBasePath() {
        return this.basePath;
    }

    public void setDirtySectionListener(DirtySectionListener dirtySectionListener) {
        this.dirtySectionListener = dirtySectionListener;
    }

    public WorldEngine getOrCreate(ServerWorld level) {
        WorldIdentifier worldId = WorldIdentifier.of(level);
        if (worldId == null) {
            return null;
        }
        return this.getOrCreate(worldId, level.getRegistryKey().getValue());
    }

    public WorldEngine getOrCreate(WorldIdentifier identifier, Identifier dimension) {
        if (identifier == null || !this.isRunning()) {
            return null;
        }
        this.dimensionsByWorld.put(identifier, dimension);
        WorldEngine world;
        try {
            world = super.getOrCreate(identifier);
        } catch (Exception e) {
            LodServer1201.LOGGER.error("couldnt get or create world for {}, this is prolly a leaked lock in VoxyInstance", identifier, e);
            return null;
        }
        if (world == null) {
            return null;
        }
        this.attachDirtyCallback(identifier, world);
        return world;
    }

    @Override
    public WorldEngine getOrCreate(WorldIdentifier identifier) {
        if (!this.isRunning()) {
            return null;
        }
        WorldEngine world;
        try {
            world = super.getOrCreate(identifier);
        } catch (Exception e) {
            LodServer1201.LOGGER.error("couldnt get or create world for {}, this is prolly a leaked lock in VoxyInstance", identifier, e);
            return null;
        }
        if (world == null) {
            return null;
        }
        this.attachDirtyCallback(identifier, world);
        return world;
    }

    @Override
    protected SectionStorage createStorage(WorldIdentifier identifier) {
        var ctx = new ConfigBuildCtx();
        ctx.setProperty(ConfigBuildCtx.BASE_SAVE_PATH, this.basePath.toString());
        ctx.setProperty(ConfigBuildCtx.WORLD_IDENTIFIER, identifier.getWorldId());
        ctx.pushPath(ConfigBuildCtx.DEFAULT_STORAGE_PATH);
        return this.storageConfig.build(ctx);
    }

    private void attachDirtyCallback(WorldIdentifier identifier, WorldEngine world) {
        if (world == null) {
            return;
        }

        Identifier dimension = this.dimensionsByWorld.get(identifier);
        DirtySectionListener listener = this.dirtySectionListener;
        if (dimension == null || listener == null) {
            return;
        }

        world.setDirtyCallback((section, updateFlags, neighborMsk) -> {
            if (section.lvl != 0) {
                return;
            }
            listener.onSectionDirty(dimension, section.key);
        });
    }
}
