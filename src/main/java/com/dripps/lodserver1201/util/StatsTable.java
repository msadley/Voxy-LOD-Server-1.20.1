package com.dripps.lodserver1201.util;

import net.minecraft.text.MutableText;

// consistent table formatting shared by every /lodserver(-c) status command, so output looks
// the same regardless of which side or scope (global vs per-player) it's for - header labels
// in plain gray, values in blue (9) since they're generic output with no other specific color
public final class StatsTable {
    private StatsTable() {
    }

    public static MutableText format(PacketStatsTracker.Snapshot snap) {
        MutableText header = TextUtil.plain(String.format("%6s %6s %6s %6s %6s", "Total", "1m", "5m", "15m", "30m"));
        MutableText row = TextUtil.variable(String.format("%6d", snap.total()))
                .append(TextUtil.plain(" "))
                .append(TextUtil.variable(String.format("%6d", snap.last1m())))
                .append(TextUtil.plain(" "))
                .append(TextUtil.variable(String.format("%6d", snap.last5m())))
                .append(TextUtil.plain(" "))
                .append(TextUtil.variable(String.format("%6d", snap.last15m())))
                .append(TextUtil.plain(" "))
                .append(TextUtil.variable(String.format("%6d", snap.last30m())));
        return TextUtil.joinLines(header, row);
    }
}
