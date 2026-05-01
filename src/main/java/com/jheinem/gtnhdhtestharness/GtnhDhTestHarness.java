package com.jheinem.gtnhdhtestharness;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;

@Mod(
    modid = GtnhDhTestHarness.MODID,
    version = Tags.VERSION,
    name = "GTNH DH Test Harness",
    acceptedMinecraftVersions = "[1.7.10]",
    acceptableRemoteVersions = "*")
public class GtnhDhTestHarness {

    public static final String MODID = "gtnhdhtestharness";
    public static final Logger LOG = LogManager.getLogger(MODID);

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        if (Boolean.getBoolean("gtnhDhHarness.autorun")) {
            FMLCommonHandler.instance()
                .bus()
                .register(new HarnessController());
            LOG.info("GTNH DH test harness autorun enabled.");
        } else {
            LOG.info("GTNH DH test harness installed but idle. Set -DgtnhDhHarness.autorun=true to run.");
        }
    }
}
