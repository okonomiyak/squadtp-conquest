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
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import uk.iwaservice.squadtpconquest.Config;

import javax.annotation.Nullable;

/** The terrain preservation area, and the snapshot that puts the battlefield back after a round. */
public final class BattleTerrain {

    /**
     * The terrain preservation area (地形保存区域): an optional box that, when both corners are
     * set, overrides the boundary/sector areas as the region the terrain snapshot covers. Has no
     * effect on combat (out-of-bounds, spawns).
     */
    @Nullable
    private ResourceKey<Level> terrainDim;
    @Nullable
    private BlockPos terrainPos1;
    @Nullable
    private BlockPos terrainPos2;

    /**
     * Transient: a whole-region snapshot of the battlefield boundary (see {@link ConquestManager#getBoundaryMin})
     * taken at round start and pasted back at round end, so terrain always resets regardless of
     * what damaged it (not saved to NBT — a round-scoped snapshot has no meaning across restarts).
     * Null whenever no boundary is set, or no round has captured one yet.
     */
    @Nullable
    private StructureTemplate terrainSnapshot;
    @Nullable
    private ResourceKey<Level> terrainSnapshotDim;
    @Nullable
    private BlockPos terrainSnapshotOrigin;
    /** Seconds until a manually-triggered {@code /conquest boundary restore} actually pastes back; 0 = none pending. */
    private int pendingTerrainRestoreSeconds;

    private final ConquestManager manager;

    BattleTerrain(ConquestManager manager) {
        this.manager = manager;
    }

    /** Defines the terrain area as the box between two corners and re-captures the snapshot. */
    public void setTerrain(ServerLevel level, BlockPos pos1, BlockPos pos2) {
        terrainDim = level.dimension();
        terrainPos1 = pos1.immutable();
        terrainPos2 = pos2.immutable();
        manager.setDirty();
        captureTerrainSnapshot(level.getServer());
    }

    /** One corner of the terrain area; active (and snapshotted) once both are set. Dimension switch resets both. */
    public void setTerrainCorner(ServerLevel level, boolean corner1, BlockPos pos) {
        ResourceKey<Level> dim = level.dimension();
        if (terrainDim != null && !terrainDim.equals(dim)) {
            terrainPos1 = null;
            terrainPos2 = null;
        }
        terrainDim = dim;
        if (corner1) {
            terrainPos1 = pos.immutable();
        } else {
            terrainPos2 = pos.immutable();
        }
        manager.setDirty();
        if (terrainPos1 != null && terrainPos2 != null) {
            captureTerrainSnapshot(level.getServer());
        }
    }

    /** Clears the terrain area (snapshot falls back to boundary/sectors, so it is re-captured). False if neither corner was set. */
    public boolean removeTerrain(MinecraftServer server) {
        if (terrainPos1 == null && terrainPos2 == null) {
            return false;
        }
        terrainDim = null;
        terrainPos1 = null;
        terrainPos2 = null;
        manager.setDirty();
        captureTerrainSnapshot(server);
        return true;
    }

    @Nullable
    public ResourceKey<Level> getTerrainDim() {
        return terrainDim;
    }

    /** Lower corner of the terrain area's box; null unless both corners are set. */
    @Nullable
    public BlockPos getTerrainMin() {
        BlockPos[] bounds = terrainBounds();
        return bounds == null ? null : bounds[0];
    }

    /** Upper corner of the terrain area's box; null unless both corners are set. */
    @Nullable
    public BlockPos getTerrainMax() {
        BlockPos[] bounds = terrainBounds();
        return bounds == null ? null : bounds[1];
    }

    boolean hasTerrainArea() {
        return terrainDim != null && terrainPos1 != null && terrainPos2 != null;
    }

    @Nullable
    private BlockPos[] terrainBounds() {
        if (terrainPos1 == null || terrainPos2 == null) {
            return null;
        }
        BlockPos min = new BlockPos(Math.min(terrainPos1.getX(), terrainPos2.getX()), Math.min(terrainPos1.getY(), terrainPos2.getY()), Math.min(terrainPos1.getZ(), terrainPos2.getZ()));
        BlockPos max = new BlockPos(Math.max(terrainPos1.getX(), terrainPos2.getX()), Math.max(terrainPos1.getY(), terrainPos2.getY()), Math.max(terrainPos1.getZ(), terrainPos2.getZ()));
        return new BlockPos[]{min, max};
    }

