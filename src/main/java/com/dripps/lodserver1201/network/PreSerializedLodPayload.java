package com.dripps.lodserver1201.network;

import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;

// wraps a pre-serialized LODBulkPayload's bytes so the heavy encoding happens
// on the streaming thread instead of the server tick thread
public record PreSerializedLodPayload(byte[] data) {

    public static void write(PacketByteBuf buf, PreSerializedLodPayload payload) {
        buf.writeByteArray(payload.data);
    }

    public static PreSerializedLodPayload read(PacketByteBuf buf) {
        return new PreSerializedLodPayload(buf.readByteArray());
    }

    public static PreSerializedLodPayload fromBulk(LODBulkPayload bulk) {
        PacketByteBuf buf = new PacketByteBuf(Unpooled.buffer());
        try {
            LODBulkPayload.write(buf, bulk);
            byte[] bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            return new PreSerializedLodPayload(bytes);
        } finally {
            buf.release();
        }
    }

    public LODBulkPayload decodeBulk() {
        PacketByteBuf buf = new PacketByteBuf(Unpooled.wrappedBuffer(data));
        try {
            return LODBulkPayload.read(buf);
        } finally {
            buf.release();
        }
    }
}
