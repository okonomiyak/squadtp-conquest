package uk.iwaservice.squadtpconquest;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import uk.iwaservice.squadtp.api.PlayerDownedEvent;
import uk.iwaservice.squadtp.api.PlayerRevivedEvent;
import uk.iwaservice.squadtpconquest.conquest.ConquestManager;
import uk.iwaservice.squadtpconquest.conquest.DamageLog;
import uk.iwaservice.squadtpconquest.conquest.GameMode;
import uk.iwaservice.squadtpconquest.conquest.RoundState;
import uk.iwaservice.squadtpconquest.conquest.Team;
import uk.iwaservice.squadtpconquest.network.KillFeedPacket;
import uk.iwaservice.squadtpconquest.network.NetworkHandler;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Kill/death/assist scoring, hooked off vanilla Forge combat events plus squadtp's public
 * {@link PlayerDownedEvent} (kill crediting only, see {@link #onPlayerDowned}) and
 * {@link PlayerRevivedEvent} (revive crediting).
 */
public final class ScoreEvents {
    /** Players downed this life whose death/suicide was already settled at down time (avoids double credit on bleed-out). */
    private static final Set<UUID> DOWNED = new HashSet<>();

    @SubscribeEvent
    public static void onDamage(LivingDamageEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer victim)) {
            return;
        }
        if (!(event.getSource().getEntity() instanceof ServerPlayer attacker) || attacker == victim) {
            return;
        }
        MinecraftServer server = victim.server;
        ConquestManager manager = ConquestManager.get(server);
        if (manager.getState() != RoundState.IN_PROGRESS) {
            return;
        }
        Team victimTeam = manager.teamOf(victim.getUUID());
        Team attackerTeam = manager.teamOf(attacker.getUUID());
        if (!victimTeam.isCombatant() || !attackerTeam.isCombatant() || manager.sameSide(victim.getUUID(), attacker.getUUID())) {
            return;
        }
        DamageLog.record(victim.getUUID(), attacker.getUUID(), server.getTickCount());
    }

    /** No entity responsible, or the victim themself: suicide, own explosion, fall, void, /kill. */
    private static boolean isSuicide(DamageSource source, ServerPlayer victim) {
        Entity e = source.getEntity();
        return e == null || e == victim;
    }

    /**
     * Credits the kill the moment a player gets downed instead of waiting for their eventual real
     * death, which either never happens (revived) or, when it does (bleed-out timeout), fires
     * through a sourceless generic-kill damage source that no longer identifies the attacker. This
     * is also what makes TDM's kill limit reachable at all with squad revive enabled — without it,
     * a downed-but-revived player would never register as a kill for either mechanic.
     */
    @SubscribeEvent
    public static void onPlayerDowned(PlayerDownedEvent event) {
        ServerPlayer victim = event.getPlayer();
        MinecraftServer server = victim.server;
        ConquestManager manager = ConquestManager.get(server);
        if (manager.getState() != RoundState.IN_PROGRESS) {
            return;
        }
        Team victimTeam = manager.teamOf(victim.getUUID());
        if (!victimTeam.isCombatant()) {
            return;
        }
        DOWNED.add(victim.getUUID());
        if (isSuicide(event.getSource(), victim)) {
            manager.recordSuicide(server, victim.getUUID());
            return;
        }
        if (!(event.getSource().getEntity() instanceof ServerPlayer attacker)) {
            return;
        }
        Team attackerTeam = manager.teamOf(attacker.getUUID());
        if (!attackerTeam.isCombatant() || manager.sameSide(attacker.getUUID(), victim.getUUID())) {
            return;
        }
        manager.recordKill(server, attacker.getUUID());
        broadcastKillFeed(attacker, victim);
    }

    /**
     * {@code LOW} priority — squadtp's own {@code LivingDeathEvent} listener (default/{@code
     * NORMAL} priority) is the one that cancels this event and converts it to a downed state when
     * revive is enabled. Both mods' listeners being unspecified/{@code NORMAL} priority left their
     * relative order effectively unspecified (registration order between two different mods), so
     * this handler could sometimes run — and credit a kill — *before* squadtp's cancellation, then
     * {@link #onPlayerDowned} credited the same kill again once the downed conversion posted its
     * event: a double count on every down. Running strictly after squadtp's {@code NORMAL} tier
     * guarantees {@code event.isCanceled()} is already true whenever a downed conversion happens,
     * so Forge skips this listener entirely for that hit (the default {@code receiveCanceled =
     * false}) and only the down-time credit applies.
     */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onDeath(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer victim)) {
            return;
        }
        MinecraftServer server = victim.server;
        ConquestManager manager = ConquestManager.get(server);
        if (manager.getState() != RoundState.IN_PROGRESS) {
            return;
        }
        Team victimTeam = manager.teamOf(victim.getUUID());
        if (!victimTeam.isCombatant()) {
            return;
        }
        manager.recordDeath(victim.getUUID());
        boolean wasDowned = DOWNED.remove(victim.getUUID());
        if (!wasDowned && isSuicide(event.getSource(), victim)) {
            manager.recordSuicide(server, victim.getUUID());
        }
        if (manager.getMode() == GameMode.BREAKTHROUGH) {
            manager.handleBreakthroughDeath(victim.getUUID());
        }

        UUID killerUuid = null;
        if (event.getSource().getEntity() instanceof ServerPlayer killer) {
            Team killerTeam = manager.teamOf(killer.getUUID());
            if (killerTeam.isCombatant() && !manager.sameSide(killer.getUUID(), victim.getUUID())) {
                manager.recordKill(server, killer.getUUID());
                broadcastKillFeed(killer, victim);
                killerUuid = killer.getUUID();
            }
        }

        int windowTicks = Config.ASSIST_WINDOW_SECONDS.get() * 20;
        List<UUID> attackers = DamageLog.recentAttackers(victim.getUUID(), server.getTickCount(), windowTicks, killerUuid);
        for (UUID attacker : attackers) {
            Team attackerTeam = manager.teamOf(attacker);
            if (attackerTeam.isCombatant() && !manager.sameSide(attacker, victim.getUUID())) {
                manager.recordAssist(attacker);
            }
        }
        DamageLog.clear(victim.getUUID());
    }

    /** Feeds the top-right kill feed overlay ("Attacker → Victim"), visible to every online player. */
    private static void broadcastKillFeed(ServerPlayer attacker, ServerPlayer victim) {
        int distance = (int) Math.round(attacker.position().distanceTo(victim.position()));
        NetworkHandler.broadcast(new KillFeedPacket(attacker.getGameProfile().getName(),
                victim.getGameProfile().getName(), distance, Config.KILL_FEED_DURATION_SECONDS.get() * 20));
    }

    /** Drops stale downed-tracking (logout, forced revive at round end, respawn). */
    public static void forgetDowned(UUID player) {
        DOWNED.remove(player);
    }

    @SubscribeEvent
    public static void onRespawn(net.minecraftforge.event.entity.player.PlayerEvent.PlayerRespawnEvent event) {
        DOWNED.remove(event.getEntity().getUUID());
    }

    /** Credits the reviver when squadtp finishes a channelled revive on a teammate. */
    @SubscribeEvent
    public static void onPlayerRevived(PlayerRevivedEvent event) {
        ServerPlayer reviver = event.getReviver();
        ServerPlayer target = event.getTarget();
        DOWNED.remove(target.getUUID());
        ConquestManager manager = ConquestManager.get(target.server);
        if (manager.getState() != RoundState.IN_PROGRESS) {
            return;
        }
        Team targetTeam = manager.teamOf(target.getUUID());
        if (targetTeam.isCombatant() && manager.sameSide(reviver.getUUID(), target.getUUID())) {
            manager.recordRevive(reviver.getUUID());
        }
    }

    private ScoreEvents() {}
}
