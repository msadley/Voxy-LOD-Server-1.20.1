package com.dripps.lodserver1201.server;

import com.dripps.lodserver1201.LodServer1201;
import com.dripps.lodserver1201.util.CommandTitles;
import com.dripps.lodserver1201.util.DebugLevel;
import com.dripps.lodserver1201.util.ModInfo;
import com.dripps.lodserver1201.util.PacketStatsTracker;
import com.dripps.lodserver1201.util.StatsTable;
import com.dripps.lodserver1201.util.TextUtil;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import me.lucko.fabric.api.permissions.v0.Permissions;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

public final class LodServerCommands {
    private LodServerCommands() {
    }

    public static void register(
            CommandDispatcher<ServerCommandSource> dispatcher,
            Supplier<WorldImportCoordinator> coordinatorSupplier,
            Supplier<String> configReloadAction,
            Supplier<LodStreamingService> streamingServiceSupplier
    ) {
        dispatcher.register(
                CommandManager.literal("lodserver")
                        .then(CommandManager.literal("help")
                                .requires(Permissions.require("lodserver.help", 4))
                                .executes(context -> executeHelp(context.getSource())))
                        .then(CommandManager.literal("config")
                                .requires(Permissions.require("lodserver.config", 4))
                                .executes(context -> executeConfigDump(context.getSource())))
                        .then(CommandManager.literal("debug")
                                .requires(Permissions.require("lodserver.debug", 4))
                                .executes(context -> executeDebugQuery(context.getSource()))
                                .then(CommandManager.argument("level", IntegerArgumentType.integer(0, 3))
                                        .executes(context -> executeDebugSet(context.getSource(), IntegerArgumentType.getInteger(context, "level")))))
                        .then(CommandManager.literal("reloadconfig")
                                .requires(Permissions.require("lodserver.reloadconfig", 4))
                                .executes(context -> executeConfigReload(context.getSource(), configReloadAction)))
                        .then(CommandManager.literal("status")
                                .requires(Permissions.require("lodserver.status", 4))
                                .executes(context -> executeStatusGlobal(context.getSource(), streamingServiceSupplier))
                                .then(CommandManager.argument("player", StringArgumentType.word())
                                        .suggests((context, builder) -> {
                                            List<String> names = new ArrayList<>();
                                            for (ServerPlayerEntity p : context.getSource().getServer().getPlayerManager().getPlayerList()) {
                                                names.add(p.getGameProfile().getName());
                                            }
                                            return net.minecraft.command.CommandSource.suggestMatching(names, builder);
                                        })
                                        .executes(context -> executeStatusPlayer(
                                                context.getSource(),
                                                streamingServiceSupplier,
                                                StringArgumentType.getString(context, "player")
                                        ))))
                        .then(CommandManager.literal("import")
                                .requires(Permissions.require("lodserver.import", 4))
                                .executes(context -> executeImportHelp(context.getSource()))
                                .then(CommandManager.literal("help")
                                        .executes(context -> executeImportHelp(context.getSource())))
                                .then(CommandManager.literal("all")
                                        .executes(context -> executeAll(context.getSource(), coordinatorSupplier)))
                                .then(CommandManager.literal("current")
                                        .executes(context -> executeCurrent(context.getSource(), coordinatorSupplier)))
                                .then(CommandManager.literal("dimension")
                                        .then(CommandManager.argument("dimension", StringArgumentType.greedyString())
                                                .suggests((context, builder) -> {
                                                    List<String> dimensions = new ArrayList<>();
                                                    for (ServerWorld level : context.getSource().getServer().getWorlds()) {
                                                        dimensions.add(level.getRegistryKey().getValue().toString());
                                                    }
                                                    return net.minecraft.command.CommandSource.suggestMatching(dimensions, builder);
                                                })
                                                .executes(context -> executeDimension(
                                                        context.getSource(),
                                                        coordinatorSupplier,
                                                        StringArgumentType.getString(context, "dimension")
                                                ))))
                                .then(CommandManager.literal("status")
                                        .executes(context -> executeImportStatus(context.getSource(), coordinatorSupplier)))
                                .then(CommandManager.literal("cancel")
                                        .executes(context -> executeCancel(context.getSource(), coordinatorSupplier))))
                        .then(CommandManager.literal("resync")
                                .requires(Permissions.require("lodserver.resync", 0))
                                .executes(context -> executeResyncSelfCurrent(context.getSource(), streamingServiceSupplier))
                                .then(CommandManager.literal("all")
                                        .executes(context -> executeResyncSelfAll(context.getSource(), streamingServiceSupplier)))
                                .then(CommandManager.literal("player")
                                        .requires(Permissions.require("lodserver.resync.others", 4))
                                        .then(CommandManager.argument("player", StringArgumentType.word())
                                                .suggests((context, builder) -> {
                                                    List<String> names = new ArrayList<>();
                                                    for (ServerPlayerEntity p : context.getSource().getServer().getPlayerManager().getPlayerList()) {
                                                        names.add(p.getGameProfile().getName());
                                                    }
                                                    return net.minecraft.command.CommandSource.suggestMatching(names, builder);
                                                })
                                                .executes(context -> executeResyncPlayer(
                                                        context.getSource(),
                                                        streamingServiceSupplier,
                                                        StringArgumentType.getString(context, "player")
                                                )))))
        );
    }

