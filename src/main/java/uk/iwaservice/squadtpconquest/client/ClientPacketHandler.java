package uk.iwaservice.squadtpconquest.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import uk.iwaservice.squadtpconquest.SquadTpConquest;
import uk.iwaservice.squadtpconquest.client.gui.ConquestScreen;
import uk.iwaservice.squadtpconquest.compat.MapCompat;
import uk.iwaservice.squadtpconquest.conquest.Medal;
import uk.iwaservice.squadtpconquest.conquest.Rank;
import uk.iwaservice.squadtpconquest.conquest.Stat;
import uk.iwaservice.squadtpconquest.network.AdminInfoPacket;
import uk.iwaservice.squadtpconquest.network.CareerPacket;
import uk.iwaservice.squadtpconquest.network.ConquestScoreboardPacket;
import uk.iwaservice.squadtpconquest.network.ConquestSyncPacket;
import uk.iwaservice.squadtpconquest.network.ConquestZonesPacket;
import uk.iwaservice.squadtpconquest.network.KillFeedPacket;
import uk.iwaservice.squadtpconquest.network.NoticePacket;
import uk.iwaservice.squadtpconquest.network.PinPacket;
import uk.iwaservice.squadtpconquest.network.RoundResultPacket;
import uk.iwaservice.squadtpconquest.network.SpotPacket;

/** Client-only entry point for the S2C packets. Never classloaded on a dedicated server. */
public final class ClientPacketHandler {
    /** Client-side only (played by location from sounds.json), so these need no registry entry. */
    private static final SoundEvent KILL_SOUND = SoundEvent.createVariableRangeEvent(
            ResourceLocation.fromNamespaceAndPath(SquadTpConquest.MODID, "kill"));
    private static final SoundEvent HEADSHOT_SOUND = SoundEvent.createVariableRangeEvent(
            ResourceLocation.fromNamespaceAndPath(SquadTpConquest.MODID, "kill_headshot"));
    private static final SoundEvent CAPTURE_SOUND = SoundEvent.createVariableRangeEvent(
            ResourceLocation.fromNamespaceAndPath(SquadTpConquest.MODID, "capture"));

