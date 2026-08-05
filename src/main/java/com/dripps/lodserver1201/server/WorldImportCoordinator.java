package com.dripps.lodserver1201.server;

import com.dripps.lodserver1201.LodServer1201;
import com.dripps.lodserver1201.util.CommandTitles;
import com.dripps.lodserver1201.util.TextUtil;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import me.cortex.voxy.commonImpl.importers.WorldImporter;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;
import net.minecraft.world.dimension.DimensionType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

// bulk-imports LODs for chunks that already exist on disk (region files), without needing
// them to be loaded through the live chunk manager first - for pre-generated worlds.
public class WorldImportCoordinator {
    private final ServerLodEngine engine;
    private final LodStreamingService streamingService;

    private final Object lock = new Object();
    private final ArrayDeque<ImportRequest> queue = new ArrayDeque<>();

    private volatile ActiveImport activeImport;
    private volatile long activeRunId;
    private volatile long nextRunId = 1L;

    public WorldImportCoordinator(ServerLodEngine engine, LodStreamingService streamingService) {
        this.engine = engine;
        this.streamingService = streamingService;
    }

    // checked by LodStreamingService before touching the shared voxy engine/storage for this
    // dimension - a bulk import saturates the same service manager, and letting live per-player
    // streaming contend with it can stall long enough to trip the stream worker watchdog
    public boolean isImportActive(net.minecraft.util.Identifier dimension) {
        ActiveImport active = this.activeImport;
        if (active == null || dimension == null) {
            return false;
        }
        return active.dimensionId.equals(dimension.toString().toLowerCase(Locale.ROOT));
    }

    public String getStatusSummary() {
        ActiveImport active = this.activeImport;
        synchronized (this.lock) {
            int queued = this.queue.size();
            if (active == null) {
                if (queued == 0) {
                    return "no import is running";
                }
                return "queued " + queued + " dimension(s)";
            }

            int done = active.processedChunks.get();
            int total = Math.max(done, active.estimatedChunks.get());
            long elapsedMs = Math.max(1L, System.currentTimeMillis() - active.startedAtMs);
            double cps = active.cps;
            int remaining = total - done;
            double cumulativeCps = done / (elapsedMs / 1000.0);
            long etaMs = cumulativeCps > 0 ? (long) (remaining / cumulativeCps * 1000) : -1L;

            String base = "running "
                    + active.dimensionId
                    + " "
                    + done
                    + "/"
                    + total
                    + " chunks"
                    + " at " + String.format("%.1f", cps) + " c/s"
                    + " in "
                    + formatDuration(elapsedMs)
                    + (etaMs >= 0 ? " ETA " + formatDuration(etaMs) : "");

            if (queued > 0) {
                base += ", " + queued + " queued";
            }
            return base;
        }
    }

    public boolean startAll(ServerCommandSource source) {
        MinecraftServer server = source.getServer();
        List<ImportRequest> requests = new ArrayList<>();

        for (ServerWorld level : server.getWorlds()) {
            Path regionPath = getRegionPath(server, level);
            if (!Files.isDirectory(regionPath)) {
                continue;
            }
            requests.add(new ImportRequest(server, level, regionPath, source));
        }

        if (requests.isEmpty()) {
            sendFailure(source, "no importable region folders found");
            return false;
        }

        String dimensions = requests.stream()
                .map(request -> request.dimensionId)
                .toList()
                .toString();

        long runId;
        synchronized (this.lock) {
            if (this.activeImport != null) {
                sendFailure(source, "an import is already running");
                return false;
            }
            runId = this.nextRunId++;
            this.activeRunId = runId;
            this.queue.clear();
            this.queue.addAll(requests);
        }

        sendSuccess(source, "queued import for " + requests.size() + " dimension(s): " + dimensions);
        this.startNext(runId);
        return true;
    }

