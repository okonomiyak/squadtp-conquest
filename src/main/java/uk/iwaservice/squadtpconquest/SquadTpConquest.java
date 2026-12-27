package uk.iwaservice.squadtpconquest;

import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;
import uk.iwaservice.squadtp.api.RespawnChoiceRegistry;
import uk.iwaservice.squadtpconquest.client.ClientConfig;
import uk.iwaservice.squadtpconquest.conquest.ConquestRespawnChoiceProvider;
import uk.iwaservice.squadtpconquest.network.NetworkHandler;

@Mod(SquadTpConquest.MODID)
public class SquadTpConquest {
    public static final String MODID = "squadtpconquest";
    public static final Logger LOGGER = LogUtils.getLogger();

    public SquadTpConquest() {
        var modBus = FMLJavaModLoadingContext.get().getModEventBus();
        modBus.addListener(this::commonSetup);
        ModRegistry.register(modBus);
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, Config.SPEC);
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, ClientConfig.SPEC);
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> uk.iwaservice.squadtpconquest.client.gui.ConquestClientConfigScreen::register);
        MinecraftForge.EVENT_BUS.register(ServerEvents.class);
        MinecraftForge.EVENT_BUS.register(ScoreEvents.class);
        MinecraftForge.EVENT_BUS.register(TerrainDestructionEvents.class);
        MinecraftForge.EVENT_BUS.register(ZoneWandEvents.class);
        MinecraftForge.EVENT_BUS.register(BlockProtectionEvents.class);
        MinecraftForge.EVENT_BUS.register(SpawnZoneEvents.class);
        MinecraftForge.EVENT_BUS.register(MikanEvents.class);
        RespawnChoiceRegistry.register(new ConquestRespawnChoiceProvider());
        uk.iwaservice.squadtpconquest.compat.HeadshotCompat.init();
    }

    private void commonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(NetworkHandler::register);
    }
}
