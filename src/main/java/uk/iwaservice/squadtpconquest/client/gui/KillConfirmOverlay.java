package uk.iwaservice.squadtpconquest.client.gui;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.network.chat.Component;
import uk.iwaservice.squadtpconquest.client.ConquestClientData;
import uk.iwaservice.squadtpconquest.network.NoticePacket;

import java.util.List;

/**
 * Your own score popups (kills, assists, captures, ...) stacked over the hunger bar, newest at the bottom.
 * Deliberately over the hunger bar (right of center) rather than the health bar (left of center) - health
 * grows a second icon row above itself past 10 hearts/with absorption, which would collide with a fixed
 * offset; hunger never does.
 */
public class KillConfirmOverlay implements LayeredDraw.Layer {

    public static final KillConfirmOverlay INSTANCE = new KillConfirmOverlay();

    private static final int Y = 74;
    /** Clears {@link ConquestCaptureOverlay}'s label and bar while standing on a point. */
    private static final int Y_ON_POINT = 106;
    private static final int POP_MILLIS = 250;
    /** Roughly centered over vanilla's hunger bar, which is right-aligned to width/2 + 91. */
    private static final int X_OFFSET = 51;

    @Override
    public void render(GuiGraphics graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui) {
            return;
        }
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        List<ConquestClientData.ScorePopup> popups = ConquestClientData.getScorePopups();
        int y = height - (ConquestCaptureOverlay.isShowing() ? Y_ON_POINT : Y);
        for (int i = popups.size() - 1; i >= 0; i--) {
            ConquestClientData.ScorePopup popup = popups.get(i);
            NoticePacket.Kind kind = popup.notice().kind();
            boolean kill = kind == NoticePacket.Kind.KILL || kind == NoticePacket.Kind.HEADSHOT;
            int rgb = switch (kind) {
                case KILL, HEADSHOT -> 0xFF5555;
                case DEFEND, ATTACK, CAPTURE -> 0xFFCC33;
                case STREAK -> 0xFFAA00;
                default -> 0xFFFFFF;
            };
            // Pops in oversized and white, settling to its normal size and color.
            float pop = Math.max(0f, 1f - (net.minecraft.Util.getMillis() - popup.shownAt()) / (float) POP_MILLIS);
            float scale = (kill ? 1.3f : 1f) * (1f + 0.5f * pop * pop);
            graphics.pose().pushPose();
            graphics.pose().translate(width / 2f + X_OFFSET, y, 0);
            graphics.pose().scale(scale, scale, 1f);
            graphics.drawCenteredString(mc.font, text(popup), 0, 0, 0xFF000000 | towardsWhite(rgb, pop));
            graphics.pose().popPose();
            // The next (older) line sits above; kill lines are taller.
            if (i > 0) {
                NoticePacket.Kind above = popups.get(i - 1).notice().kind();
                y -= above == NoticePacket.Kind.KILL || above == NoticePacket.Kind.HEADSHOT ? 14 : 11;
            }
        }
    }

    private static Component text(ConquestClientData.ScorePopup popup) {
        NoticePacket n = popup.notice();
        Component line = switch (n.kind()) {
            case ASSIST -> Component.translatable("conquest.hud.assist", n.name());
            case DEFEND -> Component.translatable("conquest.hud.defend", n.name());
            case ATTACK -> Component.translatable("conquest.hud.attack", n.name());
            case CAPTURE -> Component.translatable("conquest.hud.capture", n.name());
            case REVIVE -> Component.translatable("conquest.hud.revive", n.name());
            case STREAK -> Component.translatable("conquest.career.streak", n.distance());
            default -> Component.translatable("conquest.hud.kill_confirm", n.name(), n.distance());
        };
        return Component.empty().append(line).append(n.amount() > 0 ? " +" + n.amount() : "")
                .append(popup.streak() > 1 ? " x" + popup.streak() : "");
    }

    private static int towardsWhite(int rgb, float t) {
        int out = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            int c = rgb >> shift & 0xFF;
            out |= c + Math.round((0xFF - c) * t) << shift;
        }
        return out;
    }
}
