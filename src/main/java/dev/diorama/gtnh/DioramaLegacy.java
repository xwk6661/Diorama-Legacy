package dev.diorama.gtnh;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.SidedProxy;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;

/** Forge 1.12.2 entry point; Diorama is client-side only. */
@Mod(
    modid = "diorama",
    name = "Diorama Legacy",
    version = "0.8.1-1.12.2-beta.13",
    clientSideOnly = true,
    acceptableRemoteVersions = "*")
public final class DioramaLegacy {

    @SidedProxy(clientSide = "dev.diorama.gtnh.client.ClientProxy", serverSide = "dev.diorama.gtnh.CommonProxy")
    public static CommonProxy proxy;

    private static final Logger LOG = LogManager.getLogger("Diorama");

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        proxy.init();
        LOG.info("Diorama 1.12.2 Forge backport 0.8.1-1.12.2-beta.13 loaded (keys: M map, B new waypoint, U waypoint list).");
    }
}