    private static final String NOT_READY = "import coordinator is not ready";
    private static final String STREAMING_NOT_READY = "streaming service is not ready";

    private static Text buildHelpText() {
        return TextUtil.joinLines(
                TextUtil.helpEntry("help", "show this list"),
                TextUtil.helpEntry("config", "show config values"),
                TextUtil.helpEntry("debug [0-3]", "show/set debug level"),
                TextUtil.helpEntry("reloadconfig", "reload config live"),
                TextUtil.helpEntry("status [<player>]", "LOD sections sent"),
                TextUtil.helpEntry("import", "pregen an existing world"),
                TextUtil.helpEntry("resync [all]", "re-stream LODs for current/all dimensions"),
                TextUtil.helpEntry("resync player <player>", "clear cached LOD sync state for a player")
        );
    }

    private static int executeHelp(ServerCommandSource source) {
        source.sendFeedback(() -> CommandTitles.server(TextUtil.commandLiteral("help"), buildHelpText()), false);
        return 1;
    }

    private static Text buildImportHelpText() {
        return TextUtil.joinLines(
                TextUtil.helpEntry("import all", "import LOD data for every dimension's existing region files"),
                TextUtil.helpEntry("import current", "import LOD data for the dimension you're standing in"),
                TextUtil.helpEntry("import dimension <dim>", "import LOD data for a specific dimension"),
                TextUtil.helpEntry("import status", "progress of the running/queued import"),
                TextUtil.helpEntry("import cancel", "cancel the running/queued import")
        );
    }

    private static int executeImportHelp(ServerCommandSource source) {
        source.sendFeedback(() -> CommandTitles.server(TextUtil.commandLiteral("import"), buildImportHelpText()), false);
        return 1;
    }

    private static int executeConfigDump(ServerCommandSource source) {
        source.sendFeedback(() -> CommandTitles.server(TextUtil.commandLiteral("config"), LodServer1201.getConfig().describe()), false);
        return 1;
    }

    private static int executeDebugQuery(ServerCommandSource source) {
        int level = LodServer1201.getConfig().debugLevel;
        source.sendFeedback(() -> CommandTitles.server(TextUtil.commandLiteral("debug"), TextUtil.debugQueryBody(level)), false);
        return 1;
    }

    private static int executeDebugSet(ServerCommandSource source, int level) {
        var config = LodServer1201.getConfig();
        config.debugLevel = DebugLevel.clamp(level);
        config.save();
        var command = TextUtil.commandLiteral("debug ").append(TextUtil.variable(config.debugLevel));
        source.sendFeedback(() -> CommandTitles.server(command, TextUtil.debugSetBody(config.debugLevel)), true);
        return 1;
    }

    private static int executeConfigReload(ServerCommandSource source, Supplier<String> configReloadAction) {
        String result = configReloadAction.get();
        source.sendFeedback(() -> CommandTitles.server(TextUtil.commandLiteral("reloadconfig"), result), true);
        return 1;
    }

