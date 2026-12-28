package uk.iwaservice.squadtpconquest.conquest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Things a player's career counts. */
public enum Stat {
    KILL(15), ASSIST(10), REVIVE(5), CAPTURE(5), OBJECTIVE_KILL(8), WIN(2), ROUND_PLAYED(3), MVP(0);

    /** Daily mission target; 0 = never a mission. */
    public final int missionTarget;

    Stat(int missionTarget) {
        this.missionTarget = missionTarget;
    }

    public String missionKey() {
        return "conquest.career.mission." + name().toLowerCase(Locale.ROOT);
    }

    /** The day's three missions, the same for everyone. */
    public static List<Stat> dailyMissions(long epochDay) {
        List<Stat> pool = new ArrayList<>();
        for (Stat stat : values()) {
            if (stat.missionTarget > 0) {
                pool.add(stat);
            }
        }
        // Multiplied so consecutive days don't get near-identical seeds.
        Collections.shuffle(pool, new Random(epochDay * 0x9E3779B97F4A7C15L));
        return List.copyOf(pool.subList(0, 3));
    }
}
