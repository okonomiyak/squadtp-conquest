package uk.iwaservice.squadtpconquest.conquest;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import uk.iwaservice.squadtp.squad.TeleportHelper;
import uk.iwaservice.squadtpconquest.Config;
import uk.iwaservice.squadtpconquest.compat.ClassLoadoutCompat;

import javax.annotation.Nullable;
import java.util.Set;

/** The training range: its area, spawn point and periodic reset. Independent of the round. */
public final class TrainingRange {

    /**
     * The training range: a single axis-aligned box, independent of the match (round state,
     * game mode, tickets). Anyone can join {@link Team#RANGE} to be teleported into it; both
     * corners must be set (and share rangeDim) to be active.
     */
    @Nullable
    private ResourceKey<Level> rangeDim;
    @Nullable
    private BlockPos rangePos1;
    @Nullable
    private BlockPos rangePos2;
    /** Optional explicit spawn point; falls back to the area's box center (see {@link #teleportIntoRange}) if unset. */
    @Nullable
    private ResourceKey<Level> rangeSpawnDim;
    @Nullable
    private BlockPos rangeSpawnPos;
    /**
     * Transient: the range's clean-state snapshot, taken by {@link #setRange} and pasted back
     * every {@code rangeResetIntervalSeconds} (see {@link #tickRange}) — not saved to NBT, so a
     * restart re-captures the (by-then already-in-use) area fresh on the next tick instead of
     * silently never resetting again.
     */
    @Nullable
    private StructureTemplate rangeSnapshot;
    @Nullable
    private ResourceKey<Level> rangeSnapshotDim;
    @Nullable
    private BlockPos rangeSnapshotOrigin;
    /** Transient: seconds until the next automatic range reset. Not persisted. */
    private int rangeResetSecondsRemaining = Config.RANGE_RESET_INTERVAL_SECONDS.get();
    /** Seconds until a manually-triggered {@code /conquest range reset} actually pastes back; 0 = none pending. */
    private int pendingRangeResetSeconds;

    private final ConquestManager manager;

    TrainingRange(ConquestManager manager) {
        this.manager = manager;
    }

    /**
     * Defines/relocates the training range as the box between two corners, and immediately
     * captures its current contents as the clean state every automatic reset pastes back (see
     * {@link #tickRange}).
     */
    public void setRange(ServerLevel level, BlockPos pos1, BlockPos pos2) {
        rangeDim = level.dimension();
        rangePos1 = pos1.immutable();
        rangePos2 = pos2.immutable();
        manager.setDirty();
        captureRangeSnapshot(level.getServer());
    }

    /**
     * Sets one corner of the range to the given position, leaving the other corner untouched (the
     * range only becomes active, and gets a fresh snapshot, once both are set). Switching
     * dimension resets both corners first, same rule as the battlefield boundary's corner1/corner2.
     */
    public void setRangeCorner(ServerLevel level, boolean corner1, BlockPos pos) {
        ResourceKey<Level> dim = level.dimension();
        if (rangeDim != null && !rangeDim.equals(dim)) {
            rangePos1 = null;
            rangePos2 = null;
        }
        rangeDim = dim;
        if (corner1) {
            rangePos1 = pos.immutable();
        } else {
            rangePos2 = pos.immutable();
        }
        manager.setDirty();
        if (rangePos1 != null && rangePos2 != null) {
            captureRangeSnapshot(level.getServer());
        }
    }

    /** Clears the training range and its snapshot. False if neither corner was set. */
    public boolean removeRange() {
        if (rangePos1 == null && rangePos2 == null) {
            return false;
        }
        rangeDim = null;
        rangePos1 = null;
        rangePos2 = null;
        rangeSnapshot = null;
        rangeSnapshotDim = null;
        rangeSnapshotOrigin = null;
        manager.setDirty();
        return true;
    }

    /** Sets an explicit spawn point for the range, overriding the default box-center teleport. */
    public void setRangeSpawn(ServerLevel level, BlockPos pos) {
        rangeSpawnDim = level.dimension();
        rangeSpawnPos = pos.immutable();
        manager.setDirty();
    }

    /** Clears the explicit range spawn point (falls back to the box center). False if none was set. */
    public boolean removeRangeSpawn() {
        if (rangeSpawnPos == null) {
            return false;
        }
        rangeSpawnDim = null;
        rangeSpawnPos = null;
        manager.setDirty();
        return true;
    }

