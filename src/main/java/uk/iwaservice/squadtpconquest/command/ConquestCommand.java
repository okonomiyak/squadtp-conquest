package uk.iwaservice.squadtpconquest.command;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.registries.ForgeRegistries;
import uk.iwaservice.squadtp.squad.Squad;
import uk.iwaservice.squadtp.squad.SquadManager;
import uk.iwaservice.squadtpconquest.Config;
import uk.iwaservice.squadtpconquest.conquest.CallIn;
import uk.iwaservice.squadtpconquest.conquest.CallIns;
import uk.iwaservice.squadtpconquest.conquest.CapturePoint;
import uk.iwaservice.squadtpconquest.conquest.ConquestManager;
import uk.iwaservice.squadtpconquest.conquest.GameMode;
import uk.iwaservice.squadtpconquest.conquest.MapPreset;
import uk.iwaservice.squadtpconquest.conquest.ProtectZone;
import uk.iwaservice.squadtpconquest.conquest.RoundState;
import uk.iwaservice.squadtpconquest.conquest.Sector;
import uk.iwaservice.squadtpconquest.conquest.SpawnZone;
import uk.iwaservice.squadtpconquest.conquest.Team;
import uk.iwaservice.squadtpconquest.conquest.ZoneSelection;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * /conquest command tree. Like squadtp, every conquest operation enters the
 * server exclusively through here — no custom C2S packets.
 */
public final class ConquestCommand {

    /** One adjustable server-config value: parses a raw command argument and reports its current value. */
    private record ConfigEntry(Function<String, Boolean> setter, Supplier<String> getter) {}

    private static final Map<String, ConfigEntry> CONFIG_KEYS = new LinkedHashMap<>();

    static {
        CONFIG_KEYS.put("captureRadius", intEntry(Config.CAPTURE_RADIUS));
        CONFIG_KEYS.put("captureRatePerSecond", doubleEntry(Config.CAPTURE_RATE_PER_SECOND));
        CONFIG_KEYS.put("captureRateMaxPlayers", intEntry(Config.CAPTURE_RATE_MAX_PLAYERS));
        CONFIG_KEYS.put("ticketBleedInterval", intEntry(Config.TICKET_BLEED_INTERVAL));
        CONFIG_KEYS.put("ticketBleedAmount", intEntry(Config.TICKET_BLEED_AMOUNT));
        CONFIG_KEYS.put("startingTickets", intEntry(Config.STARTING_TICKETS));
        CONFIG_KEYS.put("roundTimeLimitSeconds", intEntry(Config.ROUND_TIME_LIMIT_SECONDS));
        CONFIG_KEYS.put("resultDisplaySeconds", intEntry(Config.RESULT_DISPLAY_SECONDS));
        CONFIG_KEYS.put("endOnTeamEmpty", boolEntry(Config.END_ON_TEAM_EMPTY));
        CONFIG_KEYS.put("autoResetAfterResult", boolEntry(Config.AUTO_RESET_AFTER_RESULT));
        CONFIG_KEYS.put("matchExportEnabled", boolEntry(Config.MATCH_EXPORT_ENABLED));
        CONFIG_KEYS.put("ticketCostPerRespawn", intEntry(Config.TICKET_COST_PER_RESPAWN));
        CONFIG_KEYS.put("lockTeamChangeDuringRound", boolEntry(Config.LOCK_TEAM_CHANGE_DURING_ROUND));
        CONFIG_KEYS.put("teamJoinRequiresOp", boolEntry(Config.TEAM_JOIN_REQUIRES_OP));
        CONFIG_KEYS.put("maxHealth", doubleEntry(Config.MAX_HEALTH));
        CONFIG_KEYS.put("selfDamageEnabled", boolEntry(Config.SELF_DAMAGE_ENABLED));
        CONFIG_KEYS.put("selfDamageMultiplier", doubleEntry(Config.SELF_DAMAGE_MULTIPLIER));
        CONFIG_KEYS.put("startCountdownSeconds", intEntry(Config.START_COUNTDOWN_SECONDS));
        CONFIG_KEYS.put("tdmStartingTickets", intEntry(Config.TDM_STARTING_TICKETS));
        CONFIG_KEYS.put("kothTargetScore", intEntry(Config.KOTH_TARGET_SCORE));
        CONFIG_KEYS.put("kothRotationSeconds", intEntry(Config.KOTH_ROTATION_SECONDS));
        CONFIG_KEYS.put("kothAnnounceSeconds", intEntry(Config.KOTH_ANNOUNCE_SECONDS));
        CONFIG_KEYS.put("sdmKillLimit", intEntry(Config.SDM_KILL_LIMIT));
        CONFIG_KEYS.put("sdmSquadSize", intEntry(Config.SDM_SQUAD_SIZE));
        CONFIG_KEYS.put("assistWindowSeconds", intEntry(Config.ASSIST_WINDOW_SECONDS));
        CONFIG_KEYS.put("scorePerKill", intEntry(Config.SCORE_PER_KILL));
        CONFIG_KEYS.put("scorePerAssist", intEntry(Config.SCORE_PER_ASSIST));
        CONFIG_KEYS.put("scorePerRevive", intEntry(Config.SCORE_PER_REVIVE));
        CONFIG_KEYS.put("scorePerCapture", intEntry(Config.SCORE_PER_CAPTURE));
        CONFIG_KEYS.put("scorePerObjectiveKill", intEntry(Config.SCORE_PER_OBJECTIVE_KILL));
        CONFIG_KEYS.put("scorePerKillStreak", intEntry(Config.SCORE_PER_KILL_STREAK));
        CONFIG_KEYS.put("dailyMissionScore", intEntry(Config.DAILY_MISSION_SCORE));
        CONFIG_KEYS.put("killFeedDurationSeconds", intEntry(Config.KILL_FEED_DURATION_SECONDS));
        CONFIG_KEYS.put("ticketsPerSectorCapture", intEntry(Config.BT_TICKETS_PER_SECTOR_CAPTURE));
        CONFIG_KEYS.put("sectorRetreatSeconds", intEntry(Config.BT_SECTOR_RETREAT_SECONDS));
        CONFIG_KEYS.put("retreatKillTickets", intEntry(Config.BT_RETREAT_KILL_TICKETS));
        CONFIG_KEYS.put("homeZoneKillSeconds", intEntry(Config.HOME_ZONE_KILL_SECONDS));
        CONFIG_KEYS.put("teamBeaconWarnSeconds", intEntry(Config.TEAM_BEACON_WARN_SECONDS));
    }

    private static ConfigEntry intEntry(ForgeConfigSpec.IntValue value) {
        return new ConfigEntry(raw -> {
            try {
                value.set(Integer.parseInt(raw));
                return true;
            } catch (NumberFormatException e) {
                return false;
            }
        }, () -> String.valueOf(value.get()));
    }

    private static ConfigEntry doubleEntry(ForgeConfigSpec.DoubleValue value) {
        return new ConfigEntry(raw -> {
            try {
                value.set(Double.parseDouble(raw));
                return true;
            } catch (NumberFormatException e) {
                return false;
            }
        }, () -> String.valueOf(value.get()));
    }

