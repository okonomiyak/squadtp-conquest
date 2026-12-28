package uk.iwaservice.squadtpconquest.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * One personal HUD notice. {@code amount} is the score earned (score popups) or the seconds left (danger kinds);
 * {@code distance} is only set for kills and {@link Kind#KILLED_BY}.
 */
public record NoticePacket(Kind kind, String name, int amount, int distance) implements CustomPacketPayload {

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

    public static final Type<NoticePacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(uk.iwaservice.squadtpconquest.SquadTpConquest.MODID, "notice"));

    public static final StreamCodec<FriendlyByteBuf, NoticePacket> STREAM_CODEC =
            StreamCodec.of((buf, msg) -> encode(msg, buf), NoticePacket::decode);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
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
}