    @Nullable
    public ResourceKey<Level> getRangeSpawnDim() {
        return rangeSpawnDim;
    }

    @Nullable
    public BlockPos getRangeSpawnPos() {
        return rangeSpawnPos;
    }

    @Nullable
    public ResourceKey<Level> getRangeDim() {
        return rangeDim;
    }

    /** Lower corner of the range's box; null unless both corners are set. */
    @Nullable
    public BlockPos getRangeMin() {
        BlockPos[] bounds = rangeBounds();
        return bounds == null ? null : bounds[0];
    }

    /** Upper corner of the range's box; null unless both corners are set. */
    @Nullable
    public BlockPos getRangeMax() {
        BlockPos[] bounds = rangeBounds();
        return bounds == null ? null : bounds[1];
    }

    public int getRangeResetSecondsRemaining() {
        return rangeResetSecondsRemaining;
    }

    @Nullable
    private BlockPos[] rangeBounds() {
        if (rangePos1 == null || rangePos2 == null) {
            return null;
        }
        BlockPos min = new BlockPos(Math.min(rangePos1.getX(), rangePos2.getX()), Math.min(rangePos1.getY(), rangePos2.getY()), Math.min(rangePos1.getZ(), rangePos2.getZ()));
        BlockPos max = new BlockPos(Math.max(rangePos1.getX(), rangePos2.getX()), Math.max(rangePos1.getY(), rangePos2.getY()), Math.max(rangePos1.getZ(), rangePos2.getZ()));
        return new BlockPos[]{min, max};
    }

    /** Takes a whole-region snapshot of the current range area, for {@link #restoreRangeSnapshot} to paste back. */
    private void captureRangeSnapshot(MinecraftServer server) {
        BlockPos min = getRangeMin();
        BlockPos max = getRangeMax();
        if (rangeDim == null || min == null || max == null) {
            return;
        }
        ServerLevel level = server.getLevel(rangeDim);
        if (level == null) {
            return;
        }
        Vec3i size = new Vec3i(max.getX() - min.getX() + 1, max.getY() - min.getY() + 1, max.getZ() - min.getZ() + 1);
        StructureTemplate template = new StructureTemplate();
        template.fillFromWorld(level, min, size, false, null);
        rangeSnapshot = template;
        rangeSnapshotDim = rangeDim;
        rangeSnapshotOrigin = min.immutable();
    }

    /**
     * Pastes back the range's clean-state snapshot and teleports/heals every online range-team
     * player back into the area. False (no-op) if no snapshot is held — e.g. no range area set,
     * or the snapshot was lost to a server restart (it isn't persisted; {@link #tickRange}
     * re-captures one automatically once the area is set again).
     */
    private boolean restoreRangeSnapshot(MinecraftServer server) {
        if (rangeSnapshot == null || rangeSnapshotDim == null || rangeSnapshotOrigin == null) {
            return false;
        }
        ServerLevel level = server.getLevel(rangeSnapshotDim);
        if (level != null) {
            rangeSnapshot.placeInWorld(level, rangeSnapshotOrigin, rangeSnapshotOrigin,
                    new StructurePlaceSettings().setIgnoreEntities(true).setKnownShape(true), level.getRandom(), 3);
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (manager.teamOf(player.getUUID()) == Team.RANGE) {
                teleportIntoRange(player);
                player.setHealth(player.getMaxHealth());
            }
        }
        return true;
    }

    /**
     * OP escape hatch (`/conquest range reset`) to trigger the automatic reset early. Broadcasts a
     * warning immediately, then actually pastes back the terrain (and teleports/heals whoever's in
     * the range) {@code terrainRestoreDelaySeconds} later — see {@link #tickRange}. False if no
     * snapshot is held.
     */
    public boolean resetRangeNow(MinecraftServer server) {
        if (rangeSnapshot == null || rangeSnapshotDim == null || rangeSnapshotOrigin == null) {
            return false;
        }
        pendingRangeResetSeconds = Config.TERRAIN_RESTORE_DELAY_SECONDS.get();
        if (pendingRangeResetSeconds <= 0) {
            restoreRangeSnapshot(server);
            rangeResetSecondsRemaining = Config.RANGE_RESET_INTERVAL_SECONDS.get();
        } else {
            ConquestManager.broadcast(server, Component.translatable("conquest.msg.range_reset_warning", pendingRangeResetSeconds)
                    .withStyle(ChatFormatting.YELLOW));
        }
        return true;
    }

