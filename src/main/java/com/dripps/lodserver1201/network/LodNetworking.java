package com.dripps.lodserver1201.network;

import net.minecraft.util.Identifier;

// channel ids shared between the main (server) and client source sets.
// old (pre-1.20.5) Fabric Networking API v1 needs no separate payload-type
// registration step, so this is just the shared identifier list; actual
// receivers are registered directly by whoever needs them.
public class LodNetworking {
    public static final Identifier LOD_BULK = new Identifier("lodserver1201", "lod_bulk");
    public static final Identifier LOD_CLEAR = new Identifier("lodserver1201", "lod_clear");
    public static final Identifier LOD_PREFERENCES = new Identifier("lodserver1201", "lod_preferences");
    public static final Identifier LOD_READY = new Identifier("lodserver1201", "lod_ready");
    public static final Identifier LOD_SERVER_SETTINGS = new Identifier("lodserver1201", "lod_server_settings");
}
