package uk.iwaservice.squadtpconquest.conquest;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import uk.iwaservice.squadtp.squad.ReviveSystem;
import uk.iwaservice.squadtp.squad.Squad;
import uk.iwaservice.squadtp.squad.SquadManager;
import uk.iwaservice.squadtp.squad.TeleportHelper;
import uk.iwaservice.squadtpconquest.Config;
import uk.iwaservice.squadtpconquest.compat.ClassLoadoutCompat;
import uk.iwaservice.squadtpconquest.network.AdminInfoPacket;
import uk.iwaservice.squadtpconquest.network.ConquestScoreboardPacket;
import uk.iwaservice.squadtpconquest.network.ConquestSyncPacket;
import uk.iwaservice.squadtpconquest.network.ConquestZonesPacket;
import uk.iwaservice.squadtpconquest.network.NetworkHandler;
import uk.iwaservice.squadtpconquest.network.NoticePacket;
import uk.iwaservice.squadtpconquest.network.PinPacket;
import uk.iwaservice.squadtpconquest.network.RoundResultPacket;
import uk.iwaservice.squadtpconquest.network.SpotPacket;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Server-authoritative conquest state, persisted with the overworld.
 * Mirrors squadtp's SquadManager pattern: all mutation enters through
 * commands or the once-per-second tick, so there is no packet to spoof.
 */
public class ConquestManager extends SavedData {
    private static final String DATA_NAME = "squadtpconquest_state";

    /** Capture points, keyed by name; insertion order kept for stable HUD/GUI ordering. */
    private final LinkedHashMap<String, CapturePoint> points = new LinkedHashMap<>();
    /** Named, reusable map layouts (points/spawns/mode), keyed by name. */
    private final LinkedHashMap<String, MapPreset> presets = new LinkedHashMap<>();
    /** Named boxes in which terrain destruction never modifies blocks; any number may exist. */
    private final LinkedHashMap<String, ProtectZone> protectZones = new LinkedHashMap<>();
    private final LinkedHashMap<String, SpawnZone> spawnZones = new LinkedHashMap<>();
    /** Block registry names terrain destruction never destroys, in addition to Config.INDESTRUCTIBLE_BLOCKS. */
    private final LinkedHashSet<String> protectedBlocks = new LinkedHashSet<>();
    /** Named scorestreak-style rewards (score cost -> item), keyed by name. */
    private final LinkedHashMap<String, CallIn> callIns = new LinkedHashMap<>();
    /** Player UUID -> assigned team (players absent from the map are NEUTRAL). */
    private final Map<UUID, Team> playerTeams = new HashMap<>();
    /** Snapshot of {@link #playerTeams} taken at the last {@link #endRound}, so the scoreboard's
     * per-team columns keep showing that match's results through WAITING even after a player
     * leaves their combat team (see {@link #buildScoreboardPacket}) - without this, their still-
     * intact round score just silently drops off the display once their live team stops being A/B. */
    private final Map<UUID, Team> lastRoundTeams = new HashMap<>();
    /** OP-chosen scoreboard name color (see {@code /conquest namecolor}), purely cosmetic. Absent = default text color. */
    private final Map<UUID, ChatFormatting> nameColors = new HashMap<>();
    private int ticketsA;
    private int ticketsB;
    /** CONQUEST (capture points, tickets drain) or TDM (no points, tickets count kills up). */
    private GameMode mode = GameMode.CONQUEST;

    // --- squad deathmatch ---

    /**
     * Squad Deathmatch: player -> squad number (1-based), assigned at {@link #start} (or by
     * {@link #sdmAssignLateJoiner}) and kept after the round for the result screen, until the next
     * start clears it. Persisted so a restart mid-round keeps everyone on their side. Read it via
     * {@link #sdmSquadOf}/{@link #sameSide}, never directly: it only counts for players still on
     * {@link Team#SQUAD}.
     */
    private final Map<UUID, Integer> sdmSquadOf = new HashMap<>();
    /** Squad number -> kills this round; the key set doubles as the list of squads that exist. */
    private final Map<Integer, Integer> sdmKills = new TreeMap<>();
    /** Winning squad of the last Squad Deathmatch round; 0 means a draw or none yet. */
    private int lastSdmWinner;
    /** Random spawn candidates sampled per {@link #teleportToSdmSpawn}. */
    private static final int SDM_SPAWN_SAMPLES = 16;

    // --- king of the hill ---

    /** King of the Hill: name of the capture point currently worth score; empty outside a KOTH round. */
    private String kothHill = "";
    /** The already announced next hill, or null while none has been announced. */
    @Nullable
    private String kothNextHill;
    /** Seconds until the hill moves; counted down only while IN_PROGRESS. */
    private int kothSecondsToRotate;

    private static final int BEACON_VISUAL_RADIUS = 2;
    private static final int SPAWN_ZONE_RGB = 0xFAD933;
    /** Purple: terrain preservation area outline (team/range/spawn colors are blue/red/green/cyan/yellow/gray). */
    private static final int TERRAIN_ZONE_RGB = 0xB05FE0;
    /** Wall around the area Breakthrough combatants must stay in. */
    private static final int COMBAT_AREA_RGB = 0xFF6A2B;

    /** What the scoreboard screen shows apart from the (client-extrapolated) round timer. */
    private record ScoreboardKey(RoundState state, List<ConquestScoreboardPacket.Entry> entries) {}

    // Last packet sent to each online player (not persisted); an equal one is not sent again.
    private final Map<UUID, ConquestSyncPacket> lastSync = new HashMap<>();
    private final Map<UUID, ScoreboardKey> lastScoreboard = new HashMap<>();
    private final Map<UUID, ConquestZonesPacket> lastZones = new HashMap<>();
    private final Map<UUID, AdminInfoPacket> lastAdminInfo = new HashMap<>();

    private RoundState state = RoundState.WAITING;
    /** Seconds since /conquest start, ticked only while IN_PROGRESS. */
    private int roundElapsedSeconds;
    /** Seconds since the round ended, ticked only while ENDED. */
    private int resultElapsedSeconds;
    /** Winner of the last round; null means a draw or no round has ended yet. */
    @Nullable
    private Team lastWinner;

    @Nullable
    private ResourceKey<Level> spawnADim;
    @Nullable
    private BlockPos spawnAPos;
    @Nullable
    private ResourceKey<Level> spawnBDim;
    @Nullable
    private BlockPos spawnBPos;
    /** Second, teleport-only spawn choice per team — no round-start auto-teleport, just an extra respawn option. */
    @Nullable
    private ResourceKey<Level> spawnA2Dim;
    @Nullable
    private BlockPos spawnA2Pos;
    @Nullable
    private ResourceKey<Level> spawnB2Dim;
    @Nullable
    private BlockPos spawnB2Pos;

    /** Where every combatant is teleported to when a round ends (see {@link #endRound}). Optional. */
    @Nullable
    private ResourceKey<Level> gatherDim;
    @Nullable
    private BlockPos gatherPos;

    /**
     * Team A's home zone: an axis-aligned box between two corners; enemies lingering inside are
     * executed. Both corners must be set (and share zoneADim) for the zone to be active.
     */
    @Nullable
    private ResourceKey<Level> zoneADim;
    @Nullable
    private BlockPos zoneAPos1;
    @Nullable
    private BlockPos zoneAPos2;
    @Nullable
    private ResourceKey<Level> zoneBDim;
    @Nullable
    private BlockPos zoneBPos1;
    @Nullable
    private BlockPos zoneBPos2;
    /**
     * Transient: continuous seconds each intruder has spent inside a given zone, keyed by
     * (player, zone label) rather than just the player - {@link #checkZoneIntrusion} is called
     * multiple times per second for different zones (home A, home B, and in Breakthrough the
     * sliding sector front zones too), and a bare per-player key would have each call's "not
     * inside my zone" branch wipe out progress another call just recorded for that same player
     * the instant before.
     */
    private final Map<ZoneIntrusionKey, Integer> zoneIntrusionSeconds = new HashMap<>();

    private record ZoneIntrusionKey(UUID player, String zone) {}

    /**
     * The battlefield boundary: a single axis-aligned box (not per-team, unlike the home zones)
     * outside which any combatant player is executed after lingering too long — BF's
     * out-of-bounds. Both corners must be set (and share boundaryDim) to be active.
     */
    @Nullable
    private ResourceKey<Level> boundaryDim;
    @Nullable
    private BlockPos boundaryPos1;
    @Nullable
    private BlockPos boundaryPos2;
    /**
     * The terrain preservation area (地形保存区域): an optional box that, when both corners are
     * set, overrides the boundary/sector areas as the region the terrain snapshot covers. Has no
     * effect on combat (out-of-bounds, spawns).
     */
    @Nullable
    private ResourceKey<Level> terrainDim;
    @Nullable
    private BlockPos terrainPos1;
    @Nullable
    private BlockPos terrainPos2;
    /** Transient: continuous seconds each player has spent outside the boundary. */
    private final Map<UUID, Integer> boundaryOutsideSeconds = new HashMap<>();
    /** Transient: tick count each player's spot key is next usable at (see {@link #spotPlayer}). */
    private final Map<UUID, Integer> spotCooldownUntilTick = new HashMap<>();
    /** Transient: running UAV call-ins (see {@link #useCallIn}); cleared when a round (re)starts or ends. */
    private final List<ActiveUav> activeUavs = new ArrayList<>();
    // ponytail: fixed 2s sweep interval, make it configurable if anyone asks
    private static final int UAV_PULSE_TICKS = 40;

    private static final class ActiveUav {
        final UUID owner;
        final String ownerName;
        final ResourceKey<Level> dimension;
        final BlockPos center;
        final int radius;
        final int endTick;
        /** The owner's side at activation (squad number in Squad Deathmatch), so a later team change doesn't affect the UAV. */
        final Team ownerTeam;
        @Nullable
        final Integer ownerSquad;
        int nextPulseTick;

        ActiveUav(UUID owner, String ownerName, ResourceKey<Level> dimension, BlockPos center, int radius,
                  int endTick, int nextPulseTick, Team ownerTeam, @Nullable Integer ownerSquad) {
            this.ownerTeam = ownerTeam;
            this.ownerSquad = ownerSquad;
            this.owner = owner;
            this.ownerName = ownerName;
            this.dimension = dimension;
            this.center = center;
            this.radius = radius;
            this.endTick = endTick;
            this.nextPulseTick = nextPulseTick;
        }
    }

    /** Transient: tick count each player's pin key is next usable at (see {@link #placePin}). */
    private final Map<UUID, Integer> pinCooldownUntilTick = new HashMap<>();

    /**
     * Transient: a whole-region snapshot of the battlefield boundary (see {@link #getBoundaryMin})
     * taken at round start and pasted back at round end, so terrain always resets regardless of
     * what damaged it (not saved to NBT — a round-scoped snapshot has no meaning across restarts).
     * Null whenever no boundary is set, or no round has captured one yet.
     */
    @Nullable
    private StructureTemplate terrainSnapshot;
    @Nullable
    private ResourceKey<Level> terrainSnapshotDim;
    @Nullable
    private BlockPos terrainSnapshotOrigin;
    /** Seconds until a manually-triggered {@code /conquest boundary restore} actually pastes back; 0 = none pending. */
    private int pendingTerrainRestoreSeconds;

    /**
     * The training range: a single axis-aligned box, independent of the match (round state,
     * game mode, tickets). Anyone can join {@link Team#RANGE} to be teleported into it; both
     * corners must be set (and share rangeDim) to be active.
     */
    @Nullable
    private ResourceKey<Level> rangeDim;
    @Nullable
    private BlockPos rangePos1;
    @Nullable
    private BlockPos rangePos2;
    /** Optional explicit spawn point; falls back to the area's box center (see {@link #teleportIntoRange}) if unset. */
    @Nullable
    private ResourceKey<Level> rangeSpawnDim;
    @Nullable
    private BlockPos rangeSpawnPos;
    /**
     * Transient: the range's clean-state snapshot, taken by {@link #setRange} and pasted back
     * every {@code rangeResetIntervalSeconds} (see {@link #tickRange}) — not saved to NBT, so a
     * restart re-captures the (by-then already-in-use) area fresh on the next tick instead of
     * silently never resetting again.
     */
    @Nullable
    private StructureTemplate rangeSnapshot;
    @Nullable
    private ResourceKey<Level> rangeSnapshotDim;
    @Nullable
    private BlockPos rangeSnapshotOrigin;
    /** Transient: seconds until the next automatic range reset. Not persisted. */
    private int rangeResetSecondsRemaining = Config.RANGE_RESET_INTERVAL_SECONDS.get();
    /** Seconds until a manually-triggered {@code /conquest range reset} actually pastes back; 0 = none pending. */
    private int pendingRangeResetSeconds;

    /** Transient: seconds since the last ticket bleed. */
    private int bleedCounter;
    /** Seconds left in the pre-round countdown, ticked only while STARTING. Not persisted. */
    private int countdownSecondsRemaining;
    /** Round-scoped kill/death/assist/revive counters, reset on /conquest start. */
    private final Map<UUID, PlayerScore> scores = new HashMap<>();
    /** Cumulative kill/death/assist/revive counters across all rounds; never cleared. */
    private final Map<UUID, PlayerScore> lifetimeScores = new HashMap<>();
    /** Transient: players currently known to be downed, for revive-transition detection. */

    // --- breakthrough mode ---

    /** Sectors keyed by their fixed number; ascending key order is the attack sequence. */
    private final NavigableMap<Integer, Sector> sectors = new TreeMap<>();
    /** Which of Team A/B plays attacker in breakthrough. Defender is always its opponent(). */
    private Team attackerTeam = Team.A;
    /** Number of the currently active sector; 0 means no round has activated one yet. */
    private int activeSectorNumber;
    /** Attacker respawn tickets remaining this round; a death consumes one if any are left. */
    private int attackerTickets;
    /** Attacker tickets at round start (before sector-capture bonuses); denominator for the HUD bar. */
    private int attackerTicketsMax;
    /** Seconds until the active sector's time limit expires (defenders win on 0). */
    private int sectorSecondsRemaining;
    /** Seconds left in the retreat phase of the just-captured active sector; 0 = not retreating. */
    private int retreatSecondsRemaining;
    /**
     * Seconds left in the post-capture grace period before the new active sector's combat area
     * (if it has one) starts being enforced as an out-of-bounds boundary. Transient, not
     * persisted; 0 outside this window.
     */
    private int sectorAreaGraceSecondsRemaining;
    /** Attackers whose last death still owes them a ticket-funded respawn (consumed the instant they respawn). */
    private final Set<UUID> pendingAttackerRespawns = new HashSet<>();

    public static ConquestManager get(MinecraftServer server) {
        return server.overworld().getDataStorage()
                .computeIfAbsent(new SavedData.Factory<>(ConquestManager::new, ConquestManager::load), DATA_NAME);
    }

    /** Fresh world only (see {@link #get}): seeds a built-in blank "Normal" preset to reset to. */
    public ConquestManager() {
        presets.put("Normal", new MapPreset("Normal", GameMode.CONQUEST, List.of(),
                null, null, null, null, null, null, null, null, null, null, null, null, List.of(), List.of(), List.of()));
    }

    // --- accessors ---

    public Collection<CapturePoint> getPoints() {
        return points.values();
    }

    public boolean hasPoints() {
        return !points.isEmpty();
    }

    @Nullable
    public CapturePoint getPoint(String name) {
        return points.get(name);
    }

    public RoundState getState() {
        return state;
    }

    /** True exactly while capture/ticket logic is running. */
    public boolean isActive() {
        return state == RoundState.IN_PROGRESS;
    }

    @Nullable
    public Team getLastWinner() {
        return lastWinner;
    }

    /** Seconds left in the pre-round countdown; -1 if not currently STARTING. */
    public int remainingStartCountdown() {
        return state == RoundState.STARTING ? countdownSecondsRemaining : -1;
    }

    /** Seconds left before the round time limit ends it; -1 if unlimited or not running. */
    public int remainingRoundSeconds() {
        int limit = Config.ROUND_TIME_LIMIT_SECONDS.get();
        if (state != RoundState.IN_PROGRESS || limit <= 0) {
            return -1;
        }
        return Math.max(0, limit - roundElapsedSeconds);
    }

    /** Seconds left before the result auto-resets to WAITING; -1 if not applicable. */
    public int remainingResultSeconds() {
        if (state != RoundState.ENDED || !Config.AUTO_RESET_AFTER_RESULT.get()) {
            return -1;
        }
        return Math.max(0, Config.RESULT_DISPLAY_SECONDS.get() - resultElapsedSeconds);
    }

    public Team teamOf(UUID player) {
        return playerTeams.getOrDefault(player, Team.NEUTRAL);
    }

    /** The player's Squad Deathmatch squad number, or null if they have none (or aren't on {@link Team#SQUAD}). */
    @Nullable
    public Integer sdmSquadOf(UUID player) {
        return teamOf(player) == Team.SQUAD ? sdmSquadOf.get(player) : null;
    }

    /** Whether the scoreboard/standings show a finished round (team and squad come from the round's own snapshot). */
    private boolean showingFinishedRound() {
        return (state == RoundState.WAITING || state == RoundState.ENDED) && !lastRoundTeams.isEmpty();
    }

    /** The stored squad assignment of a finished round's participant, whatever team they're on now. */
    @Nullable
    private Integer sdmSquadForResults(UUID player) {
        return showingFinishedRound() ? sdmSquadOf.get(player) : sdmSquadOf(player);
    }

    /**
     * Whether two players fight on the same side, the one check every friend-or-foe decision
     * (kill/assist/revive credit, spotting, ...) goes through: in Squad Deathmatch both must be in
     * the same numbered squad; in every other mode simply on the same conquest team. Callers still
     * check {@link Team#isCombatant} themselves, since two non-combatants "share a side" here too.
     */
    public boolean sameSide(UUID a, UUID b) {
        if (mode == GameMode.SQUAD_DM) {
            Integer squadA = sdmSquadOf(a);
            return squadA != null && squadA.equals(sdmSquadOf(b));
        }
        return teamOf(a) == teamOf(b);
    }

    /** Kills of one Squad Deathmatch squad this round (0 for an unknown squad). */
    public int sdmKills(int squad) {
        return sdmKills.getOrDefault(squad, 0);
    }

    public int sdmSquadCount() {
        return sdmKills.size();
    }

    public int getLastSdmWinner() {
        return lastSdmWinner;
    }

    @Nullable
    public ChatFormatting getNameColor(UUID player) {
        return nameColors.get(player);
    }

    /** OP-only - see {@code /conquest namecolor}. */
    public void setNameColor(UUID player, ChatFormatting color) {
        nameColors.put(player, color);
        setDirty();
    }

    public void clearNameColor(UUID player) {
        if (nameColors.remove(player) != null) {
            setDirty();
        }
    }

    public GameMode getMode() {
        return mode;
    }

    /** Changes the ruleset for the next round. Rejected while a round is running or showing a result. */
    public boolean setMode(GameMode newMode) {
        if (state != RoundState.WAITING) {
            return false;
        }
        mode = newMode;
        setDirty();
        return true;
    }

    // --- breakthrough: roles and sectors ---

    public Team attackerTeam() {
        return attackerTeam;
    }

    public Team defenderTeam() {
        return attackerTeam.opponent();
    }

    /** Assigns which of Team A/B plays attacker. Rejected while a round is running or showing a result. */
    public boolean setAttackerTeam(Team team) {
        if (state != RoundState.WAITING || (team != Team.A && team != Team.B)) {
            return false;
        }
        attackerTeam = team;
        setDirty();
        return true;
    }

    public Collection<Sector> getSectors() {
        return sectors.values();
    }

    public boolean hasSectors() {
        return !sectors.isEmpty();
    }

    @Nullable
    public Sector getSector(int number) {
        return sectors.get(number);
    }

    /** The sector currently being fought over, or null if breakthrough hasn't started a round yet. */
    @Nullable
    public Sector currentSector() {
        return activeSectorNumber == 0 ? null : sectors.get(activeSectorNumber);
    }

    /** 1-based position of the active sector among NORMAL sectors, for "Sector X/Y" display; 0 if none active. */
    public int sectorIndex() {
        if (activeSectorNumber == 0) {
            return 0;
        }
        int idx = 0;
        for (Sector sector : sectors.values()) {
            if (sector.getRole() != Sector.Role.NORMAL) {
                continue;
            }
            idx++;
            if (sector.getNumber() == activeSectorNumber) {
                break;
            }
        }
        return idx;
    }

    /** Number of NORMAL sectors (base sectors are not part of the attack sequence). */
    public int sectorCount() {
        int count = 0;
        for (Sector sector : sectors.values()) {
            if (sector.getRole() == Sector.Role.NORMAL) {
                count++;
            }
        }
        return count;
    }

    /** Lowest-numbered NORMAL sector, or null if there is none. */
    @Nullable
    private Integer firstNormalSector() {
        return nextNormalSector(0);
    }

    /** Lowest-numbered NORMAL sector above {@code number}, or null if there is none. */
    @Nullable
    private Integer nextNormalSector(int number) {
        for (Sector sector : sectors.tailMap(number, false).values()) {
            if (sector.getRole() == Sector.Role.NORMAL) {
                return sector.getNumber();
            }
        }
        return null;
    }

    /** Highest-numbered NORMAL sector below {@code number}, or null if there is none. */
    @Nullable
    private Integer previousNormalSector(int number) {
        for (Sector sector : sectors.headMap(number, false).descendingMap().values()) {
            if (sector.getRole() == Sector.Role.NORMAL) {
                return sector.getNumber();
            }
        }
        return null;
    }

    /** The sector holding the given base role, or null if none (NORMAL never matches). */
    @Nullable
    private Sector baseSector(Sector.Role role) {
        for (Sector sector : sectors.values()) {
            if (sector.getRole() == role) {
                return sector;
            }
        }
        return null;
    }

    /** The base sector a team owns this round (attackers: ATTACKER_BASE, defenders: DEFENDER_BASE), or null. */
    @Nullable
    private Sector ownBaseSector(Team team) {
        return baseSector(team == attackerTeam ? Sector.Role.ATTACKER_BASE : Sector.Role.DEFENDER_BASE);
    }

    /**
     * Sets a sector's role. A base role is unique, so it is cleared from any other sector first.
     * Returns -1 if no sector has that number, -2 while a round is starting or running (the sector
     * layout is locked then), else the number of the sector that lost the role (0 if none did).
     */
    public int setSectorRole(int number, Sector.Role role) {
        Sector sector = sectors.get(number);
        if (sector == null) {
            return -1;
        }
        if (state == RoundState.STARTING || state == RoundState.IN_PROGRESS) {
            return -2;
        }
        int cleared = 0;
        if (role != Sector.Role.NORMAL) {
            for (Sector other : sectors.values()) {
                if (other != sector && other.getRole() == role) {
                    other.setRole(Sector.Role.NORMAL);
                    cleared = other.getNumber();
                }
            }
        }
        sector.setRole(role);
        setDirty();
        return cleared;
    }

    public int attackerTickets() {
        return attackerTickets;
    }

    /** Attacker tickets at round start (before sector-capture bonuses); denominator for the HUD bar. */
    public int attackerTicketsMax() {
        return attackerTicketsMax;
    }

    /** Adds a capture point at the given position and assigns it to the named sector (creating it if new). */
    public void addSectorPoint(ServerLevel level, int sectorNumber, String pointName, BlockPos pos, int radius) {
        setPoint(level, pointName, pos, radius);
        Sector sector = sectors.computeIfAbsent(sectorNumber, Sector::new);
        if (!sector.getPointNames().contains(pointName)) {
            sector.getPointNames().add(pointName);
        }
        setDirty();
    }

    /** Removes a sector and every capture point assigned to it. False if no sector has that number. */
    public boolean removeSector(MinecraftServer server, int number) {
        Sector sector = sectors.remove(number);
        if (sector == null) {
            return false;
        }
        for (String name : List.copyOf(sector.getPointNames())) {
            removePoint(server, name);
        }
        setDirty();
        return true;
    }

    /** Sets a sector's attacker or defender spawn. False if no sector has that number. */
    public boolean setSectorSpawn(ServerLevel level, int number, boolean attackerRole, BlockPos pos) {
        Sector sector = sectors.get(number);
        if (sector == null) {
            return false;
        }
        if (attackerRole) {
            sector.setAttackerSpawn(level.dimension(), pos);
        } else {
            sector.setDefenderSpawn(level.dimension(), pos);
        }
        setDirty();
        return true;
    }

    /** Overrides a sector's time limit (0 = fall back to the global default). False if no sector has that number. */
    public boolean setSectorTimeLimit(int number, int seconds) {
        Sector sector = sectors.get(number);
        if (sector == null) {
            return false;
        }
        sector.setTimeLimitSecondsOverride(seconds);
        setDirty();
        return true;
    }

    /** Sets a sector's combat area (out-of-bounds while it's active). False if no sector has that number. */
    public boolean setSectorArea(ServerLevel level, int number, BlockPos pos1, BlockPos pos2) {
        Sector sector = sectors.get(number);
        if (sector == null) {
            return false;
        }
        sector.setCombatArea(level.dimension(), pos1, pos2);
        setDirty();
        return true;
    }

    /** Sets one corner of a sector's combat area, leaving the other untouched. False if no sector has that number. */
    public boolean setSectorAreaCorner(ServerLevel level, int number, boolean corner1, BlockPos pos) {
        Sector sector = sectors.get(number);
        if (sector == null) {
            return false;
        }
        sector.setCombatAreaCorner(level.dimension(), corner1, pos);
        setDirty();
        return true;
    }

    /** Clears a sector's combat area. False if no sector has that number, or it had none set. */
    public boolean removeSectorArea(int number) {
        Sector sector = sectors.get(number);
        if (sector == null || !sector.removeCombatArea()) {
            return false;
        }
        setDirty();
        return true;
    }

