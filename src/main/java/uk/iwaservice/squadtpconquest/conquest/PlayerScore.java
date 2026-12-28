package uk.iwaservice.squadtpconquest.conquest;

/** Round-scoped kill/death/assist/revive/capture counters for one player. */
public final class PlayerScore {
    public int kills;
    public int deaths;
    public int assists;
    public int revives;
    public int captures;
    /** Kills made while the killer or the victim was inside a live capture point's radius. */
    public int objectiveKills;
    /** Lifetime-only: rounds won/lost (draws and forced stops count for neither); round scores ignore these. */
    public int wins;
    public int losses;
    /** Score already spent on call-ins this round (round-scoped only; lifetime scores don't track this). */
    public int spent;
    /** Score from kill streaks and daily missions. */
    public int bonus;
}
