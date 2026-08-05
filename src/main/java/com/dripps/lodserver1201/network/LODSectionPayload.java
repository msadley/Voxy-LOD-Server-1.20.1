package com.dripps.lodserver1201.network;

import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.Identifier;

// single level 0 LOD section: dimension id, section position key, a LUT of vanilla registry ids, and an index array
public record LODSectionPayload(
        Identifier dimension,
        long sectionKey,
        int[] lutBlockStateIds,
        int[] lutBiomeIds,
        byte[] lutLight,
        short[] indexArray
) {

    public static void write(PacketByteBuf buf, LODSectionPayload payload) {
        buf.writeIdentifier(payload.dimension);
        buf.writeLong(payload.sectionKey);

        int lutLen = payload.lutBlockStateIds.length;
        buf.writeVarInt(lutLen);
        for (int i = 0; i < lutLen; i++) {
            buf.writeVarInt(payload.lutBlockStateIds[i]);
            buf.writeVarInt(payload.lutBiomeIds[i]);
            buf.writeByte(payload.lutLight[i]);
        }

        int bitsPerEntry = Math.max(1, 32 - Integer.numberOfLeadingZeros(Math.max(lutLen - 1, 0)));
        int entriesPerLong = 64 / bitsPerEntry;
        int longCount = (payload.indexArray.length + entriesPerLong - 1) / entriesPerLong;

        buf.writeVarInt(payload.indexArray.length);
        buf.writeByte(bitsPerEntry);
        for (int li = 0; li < longCount; li++) {
            long packed = 0L;
            int base = li * entriesPerLong;
            for (int ei = 0; ei < entriesPerLong && base + ei < payload.indexArray.length; ei++) {
                packed |= ((long) (payload.indexArray[base + ei] & 0xFFFF)) << (ei * bitsPerEntry);
            }
            buf.writeLong(packed);
        }
    }

    public static LODSectionPayload read(PacketByteBuf buf) {
        Identifier dimension = buf.readIdentifier();
        long sectionKey = buf.readLong();

        int lutLen = buf.readVarInt();
        int[] blockStateIds = new int[lutLen];
        int[] biomeIds = new int[lutLen];
        byte[] light = new byte[lutLen];
        for (int i = 0; i < lutLen; i++) {
            blockStateIds[i] = buf.readVarInt();
            biomeIds[i] = buf.readVarInt();
            light[i] = buf.readByte();
        }

        int indexLen = buf.readVarInt();
        int bitsPerEntry = buf.readByte() & 0xFF;
        int entriesPerLong = 64 / bitsPerEntry;
        long mask = (1L << bitsPerEntry) - 1;
        short[] indexArray = new short[indexLen];
        int idx = 0;
        while (idx < indexLen) {
            long packed = buf.readLong();
            for (int ei = 0; ei < entriesPerLong && idx < indexLen; ei++, idx++) {
                indexArray[idx] = (short) ((packed >> (ei * bitsPerEntry)) & mask);
            }
        }

        return new LODSectionPayload(dimension, sectionKey, blockStateIds, biomeIds, light, indexArray);
    }
}
