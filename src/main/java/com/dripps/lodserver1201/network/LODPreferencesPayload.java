package com.dripps.lodserver1201.network;

import net.minecraft.network.PacketByteBuf;

public record LODPreferencesPayload(boolean enabled, int lodStreamRadius, int maxSectionsPerTick, String clientVersion) {

    public static void write(PacketByteBuf buf, LODPreferencesPayload payload) {
        buf.writeBoolean(payload.enabled);
        buf.writeVarInt(payload.lodStreamRadius);
        buf.writeVarInt(payload.maxSectionsPerTick);
        buf.writeString(payload.clientVersion);
    }

    public static LODPreferencesPayload read(PacketByteBuf buf) {
        boolean enabled = buf.readBoolean();
        int lodStreamRadius = buf.readVarInt();
        int maxSectionsPerTick = buf.readVarInt();
        String clientVersion = buf.readString();
        return new LODPreferencesPayload(enabled, lodStreamRadius, maxSectionsPerTick, clientVersion);
    }
}
