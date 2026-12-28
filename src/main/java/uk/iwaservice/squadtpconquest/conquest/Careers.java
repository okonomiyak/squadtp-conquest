package uk.iwaservice.squadtpconquest.conquest;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import uk.iwaservice.squadtpconquest.Config;
import uk.iwaservice.squadtpconquest.network.CareerPacket;
import uk.iwaservice.squadtpconquest.network.NetworkHandler;
import uk.iwaservice.squadtpconquest.network.NoticePacket;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Kill streaks, round medals and daily missions. */
final class Careers {
    private static final int STREAK_BONUS_EVERY = 5;
    /** Daily missions change at this hour, server local time. */
    private static final int DAY_START_HOUR = 8;

    private static final class Career {
        final Map<Medal, Integer> medals = new EnumMap<>(Medal.class);
        long day;
        final Map<Stat, Integer> daily = new EnumMap<>(Stat.class);
    }

    private final ConquestManager manager;
    private final Map<UUID, Career> careers = new HashMap<>();
    /** Transient: kills since the last death. */
    private final Map<UUID, Integer> streaks = new HashMap<>();

    Careers(ConquestManager manager) {
        this.manager = manager;
    }

    void resetStreak(UUID player) {
        streaks.remove(player);
    }

    /** Forgets the player's round medals and daily mission progress. */
    void reset(UUID player) {
        careers.remove(player);
    }

    void clearStreaks() {
        streaks.clear();
    }

    /** Call after the score counters for {@code stat} were incremented. */
    void record(MinecraftServer server, UUID player, Stat stat) {
        Career career = today(careers.computeIfAbsent(player, k -> new Career()));
        PlayerScore lifetime = manager.lifetimeScoreOf(player);
        int streak = 0;
        if (stat == Stat.KILL) {
            streak = streaks.merge(player, 1, Integer::sum);
            int bonus = Config.SCORE_PER_KILL_STREAK.get();
            if (streak % STREAK_BONUS_EVERY == 0 && bonus > 0) {
                manager.scoreOf(player).bonus += bonus;
                lifetime.bonus += bonus;
                notify(server, player, NoticePacket.Kind.STREAK, "", bonus, streak);
            }
        }

        int count = career.daily.merge(stat, 1, Integer::sum);
        if (count == stat.missionTarget && Stat.dailyMissions(career.day).contains(stat)) {
            int reward = Config.DAILY_MISSION_SCORE.get();
            lifetime.bonus += reward; // lifetime only: never spendable on call-ins
            notify(server, player, NoticePacket.Kind.MISSION, stat.name(), reward, count);
        }

        for (Medal medal : Medal.values()) {
            if (medal.stat != stat) {
                continue;
            }
            if (medal.isLifetime()) {
                int total = counter(lifetime, stat);
                int tier = medal.tier(total);
                if (tier > 0 && total == medal.target(tier - 1)) {
                    notify(server, player, NoticePacket.Kind.MEDAL, medal.name(), tier, 0);
                }
            } else {
                int value = medal == Medal.STREAK_10 ? streak
                        : medal == Medal.MVP ? 1 : counter(manager.scoreOf(player), stat);
                if (value == medal.target(0)) {
                    career.medals.merge(medal, 1, Integer::sum);
                    notify(server, player, NoticePacket.Kind.MEDAL, medal.name(), 0, 0);
                }
            }
        }
        manager.setDirty();
    }

    CareerPacket packet(UUID player) {
        // Read-only: merely being online shouldn't add the player to the saved data.
        Career career = today(careers.getOrDefault(player, new Career()));
        PlayerScore lifetime = manager.peekLifetimeScore(player);
        List<Integer> medals = new ArrayList<>();
        for (Medal medal : Medal.values()) {
            medals.add(medal.isLifetime() ? counter(lifetime, medal.stat) : career.medals.getOrDefault(medal, 0));
        }
        List<CareerPacket.Mission> missions = new ArrayList<>();
        for (Stat stat : Stat.dailyMissions(career.day)) {
            missions.add(new CareerPacket.Mission(stat, stat.missionTarget, career.daily.getOrDefault(stat, 0)));
        }
        return new CareerPacket(manager.totalLifetimeScore(player), medals, missions, Config.DAILY_MISSION_SCORE.get());
    }

    private static Career today(Career career) {
        long today = LocalDateTime.now().minusHours(DAY_START_HOUR).toLocalDate().toEpochDay();
        if (career.day != today) {
            career.day = today;
            career.daily.clear();
        }
        return career;
    }

    private static int counter(PlayerScore s, Stat stat) {
        return switch (stat) {
            case KILL -> s.kills;
            case ASSIST -> s.assists;
            case REVIVE -> s.revives;
            case CAPTURE -> s.captures;
            case OBJECTIVE_KILL -> s.objectiveKills;
            case WIN -> s.wins;
            case ROUND_PLAYED, MVP -> 0;
        };
    }

    private static void notify(MinecraftServer server, UUID player, NoticePacket.Kind kind, String name, int amount, int distance) {
        ServerPlayer online = server.getPlayerList().getPlayer(player);
        if (online != null) {
            NetworkHandler.send(online, new NoticePacket(kind, name, amount, distance));
        }
    }

    void load(CompoundTag tag) {
        ListTag list = tag.getList("Careers", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag c = list.getCompound(i);
            Career career = new Career();
            readCounts(c.getCompound("Medals"), Medal.values(), career.medals);
            career.day = c.getLong("Day");
            readCounts(c.getCompound("Stats"), Stat.values(), career.daily);
            careers.put(c.getUUID("Uuid"), career);
        }
    }

    void save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (Map.Entry<UUID, Career> e : careers.entrySet()) {
            CompoundTag c = new CompoundTag();
            c.putUUID("Uuid", e.getKey());
            c.put("Medals", writeCounts(e.getValue().medals));
            c.putLong("Day", e.getValue().day);
            c.put("Stats", writeCounts(e.getValue().daily));
            list.add(c);
        }
        tag.put("Careers", list);
    }

    /** Looks up by known names, so unknown ones in saved data are ignored. */
    private static <E extends Enum<E>> void readCounts(CompoundTag tag, E[] keys, Map<E, Integer> into) {
        for (E key : keys) {
            if (tag.contains(key.name())) {
                into.put(key, tag.getInt(key.name()));
            }
        }
    }

    private static <E extends Enum<E>> CompoundTag writeCounts(Map<E, Integer> counts) {
        CompoundTag tag = new CompoundTag();
        counts.forEach((key, value) -> tag.putInt(key.name(), value));
        return tag;
    }
}
