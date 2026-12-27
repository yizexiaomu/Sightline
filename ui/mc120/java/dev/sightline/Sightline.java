package dev.sightline;

import net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;

/** Forge and NeoForge 1.20.1 both expose the net.minecraftforge namespace. */
@Mod("sightline")
public final class Sightline {
    public Sightline() {
        if (FMLEnvironment.dist.isClient()) Client.install();
    }

    private static final class Client {
        static void install() {
            Settings.load(FMLPaths.CONFIGDIR.get());
            FMLJavaModLoadingContext.get().getModEventBus().addListener(Client::keys);
            MinecraftForge.EVENT_BUS.addListener(Client::tick);
            ModLoadingContext.get().registerExtensionPoint(ConfigScreenFactory.class,
                    () -> new ConfigScreenFactory((game, parent) -> new SettingsScreen(parent)));
        }
        private static void keys(RegisterKeyMappingsEvent event) { event.register(ClientKeys.create()); }
        private static void tick(TickEvent.ClientTickEvent event) {
            if (event.phase == TickEvent.Phase.END) ClientKeys.tick();
        }
    }
}