    /** dim+box the terrain snapshot should cover; see {@link #resolveSnapshotRegion}. */
    private record SnapshotRegion(ResourceKey<Level> dim, BlockPos min, BlockPos max) {}

    /**
     * The terrain area if fully set; else the global battlefield boundary if set; otherwise (breakthrough only) the union of every
     * sector's combat area, so a breakthrough map that skips the global boundary in favor of
     * per-sector areas still gets its terrain snapshotted/restored. Sectors whose combat area is
     * in a different dimension than the first one found are ignored (a snapshot can't span
     * dimensions). Null if none is available.
     */
    @Nullable
    private SnapshotRegion resolveSnapshotRegion() {
        if (hasTerrainArea()) {
            return new SnapshotRegion(terrainDim, getTerrainMin(), getTerrainMax());
        }
        if (manager.getBoundaryDim() != null) {
            BlockPos min = manager.getBoundaryMin();
            BlockPos max = manager.getBoundaryMax();
            if (min != null && max != null) {
                return new SnapshotRegion(manager.getBoundaryDim(), min, max);
            }
        }
        if (manager.getMode() != GameMode.BREAKTHROUGH) {
            return null;
        }
        ResourceKey<Level> dim = null;
        BlockPos min = null;
        BlockPos max = null;
        for (Sector sector : manager.getSectors()) {
            ResourceKey<Level> sectorDim = sector.getCombatAreaDim();
            BlockPos sectorMin = sector.getCombatAreaMin();
            BlockPos sectorMax = sector.getCombatAreaMax();
            if (sectorDim == null || sectorMin == null || sectorMax == null) {
                continue;
            }
            if (dim == null) {
                dim = sectorDim;
            } else if (!dim.equals(sectorDim)) {
                continue;
            }
            min = min == null ? sectorMin : new BlockPos(Math.min(min.getX(), sectorMin.getX()),
                    Math.min(min.getY(), sectorMin.getY()), Math.min(min.getZ(), sectorMin.getZ()));
            max = max == null ? sectorMax : new BlockPos(Math.max(max.getX(), sectorMax.getX()),
                    Math.max(max.getY(), sectorMax.getY()), Math.max(max.getZ(), sectorMax.getZ()));
        }
        return dim == null ? null : new SnapshotRegion(dim, min, max);
    }

    /**
     * Takes a whole-region snapshot of {@link #resolveSnapshotRegion} for later restoration by
     * {@link #restoreTerrainSnapshot}. No-op (leaves {@link #terrainSnapshot} null) if terrain
     * destruction is disabled or no region is available — automatic terrain reset is opt-in via
     * {@code /conquest terrain set} / {@code boundary set} (or, in breakthrough, {@code /conquest sector <n> area}).
     */
    void captureTerrainSnapshot(MinecraftServer server) {
        terrainSnapshot = null;
        terrainSnapshotDim = null;
        terrainSnapshotOrigin = null;
        if (!Config.TERRAIN_DESTRUCTION_ENABLED.get()) {
            return;
        }
        SnapshotRegion region = resolveSnapshotRegion();
        if (region == null) {
            return;
        }
        ServerLevel level = server.getLevel(region.dim());
        if (level == null) {
            return;
        }
        BlockPos min = region.min();
        BlockPos max = region.max();
        Vec3i size = new Vec3i(max.getX() - min.getX() + 1, max.getY() - min.getY() + 1, max.getZ() - min.getZ() + 1);
        StructureTemplate template = new StructureTemplate();
        template.fillFromWorld(level, min, size, false, null);
        terrainSnapshot = template;
        terrainSnapshotDim = region.dim();
        terrainSnapshotOrigin = min.immutable();
    }

