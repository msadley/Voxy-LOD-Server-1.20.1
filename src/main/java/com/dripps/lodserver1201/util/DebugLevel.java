package com.dripps.lodserver1201.util;

public enum DebugLevel {
    OFF(0, "Off"),
    SUMMARY(1, "Summary"),
    VERBOSE(2, "Verbose"),
    TRACE(3, "Trace");

    public final int level;
    public final String label;

    DebugLevel(int level, String label) {
        this.level = level;
        this.label = label;
    }

    public static DebugLevel fromLevel(int level) {
        for (DebugLevel d : values()) {
            if (d.level == level) {
                return d;
            }
        }
        return OFF;
    }

    public static int clamp(int level) {
        return Math.max(OFF.level, Math.min(TRACE.level, level));
    }

    public static String[] legendLines() {
        String[] lines = new String[values().length];
        DebugLevel[] all = values();
        for (int i = 0; i < all.length; i++) {
            lines[i] = all[i].level + ": " + all[i].label;
        }
        return lines;
    }
}
