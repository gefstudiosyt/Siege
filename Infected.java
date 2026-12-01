package dev.nightsiege;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Apocalypse mode zombie behaviour: hunting, corpses, the Nemesis and underground nests. */
public final class Infected {
    static final String NEMESIS_TAG = "nightsiege_nemesis";
    private static final String[] NAMES = {"Gravejaw", "Old Rot", "The Collector", "Mother's Son",
            "Redhand", "The Patient One", "Skinner", "Hollow Jack"};

    /** What the horde knows about one player. Not saved. */
    private static final class Memory {
        Vec3 lastSeen;
        long seenAt;
        final LinkedList<Vec3> trail = new LinkedList<>();
        final Map<BlockPos, Integer> doors = new HashMap<>();
    }

    private static final Map<UUID, Memory> MEMORY = new HashMap<>();
    private static int seconds;

    public static void register() {
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> MEMORY.clear());
        // Breaking a corpse or a nest removes it without drops.
        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
            if (!(player instanceof ServerPlayer serverPlayer) || world != serverPlayer.server.overworld()) {
                return true;
            }
            HordeState s = HordeState.get(serverPlayer.server);
            if (s.corpses.contains(pos.asLong())) {
                s.corpses.remove(pos.asLong());
                s.setDirty();
                serverPlayer.serverLevel().removeBlock(pos, false);
                serverPlayer.giveExperiencePoints(1);
                return false;
            }
            if (s.nestPos != 0 && s.nestPos == pos.asLong()) {
                serverPlayer.serverLevel().removeBlock(pos, false);
                destroyNest(serverPlayer.server, s);
                return false;
            }
            return true;
        });
        // Flint and steel or a fire charge burns a corpse.
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!(player instanceof ServerPlayer serverPlayer) || world != serverPlayer.server.overworld()) {
                return InteractionResult.PASS;
            }
            ItemStack held = player.getItemInHand(hand);
            if (!held.is(Items.FLINT_AND_STEEL) && !held.is(Items.FIRE_CHARGE)) return InteractionResult.PASS;
            HordeState s = HordeState.get(serverPlayer.server);
            BlockPos pos = hit.getBlockPos();
            if (!s.corpses.contains(pos.asLong())) return InteractionResult.PASS;
            s.corpses.remove(pos.asLong());
            s.setDirty();
            ServerLevel level = serverPlayer.serverLevel();
            level.removeBlock(pos, false);
            level.sendParticles(ParticleTypes.FLAME, pos.getX() + 0.5, pos.getY() + 0.3, pos.getZ() + 0.5,
                    30, 0.3, 0.2, 0.3, 0.02);
            level.playSound(null, pos, SoundEvents.FIRECHARGE_USE, SoundSource.BLOCKS, 1f, 1f);
            serverPlayer.giveExperiencePoints(3);
            return InteractionResult.SUCCESS;
        });
    }

    // ---- Hunting ----

    /** Returns true if the zombie is searching, so it must not simply be pointed at the player. */
    static boolean hunt(ServerLevel level, HordeState s, Mob mob, ServerPlayer target) {
        if (!s.apocalypse || !Config.get().smartZombies || !(mob instanceof Zombie)) return false;
        if (target.isCreative() || target.isSpectator()) return false;
        Memory m = MEMORY.computeIfAbsent(target.getUUID(), id -> new Memory());
        long now = level.getGameTime();
        double distance = mob.distanceTo(target);
        if (distance < 4 || (distance < 32 && mob.hasLineOfSight(target)) || (distance < 16 && target.isSprinting())) {
            m.lastSeen = target.position();
            m.seenAt = now;
            return false;
        }
        // Never seen yet, or hidden for a minute: they follow the scent, so a horde cannot stall.
        if (m.lastSeen == null || now - m.seenAt > 1200 || now < m.seenAt) return false;

        if (mob.getTarget() == target) mob.setTarget(null);
        Vec3 goal = null;
        // Footprints: step to the next, newer one.
        for (int i = m.trail.size() - 2; i >= 0; i--) {
            if (m.trail.get(i).distanceTo(mob.position()) < 6) {
                goal = m.trail.get(i + 1);
                break;
            }
        }
        // One zombie in four waits at the door the player uses most.
        if (Math.floorMod(mob.getUUID().hashCode(), 4) == 1) {
            BlockPos door = null;
            int uses = 2;
            for (Map.Entry<BlockPos, Integer> e : m.doors.entrySet()) {
                if (e.getValue() > uses) {
                    uses = e.getValue();
                    door = e.getKey();
                }
            }
            if (door != null) goal = Vec3.atBottomCenterOf(door);
        }
        if (goal == null) {
            goal = m.lastSeen;
            // Arrived: poke around nearby.
            if (mob.position().distanceTo(goal) < 5) {
                goal = goal.add(level.getRandom().nextInt(17) - 8, 0, level.getRandom().nextInt(17) - 8);
            }
        }
        if (mob.getNavigation().isDone() || seconds % 3 == 0) {
            mob.getNavigation().moveTo(goal.x, goal.y, goal.z, 1.0);
        }
        return true;
    }

    // ---- Once a second ----

    static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        seconds++;
        if (!s.apocalypse || players.isEmpty()) return;
        ServerLevel level = server.overworld();
        if (Config.get().smartZombies) footprints(level, players);
        if (Config.get().corpses) feed(level, s);
        if (Config.get().nests) nests(server, s, players);
    }

    private static void footprints(ServerLevel level, List<ServerPlayer> players) {
        for (ServerPlayer p : players) {
            Memory m = MEMORY.computeIfAbsent(p.getUUID(), id -> new Memory());
            BlockPos at = p.blockPosition();
            if (level.getBlockState(at).getBlock() instanceof DoorBlock) m.doors.merge(at, 1, Integer::sum);
            // Sneaking leaves no tracks.
            if (seconds % 2 != 0 || p.isShiftKeyDown()) continue;
            m.trail.addLast(p.position());
            while (m.trail.size() > 30) m.trail.removeFirst();
        }
    }

    // ---- Corpses ----

    public static void onDeath(LivingEntity entity, net.minecraft.world.damagesource.DamageSource source) {
        MinecraftServer server = entity.getServer();
        if (server == null) return;
        HordeState s = HordeState.get(server);
        if (entity instanceof ServerPlayer player) {
            if (s.apocalypse && Config.get().nemesis && source.getEntity() instanceof Mob killer
                    && killer.getTags().contains(HordeManager.TAG)) {
                nemesisKilled(server, s, player, killer);
            }
            return;
        }
        if (entity.getTags().contains(NEMESIS_TAG)) nemesisSlain(server, s, source);
        if (!s.apocalypse || !Config.get().corpses || !(entity instanceof Zombie)
                || !entity.getTags().contains(HordeManager.TAG)) return;
        ServerLevel level = server.overworld();
        if (entity.level() != level || level.getRandom().nextFloat() >= 0.35f) return;
        BlockPos pos = entity.blockPosition();
        if (!free(level, pos)) return;
        level.setBlock(pos, Blocks.ZOMBIE_HEAD.defaultBlockState(), 3);
        s.corpses.add(pos.asLong());
        while (s.corpses.size() > 40) {
            BlockPos old = BlockPos.of(s.corpses.remove(0));
            if (level.hasChunkAt(old) && level.getBlockState(old).is(Blocks.ZOMBIE_HEAD)) {
                level.removeBlock(old, false);
            }
        }
        s.setDirty();
    }

    private static boolean free(ServerLevel level, BlockPos pos) {
        return level.getBlockState(pos).canBeReplaced() && level.getFluidState(pos).isEmpty()
                && level.getBlockState(pos.below()).blocksMotion();
    }

    /** Some zombies walk to corpses, eat them and grow stronger. */
    private static void feed(ServerLevel level, HordeState s) {
        for (Long packed : new ArrayList<>(s.corpses)) {
            BlockPos pos = BlockPos.of(packed);
            if (!level.hasChunkAt(pos)) continue;
            if (!level.getBlockState(pos).is(Blocks.ZOMBIE_HEAD)) {
                s.corpses.remove(packed);
                s.setDirty();
                continue;
            }
            Vec3 spot = Vec3.atBottomCenterOf(pos);
            for (Mob mob : level.getEntitiesOfClass(Mob.class, new AABB(pos).inflate(10),
                    z -> z.isAlive() && z instanceof Zombie && z.getTags().contains(HordeManager.TAG))) {
                // About one zombie in three eats the dead, up to three times.
                if (Math.floorMod(mob.getUUID().hashCode(), 3) != 0 || mob.getTags().contains("nightsiege_fed3")) {
                    continue;
                }
                double distance = mob.position().distanceTo(spot);
                if (distance < 2.2) {
                    level.removeBlock(pos, false);
                    s.corpses.remove(packed);
                    s.setDirty();
                    evolve(level, mob);
                    break;
                }
                if (mob.getTarget() == null || distance < 6) {
                    mob.getNavigation().moveTo(spot.x, spot.y, spot.z, 1.0);
                }
            }
        }
    }

    private static void evolve(ServerLevel level, Mob mob) {
        int stage = mob.getTags().contains("nightsiege_fed2") ? 3 : mob.getTags().contains("nightsiege_fed1") ? 2 : 1;
        mob.addTag("nightsiege_fed" + stage);
        multiply(mob.getAttribute(Attributes.MAX_HEALTH), 1.5);
        multiply(mob.getAttribute(Attributes.ATTACK_DAMAGE), 1.25);
        AttributeInstance size = mob.getAttribute(Attributes.SCALE);
        if (size != null) size.setBaseValue(size.getBaseValue() + 0.15);
        mob.setHealth(mob.getMaxHealth());
        mob.setCustomName(Component.literal("Gorged Zombie " + stage));
        level.playSound(null, mob.blockPosition(), SoundEvents.ZOMBIE_INFECT, SoundSource.HOSTILE, 2f, 0.7f);
        level.sendParticles(ParticleTypes.ANGRY_VILLAGER, mob.getX(), mob.getY(1.0), mob.getZ(),
                8, 0.4, 0.2, 0.4, 0);
    }

    private static void multiply(AttributeInstance attribute, double factor) {
        if (attribute != null) attribute.setBaseValue(attribute.getBaseValue() * factor);
    }

    // ---- Nemesis ----

    static void createNemesis(MinecraftServer server, HordeState s) {
        s.nemesisName = NAMES[server.overworld().getRandom().nextInt(NAMES.length)];
        s.nemesisRank = 1;
        s.setDirty();
    }

    private static void nemesisKilled(MinecraftServer server, HordeState s, ServerPlayer player, Mob killer) {
        if (s.nemesisRank == 0) {
            createNemesis(server, s);
            broadcast(server, "A zombie that killed " + player.getName().getString() + " now has a name: "
                    + s.nemesisName + ". It will be back.");
        } else if (killer.getTags().contains(NEMESIS_TAG)) {
            s.nemesisRank = Math.min(5, s.nemesisRank + 1);
            s.setDirty();
            broadcast(server, s.nemesisName + " grows stronger (rank " + s.nemesisRank + ").");
        }
    }

    /** Applied when the Nemesis spawns. */
    static void empower(Mob mob, HordeState s) {
        int extra = Math.max(0, s.nemesisRank - 1);
        multiply(mob.getAttribute(Attributes.MAX_HEALTH), 1 + 0.4 * extra);
        multiply(mob.getAttribute(Attributes.ATTACK_DAMAGE), 1 + 0.2 * extra);
        multiply(mob.getAttribute(Attributes.MOVEMENT_SPEED), 1 + 0.05 * extra);
        if (s.nemesisRank >= 2) mob.addTag("nightsiege_mut_regenerator");
        mob.setCustomName(Component.literal(s.nemesisName + " (rank " + s.nemesisRank + ")"));
        mob.setCustomNameVisible(true);
    }

    /** Below rank 3 a badly hurt Nemesis escapes. Returns true if it left. */
    static boolean escape(ServerLevel level, HordeState s, Mob mob) {
        if (s.nemesisRank >= 3 || !mob.getTags().contains(NEMESIS_TAG)
                || mob.getHealth() > mob.getMaxHealth() * 0.25f) return false;
        s.nemesisRank++;
        s.setDirty();
        level.sendParticles(ParticleTypes.LARGE_SMOKE, mob.getX(), mob.getY(0.5), mob.getZ(),
                40, 0.5, 0.8, 0.5, 0.02);
        broadcast(level.getServer(), s.nemesisName + " escaped. It will return stronger.");
        mob.discard();
        return true;
    }

    private static void nemesisSlain(MinecraftServer server, HordeState s,
                                     net.minecraft.world.damagesource.DamageSource source) {
        if (s.nemesisRank == 0) return;
        broadcast(server, s.nemesisName + " is dead.");
        if (source.getEntity() instanceof ServerPlayer killer) {
            HordeManager.Supply.give(killer, Items.DIAMOND, 2 + 2 * s.nemesisRank, s.supplyMode);
            HordeManager.Supply.give(killer, Items.GOLDEN_APPLE, s.nemesisRank, s.supplyMode);
        }
        s.nemesisRank = 0;
        s.nemesisName = "";
        s.setDirty();
    }

    // ---- Underground nests ----

    private static void nests(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        ServerLevel level = server.overworld();
        int day = HordeManager.currentDay(server);
        if (s.nestPos == 0) {
            long time = level.getDayTime() % 24000L;
            if (day < 5 || day < s.lastNestDay + 4 || time < 1000 || time > 12000 || seconds % 30 != 0) return;
            dig(server, s, players);
            return;
        }
        BlockPos nest = BlockPos.of(s.nestPos);
        if (!level.hasChunkAt(nest)) return;
        if (!level.getBlockState(nest).is(Blocks.SCULK_CATALYST)) {
            destroyNest(server, s);
            return;
        }
        // A clue for players who are close.
        if (seconds % 4 == 0) {
            level.sendParticles(ParticleTypes.SOUL, nest.getX() + 0.5, nest.getY() + 1.2, nest.getZ() + 0.5,
                    6, 0.5, 0.4, 0.5, 0.02);
        }
    }

    /** Places a tunnel entrance 18 to 30 blocks from the base, or from a player. */
    private static BlockPos dig(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        ServerLevel level = server.overworld();
        BlockPos anchor = s.baseLevel > 0 ? BlockPos.of(s.basePos)
                : players.get(level.getRandom().nextInt(players.size())).blockPosition();
        if (!level.hasChunkAt(anchor)) return null;
        for (int attempt = 0; attempt < 32; attempt++) {
            double angle = level.getRandom().nextDouble() * Math.PI * 2;
            double distance = 18 + level.getRandom().nextDouble() * 12;
            int x = (int) Math.floor(anchor.getX() + Math.cos(angle) * distance);
            int z = (int) Math.floor(anchor.getZ() + Math.sin(angle) * distance);
            if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
            BlockPos ground = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1, z);
            if (!natural(level.getBlockState(ground))) continue;
            level.setBlock(ground, Blocks.SCULK_CATALYST.defaultBlockState(), 3);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos around = ground.offset(dx, 0, dz);
                    if ((dx != 0 || dz != 0) && natural(level.getBlockState(around))) {
                        level.setBlock(around, Blocks.COARSE_DIRT.defaultBlockState(), 3);
                    }
                }
            }
            s.nestPos = ground.asLong();
            s.nestDay = HordeManager.currentDay(server);
            s.lastNestDay = s.nestDay;
            s.setDirty();
            int ox = x - anchor.getX(), oz = z - anchor.getZ();
            String side = Math.abs(oz) >= Math.abs(ox) ? (oz < 0 ? "north" : "south") : (ox < 0 ? "west" : "east");
            broadcast(server, "You hear digging to the " + side + ". Find the tunnel entrance and break it.");
            return ground;
        }
        return null;
    }

    private static boolean natural(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(BlockTags.BASE_STONE_OVERWORLD);
    }

    private static void destroyNest(MinecraftServer server, HordeState s) {
        s.nestPos = 0;
        s.lastNestDay = HordeManager.currentDay(server);
        s.setDirty();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            HordeManager.Supply.give(p, Items.IRON_INGOT, 6, s.supplyMode);
            HordeManager.Supply.give(p, Items.GOLDEN_APPLE, 1, s.supplyMode);
        }
        broadcast(server, "The underground nest has been destroyed!");
    }

    /** For testing: a nest that is ready to send zombies at once. */
    public static String testNest(ServerPlayer player) {
        HordeState s = HordeState.get(player.server);
        if (!s.apocalypse) return "Turn on Apocalypse mode first.";
        if (s.nestPos != 0) {
            BlockPos at = BlockPos.of(s.nestPos);
            return "There is already a nest at " + at.getX() + " " + at.getY() + " " + at.getZ();
        }
        BlockPos at = dig(player.server, s, List.of(player));
        if (at == null) return "No natural ground nearby for a nest.";
        s.nestDay -= 2;
        s.setDirty();
        return "Test nest at " + at.getX() + " " + at.getY() + " " + at.getZ();
    }

    /** A nest older than two days sends zombies up during hordes. */
    static boolean nestReady(MinecraftServer server, HordeState s) {
        return s.apocalypse && Config.get().nests && s.nestPos != 0
                && HordeManager.currentDay(server) >= s.nestDay + 2;
    }

    private static void broadcast(MinecraftServer server, String text) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) p.sendSystemMessage(Component.literal(text));
    }
}