    /**
     * Manually schedules the current terrain snapshot to be pasted back, e.g. after
     * {@code /conquest stop} — which, unlike {@link ConquestManager#endRound}, deliberately skips the automatic
     * restore so admins can inspect the damage first. Broadcasts a warning immediately, then
     * actually pastes back {@code terrainRestoreDelaySeconds} later (see {@link ConquestManager#tickSecond}),
     * giving players time to clear the area. Repeatable any number of times (the snapshot isn't
     * consumed — break it, restore it, break it again, as many times as needed for testing); it's
     * only replaced by a fresh one when the boundary (or a sector combat area) is redefined via
     * {@link #setTerrain}/{@link ConquestManager#setBoundary} (and corner variants), not merely by starting another round — so
     * repeated rounds always revert to the same original baseline instead of drifting round to
     * round. Returns false if no snapshot is held (never captured, or no boundary/sector combat
     * area was set to capture from).
     */
    public boolean restoreTerrain(MinecraftServer server) {
        if (terrainSnapshot == null) {
            return false;
        }
        pendingTerrainRestoreSeconds = Config.TERRAIN_RESTORE_DELAY_SECONDS.get();
        if (pendingTerrainRestoreSeconds <= 0) {
            restoreTerrainSnapshot(server);
        } else {
            ConquestManager.broadcast(server, Component.translatable("conquest.msg.terrain_restore_warning", pendingTerrainRestoreSeconds)
                    .withStyle(ChatFormatting.YELLOW));
        }
        return true;
    }

    /** Once per second, unconditionally: pastes back the terrain if a manual restore is pending. */
    void tickPendingTerrainRestore(MinecraftServer server) {
        if (pendingTerrainRestoreSeconds > 0 && --pendingTerrainRestoreSeconds <= 0) {
            restoreTerrainSnapshot(server);
        }
    }

    /** Pastes back the snapshot taken by {@link #captureTerrainSnapshot}, if any, undoing all terrain changes since. */
    void restoreTerrainSnapshot(MinecraftServer server) {
        if (terrainSnapshot == null || terrainSnapshotDim == null || terrainSnapshotOrigin == null) {
            return;
        }
        ServerLevel level = server.getLevel(terrainSnapshotDim);
        if (level != null) {
            terrainSnapshot.placeInWorld(level, terrainSnapshotOrigin, terrainSnapshotOrigin,
                    new StructurePlaceSettings().setIgnoreEntities(true).setKnownShape(true), level.getRandom(), 3);
        }
    }

    /** Takes the snapshot now if none is held. */
    void captureIfMissing(MinecraftServer server) {
        if (terrainSnapshot == null) {
            captureTerrainSnapshot(server);
        }
    }

    /** The terrain area as a preset stores it; null unless fully set. */
    @Nullable
    MapPreset.ZoneBox toPreset() {
        return hasTerrainArea() ? new MapPreset.ZoneBox(terrainDim, terrainPos1, terrainPos2) : null;
    }

    /**
     * Takes over a preset's terrain area and drops the current snapshot: it may no longer even cover
     * this preset's area. The next round start then takes a fresh one ({@link #captureIfMissing})
     * instead of restoring whatever stale region the last preset/session had captured.
     */
    void applyPreset(@Nullable MapPreset.ZoneBox box) {
        terrainDim = box != null ? box.dimension() : null;
        terrainPos1 = box != null ? box.pos1() : null;
        terrainPos2 = box != null ? box.pos2() : null;
        terrainSnapshot = null;
        terrainSnapshotDim = null;
        terrainSnapshotOrigin = null;
    }

    void load(CompoundTag tag) {
        if (tag.contains("TerrainDim")) {
            terrainDim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("TerrainDim")));
            if (tag.contains("TerrainPos1")) {
                terrainPos1 = NbtUtils.readBlockPos(tag, "TerrainPos1").orElse(null);
            }
            if (tag.contains("TerrainPos2")) {
                terrainPos2 = NbtUtils.readBlockPos(tag, "TerrainPos2").orElse(null);
            }
        }
    }

    void save(CompoundTag tag) {
        if (terrainDim != null) {
            tag.putString("TerrainDim", terrainDim.location().toString());
            if (terrainPos1 != null) {
                tag.put("TerrainPos1", NbtUtils.writeBlockPos(terrainPos1));
            }
            if (terrainPos2 != null) {
                tag.put("TerrainPos2", NbtUtils.writeBlockPos(terrainPos2));
            }
        }
    }
}
