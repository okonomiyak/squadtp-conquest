package uk.iwaservice.squadtpconquest.client;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import uk.iwaservice.squadtpconquest.conquest.GameMode;
import uk.iwaservice.squadtpconquest.conquest.RoundState;
import uk.iwaservice.squadtpconquest.conquest.Team;
import uk.iwaservice.squadtpconquest.network.AdminInfoPacket;
import uk.iwaservice.squadtpconquest.network.ConquestScoreboardPacket;
import uk.iwaservice.squadtpconquest.network.ConquestSyncPacket;
import uk.iwaservice.squadtpconquest.network.ConquestZonesPacket;
import uk.iwaservice.squadtpconquest.network.CareerPacket;
import uk.iwaservice.squadtpconquest.network.NoticePacket;
import uk.iwaservice.squadtpconquest.network.RoundResultPacket;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Client-side mirror of the conquest round, fed exclusively by S2C packets. */
public final class ConquestClientData {

    /** A spotted enemy's last known position (see {@link uk.iwaservice.squadtpconquest.network.SpotPacket}). */
    public record SpotEntry(String name, ResourceLocation dimension, BlockPos pos, long expiryGameTime) {}

    /** A teammate's pinned location (see {@link uk.iwaservice.squadtpconquest.network.PinPacket}). */
    public record PinEntry(String placerName, ResourceLocation dimension, BlockPos pos, long expiryGameTime) {}

    /** One kill feed line (see {@link uk.iwaservice.squadtpconquest.network.KillFeedPacket}). */
    public record KillFeedEntry(String attackerName, String victimName, int distanceMeters, long expiryGameTime,
                                int attackerLevel, int victimLevel) {}

    private static final Map<UUID, SpotEntry> spots = new HashMap<>();
    /** Keyed by placer UUID — each player has at most one active pin. */
    private static final Map<UUID, PinEntry> pins = new HashMap<>();
    /** Oldest first; capped in {@link #addKillFeedEntry} so a burst of kills can't grow this unbounded. */
    private static final java.util.List<KillFeedEntry> killFeed = new java.util.ArrayList<>();
    private static final int MAX_KILL_FEED_ENTRIES = 5;
    /** Kills of yours at most this far apart count as one streak (shown as "xN"). */
    private static final long KILL_STREAK_MILLIS = 5000L;
    private static long lastOwnKillMillis;
    private static int ownKillStreak;
    /** One score line over the hunger bar; {@code streak} is only above 1 for quick successive kills. */
    public record ScorePopup(NoticePacket notice, int streak, long shownAt) {}

    private static final long POPUP_MILLIS = 5000L;
    private static final int MAX_POPUPS = 4;
    /** Oldest first. */
    private static final List<ScorePopup> popups = new java.util.ArrayList<>();
    /** Latest {@code KILLED_BY} and danger notice, each shown for a fixed time after arrival. */
    @Nullable
    private static NoticePacket killedBy;
    private static long killedByMillis;
    @Nullable
    private static NoticePacket danger;
    private static long dangerMillis;
    public static final long BANNER_MILLIS = 3000L;
    /** Latest front announcement; a newer one replaces it. */
    @Nullable
    private static NoticePacket banner;
    private static long bannerMillis;

