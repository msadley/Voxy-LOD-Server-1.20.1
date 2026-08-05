package com.dripps.lodserver1201.client;

import com.dripps.lodserver1201.util.DebugLevel;
import me.shedaniel.clothconfig2.api.ConfigBuilder;
import me.shedaniel.clothconfig2.api.ConfigCategory;
import me.shedaniel.clothconfig2.api.ConfigEntryBuilder;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;

import java.util.Arrays;

public class LodConfigScreen {

    private static Text[] debugLevelTooltip() {
        return Arrays.stream(DebugLevel.legendLines())
                .map(Text::literal)
                .toArray(Text[]::new);
    }

    public static Screen create(Screen parent) {
        ConfigBuilder builder = ConfigBuilder.create()
                .setParentScreen(parent)
                .setTitle(Text.literal("LOD Server Client Settings"));

        ConfigEntryBuilder entryBuilder = builder.entryBuilder();
        ConfigCategory category = builder.getOrCreateCategory(Text.literal("Settings"));

        boolean connected = ClientLodSettings.hasActiveServerProfile();

        category.addEntry(entryBuilder.startIntSlider(
                        Text.literal("Debug Level"),
                        ClientLodSettings.getDebugLevel(),
                        0, 3)
                .setDefaultValue(0)
                .setTooltip(debugLevelTooltip())
                .setSaveConsumer(ClientLodSettings::setDebugLevel)
                .build());

        if (!connected) {
            category.addEntry(entryBuilder.startTextDescription(
                            Text.literal("connect to a server to edit LOD streaming settings"))
                    .build());
            return builder.build();
        }

        int maxRadius = ClientLodSettings.getServerMaxRadius();
        int maxSections = ClientLodSettings.getServerMaxSections();

        if (maxRadius <= 0) maxRadius = 256;
        if (maxSections <= 0) maxSections = 50;

        builder.setSavingRunnable(ClientLodSettings::saveAndSendPreferences);

        category.addEntry(entryBuilder.startBooleanToggle(
                        Text.literal("Enable LOD Streaming"),
                        ClientLodSettings.isEnabled())
                .setDefaultValue(true)
                .setTooltip(Text.literal("toggle whether the server sends LOD data to you"))
                .setSaveConsumer(ClientLodSettings::setEnabled)
                .build());

        category.addEntry(entryBuilder.startBooleanToggle(
                        Text.literal("Override Voxy View Distance"),
                        ClientLodSettings.isOverrideViewDistance())
                .setDefaultValue(false)
                .setTooltip(Text.literal("off (default): stream radius automatically follows Voxy's own configured view distance. on: use the manual radius below instead"))
                .setSaveConsumer(ClientLodSettings::setOverrideViewDistance)
                .build());

        category.addEntry(entryBuilder.startIntSlider(
                        Text.literal("LOD Stream Radius"),
                        ClientLodSettings.getPreferredRadius(),
                        0, maxRadius)
                .setDefaultValue(0)
                .setTooltip(Text.literal("only used when \"Override Voxy View Distance\" is on, otherwise ignored. capped at " + maxRadius))
                .setSaveConsumer(ClientLodSettings::setPreferredRadius)
                .build());

        category.addEntry(entryBuilder.startIntSlider(
                        Text.literal("Max Sections Per Tick"),
                        ClientLodSettings.getPreferredMaxSections(),
                        0, maxSections)
                .setDefaultValue(0)
                .setTooltip(Text.literal("rate limit for sections sent per tick, 0 = server default (" + maxSections + ")"))
                .setSaveConsumer(ClientLodSettings::setPreferredMaxSections)
                .build());

        return builder.build();
    }
}
