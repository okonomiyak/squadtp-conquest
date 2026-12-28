package uk.iwaservice.squadtpconquest.client.gui;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.network.chat.Component;
import uk.iwaservice.squadtpconquest.client.ConquestClientData;
import uk.iwaservice.squadtpconquest.network.NoticePacket;

/**
 * Who downed/killed you, and the "about to be executed" warning: a pulsing red screen edge plus a countdown
 * (out of bounds, or inside an enemy area). Also the banner about points and sectors changing hands.
 */
public class NoticeOverlay implements LayeredDraw.Layer {

    public static final NoticeOverlay INSTANCE = new NoticeOverlay();

    /** Right below {@link ConquestHudOverlay}'s point icons and their percentages. */
    private static final int BANNER_Y = 64;
    private static final int BANNER_FADE_MILLIS = 500;
    private static final int EDGE = 40;
    private static final int EDGE_STEP = 2;

    @Override
    public void render(GuiGraphics graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui) {
            return;
        }
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        NoticePacket killer = ConquestClientData.getKilledBy();
        if (killer != null) {
            // Above squadtp's downed text; below the buttons once the real death screen is up.
            int y = mc.screen instanceof DeathScreen ? height / 4 + 124 : height / 2 - 76;
            drawScaled(graphics, mc, Component.translatable("conquest.hud.killed_by", killer.name(), killer.distance()),
                    width / 2, y, 1.3f, 0xFFFFAA55);
        }

        NoticePacket banner = ConquestClientData.getBanner();
        // On very small screens the two would overlap; who killed you wins.
        if (banner != null && (killer == null || mc.screen instanceof DeathScreen || height / 2 - 76 > BANNER_Y + 14)) {
            boolean good = switch (banner.kind()) {
                case POINT_TAKEN, SECTOR_TAKEN, FRONT_PUSH -> true;
                default -> false;
            };
            // Never below 8: the font renderer draws near-zero alpha as opaque.
            int alpha = (int) Math.max(8, Math.min(255, 255 * ConquestClientData.getBannerMillisLeft() / BANNER_FADE_MILLIS));
            drawScaled(graphics, mc, Component.translatable("conquest.banner." + banner.kind().name().toLowerCase(java.util.Locale.ROOT),
                    banner.name()), width / 2, BANNER_Y, 1.5f, alpha << 24 | (good ? 0x66AAFF : 0xFF5555));
        }

        NoticePacket danger = ConquestClientData.getDanger();
        if (danger != null) {
            float pulse = 0.5f + 0.5f * (float) Math.cos(net.minecraft.Util.getMillis() % 1000L / 1000.0 * Math.PI * 2);
            float strength = danger.amount() <= 3 ? 1f : 0.65f;
            for (int i = 0; i < EDGE; i += EDGE_STEP) {
                float falloff = 1f - i / (float) EDGE;
                int color = (int) (170 * strength * (0.6f + 0.4f * pulse) * falloff * falloff) << 24 | 0xFF0000;
                int right = width - i;
                int bottom = height - i;
                graphics.fill(i, i, right, i + EDGE_STEP, color);
                graphics.fill(i, bottom - EDGE_STEP, right, bottom, color);
                graphics.fill(i, i + EDGE_STEP, i + EDGE_STEP, bottom - EDGE_STEP, color);
                graphics.fill(right - EDGE_STEP, i + EDGE_STEP, right, bottom - EDGE_STEP, color);
            }
            String key = danger.kind() == NoticePacket.Kind.DANGER_ZONE ? "conquest.msg.zone_warning" : "conquest.msg.boundary_warning";
            drawScaled(graphics, mc, Component.translatable(key, danger.amount()), width / 2, height / 2 + 30, 1.2f, 0xFFFF5555);
        }
    }

    private static void drawScaled(GuiGraphics graphics, Minecraft mc, Component text, int x, int y, float scale, int color) {
        graphics.pose().pushPose();
        graphics.pose().translate(x, y, 0);
        graphics.pose().scale(scale, scale, 1f);
        graphics.drawCenteredString(mc.font, text, 0, 0, color);
        graphics.pose().popPose();
    }
}
