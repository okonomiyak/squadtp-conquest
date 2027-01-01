package uk.iwaservice.squadtpconquest;

import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

public final class Config {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.IntValue CAPTURE_RADIUS;
    public static final ForgeConfigSpec.DoubleValue CAPTURE_RATE_PER_SECOND;
    public static final ForgeConfigSpec.IntValue CAPTURE_RATE_MAX_PLAYERS;
    public static final ForgeConfigSpec.IntValue TICKET_BLEED_INTERVAL;
    public static final ForgeConfigSpec.IntValue TICKET_BLEED_AMOUNT;
    public static final ForgeConfigSpec.IntValue STARTING_TICKETS;
    public static final ForgeConfigSpec.IntValue ROUND_TIME_LIMIT_SECONDS;
    public static final ForgeConfigSpec.IntValue RESULT_DISPLAY_SECONDS;
    public static final ForgeConfigSpec.BooleanValue END_ON_TEAM_EMPTY;
    public static final ForgeConfigSpec.BooleanValue AUTO_RESET_AFTER_RESULT;
    public static final ForgeConfigSpec.IntValue TICKET_COST_PER_RESPAWN;
    public static final ForgeConfigSpec.BooleanValue LOCK_TEAM_CHANGE_DURING_ROUND;
    public static final ForgeConfigSpec.BooleanValue AUTO_ASSIGN_ON_LOGIN;
    public static final ForgeConfigSpec.BooleanValue TEAM_JOIN_REQUIRES_OP;
    public static final ForgeConfigSpec.DoubleValue MAX_HEALTH;
    public static final ForgeConfigSpec.DoubleValue SHUFFLE_WIN_RATE_WEIGHT;
    public static final ForgeConfigSpec.BooleanValue SELF_DAMAGE_ENABLED;
    public static final ForgeConfigSpec.DoubleValue SELF_DAMAGE_MULTIPLIER;
    public static final ForgeConfigSpec.IntValue START_COUNTDOWN_SECONDS;
    public static final ForgeConfigSpec.IntValue TDM_STARTING_TICKETS;
    public static final ForgeConfigSpec.IntValue KOTH_TARGET_SCORE;
    public static final ForgeConfigSpec.IntValue KOTH_ROTATION_SECONDS;
    public static final ForgeConfigSpec.IntValue KOTH_ANNOUNCE_SECONDS;
    public static final ForgeConfigSpec.IntValue SDM_KILL_LIMIT;
    public static final ForgeConfigSpec.IntValue SDM_SQUAD_SIZE;
    public static final ForgeConfigSpec.IntValue HOME_ZONE_KILL_SECONDS;
    public static final ForgeConfigSpec.IntValue BOUNDARY_KILL_SECONDS;
    public static final ForgeConfigSpec.IntValue TEAM_BEACON_LIFETIME_SECONDS;
    public static final ForgeConfigSpec.IntValue TEAM_BEACON_WARN_SECONDS;
    public static final ForgeConfigSpec.BooleanValue SPAWN_AT_OWNED_POINTS_ENABLED;
    public static final ForgeConfigSpec.IntValue SPOT_RANGE_BLOCKS;
    public static final ForgeConfigSpec.IntValue SPOT_DURATION_SECONDS;
    public static final ForgeConfigSpec.IntValue SPOT_COOLDOWN_SECONDS;
    public static final ForgeConfigSpec.IntValue PIN_RANGE_BLOCKS;
    public static final ForgeConfigSpec.IntValue PIN_DURATION_SECONDS;
    public static final ForgeConfigSpec.IntValue PIN_COOLDOWN_SECONDS;
    public static final ForgeConfigSpec.IntValue ASSIST_WINDOW_SECONDS;
    public static final ForgeConfigSpec.IntValue SCORE_PER_KILL;
    public static final ForgeConfigSpec.IntValue SCORE_PER_ASSIST;
    public static final ForgeConfigSpec.IntValue SCORE_PER_REVIVE;
    public static final ForgeConfigSpec.IntValue SCORE_PER_CAPTURE;
    public static final ForgeConfigSpec.IntValue SCORE_PER_OBJECTIVE_KILL;
    public static final ForgeConfigSpec.IntValue SCORE_PER_KILL_STREAK;
    public static final ForgeConfigSpec.IntValue DAILY_MISSION_SCORE;
    public static final ForgeConfigSpec.IntValue KILL_FEED_DURATION_SECONDS;

