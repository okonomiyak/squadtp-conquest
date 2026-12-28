package uk.iwaservice.squadtpconquest.client.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import uk.iwaservice.squadtpconquest.client.GuiBlurFix;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import uk.iwaservice.squadtp.client.SquadClientData;
import uk.iwaservice.squadtpconquest.client.ConquestClientData;
import uk.iwaservice.squadtpconquest.conquest.GameMode;
import uk.iwaservice.squadtpconquest.conquest.Medal;
import uk.iwaservice.squadtpconquest.conquest.Rank;
import uk.iwaservice.squadtpconquest.conquest.Team;
import uk.iwaservice.squadtpconquest.network.CareerPacket;
import uk.iwaservice.squadtpconquest.network.ConquestScoreboardPacket;
import uk.iwaservice.squadtpconquest.network.ConquestSyncPacket;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Full-round scoreboard (Right Alt by default; Tab stays vanilla). Mostly
 * display — every value comes from ConquestClientData/SquadClientData, both
 * kept fresh by S2C packets — plus a page-toggle button and the Suicide
 * button (self-service instant death, see {@code ConquestCommand#suicide}).
 */
public class ConquestScoreScreen extends Screen {
    private int savedBlur = -1;

    @Override
    public void removed() {
        if (savedBlur >= 0) {
            GuiBlurFix.restore(savedBlur);
            savedBlur = -1;
        }
        super.removed();
    }


    private static final int PAD = 12;
    // Gray/translucent so the game world stays visible behind it while open,
    // matching vanilla's Tab player-list look.
    private static final int COLOR_PANEL_BG = 0x90303030;
    private static final int COLOR_HEADER_BG = 0xA0202020;
    private static final int COLOR_ACCENT = 0xFFB0B0B0;
    private static final int COLOR_OUTLINE = 0xFF909090;
    private static final int COLOR_TEXT = 0xFFFFFF;
    private static final int COLOR_TEXT_DIM = 0xD0D4E0;
    private static final int COLOR_TEXT_FAINT = 0xA0A6B4;
    private static final int COLOR_SEPARATOR = 0x28FFFFFF;

    private static final int ROW_SELF_BG = 0x6060A0FF;
    private static final int ROW_SQUAD_BG = 0x5030C060;

    private static final int ICON_SIZE = 12;
    private static final int ICON_GAP = 4;
    private static final int ICON_CONTESTED = 0xFFFFDD33;

    private static final int MAX_ROWS = 20;
    private static final int PAGE_COUNT = 3;
    /** Unscaled height of the career page's content, and how far it may be enlarged. */
    private static final int CAREER_HEIGHT = 166;
    private static final double CAREER_MAX_SCALE = 1.5;
    /** Bronze, silver, gold; index 0 is no tier yet. */
    private static final int[] TIER_COLORS = {0xB0B0B0, 0xCD7F32, 0xD8E0E8, 0xFFCC33};

    private int panelWidth;
    private int panelLeft;
    private int panelTop;
    private int panelHeight;
    /** 0 = this round's stats, 1 = cumulative (lifetime) stats, 2 = your career. Cycled by the header button. */
    private int page;
    /** Squad Deathmatch list: index of the first visible row, moved by the mouse wheel. */
    private int sdmScroll;

    /** One line of the Squad Deathmatch list: a squad header ({@code entry == null}) or one of its members. */
    private record SdmRow(int squad, int kills, ConquestScoreboardPacket.Entry entry, int rank) {}

    public ConquestScoreScreen() {
        super(Component.translatable("conquest.score.title"));
    }

    @Override
    protected void init() {
        if (savedBlur < 0) savedBlur = GuiBlurFix.suppress();
        panelWidth = Math.min(640, this.width - 16);
        panelHeight = Math.min(420, this.height - 16);
        panelLeft = (this.width - panelWidth) / 2;
        panelTop = (this.height - panelHeight) / 2;

        addRenderableWidget(new FlatButton(Component.literal("»"), b -> page = (page + 1) % PAGE_COUNT,
                panelLeft + panelWidth - PAD - 20, panelTop + 4, 20, 16));

        if (ConquestClientData.getLastResult() != null) {
            addRenderableWidget(new FlatButton(Component.translatable("conquest.result.reopen"),
                    b -> this.minecraft.setScreen(new ConquestResultScreen()), panelLeft + panelWidth - PAD - 26 - this.font.width("9/9") - 6 - 50, panelTop + 4, 50, 16)); // left of the page counter
        }

        addRenderableWidget(new FlatButton(Component.translatable("conquest.score.suicide_button"),
                b -> command("conquest suicide"), panelLeft + (panelWidth - 50) / 2, panelTop + 4, 50, 16));
    }

    private void command(String cmd) {
        if (minecraft != null && minecraft.player != null) {
            minecraft.player.connection.sendCommand(cmd);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Deliberately no renderBackground(): this should overlay like vanilla's
        // Tab player list, not dim the whole game view like a menu screen.

        int l = panelLeft;
        int t = panelTop;
        int r = l + panelWidth;
        int b = t + panelHeight;
        graphics.fill(l, t, r, b, COLOR_PANEL_BG);
        graphics.fill(l, t, r, t + 24, COLOR_HEADER_BG);
        graphics.fill(l, t + 24, r, t + 25, COLOR_ACCENT);
        graphics.renderOutline(l - 1, t - 1, panelWidth + 2, panelHeight + 2, COLOR_OUTLINE);

        int elapsed = ConquestClientData.getRoundElapsedSeconds();
        MutableComponent header = this.title.copy().append(Component.literal("   " + formatTime(elapsed)));
        graphics.drawString(this.font, header, l + PAD, t + 8, COLOR_TEXT);
        String pageText = (page + 1) + "/" + PAGE_COUNT;
        graphics.drawString(this.font, pageText, r - PAD - 26 - this.font.width(pageText), t + 8, COLOR_TEXT_DIM);

        int cursor = t + 32;
        boolean sdm = ConquestClientData.getMode() == GameMode.SQUAD_DM;
        if (page == 2) {
            // The career page needs the whole panel: no ticket bar, point icons or spectator line.
            // Enlarged into the free space, in steps of whole screen pixels so the font stays crisp.
            double gui = this.minecraft.getWindow().getGuiScale();
            double fit = Math.min(CAREER_MAX_SCALE, (panelHeight - 30 - PAD) / (double) CAREER_HEIGHT);
            float scale = (float) Math.max(1, Math.floor(fit * gui) / gui);
            graphics.pose().pushPose();
            graphics.pose().translate(l, t + 30, 0);
            graphics.pose().scale(scale, scale, 1f);
            renderCareer(graphics, 0, (int) (panelWidth / scale), 0);
            graphics.pose().popPose();
            super.render(graphics, mouseX, mouseY, partialTick);
            return;
        }
        if (sdm) {
            cursor = renderSdmSummary(graphics, l, cursor);
            cursor += 6;
        } else {
            cursor = renderTicketBar(graphics, l, r, cursor);
            cursor += 4;
            cursor = renderPointIcons(graphics, l, r, cursor);
            cursor += 6;
        }

        List<ConquestScoreboardPacket.Entry> all = ConquestClientData.getScoreboard();
        int colWidth = (panelWidth - 3 * PAD) / 2;
        int leftColX = l + PAD;
        int rightColX = l + PAD * 2 + colWidth;

        if (page == 0) {
            cursor = renderSummaryLine(graphics, l, cursor);
            cursor += 4;
            graphics.fill(l + PAD, cursor, r - PAD, cursor + 1, COLOR_SEPARATOR);
            cursor += 8;

            if (sdm) {
                // Stops above the spectator line at the bottom of the panel.
                renderSdmList(graphics, leftColX, cursor, panelWidth - 2 * PAD, b - PAD - this.font.lineHeight - 8, all);
            } else {
                List<ConquestScoreboardPacket.Entry> teamA = sortedTeam(all, Team.A);
                List<ConquestScoreboardPacket.Entry> teamB = sortedTeam(all, Team.B);
                renderColumn(graphics, leftColX, cursor, colWidth, Team.A, teamA);
                renderColumn(graphics, rightColX, cursor, colWidth, Team.B, teamB);
            }
        } else {
            graphics.drawString(this.font, Component.translatable("conquest.score.lifetime_header")
                    .withStyle(ChatFormatting.GRAY), l + PAD, cursor, COLOR_TEXT);
            cursor += this.font.lineHeight + 4;
            graphics.fill(l + PAD, cursor, r - PAD, cursor + 1, COLOR_SEPARATOR);
            cursor += 8;

            renderLifetimeColumn(graphics, leftColX, cursor, panelWidth - 2 * PAD, sortedLifetime(all));
        }

        // Admins and spectators are shown here, separately from the team tally above — they
        // never contribute kills/deaths/assists/tickets/captures. The training range team isn't
        // included: those players aren't watching this match, they're off doing their own thing.
        List<ConquestScoreboardPacket.Entry> admins = new ArrayList<>();
        for (ConquestScoreboardPacket.Entry e : all) {
            if (e.team() == Team.ADMIN || e.team() == Team.SPECTATOR) {
                admins.add(e);
            }
        }
        if (!admins.isEmpty()) {
            renderAdminSection(graphics, l, r, b - PAD - this.font.lineHeight, admins);
        }

        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void renderCareer(GuiGraphics graphics, int left, int right, int y) {
        CareerPacket career = ConquestClientData.getCareer();
        if (career == null) {
            graphics.drawString(this.font, Component.translatable("conquest.career.loading"), left + PAD, y, COLOR_TEXT_FAINT);
            return;
        }
        int x = left + PAD;
        int width = right - left - 2 * PAD;

        int level = Rank.levelOf(career.lifetimeScore());
        Component title = KillFeedOverlay.levelTag(level).append(Component.translatable(Rank.titleKey(level)));
        graphics.drawString(this.font, title, x, y, COLOR_TEXT);
        boolean max = Rank.levelOf(Integer.MAX_VALUE) == level;
        String score = max ? String.valueOf(career.lifetimeScore()) : career.lifetimeScore() + "/" + Rank.scoreFor(level + 1);
        int barX = x + this.font.width(title) + 8;
        int barWidth = x + width - this.font.width(score) - 6 - barX;
        float progress = max ? 1f : (career.lifetimeScore() - Rank.scoreFor(level))
                / (float) (Rank.scoreFor(level + 1) - Rank.scoreFor(level));
        drawBar(graphics, barX, y + 2, barWidth, 4, progress, 0xFF000000 | Rank.color(level));
        graphics.drawString(this.font, score, x + width - this.font.width(score), y, COLOR_TEXT_DIM);
        y += 14;

        graphics.drawString(this.font, Component.translatable("conquest.career.missions").withStyle(ChatFormatting.GRAY), x, y, COLOR_TEXT);
        y += 11;
        for (CareerPacket.Mission m : career.missions()) {
            boolean done = m.progress() >= m.target();
            graphics.drawString(this.font, Component.translatable(m.stat().missionKey(), m.target()), x, y,
                    done ? COLOR_TEXT_FAINT : COLOR_TEXT);
            drawBar(graphics, x + width / 2, y + 2, width / 4, 4, m.progress() / (float) m.target(), 0xFF55CC55);
            String count = done ? "✔" : m.progress() + "/" + m.target();
            graphics.drawString(this.font, count, x + width * 3 / 4 + 6, y, done ? 0x55FF55 : COLOR_TEXT_DIM);
            String reward = "+" + career.missionScore();
            graphics.drawString(this.font, reward, x + width - this.font.width(reward), y, 0xFFCC33);
            y += 10;
        }
        y += 3;

        graphics.drawString(this.font, Component.translatable("conquest.career.medals").withStyle(ChatFormatting.GRAY), x, y, COLOR_TEXT);
        y += 11;
        int colWidth = (width - PAD) / 2;
        int lifetimeY = y;
        int roundY = y;
        for (Medal medal : Medal.values()) {
            int count = career.medals().get(medal.ordinal());
            if (medal.isLifetime()) {
                int tier = medal.tier(count);
                MutableComponent name = Component.translatable(medal.key());
                if (tier > 0) {
                    name.append(" ").append(Component.translatable("conquest.career.tier." + tier));
                }
                graphics.drawString(this.font, name, x, lifetimeY, TIER_COLORS[tier]);
                String next = count + "/" + medal.target(tier);
                graphics.drawString(this.font, next, x + colWidth - this.font.width(next), lifetimeY, COLOR_TEXT_DIM);
                drawBar(graphics, x, lifetimeY + 10, colWidth, 2, count / (float) medal.target(tier),
                        0xFF000000 | TIER_COLORS[Math.min(tier + 1, 3)]);
                lifetimeY += 15;
            } else {
                int roundX = x + colWidth + PAD;
                graphics.drawString(this.font, Component.translatable(medal.key()).append(" ×" + count), roundX, roundY,
                        count > 0 ? 0xFFCC33 : TIER_COLORS[0]);
                graphics.drawString(this.font, Component.translatable(medal.key() + ".desc", medal.target(0)),
                        roundX + 6, roundY + 9, COLOR_TEXT_FAINT);
                roundY += 19;
            }
        }
    }

    private static void drawBar(GuiGraphics graphics, int x, int y, int width, int height, float progress, int color) {
        graphics.fill(x, y, x + width, y + height, 0xA0000000);
        graphics.fill(x, y, x + Math.round(width * Math.min(1f, progress)), y + height, color);
    }

    /** "[level] name", with the name cut short rather than running into the stats to its right. */
    private void drawName(GuiGraphics graphics, ConquestScoreboardPacket.Entry e, int x, int y, int maxWidth) {
        MutableComponent tag = KillFeedOverlay.levelTag(Rank.levelOf(e.lifetimeScore()));
        graphics.drawString(this.font, tag, x, y, COLOR_TEXT);
        String name = this.font.plainSubstrByWidth(e.name(), maxWidth - this.font.width(tag));
        graphics.drawString(this.font, name, x + this.font.width(tag), y, e.nameColor() != 0 ? e.nameColor() : COLOR_TEXT);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        sdmScroll = Math.max(0, sdmScroll - (int) Math.signum(scrollY));
        return true;
    }

    /** Squad Deathmatch header: the kill limit and the top three squads. */
    private int renderSdmSummary(GuiGraphics graphics, int panelLeft, int y) {
        int limit = ConquestClientData.getSdmKillLimit();
        MutableComponent line = Component.translatable("conquest.score.sdm_limit", limit).withStyle(ChatFormatting.GRAY);
        List<ConquestSyncPacket.SdmSquadStatus> squads = ConquestClientData.getSdmSquads();
        for (int i = 0; i < Math.min(3, squads.size()); i++) {
            line.append("   ").append(ConquestHudOverlay.squadLabel(squads.get(i).number()))
                    .append(Component.literal(" " + squads.get(i).kills()).withStyle(ChatFormatting.WHITE));
        }
        graphics.drawCenteredString(this.font, line, panelLeft + panelWidth / 2, y, COLOR_TEXT);
        return y + this.font.lineHeight;
    }

    /**
     * Squad Deathmatch round page: one list grouped by squad in standings order, a colored header row
     * ("Squad N  K kills") followed by that squad's members by score. Players without a squad are
     * left out. Rows that don't fit between {@code y} and {@code maxY} are reached with the mouse wheel.
     */
    private void renderSdmList(GuiGraphics graphics, int x, int y, int width, int maxY,
                                List<ConquestScoreboardPacket.Entry> all) {
        graphics.drawString(this.font, Component.translatable("conquest.score.col_header"), x, y, COLOR_TEXT_FAINT);
        y += 11;

        List<SdmRow> rows = new ArrayList<>();
        for (ConquestSyncPacket.SdmSquadStatus squad : ConquestClientData.getSdmSquads()) {
            rows.add(new SdmRow(squad.number(), squad.kills(), null, 0));
            List<ConquestScoreboardPacket.Entry> members = new ArrayList<>();
            for (ConquestScoreboardPacket.Entry e : all) {
                if (e.team() == Team.SQUAD && e.sdmSquad() == squad.number()) {
                    members.add(e);
                }
            }
            members.sort(Comparator.comparingInt(ConquestScoreboardPacket.Entry::score).reversed());
            for (int i = 0; i < members.size(); i++) {
                rows.add(new SdmRow(squad.number(), squad.kills(), members.get(i), i + 1));
            }
        }

        int visible = Math.max(1, (maxY - y) / 10);
        sdmScroll = Math.min(sdmScroll, Math.max(0, rows.size() - visible));
        UUID self = selfUuid();
        java.util.Set<UUID> squadMates = squadMateUuids();
        for (int i = sdmScroll; i < Math.min(rows.size(), sdmScroll + visible); i++) {
            SdmRow row = rows.get(i);
            if (row.entry() == null) {
                graphics.fill(x - 2, y - 1, x + width, y + 9, 0x60000000 | Team.sdmSquadRgb(row.squad()));
                graphics.drawString(this.font, Component.empty().append(ConquestHudOverlay.squadLabel(row.squad()))
                        .append("  ").append(Component.translatable("conquest.score.sdm_kills", row.kills())), x, y, COLOR_TEXT);
            } else {
                boolean isSelf = row.entry().uuid().equals(self);
                if (isSelf) {
                    graphics.fill(x - 2, y - 1, x + width, y + 9, ROW_SELF_BG);
                } else if (squadMates.contains(row.entry().uuid())) {
                    graphics.fill(x - 2, y - 1, x + width, y + 9, ROW_SQUAD_BG);
                }
                drawRow(graphics, x + 6, y, width - 6, row.rank(), row.entry());
            }
            y += 10;
        }
        if (rows.size() > visible) {
            String hint = "▲▼ " + (sdmScroll + 1) + "-" + Math.min(rows.size(), sdmScroll + visible) + "/" + rows.size();
            graphics.drawString(this.font, hint, x + width - this.font.width(hint), maxY, COLOR_TEXT_FAINT);
        }
    }

    private int renderTicketBar(GuiGraphics graphics, int panelLeft, int panelRight, int y) {
        int barWidth = 260;
        int barHeight = 10;
        int x = panelLeft + (panelWidth - barWidth) / 2;
        int ticketsA = ConquestClientData.getTicketsA();
        int ticketsB = ConquestClientData.getTicketsB();
        int total = Math.max(1, ticketsA + ticketsB);
        int split = Math.round(barWidth * ticketsA / (float) total);
        boolean koth = ConquestClientData.getMode() == GameMode.KOTH;
        int target = Math.max(1, ConquestClientData.getKothTargetScore());

        graphics.fill(x - 1, y - 1, x + barWidth + 1, y + barHeight + 1, 0xA0000000);
        if (koth) {
            ConquestHudOverlay.fillKothBar(graphics, x, y, barWidth, barHeight, ticketsA, ticketsB, target,
                    Team.A.hudColor(), Team.B.hudColor());
        } else {
            graphics.fill(x, y, x + split, y + barHeight, Team.A.hudColor());
            graphics.fill(x + split, y, x + barWidth, y + barHeight, Team.B.hudColor());
        }

        String aText = koth ? ticketsA + "/" + target : String.valueOf(ticketsA);
        String bText = koth ? ticketsB + "/" + target : String.valueOf(ticketsB);
        graphics.drawString(this.font, aText, x - this.font.width(aText) - 4, y + 1, COLOR_TEXT);
        graphics.drawString(this.font, bText, x + barWidth + 4, y + 1, COLOR_TEXT);
        return y + barHeight;
    }

    private int renderPointIcons(GuiGraphics graphics, int panelLeft, int panelRight, int y) {
        if (ConquestClientData.getPoints().isEmpty()) {
            return y;
        }
        record PointIcon(String name, Team activeTeam, boolean contested) {}
        List<PointIcon> points = new ArrayList<>();
        boolean koth = ConquestClientData.getMode() == GameMode.KOTH;
        for (ConquestSyncPacket.PointStatus p : ConquestClientData.getPoints()) {
            if (!koth || p.active()) { // King of the Hill: only the hill and the announced next hill
                points.add(new PointIcon(p.name(), ConquestClientData.displayTeam(p), p.contested()));
            }
        }
        if (points.isEmpty()) {
            return y;
        }

        int totalWidth = points.size() * ICON_SIZE + (points.size() - 1) * ICON_GAP;
        int startX = panelLeft + (panelWidth - totalWidth) / 2;

        for (int i = 0; i < points.size(); i++) {
            PointIcon icon = points.get(i);
            int x = startX + i * (ICON_SIZE + ICON_GAP);
            int color = icon.contested() ? ICON_CONTESTED : icon.activeTeam().hudColor();
            graphics.fill(x, y, x + ICON_SIZE, y + ICON_SIZE, color);
            graphics.renderOutline(x, y, ICON_SIZE, ICON_SIZE, 0xFFFFFFFF);
            String initial = icon.name().isEmpty() ? "?" : icon.name().substring(0, 1).toUpperCase();
            graphics.drawCenteredString(this.font, Component.literal(initial),
                    x + ICON_SIZE / 2, y + 2, COLOR_TEXT);
        }
        return y + ICON_SIZE;
    }

    /** Sector-control diff, per-team death totals, and the viewer's own K/D/A + score. */
    private int renderSummaryLine(GuiGraphics graphics, int panelLeft, int y) {
        int sectorsA = 0;
        int sectorsB = 0;
        for (ConquestSyncPacket.PointStatus p : ConquestClientData.getPoints()) {
            Team active = Team.resolveActive(p.owner(), p.capturingTeam(), p.flagLevel());
            if (active == Team.A) {
                sectorsA++;
            } else if (active == Team.B) {
                sectorsB++;
            }
        }
        int deathsA = 0;
        int deathsB = 0;
        UUID self = selfUuid();
        int selfKills = 0;
        int selfDeaths = 0;
        int selfRevives = 0;
        int selfCaptures = 0;
        int selfScore = 0;
        for (ConquestScoreboardPacket.Entry e : ConquestClientData.getScoreboard()) {
            if (e.team() == Team.A) {
                deathsA += e.deaths();
            } else if (e.team() == Team.B) {
                deathsB += e.deaths();
            }
            if (e.uuid().equals(self)) {
                selfKills = e.kills();
                selfDeaths = e.deaths();
                selfRevives = e.revives();
                selfCaptures = e.captures();
                selfScore = e.score();
            }
        }

        MutableComponent line = Component.empty();
        if (!ConquestClientData.getPoints().isEmpty() && ConquestClientData.getMode() != GameMode.KOTH) {
            line.append(Component.translatable("conquest.score.sectors", sectorsA, sectorsB)
                    .withStyle(ChatFormatting.GRAY))
                    .append("   ");
        }
        if (ConquestClientData.getMode() != GameMode.SQUAD_DM) {
            line.append(Component.translatable("conquest.score.deaths", deathsA, deathsB).withStyle(ChatFormatting.GRAY))
                    .append("   ");
        }
        line.append(Component.translatable("conquest.score.your_kdr",
                                selfKills, selfDeaths, selfRevives, selfCaptures, selfScore)
                        .withStyle(ChatFormatting.YELLOW));
        graphics.drawString(this.font, line, panelLeft + PAD, y, COLOR_TEXT);
        return y + this.font.lineHeight;
    }

    private void renderColumn(GuiGraphics graphics, int x, int y, int width, Team team,
                               List<ConquestScoreboardPacket.Entry> entries) {
        MutableComponent header = team.display().copy()
                .append(Component.literal("  (" + entries.size() + ")").withStyle(ChatFormatting.GRAY));
        graphics.drawString(this.font, header, x, y, COLOR_TEXT);
        y += 12;

        graphics.drawString(this.font, Component.translatable("conquest.score.col_header"), x, y, COLOR_TEXT_FAINT);
        y += 11;

        UUID self = selfUuid();
        java.util.Set<UUID> squadMates = squadMateUuids();

        int shown = Math.min(MAX_ROWS, entries.size());
        int ownRank = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).uuid().equals(self)) {
                ownRank = i + 1;
                break;
            }
        }

        for (int i = 0; i < shown; i++) {
            ConquestScoreboardPacket.Entry e = entries.get(i);
            boolean isSelf = e.uuid().equals(self);
            boolean isSquadMate = !isSelf && squadMates.contains(e.uuid());
            if (isSelf) {
                graphics.fill(x - 2, y - 1, x + width, y + 9, ROW_SELF_BG);
            } else if (isSquadMate) {
                graphics.fill(x - 2, y - 1, x + width, y + 9, ROW_SQUAD_BG);
            }
            drawRow(graphics, x, y, width, i + 1, e);
            y += 10;
        }

        if (ownRank > MAX_ROWS) {
            y += 2;
            graphics.fill(x + PAD, y - 3, x + width, y + 8, COLOR_SEPARATOR);
            ConquestScoreboardPacket.Entry own = entries.get(ownRank - 1);
            graphics.fill(x - 2, y - 1, x + width, y + 9, ROW_SELF_BG);
            drawRow(graphics, x, y, width, ownRank, own);
        }
    }

    /**
     * Single ranked list (no team split — a player's team affiliation may well have changed across
     * the rounds these totals span, so splitting by their *current* team would be misleading),
     * ranked by cumulative (cross-round) score even though the score itself isn't shown, with K/D
     * counts, K/D ratio and revive count instead.
     */
    private void renderLifetimeColumn(GuiGraphics graphics, int x, int y, int width,
                                       List<ConquestScoreboardPacket.Entry> entries) {
        graphics.drawString(this.font, Component.translatable("conquest.score.col_header_lifetime"), x, y, COLOR_TEXT_FAINT);
        y += 11;

        UUID self = selfUuid();
        java.util.Set<UUID> squadMates = squadMateUuids();

        int shown = Math.min(MAX_ROWS, entries.size());
        int ownRank = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).uuid().equals(self)) {
                ownRank = i + 1;
                break;
            }
        }

        for (int i = 0; i < shown; i++) {
            ConquestScoreboardPacket.Entry e = entries.get(i);
            boolean isSelf = e.uuid().equals(self);
            boolean isSquadMate = !isSelf && squadMates.contains(e.uuid());
            if (isSelf) {
                graphics.fill(x - 2, y - 1, x + width, y + 9, ROW_SELF_BG);
            } else if (isSquadMate) {
                graphics.fill(x - 2, y - 1, x + width, y + 9, ROW_SQUAD_BG);
            }
            drawLifetimeRow(graphics, x, y, width, i + 1, e);
            y += 10;
        }

        if (ownRank > MAX_ROWS) {
            y += 2;
            graphics.fill(x + PAD, y - 3, x + width, y + 8, COLOR_SEPARATOR);
            ConquestScoreboardPacket.Entry own = entries.get(ownRank - 1);
            graphics.fill(x - 2, y - 1, x + width, y + 9, ROW_SELF_BG);
            drawLifetimeRow(graphics, x, y, width, ownRank, own);
        }
    }

    private void drawLifetimeRow(GuiGraphics graphics, int x, int y, int width, int rank, ConquestScoreboardPacket.Entry e) {
        graphics.drawString(this.font, "#" + rank, x, y, COLOR_TEXT_DIM);
        String stats = e.lifetimeKills() + "  " + e.lifetimeDeaths()
                + "  " + formatKd(e.lifetimeKills(), e.lifetimeDeaths()) + "  " + e.lifetimeRevives()
                + "  " + e.lifetimeCaptures() + "  " + e.lifetimeWins() + "-" + e.lifetimeLosses();
        drawName(graphics, e, x + 22, y, width - 26 - this.font.width(stats));
        graphics.drawString(this.font, stats, x + width - this.font.width(stats), y, COLOR_TEXT_DIM);
    }

    private static String formatKd(int kills, int deaths) {
        double ratio = deaths == 0 ? kills : (double) kills / deaths;
        return String.format("(%.2f)", ratio);
    }

    /** Everyone except admins/spectators (who never accrue kills/deaths/revives), regardless of current team. */
    private static List<ConquestScoreboardPacket.Entry> sortedLifetime(List<ConquestScoreboardPacket.Entry> all) {
        List<ConquestScoreboardPacket.Entry> list = new ArrayList<>();
        for (ConquestScoreboardPacket.Entry e : all) {
            if (e.team() != Team.ADMIN && e.team() != Team.SPECTATOR) {
                list.add(e);
            }
        }
        list.sort(Comparator.comparingInt(ConquestScoreboardPacket.Entry::lifetimeScore).reversed());
        return list;
    }

    private void renderAdminSection(GuiGraphics graphics, int panelLeft, int panelRight, int y,
                                     List<ConquestScoreboardPacket.Entry> admins) {
        graphics.fill(panelLeft + PAD, y - 4, panelRight - PAD, y - 3, COLOR_SEPARATOR);
        MutableComponent line = Component.translatable("conquest.score.spectating").withStyle(ChatFormatting.GOLD)
                .append(": ");
        boolean first = true;
        for (ConquestScoreboardPacket.Entry e : admins) {
            if (!first) {
                line.append(Component.literal(", ").withStyle(ChatFormatting.GRAY));
            }
            first = false;
            line.append(Component.literal(e.name()).withStyle(ChatFormatting.GRAY));
        }
        graphics.drawString(this.font, line, panelLeft + PAD, y, COLOR_TEXT);
    }

    private void drawRow(GuiGraphics graphics, int x, int y, int width, int rank, ConquestScoreboardPacket.Entry e) {
        graphics.drawString(this.font, "#" + rank, x, y, COLOR_TEXT_DIM);
        String stats = e.score() + "  " + e.kills() + "/" + e.deaths() + "/" + e.revives() + "/" + e.captures();
        drawName(graphics, e, x + 22, y, width - 26 - this.font.width(stats));
        graphics.drawString(this.font, stats, x + width - this.font.width(stats), y, COLOR_TEXT_DIM);
    }

    private static List<ConquestScoreboardPacket.Entry> sortedTeam(
            List<ConquestScoreboardPacket.Entry> all, Team team) {
        List<ConquestScoreboardPacket.Entry> list = new ArrayList<>();
        for (ConquestScoreboardPacket.Entry e : all) {
            if (e.team() == team) {
                list.add(e);
            }
        }
        list.sort(Comparator.comparingInt(ConquestScoreboardPacket.Entry::score).reversed());
        return list;
    }

    private java.util.Set<UUID> squadMateUuids() {
        if (!SquadClientData.isInSquad()) {
            return java.util.Set.of();
        }
        return SquadClientData.getMembers().keySet();
    }

    @javax.annotation.Nullable
    private UUID selfUuid() {
        return this.minecraft != null && this.minecraft.player != null ? this.minecraft.player.getUUID() : null;
    }

    private static String formatTime(int totalSeconds) {
        int m = totalSeconds / 60;
        int s = totalSeconds % 60;
        return String.format("%d:%02d", m, s);
    }
}
