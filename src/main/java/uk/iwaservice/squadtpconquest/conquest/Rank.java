package uk.iwaservice.squadtpconquest.conquest;

/** Player level and title, derived purely from the lifetime score (never stored). */
public final class Rank {
    private static final int MAX_LEVEL = 100;
    /** Minimum level of each title band, with its lang key suffix and RGB colour. */
    private static final int[] MIN_LEVEL = {1, 5, 10, 15, 20, 30, 40, 50, 70, 100};
    private static final String[] TITLE = {"private", "private_first_class", "specialist", "corporal", "sergeant",
            "master_sergeant", "lieutenant", "captain", "colonel", "marshal"};
    private static final int[] COLOR = {0xA0A0A0, 0x9CC48F, 0x55DD55, 0x40D0A0, 0x55CCFF,
            0x5599FF, 0x7777FF, 0xAA66FF, 0xDD66EE, 0xFFCC33};

    /** Total lifetime score needed for {@code level}. */
    public static int scoreFor(int level) {
        return (int) (500L * level * (level - 1));
    }

    public static int levelOf(int score) {
        int level = 1;
        while (level < MAX_LEVEL && score >= scoreFor(level + 1)) {
            level++;
        }
        return level;
    }

    public static String titleKey(int level) {
        return "conquest.career.rank." + TITLE[band(level)];
    }

    public static int color(int level) {
        return COLOR[band(level)];
    }

    private static int band(int level) {
        int i = MIN_LEVEL.length - 1;
        while (i > 0 && level < MIN_LEVEL[i]) {
            i--;
        }
        return i;
    }

    private Rank() {}
}
