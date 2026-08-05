package com.dripps.lodserver1201.network;

import net.minecraft.network.PacketByteBuf;

public record LODReadyPayload(String clientVersion) {

    public static void write(PacketByteBuf buf, LODReadyPayload payload) {
        buf.writeString(payload.clientVersion);
    }

    public static LODReadyPayload read(PacketByteBuf buf) {
        return new LODReadyPayload(buf.readString());
    }
}