    /** The sector number a point belongs to, or 0 if it isn't assigned to any sector. */
    public int sectorNumberOf(String pointName) {
        for (Sector sector : sectors.values()) {
            if (sector.getPointNames().contains(pointName)) {
                return sector.getNumber();
            }
        }
        return 0;
    }

    private int currentSectorTimeLimit() {
        Sector sector = currentSector();
        int override = sector != null ? sector.getTimeLimitSecondsOverride() : 0;
        return override > 0 ? override : Config.BT_SECTOR_TIME_LIMIT_SECONDS.get();
    }

    public int tickets(Team team) {
        return team == Team.A ? ticketsA : team == Team.B ? ticketsB : 0;
    }

    private int onlineCount(MinecraftServer server, Team team) {
        int count = 0;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (teamOf(player.getUUID()) == team) {
                count++;
            }
        }
        return count;
    }

    /**
     * Marks {@code target}'s current position for {@code spotter}'s team (a one-time snapshot,
     * not a live tracker — see {@link SpotPacket}), gated by a per-spotter cooldown. False if
     * still on cooldown (no-op); the caller has already validated eligibility (round state, teams,
     * alive, etc.) before calling this.
     */
    public boolean spotPlayer(MinecraftServer server, ServerPlayer spotter, ServerPlayer target) {
        int now = server.getTickCount();
        Integer readyAt = spotCooldownUntilTick.get(spotter.getUUID());
        if (readyAt != null && now < readyAt) {
            return false;
        }
        spotCooldownUntilTick.put(spotter.getUUID(), now + Config.SPOT_COOLDOWN_SECONDS.get() * 20);

        SpotPacket packet = new SpotPacket(target.getUUID(), target.getGameProfile().getName(),
                target.level().dimension().location(), target.blockPosition(),
                Config.SPOT_DURATION_SECONDS.get() * 20);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (sameSide(player.getUUID(), spotter.getUUID())) {
                NetworkHandler.send(player, packet);
            }
        }
        return true;
    }

    /**
     * Marks {@code pos} for {@code placer}'s squad (see {@link PinPacket}), replacing any pin the
     * same placer already has active — each player has at most one live pin. Gated by a
     * per-placer cooldown, same shape as {@link #spotPlayer}. False if still on cooldown (no-op);
     * the caller has already validated eligibility (round state, team) before calling this.
     */
    public boolean placePin(MinecraftServer server, ServerPlayer placer, ResourceKey<Level> dim, BlockPos pos) {
        int now = server.getTickCount();
        Integer readyAt = pinCooldownUntilTick.get(placer.getUUID());
        if (readyAt != null && now < readyAt) {
            return false;
        }
        pinCooldownUntilTick.put(placer.getUUID(), now + Config.PIN_COOLDOWN_SECONDS.get() * 20);

        broadcastPin(server, placer, new PinPacket(placer.getUUID(), placer.getGameProfile().getName(),
                dim.location(), pos, Config.PIN_DURATION_SECONDS.get() * 20, false));
        return true;
    }

    /** Removes {@code placer}'s active pin early, if any, without waiting for it to expire. Not cooldown-gated. */
    public void clearPin(MinecraftServer server, ServerPlayer placer) {
        broadcastPin(server, placer, new PinPacket(placer.getUUID(), placer.getGameProfile().getName(),
                placer.level().dimension().location(), placer.blockPosition(), 0, true));
    }

    /** Squad-scoped, not team-wide: squadless players only see their own pins. */
    private void broadcastPin(MinecraftServer server, ServerPlayer placer, PinPacket packet) {
        Squad squad = SquadManager.get(server).getSquadOf(placer.getUUID());
        if (squad == null) {
            NetworkHandler.send(placer, packet);
            return;
        }
        for (UUID memberId : squad.getMembers().keySet()) {
            ServerPlayer member = server.getPlayerList().getPlayer(memberId);
            if (member != null) {
                NetworkHandler.send(member, packet);
            }
        }
    }

    private int countOwned(Team team) {
        int count = 0;
        for (CapturePoint point : points.values()) {
            if (point.getOwner() == team) {
                count++;
            }
        }
        return count;
    }

    // --- scoring ---

    /**
     * Records the kill for the scoreboard. In Squad Deathmatch the killer's squad
     * also gets the point, ending the round at {@code sdmKillLimit}. TDM kills
     * score nothing (that mode is ticket-based, see {@link #onRespawn}).
     */
    public void recordKill(MinecraftServer server, UUID player) {
        scoreOf(player).kills++;
        lifetimeScoreOf(player).kills++;
        if (isRetreating() && teamOf(player) == attackerTeam) {
            attackerTickets += Config.BT_RETREAT_KILL_TICKETS.get();
            attackerTicketsMax = Math.max(attackerTicketsMax, attackerTickets);
        }
        setDirty();
        if (mode == GameMode.SQUAD_DM && state == RoundState.IN_PROGRESS) {
            Integer squad = sdmSquadOf(player);
            if (squad != null && sdmKills.merge(squad, 1, Integer::sum) >= Config.SDM_KILL_LIMIT.get()) {
                endSdmRound(server, squad);
            }
        }
    }

    public void recordDeath(UUID player) {
        scoreOf(player).deaths++;
        lifetimeScoreOf(player).deaths++;
        setDirty();
    }

    public void recordAssist(UUID player) {
        scoreOf(player).assists++;
        lifetimeScoreOf(player).assists++;
        setDirty();
    }

    public void recordRevive(UUID player) {
        scoreOf(player).revives++;
        lifetimeScoreOf(player).revives++;
        setDirty();
    }

    public void recordCapture(UUID player) {
        scoreOf(player).captures++;
        lifetimeScoreOf(player).captures++;
        setDirty();
    }

    /**
     * Bonus for a kill fought over a live capture point (killer or victim inside its radius): "defended" when the
     * killer's team owns the point, "attacked" otherwise. At most one bonus per kill.
     */
    public void recordObjectiveKill(ServerPlayer killer, ServerPlayer victim) {
        int bonus = Config.SCORE_PER_OBJECTIVE_KILL.get();
        if (bonus <= 0 || state != RoundState.IN_PROGRESS || isRetreating()) {
            return;
        }
        for (CapturePoint point : points.values()) {
            if (!isLivePoint(point) || !(isInRadius(killer, point) || isInRadius(victim, point))) {
                continue;
            }
            scoreOf(killer.getUUID()).objectiveKills++;
            lifetimeScoreOf(killer.getUUID()).objectiveKills++;
            setDirty();
            NetworkHandler.send(killer, new NoticePacket(point.getOwner() == teamOf(killer.getUUID())
                    ? NoticePacket.Kind.DEFEND : NoticePacket.Kind.ATTACK, point.getName(), bonus, 0));
            return;
        }
    }

    /** Whether the point is being fought over in the current mode (active sector only, current hill only). */
    private boolean isLivePoint(CapturePoint point) {
        return switch (mode) {
            case CONQUEST -> true;
            case BREAKTHROUGH -> currentSector() != null && currentSector().getPointNames().contains(point.getName());
            case KOTH -> point.getName().equals(kothHill);
            case TDM, SQUAD_DM -> false;
        };
    }

    private static boolean isInRadius(ServerPlayer player, CapturePoint point) {
        BlockPos pos = point.getPos();
        return player.level().dimension() == point.getDimension()
                && player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)
                <= (double) point.getRadius() * point.getRadius();
    }

    private PlayerScore scoreOf(UUID player) {
        return scores.computeIfAbsent(player, k -> new PlayerScore());
    }

    private PlayerScore lifetimeScoreOf(UUID player) {
        return lifetimeScores.computeIfAbsent(player, k -> new PlayerScore());
    }

    /** Weighted total: kills/assists/revives per the scoreboard config, deaths don't subtract. */
    public int totalScore(UUID player) {
        return weightedScore(scores.get(player));
    }

    /** Same weighting as {@link #totalScore}, but over the cross-round lifetime counters. */
    public int totalLifetimeScore(UUID player) {
        return weightedScore(lifetimeScores.get(player));
    }

    private static int weightedScore(@Nullable PlayerScore s) {
        if (s == null) {
            return 0;
        }
        return s.kills * Config.SCORE_PER_KILL.get()
                + s.assists * Config.SCORE_PER_ASSIST.get()
                + s.revives * Config.SCORE_PER_REVIVE.get()
                + s.captures * Config.SCORE_PER_CAPTURE.get()
                + s.objectiveKills * Config.SCORE_PER_OBJECTIVE_KILL.get();
    }

    /** This round's score minus whatever the player has already spent on call-ins this round. */
    public int availableScore(UUID player) {
        return totalScore(player) - scoreOf(player).spent;
    }

    // --- call-ins (scorestreak-style rewards: spend available score for an item) ---

    public Collection<CallIn> getCallIns() {
        return callIns.values();
    }

    @Nullable
    public CallIn getCallIn(String name) {
        return callIns.get(name);
    }

    /** Adds/replaces a named call-in. */
    public void addCallIn(String name, int scoreCost, ResourceLocation itemId, int count) {
        callIns.put(name, new CallIn(name, scoreCost, itemId, count));
        setDirty();
    }

    /** Adds/replaces a named UAV call-in (spyglass icon, radius 0 = whole dimension). */
    public void addUavCallIn(String name, int scoreCost, int seconds, int radius) {
        callIns.put(name, new CallIn(name, scoreCost, ResourceLocation.parse("minecraft:spyglass"), 1, seconds, radius));
        setDirty();
    }

    /** Removes a call-in. False if no call-in has that name. */
    public boolean removeCallIn(String name) {
        if (callIns.remove(name) == null) {
            return false;
        }
        setDirty();
        return true;
    }

    /** Outcome of a /conquest callin use attempt. */
    public enum UseCallInResult { OK, NOT_FOUND, NOT_ACTIVE, INSUFFICIENT_SCORE, UNKNOWN_ITEM, NOT_COMBATANT }

    /**
     * Spends {@link CallIn#getScoreCost()} from the player's {@link #availableScore} and gives
     * them the item (dropped at their feet if the inventory is full), if they have enough and a
     * round is running.
     */
    public UseCallInResult useCallIn(ServerPlayer player, String name) {
        if (state != RoundState.IN_PROGRESS) {
            return UseCallInResult.NOT_ACTIVE;
        }
        CallIn callIn = callIns.get(name);
        if (callIn == null) {
            return UseCallInResult.NOT_FOUND;
        }
        if (availableScore(player.getUUID()) < callIn.getScoreCost()) {
            return UseCallInResult.INSUFFICIENT_SCORE;
        }
        if (callIn.isUav()) {
            UUID id = player.getUUID();
            if (!teamOf(id).isCombatant() || (mode == GameMode.SQUAD_DM && sdmSquadOf(id) == null)) {
                return UseCallInResult.NOT_COMBATANT;
            }
            scoreOf(player.getUUID()).spent += callIn.getScoreCost();
            setDirty();
            startUav(player, callIn);
            return UseCallInResult.OK;
        }
        Item item = BuiltInRegistries.ITEM.get(callIn.getItemId());
        if (item == null) {
            return UseCallInResult.UNKNOWN_ITEM;
        }
        scoreOf(player.getUUID()).spent += callIn.getScoreCost();
        setDirty();
        ItemStack stack = new ItemStack(item, callIn.getCount());
        player.getInventory().add(stack);
        if (!stack.isEmpty()) {
            player.drop(stack, false);
        }
        return UseCallInResult.OK;
    }

    private void startUav(ServerPlayer player, CallIn callIn) {
        MinecraftServer server = player.server;
        int now = server.getTickCount();
        ActiveUav uav = new ActiveUav(player.getUUID(), player.getGameProfile().getName(), player.level().dimension(),
                player.blockPosition(), callIn.getUavRadius(), now + callIn.getUavSeconds() * 20, now,
                teamOf(player.getUUID()), sdmSquadOf(player.getUUID()));
        activeUavs.add(uav);
        Component started = Component.translatable("conquest.msg.uav_started", uav.ownerName, callIn.getUavSeconds());
        Component enemy = Component.translatable("conquest.msg.uav_enemy").withStyle(ChatFormatting.RED);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (onUavSide(uav, p.getUUID())) {
                p.sendSystemMessage(started);
            } else if (teamOf(p.getUUID()).isCombatant()) {
                p.sendSystemMessage(enemy);
            }
        }
        pulseUav(server, uav);
        uav.nextPulseTick = now + UAV_PULSE_TICKS;
    }

    /** Called every server tick: sweeps each running UAV every {@link #UAV_PULSE_TICKS} and drops expired ones. */
    public void tickUav(MinecraftServer server) {
        if (activeUavs.isEmpty()) {
            return;
        }
        if (state != RoundState.IN_PROGRESS) {
            activeUavs.clear();
            return;
        }
        int now = server.getTickCount();
        activeUavs.removeIf(u -> now >= u.endTick);
        for (ActiveUav uav : activeUavs) {
            if (now >= uav.nextPulseTick) {
                pulseUav(server, uav);
                uav.nextPulseTick = now + UAV_PULSE_TICKS;
            }
        }
    }

    /** {@link #sameSide} against the side the UAV's owner had at activation instead of their live one. */
    private boolean onUavSide(ActiveUav uav, UUID player) {
        if (mode == GameMode.SQUAD_DM) {
            return uav.ownerSquad != null && uav.ownerSquad.equals(sdmSquadOf(player));
        }
        return teamOf(player) == uav.ownerTeam;
    }

    /** Spots every valid enemy (same targets as {@code /conquest spot}) inside the UAV's reach for the owner's side. */
    private void pulseUav(MinecraftServer server, ActiveUav uav) {
        long r2 = (long) uav.radius * uav.radius;
        for (ServerPlayer target : server.getPlayerList().getPlayers()) {
            if (!target.isAlive() || !teamOf(target.getUUID()).isCombatant() || onUavSide(uav, target.getUUID())
                    || !target.level().dimension().equals(uav.dimension)
                    || (uav.radius > 0 && target.blockPosition().distSqr(uav.center) > r2)) {
                continue;
            }
            SpotPacket packet = new SpotPacket(target.getUUID(), target.getGameProfile().getName(),
                    uav.dimension.location(), target.blockPosition(), 50);
            for (ServerPlayer viewer : server.getPlayerList().getPlayers()) {
                if (onUavSide(uav, viewer.getUUID())) {
                    NetworkHandler.send(viewer, packet);
                }
            }
        }
    }

    // --- setup operations (commands) ---

    /**
     * Assigns the conquest team and mirrors it onto a dedicated vanilla
     * scoreboard team ("conquest_a"/"conquest_b": friendly fire off, colored
     * to match) so squadtp's requireSameTeam keeps squads confined to one
     * conquest side, and so team-colored nameplates/glow come for free. In Squad Deathmatch each
     * squad gets its own vanilla team ("conquest_sq<N>") instead, which keeps squadtp squads
     * confined to one squad number the same way. Joining team A/B while a Squad Deathmatch round is
     * starting or running puts the player on {@link Team#SQUAD} instead (see {@link #sdmAssignLateJoiner}).
     */
    public void joinTeam(ServerPlayer player, Team team) {
        boolean leaveSquad = true;
        if (team == Team.WAITING) {
            Squad squad = SquadManager.get(player.server).getSquadOf(player.getUUID());
            leaveSquad = squad == null || squad.isOpenJoin();
        }
        joinTeam(player, team, leaveSquad);
    }

    /**
     * {@code leaveSquad} is false for {@link #shuffleTeams} moving an invite-only squad's members
     * together onto the same new team — there every member ends up on the same team as their
     * squadmates, so there's no cross-team squad to break up, and {@link #leaveSquadIfAny} would
     * otherwise strip them out of the squad one by one as each member is processed. It's also
     * false when an invite-only squad member parks themselves on the non-combatant
     * {@link Team#WAITING} team: {@code waiting} can't revive/teleport/fight anyone, so there's no
     * cross-team-squad exploit to guard against, and disbanding them out just to let them rejoin
     * later is needless churn.
     */
    private void joinTeam(ServerPlayer player, Team team, boolean leaveSquad) {
        if (mode == GameMode.SQUAD_DM && (state == RoundState.STARTING || state == RoundState.IN_PROGRESS)
                && (team == Team.A || team == Team.B)) {
            team = Team.SQUAD;
        }
        Team previous = playerTeams.put(player.getUUID(), team);
        setDirty();
        syncVanillaTeam(player, team);
        if (previous != team) {
            applyMaxHealth(player, team);
            if (leaveSquad) {
                leaveSquadIfAny(player);
            }
            if (team == Team.RANGE) {
                teleportIntoRange(player);
            }
            if (team == Team.SPECTATOR) {
                player.setGameMode(GameType.SPECTATOR);
            } else if (previous == Team.SPECTATOR) {
                player.setGameMode(GameType.SURVIVAL);
            }
            if (team == Team.WAITING) {
                // Settle classloadout's team kit first: left to its own once-a-second check, leaving a
                // kit team re-equips the personal loadout after this clear.
                ClassLoadoutCompat.syncTeamKit(player);
                player.getInventory().clearContent();
            }
            if (team.isCombatant() && state == RoundState.IN_PROGRESS) {
                teleportToCombatSpawn(player, team);
                ClassLoadoutCompat.equip(player);
            }
        }
        sdmAssignLateJoiner(player);
    }

    /**
     * Back to no team ({@link Team#NEUTRAL}): drops the conquest vanilla team, the Squad Deathmatch
     * number and the squadtp squad, and undoes the team's max health and spectator mode. Inventory
     * and position are left alone. False if they weren't on a team.
     */
    public boolean leaveTeam(ServerPlayer player) {
        Team previous = playerTeams.remove(player.getUUID());
        if (previous == null) {
            return false;
        }
        sdmSquadOf.remove(player.getUUID());
        setDirty();
        Scoreboard scoreboard = player.server.getScoreboard();
        String playerName = player.getGameProfile().getName();
        PlayerTeam current = scoreboard.getPlayersTeam(playerName);
        if (current != null && isConquestTeam(current)) {
            scoreboard.removePlayerFromTeam(playerName, current);
        }
        applyMaxHealth(player, Team.NEUTRAL);
        leaveSquadIfAny(player);
        if (previous == Team.SPECTATOR) {
            player.setGameMode(GameType.SURVIVAL);
        }
        return true;
    }

    /**
     * Removes the player from their current squadtp squad, if any. squadtp's
     * {@code requireSameTeam} only gates squad join/creation, not later conquest
     * team switches, so without this a player who solo-switches conquest teams
     * (e.g. {@code /conquest team join}, outside of {@link #shuffleTeams}) stays
     * squadmates with their old team — letting AED revives and other squad
     * features (teleport, etc.) cross the team boundary.
     */
    private static void leaveSquadIfAny(ServerPlayer player) {
        MinecraftServer server = player.server;
        SquadManager squadManager = SquadManager.get(server);
        Squad squad = squadManager.getSquadOf(player.getUUID());
        if (squad != null) {
            squadManager.removeMember(server, squad, player.getUUID());
        }
    }

    /**
     * Sets max health to {@code maxHealth} (config) for combatants and the training range (so its
     * practice fights match the real time-to-kill), or back to vanilla default
     * otherwise, and heals to the new max. Called on team join (only when the team actually
     * changes, so repeatedly rejoining the same team can't be used to spam-heal), again for
     * every combatant at round start (so it always reflects the current config, even for players
     * who joined their team before the config was last changed), and on every respawn (since a
     * respawned player entity otherwise resets to vanilla's default max health).
     */
    private static void applyMaxHealth(ServerPlayer player, Team team) {
        AttributeInstance attribute = player.getAttribute(Attributes.MAX_HEALTH);
        if (attribute == null) {
            return;
        }
        double target = team.isCombatant() || team == Team.RANGE ? Config.MAX_HEALTH.get() : Attributes.MAX_HEALTH.value().getDefaultValue();
        attribute.setBaseValue(target);
        player.setHealth((float) target);
    }

    /**
     * Randomly splits every online player who isn't on the admin or spectator team into Team A /
     * Team B as evenly as possible (this pulls in training-range and waiting-room players too,
     * putting them into the actual match). Invite-only squads (see {@code Squad#isOpenJoin}) are
     * kept intact and moved onto the same new team together as a single unit, since their
     * membership was deliberately curated rather than randomly formed. Everyone else (squadless
     * players, and members of an open-join squad) is shuffled individually: their old squad, if
     * any, is disbanded first, and fresh same-team squads are formed afterward (chunked to
     * squadtp's maxSquadSize) so nobody needs to manually reform. Returns the number of players
     * reassigned.
     *
     * <p>Headcount is balanced first (never differ by more than one unit - team size matters more
     * for a Conquest match than skill does); only when headcount is already even does each team's
     * running average player rating (see {@link #personalRating}) break the tie, sending the next
     * unit to whichever team is currently weaker. A rating is the lifetime K/D plus a win-rate
     * term, {@code shuffleWinRateWeight * (winRate - 0.5) * 2}, where winRate is Laplace-smoothed
     * ({@code (wins + 1) / (wins + losses + 2)}) so players with no history get no adjustment.
     * Locked units and free players are each processed in descending-rating order (after the
     * existing random shuffle, so equal-rating ties - very common, e.g. everyone new - still
     * break randomly) so the strongest units get first pick of which team needs them most.
     */
    public int shuffleTeams(MinecraftServer server) {
        List<ServerPlayer> players = eligiblePlayers(server);
        SquadManager squadManager = SquadManager.get(server);

        // First pass: every invite-only squad becomes one unit, claiming all its eligible members.
        List<List<ServerPlayer>> lockedUnits = inviteOnlyUnits(server, squadManager, players);
        Set<ServerPlayer> lockedPlayers = new HashSet<>();
        lockedUnits.forEach(lockedPlayers::addAll);

        // Second pass: everyone not claimed by a locked unit shuffles individually as before.
        List<ServerPlayer> freePlayers = new ArrayList<>();
        for (ServerPlayer player : players) {
            if (!lockedPlayers.contains(player)) {
                freePlayers.add(player);
            }
        }
        Collections.shuffle(lockedUnits);
        Collections.shuffle(freePlayers);
        // Stable sort: among equal-rating units, the shuffle above still decides the order.
        lockedUnits.sort(Comparator.comparingDouble(this::averageRating).reversed());
        freePlayers.sort(Comparator.comparingDouble((ServerPlayer p) -> personalRating(p.getUUID())).reversed());

        disbandSquadsOf(server, squadManager, freePlayers);

        int countA = 0;
        int countB = 0;
        double ratingSumA = 0;
        double ratingSumB = 0;
        for (List<ServerPlayer> unit : lockedUnits) {
            Team team = pickBalancedTeam(countA, countB, ratingSumA, ratingSumB);
            for (ServerPlayer player : unit) {
                joinTeam(player, team, false);
            }
            double unitRatingSum = unit.stream().mapToDouble(p -> personalRating(p.getUUID())).sum();
            if (team == Team.A) {
                countA += unit.size();
                ratingSumA += unitRatingSum;
            } else {
                countB += unit.size();
                ratingSumB += unitRatingSum;
            }
        }

        List<ServerPlayer> teamA = new ArrayList<>();
        List<ServerPlayer> teamB = new ArrayList<>();
        for (ServerPlayer player : freePlayers) {
            Team team = pickBalancedTeam(countA, countB, ratingSumA, ratingSumB);
            joinTeam(player, team);
            (team == Team.A ? teamA : teamB).add(player);
            double rating = personalRating(player.getUUID());
            if (team == Team.A) {
                countA++;
                ratingSumA += rating;
            } else {
                countB++;
                ratingSumB += rating;
            }
        }

        formSquads(server, squadManager, teamA);
        formSquads(server, squadManager, teamB);
        return players.size();
    }

    /** Every online player who isn't on the admin or spectator team: who {@link #shuffleTeams} and Squad Deathmatch's start put into the match. */
    private List<ServerPlayer> eligiblePlayers(MinecraftServer server) {
        List<ServerPlayer> players = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Team current = teamOf(player.getUUID());
            if (current != Team.ADMIN && current != Team.SPECTATOR) {
                players.add(player);
            }
        }
        return players;
    }

    /** Each invite-only squad among {@code players} as one unit of its eligible online members. */
    private static List<List<ServerPlayer>> inviteOnlyUnits(MinecraftServer server, SquadManager squadManager,
                                                            List<ServerPlayer> players) {
        Set<ServerPlayer> eligible = new HashSet<>(players);
        List<List<ServerPlayer>> units = new ArrayList<>();
        Set<UUID> seenSquads = new HashSet<>();
        for (ServerPlayer player : players) {
            Squad squad = squadManager.getSquadOf(player.getUUID());
            if (squad == null || squad.isOpenJoin() || !seenSquads.add(squad.getId())) {
                continue;
            }
            List<ServerPlayer> unit = new ArrayList<>();
            for (UUID memberId : squad.getMembers().keySet()) {
                ServerPlayer member = server.getPlayerList().getPlayer(memberId);
                if (member != null && eligible.contains(member)) {
                    unit.add(member);
                }
            }
            units.add(unit);
        }
        return units;
    }

    /** See {@link #shuffleTeams}'s doc for the balancing rule this implements. */
    private static Team pickBalancedTeam(int countA, int countB, double ratingSumA, double ratingSumB) {
        if (countA != countB) {
            return countA < countB ? Team.A : Team.B;
        }
        double avgA = countA == 0 ? 0 : ratingSumA / countA;
        double avgB = countB == 0 ? 0 : ratingSumB / countB;
        return avgA <= avgB ? Team.A : Team.B;
    }

    /**
     * A player's shuffle rating: lifetime K/D (0 if no recorded score yet) plus
     * {@code shuffleWinRateWeight * (winRate - 0.5) * 2}, with winRate Laplace-smoothed so a player
     * with no wins or losses sits at 0.5 and gets no adjustment.
     */
    private double personalRating(UUID player) {
        PlayerScore s = lifetimeScores.get(player);
        if (s == null) {
            return 0.0;
        }
        double kd = (double) s.kills / Math.max(1, s.deaths);
        double winRate = (s.wins + 1.0) / (s.wins + s.losses + 2.0);
        return kd + Config.SHUFFLE_WIN_RATE_WEIGHT.get() * (winRate - 0.5) * 2;
    }

    private double averageRating(List<ServerPlayer> unit) {
        return unit.stream().mapToDouble(p -> personalRating(p.getUUID())).average().orElse(0.0);
    }

    private static void disbandSquadsOf(MinecraftServer server, SquadManager squadManager, List<ServerPlayer> players) {
        Set<Squad> squads = new HashSet<>();
        for (ServerPlayer player : players) {
            Squad squad = squadManager.getSquadOf(player.getUUID());
            if (squad != null) {
                squads.add(squad);
            }
        }
        for (Squad squad : squads) {
            squadManager.disband(server, squad);
        }
    }

    /** Groups same-team players into new squads of at most squadtp's maxSquadSize; lone leftovers stay squadless. */
    private static void formSquads(MinecraftServer server, SquadManager squadManager, List<ServerPlayer> teamPlayers) {
        formSquads(server, squadManager, teamPlayers, uk.iwaservice.squadtp.Config.MAX_SQUAD_SIZE.get());
    }

    /** As above, but chunked to an explicit {@code maxSize} (Squad Deathmatch passes each squad's own size). */
    private static void formSquads(MinecraftServer server, SquadManager squadManager, List<ServerPlayer> teamPlayers,
                                   int maxSize) {
        for (int i = 0; i < teamPlayers.size(); i += maxSize) {
            List<ServerPlayer> chunk = teamPlayers.subList(i, Math.min(i + maxSize, teamPlayers.size()));
            if (chunk.size() < 2) {
                continue;
            }
            Squad squad = squadManager.create(chunk.get(0));
            for (int j = 1; j < chunk.size(); j++) {
                squadManager.join(server, squad, chunk.get(j));
            }
        }
    }

    private void syncVanillaTeam(ServerPlayer player, Team team) {
        Scoreboard scoreboard = player.server.getScoreboard();
        String playerName = player.getGameProfile().getName();
        Integer squad = team == Team.SQUAD ? sdmSquadOf.get(player.getUUID()) : null;
        String targetName = squad != null ? "conquest_sq" + squad : vanillaTeamName(team);

        PlayerTeam current = scoreboard.getPlayersTeam(playerName);
        if (current != null && isConquestTeam(current) && !current.getName().equals(targetName)) {
            scoreboard.removePlayerFromTeam(playerName, current);
        }

        PlayerTeam target = scoreboard.getPlayerTeam(targetName);
        if (target == null) {
            target = scoreboard.addPlayerTeam(targetName);
            target.setColor(squad != null ? Team.sdmSquadColor(squad) : team.color());
        }
        // Every time, not just on creation: the team persists in scoreboard.dat, so a leftover
        // `/team modify ... friendlyFire true` would otherwise keep friendly fire on for good.
        if (target.isAllowFriendlyFire()) {
            target.setAllowFriendlyFire(false); // each set broadcasts a team update packet
        }
        scoreboard.addPlayerToTeam(playerName, target);
    }

    private static boolean isConquestTeam(PlayerTeam team) {
        return team.getName().startsWith("conquest_sq") || team.getName().equals(vanillaTeamName(Team.A)) || team.getName().equals(vanillaTeamName(Team.B))
                || team.getName().equals(vanillaTeamName(Team.ADMIN)) || team.getName().equals(vanillaTeamName(Team.RANGE))
                || team.getName().equals(vanillaTeamName(Team.SPECTATOR)) || team.getName().equals(vanillaTeamName(Team.WAITING));
    }

    private static String vanillaTeamName(Team team) {
        return "conquest_" + team.key();
    }

    /** Adds a new point, or relocates/resizes an existing one with the same name. */
    public void setPoint(ServerLevel level, String name, BlockPos pos, int radius) {
        CapturePoint existing = points.get(name);
        if (existing != null) {
            ServerLevel oldLevel = level.getServer().getLevel(existing.getDimension());
            if (oldLevel != null) {
                FlagPole.remove(oldLevel, existing);
            }
        }
        CapturePoint point = new CapturePoint(name, level.dimension(), pos, radius);
        points.put(name, point);
        FlagPole.build(level, point);
        setDirty();
    }

    /** Removes a point and clears its flag blocks. False if no point has that name. */
    public boolean removePoint(MinecraftServer server, String name) {
        CapturePoint point = points.remove(name);
        if (point == null) {
            return false;
        }
        ServerLevel level = server.getLevel(point.getDimension());
        if (level != null) {
            FlagPole.remove(level, point);
        }
        for (Sector sector : sectors.values()) {
            sector.getPointNames().remove(name);
        }
        setDirty();
        return true;
    }

    public void setSpawn(ServerLevel level, Team team, BlockPos pos) {
        if (team == Team.A) {
            spawnADim = level.dimension();
            spawnAPos = pos.immutable();
        } else if (team == Team.B) {
            spawnBDim = level.dimension();
            spawnBPos = pos.immutable();
        }
        setDirty();
    }

    /** Sets the team's second spawn (teleport-only respawn choice; no round-start auto-teleport). */
    public void setSpawn2(ServerLevel level, Team team, BlockPos pos) {
        if (team == Team.A) {
            spawnA2Dim = level.dimension();
            spawnA2Pos = pos.immutable();
        } else if (team == Team.B) {
            spawnB2Dim = level.dimension();
            spawnB2Pos = pos.immutable();
        }
        setDirty();
    }

    @Nullable
    public ResourceKey<Level> getSpawn2Dim(Team team) {
        return team == Team.A ? spawnA2Dim : team == Team.B ? spawnB2Dim : null;
    }

    @Nullable
    public BlockPos getSpawn2Pos(Team team) {
        return team == Team.A ? spawnA2Pos : team == Team.B ? spawnB2Pos : null;
    }

    /**
     * Teleports the player to their team's second spawn, if set. False (no-op) otherwise. Called
     * from {@link ConquestRespawnChoiceProvider#onChosen} when the player picks this option in
     * squadtp's respawn chooser.
     */
    boolean teleportToSpawn2(ServerPlayer player, Team team) {
        ResourceKey<Level> dim = getSpawn2Dim(team);
        BlockPos pos = getSpawn2Pos(team);
        if (dim == null || pos == null) {
            return false;
        }
        ServerLevel level = player.server.getLevel(dim);
        if (level == null) {
            return false;
        }
        BlockPos safe = TeleportHelper.findSafeSpot(level, pos);
        player.teleportTo(level, safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5,
                Set.of(), player.getYRot(), player.getXRot());
        return true;
    }

    public void setGatherPoint(ServerLevel level, BlockPos pos) {
        gatherDim = level.dimension();
        gatherPos = pos.immutable();
        setDirty();
    }

    /** Clears the round-end gather point. False if none was set. */
    public boolean removeGatherPoint() {
        if (gatherDim == null && gatherPos == null) {
            return false;
        }
        gatherDim = null;
        gatherPos = null;
        setDirty();
        return true;
    }

    @Nullable
    public ResourceKey<Level> getGatherDim() {
        return gatherDim;
    }

    @Nullable
    public BlockPos getGatherPos() {
        return gatherPos;
    }

    // --- home zones (per-team territory; the opposing team is executed after lingering too long) ---

    /** Defines/relocates {@code team}'s home zone as the box between two corners. */
    public void setZone(ServerLevel level, Team team, BlockPos pos1, BlockPos pos2) {
        if (team == Team.A) {
            zoneADim = level.dimension();
            zoneAPos1 = pos1.immutable();
            zoneAPos2 = pos2.immutable();
        } else if (team == Team.B) {
            zoneBDim = level.dimension();
            zoneBPos1 = pos1.immutable();
            zoneBPos2 = pos2.immutable();
        }
        setDirty();
    }

    /**
     * Sets one corner of {@code team}'s home zone to the given position, leaving the other
     * corner untouched (the zone only becomes active once both are set). If the zone already had
     * a corner in a different dimension, both corners are reset first — a box can't span
     * dimensions, so switching dimension starts the zone over rather than silently corrupting it.
     */
    public void setZoneCorner(ServerLevel level, Team team, boolean corner1, BlockPos pos) {
        ResourceKey<Level> dim = level.dimension();
        if (team == Team.A) {
            if (zoneADim != null && !zoneADim.equals(dim)) {
                zoneAPos1 = null;
                zoneAPos2 = null;
            }
            zoneADim = dim;
            if (corner1) {
                zoneAPos1 = pos.immutable();
            } else {
                zoneAPos2 = pos.immutable();
            }
        } else if (team == Team.B) {
            if (zoneBDim != null && !zoneBDim.equals(dim)) {
                zoneBPos1 = null;
                zoneBPos2 = null;
            }
            zoneBDim = dim;
            if (corner1) {
                zoneBPos1 = pos.immutable();
            } else {
                zoneBPos2 = pos.immutable();
            }
        }
        setDirty();
    }

    /** Clears a team's home zone. False if neither corner was set. */
    public boolean removeZone(Team team) {
        if (team == Team.A) {
            if (zoneAPos1 == null && zoneAPos2 == null) {
                return false;
            }
            zoneADim = null;
            zoneAPos1 = null;
            zoneAPos2 = null;
        } else if (team == Team.B) {
            if (zoneBPos1 == null && zoneBPos2 == null) {
                return false;
            }
            zoneBDim = null;
            zoneBPos1 = null;
            zoneBPos2 = null;
        } else {
            return false;
        }
        setDirty();
        return true;
    }

    @Nullable
    public ResourceKey<Level> getZoneDim(Team team) {
        return team == Team.A ? zoneADim : team == Team.B ? zoneBDim : null;
    }

    /** Lower corner of the zone's box (min of each axis across both corners); null unless both corners are set. */
    @Nullable
    public BlockPos getZoneMin(Team team) {
        BlockPos[] bounds = zoneBounds(team);
        return bounds == null ? null : bounds[0];
    }

    /** Upper corner of the zone's box; null unless both corners are set. */
    @Nullable
    public BlockPos getZoneMax(Team team) {
        BlockPos[] bounds = zoneBounds(team);
        return bounds == null ? null : bounds[1];
    }

    @Nullable
    private BlockPos[] zoneBounds(Team team) {
        BlockPos p1 = team == Team.A ? zoneAPos1 : team == Team.B ? zoneBPos1 : null;
        BlockPos p2 = team == Team.A ? zoneAPos2 : team == Team.B ? zoneBPos2 : null;
        if (p1 == null || p2 == null) {
            return null;
        }
        BlockPos min = new BlockPos(Math.min(p1.getX(), p2.getX()), Math.min(p1.getY(), p2.getY()), Math.min(p1.getZ(), p2.getZ()));
        BlockPos max = new BlockPos(Math.max(p1.getX(), p2.getX()), Math.max(p1.getY(), p2.getY()), Math.max(p1.getZ(), p2.getZ()));
        return new BlockPos[]{min, max};
    }

    /**
     * Once per second while a round is running: any player from the opposing team standing
     * inside a home zone accrues intrusion time (reset to 0 the instant they step out) and is
     * executed once it reaches {@code homeZoneKillSeconds}, with an action-bar countdown warning
     * every second before that. Independent of game mode.
     */
    private void tickHomeZones(MinecraftServer server) {
        checkZoneIntrusion(server, Team.A, zoneADim, getZoneMin(Team.A), getZoneMax(Team.A), "home-a", null);
        checkZoneIntrusion(server, Team.B, zoneBDim, getZoneMin(Team.B), getZoneMax(Team.B), "home-b", null);
    }

    /**
     * {@code zoneKey} scopes {@link #zoneIntrusionSeconds} to this specific zone - see that field's javadoc for why.
     * Players inside {@code front}'s combat area are never intruders, so an overlap with the active sector is safe
     * ({@code null} = no such exemption).
     */
    private void checkZoneIntrusion(MinecraftServer server, Team owner, @Nullable ResourceKey<Level> dim,
                                     @Nullable BlockPos min, @Nullable BlockPos max, String zoneKey, @Nullable Sector front) {
        if (dim == null || min == null || max == null) {
            return;
        }
        Team intruderTeam = owner.opponent();
        int killSeconds = Config.HOME_ZONE_KILL_SECONDS.get();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID uuid = player.getUUID();
            ZoneIntrusionKey key = new ZoneIntrusionKey(uuid, zoneKey);
            boolean inside = teamOf(uuid) == intruderTeam && player.isAlive() && isInside(player, dim, min, max)
                    && !isInCombatArea(player, front);
            if (!inside) {
                zoneIntrusionSeconds.remove(key);
                continue;
            }
            int seconds = zoneIntrusionSeconds.merge(key, 1, Integer::sum);
            int remaining = killSeconds - seconds;
            if (remaining <= 0) {
                zoneIntrusionSeconds.remove(key);
                player.hurt(player.damageSources().genericKill(), Float.MAX_VALUE);
            } else {
                NetworkHandler.send(player, new NoticePacket(NoticePacket.Kind.DANGER_ZONE, "", remaining, 0));
            }
        }
    }

    /**
     * During the pre-round countdown ({@code startCountdownSeconds}), teleports any combatant
     * caught outside their own team's home zone back to their spawn — a soft "you can't leave
     * yet" barrier so teams can't rush out during preparation. No-op for a team with no home zone
     * set (the restriction is opt-in, same as the zone's execution behavior during the round).
     */
    private void confineToHomeZones(MinecraftServer server) {
        confineToHomeZone(server, Team.A, zoneADim, getZoneMin(Team.A), getZoneMax(Team.A));
        confineToHomeZone(server, Team.B, zoneBDim, getZoneMin(Team.B), getZoneMax(Team.B));
    }

    private void confineToHomeZone(MinecraftServer server, Team team, @Nullable ResourceKey<Level> dim,
                                    @Nullable BlockPos min, @Nullable BlockPos max) {
        if (dim == null || min == null || max == null) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (teamOf(player.getUUID()) != team || !player.isAlive()) {
                continue;
            }
            boolean inside = player.level().dimension() == dim && containsPos(min, max, player.blockPosition());
            if (!inside) {
                teleportToRoleSpawn(player, team);
                player.displayClientMessage(Component.translatable("conquest.msg.starting_zone_warning")
                        .withStyle(ChatFormatting.RED), true);
            }
        }
    }

    // --- battlefield boundary (single global box; outside it too long = executed) ---

    /**
     * Defines/relocates the battlefield boundary as the box between two corners, and immediately
     * captures its current contents as the clean state {@code /conquest boundary restore} pastes
     * back — same rule as the training range's {@link #setRange}, so the restore always reverts to
     * the terrain as it was when the boundary was defined, not to whatever state the last round
     * happened to leave it in.
     */
    public void setBoundary(ServerLevel level, BlockPos pos1, BlockPos pos2) {
        boundaryDim = level.dimension();
        boundaryPos1 = pos1.immutable();
        boundaryPos2 = pos2.immutable();
        setDirty();
        if (!hasTerrainArea()) {
            captureTerrainSnapshot(level.getServer());
        }
    }

    /**
     * Sets one corner of the boundary to the given position, leaving the other corner untouched
     * (the boundary only becomes active, and gets a fresh snapshot, once both are set). Switching
     * dimension resets both corners first, same rule as the home zone's corner1/corner2.
     */
    public void setBoundaryCorner(ServerLevel level, boolean corner1, BlockPos pos) {
        ResourceKey<Level> dim = level.dimension();
        if (boundaryDim != null && !boundaryDim.equals(dim)) {
            boundaryPos1 = null;
            boundaryPos2 = null;
        }
        boundaryDim = dim;
        if (corner1) {
            boundaryPos1 = pos.immutable();
        } else {
            boundaryPos2 = pos.immutable();
        }
        setDirty();
        if (boundaryPos1 != null && boundaryPos2 != null && !hasTerrainArea()) {
            captureTerrainSnapshot(level.getServer());
        }
    }

    /** Clears the battlefield boundary. False if neither corner was set. */
    public boolean removeBoundary() {
        if (boundaryPos1 == null && boundaryPos2 == null) {
            return false;
        }
        boundaryDim = null;
        boundaryPos1 = null;
        boundaryPos2 = null;
        setDirty();
        return true;
    }

    @Nullable
    public ResourceKey<Level> getBoundaryDim() {
        return boundaryDim;
    }

    /** Lower corner of the boundary's box; null unless both corners are set. */
    @Nullable
    public BlockPos getBoundaryMin() {
        BlockPos[] bounds = boundaryBounds();
        return bounds == null ? null : bounds[0];
    }

    /** Upper corner of the boundary's box; null unless both corners are set. */
    @Nullable
    public BlockPos getBoundaryMax() {
        BlockPos[] bounds = boundaryBounds();
        return bounds == null ? null : bounds[1];
    }

    @Nullable
    private BlockPos[] boundaryBounds() {
        if (boundaryPos1 == null || boundaryPos2 == null) {
            return null;
        }
        BlockPos min = new BlockPos(Math.min(boundaryPos1.getX(), boundaryPos2.getX()), Math.min(boundaryPos1.getY(), boundaryPos2.getY()), Math.min(boundaryPos1.getZ(), boundaryPos2.getZ()));
        BlockPos max = new BlockPos(Math.max(boundaryPos1.getX(), boundaryPos2.getX()), Math.max(boundaryPos1.getY(), boundaryPos2.getY()), Math.max(boundaryPos1.getZ(), boundaryPos2.getZ()));
        return new BlockPos[]{min, max};
    }

    // --- terrain preservation area (optional box overriding the snapshot region) ---

    /** Defines the terrain area as the box between two corners and re-captures the snapshot. */
    public void setTerrain(ServerLevel level, BlockPos pos1, BlockPos pos2) {
        terrainDim = level.dimension();
        terrainPos1 = pos1.immutable();
        terrainPos2 = pos2.immutable();
        setDirty();
        captureTerrainSnapshot(level.getServer());
    }

    /** One corner of the terrain area; active (and snapshotted) once both are set. Dimension switch resets both. */
    public void setTerrainCorner(ServerLevel level, boolean corner1, BlockPos pos) {
        ResourceKey<Level> dim = level.dimension();
        if (terrainDim != null && !terrainDim.equals(dim)) {
            terrainPos1 = null;
            terrainPos2 = null;
        }
        terrainDim = dim;
        if (corner1) {
            terrainPos1 = pos.immutable();
        } else {
            terrainPos2 = pos.immutable();
        }
        setDirty();
        if (terrainPos1 != null && terrainPos2 != null) {
            captureTerrainSnapshot(level.getServer());
        }
    }

    /** Clears the terrain area (snapshot falls back to boundary/sectors, so it is re-captured). False if neither corner was set. */
    public boolean removeTerrain(MinecraftServer server) {
        if (terrainPos1 == null && terrainPos2 == null) {
            return false;
        }
        terrainDim = null;
        terrainPos1 = null;
        terrainPos2 = null;
        setDirty();
        captureTerrainSnapshot(server);
        return true;
    }

    @Nullable
    public ResourceKey<Level> getTerrainDim() {
        return terrainDim;
    }

    /** Lower corner of the terrain area's box; null unless both corners are set. */
    @Nullable
    public BlockPos getTerrainMin() {
        BlockPos[] bounds = terrainBounds();
        return bounds == null ? null : bounds[0];
    }

    /** Upper corner of the terrain area's box; null unless both corners are set. */
    @Nullable
    public BlockPos getTerrainMax() {
        BlockPos[] bounds = terrainBounds();
        return bounds == null ? null : bounds[1];
    }

    private boolean hasTerrainArea() {
        return terrainDim != null && terrainPos1 != null && terrainPos2 != null;
    }

    @Nullable
    private BlockPos[] terrainBounds() {
        if (terrainPos1 == null || terrainPos2 == null) {
            return null;
        }
        BlockPos min = new BlockPos(Math.min(terrainPos1.getX(), terrainPos2.getX()), Math.min(terrainPos1.getY(), terrainPos2.getY()), Math.min(terrainPos1.getZ(), terrainPos2.getZ()));
        BlockPos max = new BlockPos(Math.max(terrainPos1.getX(), terrainPos2.getX()), Math.max(terrainPos1.getY(), terrainPos2.getY()), Math.max(terrainPos1.getZ(), terrainPos2.getZ()));
        return new BlockPos[]{min, max};
    }

    // --- training range (single global box; independent of round/match state) ---

    /**
     * Defines/relocates the training range as the box between two corners, and immediately
     * captures its current contents as the clean state every automatic reset pastes back (see
     * {@link #tickRange}).
     */
    public void setRange(ServerLevel level, BlockPos pos1, BlockPos pos2) {
        rangeDim = level.dimension();
        rangePos1 = pos1.immutable();
        rangePos2 = pos2.immutable();
        setDirty();
        captureRangeSnapshot(level.getServer());
    }

    /**
     * Sets one corner of the range to the given position, leaving the other corner untouched (the
     * range only becomes active, and gets a fresh snapshot, once both are set). Switching
     * dimension resets both corners first, same rule as the battlefield boundary's corner1/corner2.
     */
    public void setRangeCorner(ServerLevel level, boolean corner1, BlockPos pos) {
        ResourceKey<Level> dim = level.dimension();
        if (rangeDim != null && !rangeDim.equals(dim)) {
            rangePos1 = null;
            rangePos2 = null;
        }
        rangeDim = dim;
        if (corner1) {
            rangePos1 = pos.immutable();
        } else {
            rangePos2 = pos.immutable();
        }
        setDirty();
        if (rangePos1 != null && rangePos2 != null) {
            captureRangeSnapshot(level.getServer());
        }
    }

    /** Clears the training range and its snapshot. False if neither corner was set. */
    public boolean removeRange() {
        if (rangePos1 == null && rangePos2 == null) {
            return false;
        }
        rangeDim = null;
        rangePos1 = null;
        rangePos2 = null;
        rangeSnapshot = null;
        rangeSnapshotDim = null;
        rangeSnapshotOrigin = null;
        setDirty();
        return true;
    }

    /** Sets an explicit spawn point for the range, overriding the default box-center teleport. */
    public void setRangeSpawn(ServerLevel level, BlockPos pos) {
        rangeSpawnDim = level.dimension();
        rangeSpawnPos = pos.immutable();
        setDirty();
    }

    /** Clears the explicit range spawn point (falls back to the box center). False if none was set. */
    public boolean removeRangeSpawn() {
        if (rangeSpawnPos == null) {
            return false;
        }
        rangeSpawnDim = null;
        rangeSpawnPos = null;
        setDirty();
        return true;
    }

    @Nullable
    public ResourceKey<Level> getRangeSpawnDim() {
        return rangeSpawnDim;
    }

    @Nullable
    public BlockPos getRangeSpawnPos() {
        return rangeSpawnPos;
    }

    @Nullable
    public ResourceKey<Level> getRangeDim() {
        return rangeDim;
    }

    /** Lower corner of the range's box; null unless both corners are set. */
    @Nullable
    public BlockPos getRangeMin() {
        BlockPos[] bounds = rangeBounds();
        return bounds == null ? null : bounds[0];
    }

    /** Upper corner of the range's box; null unless both corners are set. */
    @Nullable
    public BlockPos getRangeMax() {
        BlockPos[] bounds = rangeBounds();
        return bounds == null ? null : bounds[1];
    }

    public int getRangeResetSecondsRemaining() {
        return rangeResetSecondsRemaining;
    }

    @Nullable
    private BlockPos[] rangeBounds() {
        if (rangePos1 == null || rangePos2 == null) {
            return null;
        }
        BlockPos min = new BlockPos(Math.min(rangePos1.getX(), rangePos2.getX()), Math.min(rangePos1.getY(), rangePos2.getY()), Math.min(rangePos1.getZ(), rangePos2.getZ()));
        BlockPos max = new BlockPos(Math.max(rangePos1.getX(), rangePos2.getX()), Math.max(rangePos1.getY(), rangePos2.getY()), Math.max(rangePos1.getZ(), rangePos2.getZ()));
        return new BlockPos[]{min, max};
    }

    /** Takes a whole-region snapshot of the current range area, for {@link #restoreRangeSnapshot} to paste back. */
    private void captureRangeSnapshot(MinecraftServer server) {
        BlockPos min = getRangeMin();
        BlockPos max = getRangeMax();
        if (rangeDim == null || min == null || max == null) {
            return;
        }
        ServerLevel level = server.getLevel(rangeDim);
        if (level == null) {
            return;
        }
        Vec3i size = new Vec3i(max.getX() - min.getX() + 1, max.getY() - min.getY() + 1, max.getZ() - min.getZ() + 1);
        StructureTemplate template = new StructureTemplate();
        template.fillFromWorld(level, min, size, false, null);
        rangeSnapshot = template;
        rangeSnapshotDim = rangeDim;
        rangeSnapshotOrigin = min.immutable();
    }

    /**
     * Pastes back the range's clean-state snapshot and teleports/heals every online range-team
     * player back into the area. False (no-op) if no snapshot is held — e.g. no range area set,
     * or the snapshot was lost to a server restart (it isn't persisted; {@link #tickRange}
     * re-captures one automatically once the area is set again).
     */
    private boolean restoreRangeSnapshot(MinecraftServer server) {
        if (rangeSnapshot == null || rangeSnapshotDim == null || rangeSnapshotOrigin == null) {
            return false;
        }
        ServerLevel level = server.getLevel(rangeSnapshotDim);
        if (level != null) {
            rangeSnapshot.placeInWorld(level, rangeSnapshotOrigin, rangeSnapshotOrigin,
                    new StructurePlaceSettings().setIgnoreEntities(true).setKnownShape(true), level.getRandom(), 3);
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (teamOf(player.getUUID()) == Team.RANGE) {
                teleportIntoRange(player);
                player.setHealth(player.getMaxHealth());
            }
        }
        return true;
    }

    /**
     * OP escape hatch (`/conquest range reset`) to trigger the automatic reset early. Broadcasts a
     * warning immediately, then actually pastes back the terrain (and teleports/heals whoever's in
     * the range) {@code terrainRestoreDelaySeconds} later — see {@link #tickRange}. False if no
     * snapshot is held.
     */
    public boolean resetRangeNow(MinecraftServer server) {
        if (rangeSnapshot == null || rangeSnapshotDim == null || rangeSnapshotOrigin == null) {
            return false;
        }
        pendingRangeResetSeconds = Config.TERRAIN_RESTORE_DELAY_SECONDS.get();
        if (pendingRangeResetSeconds <= 0) {
            restoreRangeSnapshot(server);
            rangeResetSecondsRemaining = Config.RANGE_RESET_INTERVAL_SECONDS.get();
        } else {
            broadcast(server, Component.translatable("conquest.msg.range_reset_warning", pendingRangeResetSeconds)
                    .withStyle(ChatFormatting.YELLOW));
        }
        return true;
    }

    /**
     * Teleports a player into the training range: the explicit spawn point
     * ({@link #setRangeSpawn}) if one is set, otherwise a safe spot at the middle of the range
     * area. No-op if neither is available. Also equips their classloadout, if any (see
     * {@link ClassLoadoutCompat}) — every call site here is a direct teleport of an already-alive
     * player (join, respawn-into-range, periodic/manual reset), none of which fire classloadout's
     * own on-death-respawn auto-equip hook, same reasoning as {@link #teleportToSpawns}.
     */
    void teleportIntoRange(ServerPlayer player) {
        ResourceKey<Level> dim;
        BlockPos target;
        if (rangeSpawnDim != null && rangeSpawnPos != null) {
            dim = rangeSpawnDim;
            target = rangeSpawnPos;
        } else {
            BlockPos min = getRangeMin();
            BlockPos max = getRangeMax();
            if (rangeDim == null || min == null || max == null) {
                return;
            }
            dim = rangeDim;
            target = new BlockPos((min.getX() + max.getX()) / 2, max.getY(), (min.getZ() + max.getZ()) / 2);
        }
        ServerLevel level = player.server.getLevel(dim);
        if (level == null) {
            return;
        }
        BlockPos safe = TeleportHelper.findSafeSpot(level, target);
        player.teleportTo(level, safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5,
                Set.of(), player.getYRot(), player.getXRot());
        ClassLoadoutCompat.equip(player);
    }

    /**
     * Once per second, unconditionally (independent of round state — see {@link #tickSecond}):
     * counts down to the next automatic range reset, and separately to any pending manual reset
     * from {@link #resetRangeNow}. Self-heals a missing snapshot (e.g. after a server restart,
     * since it isn't persisted) by capturing one from the area's current state instead of
     * restoring anything, so resets keep working without an admin re-running
     * {@code /conquest range set}. No-op if no range area is set.
     */
    private void tickRange(MinecraftServer server) {
        if (rangeDim == null || rangePos1 == null || rangePos2 == null) {
            return;
        }
        if (rangeSnapshot == null) {
            captureRangeSnapshot(server);
            rangeResetSecondsRemaining = Config.RANGE_RESET_INTERVAL_SECONDS.get();
            pendingRangeResetSeconds = 0;
            return;
        }
        if (pendingRangeResetSeconds > 0 && --pendingRangeResetSeconds <= 0) {
            restoreRangeSnapshot(server);
            rangeResetSecondsRemaining = Config.RANGE_RESET_INTERVAL_SECONDS.get();
            return;
        }
        if (--rangeResetSecondsRemaining <= 0) {
            restoreRangeSnapshot(server);
            rangeResetSecondsRemaining = Config.RANGE_RESET_INTERVAL_SECONDS.get();
        }
    }

    /**
     * Once per second while a round is running: any combatant player outside the boundary
     * accrues time (reset to 0 the instant they return inside) and is executed once it reaches
     * {@code boundaryKillSeconds}, with an action-bar countdown warning every second before
     * that. No-op if no boundary is set. Independent of game mode.
     */
    private void tickBoundary(MinecraftServer server) {
        if (sectorAreaGraceSecondsRemaining > 0) {
            sectorAreaGraceSecondsRemaining--;
            return;
        }

        ResourceKey<Level> dim = boundaryDim;
        BlockPos[] bounds = boundaryBounds();
        if (mode == GameMode.BREAKTHROUGH) {
            Sector sector = currentSector();
            if (sector != null && sector.getCombatAreaDim() != null
                    && sector.getCombatAreaMin() != null && sector.getCombatAreaMax() != null) {
                dim = sector.getCombatAreaDim();
                bounds = new BlockPos[]{sector.getCombatAreaMin(), sector.getCombatAreaMax()};
            }
        }
        if (dim == null || bounds == null) {
            return;
        }
        BlockPos min = bounds[0];
        BlockPos max = bounds[1];
        int killSeconds = Config.BOUNDARY_KILL_SECONDS.get();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID uuid = player.getUUID();
            if (!teamOf(uuid).isCombatant() || !player.isAlive()) {
                boundaryOutsideSeconds.remove(uuid);
                continue;
            }
            boolean inside = isInside(player, dim, min, max);
            if (!inside && mode == GameMode.BREAKTHROUGH && state == RoundState.IN_PROGRESS) {
                // A team's own base area is always allowed ground, besides the active sector.
                Sector base = ownBaseSector(teamOf(uuid));
                inside = base != null && base.getCombatAreaMin() != null && base.getCombatAreaMax() != null
                        && isInside(player, base.getCombatAreaDim(), base.getCombatAreaMin(), base.getCombatAreaMax());
            }
            if (!inside && isRetreating() && teamOf(uuid) != attackerTeam) {
                inside = isInCombatArea(player, retreatTarget());
            }
            if (inside) {
                boundaryOutsideSeconds.remove(uuid);
                continue;
            }
            int seconds = boundaryOutsideSeconds.merge(uuid, 1, Integer::sum);
            int remaining = killSeconds - seconds;
            if (remaining <= 0) {
                boundaryOutsideSeconds.remove(uuid);
                player.hurt(player.damageSources().genericKill(), Float.MAX_VALUE);
            } else {
                NetworkHandler.send(player, new NoticePacket(NoticePacket.Kind.DANGER_BOUNDARY, "", remaining, 0));
            }
        }
    }

    // --- terrain destruction: protect zones and per-round restoration ---

    public Collection<ProtectZone> getProtectZones() {
        return protectZones.values();
    }

    /** Adds/replaces a named protect zone. */
    public void addProtectZone(String name, ServerLevel level, BlockPos pos1, BlockPos pos2) {
        protectZones.put(name, new ProtectZone(name, level.dimension(), pos1, pos2));
        setDirty();
    }

    /** Removes a protect zone. False if no zone has that name. */
    public boolean removeProtectZone(String name) {
        if (protectZones.remove(name) == null) {
            return false;
        }
        setDirty();
        return true;
    }

    /** True if any protect zone in {@code dim} contains {@code pos} — terrain destruction must skip it. */
    public boolean isProtected(ResourceKey<Level> dim, BlockPos pos) {
        for (ProtectZone zone : protectZones.values()) {
            if (zone.getDim().equals(dim) && containsPos(zone.getMin(), zone.getMax(), pos)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the entity stands in the block box {@code min}..{@code max} (inclusive of the max blocks) of {@code dim}. */
    private static boolean isInCombatArea(Entity entity, @Nullable Sector sector) {
        return sector != null && sector.getCombatAreaMin() != null && sector.getCombatAreaMax() != null
                && isInside(entity, sector.getCombatAreaDim(), sector.getCombatAreaMin(), sector.getCombatAreaMax());
    }

    private static boolean isInside(Entity entity, @Nullable ResourceKey<Level> dim, BlockPos min, BlockPos max) {
        return entity.level().dimension() == dim
                && entity.getX() >= min.getX() && entity.getX() < max.getX() + 1
                && entity.getY() >= min.getY() && entity.getY() < max.getY() + 1
                && entity.getZ() >= min.getZ() && entity.getZ() < max.getZ() + 1;
    }

    private static boolean containsPos(BlockPos min, BlockPos max, BlockPos pos) {
        return pos.getX() >= min.getX() && pos.getX() <= max.getX()
                && pos.getY() >= min.getY() && pos.getY() <= max.getY()
                && pos.getZ() >= min.getZ() && pos.getZ() <= max.getZ();
    }

    // --- spawn zones: no PvP damage, no block break/place (see SpawnZoneEvents/BlockProtectionEvents) ---

    public Collection<SpawnZone> getSpawnZones() {
        return spawnZones.values();
    }

    /** Adds/replaces a named spawn zone. */
    public void addSpawnZone(String name, ServerLevel level, BlockPos pos1, BlockPos pos2) {
        spawnZones.put(name, new SpawnZone(name, level.dimension(), pos1, pos2));
        setDirty();
    }

    /** Removes a spawn zone. False if no zone has that name. */
    public boolean removeSpawnZone(String name) {
        if (spawnZones.remove(name) == null) {
            return false;
        }
        setDirty();
        return true;
    }

    /** True if any spawn zone in {@code dim} contains {@code pos}. */
    public boolean isInSpawnZone(ResourceKey<Level> dim, BlockPos pos) {
        for (SpawnZone zone : spawnZones.values()) {
            if (zone.getDim().equals(dim) && containsPos(zone.getMin(), zone.getMax(), pos)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True if terrain destruction must never destroy this block type, whether from the
     * {@code indestructibleBlocks} config default or added in-game via {@link #addProtectedBlock}.
     */
    public boolean isIndestructible(BlockState state) {
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (key == null) {
            return false;
        }
        String id = key.toString();
        return Config.INDESTRUCTIBLE_BLOCKS.get().contains(id) || protectedBlocks.contains(id);
    }

    /** Adds a block type to the in-game indestructible list. False if already present (config or in-game). */
    public boolean addProtectedBlock(String blockId) {
        if (Config.INDESTRUCTIBLE_BLOCKS.get().contains(blockId) || !protectedBlocks.add(blockId)) {
            return false;
        }
        setDirty();
        return true;
    }

    /** Removes a block type from the in-game indestructible list. False if it wasn't there (config-only blocks can't be removed this way). */
    public boolean removeProtectedBlock(String blockId) {
        if (!protectedBlocks.remove(blockId)) {
            return false;
        }
        setDirty();
        return true;
    }

    public Collection<String> getProtectedBlocks() {
        return protectedBlocks;
    }

    /** dim+box the terrain snapshot should cover; see {@link #resolveSnapshotRegion}. */
    private record SnapshotRegion(ResourceKey<Level> dim, BlockPos min, BlockPos max) {}

    /**
     * The terrain area if fully set; else the global battlefield boundary if set; otherwise (breakthrough only) the union of every
     * sector's combat area, so a breakthrough map that skips the global boundary in favor of
     * per-sector areas still gets its terrain snapshotted/restored. Sectors whose combat area is
     * in a different dimension than the first one found are ignored (a snapshot can't span
     * dimensions). Null if none is available.
     */
    @Nullable
    private SnapshotRegion resolveSnapshotRegion() {
        if (hasTerrainArea()) {
            return new SnapshotRegion(terrainDim, getTerrainMin(), getTerrainMax());
        }
        if (boundaryDim != null) {
            BlockPos min = getBoundaryMin();
            BlockPos max = getBoundaryMax();
            if (min != null && max != null) {
                return new SnapshotRegion(boundaryDim, min, max);
            }
        }
        if (mode != GameMode.BREAKTHROUGH) {
            return null;
        }
        ResourceKey<Level> dim = null;
        BlockPos min = null;
        BlockPos max = null;
        for (Sector sector : sectors.values()) {
            ResourceKey<Level> sectorDim = sector.getCombatAreaDim();
            BlockPos sectorMin = sector.getCombatAreaMin();
            BlockPos sectorMax = sector.getCombatAreaMax();
            if (sectorDim == null || sectorMin == null || sectorMax == null) {
                continue;
            }
            if (dim == null) {
                dim = sectorDim;
            } else if (!dim.equals(sectorDim)) {
                continue;
            }
            min = min == null ? sectorMin : new BlockPos(Math.min(min.getX(), sectorMin.getX()),
                    Math.min(min.getY(), sectorMin.getY()), Math.min(min.getZ(), sectorMin.getZ()));
            max = max == null ? sectorMax : new BlockPos(Math.max(max.getX(), sectorMax.getX()),
                    Math.max(max.getY(), sectorMax.getY()), Math.max(max.getZ(), sectorMax.getZ()));
        }
        return dim == null ? null : new SnapshotRegion(dim, min, max);
    }

    /**
     * Takes a whole-region snapshot of {@link #resolveSnapshotRegion} for later restoration by
     * {@link #restoreTerrainSnapshot}. No-op (leaves {@link #terrainSnapshot} null) if terrain
     * destruction is disabled or no region is available — automatic terrain reset is opt-in via
     * {@code /conquest terrain set} / {@code boundary set} (or, in breakthrough, {@code /conquest sector <n> area}).
     */
    private void captureTerrainSnapshot(MinecraftServer server) {
        terrainSnapshot = null;
        terrainSnapshotDim = null;
        terrainSnapshotOrigin = null;
        if (!Config.TERRAIN_DESTRUCTION_ENABLED.get()) {
            return;
        }
        SnapshotRegion region = resolveSnapshotRegion();
        if (region == null) {
            return;
        }
        ServerLevel level = server.getLevel(region.dim());
        if (level == null) {
            return;
        }
        BlockPos min = region.min();
        BlockPos max = region.max();
        Vec3i size = new Vec3i(max.getX() - min.getX() + 1, max.getY() - min.getY() + 1, max.getZ() - min.getZ() + 1);
        StructureTemplate template = new StructureTemplate();
        template.fillFromWorld(level, min, size, false, null);
        terrainSnapshot = template;
        terrainSnapshotDim = region.dim();
        terrainSnapshotOrigin = min.immutable();
    }

    /**
     * Manually schedules the current terrain snapshot to be pasted back, e.g. after
     * {@code /conquest stop} — which, unlike {@link #endRound}, deliberately skips the automatic
     * restore so admins can inspect the damage first. Broadcasts a warning immediately, then
     * actually pastes back {@code terrainRestoreDelaySeconds} later (see {@link #tickSecond}),
     * giving players time to clear the area. Repeatable any number of times (the snapshot isn't
     * consumed — break it, restore it, break it again, as many times as needed for testing); it's
     * only replaced by a fresh one when the boundary (or a sector combat area) is redefined via
     * {@link #setTerrain}/{@link #setBoundary} (and corner variants), not merely by starting another round — so
     * repeated rounds always revert to the same original baseline instead of drifting round to
     * round. Returns false if no snapshot is held (never captured, or no boundary/sector combat
     * area was set to capture from).
     */
    public boolean restoreTerrain(MinecraftServer server) {
        if (terrainSnapshot == null) {
            return false;
        }
        pendingTerrainRestoreSeconds = Config.TERRAIN_RESTORE_DELAY_SECONDS.get();
        if (pendingTerrainRestoreSeconds <= 0) {
            restoreTerrainSnapshot(server);
        } else {
            broadcast(server, Component.translatable("conquest.msg.terrain_restore_warning", pendingTerrainRestoreSeconds)
                    .withStyle(ChatFormatting.YELLOW));
        }
        return true;
    }

    /** Once per second, unconditionally: pastes back the terrain if a manual restore is pending. */
    private void tickPendingTerrainRestore(MinecraftServer server) {
        if (pendingTerrainRestoreSeconds > 0 && --pendingTerrainRestoreSeconds <= 0) {
            restoreTerrainSnapshot(server);
        }
    }

    /** Pastes back the snapshot taken by {@link #captureTerrainSnapshot}, if any, undoing all terrain changes since. */
    private void restoreTerrainSnapshot(MinecraftServer server) {
        if (terrainSnapshot == null || terrainSnapshotDim == null || terrainSnapshotOrigin == null) {
            return;
        }
        ServerLevel level = server.getLevel(terrainSnapshotDim);
        if (level != null) {
            terrainSnapshot.placeInWorld(level, terrainSnapshotOrigin, terrainSnapshotOrigin,
                    new StructurePlaceSettings().setIgnoreEntities(true).setKnownShape(true), level.getRandom(), 3);
        }
    }

    // --- map presets (named, reusable point/spawn/mode layouts) ---

    public Collection<String> getPresetNames() {
        return presets.keySet();
    }

    @Nullable
    public MapPreset getPreset(String name) {
        return presets.get(name);
    }

    /**
     * Snapshots the current points/spawns/mode/zones/boundary/protect zones/spawn zones/protected
     * block types as a named preset, overwriting any existing one of that name.
     */
    public void savePreset(String name) {
        List<MapPreset.PointLayout> layout = new ArrayList<>();
        for (CapturePoint point : points.values()) {
            layout.add(new MapPreset.PointLayout(point.getName(), point.getDimension(), point.getPos(), point.getRadius()));
        }
        MapPreset.ZoneBox zoneABox = zoneADim != null && zoneAPos1 != null && zoneAPos2 != null
                ? new MapPreset.ZoneBox(zoneADim, zoneAPos1, zoneAPos2) : null;
        MapPreset.ZoneBox zoneBBox = zoneBDim != null && zoneBPos1 != null && zoneBPos2 != null
                ? new MapPreset.ZoneBox(zoneBDim, zoneBPos1, zoneBPos2) : null;
        MapPreset.ZoneBox boundaryBox = boundaryDim != null && boundaryPos1 != null && boundaryPos2 != null
                ? new MapPreset.ZoneBox(boundaryDim, boundaryPos1, boundaryPos2) : null;
        MapPreset.ZoneBox terrainBox = hasTerrainArea()
                ? new MapPreset.ZoneBox(terrainDim, terrainPos1, terrainPos2) : null;
        presets.put(name, new MapPreset(name, mode, layout, spawnADim, spawnAPos, spawnBDim, spawnBPos,
                spawnA2Dim, spawnA2Pos, spawnB2Dim, spawnB2Pos,
                zoneABox, zoneBBox, boundaryBox, terrainBox, new ArrayList<>(protectZones.values()),
                new ArrayList<>(spawnZones.values()), new ArrayList<>(protectedBlocks)));
        setDirty();
    }

    /** Outcome of a /conquest preset load attempt. */
    public enum LoadPresetResult { OK, NOT_FOUND, ROUND_ACTIVE }

    /**
     * Replaces the live points/spawns/mode/zones/boundary/protect zones with a saved preset.
     * Rejected while a round is running or showing a result, same rule as {@link #setMode}.
     * Rebuilds flag poles for every point (clearing the previous ones first) in whichever
     * dimensions are loaded.
     */
    public LoadPresetResult loadPreset(MinecraftServer server, String name) {
        MapPreset preset = presets.get(name);
        if (preset == null) {
            return LoadPresetResult.NOT_FOUND;
        }
        if (state != RoundState.WAITING) {
            return LoadPresetResult.ROUND_ACTIVE;
        }
        for (CapturePoint point : points.values()) {
            ServerLevel level = server.getLevel(point.getDimension());
            if (level != null) {
                FlagPole.remove(level, point);
            }
        }
        points.clear();
        for (MapPreset.PointLayout layout : preset.getPoints()) {
            CapturePoint point = new CapturePoint(layout.name(), layout.dimension(), layout.pos(), layout.radius());
            points.put(layout.name(), point);
            ServerLevel level = server.getLevel(layout.dimension());
            if (level != null) {
                FlagPole.build(level, point);
            }
        }
        spawnADim = preset.getSpawnADim();
        spawnAPos = preset.getSpawnAPos();
        spawnBDim = preset.getSpawnBDim();
        spawnBPos = preset.getSpawnBPos();
        spawnA2Dim = preset.getSpawnA2Dim();
        spawnA2Pos = preset.getSpawnA2Pos();
        spawnB2Dim = preset.getSpawnB2Dim();
        spawnB2Pos = preset.getSpawnB2Pos();
        mode = preset.getMode();

        MapPreset.ZoneBox zoneABox = preset.getZoneA();
        zoneADim = zoneABox != null ? zoneABox.dimension() : null;
        zoneAPos1 = zoneABox != null ? zoneABox.pos1() : null;
        zoneAPos2 = zoneABox != null ? zoneABox.pos2() : null;
        MapPreset.ZoneBox zoneBBox = preset.getZoneB();
        zoneBDim = zoneBBox != null ? zoneBBox.dimension() : null;
        zoneBPos1 = zoneBBox != null ? zoneBBox.pos1() : null;
        zoneBPos2 = zoneBBox != null ? zoneBBox.pos2() : null;
        MapPreset.ZoneBox boundaryBox = preset.getBoundary();
        boundaryDim = boundaryBox != null ? boundaryBox.dimension() : null;
        boundaryPos1 = boundaryBox != null ? boundaryBox.pos1() : null;
        boundaryPos2 = boundaryBox != null ? boundaryBox.pos2() : null;
        MapPreset.ZoneBox terrainBox = preset.getTerrain();
        terrainDim = terrainBox != null ? terrainBox.dimension() : null;
        terrainPos1 = terrainBox != null ? terrainBox.pos1() : null;
        terrainPos2 = terrainBox != null ? terrainBox.pos2() : null;
        protectZones.clear();
        for (ProtectZone zone : preset.getProtectZones()) {
            protectZones.put(zone.getName(), zone);
        }
        spawnZones.clear();
        for (SpawnZone zone : preset.getSpawnZones()) {
            spawnZones.put(zone.getName(), zone);
        }
        protectedBlocks.clear();
        protectedBlocks.addAll(preset.getProtectedBlocks());

        // Invalidate any snapshot taken under the previous boundary/sectors - it may no longer even
        // cover this preset's area. start()'s own fallback (terrainSnapshot == null) then takes a
        // fresh one of the current terrain the next time a round starts, instead of restoring
        // whatever stale region the last preset/session had captured.
        terrainSnapshot = null;
        terrainSnapshotDim = null;
        terrainSnapshotOrigin = null;

        setDirty();
        return LoadPresetResult.OK;
    }

    public boolean removePreset(String name) {
        if (presets.remove(name) == null) {
            return false;
        }
        setDirty();
        return true;
    }

    /** Outcome of a /conquest start attempt, used to pick the right failure message. */
    public enum StartResult { OK, ALREADY_RUNNING, RESULT_PENDING, NO_POINT, NO_SECTOR, TEAM_A_EMPTY, TEAM_B_EMPTY,
        NO_BOUNDARY, NOT_ENOUGH_SQUADS, KOTH_NEEDS_POINTS;

        public Component message() {
            return switch (this) {
                case OK -> Component.empty();
                case ALREADY_RUNNING -> Component.translatable("conquest.msg.already_active");
                case RESULT_PENDING -> Component.translatable("conquest.msg.result_pending");
                case NO_POINT -> Component.translatable("conquest.msg.no_point");
                case NO_SECTOR -> Component.translatable("conquest.msg.no_sector");
                case TEAM_A_EMPTY -> Component.translatable("conquest.msg.team_empty", Team.A.display());
                case TEAM_B_EMPTY -> Component.translatable("conquest.msg.team_empty", Team.B.display());
                case NO_BOUNDARY -> Component.translatable("conquest.msg.no_boundary");
                case NOT_ENOUGH_SQUADS -> Component.translatable("conquest.msg.not_enough_squads");
                case KOTH_NEEDS_POINTS -> Component.translatable("conquest.msg.koth_needs_points");
            };
        }
    }

    /** Every setup problem that currently keeps a round from starting, in the order {@link #start} reports them. */
    private List<StartResult> startProblems(MinecraftServer server) {
        List<StartResult> problems = new ArrayList<>();
        if (mode == GameMode.CONQUEST && points.isEmpty()) {
            problems.add(StartResult.NO_POINT);
        }
        if (mode == GameMode.BREAKTHROUGH && firstNormalSector() == null) {
            problems.add(StartResult.NO_SECTOR);
        }
        if (mode == GameMode.KOTH && points.size() < 2) {
            problems.add(StartResult.KOTH_NEEDS_POINTS);
        }
        if (mode == GameMode.SQUAD_DM) {
            // Random spawns need an area to roll in; there are no per-team spawns or zones to fall back on.
            if (boundaryDim == null || getBoundaryMin() == null || getBoundaryMax() == null) {
                problems.add(StartResult.NO_BOUNDARY);
            } else if (planSdmSquads(server).size() < 2) {
                problems.add(StartResult.NOT_ENOUGH_SQUADS);
            }
        } else {
            if (onlineCount(server, Team.A) == 0) {
                problems.add(StartResult.TEAM_A_EMPTY);
            }
            if (onlineCount(server, Team.B) == 0) {
                problems.add(StartResult.TEAM_B_EMPTY);
            }
        }
        return problems;
    }

    /**
     * Validates, resets all points/tickets, teleports teams, then either goes
     * straight IN_PROGRESS (countdown disabled) or STARTING for a few seconds
     * of "Get Ready" title countdown before capture/ticket logic begins.
     */
    public StartResult start(MinecraftServer server) {
        if (state == RoundState.STARTING || state == RoundState.IN_PROGRESS) {
            return StartResult.ALREADY_RUNNING;
        }
        if (state == RoundState.ENDED) {
            return StartResult.RESULT_PENDING;
        }
        List<StartResult> problems = startProblems(server);
        if (!problems.isEmpty()) {
            return problems.get(0);
        }
        List<SdmGroup> sdmGroups = null;
        if (mode == GameMode.SQUAD_DM) {
            sdmGroups = planSdmSquads(server);
        } else {
            // Leftovers from a Squad Deathmatch round must not fight as a stray third side here.
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (teamOf(player.getUUID()) == Team.SQUAD) {
                    joinTeam(player, Team.WAITING);
                }
            }
        }

        // The snapshot is normally captured once, when the boundary (or, in breakthrough without a
        // global boundary, a sector combat area) is defined — see setBoundary/setBoundaryCorner —
        // so restores always revert to that baseline rather than drifting round to round. Only
        // capture here as a fallback: sector-only setups that never call setBoundary, or a snapshot
        // lost to a server restart (it isn't persisted, same as the range's).
        if (terrainSnapshot == null) {
            captureTerrainSnapshot(server);
        }

        if (mode == GameMode.CONQUEST || mode == GameMode.BREAKTHROUGH || mode == GameMode.KOTH) {
            for (CapturePoint point : points.values()) {
                point.reset();
                ServerLevel level = server.getLevel(point.getDimension());
                if (level != null) {
                    FlagPole.build(level, point);
                }
            }
        }
        int startTickets = mode == GameMode.CONQUEST ? Config.STARTING_TICKETS.get()
                : mode == GameMode.TDM ? Config.TDM_STARTING_TICKETS.get() : 0;
        ticketsA = startTickets;
        ticketsB = startTickets;
        bleedCounter = 0;
        roundElapsedSeconds = 0;
        resultElapsedSeconds = 0;
        lastWinner = null;
        scores.clear();
        pendingAttackerRespawns.clear();
        zoneIntrusionSeconds.clear();
        boundaryOutsideSeconds.clear();
        spotCooldownUntilTick.clear();
        activeUavs.clear();
        pinCooldownUntilTick.clear();
        sectorAreaGraceSecondsRemaining = 0;
        retreatSecondsRemaining = 0;
        teamBeacons.clear();
        sdmSquadOf.clear();
        sdmKills.clear();
        lastSdmWinner = 0;
        kothHill = mode == GameMode.KOTH ? Objects.requireNonNullElse(randomKothHill(null), "") : "";
        kothNextHill = null;
        kothSecondsToRotate = mode == GameMode.KOTH ? Config.KOTH_ROTATION_SECONDS.get() : 0;
        if (sdmGroups != null) {
            applySdmSquads(server, sdmGroups);
        }
        if (mode == GameMode.BREAKTHROUGH) {
            activeSectorNumber = firstNormalSector();
            attackerTickets = Config.BT_ATTACKER_TICKETS.get();
            attackerTicketsMax = attackerTickets;
            sectorSecondsRemaining = currentSectorTimeLimit();
        } else {
            activeSectorNumber = 0;
        }
        teleportToSpawns(server);

        int countdown = Config.START_COUNTDOWN_SECONDS.get();
        if (countdown <= 0) {
            state = RoundState.IN_PROGRESS;
            setDirty();
            announceStarted(server);
        } else {
            state = RoundState.STARTING;
            countdownSecondsRemaining = countdown;
            setDirty();
            broadcastCountdownTitle(server, countdown);
        }
        return StartResult.OK;
    }

    private void announceStarted(MinecraftServer server) {
        if (mode == GameMode.TDM) {
            String limitText = String.valueOf(Config.TDM_STARTING_TICKETS.get());
            broadcast(server, Component.translatable("conquest.msg.started_tdm", limitText).withStyle(ChatFormatting.GOLD));
            broadcastTitle(server, Component.translatable("conquest.title.started_tdm").withStyle(ChatFormatting.GOLD),
                    Component.translatable("conquest.title.started_tdm_sub", limitText));
            return;
        }
        if (mode == GameMode.KOTH) {
            String targetText = String.valueOf(Config.KOTH_TARGET_SCORE.get());
            broadcast(server, Component.translatable("conquest.msg.started_koth", targetText, kothHill)
                    .withStyle(ChatFormatting.GOLD));
            broadcastTitle(server, Component.translatable("conquest.title.started_koth").withStyle(ChatFormatting.GOLD),
                    Component.translatable("conquest.title.started_koth_sub", kothHill, targetText));
            return;
        }
        if (mode == GameMode.SQUAD_DM) {
            String limitText = String.valueOf(Config.SDM_KILL_LIMIT.get());
            broadcast(server, Component.translatable("conquest.msg.started_sdm", limitText).withStyle(ChatFormatting.GOLD));
            broadcastTitle(server, Component.translatable("conquest.title.started_sdm").withStyle(ChatFormatting.GOLD),
                    Component.translatable("conquest.title.started_sdm_sub", limitText));
            return;
        }
        if (mode == GameMode.BREAKTHROUGH) {
            broadcast(server, Component.translatable("conquest.msg.started_breakthrough", attackerTickets)
                    .withStyle(ChatFormatting.GOLD));
            broadcastTitle(server, Component.translatable("conquest.title.started_breakthrough").withStyle(ChatFormatting.GOLD),
                    Component.translatable("conquest.title.started_breakthrough_sub", attackerTickets));
            return;
        }
        broadcast(server, Component.translatable("conquest.msg.started", Config.STARTING_TICKETS.get())
                .withStyle(ChatFormatting.GOLD));
        broadcastTitle(server, Component.translatable("conquest.title.started").withStyle(ChatFormatting.GOLD),
                Component.translatable("conquest.title.started_sub", Config.STARTING_TICKETS.get()));
    }

    /**
     * Every combatant, at round start: full HP for the mode, teleport to their team spawn, and
     * (if classloadout is installed) equip whatever personal loadout they last selected — see
     * {@link ClassLoadoutCompat}. No-op for a player who never set one.
     */
    private void teleportToSpawns(MinecraftServer server) {
        Set<UUID> placed = mode == GameMode.SQUAD_DM ? placeSdmSquads(server) : Set.of();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Team team = teamOf(player.getUUID());
            if (!team.isCombatant()) {
                continue;
            }
            applyMaxHealth(player, team);
            if (!placed.contains(player.getUUID())) {
                teleportToCombatSpawn(player, team);
            }
            ClassLoadoutCompat.equip(player);
        }
    }

    /**
     * Round-start Squad Deathmatch placement: one anchor spot per squad, chosen greedily so squads
     * start far apart (each squad takes the sampled spot whose nearest already-chosen anchor is
     * farthest), then every member is put at a safe spot next to their squad's anchor. Returns the
     * players placed; anyone left out falls back to {@link #teleportToSdmSpawn}.
     */
    private Set<UUID> placeSdmSquads(MinecraftServer server) {
        Set<UUID> placed = new HashSet<>();
        BlockPos min = getBoundaryMin();
        BlockPos max = getBoundaryMax();
        ServerLevel level = boundaryDim == null ? null : server.getLevel(boundaryDim);
        if (min == null || max == null || level == null) {
            return placed;
        }
        Map<Integer, List<ServerPlayer>> squads = new TreeMap<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Integer squad = sdmSquadOf(player.getUUID());
            if (squad != null && teamOf(player.getUUID()).isCombatant()) {
                squads.computeIfAbsent(squad, k -> new ArrayList<>()).add(player);
            }
        }
        // One shared pool, sampled once and allowed to load chunks: a round start is a one-off, and
        // the arena may be entirely unloaded while everyone still stands in a distant lobby.
        List<BlockPos> pool = sampleSdmSpots(level, min, max, Math.max(SDM_SPAWN_SAMPLES, squads.size() * 4), false);
        List<BlockPos> anchors = new ArrayList<>();
        for (List<ServerPlayer> members : squads.values()) {
            BlockPos anchor = null;
            double bestMinDistSq = -1;
            for (BlockPos spot : pool) {
                double minDistSq = Double.MAX_VALUE;
                for (BlockPos other : anchors) {
                    minDistSq = Math.min(minDistSq, other.distSqr(spot));
                }
                if (minDistSq > bestMinDistSq) {
                    anchor = spot;
                    bestMinDistSq = minDistSq;
                }
            }
            if (anchor == null) {
                anchor = sdmCenterSpot(level, min, max);
            } else {
                pool.remove(anchor);
            }
            anchors.add(anchor);
            for (ServerPlayer member : members) {
                BlockPos spot = anchor;
                BlockPos nearby = anchor.offset(level.getRandom().nextInt(5) - 2, 0, level.getRandom().nextInt(5) - 2);
                if (containsPos(min, max, nearby)) {
                    BlockPos safe = TeleportHelper.findSafeSpot(level, nearby);
                    if (containsPos(min, max, safe) && isSdmGround(level, safe)) {
                        spot = safe;
                    }
                }
                member.teleportTo(level, spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5,
                        Set.of(), member.getYRot(), member.getXRot());
                placed.add(member.getUUID());
            }
        }
        return placed;
    }

    // --- squad deathmatch: squads, spawning, late joiners ---

    /** One planned Squad Deathmatch squad; {@code keepSquad} for an invite-only squadtp squad that stays as it is. */
    private record SdmGroup(List<ServerPlayer> members, boolean keepSquad) {}

    /**
     * Splits every eligible player (see {@link #eligiblePlayers}) into squads without changing
     * anything yet: each invite-only squadtp squad stays together as one squad of its own size
     * (as in {@link #shuffleTeams}); everyone else is dealt into ceil(n / {@code sdmSquadSize})
     * evenly sized squads (9 players, size 4: 3/3/3), but at least enough to make two squads
     * overall when there are players for it (2 players: 1/1). Dealing is skill-balanced like
     * {@link #shuffleTeams}: strongest {@link #personalRating} first, each to the smallest squad,
     * ties to the one with the lowest rating sum (shuffled beforehand so equal ratings still land
     * randomly). Kept invite-only squads are left as they are. The result is shuffled, so squad
     * numbers carry no meaning.
     */
    private List<SdmGroup> planSdmSquads(MinecraftServer server) {
        List<ServerPlayer> players = eligiblePlayers(server);
        List<List<ServerPlayer>> lockedUnits = inviteOnlyUnits(server, SquadManager.get(server), players);
        Set<ServerPlayer> locked = new HashSet<>();
        lockedUnits.forEach(locked::addAll);
        List<ServerPlayer> free = new ArrayList<>();
        for (ServerPlayer player : players) {
            if (!locked.contains(player)) {
                free.add(player);
            }
        }
        Collections.shuffle(free);
        // Stable sort: among equal ratings, the shuffle above still decides the order.
        free.sort(Comparator.comparingDouble((ServerPlayer p) -> personalRating(p.getUUID())).reversed());

        List<SdmGroup> groups = new ArrayList<>();
        for (List<ServerPlayer> unit : lockedUnits) {
            groups.add(new SdmGroup(unit, true));
        }
        int size = sdmSquadCap();
        int freeSquads = (free.size() + size - 1) / size;
        // Small lobbies (e.g. 2-3 players) would otherwise collapse into one squad and never start.
        freeSquads = Math.max(freeSquads, Math.min(free.size(), 2 - lockedUnits.size()));
        List<List<ServerPlayer>> dealt = new ArrayList<>();
        double[] ratingSums = new double[freeSquads];
        for (int i = 0; i < freeSquads; i++) {
            dealt.add(new ArrayList<>());
        }
        for (ServerPlayer player : free) {
            int best = 0;
            for (int i = 1; i < freeSquads; i++) {
                int sizeDiff = dealt.get(i).size() - dealt.get(best).size();
                if (sizeDiff < 0 || (sizeDiff == 0 && ratingSums[i] < ratingSums[best])) {
                    best = i;
                }
            }
            dealt.get(best).add(player);
            ratingSums[best] += personalRating(player.getUUID());
        }
        dealt.forEach(members -> groups.add(new SdmGroup(members, false)));
        Collections.shuffle(groups);
        return groups;
    }

    /** Players per Squad Deathmatch squad: the configured size, capped by squadtp's own squad size limit. */
    private static int sdmSquadCap() {
        return Math.min(Config.SDM_SQUAD_SIZE.get(), uk.iwaservice.squadtp.Config.MAX_SQUAD_SIZE.get());
    }

    /**
     * Numbers the planned squads 1..N, puts every member on {@link Team#SQUAD} (each squad on its own
     * vanilla team, see {@link #syncVanillaTeam}) and forms fresh squadtp squads for the non-kept
     * groups, disbanding whatever squads their members were in first.
     */
    private void applySdmSquads(MinecraftServer server, List<SdmGroup> groups) {
        SquadManager squadManager = SquadManager.get(server);
        List<ServerPlayer> freePlayers = new ArrayList<>();
        for (SdmGroup group : groups) {
            if (!group.keepSquad()) {
                freePlayers.addAll(group.members());
            }
        }
        disbandSquadsOf(server, squadManager, freePlayers);

        int number = 0;
        for (SdmGroup group : groups) {
            number++;
            sdmKills.put(number, 0);
            for (ServerPlayer player : group.members()) {
                sdmSquadOf.put(player.getUUID(), number);
            }
        }
        for (SdmGroup group : groups) {
            for (ServerPlayer player : group.members()) {
                joinTeam(player, Team.SQUAD, false);
            }
        }
        for (SdmGroup group : groups) {
            if (!group.keepSquad()) {
                formSquads(server, squadManager, group.members(), group.members().size());
            }
        }
    }

    /**
     * Gives a {@link Team#SQUAD} player who has no squad number yet (joined mid-round, or lost it to
     * a restart) the eligible squad with the fewest online members, ties to the lowest number, and
     * moves them into that squad's squadtp squad (creating it around a lone squadmate if need be).
     * A squad is eligible while it has room ({@link #sdmSquadCap}) and is not a kept invite-only
     * squadtp squad; with none eligible the player founds a new squad. No-op outside a starting/running Squad Deathmatch round or for anyone already numbered.
     */
    public void sdmAssignLateJoiner(ServerPlayer player) {
        UUID id = player.getUUID();
        if (mode != GameMode.SQUAD_DM || (state != RoundState.STARTING && state != RoundState.IN_PROGRESS)
                || teamOf(id) != Team.SQUAD || sdmSquadOf.containsKey(id)) {
            return;
        }
        MinecraftServer server = player.server;
        if (sdmKills.isEmpty()) {
            sdmKills.put(1, 0);
        }
        SquadManager squadManager = SquadManager.get(server);
        int cap = sdmSquadCap();
        int best = 0;
        int bestCount = Integer.MAX_VALUE;
        ServerPlayer bestMate = null;
        for (int squad : sdmKills.keySet()) {
            int count = 0;
            boolean inviteOnly = false;
            ServerPlayer mateOfSquad = null;
            for (ServerPlayer other : server.getPlayerList().getPlayers()) {
                if (other != player && Integer.valueOf(squad).equals(sdmSquadOf(other.getUUID()))) {
                    count++;
                    mateOfSquad = other;
                    Squad otherSquad = squadManager.getSquadOf(other.getUUID());
                    inviteOnly |= otherSquad != null && !otherSquad.isOpenJoin();
                }
            }
            if (!inviteOnly && count < cap && count < bestCount) {
                best = squad;
                bestCount = count;
                bestMate = mateOfSquad;
            }
        }
        if (best == 0) {
            best = sdmKills.isEmpty() ? 1 : Collections.max(sdmKills.keySet()) + 1;
            sdmKills.put(best, 0);
        }
        sdmSquadOf.put(id, best);
        setDirty();
        syncVanillaTeam(player, Team.SQUAD);
        leaveSquadIfAny(player);

        if (bestMate != null) {
            Squad squad = squadManager.getSquadOf(bestMate.getUUID());
            if (squad == null) {
                squad = squadManager.create(bestMate);
            }
            squadManager.join(server, squad, player);
        }
    }

    /**
     * On login: strips a stale {@link Team#SQUAD} outside that mode, auto-assigns a neutral/waiting
     * player to a team ({@link Config#AUTO_ASSIGN_ON_LOGIN}), and numbers a returning Squad
     * Deathmatch player if needed.
     */
    public void onLogin(ServerPlayer player) {
        if (teamOf(player.getUUID()) == Team.SQUAD && mode != GameMode.SQUAD_DM) {
            joinTeam(player, Team.WAITING);
        }
        Team current = teamOf(player.getUUID());
        if (Config.AUTO_ASSIGN_ON_LOGIN.get() && (current == Team.NEUTRAL || current == Team.WAITING)) {
            // joinTeam turns A/B into SQUAD during a Squad Deathmatch round and numbers the player itself.
            joinTeam(player, balancedTeamFor(player));
            player.sendSystemMessage(Component.translatable("conquest.msg.team_joined", teamOf(player.getUUID()).display()));
            return;
        }
        sdmAssignLateJoiner(player);
    }

    /** Team A or B for one more player, by {@link #pickBalancedTeam} over everyone else online. */
    private Team balancedTeamFor(ServerPlayer player) {
        int countA = 0;
        int countB = 0;
        double ratingSumA = 0;
        double ratingSumB = 0;
        for (ServerPlayer other : player.server.getPlayerList().getPlayers()) {
            Team team = teamOf(other.getUUID());
            if (other == player || (team != Team.A && team != Team.B)) {
                continue;
            }
            double rating = personalRating(other.getUUID());
            if (team == Team.A) {
                countA++;
                ratingSumA += rating;
            } else {
                countB++;
                ratingSumB += rating;
            }
        }
        return pickBalancedTeam(countA, countB, ratingSumA, ratingSumB);
    }

    /** Puts a combatant at their spawn: the squad-deathmatch spread spawn for {@link Team#SQUAD}, else their role spawn. */
    private void teleportToCombatSpawn(ServerPlayer player, Team team) {
        if (team == Team.SQUAD) {
            teleportToSdmSpawn(player);
        } else {
            teleportToRoleSpawn(player, team);
        }
    }

    /**
     * Squad Deathmatch spawn: samples random already-loaded columns of the battlefield boundary
     * (see {@link #sampleSdmSpots}), keeps the ones that are a safe spot and not next to an enemy, and
     * picks the one farthest from every online enemy. Falls back to the box center when no sample
     * qualifies. No-op if the boundary is gone.
     */
    void teleportToSdmSpawn(ServerPlayer player) {
        BlockPos min = getBoundaryMin();
        BlockPos max = getBoundaryMax();
        if (boundaryDim == null || min == null || max == null) {
            return;
        }
        ServerLevel level = player.server.getLevel(boundaryDim);
        if (level == null) {
            return;
        }
        BlockPos best = null;
        double bestDistSq = -1;
        for (BlockPos candidate : sampleSdmSpots(level, min, max, SDM_SPAWN_SAMPLES, true)) {
            if (!isDestinationSafe(player, boundaryDim, candidate)) {
                continue;
            }
            double distSq = nearestEnemyDistanceSqr(player, level, candidate);
            if (distSq > bestDistSq) {
                best = candidate;
                bestDistSq = distSq;
            }
        }
        if (best == null) {
            best = sdmCenterSpot(level, min, max);
        }
        player.teleportTo(level, best.getX() + 0.5, best.getY(), best.getZ() + 0.5,
                Set.of(), player.getYRot(), player.getXRot());
    }

    /**
     * Up to {@code samples} safe spots at random columns of the box (top of the terrain, clamped
     * into its Y range) that lie inside it. With {@code loadedOnly}, columns whose chunk isn't
     * loaded are skipped so sampling never loads or generates terrain (respawns); round start
     * passes false since the arena may not be loaded yet.
     */
    private List<BlockPos> sampleSdmSpots(ServerLevel level, BlockPos min, BlockPos max, int samples, boolean loadedOnly) {
        List<BlockPos> spots = new ArrayList<>();
        for (int i = 0; i < samples; i++) {
            int x = min.getX() + level.getRandom().nextInt(max.getX() - min.getX() + 1);
            int z = min.getZ() + level.getRandom().nextInt(max.getZ() - min.getZ() + 1);
            if (loadedOnly && !level.hasChunkAt(new BlockPos(x, min.getY(), z))) {
                continue;
            }
            int topY = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z)).getY();
            BlockPos candidate = TeleportHelper.findSafeSpot(level,
                    new BlockPos(x, Mth.clamp(topY, min.getY(), max.getY()), z));
            if (containsPos(min, max, candidate) && isSdmGround(level, candidate)) {
                spots.add(candidate);
            }
        }
        return spots;
    }

    /** False if the spot is in a fluid or stands on water or bedrock (the first collidable block or fluid within 3 below). */
    private static boolean isSdmGround(ServerLevel level, BlockPos feet) {
        if (!level.getFluidState(feet).isEmpty()) {
            return false;
        }
        for (int dy = 1; dy <= 3; dy++) {
            BlockPos below = feet.below(dy);
            if (!level.getFluidState(below).isEmpty()) {
                return false;
            }
            BlockState state = level.getBlockState(below);
            if (!state.getCollisionShape(level, below).isEmpty()) {
                return !state.is(Blocks.BEDROCK);
            }
        }
        return false;
    }

    /** The fallback spawn when no loaded sample qualifies: a safe spot at the box center (may load that one chunk). */
    private static BlockPos sdmCenterSpot(ServerLevel level, BlockPos min, BlockPos max) {
        return TeleportHelper.findSafeSpot(level,
                new BlockPos((min.getX() + max.getX()) / 2, max.getY(), (min.getZ() + max.getZ()) / 2));
    }

    /** Squared distance from {@code pos} to the nearest living enemy combatant in {@code level}; MAX_VALUE if none. */
    private double nearestEnemyDistanceSqr(ServerPlayer self, ServerLevel level, BlockPos pos) {
        double nearest = Double.MAX_VALUE;
        for (ServerPlayer other : level.getServer().getPlayerList().getPlayers()) {
            if (other == self || other.level() != level || !other.isAlive() || !teamOf(other.getUUID()).isCombatant()
                    || sameSide(self.getUUID(), other.getUUID())) {
                continue;
            }
            nearest = Math.min(nearest, other.distanceToSqr(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5));
        }
        return nearest;
    }

    /** A team's configured role spawn, before the world-spawn fallback used at actual teleport time. */
    record RoleSpawn(ResourceKey<Level> dim, BlockPos pos) {
        boolean isSet() {
            return dim != null && pos != null;
        }
    }

    /**
     * In breakthrough, the active sector's attacker/defender spawn if set; else the team's own base
     * sector's spawn; else the global spawnA/B.
     */
    RoleSpawn resolveRoleSpawn(Team team) {
        return roleSpawnAt(team, mode != GameMode.BREAKTHROUGH ? null
                : isRetreating() && team != attackerTeam ? retreatTarget() : currentSector());
    }

    /** {@link #resolveRoleSpawn} as it would be with {@code active} as the front sector. */
    private RoleSpawn roleSpawnAt(Team team, @Nullable Sector active) {
        if (mode == GameMode.BREAKTHROUGH) {
            for (Sector sector : new Sector[]{active, ownBaseSector(team)}) {
                if (sector == null) {
                    continue;
                }
                RoleSpawn sectorSpawn = team == attackerTeam
                        ? new RoleSpawn(sector.getAttackerSpawnDim(), sector.getAttackerSpawnPos())
                        : new RoleSpawn(sector.getDefenderSpawnDim(), sector.getDefenderSpawnPos());
                if (sectorSpawn.isSet()) {
                    return sectorSpawn;
                }
            }
        }
        return team == Team.A ? new RoleSpawn(spawnADim, spawnAPos) : new RoleSpawn(spawnBDim, spawnBPos);
    }

    /**
     * Teleports one player to their role's spawn ({@link #resolveRoleSpawn}), or the world spawn
     * if unset. Used both at round start and as the "team spawn" respawn choice offered via
     * {@link ConquestRespawnChoiceProvider}.
     */
    void teleportToRoleSpawn(ServerPlayer player, Team team) {
        MinecraftServer server = player.server;
        RoleSpawn roleSpawn = resolveRoleSpawn(team);
        ResourceKey<Level> dim = roleSpawn.dim();
        BlockPos pos = roleSpawn.pos();
        ServerLevel targetLevel;
        if (dim == null || pos == null) {
            targetLevel = server.overworld();
            pos = targetLevel.getSharedSpawnPos();
        } else {
            targetLevel = server.getLevel(dim);
            if (targetLevel == null) {
                targetLevel = server.overworld();
                pos = targetLevel.getSharedSpawnPos();
            }
        }
        BlockPos safe = TeleportHelper.findSafeSpot(targetLevel, pos);
        player.teleportTo(targetLevel, safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5,
                Set.of(), player.getYRot(), player.getXRot());
    }

    // --- team respawn beacon ---

    /** One-per-team active beacon: expires after teamBeaconLifetimeSeconds, not persisted across restarts. */
    private static final class TeamBeacon {
        final ResourceKey<Level> dim;
        final BlockPos pos;
        int secondsRemaining;

        TeamBeacon(ResourceKey<Level> dim, BlockPos pos, int secondsRemaining) {
            this.dim = dim;
            this.pos = pos;
            this.secondsRemaining = secondsRemaining;
        }
    }

    private final Map<Team, TeamBeacon> teamBeacons = new EnumMap<>(Team.class);

    /**
     * Places (or replaces) {@code team}'s respawn beacon at {@code pos}, active for teamBeaconLifetimeSeconds,
     * and tells the placer's team where it is.
     */
    public void placeTeamBeacon(Team team, ServerLevel level, BlockPos pos, ServerPlayer placer) {
        teamBeacons.put(team, new TeamBeacon(level.dimension(), pos.immutable(), Config.TEAM_BEACON_LIFETIME_SECONDS.get()));
        notifyTeam(level.getServer(), team, Component.translatable("conquest.msg.team_beacon_placed_team",
                placer.getName(), pos.getX(), pos.getY(), pos.getZ()).withStyle(ChatFormatting.GOLD));
    }

    /** System chat message to every online player currently on {@code team}. */
    private void notifyTeam(MinecraftServer server, Team team, Component message) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (teamOf(player.getUUID()) == team) {
                player.sendSystemMessage(message);
            }
        }
    }

    @Nullable
    public ResourceKey<Level> getTeamBeaconDim(Team team) {
        TeamBeacon beacon = teamBeacons.get(team);
        return beacon == null ? null : beacon.dim;
    }

    @Nullable
    public BlockPos getTeamBeaconPos(Team team) {
        TeamBeacon beacon = teamBeacons.get(team);
        return beacon == null ? null : beacon.pos;
    }

    /**
     * Teleports the player to their team's active respawn beacon, if any. False (no-op) if none
     * is active. Called from {@link ConquestRespawnChoiceProvider#onChosen} when the player picks
     * the beacon option in squadtp's respawn chooser.
     */
    boolean teleportToTeamBeacon(ServerPlayer player, Team team) {
        TeamBeacon beacon = teamBeacons.get(team);
        if (beacon == null) {
            return false;
        }
        ServerLevel level = player.server.getLevel(beacon.dim);
        if (level == null) {
            return false;
        }
        BlockPos safe = TeleportHelper.findSafeSpot(level, beacon.pos);
        player.teleportTo(level, safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5,
                Set.of(), player.getYRot(), player.getXRot());
        return true;
    }

    /**
     * Teleports the player to a specific capture point. False (no-op) if its dimension isn't
     * loaded. Called from {@link ConquestRespawnChoiceProvider#onChosen} when the player picks
     * that point in squadtp's respawn chooser.
     */
    boolean teleportToPoint(ServerPlayer player, CapturePoint point) {
        ServerLevel level = player.server.getLevel(point.getDimension());
        if (level == null) {
            return false;
        }
        BlockPos safe = TeleportHelper.findSafeSpot(level, point.getPos());
        player.teleportTo(level, safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5,
                Set.of(), player.getYRot(), player.getXRot());
        return true;
    }

    /**
     * Once per second while a round is running: counts down every active beacon, clearing expired ones
     * and warning the team teamBeaconWarnSeconds before expiry.
     */
    private void tickTeamBeacons(MinecraftServer server) {
        int warn = Config.TEAM_BEACON_WARN_SECONDS.get();
        var it = teamBeacons.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            // Read the key first: an EnumMap entry throws IllegalStateException once it.remove() has run.
            Team team = entry.getKey();
            int remaining = --entry.getValue().secondsRemaining;
            if (remaining <= 0) {
                it.remove();
                notifyTeam(server, team, Component.translatable("conquest.msg.team_beacon_expired")
                        .withStyle(ChatFormatting.GOLD));
            } else if (warn > 0 && remaining == warn) {
                notifyTeam(server, team, Component.translatable("conquest.msg.team_beacon_expiring", warn)
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
    }

    /** Forced end with no winner, or cancels a pending countdown: valid from STARTING or IN_PROGRESS. */
    public boolean stop(MinecraftServer server) {
        if (state != RoundState.STARTING && state != RoundState.IN_PROGRESS) {
            return false;
        }
        boolean wasStarting = state == RoundState.STARTING;
        // Only once the round was actually in progress - cancelling the "Get Ready!" countdown
        // means combat never happened, so there's no round to have earned points for yet.
        if (!wasStarting) {
            awardClassloadoutPoints(server, uuid -> false);
            lastRoundTeams.clear();
            lastRoundTeams.putAll(playerTeams);
        }
        state = RoundState.WAITING;
        setDirty();
        broadcast(server, Component.translatable(wasStarting ? "conquest.msg.start_cancelled" : "conquest.msg.stopped")
                .withStyle(ChatFormatting.YELLOW));
        return true;
    }

    /** Manual ENDED -> WAITING transition, skipping the resultDisplaySeconds wait. */
    public boolean reset() {
        if (state != RoundState.ENDED) {
            return false;
        }
        state = RoundState.WAITING;
        setDirty();
        return true;
    }

    // --- game loop (called once per second from ServerEvents) ---

    /** Alive, non-spectator, team-assigned players inside one point's capture radius. */
    private record PointOccupancy(int countA, int countB, Set<UUID> inZone) {
        boolean contested() {
            return countA > 0 && countB > 0;
        }

        /** The side with more players in the zone, which moves the flag; NEUTRAL when even or empty. */
        Team pushingTeam() {
            return countA > countB ? Team.A : countB > countA ? Team.B : Team.NEUTRAL;
        }
    }

    private static final PointOccupancy EMPTY_OCCUPANCY = new PointOccupancy(0, 0, Set.of());

    private PointOccupancy computeOccupancy(MinecraftServer server, CapturePoint point) {
        int countA = 0;
        int countB = 0;
        Set<UUID> inZone = new HashSet<>();
        double radiusSq = (double) point.getRadius() * point.getRadius();
        BlockPos pos = point.getPos();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.level().dimension() != point.getDimension()
                    || player.isSpectator() || !player.isAlive()
                    || ReviveSystem.isDowned(player.getUUID())) {
                continue;
            }
            if (player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) > radiusSq) {
                continue;
            }
            inZone.add(player.getUUID());
            Team team = teamOf(player.getUUID());
            if (team == Team.A) {
                countA++;
            } else if (team == Team.B) {
                countB++;
            }
        }
        return new PointOccupancy(countA, countB, inZone);
    }

    /**
     * False if the opposing team currently has anyone alive inside {@code point}'s capture
     * radius — i.e. the point is contested (both teams present) or actively being torn down by
     * the enemy alone. Used to keep contested/threatened points off the respawn choice list (see
     * {@link ConquestRespawnChoiceProvider}); has nothing to do with capture progress itself.
     */
    public boolean isPointSpawnSafe(MinecraftServer server, CapturePoint point) {
        PointOccupancy occ = computeOccupancy(server, point);
        Team enemy = point.getOwner().opponent();
        int enemyCount = enemy == Team.A ? occ.countA() : occ.countB();
        return enemyCount == 0;
    }

    /**
     * True unless a hostile mob or an opposing-team player is near {@code pos} (squadtp's
     * {@link TeleportHelper#isDestinationDangerous}). Used to keep the team spawn/spawn 2/beacon
     * options off the respawn choice list when they'd drop the player into active combat, same
     * purpose as {@link #isPointSpawnSafe} for capture points.
     */
    public boolean isDestinationSafe(ServerPlayer player, ResourceKey<Level> dim, BlockPos pos) {
        ServerLevel level = player.server.getLevel(dim);
        return level == null || !TeleportHelper.isDestinationDangerous(level, pos, player);
    }

    /**
     * Runs one point's capture tick: occupancy, flag advance/neutralize/capture, flag-pole
     * recolor. Shared by conquest (every point) and breakthrough (only the active sector's
     * points). Null if the point's dimension isn't loaded.
     */
    @Nullable
    private PointOccupancy tickOnePoint(MinecraftServer server, CapturePoint point) {
        ServerLevel level = server.getLevel(point.getDimension());
        if (level == null) {
            return null;
        }
        // Downed players (squadtp revive system) cannot capture.
        PointOccupancy occ = computeOccupancy(server, point);

        // The larger side advances at the rate of its surplus; equal numbers = contested; empty = hold.
        Team holder = occ.pushingTeam();
        if (holder != Team.NEUTRAL) {
            int surplus = Math.abs(occ.countA() - occ.countB());
            double rate = Config.CAPTURE_RATE_PER_SECOND.get()
                    * Math.min(surplus, Config.CAPTURE_RATE_MAX_PLAYERS.get());
            CapturePoint.CaptureEvent event = point.advance(holder, rate);
            setDirty();
            if (event == CapturePoint.CaptureEvent.CAPTURED) {
                announceFront(server, holder, NoticePacket.Kind.POINT_TAKEN, NoticePacket.Kind.POINT_LOST, point.getName(),
                        Component.translatable("conquest.msg.captured", holder.display(), point.getName()).withStyle(ChatFormatting.GOLD));
                for (UUID uuid : occ.inZone()) {
                    if (teamOf(uuid) == holder) {
                        recordCapture(uuid);
                        ServerPlayer capturer = server.getPlayerList().getPlayer(uuid);
                        if (capturer != null) {
                            NetworkHandler.send(capturer, new NoticePacket(NoticePacket.Kind.CAPTURE,
                                    point.getName(), Config.SCORE_PER_CAPTURE.get(), 0));
                        }
                    }
                }
                if (mode == GameMode.BREAKTHROUGH && holder == attackerTeam) {
                    sectorSecondsRemaining += Config.BT_SECTOR_TIME_EXTENSION_ON_CAPTURE.get();
                }
            } else if (event == CapturePoint.CaptureEvent.NEUTRALIZED) {
                broadcast(server, Component.translatable("conquest.msg.neutralized", point.getName())
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
        FlagPole.update(level, point);
        return occ;
    }

    /**
     * King of the Hill per-second logic (no flag capture in this mode): the active hill's lone
     * holder team scores a point (ticketsA/ticketsB, counting up), then the rotation clock runs,
     * announcing the next hill {@code kothAnnounceSeconds} ahead of the move.
     */
    private void tickKoth(MinecraftServer server, Map<String, PointOccupancy> occupancyByPoint) {
        if (!points.containsKey(kothHill)) {
            // The hill was deleted mid-round: move on to another point right away.
            String replacement = randomKothHill(null);
            if (replacement == null) {
                return;
            }
            switchKothHill(server, replacement);
        }
        CapturePoint hill = points.get(kothHill);
        PointOccupancy occ = computeOccupancy(server, hill);
        occupancyByPoint.put(hill.getName(), occ);
        // One team alone holds it; contested or empty scores nothing.
        if (occ.countA() > 0 ^ occ.countB() > 0) {
            Team holder = occ.countA() > 0 ? Team.A : Team.B;
            if (holder == Team.A) {
                ticketsA++;
            } else {
                ticketsB++;
            }
            if (tickets(holder) >= Config.KOTH_TARGET_SCORE.get()) {
                endRound(server, holder);
                return;
            }
        }

        if (--kothSecondsToRotate <= 0) {
            String next = kothNextHill != null && points.containsKey(kothNextHill) ? kothNextHill : randomKothHill(kothHill);
            if (next != null) {
                switchKothHill(server, next);
            } else {
                kothSecondsToRotate = Config.KOTH_ROTATION_SECONDS.get();
            }
        }
        // Also reached right after a switch, so an announce time >= the rotation time warns at once.
        int announce = Config.KOTH_ANNOUNCE_SECONDS.get();
        if (kothNextHill == null && announce > 0 && kothSecondsToRotate <= announce) {
            kothNextHill = randomKothHill(kothHill);
            if (kothNextHill != null) {
                Component message = Component.translatable("conquest.msg.koth_next", kothNextHill, kothSecondsToRotate)
                        .withStyle(ChatFormatting.YELLOW);
                broadcast(server, message);
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    player.displayClientMessage(message, true);
                }
            }
        }
        setDirty();
    }

    private void switchKothHill(MinecraftServer server, String name) {
        kothHill = name;
        kothNextHill = null;
        kothSecondsToRotate = Config.KOTH_ROTATION_SECONDS.get();
        Component message = Component.translatable("conquest.msg.koth_moved", name).withStyle(ChatFormatting.GOLD);
        broadcast(server, message);
        broadcastTitle(server, message, Component.empty());
    }

    /** A random capture point other than {@code except}; null if there is none. */
    @Nullable
    private String randomKothHill(@Nullable String except) {
        List<String> names = new ArrayList<>(points.keySet());
        names.remove(except);
        return names.isEmpty() ? null : names.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(names.size()));
    }

    public String getKothHill() {
        return kothHill;
    }

    @Nullable
    public String getKothNextHill() {
        return kothNextHill;
    }

    public int getKothSecondsToRotate() {
        return kothSecondsToRotate;
    }

    /** Breakthrough per-second logic: active sector's capture points, sector clock, front-line zones, win checks. */
    private void tickBreakthrough(MinecraftServer server, Map<String, PointOccupancy> occupancyByPoint) {
        Sector sector = currentSector();
        if (isRetreating()) {
            tickRetreat(server);
            if (currentSector() != null) {
                checkSectorFrontZones(server, currentSector());
            }
        } else if (sector != null) {
            for (String name : sector.getPointNames()) {
                CapturePoint point = points.get(name);
                if (point == null) {
                    continue;
                }
                PointOccupancy occ = tickOnePoint(server, point);
                if (occ != null) {
                    occupancyByPoint.put(name, occ);
                }
            }
            boolean cleared = sector.getPointNames().stream()
                    .map(points::get)
                    .filter(Objects::nonNull)
                    .allMatch(p -> p.getOwner() == attackerTeam);
            if (cleared) {
                captureSector(server);
            }
            // Re-fetch: captureSector() may have just moved activeSectorNumber past `sector`.
            Sector nowActive = currentSector();
            if (nowActive != null) {
                checkSectorFrontZones(server, nowActive);
            }
        }

        if (state == RoundState.IN_PROGRESS) {
            // Base areas are rear zones for the whole round: the enemy side is executed there.
            Sector attackerBase = baseSector(Sector.Role.ATTACKER_BASE);
            if (attackerBase != null) {
                checkZoneIntrusion(server, attackerTeam, attackerBase.getCombatAreaDim(), attackerBase.getCombatAreaMin(), attackerBase.getCombatAreaMax(), "base-attacker", currentSector());
            }
            Sector defenderBase = baseSector(Sector.Role.DEFENDER_BASE);
            if (defenderBase != null) {
                checkZoneIntrusion(server, defenderTeam(), defenderBase.getCombatAreaDim(), defenderBase.getCombatAreaMin(), defenderBase.getCombatAreaMax(), "base-defender", currentSector());
            }
        }

        if (state == RoundState.IN_PROGRESS && !isRetreating() && --sectorSecondsRemaining <= 0) {
            endRound(server, defenderTeam());
        }

        if (state == RoundState.IN_PROGRESS && attackerTickets <= 0
                && pendingAttackerRespawns.isEmpty() && countAliveAttackers(server) == 0) {
            endRound(server, defenderTeam());
        }
        setDirty();
    }

    /**
     * The active sector's combat area is the current front line. The sector behind it (already
     * cleared) doubles as the attacker's rear zone — defenders lingering there are executed, same
     * as a home zone. The sector ahead of it (not yet reachable) doubles as the defender's rear
     * zone — attackers lingering there are executed. Both roll forward automatically as
     * {@link #advanceSector} moves to the next sector, with no separate zones to configure.
     */
    private void checkSectorFrontZones(MinecraftServer server, Sector active) {
        // Base sectors are skipped here: tickBreakthrough already runs their zone check every second,
        // and a second pass would double-count the same player's intrusion time.
        Integer prevNumber = previousNormalSector(active.getNumber());
        if (prevNumber != null) {
            Sector prev = sectors.get(prevNumber);
            checkZoneIntrusion(server, attackerTeam, prev.getCombatAreaDim(), prev.getCombatAreaMin(), prev.getCombatAreaMax(), "front-rear", active);
        }
        Integer nextNumber = nextNormalSector(active.getNumber());
        if (nextNumber != null) {
            Sector next = sectors.get(nextNumber);
            checkZoneIntrusion(server, defenderTeam(), next.getCombatAreaDim(), next.getCombatAreaMin(), next.getCombatAreaMax(), "front-ahead", active);
        }
    }

    /**
     * The attackers own every point of the active sector: ends the round if it was the last one, otherwise awards
     * the ticket bonus and starts the retreat phase. The sector stays active until {@link #tickRetreat} advances
     * it, so the front zones keep attackers out of the next sector meanwhile.
     */
    private void captureSector(MinecraftServer server) {
        if (nextNormalSector(activeSectorNumber) == null) {
            endRound(server, attackerTeam);
            return;
        }
        int ticketBonus = Config.BT_TICKETS_PER_SECTOR_CAPTURE.get();
        attackerTickets += ticketBonus;
        attackerTicketsMax += ticketBonus;
        announceFront(server, attackerTeam, NoticePacket.Kind.SECTOR_TAKEN, NoticePacket.Kind.SECTOR_LOST,
                String.valueOf(activeSectorNumber), Component.translatable("conquest.msg.sector_captured",
                        activeSectorNumber, ticketBonus).withStyle(ChatFormatting.GOLD));
        retreatSecondsRemaining = Config.BT_SECTOR_RETREAT_SECONDS.get();
        setDirty();
        if (retreatSecondsRemaining <= 0) {
            advanceSector(server);
        }
    }

    private boolean isRetreating() {
        return state == RoundState.IN_PROGRESS && mode == GameMode.BREAKTHROUGH && retreatSecondsRemaining > 0;
    }

    /** The sector the defenders are falling back to. */
    @Nullable
    private Sector retreatTarget() {
        Integer next = nextNormalSector(activeSectorNumber);
        return next == null ? null : sectors.get(next);
    }

    /**
     * Advances the front once time runs out or no living, non-downed defender is left to retreat. Until then the
     * defenders still falling back are spotted for the attackers; at time-up, those left in the captured sector die.
     */
    private void tickRetreat(MinecraftServer server) {
        retreatSecondsRemaining--;
        List<ServerPlayer> stragglers = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (teamOf(player.getUUID()) == defenderTeam() && player.isAlive() && !player.isSpectator()
                    && !hasRetreated(player)) {
                stragglers.add(player);
            }
        }
        boolean timeUp = retreatSecondsRemaining <= 0;
        if (timeUp || stragglers.stream().allMatch(p -> ReviveSystem.isDowned(p.getUUID()))) {
            Sector captured = currentSector();
            advanceSector(server);
            if (timeUp) {
                for (ServerPlayer player : stragglers) {
                    if (isInCombatArea(player, captured)) {
                        player.hurt(player.damageSources().genericKill(), Float.MAX_VALUE);
                    }
                }
            }
            return;
        }
        for (ServerPlayer target : stragglers) {
            SpotPacket packet = new SpotPacket(target.getUUID(), target.getGameProfile().getName(),
                    target.level().dimension().location(), target.blockPosition(), 30);
            for (ServerPlayer viewer : server.getPlayerList().getPlayers()) {
                if (teamOf(viewer.getUUID()) == attackerTeam) {
                    NetworkHandler.send(viewer, packet);
                }
            }
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Team team = teamOf(player.getUUID());
            if (team == attackerTeam) {
                player.displayClientMessage(Component.translatable("conquest.msg.retreat_attacker",
                        retreatSecondsRemaining, Config.BT_RETREAT_KILL_TICKETS.get()).withStyle(ChatFormatting.GOLD), true);
            } else if (team == defenderTeam()) {
                player.displayClientMessage(Component.translatable("conquest.msg.retreat_defender",
                        retreatSecondsRemaining).withStyle(ChatFormatting.YELLOW), true);
            }
        }
    }

    private boolean hasRetreated(ServerPlayer player) {
        Sector next = retreatTarget();
        if (isInCombatArea(player, next) || isInCombatArea(player, ownBaseSector(defenderTeam()))) {
            return true;
        }
        // Next sector has no combat area to reach: leaving the captured one is enough.
        Sector captured = currentSector();
        return (next == null || next.getCombatAreaMin() == null || next.getCombatAreaMax() == null)
                && captured != null && captured.getCombatAreaMin() != null && captured.getCombatAreaMax() != null
                && !isInCombatArea(player, captured);
    }

    /** Moves the front to the next sector, or ends the round if there is none. */
    private void advanceSector(MinecraftServer server) {
        Integer next = nextNormalSector(activeSectorNumber);
        if (next == null) {
            endRound(server, attackerTeam);
            return;
        }
        int clearedNumber = activeSectorNumber;
        activeSectorNumber = next;
        sectorSecondsRemaining = currentSectorTimeLimit();
        sectorAreaGraceSecondsRemaining = Config.BT_SECTOR_AREA_TRANSITION_GRACE_SECONDS.get();
        retreatSecondsRemaining = 0;
        setDirty();
        announceFront(server, attackerTeam, NoticePacket.Kind.FRONT_PUSH, NoticePacket.Kind.FRONT_HOLD, "",
                Component.translatable("conquest.msg.sector_cleared", clearedNumber, sectorIndex(), sectorCount())
                        .withStyle(ChatFormatting.GOLD));
    }

    /** Banner for both teams, from each side's point of view; everyone else (spectators, console) gets {@code chat}. */
    private void announceFront(MinecraftServer server, Team winner, NoticePacket.Kind good, NoticePacket.Kind bad,
                               String name, Component chat) {
        server.sendSystemMessage(chat);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Team team = teamOf(player.getUUID());
            if (team.isCombatant()) {
                NetworkHandler.send(player, new NoticePacket(team == winner ? good : bad, name, 0, 0));
            } else {
                player.sendSystemMessage(chat);
            }
        }
    }

    private int countAliveAttackers(MinecraftServer server) {
        int count = 0;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (teamOf(player.getUUID()) == attackerTeam && player.isAlive() && !player.isSpectator()) {
                count++;
            }
        }
        return count;
    }

    /**
     * Called from {@link uk.iwaservice.squadtpconquest.ScoreEvents#onDeath} for every death
     * while a breakthrough round is running. Attacker deaths consume one ticket (none in the retreat phase) and mark the
     * player as owed an immediate respawn (see {@link #handleBreakthroughRespawn}); once tickets
     * run out, deaths are permanent for the round. Defender deaths are unlimited and not tracked
     * here.
     */
    public void handleBreakthroughDeath(UUID victim) {
        if (state != RoundState.IN_PROGRESS || mode != GameMode.BREAKTHROUGH || teamOf(victim) != attackerTeam) {
            return;
        }
        if (isRetreating() || attackerTickets > 0) {
            if (!isRetreating()) {
                attackerTickets--;
            }
            pendingAttackerRespawns.add(victim);
            setDirty();
        }
    }

    /**
     * Runs capture/ticket/win-condition logic for every point while IN_PROGRESS,
     * advances the result auto-reset countdown while ENDED, then always
     * broadcasts a fresh snapshot to every player so the GUI/HUD show live
     * data at any time.
     */
    public void tickSecond(MinecraftServer server) {
        tickRange(server);
        tickPendingTerrainRestore(server);

        Map<String, PointOccupancy> occupancyByPoint = new HashMap<>();

        if (state == RoundState.STARTING) {
            countdownSecondsRemaining--;
            confineToHomeZones(server);
            if (countdownSecondsRemaining <= 0) {
                state = RoundState.IN_PROGRESS;
                setDirty();
                announceStarted(server);
            } else {
                setDirty();
                broadcastCountdownTitle(server, countdownSecondsRemaining);
            }
        } else if (state == RoundState.IN_PROGRESS) {
            roundElapsedSeconds++;

            if (mode == GameMode.CONQUEST && !points.isEmpty()) {
                for (CapturePoint point : points.values()) {
                    PointOccupancy occ = tickOnePoint(server, point);
                    if (occ != null) {
                        occupancyByPoint.put(point.getName(), occ);
                    }
                }

                // Ticket bleed: scales with how many more points the leading team owns.
                // Equal ownership (including 0-0) is a stalemate — nobody bleeds.
                if (++bleedCounter >= Config.TICKET_BLEED_INTERVAL.get()) {
                    bleedCounter = 0;
                    int diff = countOwned(Team.A) - countOwned(Team.B);
                    if (diff > 0) {
                        drainTickets(server, Team.B, Config.TICKET_BLEED_AMOUNT.get() * diff);
                    } else if (diff < 0) {
                        drainTickets(server, Team.A, Config.TICKET_BLEED_AMOUNT.get() * -diff);
                    }
                }
            } else if (mode == GameMode.BREAKTHROUGH) {
                tickBreakthrough(server, occupancyByPoint);
            } else if (mode == GameMode.KOTH) {
                tickKoth(server, occupancyByPoint);
            }

            if (mode != GameMode.SQUAD_DM) {
                tickHomeZones(server);
            }
            tickBoundary(server);
            tickTeamBeacons(server);

            // Squad Deathmatch: the round ends once at most one squad still has anyone online.
            if (state == RoundState.IN_PROGRESS && mode == GameMode.SQUAD_DM) {
                Set<Integer> onlineSquads = new HashSet<>();
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    Integer squad = sdmSquadOf(player.getUUID());
                    if (squad != null) {
                        onlineSquads.add(squad);
                    }
                }
                if (onlineSquads.size() <= 1) {
                    endSdmRound(server, onlineSquads.isEmpty() ? null : onlineSquads.iterator().next());
                }
            }

            // Team-empty check (only if the round is still running after the checks above).
            if (state == RoundState.IN_PROGRESS && mode != GameMode.SQUAD_DM && Config.END_ON_TEAM_EMPTY.get()) {
                if (onlineCount(server, Team.A) == 0) {
                    endRound(server, Team.B);
                } else if (onlineCount(server, Team.B) == 0) {
                    endRound(server, Team.A);
                }
            }

            // Time limit: higher tickets win, equal tickets draw. Breakthrough has its own
            // sector-timer-based ending instead (ticketsA/B are unused in that mode).
            int limit = Config.ROUND_TIME_LIMIT_SECONDS.get();
            if (state == RoundState.IN_PROGRESS && mode != GameMode.BREAKTHROUGH && limit > 0 && roundElapsedSeconds >= limit) {
                if (mode == GameMode.SQUAD_DM) {
                    // Most kills wins; a tie at the top is a draw.
                    int topKills = -1;
                    Integer topSquad = null;
                    for (Map.Entry<Integer, Integer> e : sdmKills.entrySet()) {
                        if (e.getValue() > topKills) {
                            topKills = e.getValue();
                            topSquad = e.getKey();
                        } else if (e.getValue() == topKills) {
                            topSquad = null;
                        }
                    }
                    endSdmRound(server, topSquad);
                } else {
                    Team winner = ticketsA > ticketsB ? Team.A : ticketsB > ticketsA ? Team.B : null;
                    endRound(server, winner);
                }
            }
        } else if (state == RoundState.ENDED) {
            resultElapsedSeconds++;
            if (Config.AUTO_RESET_AFTER_RESULT.get() && resultElapsedSeconds >= Config.RESULT_DISPLAY_SECONDS.get()) {
                state = RoundState.WAITING;
                setDirty();
            }
        }

        // Each player only gets a packet when it differs from what they were last sent. The scoreboard
        // timer is excluded from that comparison: the client extrapolates it while the round runs.
        ConquestScoreboardPacket scoreboard = buildScoreboardPacket(server);
        ScoreboardKey scoreboardKey = new ScoreboardKey(state, scoreboard.entries());
        ConquestZonesPacket zones = buildZonesPacket();
        List<ConquestSyncPacket.SdmSquadStatus> sdmStatuses = buildSdmSquadStatuses(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID id = player.getUUID();
            ConquestSyncPacket sync = buildSyncPacket(player, occupancyByPoint, sdmStatuses, false);
            if (!sync.equals(lastSync.put(id, sync))) {
                NetworkHandler.send(player, sync);
            }
            sendScoreboardIfChanged(player, scoreboard, scoreboardKey);
            if (!zones.equals(lastZones.put(id, zones))) {
                NetworkHandler.send(player, zones);
            }
            syncAdminInfo(player);
        }
    }

    private void sendScoreboardIfChanged(ServerPlayer player, ConquestScoreboardPacket scoreboard, ScoreboardKey key) {
        if (!key.equals(lastScoreboard.put(player.getUUID(), key))) {
            NetworkHandler.send(player, scoreboard);
        }
    }

    /** Pushes the current scoreboard to everyone now (round end), so the result screen sees the final kill. */
    private void pushScoreboard(MinecraftServer server) {
        ConquestScoreboardPacket scoreboard = buildScoreboardPacket(server);
        ScoreboardKey key = new ScoreboardKey(state, scoreboard.entries());
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            sendScoreboardIfChanged(player, scoreboard, key);
        }
    }

    /** Opens the result screen on every client (not sent for a forced /conquest stop). */
    private void sendRoundResult(MinecraftServer server, Team winner, int sdmWinner, Component subtitle) {
        pushScoreboard(server);
        RoundResultPacket packet = new RoundResultPacket(winner, sdmWinner, subtitle);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            NetworkHandler.send(player, packet);
        }
    }

    /** Drops what a player was last sent, so they get fresh packets when they rejoin. */
    public void forgetSent(UUID player) {
        lastSync.remove(player);
        lastScoreboard.remove(player);
        lastZones.remove(player);
        lastAdminInfo.remove(player);
    }

    // --- admin screens ---

    /** Everything the admin screens show; the readiness checks only while a round can be started. */
    public AdminInfoPacket buildAdminInfo(ServerPlayer viewer, boolean openAreaMenu) {
        MinecraftServer server = viewer.server;
        BlockPos[] corners = ZoneSelection.corners(viewer);
        List<String> areasSet = new ArrayList<>();
        if (getZoneMin(Team.A) != null) {
            areasSet.add("zone_a");
        }
        if (getZoneMin(Team.B) != null) {
            areasSet.add("zone_b");
        }
        if (getBoundaryMin() != null) {
            areasSet.add("boundary");
        }
        if (hasTerrainArea()) {
            areasSet.add("terrain");
        }
        if (getRangeMin() != null) {
            areasSet.add("range");
        }
        int zone = 1;
        while (protectZones.containsKey("zone" + zone) || spawnZones.containsKey("zone" + zone)) {
            zone++;
        }
        List<AdminInfoPacket.SectorInfo> sectorInfos = sectors.values().stream()
                .map(s -> new AdminInfoPacket.SectorInfo(s.getNumber(), s.getRole(), s.getCombatAreaMin() != null))
                .toList();
        // Unassigned players first, then by team.
        List<AdminInfoPacket.PlayerInfo> players = server.getPlayerList().getPlayers().stream()
                .map(p -> new AdminInfoPacket.PlayerInfo(p.getGameProfile().getName(), teamOf(p.getUUID())))
                .sorted(Comparator.comparing((AdminInfoPacket.PlayerInfo p) -> p.team() != Team.NEUTRAL)
                        .thenComparing(AdminInfoPacket.PlayerInfo::team)
                        .thenComparing(AdminInfoPacket.PlayerInfo::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
        return new AdminInfoPacket(openAreaMenu, corners[0], corners[1], areasSet, "zone" + zone,
                List.copyOf(getPresetNames()), sectorInfos, players,
                state == RoundState.WAITING ? readinessChecks(server) : List.of());
    }

    /** Start blockers first, then warnings about setups that start but probably don't play as intended. */
    private List<AdminInfoPacket.Check> readinessChecks(MinecraftServer server) {
        List<AdminInfoPacket.Check> checks = new ArrayList<>();
        for (StartResult problem : startProblems(server)) {
            checks.add(new AdminInfoPacket.Check(true, problem.message()));
        }
        if (mode == GameMode.BREAKTHROUGH) {
            for (Sector sector : sectors.values()) {
                int number = sector.getNumber();
                BlockPos min = sector.getCombatAreaMin();
                BlockPos max = sector.getCombatAreaMax();
                if (sector.getRole() != Sector.Role.NORMAL) {
                    if (min == null || max == null) {
                        checks.add(warning("conquest.check.base_no_area", number));
                    }
                    continue;
                }
                if (sector.getPointNames().isEmpty()) {
                    checks.add(warning("conquest.check.sector_no_point", number));
                }
                for (Team team : new Team[]{attackerTeam, defenderTeam()}) {
                    if (!roleSpawnAt(team, sector).isSet()) {
                        checks.add(warning("conquest.check.sector_no_spawn", number, team.display()));
                    }
                }
                if (min == null || max == null) {
                    if (boundaryDim == null || getBoundaryMin() == null) {
                        checks.add(warning("conquest.check.sector_no_area", number));
                    }
                    continue;
                }
                BoundingBox area = BoundingBox.fromCorners(min, max);
                for (String name : sector.getPointNames()) {
                    CapturePoint point = points.get(name);
                    if (point != null && (!point.getDimension().equals(sector.getCombatAreaDim()) || !area.isInside(point.getPos()))) {
                        checks.add(warning("conquest.check.point_outside_area", name, number));
                    }
                }
            }
        } else if (mode != GameMode.SQUAD_DM) {
            for (Team team : new Team[]{Team.A, Team.B}) {
                if (!resolveRoleSpawn(team).isSet()) {
                    checks.add(warning("conquest.check.no_spawn", team.display()));
                }
            }
        }
        int unassigned = onlineCount(server, Team.NEUTRAL);
        if (unassigned > 0) {
            checks.add(warning("conquest.check.unassigned", unassigned));
        }
        return checks;
    }

    private static AdminInfoPacket.Check warning(String key, Object... args) {
        return new AdminInfoPacket.Check(false, Component.translatable(key, args));
    }

    /** Sends an OP their admin info if it differs from what they were last sent. */
    public void syncAdminInfo(ServerPlayer player) {
        if (!player.hasPermissions(2)) {
            return;
        }
        AdminInfoPacket info = buildAdminInfo(player, false);
        if (!info.equals(lastAdminInfo.put(player.getUUID(), info))) {
            NetworkHandler.send(player, info);
        }
    }

    /** Opens the area screen on an OP's client with fresh admin info. */
    public void openAreaMenu(ServerPlayer player) {
        if (!player.hasPermissions(2)) {
            player.displayClientMessage(Component.translatable("conquest.msg.wand_op_only").withStyle(ChatFormatting.RED), true);
            return;
        }
        lastAdminInfo.put(player.getUUID(), buildAdminInfo(player, false));
        NetworkHandler.send(player, buildAdminInfo(player, true));
    }

    /** Every zone outline other than capture point rings, for clients to trace with particles. */
    private ConquestZonesPacket buildZonesPacket() {
        List<ConquestZonesPacket.Box> boxes = new ArrayList<>();
        List<ConquestZonesPacket.Ring> rings = new ArrayList<>();
        for (Team team : new Team[]{Team.A, Team.B}) {
            addBox(boxes, getZoneDim(team), getZoneMin(team), getZoneMax(team), team.zoneRgb());
        }
        for (ProtectZone zone : getProtectZones()) {
            addBox(boxes, zone.getDim(), zone.getMin(), zone.getMax(), Team.NEUTRAL.zoneRgb());
        }
        if (mode == GameMode.BREAKTHROUGH) {
            for (Sector base : sectors.values()) {
                if (base.getRole() != Sector.Role.NORMAL) {
                    Team owner = base.getRole() == Sector.Role.ATTACKER_BASE ? attackerTeam : defenderTeam();
                    addBox(boxes, base.getCombatAreaDim(), base.getCombatAreaMin(), base.getCombatAreaMax(), owner.zoneRgb());
                }
            }
        }
        for (SpawnZone zone : getSpawnZones()) {
            addBox(boxes, zone.getDim(), zone.getMin(), zone.getMax(), SPAWN_ZONE_RGB);
        }
        boolean breakthrough = mode == GameMode.BREAKTHROUGH;
        Sector activeSector = currentSector();
        if (activeSector != null && activeSector.getCombatAreaDim() != null
                && activeSector.getCombatAreaMin() != null && activeSector.getCombatAreaMax() != null) {
            addBox(boxes, activeSector.getCombatAreaDim(), activeSector.getCombatAreaMin(), activeSector.getCombatAreaMax(),
                    breakthrough ? COMBAT_AREA_RGB : Team.NEUTRAL.zoneRgb(), breakthrough);
        } else {
            addBox(boxes, getBoundaryDim(), getBoundaryMin(), getBoundaryMax(),
                    breakthrough ? COMBAT_AREA_RGB : Team.NEUTRAL.zoneRgb(), breakthrough);
        }
        Sector next = isRetreating() ? retreatTarget() : null;
        if (next != null) {
            // Where the defenders fall back to, and where the attackers can't go yet.
            addBox(boxes, next.getCombatAreaDim(), next.getCombatAreaMin(), next.getCombatAreaMax(), defenderTeam().zoneRgb(), true);
        }
        addBox(boxes, getTerrainDim(), getTerrainMin(), getTerrainMax(), TERRAIN_ZONE_RGB);
        for (Team team : new Team[]{Team.A, Team.B}) {
            ResourceKey<Level> dim = getTeamBeaconDim(team);
            BlockPos pos = getTeamBeaconPos(team);
            if (dim != null && pos != null) {
                rings.add(new ConquestZonesPacket.Ring(dim.location(), pos, BEACON_VISUAL_RADIUS, team.zoneRgb()));
            }
        }
        addBox(boxes, getRangeDim(), getRangeMin(), getRangeMax(), Team.RANGE.zoneRgb());
        return new ConquestZonesPacket(boxes, rings);
    }

    private static void addBox(List<ConquestZonesPacket.Box> boxes, @Nullable ResourceKey<Level> dim,
                               @Nullable BlockPos min, @Nullable BlockPos max, int rgb) {
        addBox(boxes, dim, min, max, rgb, false);
    }

    private static void addBox(List<ConquestZonesPacket.Box> boxes, @Nullable ResourceKey<Level> dim,
                               @Nullable BlockPos min, @Nullable BlockPos max, int rgb, boolean wall) {
        if (dim != null && min != null && max != null) {
            boxes.add(new ConquestZonesPacket.Box(dim.location(), min, max, rgb, wall));
        }
    }

    /**
     * Full online-player roster with kills/deaths/revives/score, for the scoreboard screen.
     *
     * <p>While {@code WAITING}/{@code ENDED} with a {@link #lastRoundTeams} snapshot on hand, team
     * membership comes from that snapshot instead of each player's live team - otherwise, as soon
     * as anyone left their combat team after the match (heading off to do something else), their
     * still-intact round score would silently vanish from both team columns, even though nothing
     * about the match's outcome changed. A player who wasn't part of that round (e.g. joined after
     * it ended) has no snapshot entry and is skipped, same as {@code Team.NEUTRAL} below.
     */
    private ConquestScoreboardPacket buildScoreboardPacket(MinecraftServer server) {
        List<ConquestScoreboardPacket.Entry> entries = new ArrayList<>();
        boolean useLastRoundTeams = showingFinishedRound();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Team team = useLastRoundTeams ? lastRoundTeams.get(player.getUUID()) : teamOf(player.getUUID());
            if (team == null || team == Team.NEUTRAL) {
                continue;
            }
            PlayerScore s = scores.get(player.getUUID());
            int kills = s == null ? 0 : s.kills;
            int deaths = s == null ? 0 : s.deaths;
            int revives = s == null ? 0 : s.revives;
            int captures = s == null ? 0 : s.captures;
            PlayerScore lifetime = lifetimeScores.get(player.getUUID());
            int lifetimeKills = lifetime == null ? 0 : lifetime.kills;
            int lifetimeDeaths = lifetime == null ? 0 : lifetime.deaths;
            int lifetimeRevives = lifetime == null ? 0 : lifetime.revives;
            int lifetimeCaptures = lifetime == null ? 0 : lifetime.captures;
            int lifetimeWins = lifetime == null ? 0 : lifetime.wins;
            int lifetimeLosses = lifetime == null ? 0 : lifetime.losses;
            ChatFormatting nameColor = nameColors.get(player.getUUID());
            Integer nameColorRgb = nameColor == null ? null : nameColor.getColor();
            Integer sdmSquad = sdmSquadForResults(player.getUUID());
            entries.add(new ConquestScoreboardPacket.Entry(player.getUUID(), player.getGameProfile().getName(),
                    team, kills, deaths, revives, captures, totalScore(player.getUUID()),
                    lifetimeKills, lifetimeDeaths, lifetimeRevives, lifetimeCaptures, lifetimeWins, lifetimeLosses,
                    totalLifetimeScore(player.getUUID()),
                    nameColorRgb == null ? 0 : nameColorRgb, sdmSquad == null ? 0 : sdmSquad));
        }
        return new ConquestScoreboardPacket(roundElapsedSeconds, entries);
    }

    /** Transitions IN_PROGRESS -> ENDED, announces the result and clears cross-round player state. */
    private void endRound(MinecraftServer server, @Nullable Team winner) {
        state = RoundState.ENDED;
        lastWinner = winner;
        lastSdmWinner = 0;
        resultElapsedSeconds = 0;
        lastRoundTeams.clear();
        lastRoundTeams.putAll(playerTeams);
        if (winner != null) {
            for (Map.Entry<UUID, Team> e : playerTeams.entrySet()) {
                if (e.getValue() == Team.A || e.getValue() == Team.B) {
                    PlayerScore lifetime = lifetimeScoreOf(e.getKey());
                    if (e.getValue() == winner) {
                        lifetime.wins++;
                    } else {
                        lifetime.losses++;
                    }
                }
            }
        }
        setDirty();

        Component title;
        Component subtitle = mode == GameMode.BREAKTHROUGH
                ? Component.translatable("conquest.title.result_breakthrough",
                        sectorIndex(), sectorCount(), Math.max(0, attackerTickets))
                : Component.translatable("conquest.title.result_tickets", ticketsA, ticketsB);
        if (winner == null) {
            title = Component.translatable("conquest.title.draw").withStyle(ChatFormatting.YELLOW);
            broadcast(server, Component.translatable("conquest.msg.draw").withStyle(ChatFormatting.YELLOW));
        } else {
            title = Component.translatable("conquest.title.victory", winner.display())
                    .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD);
            broadcast(server, Component.translatable("conquest.msg.victory", winner.display())
                    .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        }
        broadcastTitle(server, title, subtitle);
        sendRoundResult(server, winner == null ? Team.NEUTRAL : winner, 0, subtitle);
        finishRound(server, uuid -> winner != null && teamOf(uuid) == winner);
    }

    /**
     * Squad Deathmatch's {@link #endRound}: {@code winnerSquad} null is a draw. Members of the
     * winning squad get a lifetime win, every other participant a loss (a draw records nothing).
     */
    private void endSdmRound(MinecraftServer server, @Nullable Integer winnerSquad) {
        state = RoundState.ENDED;
        lastWinner = null;
        lastSdmWinner = winnerSquad == null ? 0 : winnerSquad;
        resultElapsedSeconds = 0;
        lastRoundTeams.clear();
        lastRoundTeams.putAll(playerTeams);
        if (winnerSquad != null) {
            for (Map.Entry<UUID, Integer> e : sdmSquadOf.entrySet()) {
                if (teamOf(e.getKey()) == Team.SQUAD) {
                    PlayerScore lifetime = lifetimeScoreOf(e.getKey());
                    if (e.getValue().equals(winnerSquad)) {
                        lifetime.wins++;
                    } else {
                        lifetime.losses++;
                    }
                }
            }
        }
        setDirty();

        Component sdmSubtitle = Component.empty();
        if (winnerSquad == null) {
            broadcastTitle(server, Component.translatable("conquest.title.draw").withStyle(ChatFormatting.YELLOW),
                    Component.empty());
            broadcast(server, Component.translatable("conquest.msg.draw").withStyle(ChatFormatting.YELLOW));
        } else {
            Component number = Component.literal(String.valueOf(winnerSquad)).withStyle(Team.sdmSquadColor(winnerSquad));
            sdmSubtitle = Component.translatable("conquest.title.sdm_victory_sub", sdmKills(winnerSquad));
            broadcastTitle(server,
                    Component.translatable("conquest.title.sdm_victory", number).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD),
                    sdmSubtitle);
            broadcast(server, Component.translatable("conquest.msg.sdm_victory", number)
                    .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        }
        sendRoundResult(server, Team.NEUTRAL, winnerSquad == null ? 0 : winnerSquad, sdmSubtitle);
        finishRound(server, uuid -> winnerSquad != null && winnerSquad.equals(sdmSquadOf(uuid)));
    }

    /** The shared tail of {@link #endRound}/{@link #endSdmRound}: MVP, rewards, gather teleport, terrain, revive reset. */
    private void finishRound(MinecraftServer server, Predicate<UUID> onWinningSide) {
        announceMvp(server);
        awardClassloadoutPoints(server, onWinningSide);
        teleportToGatherPoint(server);
        restoreTerrainSnapshot(server);

        // No per-participant filtering is exposed by squadtp's public API, so this resolves
        // downed/revive state server-wide rather than just for this round's players. Uses
        // forceReviveAll (not clear()) so anyone still downed when the round ends gets a full
        // recovery instead of being left permanently stuck (pose/effects never cleared, no longer
        // revivable) — clear() alone is meant for server shutdown, where there's no player left to
        // fix up client-side.
        ReviveSystem.forceReviveAll(server);
    }

    /**
     * Awards every online combatant a flat classloadout shop point amount via
     * {@link ClassLoadoutCompat#awardPoints} - {@link Config#CLASSLOADOUT_POINTS_WIN} for
     * players on the winning side ({@code onWinningSide}), {@link Config#CLASSLOADOUT_POINTS_LOSE}
     * for everyone else. Same regardless of individual score - unconditional per combatant, not
     * scaled by performance. A predicate that is always false (a draw, or an admin-forced
     * {@link #stop}) gives everyone the "lose" amount, since there is no winning side.
     * {@link ClassLoadoutCompat#awardPoints} itself already no-ops when classloadout isn't
     * installed or the amount is 0.
     */
    private void awardClassloadoutPoints(MinecraftServer server, Predicate<UUID> onWinningSide) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Team team = teamOf(player.getUUID());
            if (!team.isCombatant()) {
                continue;
            }
            int amount = onWinningSide.test(player.getUUID())
                    ? Config.CLASSLOADOUT_POINTS_WIN.get() : Config.CLASSLOADOUT_POINTS_LOSE.get();
            ClassLoadoutCompat.awardPoints(player, amount);
        }
    }

    /**
     * Announces the round's top scorer (by {@link #totalScore}) in chat, plus each team's own top
     * scorer. No-op (per announcement) if no combatant of the relevant team(s) is online.
     */
    private void announceMvp(MinecraftServer server) {
        ServerPlayer mvp = null;
        int mvpScore = 0;
        ServerPlayer topA = null;
        int topAScore = 0;
        ServerPlayer topB = null;
        int topBScore = 0;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Team team = teamOf(player.getUUID());
            if (!team.isCombatant()) {
                continue;
            }
            int score = totalScore(player.getUUID());
            if (mvp == null || score > mvpScore) {
                mvp = player;
                mvpScore = score;
            }
            if (team == Team.A && (topA == null || score > topAScore)) {
                topA = player;
                topAScore = score;
            } else if (team == Team.B && (topB == null || score > topBScore)) {
                topB = player;
                topBScore = score;
            }
        }
        if (mvp != null) {
            broadcast(server, Component.translatable("conquest.msg.mvp",
                    mvp.getGameProfile().getName(), mvpScore).withStyle(ChatFormatting.AQUA));
        }
        if (topA != null) {
            broadcast(server, Component.translatable("conquest.msg.team_top",
                    Team.A.display(), topA.getGameProfile().getName(), topAScore));
        }
        if (topB != null) {
            broadcast(server, Component.translatable("conquest.msg.team_top",
                    Team.B.display(), topB.getGameProfile().getName(), topBScore));
        }
    }

    /** If a gather point is set, teleports every combatant there (no-op otherwise). */
    private void teleportToGatherPoint(MinecraftServer server) {
        if (gatherDim == null || gatherPos == null) {
            return;
        }
        ServerLevel level = server.getLevel(gatherDim);
        if (level == null) {
            return;
        }
        BlockPos safe = TeleportHelper.findSafeSpot(level, gatherPos);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (teamOf(player.getUUID()).isCombatant()) {
                player.teleportTo(level, safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5,
                        Set.of(), player.getYRot(), player.getXRot());
            }
        }
    }

    /**
     * Conquest/TDM: charges the respawning player's own team a ticket (Battlefield-style:
     * deaths cost reinforcements). Breakthrough handles respawn placement itself,
     * since it's asymmetric (wave-gated attackers, immediate defenders) — see
     * {@link #handleBreakthroughRespawn}. The training range respawns back into its own area,
     * independent of round state (unlike everything else below, gated on IN_PROGRESS).
     */
    public void onRespawn(ServerPlayer player) {
        if (teamOf(player.getUUID()) == Team.RANGE) {
            applyMaxHealth(player, Team.RANGE);
            teleportIntoRange(player);
            return;
        }
        if (state != RoundState.IN_PROGRESS) {
            return;
        }
        Team team = teamOf(player.getUUID());
        if (!team.isCombatant()) {
            return;
        }
        applyMaxHealth(player, team);
        if (mode == GameMode.SQUAD_DM) {
            sdmAssignLateJoiner(player);
            teleportToCombatSpawn(player, team);
        } else if (mode == GameMode.CONQUEST || mode == GameMode.TDM) {
            int cost = Config.TICKET_COST_PER_RESPAWN.get();
            if (cost > 0) {
                drainTickets(player.server, team, cost);
            }
            teleportToRoleSpawn(player, team);
        } else if (mode == GameMode.BREAKTHROUGH) {
            handleBreakthroughRespawn(player, team);
        } else {
            teleportToRoleSpawn(player, team);
        }
        // Conquest/TDM now auto-teleport to the team spawn on respawn, same as Breakthrough,
        // instead of leaving the player at the vanilla world spawn until they act. squadtp's
        // respawn-choice screen (team beacon and, in conquest, owned points) still opens right
        // after and can move them again if they pick something else.
    }

    /**
     * Both roles respawn immediately at the active sector's spawn (falling back with the front
     * line). Attackers only if their death was ticket-funded (see {@link #handleBreakthroughDeath});
     * once tickets run out, an attacker's respawn is left untouched (no teleport) — permanent
     * for the round, per {@link #handleBreakthroughDeath}'s javadoc.
     */
    private void handleBreakthroughRespawn(ServerPlayer player, Team team) {
        if (team == attackerTeam) {
            if (pendingAttackerRespawns.remove(player.getUUID())) {
                teleportToRoleSpawn(player, team);
            }
        } else {
            teleportToRoleSpawn(player, team);
        }
    }

    private void drainTickets(MinecraftServer server, Team victim, int amount) {
        if (victim == Team.A) {
            ticketsA = Math.max(0, ticketsA - amount);
        } else if (victim == Team.B) {
            ticketsB = Math.max(0, ticketsB - amount);
        }
        setDirty();
        if (tickets(victim) <= 0) {
            endRound(server, victim.opponent());
        }
    }

    // --- GUI sync ---

    /** Snapshot sent to a player, optionally telling their client to pop the GUI. */
    public ConquestSyncPacket buildSyncPacket(ServerPlayer viewer, Map<String, PointOccupancy> occupancyByPoint,
                                               List<ConquestSyncPacket.SdmSquadStatus> sdmStatuses, boolean openScreen) {
        List<ConquestSyncPacket.PointStatus> statuses = new ArrayList<>();
        Sector active = currentSector();
        for (CapturePoint point : points.values()) {
            PointOccupancy occ = occupancyByPoint.getOrDefault(point.getName(), EMPTY_OCCUPANCY);
            boolean pointActive = mode == GameMode.KOTH
                    ? point.getName().equals(kothHill) || point.getName().equals(kothNextHill)
                    : mode != GameMode.BREAKTHROUGH
                    || (active != null && active.getPointNames().contains(point.getName()));
            statuses.add(new ConquestSyncPacket.PointStatus(point.getName(), point.getRadius(), point.getOwner(),
                    point.getCapturingTeam(), point.getFlagLevel(),
                    // KOTH scores only for a lone holder; elsewhere the larger side keeps capturing.
                    occ.contested() && (mode == GameMode.KOTH || occ.pushingTeam() == Team.NEUTRAL), occ.pushingTeam(),
                    occ.inZone().contains(viewer.getUUID()), pointActive, sectorNumberOf(point.getName()),
                    point.getDimension().location(), point.getPos()));
        }
        List<ConquestSyncPacket.CallInStatus> callInStatuses = new ArrayList<>();
        for (CallIn callIn : callIns.values()) {
            callInStatuses.add(new ConquestSyncPacket.CallInStatus(
                    callIn.getName(), callIn.getScoreCost(), callIn.getItemId(), callIn.getCount(), callIn.getUavSeconds()));
        }
        Integer viewerSquad = sdmSquadOf(viewer.getUUID());
        // KOTH: the hill's lone holder (neutral when contested or empty), from this tick's occupancy.
        PointOccupancy hillOcc = mode == GameMode.KOTH ? occupancyByPoint.get(kothHill) : null;
        Team kothHolder = hillOcc == null || hillOcc.contested() ? Team.NEUTRAL
                : hillOcc.countA() > 0 ? Team.A : hillOcc.countB() > 0 ? Team.B : Team.NEUTRAL;
        return new ConquestSyncPacket(statuses, ticketsA, ticketsB, isActive(), state, mode,
                teamOf(viewer.getUUID()), viewer.hasPermissions(2), openScreen,
                attackerTeam, sectorIndex(), sectorCount(), attackerTickets, attackerTicketsMax,
                Config.TDM_STARTING_TICKETS.get(),
                callInStatuses, availableScore(viewer.getUUID()), joinableSquadsFor(viewer),
                sdmStatuses, viewerSquad == null ? 0 : viewerSquad,
                Config.SDM_KILL_LIMIT.get(),
                mode == GameMode.KOTH ? kothHill : "", mode == GameMode.KOTH && kothNextHill != null ? kothNextHill : "",
                kothSecondsToRotate, Config.KOTH_TARGET_SCORE.get(), kothHolder,
                mode != GameMode.BREAKTHROUGH ? 0 : Math.max(0, isRetreating() ? retreatSecondsRemaining : sectorSecondsRemaining),
                isRetreating());
    }

    /** Squad Deathmatch standings (empty in other modes): kills descending, then squad number. */
    private List<ConquestSyncPacket.SdmSquadStatus> buildSdmSquadStatuses(MinecraftServer server) {
        if (mode != GameMode.SQUAD_DM) {
            return List.of();
        }
        Map<Integer, List<String>> namesBySquad = new HashMap<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Integer squad = sdmSquadForResults(player.getUUID());
            if (squad != null) {
                namesBySquad.computeIfAbsent(squad, k -> new ArrayList<>()).add(player.getGameProfile().getName());
            }
        }
        List<ConquestSyncPacket.SdmSquadStatus> result = new ArrayList<>();
        for (Map.Entry<Integer, Integer> e : sdmKills.entrySet()) {
            result.add(new ConquestSyncPacket.SdmSquadStatus(e.getKey(), e.getValue(),
                    namesBySquad.getOrDefault(e.getKey(), List.of())));
        }
        result.sort(Comparator.comparingInt(ConquestSyncPacket.SdmSquadStatus::kills).reversed()
                .thenComparingInt(ConquestSyncPacket.SdmSquadStatus::number));
        return result;
    }

    /**
     * Other squads on the viewer's team they could request to join, for the GUI's squad section.
     * Empty unless the viewer is a combatant not already in a squad — squadtp exposes no way to
     * list squads itself, so this is built from online same-team players' {@code getSquadOf}.
     * A squad is only included if every one of its members is on the viewer's team: squadtp's
     * requireSameTeam guard only applies at squad join/invite time (not enforced continuously),
     * so a squad with a member who switched conquest teams afterward could otherwise still show
     * up here via one of its still-same-team members.
     */
    private List<ConquestSyncPacket.SquadStatus> joinableSquadsFor(ServerPlayer viewer) {
        Team viewerTeam = teamOf(viewer.getUUID());
        if (!viewerTeam.isCombatant()) {
            return List.of();
        }
        SquadManager squadManager = SquadManager.get(viewer.server);
        if (squadManager.getSquadOf(viewer.getUUID()) != null) {
            return List.of();
        }
        List<ConquestSyncPacket.SquadStatus> result = new ArrayList<>();
        Set<UUID> seenSquads = new HashSet<>();
        for (ServerPlayer player : viewer.server.getPlayerList().getPlayers()) {
            if (player == viewer || teamOf(player.getUUID()) != viewerTeam
                    || !sameSide(player.getUUID(), viewer.getUUID())) {
                continue;
            }
            Squad squad = squadManager.getSquadOf(player.getUUID());
            if (squad == null || !seenSquads.add(squad.getId())) {
                continue;
            }
            boolean allSameTeam = squad.getMembers().keySet().stream()
                    .allMatch(memberId -> teamOf(memberId) == viewerTeam && sameSide(memberId, viewer.getUUID()));
            if (!allSameTeam) {
                continue;
            }
            result.add(new ConquestSyncPacket.SquadStatus(
                    squad.getMemberName(squad.getLeader()), List.copyOf(squad.getMembers().values())));
        }
        return result;
    }

    /** Used by the flag block's right-click handler: a fresh snapshot that opens the GUI. */
    public ConquestSyncPacket buildSyncPacketForOpen(MinecraftServer server, ServerPlayer viewer) {
        Map<String, PointOccupancy> occupancyByPoint = new HashMap<>();
        for (CapturePoint point : points.values()) {
            occupancyByPoint.put(point.getName(), computeOccupancy(server, point));
        }
        return buildSyncPacket(viewer, occupancyByPoint, buildSdmSquadStatuses(server), true);
    }

    private static void broadcast(MinecraftServer server, Component message) {
        server.getPlayerList().broadcastSystemMessage(message, false);
    }

    /** Vanilla title+subtitle shown to every online player. */
    private static void broadcastTitle(MinecraftServer server, Component title, Component subtitle) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            player.connection.send(new ClientboundSetTitlesAnimationPacket(10, 60, 20));
            player.connection.send(new ClientboundSetTitleTextPacket(title));
            player.connection.send(new ClientboundSetSubtitleTextPacket(subtitle));
        }
    }

    /**
     * STARTING-state countdown title: the big number, same for everyone, but the subtitle names
     * the viewer's own team for a combatant ("Get Ready! You are Team A") instead of the plain
     * "Get Ready!" a non-combatant (admin/spectator/waiting) sees - per-player rather than
     * {@link #broadcastTitle}'s identical-for-everyone text.
     */
    private void broadcastCountdownTitle(MinecraftServer server, int secondsRemaining) {
        Component title = Component.literal(String.valueOf(secondsRemaining)).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Team team = teamOf(player.getUUID());
            Integer squad = sdmSquadOf(player.getUUID());
            Component teamName = squad == null ? team.display()
                    : Component.translatable("conquest.team.squad").append(" " + squad).withStyle(Team.sdmSquadColor(squad));
            Component subtitle = team.isCombatant()
                    ? Component.translatable("conquest.title.get_ready_team", teamName)
                    : Component.translatable("conquest.title.get_ready");
            player.connection.send(new ClientboundSetTitlesAnimationPacket(10, 60, 20));
            player.connection.send(new ClientboundSetTitleTextPacket(title));
            player.connection.send(new ClientboundSetSubtitleTextPacket(subtitle));
        }
    }

    // --- persistence ---

    public static ConquestManager load(CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries) {
        ConquestManager manager = new ConquestManager();
        ListTag pointList = tag.getList("Points", Tag.TAG_COMPOUND);
        for (int i = 0; i < pointList.size(); i++) {
            CapturePoint point = CapturePoint.load(pointList.getCompound(i));
            manager.points.put(point.getName(), point);
        }
        ListTag teamList = tag.getList("Teams", Tag.TAG_COMPOUND);
        for (int i = 0; i < teamList.size(); i++) {
            CompoundTag t = teamList.getCompound(i);
            manager.playerTeams.put(t.getUUID("Uuid"), Team.valueOf(t.getString("Team")));
        }
        ListTag nameColorList = tag.getList("NameColors", Tag.TAG_COMPOUND);
        for (int i = 0; i < nameColorList.size(); i++) {
            CompoundTag n = nameColorList.getCompound(i);
            ChatFormatting color = ChatFormatting.getByName(n.getString("Color"));
            if (color != null) {
                manager.nameColors.put(n.getUUID("Uuid"), color);
            }
        }
        manager.ticketsA = tag.getInt("TicketsA");
        manager.ticketsB = tag.getInt("TicketsB");
        manager.mode = tag.contains("Mode") ? GameMode.valueOf(tag.getString("Mode")) : GameMode.CONQUEST;
        manager.state = tag.contains("State") ? RoundState.valueOf(tag.getString("State")) : RoundState.WAITING;
        // The countdown itself isn't persisted, so a restart mid-countdown would
        // otherwise get stuck in STARTING forever; fall back to WAITING instead.
        if (manager.state == RoundState.STARTING) {
            manager.state = RoundState.WAITING;
        }
        manager.roundElapsedSeconds = tag.getInt("RoundElapsedSeconds");
        manager.resultElapsedSeconds = tag.getInt("ResultElapsedSeconds");
        if (tag.contains("LastWinner")) {
            manager.lastWinner = Team.valueOf(tag.getString("LastWinner"));
        }
        manager.lastSdmWinner = tag.getInt("LastSdmWinner");
        manager.kothHill = tag.getString("KothHill");
        manager.kothNextHill = tag.contains("KothNextHill") ? tag.getString("KothNextHill") : null;
        manager.kothSecondsToRotate = tag.getInt("KothSecondsToRotate");
        ListTag sdmSquadList = tag.getList("SdmSquads", Tag.TAG_COMPOUND);
        for (int i = 0; i < sdmSquadList.size(); i++) {
            CompoundTag s = sdmSquadList.getCompound(i);
            manager.sdmSquadOf.put(s.getUUID("Uuid"), s.getInt("Squad"));
        }
        ListTag sdmKillList = tag.getList("SdmKills", Tag.TAG_COMPOUND);
        for (int i = 0; i < sdmKillList.size(); i++) {
            CompoundTag s = sdmKillList.getCompound(i);
            manager.sdmKills.put(s.getInt("Squad"), s.getInt("Kills"));
        }
        if (tag.contains("SpawnADim")) {
            manager.spawnADim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("SpawnADim")));
            manager.spawnAPos = NbtUtils.readBlockPos(tag, "SpawnAPos").orElse(null);
        }
        if (tag.contains("SpawnBDim")) {
            manager.spawnBDim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("SpawnBDim")));
            manager.spawnBPos = NbtUtils.readBlockPos(tag, "SpawnBPos").orElse(null);
        }
        if (tag.contains("SpawnA2Dim")) {
            manager.spawnA2Dim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("SpawnA2Dim")));
            manager.spawnA2Pos = NbtUtils.readBlockPos(tag, "SpawnA2Pos").orElse(null);
        }
        if (tag.contains("SpawnB2Dim")) {
            manager.spawnB2Dim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("SpawnB2Dim")));
            manager.spawnB2Pos = NbtUtils.readBlockPos(tag, "SpawnB2Pos").orElse(null);
        }
        if (tag.contains("GatherDim")) {
            manager.gatherDim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("GatherDim")));
            manager.gatherPos = NbtUtils.readBlockPos(tag, "GatherPos").orElse(null);
        }
        if (tag.contains("ZoneADim")) {
            manager.zoneADim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("ZoneADim")));
            if (tag.contains("ZoneAPos1")) {
                manager.zoneAPos1 = NbtUtils.readBlockPos(tag, "ZoneAPos1").orElse(null);
            }
            if (tag.contains("ZoneAPos2")) {
                manager.zoneAPos2 = NbtUtils.readBlockPos(tag, "ZoneAPos2").orElse(null);
            }
        }
        if (tag.contains("ZoneBDim")) {
            manager.zoneBDim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("ZoneBDim")));
            if (tag.contains("ZoneBPos1")) {
                manager.zoneBPos1 = NbtUtils.readBlockPos(tag, "ZoneBPos1").orElse(null);
            }
            if (tag.contains("ZoneBPos2")) {
                manager.zoneBPos2 = NbtUtils.readBlockPos(tag, "ZoneBPos2").orElse(null);
            }
        }
        if (tag.contains("BoundaryDim")) {
            manager.boundaryDim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("BoundaryDim")));
            if (tag.contains("BoundaryPos1")) {
                manager.boundaryPos1 = NbtUtils.readBlockPos(tag, "BoundaryPos1").orElse(null);
            }
            if (tag.contains("BoundaryPos2")) {
                manager.boundaryPos2 = NbtUtils.readBlockPos(tag, "BoundaryPos2").orElse(null);
            }
        }
        if (tag.contains("TerrainDim")) {
            manager.terrainDim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("TerrainDim")));
            if (tag.contains("TerrainPos1")) {
                manager.terrainPos1 = NbtUtils.readBlockPos(tag, "TerrainPos1").orElse(null);
            }
            if (tag.contains("TerrainPos2")) {
                manager.terrainPos2 = NbtUtils.readBlockPos(tag, "TerrainPos2").orElse(null);
            }
        }
        if (tag.contains("RangeDim")) {
            manager.rangeDim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("RangeDim")));
            if (tag.contains("RangePos1")) {
                manager.rangePos1 = NbtUtils.readBlockPos(tag, "RangePos1").orElse(null);
            }
            if (tag.contains("RangePos2")) {
                manager.rangePos2 = NbtUtils.readBlockPos(tag, "RangePos2").orElse(null);
            }
        }
        if (tag.contains("RangeSpawnDim")) {
            manager.rangeSpawnDim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("RangeSpawnDim")));
            manager.rangeSpawnPos = NbtUtils.readBlockPos(tag, "RangeSpawnPos").orElse(null);
        }
        ListTag scoreList = tag.getList("Scores", Tag.TAG_COMPOUND);
        for (int i = 0; i < scoreList.size(); i++) {
            CompoundTag s = scoreList.getCompound(i);
            PlayerScore score = new PlayerScore();
            score.kills = s.getInt("Kills");
            score.deaths = s.getInt("Deaths");
            score.assists = s.getInt("Assists");
            score.revives = s.getInt("Revives");
            score.captures = s.getInt("Captures");
            score.objectiveKills = s.getInt("ObjectiveKills");
            score.spent = s.getInt("Spent");
            manager.scores.put(s.getUUID("Uuid"), score);
        }
        ListTag lifetimeScoreList = tag.getList("LifetimeScores", Tag.TAG_COMPOUND);
        for (int i = 0; i < lifetimeScoreList.size(); i++) {
            CompoundTag s = lifetimeScoreList.getCompound(i);
            PlayerScore score = new PlayerScore();
            score.kills = s.getInt("Kills");
            score.deaths = s.getInt("Deaths");
            score.assists = s.getInt("Assists");
            score.revives = s.getInt("Revives");
            score.captures = s.getInt("Captures");
            score.objectiveKills = s.getInt("ObjectiveKills");
            score.wins = s.getInt("Wins");
            score.losses = s.getInt("Losses");
            manager.lifetimeScores.put(s.getUUID("Uuid"), score);
        }
        ListTag presetList = tag.getList("Presets", Tag.TAG_COMPOUND);
        for (int i = 0; i < presetList.size(); i++) {
            MapPreset preset = MapPreset.load(presetList.getCompound(i));
            manager.presets.put(preset.getName(), preset);
        }
        ListTag sectorList = tag.getList("Sectors", Tag.TAG_COMPOUND);
        for (int i = 0; i < sectorList.size(); i++) {
            Sector sector = Sector.load(sectorList.getCompound(i));
            manager.sectors.put(sector.getNumber(), sector);
        }
        ListTag protectZoneList = tag.getList("ProtectZones", Tag.TAG_COMPOUND);
        for (int i = 0; i < protectZoneList.size(); i++) {
            ProtectZone zone = ProtectZone.load(protectZoneList.getCompound(i));
            manager.protectZones.put(zone.getName(), zone);
        }
        ListTag spawnZoneList = tag.getList("SpawnZones", Tag.TAG_COMPOUND);
        for (int i = 0; i < spawnZoneList.size(); i++) {
            SpawnZone zone = SpawnZone.load(spawnZoneList.getCompound(i));
            manager.spawnZones.put(zone.getName(), zone);
        }
        ListTag protectedBlockList = tag.getList("ProtectedBlocks", Tag.TAG_STRING);
        for (int i = 0; i < protectedBlockList.size(); i++) {
            manager.protectedBlocks.add(protectedBlockList.getString(i));
        }
        ListTag callInList = tag.getList("CallIns", Tag.TAG_COMPOUND);
        for (int i = 0; i < callInList.size(); i++) {
            CallIn callIn = CallIn.load(callInList.getCompound(i));
            manager.callIns.put(callIn.getName(), callIn);
        }
        manager.attackerTeam = tag.contains("AttackerTeam") ? Team.valueOf(tag.getString("AttackerTeam")) : Team.A;
        manager.activeSectorNumber = tag.getInt("ActiveSectorNumber");
        manager.attackerTickets = tag.getInt("AttackerTickets");
        manager.attackerTicketsMax = tag.contains("AttackerTicketsMax")
                ? tag.getInt("AttackerTicketsMax") : manager.attackerTickets;
        manager.sectorSecondsRemaining = tag.getInt("SectorSecondsRemaining");
        manager.retreatSecondsRemaining = tag.getInt("RetreatSecondsRemaining");
        ListTag pendingList = tag.getList("PendingAttackerRespawns", Tag.TAG_COMPOUND);
        for (int i = 0; i < pendingList.size(); i++) {
            manager.pendingAttackerRespawns.add(pendingList.getCompound(i).getUUID("Uuid"));
        }
        return manager;
    }

    @Override
    public CompoundTag save(CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries) {
        ListTag pointList = new ListTag();
        for (CapturePoint point : points.values()) {
            pointList.add(point.save());
        }
        tag.put("Points", pointList);
        ListTag teamList = new ListTag();
        for (Map.Entry<UUID, Team> e : playerTeams.entrySet()) {
            CompoundTag t = new CompoundTag();
            t.putUUID("Uuid", e.getKey());
            t.putString("Team", e.getValue().name());
            teamList.add(t);
        }
        tag.put("Teams", teamList);
        ListTag nameColorList = new ListTag();
        for (Map.Entry<UUID, ChatFormatting> e : nameColors.entrySet()) {
            CompoundTag n = new CompoundTag();
            n.putUUID("Uuid", e.getKey());
            n.putString("Color", e.getValue().getName());
            nameColorList.add(n);
        }
        tag.put("NameColors", nameColorList);
        tag.putInt("TicketsA", ticketsA);
        tag.putInt("TicketsB", ticketsB);
        tag.putString("Mode", mode.name());
        tag.putString("State", state.name());
        tag.putInt("RoundElapsedSeconds", roundElapsedSeconds);
        tag.putInt("ResultElapsedSeconds", resultElapsedSeconds);
        if (lastWinner != null) {
            tag.putString("LastWinner", lastWinner.name());
        }
        tag.putInt("LastSdmWinner", lastSdmWinner);
        tag.putString("KothHill", kothHill);
        if (kothNextHill != null) {
            tag.putString("KothNextHill", kothNextHill);
        }
        tag.putInt("KothSecondsToRotate", kothSecondsToRotate);
        ListTag sdmSquadList = new ListTag();
        for (Map.Entry<UUID, Integer> e : sdmSquadOf.entrySet()) {
            CompoundTag s = new CompoundTag();
            s.putUUID("Uuid", e.getKey());
            s.putInt("Squad", e.getValue());
            sdmSquadList.add(s);
        }
        tag.put("SdmSquads", sdmSquadList);
        ListTag sdmKillList = new ListTag();
        for (Map.Entry<Integer, Integer> e : sdmKills.entrySet()) {
            CompoundTag s = new CompoundTag();
            s.putInt("Squad", e.getKey());
            s.putInt("Kills", e.getValue());
            sdmKillList.add(s);
        }
        tag.put("SdmKills", sdmKillList);
        if (spawnADim != null && spawnAPos != null) {
            tag.putString("SpawnADim", spawnADim.location().toString());
            tag.put("SpawnAPos", NbtUtils.writeBlockPos(spawnAPos));
        }
        if (gatherDim != null && gatherPos != null) {
            tag.putString("GatherDim", gatherDim.location().toString());
            tag.put("GatherPos", NbtUtils.writeBlockPos(gatherPos));
        }
        if (spawnBDim != null && spawnBPos != null) {
            tag.putString("SpawnBDim", spawnBDim.location().toString());
            tag.put("SpawnBPos", NbtUtils.writeBlockPos(spawnBPos));
        }
        if (spawnA2Dim != null && spawnA2Pos != null) {
            tag.putString("SpawnA2Dim", spawnA2Dim.location().toString());
            tag.put("SpawnA2Pos", NbtUtils.writeBlockPos(spawnA2Pos));
        }
        if (spawnB2Dim != null && spawnB2Pos != null) {
            tag.putString("SpawnB2Dim", spawnB2Dim.location().toString());
            tag.put("SpawnB2Pos", NbtUtils.writeBlockPos(spawnB2Pos));
        }
        if (zoneADim != null) {
            tag.putString("ZoneADim", zoneADim.location().toString());
            if (zoneAPos1 != null) {
                tag.put("ZoneAPos1", NbtUtils.writeBlockPos(zoneAPos1));
            }
            if (zoneAPos2 != null) {
                tag.put("ZoneAPos2", NbtUtils.writeBlockPos(zoneAPos2));
            }
        }
        if (zoneBDim != null) {
            tag.putString("ZoneBDim", zoneBDim.location().toString());
            if (zoneBPos1 != null) {
                tag.put("ZoneBPos1", NbtUtils.writeBlockPos(zoneBPos1));
            }
            if (zoneBPos2 != null) {
                tag.put("ZoneBPos2", NbtUtils.writeBlockPos(zoneBPos2));
            }
        }
        if (boundaryDim != null) {
            tag.putString("BoundaryDim", boundaryDim.location().toString());
            if (boundaryPos1 != null) {
                tag.put("BoundaryPos1", NbtUtils.writeBlockPos(boundaryPos1));
            }
            if (boundaryPos2 != null) {
                tag.put("BoundaryPos2", NbtUtils.writeBlockPos(boundaryPos2));
            }
        }
        if (terrainDim != null) {
            tag.putString("TerrainDim", terrainDim.location().toString());
            if (terrainPos1 != null) {
                tag.put("TerrainPos1", NbtUtils.writeBlockPos(terrainPos1));
            }
            if (terrainPos2 != null) {
                tag.put("TerrainPos2", NbtUtils.writeBlockPos(terrainPos2));
            }
        }
        if (rangeDim != null) {
            tag.putString("RangeDim", rangeDim.location().toString());
            if (rangePos1 != null) {
                tag.put("RangePos1", NbtUtils.writeBlockPos(rangePos1));
            }
            if (rangePos2 != null) {
                tag.put("RangePos2", NbtUtils.writeBlockPos(rangePos2));
            }
        }
        if (rangeSpawnDim != null && rangeSpawnPos != null) {
            tag.putString("RangeSpawnDim", rangeSpawnDim.location().toString());
            tag.put("RangeSpawnPos", NbtUtils.writeBlockPos(rangeSpawnPos));
        }
        ListTag scoreList = new ListTag();
        for (Map.Entry<UUID, PlayerScore> e : scores.entrySet()) {
            CompoundTag s = new CompoundTag();
            s.putUUID("Uuid", e.getKey());
            s.putInt("Kills", e.getValue().kills);
            s.putInt("Deaths", e.getValue().deaths);
            s.putInt("Assists", e.getValue().assists);
            s.putInt("Revives", e.getValue().revives);
            s.putInt("Captures", e.getValue().captures);
            s.putInt("ObjectiveKills", e.getValue().objectiveKills);
            s.putInt("Spent", e.getValue().spent);
            scoreList.add(s);
        }
        tag.put("Scores", scoreList);
        ListTag lifetimeScoreList = new ListTag();
        for (Map.Entry<UUID, PlayerScore> e : lifetimeScores.entrySet()) {
            CompoundTag s = new CompoundTag();
            s.putUUID("Uuid", e.getKey());
            s.putInt("Kills", e.getValue().kills);
            s.putInt("Deaths", e.getValue().deaths);
            s.putInt("Assists", e.getValue().assists);
            s.putInt("Revives", e.getValue().revives);
            s.putInt("Captures", e.getValue().captures);
            s.putInt("ObjectiveKills", e.getValue().objectiveKills);
            s.putInt("Wins", e.getValue().wins);
            s.putInt("Losses", e.getValue().losses);
            lifetimeScoreList.add(s);
        }
        tag.put("LifetimeScores", lifetimeScoreList);
        ListTag presetList = new ListTag();
        for (MapPreset preset : presets.values()) {
            presetList.add(preset.save());
        }
        tag.put("Presets", presetList);
        ListTag sectorList = new ListTag();
        for (Sector sector : sectors.values()) {
            sectorList.add(sector.save());
        }
        tag.put("Sectors", sectorList);
        ListTag protectZoneList = new ListTag();
        for (ProtectZone zone : protectZones.values()) {
            protectZoneList.add(zone.save());
        }
        tag.put("ProtectZones", protectZoneList);
        ListTag spawnZoneList = new ListTag();
        for (SpawnZone zone : spawnZones.values()) {
            spawnZoneList.add(zone.save());
        }
        tag.put("SpawnZones", spawnZoneList);
        ListTag protectedBlockList = new ListTag();
        for (String id : protectedBlocks) {
            protectedBlockList.add(StringTag.valueOf(id));
        }
        tag.put("ProtectedBlocks", protectedBlockList);
        ListTag callInList = new ListTag();
        for (CallIn callIn : callIns.values()) {
            callInList.add(callIn.save());
        }
        tag.put("CallIns", callInList);
        tag.putString("AttackerTeam", attackerTeam.name());
        tag.putInt("ActiveSectorNumber", activeSectorNumber);
        tag.putInt("AttackerTickets", attackerTickets);
        tag.putInt("AttackerTicketsMax", attackerTicketsMax);
        tag.putInt("SectorSecondsRemaining", sectorSecondsRemaining);
        tag.putInt("RetreatSecondsRemaining", retreatSecondsRemaining);
        ListTag pendingList = new ListTag();
        for (UUID uuid : pendingAttackerRespawns) {
            CompoundTag p = new CompoundTag();
            p.putUUID("Uuid", uuid);
            pendingList.add(p);
        }
        tag.put("PendingAttackerRespawns", pendingList);
        return tag;
    }
}
