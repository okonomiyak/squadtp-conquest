package uk.iwaservice.squadtpconquest.compat;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.common.MinecraftForge;
import uk.iwaservice.squadtpconquest.SquadTpConquest;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Tells whether a kill was a headshot. SuperbWarfare has its own damage types for that ("..._headshot"),
 * so no dependency is needed; TACZ only says so in its hurt event, relayed by {@code compat.tacz}, which is
 * classloaded only when TACZ is present.
 */
public final class HeadshotCompat {
    private record GunHit(UUID attacker, int tick, boolean headshot) {}

    /** Last TACZ hit per victim; the kill it causes is credited within the same server tick. */
    private static final Map<UUID, GunHit> LAST_GUN_HIT = new HashMap<>();

    public static void init() {
        if (!ModList.get().isLoaded("tacz")) {
            return;
        }
        try {
            MinecraftForge.EVENT_BUS.register(new uk.iwaservice.squadtpconquest.compat.tacz.TaczHeadshotListener());
        } catch (Throwable t) {
            SquadTpConquest.LOGGER.error("TACZ headshot integration failed to initialize", t);
        }
    }

    public static void recordGunHit(ServerPlayer victim, UUID attacker, boolean headshot) {
        LAST_GUN_HIT.put(victim.getUUID(), new GunHit(attacker, victim.server.getTickCount(), headshot));
    }

    public static boolean isHeadshot(ServerPlayer killer, ServerPlayer victim, DamageSource source) {
        if (source.typeHolder().unwrapKey().map(key -> key.location().getPath().contains("headshot")).orElse(false)) {
            return true;
        }
        GunHit hit = LAST_GUN_HIT.get(victim.getUUID());
        return hit != null && hit.headshot() && hit.tick() == victim.server.getTickCount()
                && hit.attacker().equals(killer.getUUID());
    }

    private HeadshotCompat() {}
}