    public boolean startCurrent(ServerCommandSource source) {
        if (!(source.getEntity() instanceof net.minecraft.server.network.ServerPlayerEntity player)) {
            sendFailure(source, "current can only be used by a player");
            return false;
        }
        return this.startDimension(source, player.getServerWorld());
    }

    public boolean startDimension(ServerCommandSource source, ServerWorld level) {
        MinecraftServer server = source.getServer();
        Path regionPath = getRegionPath(server, level);
        if (!Files.isDirectory(regionPath)) {
            sendFailure(source, "no region folder found for " + level.getRegistryKey().getValue());
            return false;
        }

        long runId;
        synchronized (this.lock) {
            if (this.activeImport != null) {
                sendFailure(source, "an import is already running");
                return false;
            }
            runId = this.nextRunId++;
            this.activeRunId = runId;
            this.queue.clear();
            this.queue.addLast(new ImportRequest(server, level, regionPath, source));
        }

        sendSuccess(source, "queued import for " + level.getRegistryKey().getValue());
        this.startNext(runId);
        return true;
    }

    public boolean cancel(ServerCommandSource source) {
        ActiveImport active;
        int removed;
        synchronized (this.lock) {
            active = this.activeImport;
            removed = this.queue.size();
            this.queue.clear();
            this.activeRunId = 0L;
        }

        if (active == null) {
            if (removed == 0) {
                sendFailure(source, "no import is running");
                return false;
            }
            sendSuccess(source, "cleared queued imports");
            return true;
        }

        active.cancelled = true;
        active.importer.shutdown();
        sendSuccess(source, "cancelled import for " + active.dimensionId);
        return true;
    }

    public void shutdown() {
        ActiveImport active;
        synchronized (this.lock) {
            this.queue.clear();
            this.activeRunId = 0L;
            active = this.activeImport;
        }
        if (active != null) {
            active.cancelled = true;
            active.importer.shutdown();
        }
    }

    private void startNext(long runId) {
        ImportRequest request;
        synchronized (this.lock) {
            if (runId != this.activeRunId || this.activeImport != null) {
                return;
            }
            request = this.queue.pollFirst();
            if (request == null) {
                this.activeRunId = 0L;
                return;
            }
        }

        WorldIdentifier worldId = WorldIdentifier.of(request.level);
        if (worldId == null) {
            request.server.execute(() -> {
                sendFailure(request.source, "could not identify voxy world for " + request.dimensionId);
                this.onImportFinished(runId, null, request, false, 0);
            });
            return;
        }

        var world = this.engine.getOrCreate(worldId, request.level.getRegistryKey().getValue());
        if (world == null) {
            request.server.execute(() -> {
                sendFailure(request.source, "could not create voxy world for " + request.dimensionId);
                this.onImportFinished(runId, null, request, false, 0);
            });
            return;
        }

        WorldImporter importer = new WorldImporter(
                world,
                request.level,
                this.engine.getServiceManager(),
                this.engine.savingServiceRateLimiter
        );
        importer.importRegionDirectoryAsync(request.regionPath.toFile());

        ActiveImport active = new ActiveImport(request, importer);
        synchronized (this.lock) {
            if (runId != this.activeRunId) {
                importer.shutdown();
                return;
            }
            this.activeImport = active;
        }

        request.server.execute(() -> sendSuccess(request.source, "starting import for " + request.dimensionId));

        importer.runImport(
                (finished, outOf) -> {
                    active.processedChunks.set(finished);
                    active.estimatedChunks.set(outOf);

                    long now = System.currentTimeMillis();
                    long elapsed = now - active.lastUpdateMs;
                    if (elapsed < 1000L) {
                        return;
                    }
                    int delta = finished - active.lastSnapshotChunks;
                    double cps = delta / (elapsed / 1000.0);
                    active.cps = cps;
                    active.lastSnapshotChunks = finished;
                    active.lastUpdateMs = now;

                    int total = Math.max(finished, outOf);
                    int remaining = total - finished;
                    double cumulativeCps = finished / Math.max(1.0, (now - active.startedAtMs) / 1000.0);
                    long etaMs = cumulativeCps > 0 ? (long) (remaining / cumulativeCps * 1000) : -1L;
                    String cpsStr = String.format("%.1f", cps);
                    String etaStr = etaMs >= 0 ? " ETA " + formatDuration(etaMs) : "";

                    request.server.execute(() -> {
                        String msg = "importing "
                                + active.dimensionId
                                + " "
                                + finished
                                + "/"
                                + total
                                + " chunks at "
                                + cpsStr
                                + " c/s"
                                + etaStr;
                        sendSuccess(request.source, msg);
                    });
                },
                total -> request.server.execute(() -> this.onImportFinished(runId, active, request, true, total))
        );
    }

