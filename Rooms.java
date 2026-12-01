package dev.nightsiege;

import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.List;
import java.util.Locale;

/** Apocalypse mode: rooms you build yourself, each marked by a station block that gives a bonus. */
public final class Rooms {
    private static final int COST = 8;
    private static final int MAX_ARROWS = 256;
    private static final int MAX_PRISONERS = 4;
    private static int seconds;

    public enum Room {
        COMMAND("Command Room", Blocks.CARTOGRAPHY_TABLE, "Hordes are announced twice as early, with intel."),
        MEDICAL("Medical Room", Blocks.BREWING_STAND, "Fast healing next to the station."),
        ARMORY("Armory", Blocks.FLETCHING_TABLE, "Stores arrows after each wave. Right-click to collect."),
        WORKSHOP("Workshop", Blocks.GRINDSTONE, "Right-click with a damaged item: 2 iron repairs half of it."),
        KITCHEN("Kitchen", Blocks.SMOKER, "Slowly restores hunger next to the station."),
        GENERATOR("Generator Room", Blocks.BLAST_FURNACE, "Stronger turrets, and power during blackouts."),
        LABORATORY("Laboratory", Blocks.LECTERN, "Samples from mutants make later mutants weaker."),
        BARRACKS("Barracks", Blocks.LOOM, "An extra golem defends the base during hordes."),
        PRISON("Prison", Blocks.IRON_BARS, "Use a lead on a badly hurt zombie to capture it for research."),
        RADIO("Radio Room", Blocks.NOTE_BLOCK, "Right-click the radio to find missions.");

        public final String label, text;
        final Block station;

        Room(String label, Block station, String text) {
            this.label = label;
            this.station = station;
            this.text = text;
        }

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    static boolean has(HordeState s, Room room) {
        return s.apocalypse && s.baseMode && s.baseLevel > 0 && s.rooms[room.ordinal()] != 0;
    }

    private static Room at(HordeState s, BlockPos pos) {
        for (Room r : Room.values()) {
            if (s.rooms[r.ordinal()] != 0 && s.rooms[r.ordinal()] == pos.asLong()) return r;
        }
        return null;
    }

    /** Places the station in front of the player, inside a room they built. */
    public static String build(ServerPlayer player, String name) {
        HordeState s = HordeState.get(player.server);
        if (!s.apocalypse) return "Rooms need Apocalypse mode.";
        if (!s.baseMode || s.baseLevel == 0) return "Turn base mode on and place a base first.";
        Room room = null;
        for (Room r : Room.values()) if (r.id().equals(name)) room = r;
        if (room == null) return "Unknown room.";
        if (s.rooms[room.ordinal()] != 0) return "You already have a " + room.label + ". Break its station to move it.";
        ServerLevel level = player.server.overworld();
        BlockPos pos = player.blockPosition().relative(player.getDirection());
        if (player.serverLevel() != level || !pos.closerThan(BlockPos.of(s.basePos), 32)) {
            return "Rooms must be within 32 blocks of your base.";
        }
        if (level.canSeeSky(pos)) return "A room needs a roof. Build one, then stand inside.";
        if (!level.getBlockState(pos).canBeReplaced() || !level.getFluidState(pos).isEmpty()
                || !level.getBlockState(pos.below()).blocksMotion()) {
            return "Face an empty spot on the floor.";
        }
        if (!s.supplyMode && !pay(player, Items.IRON_INGOT, COST)) {
            return "A room needs " + COST + " iron ingots.";
        }
        level.setBlock(pos, room.station.defaultBlockState(), 3);
        s.rooms[room.ordinal()] = pos.asLong();
        s.setDirty();
        return room.label + " ready. " + room.text;
    }

