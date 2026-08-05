package com.dripps.lodserver1201.network;

import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.List;

// batch of lod sections sent together for efficiency
public record LODBulkPayload(
        Identifier dimension,
        List<LODSectionPayload> sections
) {

    public static void write(PacketByteBuf buf, LODBulkPayload payload) {
        buf.writeIdentifier(payload.dimension);
        buf.writeVarInt(payload.sections.size());
        for (LODSectionPayload section : payload.sections) {
            LODSectionPayload.write(buf, section);
        }
    }

    public static LODBulkPayload read(PacketByteBuf buf) {
        Identifier dimension = buf.readIdentifier();
        int count = buf.readVarInt();
        List<LODSectionPayload> sections = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            sections.add(LODSectionPayload.read(buf));
        }
        return new LODBulkPayload(dimension, sections);
    }
}
