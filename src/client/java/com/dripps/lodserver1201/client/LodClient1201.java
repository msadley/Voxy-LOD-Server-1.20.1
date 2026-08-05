package com.dripps.lodserver1201.client;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LodClient1201 implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("Voxy LOD Server");

    @Override
    public void onInitializeClient() {
        ClientLodReceiver.register();
        LodClientCommands.register();
    }
}