    private static List<ConquestSyncPacket.PointStatus> points = List.of();
    private static int ticketsA;
    private static int ticketsB;
    private static boolean active;
    private static RoundState state = RoundState.WAITING;
    private static GameMode mode = GameMode.CONQUEST;
    private static Team yourTeam = Team.NEUTRAL;
    private static boolean canAdmin;
    private static int roundElapsedSeconds;
    /** Client game time when {@link #roundElapsedSeconds} was received; the timer is extrapolated from it while the round runs. */
    private static long roundElapsedReceivedAt;
    private static ConquestZonesPacket zones = new ConquestZonesPacket(List.of(), List.of());
    private static List<ConquestScoreboardPacket.Entry> scoreboard = List.of();
    private static Team attackerTeam = Team.A;
    private static int sectorIndex;
    private static int sectorCount;
    private static int attackerTickets;
    private static int attackerTicketsMax;
    private static int tdmStartingTickets;
    private static List<ConquestSyncPacket.CallInStatus> callIns = List.of();
    private static int availableScore;
    private static List<ConquestSyncPacket.SquadStatus> joinableSquads = List.of();
    private static List<ConquestSyncPacket.SdmSquadStatus> sdmSquads = List.of();
    private static int yourSdmSquad;
    private static int sdmKillLimit;
    private static String kothHill = "";
    private static String kothNextHill = "";
    private static int kothSecondsToRotate;
    private static int kothTargetScore;
    private static Team kothHolder = Team.NEUTRAL;
    private static int sectorSecondsRemaining;
    private static boolean retreating;
    /** The last round's result for the result screen; cleared once the round is no longer ENDED. */
    @Nullable
    private static RoundResultPacket lastResult;
    /** Set when a result arrives; cleared once the result screen has been opened (or the result is). */
    private static boolean resultPending;
    /** When the pending result screen may open: a short delay so the round-end title is seen first. */
    private static long resultOpenAtMillis;
    /** Incremented on every update; lets the GUI detect changes cheaply. */
    private static int revision;
    private static AdminInfoPacket adminInfo = AdminInfoPacket.EMPTY;

    public static synchronized void apply(List<ConquestSyncPacket.PointStatus> newPoints,
                                          int newTicketsA, int newTicketsB, boolean newActive, RoundState newState,
                                          GameMode newMode, Team newYourTeam, boolean newCanAdmin,
                                          Team newAttackerTeam, int newSectorIndex, int newSectorCount,
                                          int newAttackerTickets, int newAttackerTicketsMax, int newTdmStartingTickets,
                                          List<ConquestSyncPacket.CallInStatus> newCallIns, int newAvailableScore,
                                          List<ConquestSyncPacket.SquadStatus> newJoinableSquads,
                                          List<ConquestSyncPacket.SdmSquadStatus> newSdmSquads, int newYourSdmSquad,
                                          int newSdmKillLimit,
                                          String newKothHill, String newKothNextHill, int newKothSecondsToRotate,
                                          int newKothTargetScore, Team newKothHolder,
                                          int newSectorSecondsRemaining, boolean newRetreating) {
        points = List.copyOf(newPoints);
        ticketsA = newTicketsA;
        ticketsB = newTicketsB;
        active = newActive;
        state = newState;
        if (newState != RoundState.ENDED) {
            lastResult = null;
            resultPending = false;
        }
        mode = newMode;
        yourTeam = newYourTeam;
        canAdmin = newCanAdmin;
        attackerTeam = newAttackerTeam;
        sectorIndex = newSectorIndex;
        sectorCount = newSectorCount;
        attackerTickets = newAttackerTickets;
        attackerTicketsMax = newAttackerTicketsMax;
        tdmStartingTickets = newTdmStartingTickets;
        callIns = List.copyOf(newCallIns);
        availableScore = newAvailableScore;
        joinableSquads = List.copyOf(newJoinableSquads);
        sdmSquads = List.copyOf(newSdmSquads);
        yourSdmSquad = newYourSdmSquad;
        sdmKillLimit = newSdmKillLimit;
        kothHill = newKothHill;
        kothNextHill = newKothNextHill;
        kothSecondsToRotate = newKothSecondsToRotate;
        kothTargetScore = newKothTargetScore;
        kothHolder = newKothHolder;
        sectorSecondsRemaining = newSectorSecondsRemaining;
        retreating = newRetreating;
        revision++;
    }

    public static synchronized void applyScoreboard(int newRoundElapsedSeconds, List<ConquestScoreboardPacket.Entry> newEntries) {
        roundElapsedSeconds = newRoundElapsedSeconds;
        roundElapsedReceivedAt = gameTime();
        scoreboard = List.copyOf(newEntries);
        revision++;
    }