    public static final ForgeConfigSpec.IntValue BT_ATTACKER_TICKETS;
    public static final ForgeConfigSpec.IntValue BT_SECTOR_TIME_LIMIT_SECONDS;
    public static final ForgeConfigSpec.IntValue BT_SECTOR_TIME_EXTENSION_ON_CAPTURE;
    public static final ForgeConfigSpec.IntValue BT_SECTOR_AREA_TRANSITION_GRACE_SECONDS;
    public static final ForgeConfigSpec.IntValue BT_TICKETS_PER_SECTOR_CAPTURE;
    public static final ForgeConfigSpec.IntValue BT_SECTOR_RETREAT_SECONDS;
    public static final ForgeConfigSpec.IntValue BT_RETREAT_KILL_TICKETS;

    public static final ForgeConfigSpec.IntValue RANGE_RESET_INTERVAL_SECONDS;

    public static final ForgeConfigSpec.BooleanValue TERRAIN_DESTRUCTION_ENABLED;
    public static final ForgeConfigSpec.IntValue TERRAIN_RESTORE_DELAY_SECONDS;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> INDESTRUCTIBLE_BLOCKS;
    public static final ForgeConfigSpec.ConfigValue<String> CRATER_RUBBLE_BLOCK;
    public static final ForgeConfigSpec.DoubleValue CRATER_RUBBLE_RING_RATIO;
    public static final ForgeConfigSpec.IntValue MAX_BLOCKS_PER_EXPLOSION;
    public static final ForgeConfigSpec.IntValue CLASSLOADOUT_POINTS_WIN;
    public static final ForgeConfigSpec.IntValue CLASSLOADOUT_POINTS_LOSE;
    public static final ForgeConfigSpec.BooleanValue MATCH_EXPORT_ENABLED;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.push("conquest");
        CAPTURE_RADIUS = b
                .comment("Default capture radius in blocks around a capture point.")
                .defineInRange("captureRadius", 10, 2, 64);
        CAPTURE_RATE_PER_SECOND = b
                .comment("Flag progress change in percent per second, per holding player in the zone",
                        "(capped by captureRateMaxPlayers).")
                .defineInRange("captureRatePerSecond", 5.0, 0.1, 100.0);
        CAPTURE_RATE_MAX_PLAYERS = b
                .comment("A team captures at captureRatePerSecond times its player surplus over the enemy in the zone;",
                        "surplus beyond this count no longer speeds it up further.")
                .defineInRange("captureRateMaxPlayers", 5, 1, 20);
        TICKET_BLEED_INTERVAL = b
                .comment("Seconds between ticket bleed ticks while a team owns the capture point.")
                .defineInRange("ticketBleedInterval", 5, 1, 600);
        TICKET_BLEED_AMOUNT = b
                .comment("Tickets removed from the enemy team per bleed tick.")
                .defineInRange("ticketBleedAmount", 1, 1, 100);
        STARTING_TICKETS = b
                .comment("Tickets each team starts with. First team to reach 0 loses.")
                .defineInRange("startingTickets", 100, 1, 100000);
        ROUND_TIME_LIMIT_SECONDS = b
                .comment("Round time limit in seconds. 0 disables the limit (unlimited round length).",
                        "On reaching the limit, the team with more tickets wins; equal tickets is a draw.")
                .defineInRange("roundTimeLimitSeconds", 0, 0, 86400);
        RESULT_DISPLAY_SECONDS = b
                .comment("Seconds the result title is shown before an automatic reset to WAITING.")
                .defineInRange("resultDisplaySeconds", 10, 1, 300);
        END_ON_TEAM_EMPTY = b
                .comment("If true, a round ends immediately in favor of the other team when one team has 0 online players.")
                .define("endOnTeamEmpty", false);
        AUTO_RESET_AFTER_RESULT = b
                .comment("If true, the round automatically resets to WAITING after resultDisplaySeconds.",
                        "If false, an OP must run /conquest reset.")
                .define("autoResetAfterResult", true);
        TICKET_COST_PER_RESPAWN = b
                .comment("Tickets removed from a player's own team each time they respawn. 0 disables this.")
                .defineInRange("ticketCostPerRespawn", 1, 0, 100);
        LOCK_TEAM_CHANGE_DURING_ROUND = b
                .comment("If true, non-OP players can't use /conquest team join to change team while a round is",
                        "IN_PROGRESS (OPs, i.e. permission level 2+, are always exempt). Default false: anyone can",
                        "switch teams at any time. Ignored (superseded) if teamJoinRequiresOp is true.")
                .define("lockTeamChangeDuringRound", false);
        AUTO_ASSIGN_ON_LOGIN = b
                .comment("If true, a player who logs in on no team (neutral) or the waiting team is put on team A or B",
                        "right away, balanced like /conquest team shuffle (fewer online players first, then the lower",
                        "average rating). In a running Squad Deathmatch round they join a squad instead.")
                .define("autoAssignOnLogin", true);
        TEAM_JOIN_REQUIRES_OP = b
                .comment("If true, only OPs (permission level 2+) can use /conquest team join at all, regardless",
                        "of round state — for servers that want an admin to assign every team manually. Default",
                        "false. Takes priority over lockTeamChangeDuringRound when both are true.")
                .define("teamJoinRequiresOp", false);
        SHUFFLE_WIN_RATE_WEIGHT = b
                .comment("How strongly lifetime win rate counts in /conquest team shuffle, on top of K/D:",
                        "rating = K/D + weight * (winRate - 0.5) * 2, winRate smoothed as (wins+1)/(games+2).",
                        "0 = K/D only.")
                .defineInRange("shuffleWinRateWeight", 1.0, 0.0, 10.0);
        MAX_HEALTH = b
                .comment("Max health for players on a combatant team (A/B) and the training range, applied on /conquest team join and",
                        "at round start. Vanilla default is 20.0 (10 hearts); raise this to rebalance time-to-kill",
                        "against weapon mods (TACZ, SuperbWarfare) that assume a different HP scale.")
                .defineInRange("maxHealth", 20.0, 1.0, 1024.0);
        SELF_DAMAGE_ENABLED = b
                .comment("Let players damage themselves (own explosions/arrows) even on a team with friendly fire off.",
                        "false = vanilla behavior (team friendly-fire settings also block self-damage). Default true.")
                .define("selfDamageEnabled", true);
        SELF_DAMAGE_MULTIPLIER = b
                .comment("Multiplier applied to damage a player deals to themselves. 1.0 = unchanged, 0 = none.")
                .defineInRange("selfDamageMultiplier", 1.0, 0.0, 10.0);
        START_COUNTDOWN_SECONDS = b
                .comment("Seconds of countdown shown as a title after /conquest start before the round actually",
                        "begins (points/tickets are already reset and teams already teleported during it).",
                        "0 skips the countdown and starts immediately.")
                .defineInRange("startCountdownSeconds", 5, 0, 60);
        TDM_STARTING_TICKETS = b
                .comment("Tickets each team starts with in Team Deathmatch. Each respawn costs",
                        "ticketCostPerRespawn; the first team to reach 0 loses.")
                .defineInRange("tdmStartingTickets", 50, 1, 100000);
        KOTH_TARGET_SCORE = b
                .comment("Points a team needs to win a King of the Hill round. A team earns 1 point per second",
                        "while it holds the active hill alone. The round can also end on roundTimeLimitSeconds",
                        "(higher score wins; 0 = no time limit).")
                .defineInRange("kothTargetScore", 250, 1, 100000);
        KOTH_ROTATION_SECONDS = b
                .comment("Seconds the King of the Hill target point stays active before it moves to another point.")
                .defineInRange("kothRotationSeconds", 90, 10, 3600);
        KOTH_ANNOUNCE_SECONDS = b
                .comment("Seconds before the hill moves that the next hill is announced. 0 = no advance notice.")
                .defineInRange("kothAnnounceSeconds", 10, 0, 600);
        SDM_KILL_LIMIT = b
                .comment("Kills a squad needs to win a Squad Deathmatch round. The round can also end on",
                        "roundTimeLimitSeconds (most kills wins; 0 = no time limit).")
                .defineInRange("sdmKillLimit", 50, 1, 10000);
        SDM_SQUAD_SIZE = b
                .comment("Players per squad when a Squad Deathmatch round forms its squads. Invite-only squadtp",
                        "squads are kept together as one squad of their own size.")
                .defineInRange("sdmSquadSize", 4, 1, 8);
        HOME_ZONE_KILL_SECONDS = b
                .comment("Continuous seconds an enemy player may spend inside a team's home zone before being",
                        "executed. Resets to 0 the instant they leave the zone. Applies in every game mode.")
                .defineInRange("homeZoneKillSeconds", 10, 1, 600);
        BOUNDARY_KILL_SECONDS = b
                .comment("Continuous seconds any combatant player may spend outside the battlefield boundary",
                        "before being executed (BF-style out-of-bounds). Resets to 0 the instant they return",
                        "inside. Applies in every game mode, only while a round is IN_PROGRESS. No effect if no",
                        "boundary is set (/conquest boundary set).")
                .defineInRange("boundaryKillSeconds", 10, 1, 600);
        TEAM_BEACON_LIFETIME_SECONDS = b
                .comment("Seconds a placed team respawn beacon (squadtpconquest:team_beacon item) stays active.",
                        "While active, any teammate who dies respawns there instead of the usual spawn point,",
                        "with no limit on how many times. Placing a new beacon for a team replaces that team's",
                        "existing one.")
                .defineInRange("teamBeaconLifetimeSeconds", 30, 5, 600);
        TEAM_BEACON_WARN_SECONDS = b
                .comment("Seconds before a team respawn beacon expires to warn its team. 0 = no warning.")
                .defineInRange("teamBeaconWarnSeconds", 30, 0, 3600);
        SPAWN_AT_OWNED_POINTS_ENABLED = b
                .comment("Conquest only: if true, respawning teleports to whichever capture point the player's",
                        "team owns that's closest to where they died (falls back to the usual global team",
                        "spawn if the team owns none), instead of always the fixed global spawn. A team",
                        "beacon (see teamBeaconLifetimeSeconds) still takes priority over this when active.")
                .define("spawnAtOwnedPointsEnabled", true);
        SPOT_RANGE_BLOCKS = b
                .comment("Max distance (blocks) the spot key can mark an enemy at. Blocked by line of sight",
                        "(walls stop it short of this).")
                .defineInRange("spotRangeBlocks", 100, 10, 300);
        SPOT_DURATION_SECONDS = b
                .comment("Seconds a spotted enemy's position stays visible to the spotter's team (map waypoint:",
                        "JourneyMap / Xaero's Minimap / FTB Chunks). The mark is a one-time snapshot of where they were, not a live tracker.")
                .defineInRange("spotDurationSeconds", 8, 1, 60);
        SPOT_COOLDOWN_SECONDS = b
                .comment("Seconds a player must wait between uses of the spot key.")
                .defineInRange("spotCooldownSeconds", 2, 0, 30);
        PIN_RANGE_BLOCKS = b
                .comment("Max distance (blocks) the pin key can mark a location at. Blocked by line of sight",
                        "(walls stop it short of this).")
                .defineInRange("pinRangeBlocks", 100, 10, 300);
        PIN_DURATION_SECONDS = b
                .comment("Seconds a pinned location stays visible to the placer's team (map waypoint: JourneyMap / Xaero's Minimap / FTB Chunks)",
                        "before it expires on its own. The placer can also remove it early (see the pin key's",
                        "sneak-to-clear behavior).")
                .defineInRange("pinDurationSeconds", 60, 5, 600);
        PIN_COOLDOWN_SECONDS = b
                .comment("Seconds a player must wait between uses of the pin key.")
                .defineInRange("pinCooldownSeconds", 2, 0, 30);
        b.pop();