    /** Takes the items only if the player has them all. */
    private static boolean pay(ServerPlayer player, net.minecraft.world.item.Item item, int amount) {
        Inventory inventory = player.getInventory();
        int found = 0;
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).is(item)) found += inventory.getItem(i).getCount();
        }
        if (found < amount) return false;
        for (int i = 0; i < inventory.getContainerSize() && amount > 0; i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.is(item)) continue;
            int used = Math.min(amount, stack.getCount());
            stack.shrink(used);
            amount -= used;
        }
        return true;
    }

    public static void register() {
        // Breaking a station removes the room, without drops.
        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
            if (!(player instanceof ServerPlayer p) || world != p.server.overworld()) return true;
            HordeState s = HordeState.get(p.server);
            Room room = at(s, pos);
            if (room == null || !state.is(room.station)) return true;
            s.rooms[room.ordinal()] = 0;
            s.setDirty();
            p.serverLevel().removeBlock(pos, false);
            p.sendSystemMessage(Component.literal("[Night Siege] " + room.label + " removed."));
            return false;
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!(player instanceof ServerPlayer p) || hand != InteractionHand.MAIN_HAND
                    || player.isShiftKeyDown() || world != p.server.overworld()) {
                return InteractionResult.PASS;
            }
            HordeState s = HordeState.get(p.server);
            Room room = at(s, hit.getBlockPos());
            if (room == null || !has(s, room)) return InteractionResult.PASS;
            use(p, s, room);
            return InteractionResult.SUCCESS;
        });
        // A lead captures a badly hurt horde zombie if the prison has space.
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (!(player instanceof ServerPlayer p) || !(entity instanceof Zombie zombie)
                    || !player.getItemInHand(hand).is(Items.LEAD)
                    || !zombie.getTags().contains(HordeManager.TAG)) {
                return InteractionResult.PASS;
            }
            HordeState s = HordeState.get(p.server);
            if (!has(s, Room.PRISON)) return InteractionResult.PASS;
            String problem = zombie.getTags().contains(Infected.NEMESIS_TAG) ? "The Nemesis cannot be held."
                    : zombie.getMaxHealth() > 100 ? "It is too strong to hold."
                    : zombie.getHealth() > zombie.getMaxHealth() * 0.35f ? "Hurt it more first."
                    : s.prisoners >= MAX_PRISONERS ? "The prison is full." : null;
            if (problem != null) {
                p.displayClientMessage(Component.literal(problem), true);
                return InteractionResult.SUCCESS;
            }
            player.getItemInHand(hand).shrink(1);
            s.prisoners++;
            s.setDirty();
            zombie.discard();
            p.sendSystemMessage(Component.literal("[Night Siege] Captured. Prisoners: " + s.prisoners
                    + "/" + MAX_PRISONERS));
            return InteractionResult.SUCCESS;
        });
    }

    private static void use(ServerPlayer p, HordeState s, Room room) {
        String message = room.label + ": " + room.text;
        switch (room) {
            case ARMORY -> {
                int amount = Math.min(64, s.armoryArrows);
                if (amount == 0) message = "The armory is empty. Win a wave to restock it.";
                else {
                    s.armoryArrows -= amount;
                    HordeManager.Supply.give(p, Items.ARROW, amount, s.supplyMode);
                    message = "Took " + amount + " arrows. " + s.armoryArrows + " left.";
                }
            }
            case WORKSHOP -> {
                ItemStack held = p.getMainHandItem();
                if (held.isDamageableItem() && held.getDamageValue() > 0) {
                    if (s.supplyMode || pay(p, Items.IRON_INGOT, 2)) {
                        held.setDamageValue(Math.max(0, held.getDamageValue() - held.getMaxDamage() / 2));
                        p.playNotifySound(SoundEvents.ANVIL_USE, SoundSource.BLOCKS, 1f, 1f);
                        message = "Repaired.";
                    } else message = "Repairing needs 2 iron ingots.";
                }
            }
            case LABORATORY -> message = "Research level " + level(s) + "/3. Samples: " + s.samples
                    + ". Mutants have " + (level(s) * 10) + "% less health.";
            case PRISON -> message = "Prisoners: " + s.prisoners + "/" + MAX_PRISONERS
                    + ". Each gives one sample a day. Use a lead on a hurt zombie.";
            case RADIO -> {
                int day = HordeManager.currentDay(p.server);
                if (!Config.get().radioMissions) message = "Radio missions are off in the config file.";
                else if (s.mission != 0) message = Missions.status(p.server);
                else if (HordeManager.busy(p.server)) message = "Only static. A horde is jamming the signal.";
                else if (day <= s.lastMissionDay) message = "Only static. Try again tomorrow.";
                else {
                    s.lastMissionDay = day;
                    Missions.offer(p.server);
                    message = "You picked up a signal!";
                }
                p.playNotifySound(SoundEvents.BELL_BLOCK, SoundSource.BLOCKS, 1f, 1.8f);
            }
            default -> {
            }
        }
        s.setDirty();
        p.sendSystemMessage(Component.literal("[Night Siege] " + message));
    }

    /** One research level for every ten samples, up to three. */
    static int level(HordeState s) {
        return Math.min(3, s.samples / 10);
    }

    /** Runs once a second. */
    static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        seconds++;
        if (!s.apocalypse || !s.baseMode || s.baseLevel == 0) return;
        ServerLevel level = server.overworld();
        for (Room room : Room.values()) {
            long packed = s.rooms[room.ordinal()];
            if (packed == 0) continue;
            BlockPos pos = BlockPos.of(packed);
            if (!level.hasChunkAt(pos)) continue;
            if (!level.getBlockState(pos).is(room.station)) {
                s.rooms[room.ordinal()] = 0;
                s.setDirty();
                for (ServerPlayer p : players) {
                    p.sendSystemMessage(Component.literal("[Night Siege] Your " + room.label + " was destroyed."));
                }
                continue;
            }
            for (ServerPlayer p : players) {
                if (!p.blockPosition().closerThan(pos, 6)) continue;
                if (room == Room.MEDICAL) {
                    p.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 60, 1, true, false, true));
                }
                if (room == Room.KITCHEN && seconds % 15 == 0 && p.getFoodData().needsFood()) {
                    p.getFoodData().eat(1, 0.5f);
                }
            }
        }
        int day = HordeManager.currentDay(server);
        if (has(s, Room.PRISON) && day > s.prisonDay) {
            s.prisonDay = day;
            s.samples += s.prisoners;
            s.setDirty();
        }
    }

    static void onWaveWon(HordeState s) {
        if (has(s, Room.ARMORY)) s.armoryArrows = Math.min(MAX_ARROWS, s.armoryArrows + 48);
    }

    /** Killing a mutant yields a sample. */
    public static void onDeath(LivingEntity entity, ServerPlayer killer) {
        HordeState s = HordeState.get(killer.server);
        if (!has(s, Room.LABORATORY) || !(entity instanceof Mob)
                || entity.getTags().stream().noneMatch(t -> t.startsWith("nightsiege_mut_"))) return;
        s.samples++;
        s.setDirty();
        killer.displayClientMessage(Component.literal("Mutation sample collected (" + s.samples + ")"), true);
    }
}
