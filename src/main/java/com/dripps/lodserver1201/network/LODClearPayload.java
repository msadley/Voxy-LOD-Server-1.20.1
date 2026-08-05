package com.dripps.lodserver1201.network;

import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.Identifier;

import java.util.Optional;

// tells client to clear cached lods for a dimension or all dimensions
public record LODClearPayload(Optional<Identifier> dimension) {

    public static LODClearPayload clearDimension(Identifier dimension) {
        return new LODClearPayload(Optional.of(dimension));
    }

    public static void write(PacketByteBuf buf, LODClearPayload payload) {
        buf.writeBoolean(payload.dimension.isPresent());
        payload.dimension.ifPresent(buf::writeIdentifier);
    }

    public static LODClearPayload read(PacketByteBuf buf) {
        boolean hasDimension = buf.readBoolean();
        Optional<Identifier> dimension = hasDimension ? Optional.of(buf.readIdentifier()) : Optional.empty();
        return new LODClearPayload(dimension);
    }
}
