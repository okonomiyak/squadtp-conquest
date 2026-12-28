package uk.iwaservice.squadtpconquest.conquest;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;

/** The vehicle area (乗り物用の戦闘区域): an optional box that is also allowed ground while riding a vehicle. */
public final class VehicleArea {

    @Nullable
    private ResourceKey<Level> dim;
    @Nullable
    private BlockPos pos1;
    @Nullable
    private BlockPos pos2;

    private final ConquestManager manager;

    VehicleArea(ConquestManager manager) {
        this.manager = manager;
    }

    public void set(ServerLevel level, BlockPos first, BlockPos second) {
        dim = level.dimension();
        pos1 = first.immutable();
        pos2 = second.immutable();
        manager.setDirty();
    }

    /** One corner; active once both are set. Dimension switch resets both. */
    public void setCorner(ServerLevel level, boolean corner1, BlockPos pos) {
        if (dim != null && !dim.equals(level.dimension())) {
            pos1 = null;
            pos2 = null;
        }
        dim = level.dimension();
        if (corner1) {
            pos1 = pos.immutable();
        } else {
            pos2 = pos.immutable();
        }
        manager.setDirty();
    }

    /** False if neither corner was set. */
    public boolean remove() {
        if (pos1 == null && pos2 == null) {
            return false;
        }
        dim = null;
        pos1 = null;
        pos2 = null;
        manager.setDirty();
        return true;
    }

    @Nullable
    public ResourceKey<Level> getDim() {
        return dim;
    }

    /** Lower corner of the box; null unless both corners are set. */
    @Nullable
    public BlockPos getMin() {
        return pos1 == null || pos2 == null ? null : new BlockPos(Math.min(pos1.getX(), pos2.getX()),
                Math.min(pos1.getY(), pos2.getY()), Math.min(pos1.getZ(), pos2.getZ()));
    }

    /** Upper corner of the box; null unless both corners are set. */
    @Nullable
    public BlockPos getMax() {
        return pos1 == null || pos2 == null ? null : new BlockPos(Math.max(pos1.getX(), pos2.getX()),
                Math.max(pos1.getY(), pos2.getY()), Math.max(pos1.getZ(), pos2.getZ()));
    }

    boolean contains(ServerPlayer player) {
        BlockPos min = getMin();
        BlockPos max = getMax();
        return min != null && max != null && ConquestManager.isInside(player, dim, min, max);
    }

    /** The area as a preset stores it; null unless fully set. */
    @Nullable
    MapPreset.ZoneBox toPreset() {
        return dim != null && pos1 != null && pos2 != null ? new MapPreset.ZoneBox(dim, pos1, pos2) : null;
    }

    void applyPreset(@Nullable MapPreset.ZoneBox box) {
        dim = box != null ? box.dimension() : null;
        pos1 = box != null ? box.pos1() : null;
        pos2 = box != null ? box.pos2() : null;
    }

    void load(CompoundTag tag) {
        if (tag.contains("VehicleAreaDim")) {
            dim = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(tag.getString("VehicleAreaDim")));
            if (tag.contains("VehicleAreaPos1")) {
                pos1 = NbtUtils.readBlockPos(tag, "VehicleAreaPos1").orElse(null);
            }
            if (tag.contains("VehicleAreaPos2")) {
                pos2 = NbtUtils.readBlockPos(tag, "VehicleAreaPos2").orElse(null);
            }
        }
    }

    void save(CompoundTag tag) {
        if (dim != null) {
            tag.putString("VehicleAreaDim", dim.location().toString());
            if (pos1 != null) {
                tag.put("VehicleAreaPos1", NbtUtils.writeBlockPos(pos1));
            }
            if (pos2 != null) {
                tag.put("VehicleAreaPos2", NbtUtils.writeBlockPos(pos2));
            }
        }
    }
}
