package uk.iwaservice.squadtpconquest.network;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import uk.iwaservice.squadtpconquest.conquest.Sector;
import uk.iwaservice.squadtpconquest.conquest.Team;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * What the admin screens show, sent to OPs only and only when it changes. {@code openAreaMenu} also opens the
 * area screen (sneak + right-click with the zone wand).
 */
public record AdminInfoPacket(boolean openAreaMenu, @Nullable BlockPos corner1, @Nullable BlockPos corner2,
                              List<String> areasSet, String freeZoneName, List<String> presets, List<SectorInfo> sectors,
                              List<PlayerInfo> players, List<Check> checks) implements CustomPacketPayload {

    public record SectorInfo(int number, Sector.Role role, boolean hasArea) {}

    public record PlayerInfo(String name, Team team) {}

    /** One readiness line: {@code required} ones block the start, the others are warnings. */
    public record Check(boolean required, Component text) {}

    public static final AdminInfoPacket EMPTY = new AdminInfoPacket(false, null, null,
            List.of(), "zone1", List.of(), List.of(), List.of(), List.of());

    public static final Type<AdminInfoPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(uk.iwaservice.squadtpconquest.SquadTpConquest.MODID, "admin_info"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AdminInfoPacket> STREAM_CODEC =
            StreamCodec.of((buf, msg) -> encode(msg, buf), AdminInfoPacket::decode);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void encode(AdminInfoPacket msg, RegistryFriendlyByteBuf buf) {
        buf.writeBoolean(msg.openAreaMenu);
        writePos(buf, msg.corner1);
        writePos(buf, msg.corner2);
        writeStrings(buf, msg.areasSet);
        buf.writeUtf(msg.freeZoneName);
        writeStrings(buf, msg.presets);
        buf.writeVarInt(msg.sectors.size());
        for (SectorInfo sector : msg.sectors) {
            buf.writeVarInt(sector.number);
            buf.writeEnum(sector.role);
            buf.writeBoolean(sector.hasArea);
        }
        buf.writeVarInt(msg.players.size());
        for (PlayerInfo player : msg.players) {
            buf.writeUtf(player.name);
            buf.writeEnum(player.team);
        }
        buf.writeVarInt(msg.checks.size());
        for (Check check : msg.checks) {
            buf.writeBoolean(check.required);
            ComponentSerialization.STREAM_CODEC.encode(buf, check.text);
        }
    }

    public static AdminInfoPacket decode(RegistryFriendlyByteBuf buf) {
        boolean openAreaMenu = buf.readBoolean();
        BlockPos corner1 = readPos(buf);
        BlockPos corner2 = readPos(buf);
        List<String> areasSet = readStrings(buf);
        String freeZoneName = buf.readUtf();
        List<String> presets = readStrings(buf);
        List<SectorInfo> sectors = new ArrayList<>();
        for (int i = buf.readVarInt(); i > 0; i--) {
            sectors.add(new SectorInfo(buf.readVarInt(), buf.readEnum(Sector.Role.class), buf.readBoolean()));
        }
        List<PlayerInfo> players = new ArrayList<>();
        for (int i = buf.readVarInt(); i > 0; i--) {
            players.add(new PlayerInfo(buf.readUtf(), buf.readEnum(Team.class)));
        }
        List<Check> checks = new ArrayList<>();
        for (int i = buf.readVarInt(); i > 0; i--) {
            checks.add(new Check(buf.readBoolean(), ComponentSerialization.STREAM_CODEC.decode(buf)));
        }
        return new AdminInfoPacket(openAreaMenu, corner1, corner2, areasSet, freeZoneName, presets, sectors, players, checks);
    }

    private static void writePos(RegistryFriendlyByteBuf buf, @Nullable BlockPos pos) {
        buf.writeBoolean(pos != null);
        if (pos != null) {
            buf.writeBlockPos(pos);
        }
    }

    @Nullable
    private static BlockPos readPos(RegistryFriendlyByteBuf buf) {
        return buf.readBoolean() ? buf.readBlockPos() : null;
    }

    private static void writeStrings(RegistryFriendlyByteBuf buf, List<String> strings) {
        buf.writeVarInt(strings.size());
        for (String s : strings) {
            buf.writeUtf(s);
        }
    }

    private static List<String> readStrings(RegistryFriendlyByteBuf buf) {
        List<String> strings = new ArrayList<>();
        for (int i = buf.readVarInt(); i > 0; i--) {
            strings.add(buf.readUtf());
        }
        return strings;
    }
}
