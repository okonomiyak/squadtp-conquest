package uk.iwaservice.squadtpconquest.conquest;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import uk.iwaservice.squadtp.squad.Squad;
import uk.iwaservice.squadtpconquest.network.NetworkHandler;
import uk.iwaservice.squadtpconquest.network.SpotPacket;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/** Scorestreak-style rewards: players spend available score for an item or a UAV sweep. */
public final class CallIns {

    /** Named scorestreak-style rewards (score cost -> item), keyed by name. */
    private final LinkedHashMap<String, CallIn> callIns = new LinkedHashMap<>();

    /** Transient: running UAV call-ins (see {@link #useCallIn}); cleared when a round (re)starts or ends. */
    private final List<ActiveUav> activeUavs = new ArrayList<>();
    // ponytail: fixed 2s sweep interval, make it configurable if anyone asks
    private static final int UAV_PULSE_TICKS = 40;

    private static final class ActiveUav {
        final UUID owner;
        final String ownerName;
        final ResourceKey<Level> dimension;
        final BlockPos center;
        final int radius;
        final int endTick;
        /** The owner's side at activation (squad number in Squad Deathmatch), so a later team change doesn't affect the UAV. */
        final Team ownerTeam;
        @Nullable
        final Integer ownerSquad;
        int nextPulseTick;

        ActiveUav(UUID owner, String ownerName, ResourceKey<Level> dimension, BlockPos center, int radius,
                  int endTick, int nextPulseTick, Team ownerTeam, @Nullable Integer ownerSquad) {
            this.ownerTeam = ownerTeam;
            this.ownerSquad = ownerSquad;
            this.owner = owner;
            this.ownerName = ownerName;
            this.dimension = dimension;
            this.center = center;
            this.radius = radius;
            this.endTick = endTick;
            this.nextPulseTick = nextPulseTick;
        }
    }

    private final ConquestManager manager;

    CallIns(ConquestManager manager) {
        this.manager = manager;
    }

    public Collection<CallIn> getCallIns() {
        return callIns.values();
    }

    @Nullable
    public CallIn getCallIn(String name) {
        return callIns.get(name);
    }

    /** Adds/replaces a named call-in. */
    public void addCallIn(String name, int scoreCost, ResourceLocation itemId, int count) {
        callIns.put(name, new CallIn(name, scoreCost, itemId, count));
        manager.setDirty();
    }

    /** Adds/replaces a named UAV call-in (spyglass icon, radius 0 = whole dimension). */
    public void addUavCallIn(String name, int scoreCost, int seconds, int radius) {
        callIns.put(name, new CallIn(name, scoreCost, ResourceLocation.parse("minecraft:spyglass"), 1, seconds, radius));
        manager.setDirty();
    }

    /** Removes a call-in. False if no call-in has that name. */
    public boolean removeCallIn(String name) {
        if (callIns.remove(name) == null) {
            return false;
        }
        manager.setDirty();
        return true;
    }

    /** Outcome of a /conquest callin use attempt. */
    public enum UseCallInResult { OK, NOT_FOUND, NOT_ACTIVE, INSUFFICIENT_SCORE, UNKNOWN_ITEM, NOT_COMBATANT }

    /**
     * Spends {@link CallIn#getScoreCost()} from the player's {@link ConquestManager#availableScore} and gives
     * them the item (dropped at their feet if the inventory is full), if they have enough and a
     * round is running.
     */
    public UseCallInResult useCallIn(ServerPlayer player, String name) {
        if (manager.getState() != RoundState.IN_PROGRESS) {
            return UseCallInResult.NOT_ACTIVE;
        }
        CallIn callIn = callIns.get(name);
        if (callIn == null) {
            return UseCallInResult.NOT_FOUND;
        }
        if (manager.availableScore(player.getUUID()) < callIn.getScoreCost()) {
            return UseCallInResult.INSUFFICIENT_SCORE;
        }
        if (callIn.isUav()) {
            UUID id = player.getUUID();
            if (!manager.teamOf(id).isCombatant() || (manager.getMode() == GameMode.SQUAD_DM && manager.sdmSquadOf(id) == null)) {
                return UseCallInResult.NOT_COMBATANT;
            }
            manager.scoreOf(player.getUUID()).spent += callIn.getScoreCost();
            manager.setDirty();
            startUav(player, callIn);
            return UseCallInResult.OK;
        }
        Item item = BuiltInRegistries.ITEM.get(callIn.getItemId());
        if (item == null) {
            return UseCallInResult.UNKNOWN_ITEM;
        }
        manager.scoreOf(player.getUUID()).spent += callIn.getScoreCost();
        manager.setDirty();
        ItemStack stack = new ItemStack(item, callIn.getCount());
        player.getInventory().add(stack);
        if (!stack.isEmpty()) {
            player.drop(stack, false);
        }
        return UseCallInResult.OK;
    }

