package uk.iwaservice.squadtpconquest.network;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import uk.iwaservice.squadtpconquest.SquadTpConquest;

/**
 * Server-to-client only channel. Clients never send conquest packets; all
 * actions go through /conquest commands, which are validated server-side.
 */
public final class NetworkHandler {

    // Bump whenever a packet's wire format changes (field added/removed/reordered).
    // A mismatch then fails the connection handshake with a clear message instead
    // of silently decoding a malformed packet and crashing the client mid-game.
    private static final String PROTOCOL_VERSION = "34";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(SquadTpConquest.MODID, "main"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals);

    public static void register() {
        CHANNEL.messageBuilder(ConquestSyncPacket.class, 0, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(ConquestSyncPacket::encode)
                .decoder(ConquestSyncPacket::decode)
                .consumerMainThread(ConquestSyncPacket::handle)
                .add();
        CHANNEL.messageBuilder(ConquestScoreboardPacket.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(ConquestScoreboardPacket::encode)
                .decoder(ConquestScoreboardPacket::decode)
                .consumerMainThread(ConquestScoreboardPacket::handle)
                .add();
        CHANNEL.messageBuilder(SpotPacket.class, 2, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(SpotPacket::encode)
                .decoder(SpotPacket::decode)
                .consumerMainThread(SpotPacket::handle)
                .add();
        CHANNEL.messageBuilder(PinPacket.class, 3, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(PinPacket::encode)
                .decoder(PinPacket::decode)
                .consumerMainThread(PinPacket::handle)
                .add();
        CHANNEL.messageBuilder(KillFeedPacket.class, 4, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(KillFeedPacket::encode)
                .decoder(KillFeedPacket::decode)
                .consumerMainThread(KillFeedPacket::handle)
                .add();
        CHANNEL.messageBuilder(ConquestZonesPacket.class, 5, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(ConquestZonesPacket::encode)
                .decoder(ConquestZonesPacket::decode)
                .consumerMainThread(ConquestZonesPacket::handle)
                .add();
        CHANNEL.messageBuilder(RoundResultPacket.class, 6, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(RoundResultPacket::encode)
                .decoder(RoundResultPacket::decode)
                .consumerMainThread(RoundResultPacket::handle)
                .add();
        CHANNEL.messageBuilder(NoticePacket.class, 7, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(NoticePacket::encode)
                .decoder(NoticePacket::decode)
                .consumerMainThread(NoticePacket::handle)
                .add();
        CHANNEL.messageBuilder(AdminInfoPacket.class, 8, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(AdminInfoPacket::encode)
                .decoder(AdminInfoPacket::decode)
                .consumerMainThread(AdminInfoPacket::handle)
                .add();
        CHANNEL.messageBuilder(CareerPacket.class, 9, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(CareerPacket::encode)
                .decoder(CareerPacket::decode)
                .consumerMainThread(CareerPacket::handle)
                .add();
    }

    public static void send(ServerPlayer player, ConquestSyncPacket packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void send(ServerPlayer player, ConquestScoreboardPacket packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void send(ServerPlayer player, ConquestZonesPacket packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void send(ServerPlayer player, SpotPacket packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void send(ServerPlayer player, RoundResultPacket packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void send(ServerPlayer player, PinPacket packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void send(ServerPlayer player, NoticePacket packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void send(ServerPlayer player, AdminInfoPacket packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void send(ServerPlayer player, CareerPacket packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    public static void broadcast(KillFeedPacket packet) {
        CHANNEL.send(PacketDistributor.ALL.noArg(), packet);
    }

    private NetworkHandler() {}
}
