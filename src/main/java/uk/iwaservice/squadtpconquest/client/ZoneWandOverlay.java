package uk.iwaservice.squadtpconquest.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import uk.iwaservice.squadtpconquest.ModRegistry;
import uk.iwaservice.squadtpconquest.SquadTpConquest;
import uk.iwaservice.squadtpconquest.network.AdminInfoPacket;

/** Outlines the zone wand's selection in yellow while the wand is held. */
@Mod.EventBusSubscriber(modid = SquadTpConquest.MODID, value = Dist.CLIENT)
public final class ZoneWandOverlay {

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || mc.player == null
                || !mc.player.isHolding(ModRegistry.ZONE_WAND.get())) {
            return;
        }
        AdminInfoPacket info = ConquestClientData.getAdminInfo();
        BlockPos a = info.corner1() != null ? info.corner1() : info.corner2();
        BlockPos b = info.corner2() != null ? info.corner2() : a;
        if (a == null) {
            return;
        }
        Vec3 cam = event.getCamera().getPosition();
        PoseStack pose = event.getPoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        LevelRenderer.renderLineBox(pose, buffers.getBuffer(RenderType.lines()),
                Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()),
                Math.max(a.getX(), b.getX()) + 1, Math.max(a.getY(), b.getY()) + 1, Math.max(a.getZ(), b.getZ()) + 1,
                1.0f, 1.0f, 0.0f, 1.0f);
        pose.popPose();
        buffers.endBatch(RenderType.lines());
    }

    private ZoneWandOverlay() {}
}
