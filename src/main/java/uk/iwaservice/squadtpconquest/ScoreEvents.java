package uk.iwaservice.squadtpconquest;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TraceableEntity;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import uk.iwaservice.squadtp.api.PlayerDownedEvent;
import uk.iwaservice.squadtp.api.PlayerRevivedEvent;
import uk.iwaservice.squadtpconquest.compat.HeadshotCompat;
import uk.iwaservice.squadtpconquest.conquest.ConquestManager;
import uk.iwaservice.squadtpconquest.conquest.DamageLog;
import uk.iwaservice.squadtpconquest.conquest.GameMode;
import uk.iwaservice.squadtpconquest.conquest.Rank;
import uk.iwaservice.squadtpconquest.conquest.RoundState;
import uk.iwaservice.squadtpconquest.conquest.Team;
import uk.iwaservice.squadtpconquest.network.KillFeedPacket;
import uk.iwaservice.squadtpconquest.network.NetworkHandler;
import uk.iwaservice.squadtpconquest.network.NoticePacket;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * Kill/death/assist scoring, hooked off vanilla Forge combat events plus squadtp's public
 * {@link PlayerDownedEvent} (kill/assist crediting, see {@link #onPlayerDowned}) and
 * {@link PlayerRevivedEvent} (revive crediting).
 */
public final class ScoreEvents {

    @SubscribeEvent
    public static void onDamage(LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer victim)) {
            return;
        }
        ServerPlayer attacker = attackerOf(victim.server, event.getSource());
        if (attacker == null || attacker == victim) {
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

    /**
     * Credits the kill and assists the moment a player gets downed instead of waiting for their eventual real
     * death, which either never happens (revived) or, when it does (bleed-out timeout), fires
     * through a sourceless generic-kill damage source that no longer identifies the attacker. This
     * is also what keeps the kill counts accurate with squad revive enabled — without it,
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
        creditKillAndAssists(manager, victim, event.getSource());
    }

    /**
     * Credits the kill (with any objective bonus) to the source's attacker if it is an enemy player, and an assist to every
     * other recent attacker. Clears the damage log, so a down followed by the real death counts only once.
     */
    private static void creditKillAndAssists(ConquestManager manager, ServerPlayer victim, DamageSource source) {
        MinecraftServer server = victim.server;
        UUID killerUuid = null;
        ServerPlayer killer = attackerOf(server, source);
        if (killer != null && manager.teamOf(killer.getUUID()).isCombatant()
                && !manager.sameSide(killer.getUUID(), victim.getUUID())) {
            manager.recordKill(server, killer.getUUID());
            manager.recordObjectiveKill(killer, victim);
            int distance = (int) Math.round(killer.position().distanceTo(victim.position()));
            NetworkHandler.broadcast(new KillFeedPacket(killer.getGameProfile().getName(),
                    victim.getGameProfile().getName(), distance, Config.KILL_FEED_DURATION_SECONDS.get() * 20,
                    Rank.levelOf(manager.totalLifetimeScore(killer.getUUID())),
                    Rank.levelOf(manager.totalLifetimeScore(victim.getUUID()))));
            NetworkHandler.send(killer, new NoticePacket(HeadshotCompat.isHeadshot(killer, victim, source)
                    ? NoticePacket.Kind.HEADSHOT : NoticePacket.Kind.KILL,
                    victim.getGameProfile().getName(), Config.SCORE_PER_KILL.get(), distance));
            NetworkHandler.send(victim, new NoticePacket(NoticePacket.Kind.KILLED_BY, killer.getGameProfile().getName(), 0, distance));
            killerUuid = killer.getUUID();
        }

        int windowTicks = Config.ASSIST_WINDOW_SECONDS.get() * 20;
        for (UUID attacker : DamageLog.recentAttackers(victim.getUUID(), server.getTickCount(), windowTicks, killerUuid)) {
            if (manager.teamOf(attacker).isCombatant() && !manager.sameSide(attacker, victim.getUUID())) {
                manager.recordAssist(server, attacker);
                ServerPlayer assister = server.getPlayerList().getPlayer(attacker);
                if (assister != null) {
                    NetworkHandler.send(assister, new NoticePacket(NoticePacket.Kind.ASSIST,
                            victim.getGameProfile().getName(), Config.SCORE_PER_ASSIST.get(), 0));
                }
            }
        }
        DamageLog.clear(victim.getUUID());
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
        if (manager.getMode() == GameMode.BREAKTHROUGH) {
            manager.handleBreakthroughDeath(victim.getUUID());
        }

        creditKillAndAssists(manager, victim, event.getSource());
    }

    /** Credits the reviver when squadtp finishes a channelled revive on a teammate. */
    @SubscribeEvent
    public static void onPlayerRevived(PlayerRevivedEvent event) {
        ServerPlayer reviver = event.getReviver();
        ServerPlayer target = event.getTarget();
        ConquestManager manager = ConquestManager.get(target.server);
        if (manager.getState() != RoundState.IN_PROGRESS) {
            return;
        }
        Team targetTeam = manager.teamOf(target.getUUID());
        if (targetTeam.isCombatant() && manager.sameSide(reviver.getUUID(), target.getUUID())) {
            manager.recordRevive(target.server, reviver.getUUID());
            NetworkHandler.send(reviver, new NoticePacket(NoticePacket.Kind.REVIVE,
                    target.getGameProfile().getName(), Config.SCORE_PER_REVIVE.get(), 0));
        }
    }

    /**
     * The player behind the damage. A placed device (claymore, C4, mine, ...) that is shot or caught in a blast names
     * itself as the attacker instead of whoever placed it, so owned entities are traced back to their owner.
     */
    @Nullable
    private static ServerPlayer attackerOf(MinecraftServer server, DamageSource source) {
        for (Entity entity : new Entity[]{source.getEntity(), source.getDirectEntity()}) {
            if (entity instanceof ServerPlayer player) {
                return player;
            }
            if (entity instanceof OwnableEntity ownable && ownable.getOwnerUUID() != null) {
                return server.getPlayerList().getPlayer(ownable.getOwnerUUID());
            }
            if (entity instanceof TraceableEntity traceable && traceable.getOwner() instanceof ServerPlayer owner) {
                return owner;
            }
        }
        return null;
    }

    private ScoreEvents() {}
}
