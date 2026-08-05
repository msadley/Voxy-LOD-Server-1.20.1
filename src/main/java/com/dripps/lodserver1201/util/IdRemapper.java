package com.dripps.lodserver1201.util;

import me.cortex.voxy.common.world.other.Mapper;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import net.minecraft.world.biome.Biome;

public class IdRemapper {

    // get vanilla block state registry id from a voxy mapper long id
    public static int toVanillaBlockStateId(Mapper mapper, long mappingId) {
        int blockId = Mapper.getBlockId(mappingId);
        if (blockId == 0) return 0; // air
        BlockState state = mapper.getBlockStateFromBlockId(blockId);
        return Block.STATE_IDS.getRawId(state);
    }

    // version that takes a pre fetched registry, safe to call off-thread
    public static int toVanillaBiomeIdFromMapper(Mapper mapper, long mappingId, Registry<Biome> biomeRegistry) {
        int biomeId = Mapper.getBiomeId(mappingId);
        Mapper.BiomeEntry[] entries = mapper.getBiomeEntries();
        if (biomeId >= entries.length) return 0;
        String biomeName = entries[biomeId].biome;
        if (biomeName == null) return 0;
        Identifier biomeKey = Identifier.tryParse(biomeName);
        if (biomeKey == null) return 0;
        Biome biome = biomeRegistry.get(biomeKey);
        if (biome == null) return 0;
        return biomeRegistry.getRawId(biome);
    }

    public static int getLightFromMapping(long mappingId) {
        return Mapper.getLightId(mappingId);
    }
}