    private void onImportFinished(long runId, ActiveImport active, ImportRequest request, boolean completed, int totalChunks) {
        boolean cancelled = active != null && active.cancelled;

        synchronized (this.lock) {
            if (this.activeImport != null && Objects.equals(this.activeImport, active)) {
                this.activeImport = null;
            }
        }

        if (completed && !cancelled) {
            this.streamingService.clearDimensionForReadyPlayers(request.level);
            String msg = "finished import for "
                    + request.dimensionId
                    + " with "
                    + totalChunks
                    + " chunks";
            sendSuccess(request.source, msg);
            this.startNext(runId);
            return;
        }

        if (cancelled) {
            sendSuccess(request.source, "import cancelled for " + request.dimensionId);
        } else {
            sendFailure(request.source, "import ended early for " + request.dimensionId);
        }

        synchronized (this.lock) {
            this.queue.clear();
            if (this.activeRunId == runId) {
                this.activeRunId = 0L;
            }
        }
    }

    private static Path getRegionPath(MinecraftServer server, ServerWorld level) {
        return DimensionType.getSaveDirectory(level.getRegistryKey(), server.getSavePath(WorldSavePath.ROOT))
                .resolve("region");
    }

    private static void sendSuccess(ServerCommandSource source, String message) {
        source.sendFeedback(() -> CommandTitles.server(TextUtil.commandLiteral("import"), message), true);
    }

    private static void sendFailure(ServerCommandSource source, String message) {
        source.sendError(CommandTitles.server(TextUtil.commandLiteral("import"), message));
    }

    private static String formatDuration(long elapsedMs) {
        long seconds = elapsedMs / 1000L;
        long minutes = seconds / 60L;
        long remSeconds = seconds % 60L;
        if (minutes > 0) {
            return minutes + "m " + remSeconds + "s";
        }
        return Math.max(1L, seconds) + "s";
    }

    private static final class ImportRequest {
        private final MinecraftServer server;
        private final ServerWorld level;
        private final Path regionPath;
        private final ServerCommandSource source;
        private final String dimensionId;

        private ImportRequest(MinecraftServer server, ServerWorld level, Path regionPath, ServerCommandSource source) {
            this.server = server;
            this.level = level;
            this.regionPath = regionPath;
            this.source = source;
            this.dimensionId = level.getRegistryKey().getValue().toString().toLowerCase(Locale.ROOT);
        }
    }

    private static final class ActiveImport {
        private final WorldImporter importer;
        private final String dimensionId;
        private final long startedAtMs;
        private final AtomicInteger processedChunks = new AtomicInteger();
        private final AtomicInteger estimatedChunks = new AtomicInteger();
        private volatile long lastUpdateMs;
        private volatile int lastSnapshotChunks;
        private volatile double cps;
        private volatile boolean cancelled;

        private ActiveImport(ImportRequest request, WorldImporter importer) {
            this.importer = importer;
            this.dimensionId = request.dimensionId;
            this.startedAtMs = System.currentTimeMillis();
            this.lastUpdateMs = this.startedAtMs;
        }
    }
}
