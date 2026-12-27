package uk.iwaservice.squadtpconquest.network;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import uk.iwaservice.squadtpconquest.conquest.GameMode;
import uk.iwaservice.squadtpconquest.conquest.RoundState;
import uk.iwaservice.squadtpconquest.conquest.Team;

import java.util.ArrayList;
import java.util.List;

/**
 * Full conquest state pushed to one player: every capture point's status,
 * tickets, their team, whether they may use the admin controls, and (if they're a combatant not
 * already in a squad) the other squads on their team they could request to join. Broadcast
 * once per tick, and sent on demand when a flag block is right-clicked
 * (openScreen = true tells the client to pop the GUI if it isn't already open).
 */
public record ConquestSyncPacket(List<PointStatus> points,
                                  int ticketsA, int ticketsB, boolean active, RoundState state, GameMode mode,
                                  Team yourTeam, boolean canAdmin, boolean openScreen,
                                  Team attackerTeam, int sectorIndex, int sectorCount,
                                  int attackerTickets, int attackerTicketsMax, int tdmStartingTickets,
                                  List<CallInStatus> callIns, int availableScore,
                                  List<SquadStatus> joinableSquads,
                                  List<SdmSquadStatus> sdmSquads, int yourSdmSquad, int sdmKillLimit,
                                  String kothHill, String kothNextHill, int kothSecondsToRotate, int kothTargetScore,
                                  Team kothHolder, int sectorSecondsRemaining, boolean retreating) implements CustomPacketPayload {

    public static final Type<ConquestSyncPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(uk.iwaservice.squadtpconquest.SquadTpConquest.MODID, "conquest_sync"));

    public static final StreamCodec<FriendlyByteBuf, ConquestSyncPacket> STREAM_CODEC =
            StreamCodec.of((buf, msg) -> encode(msg, buf), ConquestSyncPacket::decode);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * One capture point as seen by a specific viewer (contested/inZone are per-viewer).
     * {@code active} is false for breakthrough points outside the currently active sector
     * (locked ahead, or already cleared behind the front line) — always true in other modes.
     * {@code pushingTeam} is the side with more players in the zone (NEUTRAL when even or empty).
     * {@code sectorNumber} is 0 outside breakthrough or for a point not assigned to any sector.
     */
    public record PointStatus(String name, int radius, Team owner, Team capturingTeam, double flagLevel,
                               boolean contested, Team pushingTeam, boolean inZone, boolean active, int sectorNumber,
                               ResourceLocation dimension, BlockPos pos) {}

    /** One registered /conquest callin, for the player-facing GUI list (see availableScore). */
    public record CallInStatus(String name, int scoreCost, ResourceLocation itemId, int count, int uavSeconds) {}

    /**
     * One other squad on the viewer's own team that they could request to join (squadtp exposes
     * no way to list squads itself, so this is built server-side from online same-team players'
     * {@code SquadManager.getSquadOf}). Empty unless the viewer is a combatant not already in a
     * squad. {@code leaderName} is the join target for squadtp's own {@code /squad join <player>}
     * (any member's name works — squadtp resolves it back to their squad — the leader is just a
     * stable, always-present choice). {@code memberNames} lists every member (leader included) for
     * display, in squadtp's own member-map order.
     */
    public record SquadStatus(String leaderName, List<String> memberNames) {}

    /**
     * One Squad Deathmatch squad: its number (1-based; color via {@code Team.sdmSquadColor}), kills
     * so far and the online member names. Empty list outside SQUAD_DM. Sent sorted by kills
     * descending, then number ascending. Of the surrounding fields, {@code yourSdmSquad} is the
     * viewer's own squad number (0 = none).
     */
    public record SdmSquadStatus(int number, int kills, List<String> memberNames) {}

    /**
     * King of the Hill fields: {@code kothHill}/{@code kothNextHill} name the active and the announced
     * next hill ("" = none; both "" outside KOTH), {@code kothSecondsToRotate} counts down to the move,
     * {@code kothTargetScore} is the score to win and {@code kothHolder} the team holding the hill alone
     * (NEUTRAL when contested or empty). In KOTH, PointStatus.active marks exactly the hill and the next hill.
     *
     * <p>Breakthrough: {@code sectorSecondsRemaining} counts down the active sector's time limit, or the
     * retreat phase while {@code retreating}.
     */

    public static void encode(ConquestSyncPacket msg, FriendlyByteBuf buf) {
        buf.writeVarInt(msg.points.size());
        for (PointStatus p : msg.points) {
            buf.writeUtf(p.name());
            buf.writeVarInt(p.radius());
            buf.writeEnum(p.owner());
            buf.writeEnum(p.capturingTeam());
            buf.writeDouble(p.flagLevel());
            buf.writeBoolean(p.contested());
            buf.writeEnum(p.pushingTeam());
            buf.writeBoolean(p.inZone());
            buf.writeBoolean(p.active());
            buf.writeVarInt(p.sectorNumber());
            buf.writeResourceLocation(p.dimension());
            buf.writeBlockPos(p.pos());
        }
        buf.writeVarInt(msg.ticketsA);
        buf.writeVarInt(msg.ticketsB);
        buf.writeBoolean(msg.active);
        buf.writeEnum(msg.state);
        buf.writeEnum(msg.mode);
        buf.writeEnum(msg.yourTeam);
        buf.writeBoolean(msg.canAdmin);
        buf.writeBoolean(msg.openScreen);
        buf.writeEnum(msg.attackerTeam);
        buf.writeVarInt(msg.sectorIndex);
        buf.writeVarInt(msg.sectorCount);
        buf.writeVarInt(msg.attackerTickets);
        buf.writeVarInt(msg.attackerTicketsMax);
        buf.writeVarInt(msg.tdmStartingTickets);
        buf.writeVarInt(msg.callIns.size());
        for (CallInStatus c : msg.callIns) {
            buf.writeUtf(c.name());
            buf.writeVarInt(c.scoreCost());
            buf.writeResourceLocation(c.itemId());
            buf.writeVarInt(c.count());
            buf.writeVarInt(c.uavSeconds());
        }
        buf.writeVarInt(msg.availableScore);
        buf.writeVarInt(msg.joinableSquads.size());
        for (SquadStatus s : msg.joinableSquads) {
            buf.writeUtf(s.leaderName());
            buf.writeVarInt(s.memberNames().size());
            for (String name : s.memberNames()) {
                buf.writeUtf(name);
            }
        }
        buf.writeVarInt(msg.sdmSquads.size());
        for (SdmSquadStatus s : msg.sdmSquads) {
            buf.writeVarInt(s.number());
            buf.writeVarInt(s.kills());
            buf.writeVarInt(s.memberNames().size());
            for (String name : s.memberNames()) {
                buf.writeUtf(name);
            }
        }
        buf.writeVarInt(msg.yourSdmSquad);
        buf.writeVarInt(msg.sdmKillLimit);
        buf.writeUtf(msg.kothHill);
        buf.writeUtf(msg.kothNextHill);
        buf.writeVarInt(msg.kothSecondsToRotate);
        buf.writeVarInt(msg.kothTargetScore);
        buf.writeEnum(msg.kothHolder);
        buf.writeVarInt(msg.sectorSecondsRemaining);
        buf.writeBoolean(msg.retreating);
    }

    public static ConquestSyncPacket decode(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        List<PointStatus> points = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            points.add(new PointStatus(buf.readUtf(), buf.readVarInt(), buf.readEnum(Team.class),
                    buf.readEnum(Team.class), buf.readDouble(), buf.readBoolean(), buf.readEnum(Team.class), buf.readBoolean(), buf.readBoolean(),
                    buf.readVarInt(), buf.readResourceLocation(), buf.readBlockPos()));
        }
        int ticketsA = buf.readVarInt();
        int ticketsB = buf.readVarInt();
        boolean active = buf.readBoolean();
        RoundState state = buf.readEnum(RoundState.class);
        GameMode mode = buf.readEnum(GameMode.class);
        Team yourTeam = buf.readEnum(Team.class);
        boolean canAdmin = buf.readBoolean();
        boolean openScreen = buf.readBoolean();
        Team attackerTeam = buf.readEnum(Team.class);
        int sectorIndex = buf.readVarInt();
        int sectorCount = buf.readVarInt();
        int attackerTickets = buf.readVarInt();
        int attackerTicketsMax = buf.readVarInt();
        int tdmStartingTickets = buf.readVarInt();
        int callInCount = buf.readVarInt();
        List<CallInStatus> callIns = new ArrayList<>(callInCount);
        for (int i = 0; i < callInCount; i++) {
            callIns.add(new CallInStatus(buf.readUtf(), buf.readVarInt(), buf.readResourceLocation(), buf.readVarInt(), buf.readVarInt()));
        }
        int availableScore = buf.readVarInt();
        int squadCount = buf.readVarInt();
        List<SquadStatus> joinableSquads = new ArrayList<>(squadCount);
        for (int i = 0; i < squadCount; i++) {
            String leaderName = buf.readUtf();
            int memberCount = buf.readVarInt();
            List<String> memberNames = new ArrayList<>(memberCount);
            for (int j = 0; j < memberCount; j++) {
                memberNames.add(buf.readUtf());
            }
            joinableSquads.add(new SquadStatus(leaderName, memberNames));
        }
        int sdmSquadCount = buf.readVarInt();
        List<SdmSquadStatus> sdmSquads = new ArrayList<>(sdmSquadCount);
        for (int i = 0; i < sdmSquadCount; i++) {
            int number = buf.readVarInt();
            int kills = buf.readVarInt();
            int memberCount = buf.readVarInt();
            List<String> memberNames = new ArrayList<>(memberCount);
            for (int j = 0; j < memberCount; j++) {
                memberNames.add(buf.readUtf());
            }
            sdmSquads.add(new SdmSquadStatus(number, kills, memberNames));
        }
        int yourSdmSquad = buf.readVarInt();
        int sdmKillLimit = buf.readVarInt();
        String kothHill = buf.readUtf();
        String kothNextHill = buf.readUtf();
        int kothSecondsToRotate = buf.readVarInt();
        int kothTargetScore = buf.readVarInt();
        Team kothHolder = buf.readEnum(Team.class);
        int sectorSecondsRemaining = buf.readVarInt();
        boolean retreating = buf.readBoolean();
        return new ConquestSyncPacket(points, ticketsA, ticketsB, active, state, mode, yourTeam, canAdmin, openScreen,
                attackerTeam, sectorIndex, sectorCount, attackerTickets, attackerTicketsMax, tdmStartingTickets,
                callIns, availableScore, joinableSquads, sdmSquads, yourSdmSquad, sdmKillLimit,
                kothHill, kothNextHill, kothSecondsToRotate, kothTargetScore, kothHolder,
                sectorSecondsRemaining, retreating);
    }
}
