package uk.iwaservice.squadtpconquest.item;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import uk.iwaservice.squadtpconquest.conquest.ConquestManager;
import uk.iwaservice.squadtpconquest.conquest.ZoneSelection;

/**
 * Admin selection tool, WorldEdit-wand-style: left-click a block to set corner 1 (handled by
 * {@link uk.iwaservice.squadtpconquest.ZoneWandEvents}, since {@link Item} has no left-click
 * hook of its own), right-click a block ({@link #useOn}) to set corner 2. The selection itself
 * lives in {@link ZoneSelection}, not on this item, so it's unaffected by which wand (or how
 * many) a player is holding. Sneak + right-click (block or air) opens the area menu instead.
 */
public class ZoneWandItem extends Item {
    public ZoneWandItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        if (context.isSecondaryUseActive()) {
            openAreaMenu(context.getPlayer());
            return InteractionResult.SUCCESS;
        }
        if (context.getLevel().isClientSide() || !(context.getPlayer() instanceof ServerPlayer player)) {
            return InteractionResult.SUCCESS;
        }
        ZoneSelection.setCorner2(player, context.getClickedPos());
        return InteractionResult.SUCCESS;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        if (!player.isSecondaryUseActive()) {
            return super.use(level, player, hand);
        }
        openAreaMenu(player);
        return InteractionResultHolder.sidedSuccess(player.getItemInHand(hand), level.isClientSide());
    }

    /** Server side only; a no-op on the client. */
    private static void openAreaMenu(Player player) {
        if (player instanceof ServerPlayer serverPlayer) {
            ConquestManager.get(serverPlayer.server).openAreaMenu(serverPlayer);
        }
    }
}