    private static int executeStatusGlobal(ServerCommandSource source, Supplier<LodStreamingService> streamingServiceSupplier) {
        LodStreamingService streamingService = streamingServiceSupplier.get();
        var command = TextUtil.commandLiteral("status");
        if (streamingService == null) {
            source.sendError(CommandTitles.server(command, STREAMING_NOT_READY));
            return 0;
        }
        PacketStatsTracker.Snapshot snap = streamingService.getGlobalSentStats().snapshot();
        var body = TextUtil.joinLines(
                TextUtil.plain("Sent to all players:"),
                StatsTable.format(snap),
                TextUtil.alignedLine("Connected", streamingService.getReadyPlayerCount() + " player(s)"),
                TextUtil.alignedLine("Server mod version", ModInfo.getVersion()),
                TextUtil.alignedLine("Session LOD Generated", streamingService.getSectionsGeneratedThisSession()),
                TextUtil.alignedLine("Storage Used by LOD", streamingService.getFormattedStorageUsed())
        );
        source.sendFeedback(() -> CommandTitles.server(command, body), false);
        return 1;
    }

    private static int executeStatusPlayer(ServerCommandSource source, Supplier<LodStreamingService> streamingServiceSupplier, String playerName) {
        LodStreamingService streamingService = streamingServiceSupplier.get();
        var command = TextUtil.commandLiteral("status ").append(TextUtil.playerName(playerName));
        if (streamingService == null) {
            source.sendError(CommandTitles.server(command, STREAMING_NOT_READY));
            return 0;
        }

        ServerPlayerEntity target = source.getServer().getPlayerManager().getPlayer(playerName);
        if (target == null) {
            var errBody = TextUtil.plain("player not found or not online: ").append(TextUtil.playerName(playerName));
            source.sendError(CommandTitles.server(command, errBody));
            return 0;
        }

        PacketStatsTracker stats = streamingService.getPlayerSentStats(target.getUuid());
        if (stats == null) {
            var errBody = TextUtil.playerName(playerName).append(TextUtil.plain(" is not currently LOD-tracked"));
            source.sendError(CommandTitles.server(command, errBody));
            return 0;
        }

        PacketStatsTracker.Snapshot snap = stats.snapshot();
        var body = TextUtil.joinLines(
                TextUtil.plain("Sent to ").append(TextUtil.playerName(playerName)),
                StatsTable.format(snap),
                TextUtil.alignedLine("Connected", streamingService.isPlayerLodReady(target.getUuid())),
                TextUtil.alignedLine("Client mod version", streamingService.getPlayerClientVersion(target.getUuid())),
                TextUtil.alignedLine("Cached LOD sections", streamingService.getPlayerCachedSectionCount(target.getUuid()))
        );
        source.sendFeedback(() -> CommandTitles.server(command, body), false);
        return 1;
    }

    private static int executeAll(ServerCommandSource source, Supplier<WorldImportCoordinator> coordinatorSupplier) {
        WorldImportCoordinator coordinator = coordinatorSupplier.get();
        if (coordinator == null) {
            source.sendError(CommandTitles.server(TextUtil.commandLiteral("import all"), NOT_READY));
            return 0;
        }
        return coordinator.startAll(source) ? 1 : 0;
    }

    private static int executeCurrent(ServerCommandSource source, Supplier<WorldImportCoordinator> coordinatorSupplier) {
        WorldImportCoordinator coordinator = coordinatorSupplier.get();
        if (coordinator == null) {
            source.sendError(CommandTitles.server(TextUtil.commandLiteral("import current"), NOT_READY));
            return 0;
        }
        return coordinator.startCurrent(source) ? 1 : 0;
    }

    private static int executeDimension(ServerCommandSource source, Supplier<WorldImportCoordinator> coordinatorSupplier, String dimensionId) {
        WorldImportCoordinator coordinator = coordinatorSupplier.get();
        var command = TextUtil.commandLiteral("import dimension ").append(TextUtil.variable(dimensionId));
        if (coordinator == null) {
            source.sendError(CommandTitles.server(command, NOT_READY));
            return 0;
        }

        ServerWorld level = findLevel(source, dimensionId);
        if (level == null) {
            source.sendError(CommandTitles.server(command, "unknown dimension: " + dimensionId));
            return 0;
        }
        return coordinator.startDimension(source, level) ? 1 : 0;
    }

