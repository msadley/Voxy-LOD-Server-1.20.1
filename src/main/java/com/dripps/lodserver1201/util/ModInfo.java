package com.dripps.lodserver1201.util;

import net.fabricmc.loader.api.FabricLoader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ModInfo {
    private ModInfo() {
    }

    private static final Pattern MAJOR_MINOR = Pattern.compile("^(\\d+)\\.(\\d+)");

    public static String getVersion() {
        return FabricLoader.getInstance().getModContainer("lodserver1201")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
    }

    // compares major.minor only (patch is defined as always wire-compatible per the project's
    // version bump policy) - an unparsable version (e.g. "unknown", or a pre-handshake client
    // that can't even be asked its version) is treated as incompatible rather than assumed safe
    public static boolean isCompatibleWithLocal(String otherVersion) {
        String local = majorMinor(getVersion());
        String other = majorMinor(otherVersion);
        return local != null && local.equals(other);
    }

    private static String majorMinor(String version) {
        if (version == null) return null;
        Matcher m = MAJOR_MINOR.matcher(version);
        return m.find() ? m.group(1) + "." + m.group(2) : null;
    }
}