    private void startUav(ServerPlayer player, CallIn callIn) {
        MinecraftServer server = player.server;
        int now = server.getTickCount();
        ActiveUav uav = new ActiveUav(player.getUUID(), player.getGameProfile().getName(), player.level().dimension(),
                player.blockPosition(), callIn.getUavRadius(), now + callIn.getUavSeconds() * 20, now,
                manager.teamOf(player.getUUID()), manager.sdmSquadOf(player.getUUID()));
        activeUavs.add(uav);
        Component started = Component.translatable("conquest.msg.uav_started", uav.ownerName, callIn.getUavSeconds());
        Component enemy = Component.translatable("conquest.msg.uav_enemy").withStyle(ChatFormatting.RED);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (onUavSide(uav, p.getUUID())) {
                p.sendSystemMessage(started);
            } else if (manager.teamOf(p.getUUID()).isCombatant()) {
                p.sendSystemMessage(enemy);
            }
        }
        pulseUav(server, uav);
        uav.nextPulseTick = now + UAV_PULSE_TICKS;
    }

    /** Called every server tick: sweeps each running UAV every {@link #UAV_PULSE_TICKS} and drops expired ones. */
    public void tickUav(MinecraftServer server) {
        if (activeUavs.isEmpty()) {
            return;
        }
        if (manager.getState() != RoundState.IN_PROGRESS) {
            activeUavs.clear();
            return;
        }
        int now = server.getTickCount();
        activeUavs.removeIf(u -> now >= u.endTick);
        for (ActiveUav uav : activeUavs) {
            if (now >= uav.nextPulseTick) {
                pulseUav(server, uav);
                uav.nextPulseTick = now + UAV_PULSE_TICKS;
            }
        }
    }

    /** {@link ConquestManager#sameSide} against the side the UAV's owner had at activation instead of their live one. */
    private boolean onUavSide(ActiveUav uav, UUID player) {
        if (manager.getMode() == GameMode.SQUAD_DM) {
            return uav.ownerSquad != null && uav.ownerSquad.equals(manager.sdmSquadOf(player));
        }
        return manager.teamOf(player) == uav.ownerTeam;
    }

    /** Spots every valid enemy (same targets as {@code /conquest spot}) inside the UAV's reach for the owner's side. */
    private void pulseUav(MinecraftServer server, ActiveUav uav) {
        long r2 = (long) uav.radius * uav.radius;
        for (ServerPlayer target : server.getPlayerList().getPlayers()) {
            if (!target.isAlive() || !manager.teamOf(target.getUUID()).isCombatant() || onUavSide(uav, target.getUUID())
                    || !target.level().dimension().equals(uav.dimension)
                    || (uav.radius > 0 && target.blockPosition().distSqr(uav.center) > r2)) {
                continue;
            }
            SpotPacket packet = new SpotPacket(target.getUUID(), target.getGameProfile().getName(),
                    uav.dimension.location(), target.blockPosition(), 50);
            for (ServerPlayer viewer : server.getPlayerList().getPlayers()) {
                if (onUavSide(uav, viewer.getUUID())) {
                    NetworkHandler.send(viewer, packet);
                }
            }
        }
    }

    /** Ends every running UAV (round start). */
    void clearUavs() {
        activeUavs.clear();
    }

    void load(CompoundTag tag) {
        ListTag callInList = tag.getList("CallIns", Tag.TAG_COMPOUND);
        for (int i = 0; i < callInList.size(); i++) {
            CallIn callIn = CallIn.load(callInList.getCompound(i));
            callIns.put(callIn.getName(), callIn);
        }
    }

    void save(CompoundTag tag) {
        ListTag callInList = new ListTag();
        for (CallIn callIn : callIns.values()) {
            callInList.add(callIn.save());
        }
        tag.put("CallIns", callInList);
    }
}