    private static int executeImportStatus(ServerCommandSource source, Supplier<WorldImportCoordinator> coordinatorSupplier) {
        WorldImportCoordinator coordinator = coordinatorSupplier.get();
        if (coordinator == null) {
            source.sendError(CommandTitles.server(TextUtil.commandLiteral("import status"), NOT_READY));
            return 0;
        }
        source.sendFeedback(() -> CommandTitles.server(TextUtil.commandLiteral("import status"), coordinator.getStatusSummary()), false);
        return 1;
    }

    private static int executeCancel(ServerCommandSource source, Supplier<WorldImportCoordinator> coordinatorSupplier) {
        WorldImportCoordinator coordinator = coordinatorSupplier.get();
        if (coordinator == null) {
            source.sendError(CommandTitles.server(TextUtil.commandLiteral("import cancel"), NOT_READY));
            return 0;
        }
        return coordinator.cancel(source) ? 1 : 0;
    }

    private static int executeResyncSelfCurrent(ServerCommandSource source, Supplier<LodStreamingService> streamingServiceSupplier) {
        var command = TextUtil.commandLiteral("resync");
        LodStreamingService streamingService = streamingServiceSupplier.get();
        if (streamingService == null) {
            source.sendError(CommandTitles.server(command, STREAMING_NOT_READY));
            return 0;
        }
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(CommandTitles.server(command, "use /lodserver resync player <name> from console"));
            return 0;
        }
        int cleared = streamingService.resyncPlayerCurrentDimension(player);
        String dim = player.getServerWorld().getRegistryKey().getValue().toString();
        source.sendFeedback(() -> CommandTitles.server(command,
                "cleared " + cleared + " cached LOD section(s) in " + dim + "; re-streaming will begin shortly"), false);
        return 1;
    }

    private static int executeResyncSelfAll(ServerCommandSource source, Supplier<LodStreamingService> streamingServiceSupplier) {
        var command = TextUtil.commandLiteral("resync all");
        LodStreamingService streamingService = streamingServiceSupplier.get();
        if (streamingService == null) {
            source.sendError(CommandTitles.server(command, STREAMING_NOT_READY));
            return 0;
        }
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(CommandTitles.server(command, "use /lodserver resync player <name> from console"));
            return 0;
        }
        int cleared = streamingService.resyncPlayerAllDimensions(player.getUuid());
        String msg = cleared < 0
                ? "cleared persisted LOD sync state across all dimensions; re-streaming will begin shortly"
                : "cleared " + cleared + " cached LOD section(s) across all dimensions; re-streaming will begin shortly";
        source.sendFeedback(() -> CommandTitles.server(command, msg), false);
        return 1;
    }

    private static int executeResyncPlayer(ServerCommandSource source, Supplier<LodStreamingService> streamingServiceSupplier, String playerName) {
        var command = TextUtil.commandLiteral("resync player ").append(TextUtil.playerName(playerName));
        LodStreamingService streamingService = streamingServiceSupplier.get();
        if (streamingService == null) {
            source.sendError(CommandTitles.server(command, STREAMING_NOT_READY));
            return 0;
        }
        ServerPlayerEntity online = source.getServer().getPlayerManager().getPlayer(playerName);
        UUID targetId;
        String resolvedName;
        if (online != null) {
            targetId = online.getUuid();
            resolvedName = online.getGameProfile().getName();
        } else {
            var userCache = source.getServer().getUserCache();
            Optional<GameProfile> profile = userCache != null ? userCache.findByName(playerName) : Optional.empty();
            if (profile.isEmpty()) {
                var errBody = TextUtil.plain("player not found (online or usercache): ").append(TextUtil.playerName(playerName));
                source.sendError(CommandTitles.server(command, errBody));
                return 0;
            }
            targetId = profile.get().getId();
            resolvedName = profile.get().getName();
        }
        int cleared = streamingService.resyncPlayerAllDimensions(targetId);
        String msg = cleared < 0
                ? "cleared persisted LOD sync state for " + resolvedName
                : "cleared " + cleared + " cached LOD section(s) for " + resolvedName;
        source.sendFeedback(() -> CommandTitles.server(command, msg), true);
        return 1;
    }

    private static ServerWorld findLevel(ServerCommandSource source, String dimensionId) {
        for (ServerWorld level : source.getServer().getWorlds()) {
            if (level.getRegistryKey().getValue().toString().equals(dimensionId)) {
                return level;
            }
        }
        return null;
    }
}
