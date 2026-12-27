package uk.iwaservice.squadtpconquest.compat.tacz;

import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.LogicalSide;
import uk.iwaservice.squadtpconquest.compat.HeadshotCompat;

/** References TACZ types, so only {@link HeadshotCompat} may touch it, after checking TACZ is loaded. */
public final class TaczHeadshotListener {

    /** Fires right before the bullet's damage is dealt. */
    @SubscribeEvent
    public void onHurtByGun(EntityHurtByGunEvent.Pre event) {
        if (event.getLogicalSide() == LogicalSide.SERVER && event.getHurtEntity() instanceof ServerPlayer victim
                && event.getAttacker() != null) {
            HeadshotCompat.recordGunHit(victim, event.getAttacker().getUUID(), event.isHeadShot());
        }
    }
}
