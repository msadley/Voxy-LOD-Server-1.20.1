package com.dripps.lodserver1201.client;

import com.dripps.lodserver1201.network.LODBulkPayload;
import com.dripps.lodserver1201.network.LODClearPayload;
import com.dripps.lodserver1201.network.LODReadyPayload;
import com.dripps.lodserver1201.network.LODSectionPayload;
import com.dripps.lodserver1201.network.LODServerSettingsPayload;
import com.dripps.lodserver1201.network.LodNetworking;
import com.dripps.lodserver1201.network.PreSerializedLodPayload;
import com.dripps.lodserver1201.util.DebugLevel;
import com.dripps.lodserver1201.util.ModInfo;
import com.dripps.lodserver1201.util.RateLimitedCounter;
import me.cortex.voxy.common.voxelization.VoxelizedSection;
import me.cortex.voxy.common.voxelization.WorldConversionFactory;
import me.cortex.voxy.common.world.WorldEngine;
import me.cortex.voxy.common.world.WorldUpdater;
import me.cortex.voxy.common.world.other.Mapper;
import me.cortex.voxy.commonImpl.VoxyCommon;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.world.biome.Biome;

public class ClientLodReceiver {
    // throttles the "received N LOD section(s)" debug log line to at most one summary line
    // every 5s instead of one line per packet
    private static final RateLimitedCounter receivedLogThrottle = new RateLimitedCounter();

    public static void register() {
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            ClientLodSettings.prepareForCurrentConnection();
            PacketByteBuf buf = PacketByteBufs.create();
            LODReadyPayload.write(buf, new LODReadyPayload(ModInfo.getVersion()));
            ClientPlayNetworking.send(LodNetworking.LOD_READY, buf);
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ClientLodSettings.reset();
        });

        ClientPlayNetworking.registerGlobalReceiver(LodNetworking.LOD_SERVER_SETTINGS, (client, handler, buf, responseSender) -> {
            LODServerSettingsPayload payload = LODServerSettingsPayload.read(buf);
            client.execute(() -> ClientLodSettings.applyServerSettings(payload.maxLodStreamRadius(), payload.maxSectionsPerTick()));
        });

        ClientPlayNetworking.registerGlobalReceiver(LodNetworking.LOD_BULK, (client, handler, buf, responseSender) -> {
            PreSerializedLodPayload payload = PreSerializedLodPayload.read(buf);
            client.execute(() -> {
                ClientWorld level = MinecraftClient.getInstance().world;
                if (level == null) return;
                LODBulkPayload bulk = payload.decodeBulk();
                ClientLodSettings.getReceivedStats().recordEvent(bulk.sections().size());
                if (ClientLodSettings.isDebugLevelAtLeast(DebugLevel.VERBOSE)) {
                    long throttleMillis = ClientLodSettings.getDebugLogThrottleMillis();
                    long flushed = receivedLogThrottle.addAndMaybeFlush(bulk.sections().size(), throttleMillis);
                    if (flushed >= 0) {
                        LodClient1201.LOGGER.info("[Voxy LOD Server] Debug {}: received {} LOD section(s) in the last {}s",
                                DebugLevel.VERBOSE.level, flushed, throttleMillis / 1000L);
                    }
                }
                for (LODSectionPayload section : bulk.sections()) {
                    handleSection(section);
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(LodNetworking.LOD_CLEAR, (client, handler, buf, responseSender) -> {
            LODClearPayload payload = LODClearPayload.read(buf);
            client.execute(() -> handleClear(payload));
        });
    }

    private static void handleSection(LODSectionPayload payload) {
        var instance = VoxyCommon.getInstance();
        if (instance == null) return;

        ClientWorld level = MinecraftClient.getInstance().world;
        if (level == null) return;

        WorldIdentifier worldId = WorldIdentifier.of(level);
        if (worldId == null) return;

        WorldEngine engine = instance.getOrCreate(worldId);
        if (engine == null) return;
        Mapper mapper = engine.getMapper();

        long[] remappedLut = remapLut(payload.lutBlockStateIds(), payload.lutBiomeIds(),
                payload.lutLight(), mapper, level);

        int secX = WorldEngine.getX(payload.sectionKey());
        int secY = WorldEngine.getY(payload.sectionKey());
        int secZ = WorldEngine.getZ(payload.sectionKey());

        short[] indexArray = payload.indexArray();

        // split 32x32x32 world section into 8 VoxelizedSections (16x16x16 each)
        for (int oy = 0; oy < 2; oy++) {
            for (int oz = 0; oz < 2; oz++) {
                for (int ox = 0; ox < 2; ox++) {
                    VoxelizedSection vs = VoxelizedSection.createEmpty();
                    vs.setPosition(secX * 2 + ox, secY * 2 + oy, secZ * 2 + oz);

                    int nonAirCount = 0;
                    for (int vy = 0; vy < 16; vy++) {
                        for (int vz = 0; vz < 16; vz++) {
                            for (int vx = 0; vx < 16; vx++) {
                                int wsIdx = ((oy * 16 + vy) << 10) | ((oz * 16 + vz) << 5) | (ox * 16 + vx);
                                int vsIdx = (vy << 8) | (vz << 4) | vx;
                                long id = remappedLut[indexArray[wsIdx] & 0xFFFF];
                                vs.section[vsIdx] = id;
                                if (!Mapper.isAir(id)) nonAirCount++;
                            }
                        }
                    }
                    vs.lvl0NonAirCount = nonAirCount;

                    WorldConversionFactory.mipSection(vs, mapper);
                    WorldUpdater.insertUpdate(engine, vs);
                }
            }
        }
    }

    private static long[] remapLut(int[] blockStateIds, int[] biomeIds, byte[] light,
                                    Mapper mapper, ClientWorld level) {
        Registry<Biome> biomeRegistry = level.getRegistryManager().get(RegistryKeys.BIOME);
        long[] remapped = new long[blockStateIds.length];

        for (int i = 0; i < blockStateIds.length; i++) {
            BlockState state = Block.STATE_IDS.get(blockStateIds[i]);
            int clientBlockId = (state != null) ? mapper.getIdForBlockState(state) : 0;

            RegistryEntry<Biome> biomeEntry = biomeRegistry.getEntry(biomeIds[i]).orElse(null);
            int clientBiomeId = (biomeEntry != null) ? mapper.getIdForBiome(biomeEntry) : 0;

            remapped[i] = Mapper.composeMappingId(light[i], clientBlockId, clientBiomeId);
        }

        return remapped;
    }

    private static void handleClear(LODClearPayload payload) {
        // dimension change clear is handled by voxy itself when the world changes
        // this is a signal from the server to reset any cached state
    }
}
