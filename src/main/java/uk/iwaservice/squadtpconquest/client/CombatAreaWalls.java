package uk.iwaservice.squadtpconquest.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import uk.iwaservice.squadtpconquest.SquadTpConquest;
import uk.iwaservice.squadtpconquest.compat.VehicleCompat;
import uk.iwaservice.squadtpconquest.network.ConquestZonesPacket;

import java.util.List;

/**
 * Draws the zone boxes flagged {@code wall} (combat areas and the battlefield boundary) as striped translucent walls: faint from
 * afar, stronger up close. Particles can't do this - vanilla drops them past 32 blocks.
 */
@EventBusSubscriber(modid = SquadTpConquest.MODID, value = Dist.CLIENT)
public final class CombatAreaWalls {

    /** Walls are drawn up to this far from the camera, along the wall and vertically. */
    private static final double RANGE = 16;
    private static final double VERTICAL_RANGE = 16;
    private static final double FADE = 8;
    /** The vehicle area's walls are seen from further off: vehicles are fast. */
    private static final double VEHICLE_RANGE = 64;
    private static final double VEHICLE_VERTICAL_RANGE = 48;
    private static final double VEHICLE_FADE = 32;
    /** From this distance on, the wall is at its faintest. */
    private static final double NEAR = 16;
    private static final double STRIPE = 2;
    /** Keeps the wall off the block faces on the box's border, which would flicker. */
    private static final double INSET = 0.05;

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || mc.level == null
                || !ClientConfig.SHOW_ZONE_PARTICLES.get()) {
            return;
        }
        ResourceLocation dim = mc.level.dimension().location();
        List<ConquestZonesPacket.Box> boxes = ConquestClientData.getZones().boxes().stream()
                .filter(box -> box.wall() && box.dimension().equals(dim)).toList();
        // In a vehicle the vehicle area's walls replace the normal ones; on foot it has none.
        boolean vehicle = mc.player != null && VehicleCompat.isInVehicle(mc.player)
                && boxes.stream().anyMatch(ConquestZonesPacket.Box::vehicle);
        List<ConquestZonesPacket.Box> walls = boxes.stream().filter(box -> box.vehicle() == vehicle).toList();
        double range = vehicle ? VEHICLE_RANGE : RANGE;
        double verticalRange = vehicle ? VEHICLE_VERTICAL_RANGE : VERTICAL_RANGE;
        double fade = vehicle ? VEHICLE_FADE : FADE;
        if (walls.isEmpty()) {
            return;
        }
        Vec3 cam = event.getCamera().getPosition();
        Matrix4f pose = event.getPoseStack().last().pose();
        BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (ConquestZonesPacket.Box box : walls) {
            double x1 = box.min().getX() + INSET - cam.x;
            double x2 = box.max().getX() + 1 - INSET - cam.x;
            double z1 = box.min().getZ() + INSET - cam.z;
            double z2 = box.max().getZ() + 1 - INSET - cam.z;
            float y1 = (float) Math.max(box.min().getY() - cam.y, -verticalRange);
            float y2 = (float) Math.min(box.max().getY() + 1 - cam.y, verticalRange);
            if (y1 >= y2) {
                continue;
            }
            wall(buffer, pose, true, x1, z1, z2, y1, y2, box.rgb(), range, fade);
            wall(buffer, pose, true, x2, z1, z2, y1, y2, box.rgb(), range, fade);
            wall(buffer, pose, false, z1, x1, x2, y1, y2, box.rgb(), range, fade);
            wall(buffer, pose, false, z2, x1, x2, y1, y2, box.rgb(), range, fade);
        }
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        MeshData mesh = buffer.build(); // null when every wall is out of range
        if (mesh != null) {
            BufferUploader.drawWithShader(mesh);
        }
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
    }

    /** One side of a box, camera-relative: the plane x = {@code plane} (or z), running {@code from}..{@code to} along the other axis. */
    private static void wall(BufferBuilder buffer, Matrix4f pose, boolean planeIsX, double plane, double from, double to,
                             float y1, float y2, int rgb, double range, double fade) {
        boolean strong = true;
        for (double a = from; a < to; a += STRIPE, strong = !strong) {
            double b = Math.min(a + STRIPE, to);
            double distance = Math.hypot(plane, (a + b) / 2);
            if (distance >= range) {
                continue;
            }
            double closeness = Math.max(0, 1 - distance / NEAR);
            double fadeOut = Math.min(1, (range - distance) / fade);
            int alpha = (int) (255 * (0.05 + 0.15 * closeness) * fadeOut * (strong ? 1 : 0.5));
            vertex(buffer, pose, planeIsX, plane, a, y1, rgb, alpha);
            vertex(buffer, pose, planeIsX, plane, b, y1, rgb, alpha);
            vertex(buffer, pose, planeIsX, plane, b, y2, rgb, alpha);
            vertex(buffer, pose, planeIsX, plane, a, y2, rgb, alpha);
        }
    }

    private static void vertex(BufferBuilder buffer, Matrix4f pose, boolean planeIsX, double plane, double along, float y,
                               int rgb, int alpha) {
        float x = (float) (planeIsX ? plane : along);
        float z = (float) (planeIsX ? along : plane);
        buffer.addVertex(pose, x, y, z).setColor(rgb >> 16 & 0xFF, rgb >> 8 & 0xFF, rgb & 0xFF, alpha);
    }

    private CombatAreaWalls() {}
}
