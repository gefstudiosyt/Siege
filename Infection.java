package dev.nightsiege;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.core.Holder;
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
    static final String MUTATED = "nightsiege_resist";
    static final String SPAWNED = "nightsiege_defender";
    static final String MINION = "nightsiege_minion";
    static final String PURIFIER = "nightsiege_purifier";
    private static final String[] UPGRADES = {"spread", "fortitude", "brood", "corruption", "thorns"};
    private static final int MAX_UPGRADE = 3;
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
    private static boolean confirmOverlord;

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
                    + heartHealth(s)), true);
            return InteractionResult.SUCCESS;
        });
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) ->
                !(entity instanceof ServerPlayer && source.getEntity() != null
                        && source.getEntity().getTags().contains(MINION)));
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
            } else if (entity.getTags().contains(MUTATED) && source.getEntity() != null
                    && (source.getEntity() instanceof ServerPlayer
                    || source.getEntity().getTags().contains(MINION))) {
                s.essence += Trials.essence(s, entity.getMaxHealth() >= 150 ? 10 : 1, entity.getRandom());
                s.setDirty();
                if (source.getEntity() instanceof ServerPlayer killer) {
                    killer.displayClientMessage(Component.literal("Essence: " + s.essence), true);
                }
            }
        });
    }

    private static int goal() {
        return Math.max(100, Config.get().infectionGoal);
    }

    static int percent(HordeState s) {
        return (int) Math.min(100, s.infected * 100L / goal());
    }

    /** An upgrade's level; upgrades do nothing in normal Infection mode. */
    private static int rank(HordeState s, int upgrade) {
        return s.overlordMode ? s.overlord[upgrade] : 0;
    }

    static int heartHealth(HordeState s) {
        return (int) ((HEART_HEALTH + 100 * rank(s, 1)) * Trials.heartMult(s) * Spread.castleMult(s));
    }

    static String upgradeStatus(HordeState s) {
        StringBuilder text = new StringBuilder("Upgrades:");
        for (int i = 0; i < UPGRADES.length; i++) {
            text.append(' ').append(UPGRADES[i]).append(' ').append(s.overlord[i]).append('/').append(MAX_UPGRADE);
            if (s.overlord[i] < MAX_UPGRADE) text.append(" (").append(15 * (s.overlord[i] + 1)).append(')');
        }
        return text.toString();
    }

    public static String upgrade(MinecraftServer server, String name) {
        HordeState s = HordeState.get(server);
        if (!s.infection || !s.overlordMode) return "Turn on Overlord mode first.";
        if (Spread.pit(s) && !Spread.viaPit) return "Throw an offering into the base pit: ender pearl = spread, obsidian = fortitude, bone = brood, magma block = corruption, blaze rod = thorns.";
        int i = java.util.Arrays.asList(UPGRADES).indexOf(name);
        if (i < 0) return "Upgrades: " + String.join(", ", UPGRADES);
        if (s.overlord[i] >= MAX_UPGRADE) return "That upgrade is already at its highest.";
        int cost = 15 * (s.overlord[i] + 1);
        if (s.essence < cost) return "You need " + cost + " essence. You have " + s.essence + ".";
        s.essence -= cost;
        s.overlord[i]++;
        if (i == 1) {
            for (int h = 0; h < s.hearts.length; h++) if (s.hearts[h] != 0) s.heartHealth[h] = heartHealth(s);
        }
        s.setDirty();
        String effect = switch (i) {
            case 0 -> "The infection spreads faster and farther.";
            case 1 -> "Hearts are tougher and slowly heal.";
            case 2 -> "More and stronger minions.";
            case 3 -> "You grow stronger on infected ground.";
            default -> "Hearts burn whatever attacks them.";
        };
        return name + " is now level " + s.overlord[i] + ". " + effect;
    }

    /** Active powers: summon, rally, surge, tendril. */
    public static String command(ServerPlayer player, String power) {
        HordeState s = HordeState.get(player.server);
        if (!s.infection || !s.overlordMode) return "Turn on Overlord mode first.";
        ServerLevel level = player.server.overworld();
        if (player.serverLevel() != level) return "Your power only works in the Overworld.";
        if (heartCount(s) == 0) return "Plant a heart first.";
        return switch (power) {
            case "summon" -> summon(level, s, player);
            case "rally" -> {
                List<Mob> minions = minions(level, player);
                for (Mob m : minions) m.teleportTo(player.getX(), player.getY(), player.getZ());
                yield minions.size() + " minions rallied to you.";
            }
            case "surge" -> {
                if (s.essence < 15) yield "A surge costs 15 essence.";
                s.essence -= 15;
                int radius = 9 + 3 * s.overlord[0];
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if (dx * dx + dz * dz <= radius * radius) {
                            claim(level, s, player.getBlockX() + dx, player.getBlockZ() + dz);
                        }
                    }
                }
                s.setDirty();
                level.playSound(null, player.blockPosition(), SoundEvents.WARDEN_ROAR, SoundSource.PLAYERS, 1f, 0.6f);
                yield "The ground erupts with infection.";
            }
            case "tendril" -> {
                if (s.essence < 10) yield "A tendril costs 10 essence.";
                s.essence -= 10;
                int length = 32 + 16 * s.overlord[0];
                net.minecraft.core.Direction facing = player.getDirection();
                for (int step = 1; step <= length; step++) {
                    for (int side = -1; side <= 1; side++) {
                        BlockPos pos = player.blockPosition().relative(facing, step)
                                .relative(facing.getClockWise(), side);
                        claim(level, s, pos.getX(), pos.getZ());
                    }
                }
                s.setDirty();
                yield "A tendril of infection shoots " + length + " blocks ahead.";
            }
            default -> "Powers: summon, rally, surge, tendril";
        };
    }

    static void claim(ServerLevel level, HordeState s, int x, int z) {
        if (level.hasChunkAt(new BlockPos(x, 0, z)) && corrupt(level, x, z)) s.infected++;
    }

    private static List<Mob> minions(ServerLevel level, ServerPlayer player) {
        return level.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(128),
                m -> m.isAlive() && m.getTags().contains(MINION));
    }

    private static String summon(ServerLevel level, HordeState s, ServerPlayer player) {
        int brood = s.overlord[2];
        int limit = 3 + 3 * brood;
        if (minions(level, player).stream().filter(m -> !m.getTags().contains(Realism.CLASSED)).count() >= limit) {
            return "You can only control " + limit + " minions.";
        }
        if (s.essence < 5) return "A minion costs 5 essence.";
        int pick = level.getRandom().nextInt(Math.min(brood, 2) + 1);
        EntityType<? extends Mob> type = pick == 0 ? EntityType.ZOMBIFIED_PIGLIN
                : pick == 1 ? EntityType.WITHER_SKELETON : EntityType.BLAZE;
        Mob mob = type.create(level);
        if (mob == null) return "The minion could not form.";
        mob.moveTo(player.getX(), player.getY(), player.getZ(), player.getYRot(), 0f);
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.EVENT, null);
        mob.addTag(MINION);
        multiply(mob, Attributes.MAX_HEALTH, 1.5 + brood);
        multiply(mob, Attributes.ATTACK_DAMAGE, 1.5 + 0.5 * brood);
        mob.setHealth(mob.getMaxHealth());
        if (mob instanceof AbstractPiglin piglin) piglin.setImmuneToZombification(true);
        if (s.trueOverlord) {
            // The True Overlord mutation: tougher, faster, fireproof and self-healing.
            mob.addTag("nightsiege_voidborn");
            multiply(mob, Attributes.MAX_HEALTH, 1.5);
            multiply(mob, Attributes.MOVEMENT_SPEED, 1.15);
            mob.setHealth(mob.getMaxHealth());
            mob.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, MobEffectInstance.INFINITE_DURATION));
            mob.setCustomName(Component.literal("Voidborn Servant"));
        } else {
            mob.setCustomName(Component.literal("Infected Servant"));
        }
        mob.setPersistenceRequired();
        level.addFreshEntity(mob);
        s.essence -= 5;
        s.setDirty();
        return "A servant rises.";
    }

    /** Minions hunt defenders and otherwise stay close to their master. */
    private static void lead(ServerLevel level, List<ServerPlayer> players) {
        for (ServerPlayer player : players) {
            for (Mob minion : minions(level, player)) {
                // Realism class minions and bosses are led by Realism, not here.
                if (minion.getTags().contains(Realism.CLASSED)) continue;
                if (minion.getTags().contains("nightsiege_voidborn")) minion.heal(2f);
                if (minion.getTarget() instanceof ServerPlayer) minion.setTarget(null);
                Mob enemy = null;
                for (Mob m : level.getEntitiesOfClass(Mob.class, minion.getBoundingBox().inflate(16),
                        other -> other.isAlive() && other.getTags().contains(MUTATED))) {
                    if (enemy == null || minion.distanceToSqr(m) < minion.distanceToSqr(enemy)) enemy = m;
                }
                if (enemy != null) {
                    minion.setTarget(enemy);
                    // Defenders fight back.
                    if (enemy.getTarget() == null || level.getRandom().nextInt(3) == 0) enemy.setTarget(minion);
                } else if (minion.distanceTo(player) > 40) {
                    minion.teleportTo(player.getX(), player.getY(), player.getZ());
                } else if (minion.distanceTo(player) > 6) {
                    minion.getNavigation().moveTo(player, 1.2);
                }
            }
        }
    }

    private static boolean corrupted(BlockState state) {
        return state.is(Blocks.NETHERRACK) || state.is(Blocks.CRIMSON_NYLIUM) || state.is(Blocks.SOUL_SAND)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.BLACKSTONE);
    }

    private static void buff(ServerPlayer p, Holder<MobEffect> type) {
        p.addEffect(new MobEffectInstance(type, 60, 0, true, false, true));
    }

    private static void empowerPlayers(ServerLevel level, HordeState s, List<ServerPlayer> players) {
        int power = s.overlord[3];
        if (power == 0) return;
        for (ServerPlayer p : players) {
            if (!corrupted(level.getBlockState(p.blockPosition().below()))) continue;
            buff(p, MobEffects.FIRE_RESISTANCE);
            buff(p, MobEffects.MOVEMENT_SPEED);
            if (power >= 2) buff(p, MobEffects.REGENERATION);
            if (power >= 3) buff(p, MobEffects.DAMAGE_BOOST);
        }
    }

    /** Purifiers walk the land and turn it back. */
    private static void purify(ServerLevel level, HordeState s, List<ServerPlayer> players) {
        List<Mob> seen = new ArrayList<>();
        for (ServerPlayer player : players) {
            for (Mob m : level.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(80),
                    mob -> mob.isAlive() && mob.getTags().contains(PURIFIER))) {
                if (!seen.contains(m)) seen.add(m);
            }
        }
        for (Mob m : seen) {
            for (int n = 0; n < 8; n++) {
                int x = m.getBlockX() + level.getRandom().nextInt(11) - 5;
                int z = m.getBlockZ() + level.getRandom().nextInt(11) - 5;
                if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
                BlockPos pos = new BlockPos(x, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1, z);
                BlockState state = level.getBlockState(pos);
                Block clean = state.is(Blocks.CRIMSON_NYLIUM) ? Blocks.GRASS_BLOCK
                        : state.is(Blocks.NETHERRACK) ? Blocks.DIRT
                        : state.is(Blocks.SOUL_SAND) ? Blocks.SAND
                        : state.is(Blocks.MAGMA_BLOCK) ? Blocks.WATER : null;
                if (clean == null) continue;
                set(level, pos, clean);
                s.infected = Math.max(0, s.infected - 1);
                level.sendParticles(ParticleTypes.END_ROD, x + 0.5, pos.getY() + 1.2, z + 0.5,
                        3, 0.2, 0.2, 0.2, 0.01);
            }
        }
        // A new Purifier arrives regularly, sooner as the infection grows.
        if (percent(s) >= 10 && seen.size() < 1 + percent(s) / 30 && seconds % 90 == 0) {
            ServerPlayer target = players.get(level.getRandom().nextInt(players.size()));
            spawn(level, s, target, EntityType.VINDICATOR, percent(s) / 25, "Purifier");
            for (Mob m : level.getEntitiesOfClass(Mob.class, target.getBoundingBox().inflate(48),
                    mob -> mob.hasCustomName() && "Purifier".equals(mob.getCustomName().getString()))) {
                m.addTag(PURIFIER);
            }
        }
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
    public static String toggle(MinecraftServer server, boolean overlord) {
        if (HordeManager.busy(server)) return "Wait until the current horde is over.";
        HordeState s = HordeState.get(server);
        String name = overlord ? "Overlord" : "Infection";
        if (s.trial > 0 && !(s.infection && s.overlordMode == overlord)) {
            return "A trial is running. Use /horde trial stop first.";
        }
        if (s.infection && s.overlordMode == overlord) {
            s.infection = false;
            s.trial = 0;
            s.setDirty();
            BAR.removeAllPlayers();
            ACTIVE.clear();
            discard(server, true);
            return name + " mode OFF. Changed terrain stays changed.";
        }
        if (s.infection) {
            // Switching between the two keeps hearts and progress.
            s.overlordMode = overlord;
            if (!overlord) discard(server, false);
            for (int i = 0; i < s.heartHealth.length; i++) {
                s.heartHealth[i] = Math.min(s.heartHealth[i], heartHealth(s));
            }
            s.setDirty();
            return "Switched to " + name + " mode.";
        }
        long now = server.getTickCount();
        if (confirmOverlord != overlord || now > confirmUntil || confirmUntil - now > 600) {
            confirmOverlord = overlord;
            confirmUntil = now + 600;
            return "WARNING: " + name + " mode permanently turns this world's land into Nether blocks. "
                    + "Use a new or spare world! Press it again within 30 seconds to start.";
        }
        confirmUntil = 0;
        s.infection = true;
        s.overlordMode = overlord;
        s.apocalypse = false;
        s.standStartDay = 0;
        s.mission = 0;
        s.setDirty();
        title(server, overlord ? "OVERLORD" : "INFECTION");
        broadcast(server, "You are the infection. Plant a heart (menu or /horde heart) and turn this "
                + "world into the Nether. Everything alive will try to stop you."
                + (overlord ? " As Overlord you can upgrade it and command it." : ""));
        return name + " mode ON.";
    }

    /** Removes Overlord creatures, and with all also the spawned defenders. */
    static void discard(MinecraftServer server, boolean all) {
        List<Entity> found = new ArrayList<>();
        for (Entity e : server.overworld().getAllEntities()) {
            if (e.getTags().contains(MINION) || e.getTags().contains(PURIFIER)
                    || all && e.getTags().contains(SPAWNED)) found.add(e);
        }
        found.forEach(Entity::discard);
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
            } else if (BlockPos.of(s.hearts[i]).closerThan(pos, Trials.spacing(s))) {
                return "Too close to another heart. Move at least " + Trials.spacing(s) + " blocks away.";
            }
        }
        if (free < 0 || heartCount(s) >= Trials.maxHearts(s)) {
            return "You already have the most hearts allowed (" + Math.min(MAX_HEARTS, Trials.maxHearts(s)) + ").";
        }
        String refusal = Spread.check(s, pos);
        if (refusal != null) return refusal;
        pos = Spread.riftSpot(s, pos);
        int cost = Trials.heartCost(s, heartCount(s) == 0);
        if (s.essence < cost) return "A new heart needs " + cost + " essence. Kill mutants to get it.";
        s.essence -= cost;
        Spread.place(level, pos, s, player.getDirection(), free);
        s.hearts[free] = pos.asLong();
        s.heartHealth[free] = heartHealth(s);
        s.heartRadius[free] = 4;
        s.setDirty();
        level.playSound(null, pos, SoundEvents.WITHER_SPAWN, SoundSource.BLOCKS, 1f, 0.6f);
        return Spread.planted(s);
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

    static boolean isHeart(BlockState state) {
        return state.is(Blocks.RESPAWN_ANCHOR) || state.is(Blocks.CRYING_OBSIDIAN) || state.is(Blocks.OBSIDIAN)
                || state.is(Blocks.GILDED_BLACKSTONE);
    }

    /** Ends Infection mode and any trial, removing the defenders and servants. */
    static void shutdown(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        s.infection = false;
        s.trial = 0;
        s.setDirty();
        BAR.removeAllPlayers();
        ACTIVE.clear();
        discard(server, true);
    }

    static void newPurifier(ServerLevel level, HordeState s, ServerPlayer target) {
        spawn(level, s, target, EntityType.VINDICATOR, percent(s) / 25 + 1, "Purifier");
        for (Mob m : level.getEntitiesOfClass(Mob.class, target.getBoundingBox().inflate(48),
                mob -> mob.hasCustomName() && "Purifier".equals(mob.getCustomName().getString()))) {
            m.addTag(PURIFIER);
        }
    }

    /** Turns one infected column back into grass, dirt, sand or water. */
    static void cleanse(ServerLevel level, HordeState s, int x, int z) {
        if (!level.hasChunkAt(new BlockPos(x, 0, z))) return;
        BlockPos pos = new BlockPos(x, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1, z);
        BlockState state = level.getBlockState(pos);
        Block clean = state.is(Blocks.CRIMSON_NYLIUM) ? Blocks.GRASS_BLOCK
                : state.is(Blocks.NETHERRACK) ? Blocks.DIRT
                : state.is(Blocks.SOUL_SAND) ? Blocks.SAND
                : state.is(Blocks.MAGMA_BLOCK) ? Blocks.WATER : null;
        if (clean == null) return;
        set(level, pos, clean);
        s.infected = Math.max(0, s.infected - 1);
    }

    static void hideBar() {
        BAR.removeAllPlayers();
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
                : Trials.label(server, s) + "Infection " + percent + "%  |  Hearts " + heartCount(s) + "  |  Essence " + s.essence));
        BAR.setProgress(percent / 100f);
        s.setDirty();

        for (ServerPlayer p : players) {
            level.sendParticles(ParticleTypes.CRIMSON_SPORE, p.getX(), p.getY() + 3, p.getZ(),
                    percent, 8, 3, 8, 0);
        }
        if (s.infectionWon) return;
        Spread.tick(server, level, s);
        Evil.tick(server, level, s, players);
        if (heartCount(s) == 0) return;

        spread(level, s);
        int upgrades = 0;
        for (int i = 0; i < s.overlord.length; i++) upgrades += rank(s, i);
        // The stronger you become, the harder the world pushes.
        mutate(level, s, players, percent / 25 + upgrades / 5 + Trials.mutation(s));
        if (s.overlordMode) {
            lead(level, players);
            empowerPlayers(level, s, players);
            purify(level, s, players);
            Trials.tick(server, level, s, players);
        }
        attackHearts(server, level, s);
        if (seconds % Math.max(15, 40 - percent / 4) == 0) {
            ServerPlayer target = players.get(level.getRandom().nextInt(players.size()));
            squad(level, s, target, (int) ((3 + percent / 20 + upgrades / 4) * Spread.castleMult(s)), percent / 25);
        }
        milestones(server, level, s, players);
    }

    private static void spread(ServerLevel level, HordeState s) {
        RandomSource random = level.getRandom();
        int samples = Math.max(1, (int) (Math.max(1, Config.get().infectionSpreadPerSecond)
                * (2 + rank(s, 0)) / 2 * Trials.spread(s, heartCount(s)) * Realism.spreadMult(s)));
        int maxRadius = (int) ((MAX_RADIUS + 16 * rank(s, 0)) * Trials.radius(s));
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] == 0) continue;
            BlockPos heart = BlockPos.of(s.hearts[i]);
            if (!level.hasChunkAt(heart)) continue;
            if (seconds % 3 == 0 && s.heartRadius[i] < maxRadius) s.heartRadius[i]++;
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
        if (mob.getTags().contains(HordeManager.TAG) || mob.getTags().contains(MINION)
                || mob.hasCustomName()) return false;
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
        String mutation = Trials.pick(level, MUTATIONS);
        mob.addTag("nightsiege_mut_" + mutation);
        if (mutation.equals("armored")) {
            AttributeInstance armor = mob.getAttribute(Attributes.ARMOR);
            if (armor != null) armor.setBaseValue(armor.getBaseValue() + 10);
        }
        Trials.empower(level, mob);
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
            if (!isHeart(level.getBlockState(pos))) s.heartHealth[i] = 0;
            else if (attackers > 0) {
                s.heartHealth[i] -= Math.min(6, attackers);
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    p.displayClientMessage(Component.literal("A heart is under attack: "
                            + Math.max(0, s.heartHealth[i]) + "/" + heartHealth(s)), true);
                }
            }
            if (rank(s, 4) > 0) {
                for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(pos).inflate(4),
                        mob -> mob.isAlive() && mob.getTags().contains(MUTATED))) {
                    m.igniteForSeconds(3f);
                    m.hurt(level.damageSources().magic(), 2f * rank(s, 4));
                }
            }
            if (attackers == 0 && rank(s, 1) > 0 && s.heartHealth[i] > 0) {
                s.heartHealth[i] = Math.min(heartHealth(s), s.heartHealth[i] + rank(s, 1));
            }
            if (s.heartHealth[i] > 0) continue;
            if (isHeart(level.getBlockState(pos))) Spread.clear(level, pos);
            s.hearts[i] = 0;
            Trials.heartLost(s);
            Realism.heartLost(server, level, s, pos);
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

    static <T extends Mob> void spawn(ServerLevel level, HordeState s, ServerPlayer target,
                                              EntityType<T> type, int stage, String name) {
        spawnAt(level, s, target.getX(), target.getZ(), target.getY(), type, stage, name);
    }

    /** Spawns one mutant 20-36 blocks away from the given spot. */
    static <T extends Mob> void spawnAt(ServerLevel level, HordeState s, double cx, double cz, double cy,
                                        EntityType<T> type, int stage, String name) {
        RandomSource random = level.getRandom();
        for (int attempt = 0; attempt < 16; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double distance = 20 + random.nextDouble() * 16;
            int x = (int) Math.floor(cx + Math.cos(angle) * distance);
            int z = (int) Math.floor(cz + Math.sin(angle) * distance);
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
            // Realism mode turns the win into the Final Evolution.
            if (Realism.finalStart(server, s)) return;
            s.infectionWon = true;
            title(server, "VICTORY");
            broadcast(server, "The world belongs to the infection. You beat the hardest mode!");
            Trials.won(server, s);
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