    public static synchronized void setLastResult(RoundResultPacket result) {
        lastResult = result;
        resultPending = true;
        resultOpenAtMillis = net.minecraft.Util.getMillis() + 2000L;
    }

    /** True once a result is waiting and its 2 s title delay has passed. */
    public static synchronized boolean isResultPending() {
        return resultPending && net.minecraft.Util.getMillis() >= resultOpenAtMillis;
    }

    public static synchronized void clearResultPending() {
        resultPending = false;
    }

    /** Your own career, for the scoreboard screen's third page; null until the server sends it. */
    @Nullable
    private static CareerPacket career;

    public static synchronized void setCareer(CareerPacket packet) {
        career = packet;
    }

    @Nullable
    public static synchronized CareerPacket getCareer() {
        return career;
    }

    /** Called on logout: puts every round/sync field back to its initial value so the next world starts clean. */
    public static synchronized void reset() {
        career = null;
        points = List.of();
        ticketsA = 0;
        ticketsB = 0;
        active = false;
        state = RoundState.WAITING;
        mode = GameMode.CONQUEST;
        yourTeam = Team.NEUTRAL;
        canAdmin = false;
        roundElapsedSeconds = 0;
        roundElapsedReceivedAt = 0;
        scoreboard = List.of();
        attackerTeam = Team.A;
        sectorIndex = 0;
        sectorCount = 0;
        attackerTickets = 0;
        attackerTicketsMax = 0;
        tdmStartingTickets = 0;
        callIns = List.of();
        availableScore = 0;
        joinableSquads = List.of();
        sdmSquads = List.of();
        yourSdmSquad = 0;
        sdmKillLimit = 0;
        kothHill = "";
        kothNextHill = "";
        kothSecondsToRotate = 0;
        kothTargetScore = 0;
        kothHolder = Team.NEUTRAL;
        sectorSecondsRemaining = 0;
        retreating = false;
        lastResult = null;
        resultPending = false;
        adminInfo = AdminInfoPacket.EMPTY;
        revision++;
    }

    public static synchronized AdminInfoPacket getAdminInfo() {
        return adminInfo;
    }

    public static synchronized void setAdminInfo(AdminInfoPacket info) {
        adminInfo = info;
        revision++;
    }

    @Nullable
    public static synchronized RoundResultPacket getLastResult() {
        return lastResult;
    }

    public static synchronized int getRevision() {
        return revision;
    }

    public static synchronized int getRoundElapsedSeconds() {
        return state == RoundState.IN_PROGRESS
                ? roundElapsedSeconds + (int) ((gameTime() - roundElapsedReceivedAt) / 20)
                : roundElapsedSeconds;
    }

    private static long gameTime() {
        net.minecraft.client.multiplayer.ClientLevel level = net.minecraft.client.Minecraft.getInstance().level;
        return level != null ? level.getGameTime() : 0;
    }

    public static synchronized void applyZones(ConquestZonesPacket newZones) {
        zones = newZones;
    }

    public static synchronized ConquestZonesPacket getZones() {
        return zones;
    }

    /** Called on logout, so another server's zones aren't drawn from stale data. */
    public static synchronized void clearZones() {
        zones = new ConquestZonesPacket(List.of(), List.of());
    }

    public static synchronized List<ConquestScoreboardPacket.Entry> getScoreboard() {
        return scoreboard;
    }

    public static synchronized List<ConquestSyncPacket.PointStatus> getPoints() {
        return points;
    }

    /** First point in server insertion order, or null if none exist yet. Used by simple single-point UI. */
    @Nullable
    public static synchronized ConquestSyncPacket.PointStatus getPoint(String name) {
        for (ConquestSyncPacket.PointStatus p : points) {
            if (p.name().equals(name)) {
                return p;
            }
        }
        return null;
    }

    public static synchronized void addSpot(UUID target, String name, ResourceLocation dimension, BlockPos pos,
                                            long expiryGameTime) {
        spots.put(target, new SpotEntry(name, dimension, pos, expiryGameTime));
    }