    private static ConfigEntry boolEntry(ForgeConfigSpec.BooleanValue value) {
        return new ConfigEntry(raw -> {
            if (!raw.equalsIgnoreCase("true") && !raw.equalsIgnoreCase("false")) {
                return false;
            }
            value.set(Boolean.parseBoolean(raw));
            return true;
        }, () -> String.valueOf(value.get()));
    }

    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> POINT_NAMES =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    ConquestManager.get(ctx.getSource().getServer()).getPoints().stream()
                            .map(CapturePoint::getName), builder);

    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> PRESET_NAMES =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    ConquestManager.get(ctx.getSource().getServer()).getPresetNames(), builder);

    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> PROTECT_ZONE_NAMES =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    ConquestManager.get(ctx.getSource().getServer()).getProtectZones().stream()
                            .map(ProtectZone::getName), builder);

    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> SPAWN_ZONE_NAMES =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    ConquestManager.get(ctx.getSource().getServer()).getSpawnZones().stream()
                            .map(SpawnZone::getName), builder);

    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> CALLIN_NAMES =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    ConquestManager.get(ctx.getSource().getServer()).callIns().getCallIns().stream()
                            .map(CallIn::getName), builder);

    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> SECTOR_NUMBERS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    ConquestManager.get(ctx.getSource().getServer()).getSectors().stream()
                            .map(sector -> String.valueOf(sector.getNumber())), builder);

    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> PROTECTED_BLOCKS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(
                    ConquestManager.get(ctx.getSource().getServer()).getProtectedBlocks(), builder);

    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> ALL_BLOCKS =
            (ctx, builder) -> SharedSuggestionProvider.suggestResource(ForgeRegistries.BLOCKS.getKeys(), builder);

    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> ALL_ITEMS =
            (ctx, builder) -> SharedSuggestionProvider.suggestResource(ForgeRegistries.ITEMS.getKeys(), builder);

    /** Suggests true/false when the chosen config key currently holds a boolean. */
    private static final com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> CONFIG_VALUES =
            (ctx, builder) -> {
                ConfigEntry entry = CONFIG_KEYS.get(StringArgumentType.getString(ctx, "key"));
                if (entry != null) {
                    String current = entry.getter().get();
                    if (current.equals("true") || current.equals("false")) {
                        return SharedSuggestionProvider.suggest(new String[]{"true", "false"}, builder);
                    }
                }
                return builder.buildFuture();
            };

    /** Readable colors only (no BLACK - unreadable against the scoreboard's dark panel) plus "default" to reset. */
    private static final String[] NAME_COLOR_CHOICES = {"white", "red", "blue", "green", "yellow", "aqua",
            "light_purple", "gold", "gray", "dark_gray", "dark_red", "dark_blue", "dark_green", "dark_aqua",
            "dark_purple", "default"};

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("conquest")
                .then(Commands.literal("team")
                        .then(Commands.literal("join")
                                .then(Commands.argument("team", StringArgumentType.word())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(new String[]{"a", "b", "admin", "range", "spectator", "waiting"}, b))
                                        .executes(ConquestCommand::joinTeam)
                                        .then(Commands.argument("player", EntityArgument.players())
                                                .requires(src -> src.hasPermission(2))
                                                .executes(ConquestCommand::joinTeamOther))))
                        .then(Commands.literal("leave")
                                .executes(ConquestCommand::leaveTeam)
                                .then(Commands.argument("player", EntityArgument.players())
                                        .requires(src -> src.hasPermission(2))
                                        .executes(ConquestCommand::leaveTeamOther)))
                        .then(Commands.literal("shuffle")
                                .requires(src -> src.hasPermission(2))
                                .executes(ConquestCommand::shuffleTeams)))
                .then(Commands.literal("spot")
                        .then(Commands.argument("target", EntityArgument.player())
                                .executes(ConquestCommand::spot)))
                .then(Commands.literal("pin")
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(ConquestCommand::pin))
                        .then(Commands.literal("clear")
                                .executes(ConquestCommand::pinClear)))
                .then(Commands.literal("suicide")
                        .executes(ConquestCommand::suicide))
                .then(Commands.literal("namecolor")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.argument("color", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(NAME_COLOR_CHOICES, b))
                                .executes(ConquestCommand::nameColor)
                                .then(Commands.argument("targets", EntityArgument.players())
                                        .executes(ConquestCommand::nameColorOther))))
                .then(Commands.literal("breakthrough")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("attacker")
                                .then(Commands.argument("team", StringArgumentType.word())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(new String[]{"a", "b"}, b))
                                        .executes(ConquestCommand::teamAssign))))
                .then(Commands.literal("point")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("add")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .executes(ctx -> addPoint(ctx, Config.CAPTURE_RADIUS.get()))
                                        .then(Commands.argument("radius", IntegerArgumentType.integer(2, 64))
                                                .executes(ctx -> addPoint(ctx, IntegerArgumentType.getInteger(ctx, "radius"))))))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests(POINT_NAMES)
                                        .executes(ConquestCommand::removePoint)))
                        .then(Commands.literal("list").executes(ConquestCommand::pointList)))
                .then(Commands.literal("spawn")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.argument("team", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(new String[]{"a", "b"}, b))
                                .executes(ConquestCommand::setSpawn)
                                .then(Commands.literal("second")
                                        .executes(ConquestCommand::setSpawn2))))
                .then(Commands.literal("gather")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("set").executes(ConquestCommand::setGatherPoint))
                        .then(Commands.literal("remove").executes(ConquestCommand::removeGatherPoint))
                        .then(Commands.literal("list").executes(ConquestCommand::gatherList)))
                .then(Commands.literal("zone")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.argument("team", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(new String[]{"a", "b"}, b))
                                .then(Commands.literal("set")
                                        .executes(ConquestCommand::setZoneFromWand)
                                        .then(Commands.argument("pos1", BlockPosArgument.blockPos())
                                                .then(Commands.argument("pos2", BlockPosArgument.blockPos())
                                                        .executes(ConquestCommand::setZone))))
                                .then(Commands.literal("corner1").executes(ctx -> setZoneCorner(ctx, true)))
                                .then(Commands.literal("corner2").executes(ctx -> setZoneCorner(ctx, false)))
                                .then(Commands.literal("remove").executes(ConquestCommand::removeZone)))
                        .then(Commands.literal("list").executes(ConquestCommand::zoneList)))
                .then(Commands.literal("protectzone")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("add")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .executes(ConquestCommand::protectZoneAddFromWand)
                                        .then(Commands.argument("pos1", BlockPosArgument.blockPos())
                                                .then(Commands.argument("pos2", BlockPosArgument.blockPos())
                                                        .executes(ConquestCommand::protectZoneAdd)))))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests(PROTECT_ZONE_NAMES)
                                        .executes(ConquestCommand::protectZoneRemove)))
                        .then(Commands.literal("list").executes(ConquestCommand::protectZoneList)))
                .then(Commands.literal("spawnzone")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("add")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .executes(ConquestCommand::spawnZoneAddFromWand)
                                        .then(Commands.argument("pos1", BlockPosArgument.blockPos())
                                                .then(Commands.argument("pos2", BlockPosArgument.blockPos())
                                                        .executes(ConquestCommand::spawnZoneAdd)))))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests(SPAWN_ZONE_NAMES)
                                        .executes(ConquestCommand::spawnZoneRemove)))
                        .then(Commands.literal("list").executes(ConquestCommand::spawnZoneList)))
                .then(Commands.literal("protectblock")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("add")
                                .then(Commands.argument("block", ResourceLocationArgument.id())
                                        .suggests(ALL_BLOCKS)
                                        .executes(ConquestCommand::protectBlockAdd)))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("block", ResourceLocationArgument.id())
                                        .suggests(PROTECTED_BLOCKS)
                                        .executes(ConquestCommand::protectBlockRemove)))
                        .then(Commands.literal("list").executes(ConquestCommand::protectBlockList)))
                .then(Commands.literal("boundary")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("set")
                                .executes(ConquestCommand::setBoundaryFromWand)
                                .then(Commands.argument("pos1", BlockPosArgument.blockPos())
                                        .then(Commands.argument("pos2", BlockPosArgument.blockPos())
                                                .executes(ConquestCommand::setBoundary))))
                        .then(Commands.literal("corner1").executes(ctx -> setBoundaryCorner(ctx, true)))
                        .then(Commands.literal("corner2").executes(ctx -> setBoundaryCorner(ctx, false)))
                        .then(Commands.literal("remove").executes(ConquestCommand::removeBoundary))
                        .then(Commands.literal("list").executes(ConquestCommand::boundaryList))
                        .then(Commands.literal("restore").executes(ConquestCommand::boundaryRestore)))
                .then(Commands.literal("terrain")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("set")
                                .executes(ConquestCommand::setTerrainFromWand)
                                .then(Commands.argument("pos1", BlockPosArgument.blockPos())
                                        .then(Commands.argument("pos2", BlockPosArgument.blockPos())
                                                .executes(ConquestCommand::setTerrain))))
                        .then(Commands.literal("corner1").executes(ctx -> setTerrainCorner(ctx, true)))
                        .then(Commands.literal("corner2").executes(ctx -> setTerrainCorner(ctx, false)))
                        .then(Commands.literal("remove").executes(ConquestCommand::removeTerrain))
                        .then(Commands.literal("list").executes(ConquestCommand::terrainList))
                        .then(Commands.literal("restore").executes(ConquestCommand::boundaryRestore)))
                .then(Commands.literal("vehiclearea")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("set")
                                .executes(ConquestCommand::setVehicleAreaFromWand)
                                .then(Commands.argument("pos1", BlockPosArgument.blockPos())
                                        .then(Commands.argument("pos2", BlockPosArgument.blockPos())
                                                .executes(ConquestCommand::setVehicleArea))))
                        .then(Commands.literal("corner1").executes(ctx -> setVehicleAreaCorner(ctx, true)))
                        .then(Commands.literal("corner2").executes(ctx -> setVehicleAreaCorner(ctx, false)))
                        .then(Commands.literal("remove").executes(ConquestCommand::removeVehicleArea))
                        .then(Commands.literal("list").executes(ConquestCommand::vehicleAreaList)))
                .then(Commands.literal("range")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("set")
                                .executes(ConquestCommand::setRangeFromWand)
                                .then(Commands.argument("pos1", BlockPosArgument.blockPos())
                                        .then(Commands.argument("pos2", BlockPosArgument.blockPos())
                                                .executes(ConquestCommand::setRange))))
                        .then(Commands.literal("corner1").executes(ctx -> setRangeCorner(ctx, true)))
                        .then(Commands.literal("corner2").executes(ctx -> setRangeCorner(ctx, false)))
                        .then(Commands.literal("remove").executes(ConquestCommand::removeRange))
                        .then(Commands.literal("list").executes(ConquestCommand::rangeList))
                        .then(Commands.literal("reset").executes(ConquestCommand::rangeReset))
                        .then(Commands.literal("spawn")
                                .then(Commands.literal("set").executes(ConquestCommand::setRangeSpawn))
                                .then(Commands.literal("remove").executes(ConquestCommand::removeRangeSpawn))))
                .then(Commands.literal("callin")
                        .then(Commands.literal("add")
                                .requires(src -> src.hasPermission(2))
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("cost", IntegerArgumentType.integer(0))
                                                .then(Commands.argument("item", ResourceLocationArgument.id())
                                                        .suggests(ALL_ITEMS)
                                                        .executes(ctx -> callInAdd(ctx, 1))
                                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 64))
                                                                .executes(ctx -> callInAdd(ctx, IntegerArgumentType.getInteger(ctx, "count"))))))))
                        .then(Commands.literal("uav")
                                .requires(src -> src.hasPermission(2))
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("cost", IntegerArgumentType.integer(0))
                                                .then(Commands.argument("seconds", IntegerArgumentType.integer(1))
                                                        .executes(ctx -> callInUav(ctx, 0))
                                                        .then(Commands.argument("radius", IntegerArgumentType.integer(0))
                                                                .executes(ctx -> callInUav(ctx, IntegerArgumentType.getInteger(ctx, "radius"))))))))
                        .then(Commands.literal("remove")
                                .requires(src -> src.hasPermission(2))
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests(CALLIN_NAMES)
                                        .executes(ConquestCommand::callInRemove)))
                        .then(Commands.literal("list").executes(ConquestCommand::callInList))
                        .then(Commands.literal("use")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests(CALLIN_NAMES)
                                        .executes(ConquestCommand::callInUse))))
                .then(Commands.literal("mode")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("set")
                                .then(Commands.argument("mode", StringArgumentType.word())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(new String[]{"conquest", "tdm", "breakthrough", "sdm", "koth"}, b))
                                        .executes(ConquestCommand::setMode))))
                .then(Commands.literal("sector")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("list").executes(ConquestCommand::sectorList))
                        .then(Commands.argument("number", IntegerArgumentType.integer(1))
                                .suggests(SECTOR_NUMBERS)
                                .then(Commands.literal("point")
                                        .then(Commands.argument("name", StringArgumentType.word())
                                                .executes(ctx -> sectorAdd(ctx, Config.CAPTURE_RADIUS.get()))
                                                .then(Commands.argument("radius", IntegerArgumentType.integer(2, 64))
                                                        .executes(ctx -> sectorAdd(ctx, IntegerArgumentType.getInteger(ctx, "radius"))))))
                                .then(Commands.literal("spawn")
                                        .then(Commands.argument("side", StringArgumentType.word())
                                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(new String[]{"attacker", "defender"}, b))
                                                .executes(ConquestCommand::sectorSpawnSet)))
                                .then(Commands.literal("timelimit")
                                        .then(Commands.argument("seconds", IntegerArgumentType.integer(0, 86400))
                                                .executes(ConquestCommand::sectorTimeLimitSet)))
                                .then(Commands.literal("area")
                                        .executes(ConquestCommand::sectorAreaSetFromWand)
                                        .then(Commands.argument("pos1", BlockPosArgument.blockPos())
                                                .then(Commands.argument("pos2", BlockPosArgument.blockPos())
                                                        .executes(ConquestCommand::sectorAreaSet)))
                                        .then(Commands.literal("corner1")
                                                .executes(ctx -> sectorAreaCornerSet(ctx, true)))
                                        .then(Commands.literal("corner2")
                                                .executes(ctx -> sectorAreaCornerSet(ctx, false)))
                                        .then(Commands.literal("remove")
                                                .executes(ConquestCommand::sectorAreaRemove)))
                                .then(Commands.literal("role")
                                        .then(Commands.argument("role", StringArgumentType.word())
                                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(new String[]{"normal", "attacker_base", "defender_base"}, b))
                                                .executes(ConquestCommand::sectorRoleSet)))
                                .then(Commands.literal("remove")
                                        .executes(ConquestCommand::sectorRemove))))
                .then(Commands.literal("preset")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("save")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests(PRESET_NAMES)
                                        .executes(ConquestCommand::presetSave)))
                        .then(Commands.literal("load")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests(PRESET_NAMES)
                                        .executes(ConquestCommand::presetLoad)))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests(PRESET_NAMES)
                                        .executes(ConquestCommand::presetRemove)))
                        .then(Commands.literal("list").executes(ConquestCommand::presetList)))
                .then(Commands.literal("start")
                        .requires(src -> src.hasPermission(2))
                        .executes(ConquestCommand::start))
                .then(Commands.literal("stop")
                        .requires(src -> src.hasPermission(2))
                        .executes(ConquestCommand::stop))
                .then(Commands.literal("reset")
                        .requires(src -> src.hasPermission(2))
                        .executes(ConquestCommand::reset))
                .then(Commands.literal("config")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("list").executes(ConquestCommand::configList))
                        .then(Commands.literal("set")
                                .then(Commands.argument("key", StringArgumentType.word())
                                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(CONFIG_KEYS.keySet(), b))
                                        .then(Commands.argument("value", StringArgumentType.greedyString())
                                                .suggests(CONFIG_VALUES)
                                                .executes(ConquestCommand::configSet)))))
                .then(Commands.literal("career")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("reset")
                                .then(Commands.argument("player", GameProfileArgument.gameProfile())
                                        .executes(ConquestCommand::careerReset))))
                .then(Commands.literal("status")
                        .executes(ConquestCommand::status)));
    }

    private static int joinTeam(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        Team team = Team.byKey(StringArgumentType.getString(ctx, "team"));
        if (team == null) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_team"));
        }
        if (team == Team.ADMIN && !ctx.getSource().hasPermission(2)) {
            return fail(ctx, Component.translatable("conquest.msg.admin_team_requires_op"));
        }
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (!ctx.getSource().hasPermission(2)) {
            if (Config.TEAM_JOIN_REQUIRES_OP.get()) {
                return fail(ctx, Component.translatable("conquest.msg.team_join_requires_op"));
            }
            if (Config.LOCK_TEAM_CHANGE_DURING_ROUND.get() && manager.getState() == RoundState.IN_PROGRESS) {
                return fail(ctx, Component.translatable("conquest.msg.team_change_locked"));
            }
        }
        manager.joinTeam(player, team);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.team_joined", team.display()), false);
        return 1;
    }

    /** Back to no team (neutral); same permission gates as {@link #joinTeam}. */
    private static int leaveTeam(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (!ctx.getSource().hasPermission(2)) {
            if (Config.TEAM_JOIN_REQUIRES_OP.get()) {
                return fail(ctx, Component.translatable("conquest.msg.team_join_requires_op"));
            }
            if (Config.LOCK_TEAM_CHANGE_DURING_ROUND.get() && manager.getState() == RoundState.IN_PROGRESS) {
                return fail(ctx, Component.translatable("conquest.msg.team_change_locked"));
            }
        }
        if (!manager.leaveTeam(player)) {
            return fail(ctx, Component.translatable("conquest.msg.not_in_team"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.team_left"), false);
        return 1;
    }

    /** OP-only: {@link #leaveTeam} for other players. */
    private static int leaveTeamOther(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Collection<ServerPlayer> targets = EntityArgument.getPlayers(ctx, "player");
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        int count = 0;
        for (ServerPlayer target : targets) {
            if (manager.leaveTeam(target)) {
                target.displayClientMessage(Component.translatable("conquest.msg.team_left"), true);
                count++;
            }
        }
        int left = count;
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.team_left_other", left), true);
        return left;
    }

    /**
     * OP-only: assigns other players to a team, e.g. to fix someone AFK at the team-select screen
     * or bulk-assign everyone at once with a selector like {@code @a}.
     */
    private static int joinTeamOther(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Collection<ServerPlayer> targets = EntityArgument.getPlayers(ctx, "player");
        Team team = Team.byKey(StringArgumentType.getString(ctx, "team"));
        if (team == null) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_team"));
        }
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        for (ServerPlayer target : targets) {
            manager.joinTeam(target, team);
            target.displayClientMessage(Component.translatable("conquest.msg.team_joined", team.display()), true);
        }
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.team_joined_other", targets.size(), team.display()), true);
        return targets.size();
    }

    /**
     * Marks an enemy's position for the spotter's team (see {@link ConquestManager#spotPlayer}).
     * Triggered by the client's spot key after its own line-of-sight/team raycast, so failures
     * here are silent (0, no chat message) rather than user-facing errors — the client has
     * already filtered out anything a legitimate press wouldn't send.
     */
    private static int spot(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer spotter = ctx.getSource().getPlayerOrException();
        ServerPlayer target = EntityArgument.getPlayer(ctx, "target");
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (manager.getState() != RoundState.IN_PROGRESS) {
            return 0;
        }
        Team spotterTeam = manager.teamOf(spotter.getUUID());
        Team targetTeam = manager.teamOf(target.getUUID());
        if (!spotterTeam.isCombatant() || !targetTeam.isCombatant() || manager.sameSide(spotter.getUUID(), target.getUUID())
                || !target.isAlive()) {
            return 0;
        }
        return manager.spotPlayer(ctx.getSource().getServer(), spotter, target) ? 1 : 0;
    }

    /**
     * Marks a location for the placer's team (see {@link ConquestManager#placePin}). Triggered by
     * the client's pin key after its own line-of-sight raycast, so failures here are silent (0, no
     * chat message) rather than user-facing errors — same convention as {@link #spot}.
     */
    private static int pin(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer placer = ctx.getSource().getPlayerOrException();
        BlockPos pos = BlockPosArgument.getBlockPos(ctx, "pos");
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (manager.getState() != RoundState.IN_PROGRESS || !manager.teamOf(placer.getUUID()).isCombatant()) {
            return 0;
        }
        return manager.placePin(ctx.getSource().getServer(), placer, placer.serverLevel().dimension(), pos) ? 1 : 0;
    }

    /** Removes the caller's own active pin early. Triggered by sneak+pin-key on the client. */
    private static int pinClear(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer placer = ctx.getSource().getPlayerOrException();
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        manager.clearPin(ctx.getSource().getServer(), placer);
        return 1;
    }

    /**
     * Self-service, no OP permission needed - instant, real death (not a down), same as the Mikan
     * item or a zone/boundary execution: {@code player.hurt(genericKill, MAX_VALUE)} bypasses
     * squadtp's downed-conversion. Triggered by the Suicide button on {@code ConquestScoreScreen}.
     * Silent no-op (0, no chat message) if already dead - same convention as {@link #spot}/{@link #pin}.
     */
    private static int suicide(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        if (!player.isAlive()) {
            return 0;
        }
        player.hurt(player.damageSources().genericKill(), Float.MAX_VALUE);
        return 1;
    }

    /**
     * OP-only, purely cosmetic: picks the color the caller's own name (or, with the optional
     * {@code targets} argument, the named players' names) renders in on
     * {@code ConquestScoreScreen} (both round and lifetime tabs), visible to everyone viewing the
     * scoreboard, not just the target. "default"/"reset" clears it back to the screen's normal
     * text color.
     */
    private static int nameColor(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        return applyNameColor(ctx, List.of(ctx.getSource().getPlayerOrException()), false);
    }

    private static int nameColorOther(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        return applyNameColor(ctx, EntityArgument.getPlayers(ctx, "targets"), true);
    }

    private static int applyNameColor(CommandContext<CommandSourceStack> ctx, Collection<ServerPlayer> targets,
                                      boolean other) {
        String raw = StringArgumentType.getString(ctx, "color").toLowerCase(Locale.ROOT);
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (raw.equals("default") || raw.equals("reset")) {
            targets.forEach(t -> manager.clearNameColor(t.getUUID()));
            ctx.getSource().sendSuccess(() -> other
                    ? Component.translatable("conquest.msg.namecolor_reset_other", targets.size())
                    : Component.translatable("conquest.msg.namecolor_reset"), false);
            return targets.size();
        }
        ChatFormatting color = ChatFormatting.getByName(raw);
        if (color == null || !color.isColor()) {
            return fail(ctx, Component.translatable("conquest.msg.namecolor_invalid"));
        }
        targets.forEach(t -> manager.setNameColor(t.getUUID(), color));
        ctx.getSource().sendSuccess(() -> other
                ? Component.translatable("conquest.msg.namecolor_set_other", targets.size(), color.getName())
                : Component.translatable("conquest.msg.namecolor_set", color.getName()), false);
        return targets.size();
    }

    private static int setMode(CommandContext<CommandSourceStack> ctx) {
        GameMode mode = GameMode.byKey(StringArgumentType.getString(ctx, "mode"));
        if (mode == null) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_mode"));
        }
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (!manager.setMode(mode)) {
            return fail(ctx, Component.translatable("conquest.msg.mode_locked"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.mode_set", mode.display()), true);
        return 1;
    }

    private static int presetSave(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        manager.savePreset(name);
        MapPreset preset = manager.getPreset(name);
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.preset_saved",
                name, preset.getPoints().size(), preset.getMode().display()), true);
        return 1;
    }

    private static int presetLoad(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        MinecraftServer server = ctx.getSource().getServer();
        ConquestManager.LoadPresetResult result = ConquestManager.get(server).loadPreset(server, name);
        return switch (result) {
            case OK -> {
                ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.preset_loaded", name), true);
                yield 1;
            }
            case NOT_FOUND -> fail(ctx, Component.translatable("conquest.msg.preset_not_found", name));
            case ROUND_ACTIVE -> fail(ctx, Component.translatable("conquest.msg.preset_locked"));
        };
    }

    private static int presetRemove(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        if (!ConquestManager.get(ctx.getSource().getServer()).removePreset(name)) {
            return fail(ctx, Component.translatable("conquest.msg.preset_not_found", name));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.preset_removed", name), true);
        return 1;
    }

    private static int presetList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (manager.getPresetNames().isEmpty()) {
            return fail(ctx, Component.translatable("conquest.msg.no_preset"));
        }
        MutableComponent msg = Component.translatable("conquest.msg.preset_list_header").withStyle(ChatFormatting.GOLD);
        for (String name : manager.getPresetNames()) {
            MapPreset preset = manager.getPreset(name);
            msg.append("\n").append(Component.translatable("conquest.status.preset",
                    name, preset.getPoints().size(), preset.getMode().display()));
        }
        MutableComponent result = msg;
        ctx.getSource().sendSuccess(() -> result, false);
        return 1;
    }

    private static int teamAssign(CommandContext<CommandSourceStack> ctx) {
        Team attackerTeam = Team.byKey(StringArgumentType.getString(ctx, "team"));
        if (attackerTeam != Team.A && attackerTeam != Team.B) {
            return fail(ctx, Component.translatable("conquest.msg.attacker_must_be_ab"));
        }
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (!manager.setAttackerTeam(attackerTeam)) {
            return fail(ctx, Component.translatable("conquest.msg.mode_locked"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.team_assigned",
                attackerTeam.display(), attackerTeam.opponent().display()), true);
        return 1;
    }

    private static int sectorAdd(CommandContext<CommandSourceStack> ctx, int radius) throws CommandSyntaxException {
        int number = IntegerArgumentType.getInteger(ctx, "number");
        String name = StringArgumentType.getString(ctx, "name");
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ServerLevel level = player.serverLevel();
        ConquestManager.get(ctx.getSource().getServer())
                .addSectorPoint(level, number, name, player.blockPosition(), radius);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.sector_point_added", number, name, radius), true);
        return 1;
    }

    private static int sectorSpawnSet(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        String role = StringArgumentType.getString(ctx, "side");
        if (!role.equalsIgnoreCase("attacker") && !role.equalsIgnoreCase("defender")) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_role"));
        }
        int number = IntegerArgumentType.getInteger(ctx, "number");
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        boolean attackerRole = role.equalsIgnoreCase("attacker");
        boolean ok = ConquestManager.get(ctx.getSource().getServer())
                .setSectorSpawn(player.serverLevel(), number, attackerRole, player.blockPosition());
        if (!ok) {
            return fail(ctx, Component.translatable("conquest.msg.sector_not_found", number));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.sector_spawn_set", role, number), true);
        return 1;
    }

    private static int sectorRoleSet(CommandContext<CommandSourceStack> ctx) {
        int number = IntegerArgumentType.getInteger(ctx, "number");
        Sector.Role role = Sector.Role.fromKey(StringArgumentType.getString(ctx, "role"));
        if (role == null) {
            return fail(ctx, Component.translatable("conquest.msg.sector_unknown_role"));
        }
        int cleared = ConquestManager.get(ctx.getSource().getServer()).setSectorRole(number, role);
        if (cleared == -1) {
            return fail(ctx, Component.translatable("conquest.msg.sector_not_found", number));
        }
        if (cleared == -2) {
            return fail(ctx, Component.translatable("conquest.msg.sector_role_locked"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.sector_role_set", number,
                Component.translatable("conquest.sector.role." + role.key())), true);
        if (cleared > 0) {
            ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.sector_role_cleared", cleared,
                    Component.translatable("conquest.sector.role." + role.key())), true);
        }
        return 1;
    }

    private static int sectorTimeLimitSet(CommandContext<CommandSourceStack> ctx) {
        int number = IntegerArgumentType.getInteger(ctx, "number");
        int seconds = IntegerArgumentType.getInteger(ctx, "seconds");
        if (!ConquestManager.get(ctx.getSource().getServer()).setSectorTimeLimit(number, seconds)) {
            return fail(ctx, Component.translatable("conquest.msg.sector_not_found", number));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.sector_timelimit_set", number, seconds), true);
        return 1;
    }

    private static int sectorAreaSet(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        int number = IntegerArgumentType.getInteger(ctx, "number");
        BlockPos pos1 = BlockPosArgument.getBlockPos(ctx, "pos1");
        BlockPos pos2 = BlockPosArgument.getBlockPos(ctx, "pos2");
        if (!ConquestManager.get(ctx.getSource().getServer()).setSectorArea(ctx.getSource().getLevel(), number, pos1, pos2)) {
            return fail(ctx, Component.translatable("conquest.msg.sector_not_found", number));
        }
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.sector_area_set", number, pos1.toShortString(), pos2.toShortString()), true);
        return 1;
    }

    /** {@code /conquest sector <number> area} with no coordinates: uses the sender's zone wand selection instead. */
    private static int sectorAreaSetFromWand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        int number = IntegerArgumentType.getInteger(ctx, "number");
        BlockPos[] selection = ZoneSelection.get(player);
        if (selection == null) {
            return fail(ctx, Component.translatable("conquest.msg.wand_no_selection"));
        }
        if (!ConquestManager.get(ctx.getSource().getServer()).setSectorArea(player.serverLevel(), number, selection[0], selection[1])) {
            return fail(ctx, Component.translatable("conquest.msg.sector_not_found", number));
        }
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.sector_area_set", number, selection[0].toShortString(), selection[1].toShortString()), true);
        return 1;
    }

    private static int sectorAreaCornerSet(CommandContext<CommandSourceStack> ctx, boolean corner1) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        int number = IntegerArgumentType.getInteger(ctx, "number");
        if (!ConquestManager.get(ctx.getSource().getServer())
                .setSectorAreaCorner(player.serverLevel(), number, corner1, player.blockPosition())) {
            return fail(ctx, Component.translatable("conquest.msg.sector_not_found", number));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable(
                corner1 ? "conquest.msg.sector_area_corner1_set" : "conquest.msg.sector_area_corner2_set", number), true);
        return 1;
    }

    private static int sectorAreaRemove(CommandContext<CommandSourceStack> ctx) {
        int number = IntegerArgumentType.getInteger(ctx, "number");
        if (!ConquestManager.get(ctx.getSource().getServer()).removeSectorArea(number)) {
            return fail(ctx, Component.translatable("conquest.msg.sector_area_not_found", number));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.sector_area_removed", number), true);
        return 1;
    }

    private static int sectorRemove(CommandContext<CommandSourceStack> ctx) {
        int number = IntegerArgumentType.getInteger(ctx, "number");
        if (!ConquestManager.get(ctx.getSource().getServer()).removeSector(ctx.getSource().getServer(), number)) {
            return fail(ctx, Component.translatable("conquest.msg.sector_not_found", number));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.sector_removed", number), true);
        return 1;
    }

    private static int sectorList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (!manager.hasSectors()) {
            return fail(ctx, Component.translatable("conquest.msg.no_sector"));
        }
        MutableComponent msg = Component.translatable("conquest.msg.sector_list_header").withStyle(ChatFormatting.GOLD);
        for (Sector sector : manager.getSectors()) {
            String timeLimit = sector.getTimeLimitSecondsOverride() > 0
                    ? sector.getTimeLimitSecondsOverride() + "s" : "default";
            msg.append("\n").append(Component.translatable("conquest.status.sector",
                    sector.getNumber(), String.join(", ", sector.getPointNames()), timeLimit,
                    Component.translatable("conquest.sector.role." + sector.getRole().key())));
        }
        MutableComponent result = msg;
        ctx.getSource().sendSuccess(() -> result, false);
        return 1;
    }

    private static int shuffleTeams(CommandContext<CommandSourceStack> ctx) {
        MinecraftServer server = ctx.getSource().getServer();
        ConquestManager manager = ConquestManager.get(server);
        if (manager.getMode() == GameMode.SQUAD_DM
                && (manager.getState() == RoundState.STARTING || manager.getState() == RoundState.IN_PROGRESS)) {
            return fail(ctx, Component.translatable("conquest.msg.shuffle_during_sdm"));
        }
        int count = manager.shuffleTeams(server);
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.shuffled", count), true);
        return count;
    }

    private static int addPoint(CommandContext<CommandSourceStack> ctx, int radius) throws CommandSyntaxException {
        String name = StringArgumentType.getString(ctx, "name");
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ServerLevel level = player.serverLevel();
        ConquestManager.get(ctx.getSource().getServer())
                .setPoint(level, name, player.blockPosition(), radius);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.point_set", name, radius), true);
        return 1;
    }

    private static int removePoint(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        if (!ConquestManager.get(ctx.getSource().getServer()).removePoint(ctx.getSource().getServer(), name)) {
            return fail(ctx, Component.translatable("conquest.msg.point_not_found", name));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.point_removed", name), true);
        return 1;
    }

    private static int pointList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (!manager.hasPoints()) {
            return fail(ctx, Component.translatable("conquest.msg.no_point"));
        }
        MutableComponent msg = Component.translatable("conquest.msg.point_list_header").withStyle(ChatFormatting.GOLD);
        for (CapturePoint point : manager.getPoints()) {
            msg.append("\n").append(Component.translatable("conquest.status.point",
                    point.getName(), point.getPos().toShortString(), point.getRadius(),
                    point.getOwner().display(), (int) point.getFlagLevel()));
        }
        MutableComponent result = msg;
        ctx.getSource().sendSuccess(() -> result, false);
        return 1;
    }

    private static int setSpawn(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        Team team = Team.byKey(StringArgumentType.getString(ctx, "team"));
        if (team == null) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_team"));
        }
        ConquestManager.get(ctx.getSource().getServer())
                .setSpawn(player.serverLevel(), team, player.blockPosition());
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.spawn_set", team.display()), true);
        return 1;
    }

    private static int setSpawn2(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        Team team = Team.byKey(StringArgumentType.getString(ctx, "team"));
        if (team == null) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_team"));
        }
        ConquestManager.get(ctx.getSource().getServer())
                .setSpawn2(player.serverLevel(), team, player.blockPosition());
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.spawn2_set", team.display()), true);
        return 1;
    }

    private static int setGatherPoint(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ConquestManager.get(ctx.getSource().getServer())
                .setGatherPoint(player.serverLevel(), player.blockPosition());
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.gather_set"), true);
        return 1;
    }

    private static int removeGatherPoint(CommandContext<CommandSourceStack> ctx) {
        if (!ConquestManager.get(ctx.getSource().getServer()).removeGatherPoint()) {
            return fail(ctx, Component.translatable("conquest.msg.no_gather_point"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.gather_removed"), true);
        return 1;
    }

    private static int gatherList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        BlockPos pos = manager.getGatherPos();
        if (pos == null) {
            return fail(ctx, Component.translatable("conquest.msg.no_gather_point"));
        }
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.status.gather", pos.toShortString()), false);
        return 1;
    }

    private static int setZone(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Team team = Team.byKey(StringArgumentType.getString(ctx, "team"));
        if (team == null) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_team"));
        }
        BlockPos pos1 = BlockPosArgument.getBlockPos(ctx, "pos1");
        BlockPos pos2 = BlockPosArgument.getBlockPos(ctx, "pos2");
        ConquestManager.get(ctx.getSource().getServer())
                .setZone(ctx.getSource().getLevel(), team, pos1, pos2);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.zone_set", team.display(),
                        pos1.toShortString(), pos2.toShortString()), true);
        return 1;
    }

    /** {@code /conquest zone <a|b> set} with no coordinates: uses the sender's zone wand selection instead. */
    private static int setZoneFromWand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        Team team = Team.byKey(StringArgumentType.getString(ctx, "team"));
        if (team == null) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_team"));
        }
        BlockPos[] selection = ZoneSelection.get(player);
        if (selection == null) {
            return fail(ctx, Component.translatable("conquest.msg.wand_no_selection"));
        }
        ConquestManager.get(ctx.getSource().getServer())
                .setZone(player.serverLevel(), team, selection[0], selection[1]);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.zone_set", team.display(),
                        selection[0].toShortString(), selection[1].toShortString()), true);
        return 1;
    }

    private static int setZoneCorner(CommandContext<CommandSourceStack> ctx, boolean corner1) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        Team team = Team.byKey(StringArgumentType.getString(ctx, "team"));
        if (team == null) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_team"));
        }
        ConquestManager.get(ctx.getSource().getServer())
                .setZoneCorner(player.serverLevel(), team, corner1, player.blockPosition());
        ctx.getSource().sendSuccess(() -> Component.translatable(
                corner1 ? "conquest.msg.zone_corner1_set" : "conquest.msg.zone_corner2_set", team.display()), true);
        return 1;
    }

    private static int removeZone(CommandContext<CommandSourceStack> ctx) {
        Team team = Team.byKey(StringArgumentType.getString(ctx, "team"));
        if (team == null) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_team"));
        }
        if (!ConquestManager.get(ctx.getSource().getServer()).removeZone(team)) {
            return fail(ctx, Component.translatable("conquest.msg.no_zone", team.display()));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.zone_removed", team.display()), true);
        return 1;
    }

    private static int zoneList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        MutableComponent msg = Component.translatable("conquest.msg.zone_list_header").withStyle(ChatFormatting.GOLD);
        boolean any = false;
        for (Team team : new Team[]{Team.A, Team.B}) {
            BlockPos min = manager.getZoneMin(team);
            BlockPos max = manager.getZoneMax(team);
            if (min != null && max != null) {
                any = true;
                msg.append("\n").append(Component.translatable("conquest.status.zone",
                        team.display(), min.toShortString(), max.toShortString()));
            }
        }
        if (!any) {
            return fail(ctx, Component.translatable("conquest.msg.no_zone_any"));
        }
        MutableComponent result = msg;
        ctx.getSource().sendSuccess(() -> result, false);
        return 1;
    }

    private static int setBoundary(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        BlockPos pos1 = BlockPosArgument.getBlockPos(ctx, "pos1");
        BlockPos pos2 = BlockPosArgument.getBlockPos(ctx, "pos2");
        ConquestManager.get(ctx.getSource().getServer())
                .setBoundary(ctx.getSource().getLevel(), pos1, pos2);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.boundary_set",
                        pos1.toShortString(), pos2.toShortString()), true);
        return 1;
    }

    /** {@code /conquest boundary set} with no coordinates: uses the sender's zone wand selection instead. */
    private static int setBoundaryFromWand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        BlockPos[] selection = ZoneSelection.get(player);
        if (selection == null) {
            return fail(ctx, Component.translatable("conquest.msg.wand_no_selection"));
        }
        ConquestManager.get(ctx.getSource().getServer())
                .setBoundary(player.serverLevel(), selection[0], selection[1]);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.boundary_set",
                        selection[0].toShortString(), selection[1].toShortString()), true);
        return 1;
    }

    private static int setBoundaryCorner(CommandContext<CommandSourceStack> ctx, boolean corner1) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ConquestManager.get(ctx.getSource().getServer())
                .setBoundaryCorner(player.serverLevel(), corner1, player.blockPosition());
        ctx.getSource().sendSuccess(() -> Component.translatable(
                corner1 ? "conquest.msg.boundary_corner1_set" : "conquest.msg.boundary_corner2_set"), true);
        return 1;
    }

    private static int removeBoundary(CommandContext<CommandSourceStack> ctx) {
        if (!ConquestManager.get(ctx.getSource().getServer()).removeBoundary()) {
            return fail(ctx, Component.translatable("conquest.msg.no_boundary"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.boundary_removed"), true);
        return 1;
    }

    /** Manually restores the current terrain snapshot, e.g. after a mid-round {@code /conquest stop}. */
    private static int boundaryRestore(CommandContext<CommandSourceStack> ctx) {
        if (!ConquestManager.get(ctx.getSource().getServer()).terrain().restoreTerrain(ctx.getSource().getServer())) {
            return fail(ctx, Component.translatable("conquest.msg.no_terrain_snapshot"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.terrain_restored"), true);
        return 1;
    }

    private static int boundaryList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        BlockPos min = manager.getBoundaryMin();
        BlockPos max = manager.getBoundaryMax();
        if (min == null || max == null) {
            return fail(ctx, Component.translatable("conquest.msg.no_boundary"));
        }
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.status.boundary", min.toShortString(), max.toShortString()), false);
        return 1;
    }

    private static int setTerrain(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        BlockPos pos1 = BlockPosArgument.getBlockPos(ctx, "pos1");
        BlockPos pos2 = BlockPosArgument.getBlockPos(ctx, "pos2");
        ConquestManager.get(ctx.getSource().getServer())
                .terrain().setTerrain(ctx.getSource().getLevel(), pos1, pos2);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.terrain_set",
                        pos1.toShortString(), pos2.toShortString()), true);
        return 1;
    }

    /** {@code /conquest terrain set} with no coordinates: uses the sender's zone wand selection instead. */
    private static int setTerrainFromWand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        BlockPos[] selection = ZoneSelection.get(player);
        if (selection == null) {
            return fail(ctx, Component.translatable("conquest.msg.wand_no_selection"));
        }
        ConquestManager.get(ctx.getSource().getServer())
                .terrain().setTerrain(player.serverLevel(), selection[0], selection[1]);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.terrain_set",
                        selection[0].toShortString(), selection[1].toShortString()), true);
        return 1;
    }

    private static int setTerrainCorner(CommandContext<CommandSourceStack> ctx, boolean corner1) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ConquestManager.get(ctx.getSource().getServer())
                .terrain().setTerrainCorner(player.serverLevel(), corner1, player.blockPosition());
        ctx.getSource().sendSuccess(() -> Component.translatable(
                corner1 ? "conquest.msg.terrain_corner1_set" : "conquest.msg.terrain_corner2_set"), true);
        return 1;
    }

    private static int removeTerrain(CommandContext<CommandSourceStack> ctx) {
        if (!ConquestManager.get(ctx.getSource().getServer()).terrain().removeTerrain(ctx.getSource().getServer())) {
            return fail(ctx, Component.translatable("conquest.msg.no_terrain_area"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.terrain_removed"), true);
        return 1;
    }

    private static int terrainList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        BlockPos min = manager.terrain().getTerrainMin();
        BlockPos max = manager.terrain().getTerrainMax();
        if (min == null || max == null) {
            return fail(ctx, Component.translatable("conquest.msg.no_terrain_area"));
        }
        String dim = manager.terrain().getTerrainDim().location().toString();
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.status.terrain", dim,
                        min.toShortString(), max.toShortString()), false);
        return 1;
    }

    private static int setVehicleArea(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        BlockPos pos1 = BlockPosArgument.getBlockPos(ctx, "pos1");
        BlockPos pos2 = BlockPosArgument.getBlockPos(ctx, "pos2");
        ConquestManager.get(ctx.getSource().getServer())
                .vehicleArea().set(ctx.getSource().getLevel(), pos1, pos2);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.vehiclearea_set",
                        pos1.toShortString(), pos2.toShortString()), true);
        return 1;
    }

    /** {@code /conquest vehiclearea set} with no coordinates: uses the sender's zone wand selection instead. */
    private static int setVehicleAreaFromWand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        BlockPos[] selection = ZoneSelection.get(player);
        if (selection == null) {
            return fail(ctx, Component.translatable("conquest.msg.wand_no_selection"));
        }
        ConquestManager.get(ctx.getSource().getServer())
                .vehicleArea().set(player.serverLevel(), selection[0], selection[1]);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.vehiclearea_set",
                        selection[0].toShortString(), selection[1].toShortString()), true);
        return 1;
    }

    private static int setVehicleAreaCorner(CommandContext<CommandSourceStack> ctx, boolean corner1) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ConquestManager.get(ctx.getSource().getServer())
                .vehicleArea().setCorner(player.serverLevel(), corner1, player.blockPosition());
        ctx.getSource().sendSuccess(() -> Component.translatable(
                corner1 ? "conquest.msg.vehiclearea_corner1_set" : "conquest.msg.vehiclearea_corner2_set"), true);
        return 1;
    }

    private static int removeVehicleArea(CommandContext<CommandSourceStack> ctx) {
        if (!ConquestManager.get(ctx.getSource().getServer()).vehicleArea().remove()) {
            return fail(ctx, Component.translatable("conquest.msg.no_vehiclearea"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.vehiclearea_removed"), true);
        return 1;
    }

    private static int vehicleAreaList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        BlockPos min = manager.vehicleArea().getMin();
        BlockPos max = manager.vehicleArea().getMax();
        if (min == null || max == null) {
            return fail(ctx, Component.translatable("conquest.msg.no_vehiclearea"));
        }
        String dim = manager.vehicleArea().getDim().location().toString();
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.status.vehiclearea", dim,
                        min.toShortString(), max.toShortString()), false);
        return 1;
    }

    private static int setRange(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        BlockPos pos1 = BlockPosArgument.getBlockPos(ctx, "pos1");
        BlockPos pos2 = BlockPosArgument.getBlockPos(ctx, "pos2");
        ConquestManager.get(ctx.getSource().getServer())
                .range().setRange(ctx.getSource().getLevel(), pos1, pos2);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.range_set",
                        pos1.toShortString(), pos2.toShortString()), true);
        return 1;
    }

    /** {@code /conquest range set} with no coordinates: uses the sender's zone wand selection instead. */
    private static int setRangeFromWand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        BlockPos[] selection = ZoneSelection.get(player);
        if (selection == null) {
            return fail(ctx, Component.translatable("conquest.msg.wand_no_selection"));
        }
        ConquestManager.get(ctx.getSource().getServer())
                .range().setRange(player.serverLevel(), selection[0], selection[1]);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.range_set",
                        selection[0].toShortString(), selection[1].toShortString()), true);
        return 1;
    }

    private static int setRangeCorner(CommandContext<CommandSourceStack> ctx, boolean corner1) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ConquestManager.get(ctx.getSource().getServer())
                .range().setRangeCorner(player.serverLevel(), corner1, player.blockPosition());
        ctx.getSource().sendSuccess(() -> Component.translatable(
                corner1 ? "conquest.msg.range_corner1_set" : "conquest.msg.range_corner2_set"), true);
        return 1;
    }

    private static int removeRange(CommandContext<CommandSourceStack> ctx) {
        if (!ConquestManager.get(ctx.getSource().getServer()).range().removeRange()) {
            return fail(ctx, Component.translatable("conquest.msg.no_range"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.range_removed"), true);
        return 1;
    }

    private static int setRangeSpawn(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ConquestManager.get(ctx.getSource().getServer())
                .range().setRangeSpawn(player.serverLevel(), player.blockPosition());
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.range_spawn_set"), true);
        return 1;
    }

    private static int removeRangeSpawn(CommandContext<CommandSourceStack> ctx) {
        if (!ConquestManager.get(ctx.getSource().getServer()).range().removeRangeSpawn()) {
            return fail(ctx, Component.translatable("conquest.msg.no_range_spawn"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.range_spawn_removed"), true);
        return 1;
    }

    /** Manually triggers the training range's automatic reset (terrain restore + teleport/heal) right now. */
    private static int rangeReset(CommandContext<CommandSourceStack> ctx) {
        if (!ConquestManager.get(ctx.getSource().getServer()).range().resetRangeNow(ctx.getSource().getServer())) {
            return fail(ctx, Component.translatable("conquest.msg.no_range"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.range_reset"), true);
        return 1;
    }

    private static int rangeList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        BlockPos min = manager.range().getRangeMin();
        BlockPos max = manager.range().getRangeMax();
        if (min == null || max == null) {
            return fail(ctx, Component.translatable("conquest.msg.no_range"));
        }
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.status.range", min.toShortString(), max.toShortString(),
                        manager.range().getRangeResetSecondsRemaining()), false);
        return 1;
    }

    private static int callInAdd(CommandContext<CommandSourceStack> ctx, int count) {
        String name = StringArgumentType.getString(ctx, "name");
        int cost = IntegerArgumentType.getInteger(ctx, "cost");
        ResourceLocation itemId = ResourceLocationArgument.getId(ctx, "item");
        if (!ForgeRegistries.ITEMS.containsKey(itemId)) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_item", itemId.toString()));
        }
        ConquestManager.get(ctx.getSource().getServer()).callIns().addCallIn(name, cost, itemId, count);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.callin_added", name, cost, count, itemId.toString()), true);
        return 1;
    }

    private static int callInUav(CommandContext<CommandSourceStack> ctx, int radius) {
        String name = StringArgumentType.getString(ctx, "name");
        int cost = IntegerArgumentType.getInteger(ctx, "cost");
        int seconds = IntegerArgumentType.getInteger(ctx, "seconds");
        ConquestManager.get(ctx.getSource().getServer()).callIns().addUavCallIn(name, cost, seconds, radius);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.callin_uav_added", name, cost, seconds, radius), true);
        return 1;
    }

    private static int callInRemove(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        if (!ConquestManager.get(ctx.getSource().getServer()).callIns().removeCallIn(name)) {
            return fail(ctx, Component.translatable("conquest.msg.callin_not_found", name));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.callin_removed", name), true);
        return 1;
    }

    private static int callInList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (manager.callIns().getCallIns().isEmpty()) {
            return fail(ctx, Component.translatable("conquest.msg.no_callin"));
        }
        MutableComponent msg = Component.translatable("conquest.msg.callin_list_header").withStyle(ChatFormatting.GOLD);
        for (CallIn callIn : manager.callIns().getCallIns()) {
            msg.append("\n").append(callIn.isUav()
                    ? Component.translatable("conquest.status.callin_uav", callIn.getName(), callIn.getScoreCost(),
                            callIn.getUavSeconds(), callIn.getUavRadius() == 0
                                    ? Component.translatable("conquest.status.uav_all") : Component.literal("" + callIn.getUavRadius()))
                    : Component.translatable("conquest.status.callin",
                            callIn.getName(), callIn.getScoreCost(), callIn.getCount(), callIn.getItemId().toString()));
        }
        MutableComponent result = msg;
        ctx.getSource().sendSuccess(() -> result, false);
        return 1;
    }

    private static int callInUse(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        String name = StringArgumentType.getString(ctx, "name");
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        CallIns.UseCallInResult result = manager.callIns().useCallIn(player, name);
        return switch (result) {
            case OK -> {
                CallIn callIn = manager.callIns().getCallIn(name);
                int cost = callIn == null ? 0 : callIn.getScoreCost();
                ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.callin_used", name, cost), true);
                yield 1;
            }
            case NOT_FOUND -> fail(ctx, Component.translatable("conquest.msg.callin_not_found", name));
            case NOT_ACTIVE -> fail(ctx, Component.translatable("conquest.msg.not_active"));
            case INSUFFICIENT_SCORE -> fail(ctx, Component.translatable("conquest.msg.callin_insufficient_score", name));
            case UNKNOWN_ITEM -> fail(ctx, Component.translatable("conquest.msg.callin_unknown_item", name));
            case NOT_COMBATANT -> fail(ctx, Component.translatable("conquest.msg.uav_not_combatant"));
        };
    }

    private static int protectZoneAdd(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        String name = StringArgumentType.getString(ctx, "name");
        BlockPos pos1 = BlockPosArgument.getBlockPos(ctx, "pos1");
        BlockPos pos2 = BlockPosArgument.getBlockPos(ctx, "pos2");
        ConquestManager.get(ctx.getSource().getServer())
                .addProtectZone(name, ctx.getSource().getLevel(), pos1, pos2);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.protectzone_added", name,
                        pos1.toShortString(), pos2.toShortString()), true);
        return 1;
    }

    /** {@code /conquest protectzone add <name>} with no coordinates: uses the sender's zone wand selection instead. */
    private static int protectZoneAddFromWand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        String name = StringArgumentType.getString(ctx, "name");
        BlockPos[] selection = ZoneSelection.get(player);
        if (selection == null) {
            return fail(ctx, Component.translatable("conquest.msg.wand_no_selection"));
        }
        ConquestManager.get(ctx.getSource().getServer())
                .addProtectZone(name, player.serverLevel(), selection[0], selection[1]);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.protectzone_added", name,
                        selection[0].toShortString(), selection[1].toShortString()), true);
        return 1;
    }

    private static int protectZoneRemove(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        if (!ConquestManager.get(ctx.getSource().getServer()).removeProtectZone(name)) {
            return fail(ctx, Component.translatable("conquest.msg.protectzone_not_found", name));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.protectzone_removed", name), true);
        return 1;
    }

    private static int protectZoneList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (manager.getProtectZones().isEmpty()) {
            return fail(ctx, Component.translatable("conquest.msg.no_protectzone"));
        }
        MutableComponent msg = Component.translatable("conquest.msg.protectzone_list_header").withStyle(ChatFormatting.GOLD);
        for (ProtectZone zone : manager.getProtectZones()) {
            msg.append("\n").append(Component.translatable("conquest.status.protectzone",
                    zone.getName(), zone.getMin().toShortString(), zone.getMax().toShortString()));
        }
        MutableComponent result = msg;
        ctx.getSource().sendSuccess(() -> result, false);
        return 1;
    }

    private static int spawnZoneAdd(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        String name = StringArgumentType.getString(ctx, "name");
        BlockPos pos1 = BlockPosArgument.getBlockPos(ctx, "pos1");
        BlockPos pos2 = BlockPosArgument.getBlockPos(ctx, "pos2");
        ConquestManager.get(ctx.getSource().getServer())
                .addSpawnZone(name, ctx.getSource().getLevel(), pos1, pos2);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.spawnzone_added", name,
                        pos1.toShortString(), pos2.toShortString()), true);
        return 1;
    }

    /** {@code /conquest spawnzone add <name>} with no coordinates: uses the sender's zone wand selection instead. */
    private static int spawnZoneAddFromWand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        String name = StringArgumentType.getString(ctx, "name");
        BlockPos[] selection = ZoneSelection.get(player);
        if (selection == null) {
            return fail(ctx, Component.translatable("conquest.msg.wand_no_selection"));
        }
        ConquestManager.get(ctx.getSource().getServer())
                .addSpawnZone(name, player.serverLevel(), selection[0], selection[1]);
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.spawnzone_added", name,
                        selection[0].toShortString(), selection[1].toShortString()), true);
        return 1;
    }

    private static int spawnZoneRemove(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        if (!ConquestManager.get(ctx.getSource().getServer()).removeSpawnZone(name)) {
            return fail(ctx, Component.translatable("conquest.msg.spawnzone_not_found", name));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.spawnzone_removed", name), true);
        return 1;
    }

    private static int spawnZoneList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (manager.getSpawnZones().isEmpty()) {
            return fail(ctx, Component.translatable("conquest.msg.no_spawnzone"));
        }
        MutableComponent msg = Component.translatable("conquest.msg.spawnzone_list_header").withStyle(ChatFormatting.GOLD);
        for (SpawnZone zone : manager.getSpawnZones()) {
            msg.append("\n").append(Component.translatable("conquest.status.spawnzone",
                    zone.getName(), zone.getMin().toShortString(), zone.getMax().toShortString()));
        }
        MutableComponent spawnZoneResult = msg;
        ctx.getSource().sendSuccess(() -> spawnZoneResult, false);
        return 1;
    }

    private static int protectBlockAdd(CommandContext<CommandSourceStack> ctx) {
        ResourceLocation blockId = ResourceLocationArgument.getId(ctx, "block");
        if (!ForgeRegistries.BLOCKS.containsKey(blockId)) {
            return fail(ctx, Component.translatable("conquest.msg.unknown_block", blockId.toString()));
        }
        if (!ConquestManager.get(ctx.getSource().getServer()).addProtectedBlock(blockId.toString())) {
            return fail(ctx, Component.translatable("conquest.msg.protectblock_already", blockId.toString()));
        }
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.protectblock_added", blockId.toString()), true);
        return 1;
    }

    private static int protectBlockRemove(CommandContext<CommandSourceStack> ctx) {
        ResourceLocation blockId = ResourceLocationArgument.getId(ctx, "block");
        if (!ConquestManager.get(ctx.getSource().getServer()).removeProtectedBlock(blockId.toString())) {
            return fail(ctx, Component.translatable("conquest.msg.protectblock_not_found", blockId.toString()));
        }
        ctx.getSource().sendSuccess(() ->
                Component.translatable("conquest.msg.protectblock_removed", blockId.toString()), true);
        return 1;
    }

    private static int protectBlockList(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        MutableComponent msg = Component.translatable("conquest.msg.protectblock_list_header").withStyle(ChatFormatting.GOLD);
        for (String id : Config.INDESTRUCTIBLE_BLOCKS.get()) {
            msg.append("\n").append(Component.translatable("conquest.status.protectblock_config", id));
        }
        for (String id : manager.getProtectedBlocks()) {
            msg.append("\n").append(Component.translatable("conquest.status.protectblock_custom", id));
        }
        MutableComponent result = msg;
        ctx.getSource().sendSuccess(() -> result, false);
        return 1;
    }

    private static int start(CommandContext<CommandSourceStack> ctx) {
        MinecraftServer server = ctx.getSource().getServer();
        ConquestManager manager = ConquestManager.get(server);
        ConquestManager.StartResult result = manager.start(server);
        return result == ConquestManager.StartResult.OK ? 1 : fail(ctx, result.message());
    }

    private static int stop(CommandContext<CommandSourceStack> ctx) {
        MinecraftServer server = ctx.getSource().getServer();
        if (!ConquestManager.get(server).stop(server)) {
            return fail(ctx, Component.translatable("conquest.msg.not_active"));
        }
        return 1;
    }

    private static int reset(CommandContext<CommandSourceStack> ctx) {
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        if (!manager.reset()) {
            return fail(ctx, Component.translatable("conquest.msg.nothing_to_reset"));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.msg.reset_done"), true);
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        MinecraftServer server = ctx.getSource().getServer();
        ConquestManager manager = ConquestManager.get(server);

        RoundState state = manager.getState();
        String stateKey = switch (state) {
            case WAITING -> "conquest.status.waiting";
            case STARTING -> "conquest.status.starting";
            case IN_PROGRESS -> "conquest.status.running";
            case ENDED -> "conquest.status.ended";
        };
        MutableComponent msg = Component.translatable("conquest.status.header").withStyle(ChatFormatting.GOLD);
        msg.append("\n").append(Component.translatable("conquest.status.mode", manager.getMode().display())
                .withStyle(ChatFormatting.GRAY));
        String countsKey = manager.getMode() == GameMode.KOTH ? "conquest.status.koth_score" : "conquest.status.tickets";
        if (manager.getMode() == GameMode.SQUAD_DM) {
            msg.append("\n").append(Component.translatable("conquest.status.sdm", manager.sdmSquadCount(),
                    Component.translatable(stateKey)));
        } else {
            msg.append("\n").append(Component.translatable(countsKey,
                    Component.literal(String.valueOf(manager.tickets(Team.A))).withStyle(ChatFormatting.BLUE),
                    Component.literal(String.valueOf(manager.tickets(Team.B))).withStyle(ChatFormatting.RED),
                    Component.translatable(stateKey)));
        }

        if (state == RoundState.STARTING) {
            msg.append("\n").append(Component.translatable("conquest.status.countdown",
                    manager.remainingStartCountdown()).withStyle(ChatFormatting.GRAY));
        } else if (state == RoundState.IN_PROGRESS) {
            int remaining = manager.remainingRoundSeconds();
            if (remaining >= 0) {
                msg.append("\n").append(Component.translatable("conquest.status.time_left", remaining)
                        .withStyle(ChatFormatting.GRAY));
            }
            if (manager.getMode() == GameMode.KOTH) {
                msg.append("\n").append(Component.translatable("conquest.status.koth_hill", manager.getKothHill(),
                        manager.getKothSecondsToRotate()).withStyle(ChatFormatting.GRAY));
                if (manager.getKothNextHill() != null) {
                    msg.append("\n").append(Component.translatable("conquest.status.koth_next", manager.getKothNextHill())
                            .withStyle(ChatFormatting.GRAY));
                }
            }
        } else if (state == RoundState.ENDED) {
            Team winner = manager.getLastWinner();
            int sdmWinner = manager.getMode() == GameMode.SQUAD_DM ? manager.getLastSdmWinner() : 0;
            msg.append("\n").append(Component.translatable("conquest.status.last_result",
                    sdmWinner > 0 ? Component.translatable("conquest.sdm.squad", sdmWinner).withStyle(Team.sdmSquadColor(sdmWinner))
                    : winner == null ? Component.translatable("conquest.title.draw") : winner.display()));
            int remaining = manager.remainingResultSeconds();
            if (remaining >= 0) {
                msg.append("\n").append(Component.translatable("conquest.status.reset_in", remaining)
                        .withStyle(ChatFormatting.GRAY));
            }
        }

        if (!manager.hasPoints()) {
            if (manager.getMode() == GameMode.CONQUEST) {
                msg.append("\n").append(Component.translatable("conquest.msg.no_point").withStyle(ChatFormatting.GRAY));
            }
        } else {
            for (CapturePoint point : manager.getPoints()) {
                msg.append("\n").append(Component.translatable("conquest.status.point",
                        point.getName(),
                        point.getPos().toShortString(),
                        point.getRadius(),
                        point.getOwner().display(),
                        (int) point.getFlagLevel()));
            }
        }

        Team myTeam = manager.teamOf(player.getUUID());
        msg.append("\n").append(Component.translatable("conquest.status.your_team",
                myTeam == Team.NEUTRAL
                        ? Component.translatable("conquest.status.unassigned").withStyle(ChatFormatting.GRAY)
                        : myTeam.display()));

        // Squad info read through squadtp's public API (read-only; the deeper
        // squad/team integration is a later stage).
        Squad squad = SquadManager.get(server).getSquadOf(player.getUUID());
        if (squad != null) {
            MutableComponent members = Component.empty();
            boolean first = true;
            for (Map.Entry<UUID, String> e : squad.getMembers().entrySet()) {
                if (!first) {
                    members.append(Component.literal(", ").withStyle(ChatFormatting.GRAY));
                }
                first = false;
                Team memberTeam = manager.teamOf(e.getKey());
                members.append(Component.literal(e.getValue())
                        .withStyle(memberTeam == Team.NEUTRAL ? ChatFormatting.WHITE : memberTeam.color()));
                if (squad.isLeader(e.getKey())) {
                    members.append(Component.literal("★").withStyle(ChatFormatting.GOLD));
                }
            }
            msg.append("\n").append(Component.translatable("conquest.status.squad", members));
        }

        if (!manager.callIns().getCallIns().isEmpty()) {
            msg.append("\n").append(Component.translatable("conquest.status.available_score",
                    manager.availableScore(player.getUUID())).withStyle(ChatFormatting.GRAY));
        }

        MutableComponent result = msg;
        ctx.getSource().sendSuccess(() -> result, false);
        return 1;
    }

    private static int configList(CommandContext<CommandSourceStack> ctx) {
        MutableComponent msg = Component.translatable("conquest.config.header").withStyle(ChatFormatting.GOLD);
        for (Map.Entry<String, ConfigEntry> e : CONFIG_KEYS.entrySet()) {
            msg.append("\n").append(Component.literal(e.getKey() + " = " + e.getValue().getter().get())
                    .withStyle(ChatFormatting.GRAY));
        }
        MutableComponent result = msg;
        ctx.getSource().sendSuccess(() -> result, false);
        return 1;
    }

    private static int configSet(CommandContext<CommandSourceStack> ctx) {
        String key = StringArgumentType.getString(ctx, "key");
        String value = StringArgumentType.getString(ctx, "value");
        ConfigEntry entry = CONFIG_KEYS.get(key);
        if (entry == null) {
            return fail(ctx, Component.translatable("conquest.config.unknown_key", key));
        }
        if (!entry.setter().apply(value)) {
            return fail(ctx, Component.translatable("conquest.config.invalid_value", value, key));
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("conquest.config.set", key, value), true);
        return 1;
    }

    /** Takes profiles rather than entities so offline players can be reset too. */
    private static int careerReset(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Collection<GameProfile> profiles = GameProfileArgument.getGameProfiles(ctx, "player");
        ConquestManager manager = ConquestManager.get(ctx.getSource().getServer());
        for (GameProfile profile : profiles) {
            manager.resetCareer(profile.getId());
            ctx.getSource().sendSuccess(() -> Component.translatable("conquest.career.reset", profile.getName()), true);
        }
        return profiles.size();
    }

    private static int fail(CommandContext<CommandSourceStack> ctx, Component message) {
        ctx.getSource().sendFailure(message);
        return 0;
    }

    private ConquestCommand() {}
}
