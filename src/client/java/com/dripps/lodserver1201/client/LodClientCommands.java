package com.dripps.lodserver1201.client;

import com.dripps.lodserver1201.util.CommandTitles;
import com.dripps.lodserver1201.util.ModInfo;
import com.dripps.lodserver1201.util.PacketStatsTracker;
import com.dripps.lodserver1201.util.StatsTable;
import com.dripps.lodserver1201.util.TextUtil;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.minecraft.text.MutableText;

public final class LodClientCommands {
    private LodClientCommands() {
    }

    private static MutableText buildHelpText() {
        return TextUtil.joinLines(
                TextUtil.helpEntry("help", "show this list"),
                TextUtil.helpEntry("config", "show config values"),
                TextUtil.helpEntry("debug [0-3]", "show/set debug level"),
                TextUtil.helpEntry("reloadconfig", "reload config live"),
                TextUtil.helpEntry("status", "LOD sections received")
        );
    }

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(
                        ClientCommandManager.literal("lodserver-c")
                                .then(ClientCommandManager.literal("help")
                                        .executes(context -> {
                                            context.getSource().sendFeedback(CommandTitles.client(TextUtil.commandLiteral("help"), buildHelpText()));
                                            return 1;
                                        }))
                                .then(ClientCommandManager.literal("config")
                                        .executes(context -> {
                                            context.getSource().sendFeedback(
                                                    CommandTitles.client(TextUtil.commandLiteral("config"), ClientLodSettings.describeConfig()));
                                            return 1;
                                        }))
                                .then(ClientCommandManager.literal("debug")
                                        .executes(context -> {
                                            int level = ClientLodSettings.getDebugLevel();
                                            context.getSource().sendFeedback(CommandTitles.client(TextUtil.commandLiteral("debug"), TextUtil.debugQueryBody(level)));
                                            return 1;
                                        })
                                        .then(ClientCommandManager.argument("level", IntegerArgumentType.integer(0, 3))
                                                .executes(context -> {
                                                    int level = IntegerArgumentType.getInteger(context, "level");
                                                    ClientLodSettings.setDebugLevel(level);
                                                    int applied = ClientLodSettings.getDebugLevel();
                                                    var command = TextUtil.commandLiteral("debug ").append(TextUtil.variable(applied));
                                                    context.getSource().sendFeedback(CommandTitles.client(command, TextUtil.debugSetBody(applied)));
                                                    return 1;
                                                })))
                                .then(ClientCommandManager.literal("reloadconfig")
                                        .executes(context -> {
                                            String result = ClientLodSettings.reloadConfig();
                                            context.getSource().sendFeedback(CommandTitles.client(TextUtil.commandLiteral("reloadconfig"), result));
                                            return 1;
                                        }))
                                .then(ClientCommandManager.literal("status")
                                        .executes(context -> {
                                            PacketStatsTracker.Snapshot snap = ClientLodSettings.getReceivedStats().snapshot();
                                            MutableText body = TextUtil.joinLines(
                                                    TextUtil.plain("Received from server:"),
                                                    StatsTable.format(snap),
                                                    TextUtil.alignedLine("Connected", ClientLodSettings.isConnected()),
                                                    TextUtil.alignedLine("Mod version", ModInfo.getVersion()),
                                                    TextUtil.alignedLine("Session LOD Received", snap.total()),
                                                    TextUtil.alignedLine("Storage Used by LOD", ClientLodSettings.getFormattedStorageUsed())
                                            );
                                            context.getSource().sendFeedback(CommandTitles.client(TextUtil.commandLiteral("status"), body));
                                            return 1;
                                        }))
                )
        );
    }
}