    /** Drops expired spots. Returns true if anything was removed, so the caller knows to redraw. */
    public static synchronized boolean pruneExpiredSpots(long currentGameTime) {
        return spots.entrySet().removeIf(e -> e.getValue().expiryGameTime() <= currentGameTime);
    }

    public static synchronized Map<UUID, SpotEntry> getSpots() {
        return Map.copyOf(spots);
    }

    /** Called on logout: spot expiry is measured in absolute world time, meaningless across sessions/servers. */
    public static synchronized void clearSpots() {
        spots.clear();
    }

    public static synchronized void addPin(UUID placer, String placerName, ResourceLocation dimension, BlockPos pos,
                                           long expiryGameTime) {
        pins.put(placer, new PinEntry(placerName, dimension, pos, expiryGameTime));
    }

    public static synchronized void removePin(UUID placer) {
        pins.remove(placer);
    }

    /** Drops expired pins. Returns true if anything was removed, so the caller knows to redraw. */
    public static synchronized boolean pruneExpiredPins(long currentGameTime) {
        return pins.entrySet().removeIf(e -> e.getValue().expiryGameTime() <= currentGameTime);
    }

    public static synchronized Map<UUID, PinEntry> getPins() {
        return Map.copyOf(pins);
    }

    /** Called on logout: pin expiry is measured in absolute world time, meaningless across sessions/servers. */
    public static synchronized void clearPins() {
        pins.clear();
    }

    public static synchronized void addKillFeedEntry(String attackerName, String victimName, int distanceMeters, long expiryGameTime,
                                                     int attackerLevel, int victimLevel) {
        killFeed.add(new KillFeedEntry(attackerName, victimName, distanceMeters, expiryGameTime, attackerLevel, victimLevel));
        while (killFeed.size() > MAX_KILL_FEED_ENTRIES) {
            killFeed.remove(0);
        }
    }

    public static synchronized void addScorePopup(NoticePacket notice) {
        long now = net.minecraft.Util.getMillis();
        int streak = 1;
        if (notice.kind() == NoticePacket.Kind.KILL || notice.kind() == NoticePacket.Kind.HEADSHOT) {
            ownKillStreak = ownKillStreak > 0 && now - lastOwnKillMillis <= KILL_STREAK_MILLIS ? ownKillStreak + 1 : 1;
            lastOwnKillMillis = now;
            streak = ownKillStreak;
        }
        popups.add(new ScorePopup(notice, streak, now));
        while (popups.size() > MAX_POPUPS) {
            popups.remove(0);
        }
    }

    /** Oldest first, expired ones dropped. */
    public static synchronized List<ScorePopup> getScorePopups() {
        long now = net.minecraft.Util.getMillis();
        popups.removeIf(p -> now - p.shownAt() > POPUP_MILLIS);
        return List.copyOf(popups);
    }

    public static synchronized void setKilledBy(NoticePacket notice) {
        killedBy = notice;
        killedByMillis = net.minecraft.Util.getMillis();
    }

    @Nullable
    public static synchronized NoticePacket getKilledBy() {
        return killedBy != null && net.minecraft.Util.getMillis() - killedByMillis < 6000L ? killedBy : null;
    }

    public static synchronized void setDanger(NoticePacket notice) {
        danger = notice;
        dangerMillis = net.minecraft.Util.getMillis();
    }

    public static synchronized void setBanner(NoticePacket notice) {
        banner = notice;
        bannerMillis = net.minecraft.Util.getMillis();
    }

    @Nullable
    public static synchronized NoticePacket getBanner() {
        return getBannerMillisLeft() > 0 ? banner : null;
    }

    public static synchronized long getBannerMillisLeft() {
        return bannerMillis + BANNER_MILLIS - net.minecraft.Util.getMillis();
    }

    /** The server repeats the notice every second while in danger, so it fades out shortly after the last one. */
    @Nullable
    public static synchronized NoticePacket getDanger() {
        return danger != null && net.minecraft.Util.getMillis() - dangerMillis < 1300L ? danger : null;
    }

