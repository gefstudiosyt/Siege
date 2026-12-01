package dev.nightsiege;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Infection mode: the player spreads the infection, turning the Overworld into the Nether,
 * while every mob mutates to stop them.
 */
public final class Infection {
    private static final String MUTATED = "nightsiege_resist";
    private static final String SPAWNED = "nightsiege_defender";
    private static final int MAX_HEARTS = 8;
    private static final int HEART_HEALTH = 200;
    private static final int HEART_COST = 25;
    private static final int MAX_RADIUS = 48;
    private static final int MAX_DEFENDERS = 45;
    private static final String[] MUTATIONS = {"armored", "regenerator", "toxic", "climber"};

    private static final ServerBossEvent BAR = new ServerBossEvent(Component.literal("Infection"),
            BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.NOTCHED_10);
    /** Mutated mobs seen in the last second, for smooth climbing. */
    private static final List<Mob> ACTIVE = new ArrayList<>();
    private static int seconds;
    private static long confirmUntil;

    public static void register() {
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            ACTIVE.clear();
            BAR.removeAllPlayers();
            confirmUntil = 0;
        });
        // Hearts cannot be mined or used.
        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
            if (!(player instanceof ServerPlayer p) || world != p.server.overworld()) return true;
            HordeState s = HordeState.get(p.server);
            if (!s.infection || heartIndex(s, pos) < 0) return true;
            p.displayClientMessage(Component.literal("Your heart must live"), true);
            return false;
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!(player instanceof ServerPlayer p) || world != p.server.overworld()) return InteractionResult.PASS;
            HordeState s = HordeState.get(p.server);
            int index = heartIndex(s, hit.getBlockPos());
            if (!s.infection || index < 0) return InteractionResult.PASS;
            p.displayClientMessage(Component.literal("Infection Heart: " + s.heartHealth[index] + "/"
                    + HEART_HEALTH), true);
            return InteractionResult.SUCCESS;
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            MinecraftServer server = entity.getServer();
            if (server == null) return;
            HordeState s = HordeState.get(server);
            if (!s.infection || s.infectionWon) return;
            if (entity instanceof ServerPlayer) {
                // Dying costs a twentieth of the goal.
                s.infected = Math.max(0, s.infected - goal() / 20);
                s.setDirty();
                broadcast(server, "You fell. The world pushes the infection back.");
            } else if (entity.getTags().contains(MUTATED) && source.getEntity() instanceof ServerPlayer killer) {
                s.essence += entity.getMaxHealth() >= 150 ? 10 : 1;
                s.setDirty();
                killer.displayClientMessage(Component.literal("Essence: " + s.essence), true);
            }
        });
    }

    private static int goal() {
        return Math.max(100, Config.get().infectionGoal);
    }

    static int percent(HordeState s) {
        return (int) Math.min(100, s.infected * 100L / goal());
    }

    private static int heartIndex(HordeState s, BlockPos pos) {
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] != 0 && s.hearts[i] == pos.asLong()) return i;
        }
        return -1;
    }

    private static int heartCount(HordeState s) {
        int count = 0;
        for (long heart : s.hearts) if (heart != 0) count++;
        return count;
    }

    /** Switching on takes two presses, because the terrain changes cannot be undone. */
    public static String toggle(MinecraftServer server) {
        if (HordeManager.busy(server)) return "Wait until the current horde is over.";
        HordeState s = HordeState.get(server);
        if (s.infection) {
            s.infection = false;
            s.setDirty();
            BAR.removeAllPlayers();
            ACTIVE.clear();
            List<Entity> defenders = new ArrayList<>();
            for (Entity e : server.overworld().getAllEntities()) {
                if (e.getTags().contains(SPAWNED)) defenders.add(e);
            }
            defenders.forEach(Entity::discard);
            return "Infection mode OFF. Changed terrain stays changed.";
        }
        long now = server.getTickCount();
        if (now > confirmUntil || confirmUntil - now > 600) {
            confirmUntil = now + 600;
            return "WARNING: Infection mode permanently turns this world's land into Nether blocks. "
                    + "Use a new or spare world! Press it again within 30 seconds to start.";
        }
        confirmUntil = 0;
        s.infection = true;
        s.apocalypse = false;
        s.standStartDay = 0;
        s.mission = 0;
        s.setDirty();
        title(server, "INFECTION");
        broadcast(server, "You are the infection. Plant a heart (menu or /horde heart) and turn this "
                + "world into the Nether. Everything alive will try to stop you.");
        return "Infection mode ON.";
    }

    public static String plant(ServerPlayer player) {
        HordeState s = HordeState.get(player.server);
        if (!s.infection) return "Turn on Infection mode first.";
        if (s.infectionWon) return "This world is already yours.";
        ServerLevel level = player.server.overworld();
        if (player.serverLevel() != level) return "Hearts only grow in the Overworld.";
        BlockPos pos = player.blockPosition().relative(player.getDirection());
        if (!level.getBlockState(pos).canBeReplaced() || !level.getFluidState(pos).isEmpty()
                || !level.getBlockState(pos.below()).blocksMotion()) {
            return "Face an empty spot on the ground.";
        }
        int free = -1;
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] == 0) {
                if (free < 0) free = i;
            } else if (BlockPos.of(s.hearts[i]).closerThan(pos, 48)) {
                return "Too close to another heart. Move at least 48 blocks away.";
            }
        }
        if (free < 0) return "You already have " + MAX_HEARTS + " hearts.";
        int cost = heartCount(s) == 0 ? 0 : HEART_COST;
        if (s.essence < cost) return "A new heart needs " + cost + " essence. Kill mutants to get it.";
        s.essence -= cost;
        level.setBlock(pos, Blocks.RESPAWN_ANCHOR.defaultBlockState(), 3);
        s.hearts[free] = pos.asLong();
        s.heartHealth[free] = HEART_HEALTH;
        s.heartRadius[free] = 4;
        s.setDirty();
        level.playSound(null, pos, SoundEvents.WITHER_SPAWN, SoundSource.BLOCKS, 1f, 0.6f);
        return "Heart planted. Defend it!";
    }

    /** For testing. */
    public static String boost(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        if (!s.infection) return "Turn on Infection mode first.";
        s.infected += goal() / 4;
        s.essence += 25;
        s.setDirty();
        return "Infection is now " + percent(s) + "%.";
    }

    /** Every tick. */
    static void climb() {
        for (Mob mob : ACTIVE) if (mob.isAlive()) Mutations.climb(mob);
    }

    /** Once a second. */
    static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        BAR.removeAllPlayers();
        ACTIVE.clear();
        if (!s.infection || players.isEmpty() || server.overworld().getDifficulty() == Difficulty.PEACEFUL) return;
        ServerLevel level = server.overworld();
        seconds++;
        players.forEach(BAR::addPlayer);
        int percent = percent(s);
        BAR.setName(Component.literal(s.infectionWon ? "THE WORLD IS INFECTED"
                : "Infection " + percent + "%  |  Hearts " + heartCount(s) + "  |  Essence " + s.essence));
        BAR.setProgress(percent / 100f);
        s.setDirty();

        for (ServerPlayer p : players) {
            level.sendParticles(ParticleTypes.CRIMSON_SPORE, p.getX(), p.getY() + 3, p.getZ(),
                    percent, 8, 3, 8, 0);
        }
        if (s.infectionWon) return;
        if (heartCount(s) == 0) return;

        spread(level, s);
        mutate(level, s, players, percent / 25);
        attackHearts(server, level, s);
        if (seconds % Math.max(15, 40 - percent / 4) == 0) {
            ServerPlayer target = players.get(level.getRandom().nextInt(players.size()));
            squad(level, s, target, 3 + percent / 20, percent / 25);
        }
        milestones(server, level, s, players);
    }

    private static void spread(ServerLevel level, HordeState s) {
        RandomSource random = level.getRandom();
        int samples = Math.max(1, Config.get().infectionSpreadPerSecond);
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] == 0) continue;
            BlockPos heart = BlockPos.of(s.hearts[i]);
            if (!level.hasChunkAt(heart)) continue;
            if (seconds % 3 == 0 && s.heartRadius[i] < MAX_RADIUS) s.heartRadius[i]++;
            int radius = s.heartRadius[i];
            for (int n = 0; n < samples; n++) {
                int dx = random.nextInt(radius * 2 + 1) - radius;
                int dz = random.nextInt(radius * 2 + 1) - radius;
                if (dx * dx + dz * dz > radius * radius) continue;
                BlockPos column = heart.offset(dx, 0, dz);
                if (level.hasChunkAt(column) && corrupt(level, column.getX(), column.getZ())) s.infected++;
            }
        }
    }

    /** Turns one column. Returns true the first time its ground changes. Player blocks are left alone. */
    private static boolean corrupt(ServerLevel level, int x, int z) {
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
        for (int y = top; y > top - 24 && y > level.getMinBuildHeight(); y--) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.is(Blocks.CRIMSON_ROOTS)) continue;
            if (state.is(BlockTags.LOGS)) {
                if (!state.is(Blocks.CRIMSON_STEM)) set(level, pos, Blocks.CRIMSON_STEM);
                continue;
            }
            if (state.is(BlockTags.LEAVES)) {
                set(level, pos, Blocks.NETHER_WART_BLOCK);
                continue;
            }
            if (state.is(Blocks.NETHER_WART_BLOCK)) continue;
            if (state.is(Blocks.WATER) || state.is(Blocks.ICE)) {
                set(level, pos, Blocks.MAGMA_BLOCK);
                return true;
            }
            Block ground = null;
            if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM)) {
                ground = Blocks.CRIMSON_NYLIUM;
            } else if (state.is(BlockTags.SAND)) {
                ground = Blocks.SOUL_SAND;
            } else if (state.is(Blocks.GRAVEL)) {
                ground = Blocks.BLACKSTONE;
            } else if (state.is(BlockTags.DIRT) || state.is(BlockTags.BASE_STONE_OVERWORLD)
                    || state.is(BlockTags.TERRACOTTA) || state.is(Blocks.SNOW_BLOCK)) {
                ground = Blocks.NETHERRACK;
            }
            if (ground != null) {
                set(level, pos, ground);
                for (int depth = 1; depth <= 2; depth++) {
                    BlockState below = level.getBlockState(pos.below(depth));
                    if (below.is(BlockTags.DIRT) || below.is(BlockTags.BASE_STONE_OVERWORLD)) {
                        set(level, pos.below(depth), Blocks.NETHERRACK);
                    }
                }
                if (ground == Blocks.CRIMSON_NYLIUM && level.getRandom().nextInt(8) == 0
                        && level.getBlockState(pos.above()).isAir()) {
                    set(level, pos.above(), Blocks.CRIMSON_ROOTS);
                }
                return true;
            }
            // Plants and snow layers wither away.
            if (state.canBeReplaced() || state.is(BlockTags.FLOWERS) || state.is(BlockTags.SAPLINGS)) {
                if (state.getFluidState().isEmpty()) {
                    set(level, pos, Blocks.AIR);
                    continue;
                }
            }
            // Already corrupted, or something built.
            return false;
        }
        return false;
    }

    private static void set(ServerLevel level, BlockPos pos, Block block) {
        level.setBlock(pos, block.defaultBlockState(), 2);
    }

    private static boolean canMutate(Mob mob) {
        if (!(mob instanceof Animal || mob instanceof Enemy) || mob.getMaxHealth() > 150) return false;
        if (mob.getTags().contains(HordeManager.TAG) || mob.hasCustomName()) return false;
        if (mob instanceof TamableAnimal pet && pet.isTame()) return false;
        return !(mob instanceof AbstractHorse horse && horse.isTamed());
    }

    private static void multiply(Mob mob, net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute> type,
                                 double factor) {
        AttributeInstance attribute = mob.getAttribute(type);
        if (attribute != null) attribute.setBaseValue(attribute.getBaseValue() * factor);
    }

    /** Harsher than any horde difficulty, and it grows with the infection. */
    private static void empower(ServerLevel level, Mob mob, int stage) {
        mob.addTag(MUTATED);
        multiply(mob, Attributes.MAX_HEALTH, 3 + 0.75 * stage);
        multiply(mob, Attributes.ATTACK_DAMAGE, 2.5 + 0.5 * stage);
        multiply(mob, Attributes.MOVEMENT_SPEED, 1.2);
        AttributeInstance follow = mob.getAttribute(Attributes.FOLLOW_RANGE);
        if (follow != null && follow.getBaseValue() < 64) follow.setBaseValue(64);
        String mutation = MUTATIONS[level.getRandom().nextInt(MUTATIONS.length)];
        mob.addTag("nightsiege_mut_" + mutation);
        if (mutation.equals("armored")) {
            AttributeInstance armor = mob.getAttribute(Attributes.ARMOR);
            if (armor != null) armor.setBaseValue(armor.getBaseValue() + 10);
        }
        mob.setHealth(mob.getMaxHealth());
    }

    /** Mutates nearby mobs and sends them after the players or the hearts. */
    private static void mutate(ServerLevel level, HordeState s, List<ServerPlayer> players, int stage) {
        for (ServerPlayer player : players) {
            for (Mob mob : level.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(48), Entity::isAlive)) {
                if (ACTIVE.contains(mob)) continue;
                if (!mob.getTags().contains(MUTATED)) {
                    if (!canMutate(mob)) continue;
                    empower(level, mob, stage);
                }
                ACTIVE.add(mob);
                Mutations.tick(level, mob, players);
                Vec3 heart = nearestHeart(s, mob);
                // Every other defender marches on a heart.
                if (heart != null && Math.floorMod(mob.getUUID().hashCode(), 2) == 0) {
                    mob.getNavigation().moveTo(heart.x, heart.y, heart.z, 1.1);
                    continue;
                }
                if (player.isCreative()) continue;
                if (mob instanceof Enemy) {
                    if (mob.getTarget() == null) mob.setTarget(player);
                } else {
                    // Animals have no attack of their own, so charge and bite.
                    mob.getNavigation().moveTo(player, 1.4);
                    if (mob.distanceTo(player) < 2f) {
                        player.hurt(level.damageSources().mobAttack(mob), 3f + stage);
                    }
                }
            }
        }
    }

    private static Vec3 nearestHeart(HordeState s, Mob mob) {
        Vec3 best = null;
        for (long packed : s.hearts) {
            if (packed == 0) continue;
            Vec3 at = Vec3.atBottomCenterOf(BlockPos.of(packed));
            if (at.distanceTo(mob.position()) < 64
                    && (best == null || at.distanceTo(mob.position()) < best.distanceTo(mob.position()))) {
                best = at;
            }
        }
        return best;
    }

    private static void attackHearts(MinecraftServer server, ServerLevel level, HordeState s) {
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] == 0) continue;
            BlockPos pos = BlockPos.of(s.hearts[i]);
            if (!level.hasChunkAt(pos)) continue;
            int attackers = level.getEntitiesOfClass(Mob.class, new AABB(pos).inflate(2.5),
                    m -> m.isAlive() && m.getTags().contains(MUTATED)).size();
            if (!level.getBlockState(pos).is(Blocks.RESPAWN_ANCHOR)) s.heartHealth[i] = 0;
            else if (attackers > 0) {
                s.heartHealth[i] -= Math.min(6, attackers);
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    p.displayClientMessage(Component.literal("A heart is under attack: "
                            + Math.max(0, s.heartHealth[i]) + "/" + HEART_HEALTH), true);
                }
            }
            if (s.heartHealth[i] > 0) continue;
            if (level.getBlockState(pos).is(Blocks.RESPAWN_ANCHOR)) level.removeBlock(pos, false);
            s.hearts[i] = 0;
            if (heartCount(s) > 0) {
                broadcast(server, "A heart has been destroyed!");
            } else {
                s.infected = 0;
                s.infectionStage = 0;
                broadcast(server, "DEFEAT! Your last heart died and the infection is lost. Plant a new one.");
                title(server, "DEFEAT");
            }
        }
    }

    private static <T extends Mob> void spawn(ServerLevel level, HordeState s, ServerPlayer target,
                                              EntityType<T> type, int stage, String name) {
        RandomSource random = level.getRandom();
        for (int attempt = 0; attempt < 16; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double distance = 20 + random.nextDouble() * 16;
            int x = (int) Math.floor(target.getX() + Math.cos(angle) * distance);
            int z = (int) Math.floor(target.getZ() + Math.sin(angle) * distance);
            if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            T mob = type.create(level);
            if (mob == null) return;
            mob.moveTo(x + 0.5, y, z + 0.5, 0f, 0f);
            if (!level.noCollision(mob) || level.containsAnyLiquid(mob.getBoundingBox())) continue;
            mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.EVENT, null);
            mob.addTag(SPAWNED);
            empower(level, mob, stage);
            if (mob.getItemBySlot(EquipmentSlot.HEAD).isEmpty()) {
                mob.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
                mob.setDropChance(EquipmentSlot.HEAD, 0f);
            }
            if (name != null) {
                multiply(mob, Attributes.MAX_HEALTH, 1.5);
                mob.setHealth(mob.getMaxHealth());
                mob.setCustomName(Component.literal(name));
                mob.setCustomNameVisible(true);
                mob.setPersistenceRequired();
            }
            level.addFreshEntity(mob);
            return;
        }
    }

    private static void squad(ServerLevel level, HordeState s, ServerPlayer target, int size, int stage) {
        int present = level.getEntitiesOfClass(Mob.class, target.getBoundingBox().inflate(64),
                m -> m.isAlive() && m.getTags().contains(SPAWNED)).size();
        for (int i = 0; i < size && present + i < MAX_DEFENDERS; i++) {
            int pick = level.getRandom().nextInt(4 + stage);
            switch (pick) {
                case 0 -> spawn(level, s, target, EntityType.ZOMBIE, stage, null);
                case 1 -> spawn(level, s, target, EntityType.SKELETON, stage, null);
                case 2 -> spawn(level, s, target, EntityType.SPIDER, stage, null);
                case 3 -> spawn(level, s, target, EntityType.HUSK, stage, null);
                case 4 -> spawn(level, s, target, EntityType.CREEPER, stage, null);
                case 5 -> spawn(level, s, target, EntityType.VINDICATOR, stage, null);
                default -> spawn(level, s, target, EntityType.WITCH, stage, null);
            }
        }
    }

    /** Champions at 25, 50 and 75 percent, and victory at 100. */
    private static void milestones(MinecraftServer server, ServerLevel level, HordeState s,
                                   List<ServerPlayer> players) {
        int percent = percent(s);
        if (percent >= 100) {
            s.infectionWon = true;
            title(server, "VICTORY");
            broadcast(server, "The world belongs to the infection. You beat the hardest mode!");
            return;
        }
        if (percent / 25 <= s.infectionStage) return;
        s.infectionStage++;
        ServerPlayer target = players.get(level.getRandom().nextInt(players.size()));
        switch (s.infectionStage) {
            case 1 -> {
                for (int i = 0; i < 2; i++) {
                    spawn(level, s, target, EntityType.VINDICATOR, 1, "World Champion");
                }
                title(server, "The world is waking");
            }
            case 2 -> {
                for (int i = 0; i < 2; i++) {
                    spawn(level, s, target, EntityType.RAVAGER, 0, "World Beast");
                }
                title(server, "The world fights back");
            }
            default -> {
                spawn(level, s, target, EntityType.WARDEN, 0, "The World's Guardian");
                title(server, "THE GUARDIAN AWAKENS");
            }
        }
    }

    private static void title(MinecraftServer server, String text) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(text)));
            p.playNotifySound(SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 64f, 0.7f);
        }
    }

    private static void broadcast(MinecraftServer server, String text) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) p.sendSystemMessage(Component.literal(text));
    }
}
