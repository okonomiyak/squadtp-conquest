package uk.iwaservice.squadtpconquest.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import uk.iwaservice.squadtpconquest.client.ClientPacketHandler;

/**
 * One personal HUD notice. {@code amount} is the score earned (score popups) or the seconds left (danger kinds);
 * {@code distance} is only set for kills and {@link Kind#KILLED_BY}.
 */
public record NoticePacket(Kind kind, String name, int amount, int distance) {

    public enum Kind {
        KILL, HEADSHOT, ASSIST, DEFEND, ATTACK, CAPTURE, REVIVE,
        /** The viewer was downed or killed by {@code name}. */
        KILLED_BY,
        /** The viewer is about to be executed for being in an enemy area / outside the battlefield. */
        DANGER_ZONE, DANGER_BOUNDARY,
        /** Team announcements about the front, for the banner under the point icons; {@code name} is the point or sector. */
        POINT_TAKEN, POINT_LOST, SECTOR_TAKEN, SECTOR_LOST, FRONT_PUSH, FRONT_HOLD,
        /** Kill streak bonus: {@code amount} is the score, {@code distance} the streak count. */
        STREAK,
        /** {@code amount} is the new level. */
        RANK_UP,
        /** {@code name} is the {@code Medal}, {@code amount} its tier (0 for round medals). */
        MEDAL,
        /** Daily mission done: {@code name} is the {@code Stat}, {@code amount} the score, {@code distance} the target. */
        MISSION
    }

    public static void encode(NoticePacket msg, FriendlyByteBuf buf) {
        buf.writeEnum(msg.kind);
        buf.writeUtf(msg.name);
        buf.writeVarInt(msg.amount);
        buf.writeVarInt(msg.distance);
    }

    public static NoticePacket decode(FriendlyByteBuf buf) {
        return new NoticePacket(buf.readEnum(Kind.class), buf.readUtf(), buf.readVarInt(), buf.readVarInt());
    }

    public static void handle(NoticePacket msg, java.util.function.Supplier<NetworkEvent.Context> ctx) {
        ctx.get().setPacketHandled(true);
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientPacketHandler.handleNotice(msg));
    }
}