    /**
     * Teleports a player into the training range: the explicit spawn point
     * ({@link #setRangeSpawn}) if one is set, otherwise a safe spot at the middle of the range
     * area. No-op if neither is available. Also equips their classloadout, if any (see
     * {@link ClassLoadoutCompat}) — every call site here is a direct teleport of an already-alive
     * player (join, respawn-into-range, periodic/manual reset), none of which fire classloadout's
     * own on-death-respawn auto-equip hook, same reasoning as {@link ConquestManager#teleportToSpawns}.
     */
    void teleportIntoRange(ServerPlayer player) {
        ResourceKey<Level> dim;
        BlockPos target;
        if (rangeSpawnDim != null && rangeSpawnPos != null) {
            dim = rangeSpawnDim;
            target = rangeSpawnPos;
        } else {
            BlockPos min = getRangeMin();
            BlockPos max = getRangeMax();
            if (rangeDim == null || min == null || max == null) {
                return;
            }
            dim = rangeDim;
            target = new BlockPos((min.getX() + max.getX()) / 2, max.getY(), (min.getZ() + max.getZ()) / 2);
        }
        ServerLevel level = player.server.getLevel(dim);
        if (level == null) {
            return;
        }
        BlockPos safe = TeleportHelper.findSafeSpot(level, target);
        player.teleportTo(level, safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5,
                Set.of(), player.getYRot(), player.getXRot());
        ClassLoadoutCompat.equip(player);
    }

    /**
     * Once per second, unconditionally (independent of round state — see {@link ConquestManager#tickSecond}):
     * counts down to the next automatic range reset, and separately to any pending manual reset
     * from {@link #resetRangeNow}. Self-heals a missing snapshot (e.g. after a server restart,
     * since it isn't persisted) by capturing one from the area's current state instead of
     * restoring anything, so resets keep working without an admin re-running
     * {@code /conquest range set}. No-op if no range area is set.
     */
    void tickRange(MinecraftServer server) {
        if (rangeDim == null || rangePos1 == null || rangePos2 == null) {
            return;
        }
        if (rangeSnapshot == null) {
            captureRangeSnapshot(server);
            rangeResetSecondsRemaining = Config.RANGE_RESET_INTERVAL_SECONDS.get();
            pendingRangeResetSeconds = 0;
            return;
        }
        if (pendingRangeResetSeconds > 0 && --pendingRangeResetSeconds <= 0) {
            restoreRangeSnapshot(server);
            rangeResetSecondsRemaining = Config.RANGE_RESET_INTERVAL_SECONDS.get();
            return;
        }
        if (--rangeResetSecondsRemaining <= 0) {
            restoreRangeSnapshot(server);
            rangeResetSecondsRemaining = Config.RANGE_RESET_INTERVAL_SECONDS.get();
        }
    }

    void load(CompoundTag tag) {
        if (tag.contains("RangeDim")) {
            rangeDim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("RangeDim")));
            if (tag.contains("RangePos1")) {
                rangePos1 = NbtUtils.readBlockPos(tag, "RangePos1").orElse(null);
            }
            if (tag.contains("RangePos2")) {
                rangePos2 = NbtUtils.readBlockPos(tag, "RangePos2").orElse(null);
            }
        }
        if (tag.contains("RangeSpawnDim")) {
            rangeSpawnDim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("RangeSpawnDim")));
            rangeSpawnPos = NbtUtils.readBlockPos(tag, "RangeSpawnPos").orElse(null);
        }
    }

    void save(CompoundTag tag) {
        if (rangeDim != null) {
            tag.putString("RangeDim", rangeDim.location().toString());
            if (rangePos1 != null) {
                tag.put("RangePos1", NbtUtils.writeBlockPos(rangePos1));
            }
            if (rangePos2 != null) {
                tag.put("RangePos2", NbtUtils.writeBlockPos(rangePos2));
            }
        }
        if (rangeSpawnDim != null && rangeSpawnPos != null) {
            tag.putString("RangeSpawnDim", rangeSpawnDim.location().toString());
            tag.put("RangeSpawnPos", NbtUtils.writeBlockPos(rangeSpawnPos));
        }
    }
}
