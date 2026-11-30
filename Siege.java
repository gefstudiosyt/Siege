package dev.nightsiege;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** Breach alarms, barricades and repairs that cost materials. */
public final class Siege {
    private static long nextAlarm;

    /** Called when a horde mob has broken a block. */
    static void breached(ServerLevel level, BlockPos pos) {
        HordeState s = HordeState.get(level.getServer());
        if (!s.apocalypse || !s.baseMode || s.baseLevel == 0) return;
        BlockPos base = BlockPos.of(s.basePos);
        int dx = pos.getX() - base.getX(), dz = pos.getZ() - base.getZ();
        if (Math.max(Math.abs(dx), Math.abs(dz)) > 14 || Math.abs(pos.getY() - base.getY()) > 10) return;
        s.wallDamage++;
        s.setDirty();
        long now = level.getServer().getTickCount();
        // The tick count restarts when another world is opened.
        if (now < nextAlarm && nextAlarm - now <= 200) return;
        nextAlarm = now + 200;
        String side = Math.abs(dz) >= Math.abs(dx) ? (dz < 0 ? "NORTH" : "SOUTH") : (dx < 0 ? "WEST" : "EAST");
        for (ServerPlayer p : level.players()) {
            p.displayClientMessage(Component.literal("BREACH! The " + side + " side of your base is under attack"), true);
            p.playNotifySound(SoundEvents.BELL_BLOCK, SoundSource.BLOCKS, 2f, 0.8f);
        }
    }

    /** One cobblestone for every two broken blocks. */
    private static int repairCost(HordeState s) {
        return Math.min(128, (s.wallDamage + 1) / 2);
    }

    /** Takes the repair materials. Returns null on success, otherwise what is missing. */
    static String payRepair(ServerPlayer player, HordeState s) {
        if (!s.apocalypse || !Config.get().repairsCostMaterials || s.supplyMode || s.wallDamage == 0) {
            return null;
        }
        int cost = repairCost(s);
        Inventory inventory = player.getInventory();
        int found = 0;
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).is(Items.COBBLESTONE)) found += inventory.getItem(i).getCount();
        }
        if (found < cost) return "Repairing needs " + cost + " cobblestone. You have " + found + ".";
        for (int i = 0; i < inventory.getContainerSize() && cost > 0; i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.is(Items.COBBLESTONE)) continue;
            int used = Math.min(cost, stack.getCount());
            stack.shrink(used);
            cost -= used;
        }
        return null;
    }

    /** A fence ring just outside the walls, with a gap at the entrance. */
    public static String barricade(ServerPlayer player) {
        HordeState s = HordeState.get(player.server);
        if (!s.apocalypse) return "Barricades need Apocalypse mode.";
        if (!s.baseMode || s.baseLevel == 0) return "Turn base mode on and place a base first.";
        if (HordeManager.busy(player.server)) return "You cannot build barricades during a horde.";
        ServerLevel level = player.server.overworld();
        BlockPos base = BlockPos.of(s.basePos);
        if (!level.hasChunkAt(base) || player.serverLevel() != level || !player.blockPosition().closerThan(base, 32)) {
            return "Go closer to your base first.";
        }
        Inventory inventory = player.getInventory();
        boolean free = s.supplyMode;
        int cost = 64;
        if (!free) {
            int found = 0;
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                if (inventory.getItem(i).is(ItemTags.PLANKS)) found += inventory.getItem(i).getCount();
            }
            if (found < cost) return "Barricades need " + cost + " planks. You have " + found + ".";
        }

        int placed = 0;
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                if (Math.max(Math.abs(x), Math.abs(z)) != 8 || (z > 0 && Math.abs(x) <= 1)) continue;
                // Follow uneven ground by one block either way.
                for (int y = -1; y <= 1; y++) {
                    BlockPos pos = base.offset(x, y, z);
                    if (!level.getBlockState(pos).canBeReplaced() || !level.getFluidState(pos).isEmpty()
                            || !level.getBlockState(pos.below()).blocksMotion()) continue;
                    AABB space = new AABB(pos);
                    if (level.players().stream().anyMatch(p -> p.getBoundingBox().intersects(space))) break;
                    BlockState fence = Block.updateFromNeighbourShapes(
                            Blocks.OAK_FENCE.defaultBlockState(), level, pos);
                    level.setBlock(pos, fence, 3);
                    placed++;
                    break;
                }
            }
        }
        if (placed == 0) return "There is no room for new barricades.";
        if (!free) {
            for (int i = 0; i < inventory.getContainerSize() && cost > 0; i++) {
                ItemStack stack = inventory.getItem(i);
                if (!stack.is(ItemTags.PLANKS)) continue;
                int used = Math.min(cost, stack.getCount());
                stack.shrink(used);
                cost -= used;
            }
        }
        return "Barricades built: " + placed + " fences.";
    }
}