    /** Drops expired kill feed entries. Returns true if anything was removed, so the caller knows to redraw. */
    public static synchronized boolean pruneExpiredKillFeed(long currentGameTime) {
        return killFeed.removeIf(e -> e.expiryGameTime() <= currentGameTime);
    }

    /** Oldest first. */
    public static synchronized List<KillFeedEntry> getKillFeed() {
        return List.copyOf(killFeed);
    }

    /** Called on logout: kill feed expiry is measured in absolute world time, meaningless across sessions/servers. */
    public static synchronized void clearKillFeed() {
        killFeed.clear();
        ownKillStreak = 0;
        popups.clear();
        killedBy = null;
        danger = null;
        banner = null;
    }

    public static synchronized int getTicketsA() {
        return ticketsA;
    }

    public static synchronized int getTicketsB() {
        return ticketsB;
    }

    public static synchronized boolean isActive() {
        return active;
    }

    public static synchronized RoundState getState() {
        return state;
    }

    public static synchronized GameMode getMode() {
        return mode;
    }

    public static synchronized Team getYourTeam() {
        return yourTeam;
    }

    public static synchronized boolean canAdmin() {
        return canAdmin;
    }

    public static synchronized Team getAttackerTeam() {
        return attackerTeam;
    }

    public static synchronized int getSectorIndex() {
        return sectorIndex;
    }

    public static synchronized int getSectorCount() {
        return sectorCount;
    }

    public static synchronized int getAttackerTickets() {
        return attackerTickets;
    }

    public static synchronized int getAttackerTicketsMax() {
        return attackerTicketsMax;
    }

    /** TDM starting tickets per team (the HUD's "current/max"). */
    public static synchronized int getTdmStartingTickets() {
        return tdmStartingTickets;
    }

    public static synchronized List<ConquestSyncPacket.CallInStatus> getCallIns() {
        return callIns;
    }

    public static synchronized int getAvailableScore() {
        return availableScore;
    }

    public static synchronized List<ConquestSyncPacket.SquadStatus> getJoinableSquads() {
        return joinableSquads;
    }

    /** Squad Deathmatch squads, sorted by kills descending then number; empty outside SQUAD_DM. */
    public static synchronized List<ConquestSyncPacket.SdmSquadStatus> getSdmSquads() {
        return sdmSquads;
    }

    /** The viewer's own Squad Deathmatch squad number; 0 = none. */
    public static synchronized int getYourSdmSquad() {
        return yourSdmSquad;
    }

    public static synchronized int getSdmKillLimit() {
        return sdmKillLimit;
    }

    /** King of the Hill: the active hill's name, "" if none. */
    public static synchronized String getKothHill() {
        return kothHill;
    }

    /** King of the Hill: the announced next hill's name, "" while none is announced. */
    public static synchronized String getKothNextHill() {
        return kothNextHill;
    }

    public static synchronized int getKothSecondsToRotate() {
        return kothSecondsToRotate;
    }

    public static synchronized int getKothTargetScore() {
        return kothTargetScore;
    }

    /** Breakthrough: seconds left on the active sector's time limit, or on the retreat phase while {@link #isRetreating}. */
    public static synchronized int getSectorSecondsRemaining() {
        return sectorSecondsRemaining;
    }

    public static synchronized boolean isRetreating() {
        return retreating;
    }

    /** King of the Hill: the team holding the hill alone; NEUTRAL when contested or empty. */
    public static synchronized Team getKothHolder() {
        return kothHolder;
    }

    /**
     * The team a point is shown as holding (HUD icons, particles, map markers): in KOTH the hill's
     * current holder and neutral for the next hill; otherwise the usual owner/capturing resolution.
     */
    public static synchronized Team displayTeam(ConquestSyncPacket.PointStatus p) {
        if (mode == GameMode.KOTH) {
            return p.name().equals(kothHill) ? kothHolder : Team.NEUTRAL;
        }
        return Team.resolveActive(p.owner(), p.capturingTeam(), p.flagLevel());
    }

    private ConquestClientData() {}
}