        b.push("scoreboard");
        ASSIST_WINDOW_SECONDS = b
                .comment("Seconds before a death during which damaging the victim still counts as an assist.")
                .defineInRange("assistWindowSeconds", 10, 1, 120);
        SCORE_PER_KILL = b
                .comment("Score points awarded per kill.")
                .defineInRange("scorePerKill", 100, 0, 10000);
        SCORE_PER_ASSIST = b
                .comment("Score points awarded per assist.")
                .defineInRange("scorePerAssist", 50, 0, 10000);
        SCORE_PER_REVIVE = b
                .comment("Score points awarded per successful revive.")
                .defineInRange("scorePerRevive", 50, 0, 10000);
        SCORE_PER_OBJECTIVE_KILL = b
                .comment("Extra score points, on top of scorePerKill, for a kill where the killer or the victim is",
                        "inside a live capture point's radius (attacking or defending it). 0 disables the bonus.")
                .defineInRange("scorePerObjectiveKill", 50, 0, 10000);
        SCORE_PER_KILL_STREAK = b
                .comment("Extra score points on every 5th kill without dying (5, 10, 15, ...). 0 disables the bonus.")
                .defineInRange("scorePerKillStreak", 100, 0, 10000);
        DAILY_MISSION_SCORE = b
                .comment("Lifetime score (not spendable on call-ins) for completing a daily mission.")
                .defineInRange("dailyMissionScore", 500, 0, 100000);
        SCORE_PER_CAPTURE = b
                .comment("Score points awarded to each player present when a capture point flips to their team",
                        "(conquest/breakthrough only; awarded once per capture, split among whoever's in the",
                        "radius at that moment, not per tick).")
                .defineInRange("scorePerCapture", 100, 0, 10000);
        KILL_FEED_DURATION_SECONDS = b
                .comment("Seconds a kill feed entry (\"Attacker -> Victim\", top-right) stays on screen after",
                        "a kill is credited (see the down-time crediting in ScoreEvents.onPlayerDowned).")
                .defineInRange("killFeedDurationSeconds", 5, 1, 60);
        b.pop();

