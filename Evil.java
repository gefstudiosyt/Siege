package dev.nightsiege;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

/**
 * Evil mode: twenty nasty tricks that make Infection mode much harder to finish. You switch it on with
 * /horde evil. They run while the infection is on and not yet won, and they are not used in the trials.
 */
public final class Evil {
    private static int seconds;

    /** Evil mode is a game mode of its own that you switch on top of Infection mode. */
    public static String toggle(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        s.evilMode = !s.evilMode;
        s.setDirty();
        say(server.getPlayerList().getPlayers(), s.evilMode
                ? "EVIL MODE ON. 20 curses wait for you. Infection mode must be on for them to start."
                : "Evil mode off.");
        return "Evil mode " + (s.evilMode ? "ON" : "OFF") + (s.evilMode && !s.infection
                ? ". Turn Infection mode on too." : ".");
    }

    private static ServerPlayer pick(ServerLevel level, List<ServerPlayer> players) {
        return players.get(level.getRandom().nextInt(players.size()));
    }

    private static void say(List<ServerPlayer> players, String text) {
        for (ServerPlayer p : players) p.sendSystemMessage(Component.literal("[Night Siege] " + text));
    }

    static void tick(MinecraftServer server, ServerLevel level, HordeState s, List<ServerPlayer> players) {
        if (!s.evilMode || !s.infection || s.infectionWon || s.trial != 0 || players.isEmpty()) return;
        seconds++;

        // 1. Plague: a random player gets sick.
        if (seconds % 120 == 0) {
            ServerPlayer p = pick(level, players);
            p.addEffect(new MobEffectInstance(MobEffects.HUNGER, 400, 2));
            p.addEffect(new MobEffectInstance(MobEffects.CONFUSION, 200, 0));
            say(players, p.getName().getString() + " caught the plague!");
        }
        // 2. Blackout: everyone is in the dark.
        if (seconds % 240 == 0) {
            for (ServerPlayer p : players) p.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 300, 0));
            say(players, "The lights go out...");
        }
        // 3. Heart guardians: wither skeletons rise around every heart.
        if (seconds % 150 == 0) {
            for (long packed : s.hearts) {
                if (packed == 0) continue;
                BlockPos heart = BlockPos.of(packed);
                if (!level.hasChunkAt(heart)) continue;
                for (int i = 0; i < 2; i++) {
                    spawnNear(level, EntityType.WITHER_SKELETON, heart.getX() + 0.5 + level.getRandom().nextInt(7) - 3,
                            heart.getY() + 1, heart.getZ() + 0.5 + level.getRandom().nextInt(7) - 3);
                }
            }
        }
        // 4. Ambush: vexes appear right next to a player.
        if (seconds % 180 == 0) {
            ServerPlayer p = pick(level, players);
            for (int i = 0; i < 3; i++) spawnNear(level, EntityType.VEX, p.getX() + i - 1, p.getY() + 2, p.getZ() + 1);
            say(players, "Vexes ambush " + p.getName().getString() + "!");
        }
        // 5. Gravity curse: a player floats up for a moment.
        if (seconds % 200 == 0) {
            ServerPlayer p = pick(level, players);
            p.addEffect(new MobEffectInstance(MobEffects.LEVITATION, 60, 1));
            say(players, "The gravity curse lifts " + p.getName().getString() + "!");
        }
        // 6. Essence drain: the infection feeds on what you saved.
        if (seconds % 120 == 60 && s.essence > 10) {
            s.essence -= Math.max(1, s.essence / 10);
            s.setDirty();
            say(players, "The infection drains your essence.");
        }
        // 7. Lightning near a player.
        if (seconds % 100 == 50) {
            ServerPlayer p = pick(level, players);
            var bolt = EntityType.LIGHTNING_BOLT.create(level);
            if (bolt != null) {
                bolt.moveTo(p.getX() + level.getRandom().nextInt(7) - 3, p.getY(), p.getZ() + level.getRandom().nextInt(7) - 3);
                level.addFreshEntity(bolt);
            }
        }
        // 8. Sapped gear: armor loses a tenth of its life.
        if (seconds % 270 == 0) {
            for (ServerPlayer p : players) {
                for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                        EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
                    ItemStack stack = p.getItemBySlot(slot);
                    if (stack.isDamageableItem()) {
                        stack.setDamageValue(Math.min(stack.getMaxDamage() - 1,
                                stack.getDamageValue() + stack.getMaxDamage() / 10));
                    }
                }
            }
            say(players, "Your armor rusts away...");
        }
        // 9. Frenzy: every mutant near you is faster and tougher.
        if (seconds % 10 == 0) {
            for (ServerPlayer p : players) {
                for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(48),
                        e -> e.isAlive() && (e.getTags().contains(Infection.SPAWNED)
                                || e.getTags().contains(Infection.MUTATED)))) {
                    m.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SPEED, 240, 1));
                    m.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 240, 0));
                }
            }
        }
        // 10. Webbed: cobwebs trap a player's feet.
        if (seconds % 160 == 80) {
            ServerPlayer p = pick(level, players);
            BlockPos feet = p.blockPosition();
            for (BlockPos spot : new BlockPos[]{feet, feet.above()}) {
                if (level.getBlockState(spot).isAir()) level.setBlock(spot, Blocks.COBWEB.defaultBlockState(), 2);
            }
            level.sendParticles(ParticleTypes.SQUID_INK, p.getX(), p.getY() + 1, p.getZ(), 10, 0.3, 0.5, 0.3, 0.01);
            say(players, "Cobwebs trap " + p.getName().getString() + "!");
        }
        more(level, s, players);
    }

    /** The second set of ten tricks. */
    private static void more(ServerLevel level, HordeState s, List<ServerPlayer> players) {
        var random = level.getRandom();
        // 11. Rotting food: a player's food turns to rotten flesh.
        if (seconds % 300 == 100) {
            ServerPlayer p = pick(level, players);
            for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                ItemStack stack = p.getInventory().getItem(i);
                if (!stack.isEmpty() && stack.get(DataComponents.FOOD) != null && !stack.is(Items.ROTTEN_FLESH)) {
                    p.getInventory().setItem(i, new ItemStack(Items.ROTTEN_FLESH, stack.getCount()));
                    say(players, p.getName().getString() + "'s food rots!");
                    break;
                }
            }
        }
        // 12. Pickpocket: a quarter of one stack vanishes.
        if (seconds % 360 == 200) {
            ServerPlayer p = pick(level, players);
            int start = random.nextInt(p.getInventory().getContainerSize());
            for (int n = 0; n < p.getInventory().getContainerSize(); n++) {
                ItemStack stack = p.getInventory().getItem((start + n) % p.getInventory().getContainerSize());
                if (!stack.isEmpty() && stack.getCount() >= 4) {
                    stack.shrink(stack.getCount() / 4);
                    say(players, "A shadow stole from " + p.getName().getString() + "!");
                    break;
                }
            }
        }
        // 13. Hellfire: flames burst out of the ground around a player.
        if (seconds % 140 == 30) {
            ServerPlayer p = pick(level, players);
            for (int i = 0; i < 6; i++) {
                BlockPos spot = p.blockPosition().offset(random.nextInt(9) - 4, 0, random.nextInt(9) - 4);
                if (level.getBlockState(spot).isAir() && level.getBlockState(spot.below()).isSolid()) {
                    level.setBlock(spot, Blocks.FIRE.defaultBlockState(), 2);
                }
            }
        }
        // 14. Plague beast: a named ravager hunts a player.
        if (seconds % 400 == 300) {
            ServerPlayer p = pick(level, players);
            Infection.spawn(level, s, p, EntityType.RAVAGER, 1, "Plague Beast");
            say(players, "A Plague Beast hunts " + p.getName().getString() + "!");
        }
        // 15. Cave spiders burst out of the ground.
        if (seconds % 210 == 120) {
            ServerPlayer p = pick(level, players);
            for (int i = 0; i < 5; i++) {
                spawnNear(level, EntityType.CAVE_SPIDER, p.getX() + random.nextInt(9) - 4, p.getY() + 1,
                        p.getZ() + random.nextInt(9) - 4);
            }
        }
        // 16. Magma floor: the ground near a player turns to magma.
        if (seconds % 240 == 150) {
            ServerPlayer p = pick(level, players);
            for (int i = 0; i < 5; i++) {
                BlockPos floor = p.blockPosition().below().offset(random.nextInt(7) - 3, 0, random.nextInt(7) - 3);
                if (level.getBlockState(floor).is(Blocks.STONE) || level.getBlockState(floor).is(Blocks.DIRT)
                        || level.getBlockState(floor).is(Blocks.GRASS_BLOCK)
                        || level.getBlockState(floor).is(Blocks.NETHERRACK)) {
                    level.setBlock(floor, Blocks.MAGMA_BLOCK.defaultBlockState(), 2);
                }
            }
        }
        // 17. Exhaustion: everyone slows down.
        if (seconds % 330 == 250) {
            for (ServerPlayer p : players) {
                p.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 600, 0));
                p.addEffect(new MobEffectInstance(MobEffects.DIG_SLOWDOWN, 600, 0));
            }
            say(players, "A heavy tiredness falls over you.");
        }
        // 18. Phantom swarm from above.
        if (seconds % 300 == 20) {
            ServerPlayer p = pick(level, players);
            for (int i = 0; i < 4; i++) {
                spawnNear(level, EntityType.PHANTOM, p.getX() + random.nextInt(9) - 4, p.getY() + 12,
                        p.getZ() + random.nextInt(9) - 4);
            }
            say(players, "Phantoms circle above " + p.getName().getString() + "!");
        }
        // 19. Withering touch.
        if (seconds % 200 == 170) {
            ServerPlayer p = pick(level, players);
            p.addEffect(new MobEffectInstance(MobEffects.WITHER, 120, 0));
        }
        // 20. Endless storm.
        if (seconds % 600 == 0) {
            level.setWeatherParameters(0, 6000, true, true);
            say(players, "A dark storm rolls in.");
        }
    }

    private static <T extends Mob> void spawnNear(ServerLevel level, EntityType<T> type, double x, double y, double z) {
        if (!level.hasChunkAt(BlockPos.containing(x, y, z))) return;
        T mob = type.create(level);
        if (mob == null) return;
        mob.moveTo(x, y, z, 0f, 0f);
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.EVENT, null);
        mob.addTag(Infection.SPAWNED);
        level.addFreshEntity(mob);
    }
}
