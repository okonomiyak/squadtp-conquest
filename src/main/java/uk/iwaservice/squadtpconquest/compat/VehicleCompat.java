package uk.iwaservice.squadtpconquest.compat;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import javax.annotation.Nullable;

/** Tells whether a player rides a SuperbWarfare vehicle. The mod is optional, so its class is looked up by name. */
public final class VehicleCompat {
    @Nullable
    private static final Class<?> VEHICLE = find("com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity");

    @Nullable
    private static Class<?> find(String name) {
        try {
            return Class.forName(name, false, VehicleCompat.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    /** Looks up the whole ride chain: a passenger may sit on an entity that sits on the vehicle. */
    public static boolean isInVehicle(Player player) {
        if (VEHICLE == null) {
            return false;
        }
        for (Entity e = player.getVehicle(); e != null; e = e.getVehicle()) {
            if (VEHICLE.isInstance(e)) {
                return true;
            }
        }
        return false;
    }

    private VehicleCompat() {}
}
