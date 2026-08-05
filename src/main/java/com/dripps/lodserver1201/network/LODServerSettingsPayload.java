package com.dripps.lodserver1201.network;

import net.minecraft.network.PacketByteBuf;

public record LODServerSettingsPayload(int maxLodStreamRadius, int maxSectionsPerTick) {

    public static void write(PacketByteBuf buf, LODServerSettingsPayload payload) {
        buf.writeVarInt(payload.maxLodStreamRadius);
        buf.writeVarInt(payload.maxSectionsPerTick);
    }

    public static LODServerSettingsPayload read(PacketByteBuf buf) {
        int maxLodStreamRadius = buf.readVarInt();
        int maxSectionsPerTick = buf.readVarInt();
        return new LODServerSettingsPayload(maxLodStreamRadius, maxSectionsPerTick);
    }
}
