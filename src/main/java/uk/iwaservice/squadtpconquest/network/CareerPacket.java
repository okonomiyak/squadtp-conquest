package uk.iwaservice.squadtpconquest.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import uk.iwaservice.squadtpconquest.conquest.Stat;

import java.util.ArrayList;
import java.util.List;

/**
 * The receiving player's own career. {@code medals} has one value per {@code Medal} in ordinal order: the
 * lifetime counter for lifetime medals, times earned for round medals.
 */
public record CareerPacket(int lifetimeScore, List<Integer> medals, List<Mission> missions, int missionScore)
        implements CustomPacketPayload {

    public static final Type<CareerPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(uk.iwaservice.squadtpconquest.SquadTpConquest.MODID, "career"));

    public static final StreamCodec<FriendlyByteBuf, CareerPacket> STREAM_CODEC =
            StreamCodec.of((buf, msg) -> encode(msg, buf), CareerPacket::decode);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public record Mission(Stat stat, int target, int progress) {}

    public static void encode(CareerPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.lifetimeScore);
        buf.writeVarInt(msg.medals.size());
        msg.medals.forEach(buf::writeVarInt);
        buf.writeVarInt(msg.missions.size());
        for (Mission m : msg.missions) {
            buf.writeEnum(m.stat());
            buf.writeVarInt(m.target());
            buf.writeVarInt(m.progress());
        }
        buf.writeVarInt(msg.missionScore);
    }

    public static CareerPacket decode(FriendlyByteBuf buf) {
        int score = buf.readVarInt();
        int medalCount = buf.readVarInt();
        List<Integer> medals = new ArrayList<>(medalCount);
        for (int i = 0; i < medalCount; i++) {
            medals.add(buf.readVarInt());
        }
        int missionCount = buf.readVarInt();
        List<Mission> missions = new ArrayList<>(missionCount);
        for (int i = 0; i < missionCount; i++) {
            missions.add(new Mission(buf.readEnum(Stat.class), buf.readVarInt(), buf.readVarInt()));
        }
        return new CareerPacket(score, medals, missions, buf.readVarInt());
    }
}