    public static void handleSync(ConquestSyncPacket msg) {
        ConquestClientData.apply(msg.points(), msg.ticketsA(), msg.ticketsB(), msg.active(), msg.state(),
                msg.mode(), msg.yourTeam(), msg.canAdmin(),
                msg.attackerTeam(), msg.sectorIndex(), msg.sectorCount(),
                msg.attackerTickets(), msg.attackerTicketsMax(), msg.tdmStartingTickets(),
                msg.callIns(), msg.availableScore(), msg.joinableSquads(),
                msg.sdmSquads(), msg.yourSdmSquad(), msg.sdmKillLimit(),
                msg.kothHill(), msg.kothNextHill(), msg.kothSecondsToRotate(), msg.kothTargetScore(), msg.kothHolder(),
                msg.sectorSecondsRemaining(), msg.retreating());
        MapCompat.markDirty();
        if (msg.openScreen()) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null && mc.screen == null) {
                mc.setScreen(new ConquestScreen());
            }
        }
    }

    public static void handleScoreboard(ConquestScoreboardPacket msg) {
        ConquestClientData.applyScoreboard(msg.roundElapsedSeconds(), msg.entries());
    }

    public static void handleAdminInfo(AdminInfoPacket msg) {
        ConquestClientData.setAdminInfo(msg);
        Minecraft mc = Minecraft.getInstance();
        if (msg.openAreaMenu() && mc.player != null && mc.screen == null) {
            mc.setScreen(ConquestScreen.areas());
        }
    }

    public static void handleZones(ConquestZonesPacket msg) {
        ConquestClientData.applyZones(msg);
    }

    public static void handleSpot(SpotPacket msg) {
        Minecraft mc = Minecraft.getInstance();
        long now = mc.level != null ? mc.level.getGameTime() : 0;
        ConquestClientData.addSpot(msg.target(), msg.targetName(), msg.dimension(), msg.pos(), now + msg.durationTicks());
        MapCompat.markDirty();
    }

    public static void handlePin(PinPacket msg) {
        if (msg.cleared()) {
            ConquestClientData.removePin(msg.placer());
        } else {
            Minecraft mc = Minecraft.getInstance();
            long now = mc.level != null ? mc.level.getGameTime() : 0;
            ConquestClientData.addPin(msg.placer(), msg.placerName(), msg.dimension(), msg.pos(), now + msg.durationTicks());
        }
        MapCompat.markDirty();
    }

    public static void handleKillFeed(KillFeedPacket msg) {
        Minecraft mc = Minecraft.getInstance();
        long now = mc.level != null ? mc.level.getGameTime() : 0;
        ConquestClientData.addKillFeedEntry(msg.attackerName(), msg.victimName(), msg.distanceMeters(), now + msg.durationTicks(),
                msg.attackerLevel(), msg.victimLevel());
    }

    public static void handleNotice(NoticePacket msg) {
        switch (msg.kind()) {
            case KILLED_BY -> ConquestClientData.setKilledBy(msg);
            case POINT_TAKEN, POINT_LOST, SECTOR_TAKEN, SECTOR_LOST, FRONT_PUSH, FRONT_HOLD ->
                    ConquestClientData.setBanner(msg);
            case DANGER_ZONE, DANGER_BOUNDARY -> {
                ConquestClientData.setDanger(msg);
                play(SoundEvents.NOTE_BLOCK_BIT.value(), msg.amount() <= 3 ? 1.6f : 1.0f, 1.0f);
            }
            case RANK_UP -> {
                toast(Component.translatable("conquest.career.toast.rank_up"),
                        Component.translatable("conquest.career.level", msg.amount())
                                .append(" ").append(Component.translatable(Rank.titleKey(msg.amount()))));
                play(SoundEvents.PLAYER_LEVELUP, 1.0f, 0.6f);
            }
            case MEDAL -> {
                Component name = Component.translatable(Medal.valueOf(msg.name()).key());
                toast(Component.translatable("conquest.career.toast.medal"), msg.amount() == 0 ? name
                        : Component.empty().append(name).append(" - ")
                                .append(Component.translatable("conquest.career.tier." + msg.amount())));
            }
            case MISSION -> toast(Component.translatable("conquest.career.toast.mission"),
                    Component.translatable(Stat.valueOf(msg.name()).missionKey(), msg.distance())
                            .append(" (+" + msg.amount() + ")"));
            default -> {
                ConquestClientData.addScorePopup(msg);
                if (msg.kind() == NoticePacket.Kind.CAPTURE && ClientConfig.CAPTURE_SOUND.get()) {
                    play(CAPTURE_SOUND, 1.0f, 1.0f);
                }
                if (ClientConfig.KILL_SOUND.get()) {
                    switch (msg.kind()) {
                        case KILL -> play(KILL_SOUND, 1.0f, 1.0f);
                        case HEADSHOT -> play(HEADSHOT_SOUND, 1.0f, 1.0f);
                        case ASSIST -> play(KILL_SOUND, 1.5f, 0.45f); // the kill sound, lighter
                        default -> { }
                    }
                }
            }
        }
    }

    /** Always a new toast, so several queue up instead of replacing each other. */
    private static void toast(Component title, Component detail) {
        Minecraft mc = Minecraft.getInstance();
        mc.getToasts().addToast(SystemToast.multiline(mc, SystemToast.SystemToastId.PERIODIC_NOTIFICATION, title, detail));
    }

    public static void handleCareer(CareerPacket msg) {
        ConquestClientData.setCareer(msg);
    }

    private static void play(SoundEvent sound, float pitch, float volume) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, volume));
    }

    public static void handleRoundResult(RoundResultPacket msg) {
        // Opened from ClientEvents' tick once the player is alive and no other screen is up.
        ConquestClientData.setLastResult(msg);
    }

    private ClientPacketHandler() {}
}
