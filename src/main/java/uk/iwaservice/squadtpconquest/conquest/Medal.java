package uk.iwaservice.squadtpconquest.conquest;

import java.util.Locale;

/**
 * Lifetime medals have three tiers computed from lifetime counters; round medals have one target and
 * the number of times earned is stored.
 */
public enum Medal {
    KILLS(Stat.KILL, 50, 250, 1000),
    ASSISTS(Stat.ASSIST, 50, 250, 1000),
    REVIVES(Stat.REVIVE, 25, 100, 500),
    CAPTURES(Stat.CAPTURE, 25, 100, 500),
    OBJECTIVE(Stat.OBJECTIVE_KILL, 50, 250, 1000),
    WINS(Stat.WIN, 10, 50, 200),
    ROUND_KILLS(Stat.KILL, 20),
    ROUND_REVIVES(Stat.REVIVE, 10),
    ROUND_CAPTURES(Stat.CAPTURE, 5),
    /** Counted against the kill streak rather than the round's kills. */
    STREAK_10(Stat.KILL, 10),
    MVP(Stat.MVP, 1);

    public final Stat stat;
    private final int[] targets;

    Medal(Stat stat, int... targets) {
        this.stat = stat;
        this.targets = targets;
    }

    public boolean isLifetime() {
        return targets.length > 1;
    }

    /** Tiers (0..3) reached with a lifetime count. */
    public int tier(int count) {
        int tier = 0;
        while (tier < targets.length && count >= targets[tier]) {
            tier++;
        }
        return tier;
    }

    /** Count needed for tier {@code tier + 1}; the last target once maxed. */
    public int target(int tier) {
        return targets[Math.min(tier, targets.length - 1)];
    }

    public String key() {
        return "conquest.career.medal." + name().toLowerCase(Locale.ROOT);
    }
}