        b.push("breakthrough");
        BT_ATTACKER_TICKETS = b
                .comment("Total respawn tickets the attacking team starts a Breakthrough round with.",
                        "Each attacker death consumes one; once exhausted, that death is permanent for the round.")
                .defineInRange("attackerTickets", 30, 1, 100000);
        BT_SECTOR_TIME_LIMIT_SECONDS = b
                .comment("Default seconds the attacker has to clear the active sector before the defenders win.",
                        "Overridable per sector with /conquest sector <n> timelimit.")
                .defineInRange("sectorTimeLimitSeconds", 300, 10, 86400);
        BT_SECTOR_TIME_EXTENSION_ON_CAPTURE = b
                .comment("Seconds added to the active sector's remaining time whenever the attacker captures",
                        "one of its capture points (not just on clearing the whole sector).")
                .defineInRange("sectorTimeExtensionOnCapture", 120, 0, 3600);
        BT_SECTOR_AREA_TRANSITION_GRACE_SECONDS = b
                .comment("Seconds after a sector is cleared before the next sector's combat area (if it has",
                        "one, see /conquest sector <n> area) starts being enforced as an out-of-bounds",
                        "boundary. Gives players time to walk into the new area without being executed for",
                        "still being outside it. No effect on sectors with no combat area set.")
                .defineInRange("sectorAreaTransitionGraceSeconds", 20, 0, 600);
        BT_SECTOR_RETREAT_SECONDS = b
                .comment("Longest the retreat phase after a captured sector may last. It ends early once every living",
                        "defender has reached the next sector's combat area. Until it ends the front line stays put:",
                        "attackers can't enter the next sector and the sector timer is paused. 0 disables the phase.")
                .defineInRange("sectorRetreatSeconds", 60, 0, 600);
        BT_RETREAT_KILL_TICKETS = b
                .comment("Tickets added to the attacker's shared pool per defender killed during the retreat phase.")
                .defineInRange("retreatKillTickets", 1, 0, 1000);
        BT_TICKETS_PER_SECTOR_CAPTURE = b
                .comment("Tickets added to the attacker's shared pool whenever a sector is fully captured and",
                        "the front line advances (not per individual capture point, see",
                        "sectorTimeExtensionOnCapture for that). 0 disables the bonus. Not awarded on the final",
                        "sector, since capturing it ends the round immediately.")
                .defineInRange("ticketsPerSectorCapture", 10, 0, 100000);
        RANGE_RESET_INTERVAL_SECONDS = b
                .comment("Seconds between automatic terrain resets of the training range (/conquest range set),",
                        "independent of round state — always ticking as long as the server is up. Also",
                        "teleports/heals every online range-team player back into the area. No effect if no",
                        "range area is set.")
                .defineInRange("rangeResetIntervalSeconds", 1800, 60, 86400);
        b.pop();

