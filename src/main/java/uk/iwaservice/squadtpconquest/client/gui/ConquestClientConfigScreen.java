package uk.iwaservice.squadtpconquest.client.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.client.ConfigScreenHandler;
import uk.iwaservice.squadtpconquest.client.ClientConfig;

/** Minimal client option screen (Forge 1.20.1 has no auto-generated one), reached via Mods -> Config. */
public class ConquestClientConfigScreen extends Screen {
    private static final int W = 220;
    private static final int ROW = 24;

    private final Screen parent;
    private int left;
    private int top;
    private int panelH;

    public ConquestClientConfigScreen(Screen parent) {
        super(Component.translatable("conquest.config.title"));
        this.parent = parent;
    }

    /** Client-only; call through DistExecutor. */
    public static void register() {
        ModLoadingContext.get().registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((mc, parent) -> new ConquestClientConfigScreen(parent)));
    }

    @Override
    protected void init() {
        panelH = 34 + ROW * 5 + 8;
        left = (width - W) / 2;
        top = (height - panelH) / 2;
        toggle("holdToOpenScoreboard", ClientConfig.HOLD_TO_OPEN_SCOREBOARD, 0);
        toggle("showZoneParticles", ClientConfig.SHOW_ZONE_PARTICLES, 1);
        toggle("killSound", ClientConfig.KILL_SOUND, 2);
        toggle("captureSound", ClientConfig.CAPTURE_SOUND, 3);
        addRenderableWidget(new FlatButton(CommonComponents.GUI_DONE, b -> onClose(), left + 10, top + 34 + ROW * 4, W - 20, 20));
    }

    private void toggle(String key, ForgeConfigSpec.BooleanValue value, int row) {
        Component name = Component.translatable("conquest.config." + key);
        addRenderableWidget(new FlatButton(label(name, value), b -> {
            value.set(!value.get());
            value.save();
            b.setMessage(label(name, value));
        }, left + 10, top + 34 + ROW * row, W - 20, 20));
    }

    private static Component label(Component name, ForgeConfigSpec.BooleanValue value) {
        return Component.empty().append(name).append(": ").append(value.get() ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        FlatButton.drawPanel(g, left, top, W, panelH);
        g.drawCenteredString(font, title, width / 2, top + 12, FlatButton.COLOR_TEXT);
        super.render(g, mouseX, mouseY, partialTick);
    }
}
