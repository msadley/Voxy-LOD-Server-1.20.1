package com.dripps.lodserver1201.server;

import com.dripps.lodserver1201.LodServer1201;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.util.Identifier;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

public final class LodSyncStateStore {
    private static final int MAGIC = 0x564C5353; // "VLSS"
    private static final int FORMAT_VERSION = 1;

    private final Path rootDir;
    private final Path serverFile;
    private final Path playersDir;

    public record ServerState(
            Map<Identifier, Integer> dimImportEpochs,
            Map<Identifier, Long2IntOpenHashMap> sectionVersions
    ) {
        public static ServerState empty() {
            return new ServerState(Map.of(), Map.of());
        }
    }

    public record PlayerDimensionState(int importEpoch, Long2IntOpenHashMap sentVersions) {
    }

    public LodSyncStateStore(Path baseDir) {
        this.rootDir = baseDir;
        this.serverFile = baseDir.resolve("server_versions.dat.gz");
        this.playersDir = baseDir.resolve("players");
    }

    public ServerState loadServerState() {
        if (!Files.isRegularFile(serverFile)) {
            return ServerState.empty();
        }
        try {
            Map<Identifier, PlayerDimensionState> raw = readStateFile(serverFile);
            Map<Identifier, Integer> epochs = new HashMap<>(raw.size());
            Map<Identifier, Long2IntOpenHashMap> versions = new HashMap<>(raw.size());
            for (var entry : raw.entrySet()) {
                epochs.put(entry.getKey(), entry.getValue().importEpoch());
                versions.put(entry.getKey(), entry.getValue().sentVersions());
            }
            return new ServerState(epochs, versions);
        } catch (IOException e) {
            LodServer1201.LOGGER.warn("Failed to load LOD server sync state from {}, starting fresh", serverFile, e);
            return ServerState.empty();
        }
    }

    public void saveServerState(ServerState state) {
        Map<Identifier, PlayerDimensionState> combined = new HashMap<>();
        for (var entry : state.dimImportEpochs().entrySet()) {
            Long2IntOpenHashMap versions = state.sectionVersions().get(entry.getKey());
            if (versions == null) {
                versions = new Long2IntOpenHashMap();
                versions.defaultReturnValue(0);
            }
            combined.put(entry.getKey(), new PlayerDimensionState(entry.getValue(), versions));
        }
        for (var entry : state.sectionVersions().entrySet()) {
            if (!combined.containsKey(entry.getKey())) {
                combined.put(entry.getKey(), new PlayerDimensionState(0, entry.getValue()));
            }
        }
        try {
            writeStateFile(serverFile, combined);
        } catch (IOException e) {
            LodServer1201.LOGGER.warn("Failed to save LOD server sync state to {}", serverFile, e);
        }
    }

    public Map<Identifier, PlayerDimensionState> loadPlayerState(UUID playerId) {
        Path file = playerFile(playerId);
        if (!Files.isRegularFile(file)) {
            return Map.of();
        }
        try {
            return readStateFile(file);
        } catch (IOException e) {
            LodServer1201.LOGGER.warn("Failed to load LOD sync state for player {} from {}, starting fresh", playerId, file, e);
            return Map.of();
        }
    }

    public void savePlayerState(UUID playerId, Map<Identifier, PlayerDimensionState> state) {
        Path file = playerFile(playerId);
        try {
            writeStateFile(file, state);
        } catch (IOException e) {
            LodServer1201.LOGGER.warn("Failed to save LOD sync state for player {} to {}", playerId, file, e);
        }
    }

    public boolean deletePlayerState(UUID playerId) {
        Path file = playerFile(playerId);
        try {
            return Files.deleteIfExists(file);
        } catch (IOException e) {
            LodServer1201.LOGGER.warn("Failed to delete LOD sync state for player {} at {}", playerId, file, e);
            return false;
        }
    }

    private Path playerFile(UUID playerId) {
        return playersDir.resolve(playerId.toString() + ".dat.gz");
    }

    private Map<Identifier, PlayerDimensionState> readStateFile(Path file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file))))) {
            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IOException("Invalid LOD sync state magic: 0x" + Integer.toHexString(magic));
            }
            int formatVersion = in.readInt();
            if (formatVersion != FORMAT_VERSION) {
                throw new IOException("Unsupported LOD sync state format version: " + formatVersion);
            }
            int dimCount = in.readInt();
            if (dimCount < 0 || dimCount > 256) {
                throw new IOException("Invalid dimension count in LOD sync state: " + dimCount);
            }

            Map<Identifier, PlayerDimensionState> result = new HashMap<>(dimCount);
            for (int d = 0; d < dimCount; d++) {
                String dimStr = in.readUTF();
                int importEpoch = in.readInt();
                int entryCount = in.readInt();
                if (entryCount < 0) {
                    throw new IOException("Negative entry count for dimension " + dimStr + ": " + entryCount);
                }

                Long2IntOpenHashMap map = new Long2IntOpenHashMap(Math.max(16, entryCount));
                map.defaultReturnValue(-1);
                for (int i = 0; i < entryCount; i++) {
                    long sectionKey = in.readLong();
                    int version = in.readInt();
                    map.put(sectionKey, version);
                }

                Identifier dim = Identifier.tryParse(dimStr);
                if (dim != null) {
                    result.put(dim, new PlayerDimensionState(importEpoch, map));
                } else {
                    LodServer1201.LOGGER.warn("Skipping invalid dimension identifier '{}' in {}", dimStr, file);
                }
            }
            return result;
        }
    }

    private void writeStateFile(Path target, Map<Identifier, PlayerDimensionState> state) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");

        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp))))) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT_VERSION);
            out.writeInt(state.size());
            for (var entry : state.entrySet()) {
                out.writeUTF(entry.getKey().toString());
                out.writeInt(entry.getValue().importEpoch());
                Long2IntOpenHashMap map = entry.getValue().sentVersions();
                out.writeInt(map.size());
                for (Long2IntMap.Entry kv : map.long2IntEntrySet()) {
                    out.writeLong(kv.getLongKey());
                    out.writeInt(kv.getIntValue());
                }
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
            throw e;
        }

        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
