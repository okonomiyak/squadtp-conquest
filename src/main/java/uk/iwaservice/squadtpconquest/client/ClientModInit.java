package uk.iwaservice.squadtpconquest.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import uk.iwaservice.squadtpconquest.SquadTpConquest;

/** Client-only entry point: registers NeoForge's auto-generated config screen (Mods list > Config). */
@Mod(value = SquadTpConquest.MODID, dist = Dist.CLIENT)
public final class ClientModInit {
    public ClientModInit(ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
    }
}
