package uk.iwaservice.squadtpconquest.client.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import uk.iwaservice.squadtpconquest.client.GuiBlurFix;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;
import uk.iwaservice.squadtp.client.SquadClientData;
import uk.iwaservice.squadtpconquest.client.ConquestClientData;
import uk.iwaservice.squadtpconquest.conquest.GameMode;
import uk.iwaservice.squadtpconquest.conquest.RoundState;
import uk.iwaservice.squadtpconquest.conquest.Sector;
import uk.iwaservice.squadtpconquest.conquest.Team;
import uk.iwaservice.squadtpconquest.network.AdminInfoPacket;
import uk.iwaservice.squadtpconquest.network.ConquestSyncPacket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Conquest status window, opened by right-clicking a flag block. Player
 * actions (admin radius/start/stop; team join is chat-command-only, see
 * {@link #buildStatusTab}) simply send the corresponding /conquest command,
 * so server-side validation stays the single source of truth exactly like
 * squadtp's GUI.
 *
 * Tabbed: everyone sees STATUS (tickets/points/team/squad); admins additionally
 * get SETUP (point/spawn/zone/mode/round controls), AREAS (zone wand selection),
 * READY (start checks, presets), PLAYERS (teams) and, only in breakthrough
 * mode, SECTORS. Only one tab's content exists on screen at a time, so the
 * panel is much shorter than the old single-scroll layout.
 *
 * The admin quick-setup controls (radius box + place/spawn buttons) always
 * target the default point named "Alpha" — managing additional named points
 * is done via /conquest point add|remove|list rather than in this small panel.
 */
public class ConquestScreen extends Screen {
    private int savedBlur = -1;

    @Override
    public void removed() {
        if (savedBlur >= 0) {
            GuiBlurFix.restore(savedBlur);
            savedBlur = -1;
        }
        super.removed();
    }


    private enum Tab {
        STATUS("conquest.gui.tab_status"),
        SETUP("conquest.gui.tab_setup"),
        SECTORS("conquest.gui.tab_sectors"),
        AREAS("conquest.gui.tab_areas"),
        READY("conquest.gui.tab_ready"),
        PLAYERS("conquest.gui.tab_players");

        private final String labelKey;

        Tab(String labelKey) {
            this.labelKey = labelKey;
        }
    }

    private static final String DEFAULT_POINT = "Alpha";
    private static final int DEFAULT_RADIUS = 10;
    private static final int MAX_POINT_ROWS = 5;
    private static final int MAX_SECTOR_ROWS = 5;
    private static final int MAX_SQUAD_ROWS = 5;
    private static final int MAX_CALLIN_ROWS = 5;
    private static final int MAX_AREA_ROWS = 4;
    private static final int MAX_CHECK_LINES = 6;
    private static final int MAX_PRESET_ROWS = 4;
    private static final int MAX_PLAYER_ROWS = 10;

    private static final int HEADER_H = 24;
    private static final int PAD = 12;

    private static final int COLOR_TEXT = FlatButton.COLOR_TEXT;
    private static final int COLOR_TEXT_DIM = FlatButton.COLOR_TEXT_DIM;
    private static final int COLOR_TEXT_FAINT = 0xFF6C727A;
    private static final int COLOR_SEPARATOR = FlatButton.COLOR_CARD_LINE;

    private int panelWidth = 280;
    private int panelLeft;
    private int panelTop;
    private int panelHeight;
    private int dataRevision = -1;

    private Tab activeTab = Tab.STATUS;

    // STATUS tab row offsets, computed once per rebuild so render() can align
    // text with the buttons created at the same y. Only meaningful while
    // activeTab == STATUS; render()/mouseScrolled() gate on the tab, not on
    // sentinel values, so stale leftovers from a previous tab can't leak through.
    private int ticketsY;
    private int pointsY;
    private int pointRows;
    private int teamY;
    private int squadY;
    private int callInY;
    private int callInRows;

    // SETUP tab.
    private int adminY;

    // SECTORS tab (breakthrough only).
    private int sectorY;
    private int sectorRows;
    private Map<Integer, List<String>> sectorPoints = Map.of();
    private List<Integer> sectorNumbersOrdered = List.of();
    private final Map<Integer, Sector.Role> sectorRoles = new TreeMap<>();

    // AREAS / READY / PLAYERS tabs: text is laid out during rebuild (x/y relative to the panel),
    // so render() never indexes into server lists that may have shrunk since.
    private record Text(int x, int y, FormattedCharSequence text, int color) {}

    private final List<Text> texts = new ArrayList<>();
    private int listScroll;
    private int listMax;
    private int hintY;
    private int hintOffset;
    private int hintRows;
    private int hintTotal;

    /** Command of the confirm button that was pressed once and waits for the second press. */
    private String armedCommand;
    private EditBox zoneNameBox;
    private EditBox presetNameBox;
    /** Last free zone name the server suggested. */
    private String zoneSuggestion = "";

    // Scroll offsets for the three lists that can overflow their fixed row cap. Persist across
    // rebuild() (unlike EditBox contents) so scrolling survives the once-a-second data refresh.
    private int pointScrollOffset;
    private int sectorScrollOffset;
    private int squadScrollOffset;
    private int callInScrollOffset;

    private EditBox radiusBox;
    private EditBox sectorNumberBox;
    private EditBox sectorRadiusBox;
    private EditBox pointNameBox;
    private EditBox timeLimitBox;

    public ConquestScreen() {
        super(Component.translatable("conquest.gui.title"));
    }

    /** Opens on the AREAS tab (sneak + right-click with the zone wand). */
    public static ConquestScreen areas() {
        ConquestScreen screen = new ConquestScreen();
        screen.activeTab = Tab.AREAS;
        return screen;
    }

    @Override
    protected void init() {
        if (savedBlur < 0) savedBlur = GuiBlurFix.suppress();
        rebuild();
    }

    @Override
    public void tick() {
        if (dataRevision != ConquestClientData.getRevision()) {
            rebuild();
        }
    }

    private void rebuild() {
        boolean zoneFocused = zoneNameBox != null && getFocused() == zoneNameBox;
        boolean presetFocused = presetNameBox != null && getFocused() == presetNameBox;
        clearWidgets();
        texts.clear();
        listMax = 0;
        hintTotal = 0;
        dataRevision = ConquestClientData.getRevision();

        boolean admin = ConquestClientData.canAdmin();
        panelWidth = Math.min(admin ? 320 : 280, this.width - 16);
        panelLeft = (this.width - panelWidth) / 2;

        List<Tab> tabs = new ArrayList<>();
        tabs.add(Tab.STATUS);
        if (admin) {
            tabs.add(Tab.SETUP);
            if (ConquestClientData.getMode() == GameMode.BREAKTHROUGH) {
                tabs.add(Tab.SECTORS);
            }
            tabs.add(Tab.AREAS);
            tabs.add(Tab.READY);
            tabs.add(Tab.PLAYERS);
        }
        if (!tabs.contains(activeTab)) {
            activeTab = Tab.STATUS;
        }

        int cursor = HEADER_H + 8;

        if (tabs.size() > 1) {
            int gap = 4;
            int tabWidth = (panelWidth - 2 * PAD - gap * (tabs.size() - 1)) / tabs.size();
            for (int i = 0; i < tabs.size(); i++) {
                Tab tab = tabs.get(i);
                Button tabButton = FlatButton.tab(Component.translatable(tab.labelKey), b -> {
                            activeTab = tab;
                            armedCommand = null;
                            listScroll = 0;
                            rebuild();
                        }, panelLeft + PAD + i * (tabWidth + gap), 0, tabWidth, 16, () -> tab == activeTab);
                placeAt(tabButton, cursor);
                addRenderableWidget(tabButton);
            }
            cursor += 20;
        }

        if (activeTab == Tab.STATUS) {
            cursor = buildStatusTab(cursor);
        } else if (activeTab == Tab.SETUP) {
            cursor = buildSetupTab(cursor);
        } else if (activeTab == Tab.SECTORS) {
            cursor = buildSectorSection(cursor);
        } else if (activeTab == Tab.AREAS) {
            cursor = buildAreasTab(cursor);
        } else if (activeTab == Tab.READY) {
            cursor = buildReadyTab(cursor);
        } else {
            cursor = buildPlayersTab(cursor);
        }

        panelHeight = cursor + PAD;
        // Widgets were placed against the previous panelTop; move them to the new one.
        int oldTop = panelTop;
        panelTop = Math.max(12, (this.height - panelHeight) / 2 - 8);
        for (var child : children()) {
            if (child instanceof AbstractWidget widget) {
                widget.setY(widget.getY() + panelTop - oldTop);
            }
        }

        if (zoneFocused && children().contains(zoneNameBox)) {
            setFocused(zoneNameBox);
        } else if (presetFocused && children().contains(presetNameBox)) {
            setFocused(presetNameBox);
        }
    }

    /**
     * Tickets/point list + current-team status (read-only to everyone) + squad roster. No team
     * join buttons here (2026-08-19 removed) — team assignment is `/conquest team join` only, so
     * this can't get out of sync with the {@code teamJoinRequiresOp}/{@code lockTeamChangeDuringRound}
     * server-side gates without duplicating that logic client-side.
     */
    private int buildStatusTab(int cursor) {
        ticketsY = cursor;
        cursor += 16;

        pointsY = cursor;
        List<ConquestSyncPacket.PointStatus> points = ConquestClientData.getPoints();
        pointScrollOffset = clamp(pointScrollOffset, 0, Math.max(0, points.size() - MAX_POINT_ROWS));
        pointRows = points.isEmpty() ? 1 : Math.min(MAX_POINT_ROWS, points.size());
        cursor += pointRows * 11 + 6;

        teamY = cursor;
        cursor = teamY + 16;

        squadY = cursor;
        boolean inSquad = SquadClientData.isInSquad();
        List<ConquestSyncPacket.SquadStatus> joinableSquads = ConquestClientData.getJoinableSquads();
        int squadTotal = inSquad ? SquadClientData.getMembers().size() : joinableSquads.size();
        squadScrollOffset = clamp(squadScrollOffset, 0, Math.max(0, squadTotal - MAX_SQUAD_ROWS));
        int squadRows = (inSquad || !joinableSquads.isEmpty()) ? Math.min(MAX_SQUAD_ROWS, squadTotal) : 0;
        cursor = squadY + 16 + squadRows * 12 + (squadRows == 0 ? 12 : 0);
        // Not in a squad: each visible row of other-squads-on-your-team gets a "request to join"
        // button (/squad join <leaderName>, squadtp's own request-join flow — the leader approves
        // or it joins immediately if the squad has open join enabled). Your own squad's member
        // list (when you're in one) is plain text with no widgets, drawn in render() instead.
        if (!inSquad) {
            for (int row = 0; row < squadRows; row++) {
                ConquestSyncPacket.SquadStatus squad = joinableSquads.get(squadScrollOffset + row);
                Button join = new FlatButton(Component.translatable("conquest.gui.squad_join"),
                        b -> command("squad join " + squad.leaderName()), panelLeft + panelWidth - PAD - 44, 0, 44, 12);
                placeAt(join, squadY + 12 + row * 12);
                addRenderableWidget(join);
            }
        }

        List<ConquestSyncPacket.CallInStatus> callIns = ConquestClientData.getCallIns();
        if (!callIns.isEmpty()) {
            cursor += 4;
            callInY = cursor;
            cursor += 12;
            callInScrollOffset = clamp(callInScrollOffset, 0, Math.max(0, callIns.size() - MAX_CALLIN_ROWS));
            callInRows = Math.min(MAX_CALLIN_ROWS, callIns.size());
            int availableScore = ConquestClientData.getAvailableScore();
            for (int row = 0; row < callInRows; row++) {
                ConquestSyncPacket.CallInStatus callIn = callIns.get(callInScrollOffset + row);
                Button use = new FlatButton(Component.translatable("conquest.gui.callin_use"),
                        b -> command("conquest callin use " + callIn.name()), panelLeft + panelWidth - PAD - 40, 0, 40, 12);
                use.active = availableScore >= callIn.scoreCost();
                placeAt(use, cursor + row * 13);
                addRenderableWidget(use);
            }
            cursor += callInRows * 13 + 4;
        }

        return cursor;
    }

    /** Default point placement, team spawns, home zone corners, mode switch, round control. */
    private int buildSetupTab(int cursor) {
        adminY = cursor;
        cursor += 20;

        String previousRadius = radiusBox != null ? radiusBox.getValue() : null;
        radiusBox = new EditBox(this.font, panelLeft + PAD + 40, 0, 50, 16, Component.translatable("conquest.gui.radius"));
        if (previousRadius != null) {
            radiusBox.setValue(previousRadius);
        } else {
            ConquestSyncPacket.PointStatus defaultPoint = ConquestClientData.getPoint(DEFAULT_POINT);
            radiusBox.setValue(String.valueOf(defaultPoint != null ? defaultPoint.radius() : DEFAULT_RADIUS));
        }
        radiusBox.setMaxLength(3);
        placeAt(radiusBox, cursor - 4);
        addRenderableWidget(radiusBox);

        Button placePoint = new FlatButton(Component.translatable("conquest.gui.place_point"),
                b -> command("conquest point add " + DEFAULT_POINT + " " + radiusBox.getValue()), panelLeft + panelWidth - PAD - 90, 0, 90, 16);
        placeAt(placePoint, cursor - 4);
        addRenderableWidget(placePoint);
        cursor += 20;

        int half = (panelWidth - 2 * PAD - 4) / 2;
        Button spawnA = new FlatButton(Component.translatable("conquest.gui.place_spawn_a"),
                b -> command("conquest spawn a"), panelLeft + PAD, 0, half, 18);
        placeAt(spawnA, cursor);
        addRenderableWidget(spawnA);
        Button spawnB = new FlatButton(Component.translatable("conquest.gui.place_spawn_b"),
                b -> command("conquest spawn b"), panelLeft + PAD + half + 4, 0, half, 18);
        placeAt(spawnB, cursor);
        addRenderableWidget(spawnB);
        cursor += 22;

        // Home zones apply in every game mode (unlike the sector tab), so they sit here
        // alongside spawn setup. The zone is a box between two corners (not a radius), so
        // each team gets a "stand here" button per corner rather than a single "place" button;
        // set/remove rely on server-side validation for feedback (chat message), same as every
        // other admin button in this tab.
        Button zoneACorner1 = new FlatButton(Component.translatable("conquest.gui.zone_a_corner1"),
                b -> command("conquest zone a corner1"), panelLeft + PAD, 0, half, 16);
        placeAt(zoneACorner1, cursor);
        addRenderableWidget(zoneACorner1);
        Button zoneACorner2 = new FlatButton(Component.translatable("conquest.gui.zone_a_corner2"),
                b -> command("conquest zone a corner2"), panelLeft + PAD + half + 4, 0, half, 16);
        placeAt(zoneACorner2, cursor);
        addRenderableWidget(zoneACorner2);
        cursor += 18;

        Button zoneBCorner1 = new FlatButton(Component.translatable("conquest.gui.zone_b_corner1"),
                b -> command("conquest zone b corner1"), panelLeft + PAD, 0, half, 16);
        placeAt(zoneBCorner1, cursor);
        addRenderableWidget(zoneBCorner1);
        Button zoneBCorner2 = new FlatButton(Component.translatable("conquest.gui.zone_b_corner2"),
                b -> command("conquest zone b corner2"), panelLeft + PAD + half + 4, 0, half, 16);
        placeAt(zoneBCorner2, cursor);
        addRenderableWidget(zoneBCorner2);
        cursor += 18;

        Button removeZoneA = new FlatButton(Component.translatable("conquest.gui.remove_zone_a"),
                b -> command("conquest zone a remove"), panelLeft + PAD, 0, half, 14);
        placeAt(removeZoneA, cursor);
        addRenderableWidget(removeZoneA);
        Button removeZoneB = new FlatButton(Component.translatable("conquest.gui.remove_zone_b"),
                b -> command("conquest zone b remove"), panelLeft + PAD + half + 4, 0, half, 14);
        placeAt(removeZoneB, cursor);
        addRenderableWidget(removeZoneB);
        cursor += 20;

        Button wand = new FlatButton(Component.translatable("conquest.gui.wand"),
                b -> command("give @s squadtpconquest:zone_wand"), panelLeft + PAD, 0, panelWidth - 2 * PAD, 16);
        placeAt(wand, cursor);
        addRenderableWidget(wand);
        cursor += 18;

        GameMode currentMode = ConquestClientData.getMode();
        GameMode[] modes = GameMode.values();
        GameMode nextMode = modes[(currentMode.ordinal() + 1) % modes.length];
        Button modeToggle = new FlatButton(Component.translatable("conquest.gui.mode_toggle", currentMode.display()),
                b -> command("conquest mode set " + nextMode.key()), panelLeft + PAD, 0, panelWidth - 2 * PAD, 18);
        placeAt(modeToggle, cursor);
        addRenderableWidget(modeToggle);
        cursor += 22;

        addRoundButton(cursor);
        cursor += 26;

        return cursor;
    }

    /** Start / cancel / stop / reset, depending on the round state. */
    private void addRoundButton(int relY) {
        RoundState state = ConquestClientData.getState();
        String toggleKey = switch (state) {
            case WAITING -> "conquest.gui.start";
            case STARTING -> "conquest.gui.cancel";
            case IN_PROGRESS -> "conquest.gui.stop";
            case ENDED -> "conquest.gui.reset";
        };
        String toggleCommand = switch (state) {
            case WAITING -> "conquest start";
            case STARTING, IN_PROGRESS -> "conquest stop";
            case ENDED -> "conquest reset";
        };
        Button toggle = new FlatButton(Component.translatable(toggleKey), b -> command(toggleCommand), panelLeft + PAD, 0, panelWidth - 2 * PAD, 20);
        placeAt(toggle, relY);
        addRenderableWidget(toggle);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** Right-aligned "3-7/12"-style hint, shown only when a list has more entries than fit (scroll here). */
    private void drawScrollHint(GuiGraphics graphics, int panelRight, int y, int offset, int visibleRows, int total) {
        if (total <= visibleRows) {
            return;
        }
        String text = (offset + 1) + "-" + Math.min(total, offset + visibleRows) + "/" + total;
        graphics.drawString(this.font, text, panelRight - PAD - this.font.width(text), y, COLOR_TEXT_FAINT);
    }

    /**
     * Sector layout management: list of existing sectors (with a remove button each), then
     * fields to add a new capture point to a sector (creating it if new) and set its
     * attacker/defender spawn and time-limit override. Full point/spawn CRUD stays
     * command-only for the base conquest point ("Alpha") — this tab is breakthrough-only.
     */
    private int buildSectorSection(int cursor) {
        Map<Integer, List<String>> allSectorPoints = new TreeMap<>();
        for (ConquestSyncPacket.PointStatus p : ConquestClientData.getPoints()) {
            if (p.sectorNumber() > 0) {
                allSectorPoints.computeIfAbsent(p.sectorNumber(), k -> new ArrayList<>()).add(p.name());
            }
        }
        sectorRoles.clear();
        for (AdminInfoPacket.SectorInfo sector : ConquestClientData.getAdminInfo().sectors()) {
            allSectorPoints.computeIfAbsent(sector.number(), k -> new ArrayList<>());
            sectorRoles.put(sector.number(), sector.role());
        }
        sectorPoints = allSectorPoints;
        sectorNumbersOrdered = new ArrayList<>(allSectorPoints.keySet());
        sectorScrollOffset = clamp(sectorScrollOffset, 0, Math.max(0, sectorNumbersOrdered.size() - MAX_SECTOR_ROWS));

        sectorY = cursor;
        cursor += 12;

        sectorRows = Math.min(MAX_SECTOR_ROWS, sectorNumbersOrdered.size());
        for (int row = 0; row < sectorRows; row++) {
            int number = sectorNumbersOrdered.get(sectorScrollOffset + row);
            Button remove = new FlatButton(Component.literal("x"),
                    b -> command("conquest sector " + number + " remove"), panelLeft + panelWidth - PAD - 16, 0, 16, 12);
            placeAt(remove, cursor + row * 12);
            addRenderableWidget(remove);
        }
        cursor += Math.max(sectorRows, sectorNumbersOrdered.isEmpty() ? 1 : 0) * 12 + 4;

        int nextNumber = sectorNumbersOrdered.isEmpty() ? 1 : Collections.max(sectorNumbersOrdered) + 1;

        // Number / name / radius fields share one row. This tab has its own radius box (rather
        // than reusing the SETUP tab's) since a player may open SECTORS without ever visiting
        // SETUP this session, leaving that box uncreated.
        int numberW = 34;
        int radiusW = 40;
        int gap = 4;
        int nameW = panelWidth - 2 * PAD - numberW - gap - radiusW - gap;

        String previousSectorNumber = sectorNumberBox != null ? sectorNumberBox.getValue() : null;
        sectorNumberBox = new EditBox(this.font, panelLeft + PAD, 0, numberW, 16, Component.translatable("conquest.gui.sector_number"));
        sectorNumberBox.setValue(previousSectorNumber != null ? previousSectorNumber : String.valueOf(nextNumber));
        sectorNumberBox.setMaxLength(4);
        placeAt(sectorNumberBox, cursor);
        addRenderableWidget(sectorNumberBox);

        String previousPointName = pointNameBox != null ? pointNameBox.getValue() : null;
        pointNameBox = new EditBox(this.font, panelLeft + PAD + numberW + gap, 0, nameW, 16, Component.translatable("conquest.gui.sector_point_name"));
        pointNameBox.setValue(previousPointName != null ? previousPointName : "Point" + nextNumber);
        pointNameBox.setMaxLength(16);
        placeAt(pointNameBox, cursor);
        addRenderableWidget(pointNameBox);

        String previousSectorRadius = sectorRadiusBox != null ? sectorRadiusBox.getValue() : null;
        sectorRadiusBox = new EditBox(this.font, panelLeft + panelWidth - PAD - radiusW, 0, radiusW, 16, Component.translatable("conquest.gui.radius"));
        sectorRadiusBox.setValue(previousSectorRadius != null ? previousSectorRadius : String.valueOf(DEFAULT_RADIUS));
        sectorRadiusBox.setMaxLength(3);
        placeAt(sectorRadiusBox, cursor);
        addRenderableWidget(sectorRadiusBox);
        cursor += 20;

        Button addSectorPoint = new FlatButton(Component.translatable("conquest.gui.sector_add_point"),
                b -> command("conquest sector " + sectorNumberBox.getValue() + " point "
                        + pointNameBox.getValue() + " " + sectorRadiusBox.getValue()), panelLeft + PAD, 0, panelWidth - 2 * PAD, 18);
        placeAt(addSectorPoint, cursor);
        addRenderableWidget(addSectorPoint);
        cursor += 22;

        int sectorHalf = (panelWidth - 2 * PAD - 4) / 2;
        Button attackerSpawn = new FlatButton(Component.translatable("conquest.gui.sector_spawn_attacker"),
                b -> command("conquest sector " + sectorNumberBox.getValue() + " spawn attacker"), panelLeft + PAD, 0, sectorHalf, 18);
        placeAt(attackerSpawn, cursor);
        addRenderableWidget(attackerSpawn);
        Button defenderSpawn = new FlatButton(Component.translatable("conquest.gui.sector_spawn_defender"),
                b -> command("conquest sector " + sectorNumberBox.getValue() + " spawn defender"), panelLeft + PAD + sectorHalf + 4, 0, sectorHalf, 18);
        placeAt(defenderSpawn, cursor);
        addRenderableWidget(defenderSpawn);
        cursor += 22;

        String previousTimeLimit = timeLimitBox != null ? timeLimitBox.getValue() : null;
        timeLimitBox = new EditBox(this.font, panelLeft + PAD, 0, 50, 16, Component.translatable("conquest.gui.sector_timelimit"));
        timeLimitBox.setValue(previousTimeLimit != null ? previousTimeLimit : "0");
        timeLimitBox.setMaxLength(6);
        placeAt(timeLimitBox, cursor);
        addRenderableWidget(timeLimitBox);
        Button setTimeLimit = new FlatButton(Component.translatable("conquest.gui.sector_timelimit_button"),
                b -> command("conquest sector " + sectorNumberBox.getValue() + " timelimit " + timeLimitBox.getValue()), panelLeft + PAD + 54, 0, panelWidth - 2 * PAD - 54, 18);
        placeAt(setTimeLimit, cursor);
        addRenderableWidget(setTimeLimit);
        cursor += 20;

        Team attacker = ConquestClientData.getAttackerTeam();
        Team other = attacker == Team.A ? Team.B : Team.A;
        add(new FlatButton(Component.translatable("conquest.gui.attacker_toggle", attacker.display()),
                b -> command("conquest breakthrough attacker " + other.key()), panelLeft + PAD, 0, sectorHalf, 18), cursor);
        add(new FlatButton(Component.translatable("conquest.gui.role_switch"),
                b -> switchRole(sectorNumberBox.getValue()), panelLeft + PAD + sectorHalf + 4, 0, sectorHalf, 18), cursor);
        cursor += 24;

        return cursor;
    }

    /** Cycles the sector's role normal -> attacker_base -> defender_base; the server rejects unknown numbers. */
    private void switchRole(String number) {
        Sector.Role role = Sector.Role.NORMAL;
        for (AdminInfoPacket.SectorInfo sector : ConquestClientData.getAdminInfo().sectors()) {
            if (String.valueOf(sector.number()).equals(number)) {
                role = sector.role();
            }
        }
        Sector.Role next = Sector.Role.values()[(role.ordinal() + 1) % Sector.Role.values().length];
        command("conquest sector " + number + " role " + next.key());
    }

    /** Wand selection, then the buttons that turn it into an area or zone. */
    private int buildAreasTab(int cursor) {
        AdminInfoPacket info = ConquestClientData.getAdminInfo();
        BlockPos c1 = info.corner1();
        BlockPos c2 = info.corner2();
        boolean selected = c1 != null && c2 != null;
        Component selection = selected
                ? Component.translatable("conquest.gui.selection_size", Math.abs(c1.getX() - c2.getX()) + 1,
                        Math.abs(c1.getY() - c2.getY()) + 1, Math.abs(c1.getZ() - c2.getZ()) + 1)
                : c1 == null && c2 == null ? Component.translatable("conquest.gui.selection_none")
                : Component.translatable("conquest.gui.selection_missing", c1 == null ? 1 : 2);
        text(PAD, cursor, selection, selected ? COLOR_TEXT : COLOR_TEXT_DIM);
        cursor += 12;

        int inner = panelWidth - 2 * PAD;
        int half = (inner - 4) / 2;
        int third = (inner - 8) / 3;
        addArea(info, "zone_a", "conquest zone a set", selected, PAD, cursor, half);
        addArea(info, "zone_b", "conquest zone b set", selected, PAD + half + 4, cursor, half);
        cursor += 18;
        addArea(info, "boundary", "conquest boundary set", selected, PAD, cursor, third);
        addArea(info, "terrain", "conquest terrain set", selected, PAD + third + 4, cursor, third);
        addArea(info, "range", "conquest range set", selected, PAD + 2 * (third + 4), cursor, third);
        cursor += 18;
        addArea(info, "vehiclearea", "conquest vehiclearea set", selected, PAD, cursor, inner);
        cursor += 20;

        String suggestion = info.freeZoneName();
        String name = zoneNameBox == null || zoneNameBox.getValue().equals(zoneSuggestion) ? suggestion : zoneNameBox.getValue();
        zoneSuggestion = suggestion;
        zoneNameBox = nameBox("conquest.gui.zone_name", name, 16, third);
        add(zoneNameBox, cursor);
        addZone("conquest.gui.protectzone", "conquest protectzone add ", selected, PAD + third + 4, cursor, third);
        addZone("conquest.gui.spawnzone", "conquest spawnzone add ", selected, PAD + 2 * (third + 4), cursor, third);
        cursor += 20;

        List<AdminInfoPacket.SectorInfo> sectors = info.sectors();
        if (sectors.isEmpty()) {
            text(PAD, cursor, Component.translatable("conquest.gui.no_sector_area"), COLOR_TEXT_FAINT);
            return cursor + 10;
        }
        text(PAD, cursor, Component.translatable("conquest.gui.sector_areas"), COLOR_TEXT_DIM);
        int rows = (sectors.size() + 1) / 2;
        int first = scrollList(rows, MAX_AREA_ROWS) * 2;
        hint(cursor, first, MAX_AREA_ROWS * 2, sectors.size());
        cursor += 11;
        for (int i = 0; i < Math.min(MAX_AREA_ROWS * 2, sectors.size() - first); i++) {
            AdminInfoPacket.SectorInfo sector = sectors.get(first + i);
            MutableComponent label = Component.translatable("conquest.gui.sector_area", sector.number());
            String command = "conquest sector " + sector.number() + " area";
            Button button = areaButton(label, command, sector.hasArea(), PAD + i % 2 * (half + 4), half);
            button.active = selected;
            add(button, cursor + i / 2 * 16);
        }
        return cursor + Math.min(MAX_AREA_ROWS, rows) * 16;
    }

    private void addArea(AdminInfoPacket info, String area, String command, boolean active, int x, int y, int w) {
        Button button = areaButton(Component.translatable("conquest.gui.area_" + area), command,
                info.areasSet().contains(area), x, w);
        button.active = active;
        add(button, y);
    }

    /** An area that already exists is marked and needs a second press, since this overwrites it. */
    private Button areaButton(MutableComponent label, String command, boolean set, int x, int w) {
        if (set) {
            return confirmButton(label.append(" \u2714"), command, panelLeft + x, w, 16);
        }
        return new FlatButton(label, b -> command(command), panelLeft + x, 0, w, 16);
    }

    private void addZone(String labelKey, String prefix, boolean active, int x, int y, int w) {
        Button button = new FlatButton(Component.translatable(labelKey), b -> {
            if (!zoneNameBox.getValue().isEmpty()) {
                command(prefix + zoneNameBox.getValue());
            }
        }, panelLeft + x, 0, w, 16);
        button.active = active;
        add(button, y);
    }

    /** Start checks, round button, map presets. */
    private int buildReadyTab(int cursor) {
        AdminInfoPacket info = ConquestClientData.getAdminInfo();
        int inner = panelWidth - 2 * PAD;
        if (ConquestClientData.getState() != RoundState.WAITING) {
            text(PAD, cursor, Component.translatable("conquest.gui.checks_waiting"), COLOR_TEXT_FAINT);
            cursor += 10;
        } else if (info.checks().isEmpty()) {
            text(PAD, cursor, Component.translatable("conquest.gui.checks_ok"), 0xFF55FF55);
            cursor += 10;
        } else {
            // Required ones first, so they are never the ones cut off.
            List<AdminInfoPacket.Check> checks = new ArrayList<>(info.checks());
            checks.sort((a, b) -> Boolean.compare(b.required(), a.required()));
            int used = 0;
            int shown = 0;
            for (AdminInfoPacket.Check check : checks) {
                List<FormattedCharSequence> lines = this.font.split(
                        Component.literal(check.required() ? "\u2716 " : "\u25B2 ").append(check.text()), inner);
                if (used + lines.size() > MAX_CHECK_LINES) {
                    break;
                }
                for (FormattedCharSequence line : lines) {
                    texts.add(new Text(PAD, cursor, line, check.required() ? 0xFFFF5555 : 0xFFFFFF55));
                    cursor += 10;
                }
                used += lines.size();
                shown++;
            }
            if (shown < checks.size()) {
                text(PAD, cursor, Component.translatable("conquest.gui.checks_more", checks.size() - shown), COLOR_TEXT_FAINT);
                cursor += 10;
            }
        }
        cursor += 4;

        addRoundButton(cursor);
        cursor += 24;

        List<String> presets = info.presets();
        text(PAD, cursor, Component.translatable("conquest.gui.presets"), COLOR_TEXT_DIM);
        int first = scrollList(presets.size(), MAX_PRESET_ROWS);
        hint(cursor, first, MAX_PRESET_ROWS, presets.size());
        cursor += 10;
        for (int i = first; i < Math.min(presets.size(), first + MAX_PRESET_ROWS); i++) {
            String preset = presets.get(i);
            text(PAD, cursor + 3, Component.literal(preset), COLOR_TEXT);
            add(confirmButton(Component.translatable("conquest.gui.preset_load"), "conquest preset load " + preset,
                    panelLeft + panelWidth - PAD - 90, 70, 14), cursor);
            String remove = "conquest preset remove " + preset;
            // "?" rather than the "press again" text, which doesn't fit this small button.
            add(new FlatButton(Component.literal(remove.equals(armedCommand) ? "?" : "x"),
                    b -> confirm(remove), panelLeft + panelWidth - PAD - 16, 0, 16, 14), cursor);
            cursor += 15;
        }

        presetNameBox = nameBox("conquest.gui.preset_name", presetNameBox == null ? "" : presetNameBox.getValue(), 32, inner - 74);
        add(presetNameBox, cursor);
        boolean armed = ("conquest preset save " + presetNameBox.getValue()).equals(armedCommand);
        add(new FlatButton(Component.translatable(armed ? "conquest.gui.confirm" : "conquest.gui.preset_save"), b -> {
            String name = presetNameBox.getValue();
            if (name.isEmpty()) {
                return;
            }
            // Only overwriting an existing preset needs the second press.
            if (ConquestClientData.getAdminInfo().presets().contains(name)) {
                confirm("conquest preset save " + name);
            } else {
                command("conquest preset save " + name);
            }
        }, panelLeft + panelWidth - PAD - 70, 0, 70, 16), cursor);
        return cursor + 16;
    }

    /** Every online player with their team, and buttons to move them. */
    private int buildPlayersTab(int cursor) {
        List<AdminInfoPacket.PlayerInfo> players = ConquestClientData.getAdminInfo().players();
        text(PAD, cursor, Component.translatable("conquest.gui.player_counts",
                players.stream().filter(p -> p.team() == Team.A).count(),
                players.stream().filter(p -> p.team() == Team.B).count(),
                players.stream().filter(p -> p.team() == Team.NEUTRAL).count()), COLOR_TEXT_DIM);
        int first = scrollList(players.size(), MAX_PLAYER_ROWS);
        hint(cursor, first, MAX_PLAYER_ROWS, players.size());
        cursor += 12;

        int buttonsX = panelWidth - PAD - 114;
        for (int i = first; i < Math.min(players.size(), first + MAX_PLAYER_ROWS); i++) {
            AdminInfoPacket.PlayerInfo player = players.get(i);
            Component name = Component.literal(player.name()).withStyle(player.team().color());
            text(PAD, cursor + 2, name, COLOR_TEXT);
            Component team = player.team() == Team.NEUTRAL
                    ? Component.translatable("conquest.gui.unassigned") : player.team().display();
            int teamX = PAD + this.font.width(name) + 6;
            if (teamX + this.font.width(team) + 4 <= buttonsX) {
                text(teamX, cursor + 2, team, COLOR_TEXT_FAINT);
            }
            addJoin(player, Team.A, Component.literal("A"), buttonsX, cursor, 18);
            addJoin(player, Team.B, Component.literal("B"), buttonsX + 20, cursor, 18);
            addJoin(player, Team.SPECTATOR, Component.translatable("conquest.gui.team_spectator"), buttonsX + 40, cursor, 36);
            addJoin(player, Team.WAITING, Component.translatable("conquest.gui.team_waiting"), buttonsX + 78, cursor, 36);
            cursor += 13;
        }
        cursor += 4;

        add(confirmButton(Component.translatable("conquest.gui.shuffle"), "conquest team shuffle",
                panelLeft + PAD, panelWidth - 2 * PAD, 18), cursor);
        return cursor + 18;
    }

    private void addJoin(AdminInfoPacket.PlayerInfo player, Team team, Component label, int x, int y, int w) {
        Button button = new FlatButton(label, b -> command("conquest team join " + team.key() + " " + player.name()),
                panelLeft + x, 0, w, 12);
        button.active = player.team() != team;
        add(button, y);
    }

    /** Text box limited to what a brigadier word argument accepts. */
    private EditBox nameBox(String labelKey, String value, int maxLength, int w) {
        EditBox box = new EditBox(this.font, panelLeft + PAD, 0, w, 16, Component.translatable(labelKey));
        box.setMaxLength(maxLength);
        box.setFilter(text -> text.matches("[0-9A-Za-z_.+-]*"));
        box.setValue(value);
        return box;
    }

    private Button confirmButton(Component label, String command, int x, int w, int h) {
        Component shown = command.equals(armedCommand) ? Component.translatable("conquest.gui.confirm") : label;
        return new FlatButton(shown, b -> confirm(command), x, 0, w, h);
    }

    /** First press arms, second press sends. */
    private void confirm(String command) {
        if (command.equals(armedCommand)) {
            command(command);
        } else {
            armedCommand = command;
            rebuild();
        }
    }

    /** Clamps the shared list offset to this list and returns it. */
    private int scrollList(int total, int visibleRows) {
        listMax = Math.max(0, total - visibleRows);
        listScroll = clamp(listScroll, 0, listMax);
        return listScroll;
    }

    private void hint(int y, int offset, int visibleRows, int total) {
        hintY = y;
        hintOffset = offset;
        hintRows = visibleRows;
        hintTotal = total;
    }

    private void text(int x, int y, Component text, int color) {
        texts.add(new Text(x, y, text.getVisualOrderText(), color));
    }

    private void add(AbstractWidget widget, int relY) {
        placeAt(widget, relY);
        addRenderableWidget(widget);
    }

    private void placeAt(AbstractWidget widget, int relY) {
        widget.setY(panelTop + relY);
    }

    private void command(String command) {
        if (minecraft != null && minecraft.player != null) {
            minecraft.player.connection.sendCommand(command);
        }
        if (armedCommand != null) {
            armedCommand = null;
            rebuild();
        }
    }

    /**
     * Scrolls whichever of the active tab's overflowing lists the cursor is over: points/squad
     * on STATUS, sectors on SECTORS; AREAS/READY/PLAYERS have one list each, scrolled from
     * anywhere over the panel. Points/sectors/joinable-squads reposition per-row buttons, so
     * those call {@link #rebuild()}; your own squad's member list is plain text with no widgets,
     * so its offset alone is enough. Gated by activeTab (not just Y-bounds) since a previous tab's
     * cached row positions could otherwise be accidentally hit-tested against the current tab's
     * content.
     */
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int step = scrollY > 0 ? -1 : scrollY < 0 ? 1 : 0;
        int localX = (int) mouseX - panelLeft;
        if (step == 0 || localX < 0 || localX > panelWidth) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        int localY = (int) mouseY - panelTop;

        if (activeTab == Tab.STATUS) {
            int pointsTotal = ConquestClientData.getPoints().size();
            int pointsBottom = pointsY + Math.max(1, pointRows) * 11 + 6;
            if (pointsTotal > MAX_POINT_ROWS && localY >= pointsY && localY < pointsBottom) {
                pointScrollOffset = clamp(pointScrollOffset + step, 0, pointsTotal - MAX_POINT_ROWS);
                rebuild();
                return true;
            }

            if (SquadClientData.isInSquad()) {
                int squadTotal = SquadClientData.getMembers().size();
                int squadRows = Math.min(MAX_SQUAD_ROWS, squadTotal);
                int squadBottom = squadY + 16 + squadRows * 12;
                if (squadTotal > MAX_SQUAD_ROWS && localY >= squadY && localY < squadBottom) {
                    squadScrollOffset = clamp(squadScrollOffset + step, 0, squadTotal - MAX_SQUAD_ROWS);
                    return true;
                }
            } else {
                // Unlike the plain-text member list above, each row here has its own "request to
                // join" button, so scrolling has to reposition them via rebuild() (same as
                // points/call-ins).
                int squadTotal = ConquestClientData.getJoinableSquads().size();
                int squadRows = Math.min(MAX_SQUAD_ROWS, squadTotal);
                int squadBottom = squadY + 16 + squadRows * 12;
                if (squadTotal > MAX_SQUAD_ROWS && localY >= squadY && localY < squadBottom) {
                    squadScrollOffset = clamp(squadScrollOffset + step, 0, squadTotal - MAX_SQUAD_ROWS);
                    rebuild();
                    return true;
                }
            }

            int callInTotal = ConquestClientData.getCallIns().size();
            int callInBottom = callInY + 14 + Math.max(callInRows, 1) * 13;
            if (callInTotal > MAX_CALLIN_ROWS && localY >= callInY && localY < callInBottom) {
                callInScrollOffset = clamp(callInScrollOffset + step, 0, callInTotal - MAX_CALLIN_ROWS);
                rebuild();
                return true;
            }
        } else if (activeTab == Tab.SECTORS) {
            int sectorBottom = sectorY + 12 + Math.max(sectorRows, 1) * 12;
            if (sectorNumbersOrdered.size() > MAX_SECTOR_ROWS && localY >= sectorY && localY < sectorBottom) {
                sectorScrollOffset = clamp(sectorScrollOffset + step, 0, sectorNumbersOrdered.size() - MAX_SECTOR_ROWS);
                rebuild();
                return true;
            }
        } else if (activeTab != Tab.SETUP && listMax > 0 && localY >= 0 && localY < panelHeight) {
            listScroll = clamp(listScroll + step, 0, listMax);
            rebuild();
            return true;
        }

        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    // --- rendering (reads live data each frame; only widget positions are cached) ---

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int l = panelLeft;
        int t = panelTop;
        int r = l + panelWidth;
        int b = t + panelHeight;
        FlatButton.drawPanel(graphics, l, t, panelWidth, panelHeight);
        graphics.fill(l, t + HEADER_H, r, t + HEADER_H + 1, FlatButton.COLOR_CARD_LINE);
        graphics.drawString(this.font, this.title, l + PAD, t + 8, COLOR_TEXT_DIM);

        if (activeTab == Tab.STATUS) {
            renderStatusTab(graphics, l, t, r);
        } else if (activeTab == Tab.SETUP) {
            graphics.drawString(this.font, Component.literal(DEFAULT_POINT).withStyle(ChatFormatting.GRAY),
                    l + PAD, t + adminY, COLOR_TEXT_DIM);
        } else if (activeTab == Tab.SECTORS) {
            renderSectorsTab(graphics, l, t, r);
        } else {
            for (Text text : texts) {
                graphics.drawString(this.font, text.text(), l + text.x(), t + text.y(), text.color());
            }
            drawScrollHint(graphics, r, t + hintY, hintOffset, hintRows, hintTotal);
        }

        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void renderStatusTab(GuiGraphics graphics, int l, int t, int r) {
        if (ConquestClientData.getMode() == GameMode.BREAKTHROUGH) {
            MutableComponent breakthrough = Component.translatable("conquest.hud.sector",
                            ConquestClientData.getSectorIndex(), ConquestClientData.getSectorCount())
                    .append("   ")
                    .append(Component.translatable("conquest.hud.attacker_tickets", ConquestClientData.getAttackerTickets()));
            graphics.drawString(this.font, breakthrough, l + PAD, t + ticketsY, COLOR_TEXT);
        } else {
            MutableComponent tickets = Component.literal("A: " + ConquestClientData.getTicketsA())
                    .withStyle(ChatFormatting.BLUE)
                    .append(Component.literal("   B: " + ConquestClientData.getTicketsB()).withStyle(ChatFormatting.RED));
            graphics.drawString(this.font, tickets, l + PAD, t + ticketsY, COLOR_TEXT);
        }

        List<ConquestSyncPacket.PointStatus> points = ConquestClientData.getPoints();
        if (points.isEmpty()) {
            if (ConquestClientData.getMode() == GameMode.CONQUEST) {
                graphics.drawString(this.font, Component.translatable("conquest.msg.no_point"), l + PAD, t + pointsY, COLOR_TEXT_FAINT);
            }
        } else {
            // Recompute rows/offset against the live list rather than trusting the cached
            // pointRows/pointScrollOffset from the last rebuild(): a server update (e.g. a
            // sector deletion removing several points at once) can shrink the list between
            // rebuild() calls, and indexing with a stale offset/row-count would throw.
            int visibleRows = Math.min(MAX_POINT_ROWS, points.size());
            int offset = clamp(pointScrollOffset, 0, Math.max(0, points.size() - visibleRows));
            for (int i = 0; i < visibleRows; i++) {
                ConquestSyncPacket.PointStatus p = points.get(offset + i);
                Team flagTeam = Team.resolveActive(p.owner(), p.capturingTeam(), p.flagLevel());
                MutableComponent line = Component.literal(p.name() + "  ").withStyle(ChatFormatting.GRAY)
                        .append(flagTeam.display())
                        .append(Component.literal(" " + (int) p.flagLevel() + "%")
                                .withStyle(p.contested() ? ChatFormatting.YELLOW : ChatFormatting.GRAY));
                if (p.contested()) {
                    line.append(Component.translatable("conquest.hud.contested").withStyle(ChatFormatting.YELLOW));
                }
                graphics.drawString(this.font, line, l + PAD, t + pointsY + i * 11, COLOR_TEXT);
            }
            drawScrollHint(graphics, r, t + pointsY - 9, offset, visibleRows, points.size());
        }

        graphics.fill(l + PAD, t + teamY - 4, r - PAD, t + teamY - 3, COLOR_SEPARATOR);
        Team yourTeam = ConquestClientData.getYourTeam();
        graphics.drawString(this.font, Component.translatable("conquest.status.your_team",
                        yourTeam == Team.NEUTRAL
                                ? Component.translatable("conquest.status.unassigned")
                                : yourTeam.display()),
                l + PAD, t + teamY, COLOR_TEXT);

        if (SquadClientData.isInSquad()) {
            graphics.drawString(this.font, Component.translatable("conquest.gui.squad_section"), l + PAD, t + squadY, COLOR_TEXT_DIM);
            List<Map.Entry<UUID, String>> members = new ArrayList<>(SquadClientData.getMembers().entrySet());
            // Same live-recompute as the points list above: don't trust the cached
            // squadScrollOffset against a member list that may have shrunk since rebuild().
            int squadRows = Math.min(MAX_SQUAD_ROWS, members.size());
            int offset = clamp(squadScrollOffset, 0, Math.max(0, members.size() - squadRows));
            for (int row = 0; row < squadRows; row++) {
                Map.Entry<UUID, String> entry = members.get(offset + row);
                MutableComponent name = Component.literal(entry.getValue());
                if (entry.getKey().equals(SquadClientData.getLeader())) {
                    name.append(Component.literal(" ★").withStyle(ChatFormatting.GOLD));
                }
                graphics.drawString(this.font, name, l + PAD + 4, t + squadY + 14 + row * 12, COLOR_TEXT_FAINT);
            }
            drawScrollHint(graphics, r, t + squadY, offset, squadRows, members.size());
        } else {
            List<ConquestSyncPacket.SquadStatus> joinableSquads = ConquestClientData.getJoinableSquads();
            if (!joinableSquads.isEmpty()) {
                graphics.drawString(this.font, Component.translatable("conquest.gui.squad_joinable_section"),
                        l + PAD, t + squadY, COLOR_TEXT_DIM);
                // Same live-recompute as the other lists: don't trust the cached squadScrollOffset
                // against a list that may have shrunk since rebuild() (a squad disbanding).
                int squadRows = Math.min(MAX_SQUAD_ROWS, joinableSquads.size());
                int offset = clamp(squadScrollOffset, 0, Math.max(0, joinableSquads.size() - squadRows));
                for (int row = 0; row < squadRows; row++) {
                    ConquestSyncPacket.SquadStatus squad = joinableSquads.get(offset + row);
                    MutableComponent line = Component.empty();
                    List<String> memberNames = squad.memberNames();
                    for (int i = 0; i < memberNames.size(); i++) {
                        if (i > 0) {
                            line.append(Component.literal(", ").withStyle(ChatFormatting.GRAY));
                        }
                        String name = memberNames.get(i);
                        MutableComponent nameComponent = Component.literal(name);
                        if (name.equals(squad.leaderName())) {
                            nameComponent.append(Component.literal(" ★").withStyle(ChatFormatting.GOLD));
                        }
                        line.append(nameComponent);
                    }
                    graphics.drawString(this.font, line, l + PAD + 4, t + squadY + 14 + row * 12, COLOR_TEXT_FAINT);
                }
                drawScrollHint(graphics, r, t + squadY, offset, squadRows, joinableSquads.size());
            }
        }

        List<ConquestSyncPacket.CallInStatus> callIns = ConquestClientData.getCallIns();
        if (!callIns.isEmpty()) {
            int availableScore = ConquestClientData.getAvailableScore();
            graphics.drawString(this.font, Component.translatable("conquest.status.available_score", availableScore),
                    l + PAD, t + callInY, COLOR_TEXT_DIM);
            // Same live-recompute as the other lists: don't trust the cached callInRows/offset
            // against a list that may have shrunk since rebuild() (an OP removing a call-in).
            int rows = Math.min(callInRows, callIns.size());
            int offset = clamp(callInScrollOffset, 0, Math.max(0, callIns.size() - rows));
            for (int row = 0; row < rows; row++) {
                ConquestSyncPacket.CallInStatus callIn = callIns.get(offset + row);
                MutableComponent line = Component.literal(callIn.name() + "  ").withStyle(ChatFormatting.WHITE)
                        .append(Component.literal(callIn.scoreCost() + " ").withStyle(ChatFormatting.GRAY))
                        .append((callIn.uavSeconds() > 0
                                ? Component.translatable("conquest.callin.uav_label", callIn.uavSeconds())
                                : Component.literal(callIn.count() + "x " + callIn.itemId().getPath()))
                                .withStyle(ChatFormatting.GRAY));
                graphics.drawString(this.font, line, l + PAD, t + callInY + 14 + row * 13, COLOR_TEXT);
            }
            drawScrollHint(graphics, r, t + callInY, offset, rows, callIns.size());
        }
    }

    private void renderSectorsTab(GuiGraphics graphics, int l, int t, int r) {
        graphics.drawString(this.font, Component.translatable("conquest.msg.sector_list_header"),
                l + PAD, t + sectorY, COLOR_TEXT_DIM);
        if (sectorNumbersOrdered.isEmpty()) {
            graphics.drawString(this.font, Component.translatable("conquest.msg.no_sector"),
                    l + PAD, t + sectorY + 12, COLOR_TEXT_FAINT);
        } else {
            // sectorRows/sectorNumbersOrdered/sectorScrollOffset are all set together in
            // buildSectorSection(), but re-clamp defensively rather than trust that invariant.
            int rows = Math.min(sectorRows, sectorNumbersOrdered.size());
            int offset = clamp(sectorScrollOffset, 0, Math.max(0, sectorNumbersOrdered.size() - rows));
            for (int row = 0; row < rows; row++) {
                int number = sectorNumbersOrdered.get(offset + row);
                List<String> names = sectorPoints.getOrDefault(number, List.of());
                Sector.Role role = sectorRoles.getOrDefault(number, Sector.Role.NORMAL);
                MutableComponent line = Component.literal(String.valueOf(number)).withStyle(ChatFormatting.GRAY);
                if (role != Sector.Role.NORMAL) {
                    line.append(" [").append(Component.translatable("conquest.sector.role." + role.key())).append("]");
                }
                line.append(": ")
                        .append(Component.literal(String.join(", ", names)).withStyle(ChatFormatting.WHITE));
                graphics.drawString(this.font, line, l + PAD, t + sectorY + 12 + row * 12, COLOR_TEXT);
            }
            drawScrollHint(graphics, r, t + sectorY - 9, offset, rows, sectorNumbersOrdered.size());
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