        b.push("terrainDestruction");
        TERRAIN_DESTRUCTION_ENABLED = b
                .comment("If true, explosions (TNT, creepers, and any other mod's explosions) that happen while",
                        "a round is STARTING (countdown) or IN_PROGRESS carve a crater instead of vanilla's block",
                        "removal, and the damage is restored the next time /conquest start runs.")
                .define("terrainDestructionEnabled", true);
        TERRAIN_RESTORE_DELAY_SECONDS = b
                .comment("Seconds between running /conquest boundary restore or /conquest range reset and the",
                        "terrain actually being pasted back. A chat warning is broadcast the instant the command",
                        "runs, giving players time to clear the area first. 0 restores instantly with no warning.")
                .defineInRange("terrainRestoreDelaySeconds", 5, 0, 60);
        INDESTRUCTIBLE_BLOCKS = b
                .comment("Block registry names that are never destroyed by conquest terrain destruction,",
                        "regardless of blast resistance. Format: \"modid:block_id\".")
                .defineList("indestructibleBlocks",
                        List.of("minecraft:bedrock", "minecraft:chest", "minecraft:trapped_chest",
                                "minecraft:barrel", "minecraft:end_portal_frame", "squadtpconquest:conquest_flag",
                                "classloadout:guard_spawner"),
                        o -> o instanceof String);
        CRATER_RUBBLE_BLOCK = b
                .comment("Block placed in the outer ring of a crater (see craterRubbleRingRatio).",
                        "Format: \"modid:block_id\".")
                .define("craterRubbleBlock", "minecraft:coarse_dirt");
        CRATER_RUBBLE_RING_RATIO = b
                .comment("Fraction (0.0-1.0) of an explosion's affected blocks, by distance from the blast center,",
                        "that become craterRubbleBlock instead of air. 0.25 means the outer 25% (by distance) is",
                        "rubble and the inner 75% is air.")
                .defineInRange("craterRubbleRingRatio", 0.25, 0.0, 1.0);
        MAX_BLOCKS_PER_EXPLOSION = b
                .comment("Safety cap: at most this many of an explosion's affected blocks (closest to the blast",
                        "center first) are turned into crater/rubble. Any remainder is left to vanilla's default",
                        "explosion handling instead of being skipped, so very large explosions degrade gracefully",
                        "rather than lagging the server.")
                .defineInRange("maxBlocksPerExplosion", 200, 1, 100000);
        b.pop();

        b.push("classloadout");
        CLASSLOADOUT_POINTS_WIN = b
                .comment("Flat classloadout shop points (see /class buy) awarded to every online combatant on the",
                        "winning team when a round ends. 0 disables the award for winners. No-op if classloadout",
                        "isn't installed.")
                .defineInRange("classloadoutPointsWin", 100, 0, 1000000);
        CLASSLOADOUT_POINTS_LOSE = b
                .comment("Same as classloadoutPointsWin, but for the losing team - and for every online combatant",
                        "on a draw or an admin-forced /conquest stop, since neither has a winning side.")
                .defineInRange("classloadoutPointsLose", 50, 0, 1000000);
        b.pop();

        b.push("export");
        MATCH_EXPORT_ENABLED = b
                .comment("If true, every finished round (not /conquest stop) is written as a JSON file to",
                        "squadtpconquest/matches/ in the server folder, for the Discord bot or other tools.")
                .define("matchExportEnabled", false);
        b.pop();

        SPEC = b.build();
    }

    private Config() {}
}
