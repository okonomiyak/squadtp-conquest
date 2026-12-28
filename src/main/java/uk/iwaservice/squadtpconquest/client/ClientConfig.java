package uk.iwaservice.squadtpconquest.client;

import net.minecraftforge.common.ForgeConfigSpec;

/** Client-only preferences (never loaded on a dedicated server). */
public final class ClientConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.BooleanValue HOLD_TO_OPEN_SCOREBOARD;
    public static final ForgeConfigSpec.BooleanValue SHOW_ZONE_PARTICLES;
    public static final ForgeConfigSpec.BooleanValue KILL_SOUND;
    public static final ForgeConfigSpec.BooleanValue CAPTURE_SOUND;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.push("gui");
        HOLD_TO_OPEN_SCOREBOARD = b
                .comment("If true, the scoreboard (Right Alt by default) only stays open while the key is held",
                        "down, like vanilla's Tab player list, instead of toggling open until closed.")
                .define("holdToOpenScoreboard", false);
        SHOW_ZONE_PARTICLES = b
                .comment("Show capture point rings and zone outlines as particles.")
                .define("showZoneParticles", true);
        KILL_SOUND = b
                .comment("Play a sound when you down or kill an enemy.")
                .define("killSound", true);
        CAPTURE_SOUND = b
                .comment("Play a sound when you capture a point.")
                .define("captureSound", true);
        b.pop();

        SPEC = b.build();
    }

    private ClientConfig() {}
}
