package dev.nightsiege;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.List;

/**
 * Realism mode, part two: the human resistance. Humans build walled outposts with a command post, research a
 * cure, and march on your hearts. Everything they do gets stronger as the infection grows.
 */
public final class Resistance {
    /** How strong the world is: 1 at the start, 11 at 100 percent. */
    static int level(HordeState s) {
        return 1 + Infection.percent(s) / 10;
    }

    /** Gear tier: 0 iron, 1 full iron, 2 diamond, 3 netherite. */
    static int tier(HordeState s) {
        return Math.min(3, level(s) / 3);
    }

    // ---- Making humans ----

    /** A soldier (melee) or marksman (ranged) 30 to 60 blocks from a point. Returns null if no spot was found. */
    static Mob soldier(ServerLevel level, double cx, double cz, int minDistance, int maxDistance, int tier,
                       boolean marksman, boolean commander) {
        EntityType<? extends Mob> type = marksman ? EntityType.PILLAGER : EntityType.VINDICATOR;
        RandomSource random = level.getRandom();
        for (int attempt = 0; attempt < 16; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double distance = minDistance + random.nextDouble() * (maxDistance - minDistance);
            int x = (int) Math.floor(cx + Math.cos(angle) * distance);
            int z = (int) Math.floor(cz + Math.sin(angle) * distance);
            if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            Mob mob = type.create(level);
            if (mob == null) return null;
            mob.moveTo(x + 0.5, y, z + 0.5, 0f, 0f);
            if (!level.noCollision(mob) || level.containsAnyLiquid(mob.getBoundingBox())) continue;
            return outfit(level, mob, tier, commander, marksman);
        }
        return null;
    }

    /** A heavy war beast for the last final wave. */
    static Mob beast(ServerLevel level, double cx, double cz, int minDistance, int maxDistance) {
        RandomSource random = level.getRandom();
        for (int attempt = 0; attempt < 16; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double distance = minDistance + random.nextDouble() * (maxDistance - minDistance);
            int x = (int) Math.floor(cx + Math.cos(angle) * distance);
            int z = (int) Math.floor(cz + Math.sin(angle) * distance);
            if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            Mob mob = EntityType.RAVAGER.create(level);
            if (mob == null) return null;
            mob.moveTo(x + 0.5, y, z + 0.5, 0f, 0f);
            if (!level.noCollision(mob) || level.containsAnyLiquid(mob.getBoundingBox())) continue;
            mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.EVENT, null);
            mob.addTag(Realism.HUMAN);
            mob.addTag(Infection.MUTATED);
            Realism.mult(mob, Attributes.MAX_HEALTH, 2.5);
            Realism.mult(mob, Attributes.ATTACK_DAMAGE, 1.5);
            mob.setHealth(mob.getMaxHealth());
            mob.setCustomName(Component.literal("War Beast"));
            mob.setPersistenceRequired();
            level.addFreshEntity(mob);
            return mob;
        }
        return null;
    }

    /** A human somewhere inside a cleared outpost. */
    private static Mob soldierIn(ServerLevel level, BlockPos center, int tier, boolean marksman, boolean commander) {
        EntityType<? extends Mob> type = marksman ? EntityType.PILLAGER : EntityType.VINDICATOR;
        RandomSource random = level.getRandom();
        for (int attempt = 0; attempt < 8; attempt++) {
            Mob mob = type.create(level);
            if (mob == null) return null;
            mob.moveTo(center.getX() + 0.5 + random.nextInt(9) - 4, center.getY(),
                    center.getZ() + 0.5 + random.nextInt(9) - 4, 0f, 0f);
            if (!level.noCollision(mob)) continue;
            return outfit(level, mob, tier, commander, marksman);
        }
        return null;
    }

    private static void base(Mob mob, Holder<Attribute> type, double value) {
        AttributeInstance attribute = mob.getAttribute(type);
        if (attribute != null) attribute.setBaseValue(value);
    }

    /** Gives a human its gear and strength for the given tier, and puts it in the world. */
    private static Mob outfit(ServerLevel level, Mob mob, int tier, boolean commander, boolean marksman) {
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.EVENT, null);
        mob.addTag(Realism.HUMAN);
        mob.addTag(Infection.MUTATED);
        Item[][] armor = {
                {Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.LEATHER_LEGGINGS, Items.LEATHER_BOOTS},
                {Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_BOOTS},
                {Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE, Items.DIAMOND_LEGGINGS, Items.IRON_BOOTS},
                {Items.NETHERITE_HELMET, Items.NETHERITE_CHESTPLATE, Items.NETHERITE_LEGGINGS, Items.NETHERITE_BOOTS}};
        EquipmentSlot[] slots = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
        int t = Math.max(0, Math.min(3, tier));
        for (int i = 0; i < slots.length; i++) mob.setItemSlot(slots[i], new ItemStack(armor[t][i]));
        if (!marksman) {
            if (t == 2) mob.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_AXE));
            if (t == 3) mob.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.NETHERITE_AXE));
        }
        Legion.noDrops(mob);
        Realism.mult(mob, Attributes.MAX_HEALTH, 1.5 + 0.5 * t);
        Realism.mult(mob, Attributes.ATTACK_DAMAGE, 1.0 + 0.25 * t);
        base(mob, Attributes.FOLLOW_RANGE, 64);
        if (commander) {
            Realism.mult(mob, Attributes.MAX_HEALTH, 4.0);
            Realism.mult(mob, Attributes.ATTACK_DAMAGE, 1.3);
            mob.addTag(Realism.COMMANDER);
            mob.setCustomName(Component.literal("Resistance Commander"));
            mob.setCustomNameVisible(true);
            mob.addEffect(new MobEffectInstance(MobEffects.GLOWING, MobEffectInstance.INFINITE_DURATION));
        } else {
            mob.setCustomName(Component.literal(marksman ? "Marksman" : "Soldier"));
        }
        mob.setHealth(mob.getMaxHealth());
        mob.setPersistenceRequired();
        level.addFreshEntity(mob);
        return mob;
    }

    // ---- Outposts ----

    private static void set(ServerLevel level, BlockPos pos, Block block) {
        level.setBlock(pos, block.defaultBlockState(), 2);
    }

    private static int height(ServerLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    private static boolean loaded(ServerLevel level, int x, int z) {
        return level.hasChunkAt(new BlockPos(x - 7, 0, z - 7)) && level.hasChunkAt(new BlockPos(x + 7, 0, z - 7))
                && level.hasChunkAt(new BlockPos(x - 7, 0, z + 7)) && level.hasChunkAt(new BlockPos(x + 7, 0, z + 7));
    }

    /** A 13 by 13 stone brick compound: walls, a gate, a command post, a lab and, at higher tiers, corner towers. */
    private static void build(ServerLevel level, BlockPos c, int tier) {
        int wall = 3 + tier;
        int floorY = c.getY() - 1;
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                int x = c.getX() + dx, z = c.getZ() + dz;
                boolean edge = Math.abs(dx) == 6 || Math.abs(dz) == 6;
                boolean gate = dz == 6 && Math.abs(dx) <= 1;
                set(level, new BlockPos(x, floorY, z), Blocks.STONE_BRICKS);
                for (int k = 1; k <= 3; k++) {
                    BlockPos under = new BlockPos(x, floorY - k, z);
                    if (level.getBlockState(under).isAir() || level.getBlockState(under).canBeReplaced()) {
                        set(level, under, Blocks.COBBLESTONE);
                    }
                }
                for (int dy = 0; dy <= wall + 2; dy++) {
                    BlockPos p = new BlockPos(x, c.getY() + dy, z);
                    if (edge && !gate && (dy < wall || dy == wall && (dx + dz) % 2 == 0)) {
                        set(level, p, Blocks.STONE_BRICKS);
                    } else if (!level.getBlockState(p).isAir()) {
                        set(level, p, Blocks.AIR);
                    }
                }
            }
        }
        if (tier >= 1) {
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    int[][] spots = {{6 * sx, 6 * sz}, {5 * sx, 6 * sz}, {6 * sx, 5 * sz}, {5 * sx, 5 * sz}};
                    for (int[] spot : spots) {
                        for (int dy = wall; dy <= wall + 2; dy++) {
                            set(level, c.offset(spot[0], dy, spot[1]), Blocks.STONE_BRICKS);
                        }
                    }
                    set(level, c.offset(5 * sx, wall + 3, 5 * sz), Blocks.LANTERN);
                }
            }
        }
        // The command post is the lodestone; mine it or let your minions smash it.
        set(level, c, Blocks.LODESTONE);
        set(level, c.above(), Blocks.RED_BANNER);
        // A lab with a brewing stand and books, and a supply barrel.
        set(level, c.offset(-4, 0, -4), Blocks.BREWING_STAND);
        set(level, c.offset(-3, 0, -4), Blocks.LECTERN);
        set(level, c.offset(-4, 0, -3), Blocks.BOOKSHELF);
        set(level, c.offset(4, 0, -4), Blocks.BARREL);
        set(level, c.offset(-4, 0, 4), Blocks.LANTERN);
        set(level, c.offset(4, 0, 4), Blocks.LANTERN);
    }

    private static void found(MinecraftServer server, ServerLevel level, HordeState s, ListTag outs, int tier) {
        RandomSource random = level.getRandom();
        List<BlockPos> hearts = new ArrayList<>();
        for (long packed : s.hearts) if (packed != 0) hearts.add(BlockPos.of(packed));
        if (hearts.isEmpty()) return;
        for (int attempt = 0; attempt < 8; attempt++) {
            BlockPos heart = hearts.get(random.nextInt(hearts.size()));
            double angle = random.nextDouble() * Math.PI * 2;
            double distance = 55 + random.nextDouble() * 45;
            int x = (int) Math.floor(heart.getX() + Math.cos(angle) * distance);
            int z = (int) Math.floor(heart.getZ() + Math.sin(angle) * distance);
            if (!loaded(level, x, z)) continue;
            int y = height(level, x, z);
            boolean flatGround = true;
            int[][] corners = {{-6, -6}, {6, -6}, {-6, 6}, {6, 6}};
            for (int[] d : corners) {
                if (Math.abs(height(level, x + d[0], z + d[1]) - y) > 3) flatGround = false;
            }
            if (!flatGround) continue;
            BlockPos below = new BlockPos(x, y - 1, z);
            if (!level.getFluidState(below).isEmpty() || level.getBlockState(below).isAir()) continue;
            if (y + 12 >= level.getMaxBuildHeight() || y < level.getMinBuildHeight() + 5) continue;
            boolean crowded = false;
            for (int i = 0; i < outs.size(); i++) {
                BlockPos other = BlockPos.of(outs.getCompound(i).getLong("p"));
                if (Realism.flat(other, new BlockPos(x, y, z)) < 40) crowded = true;
            }
            if (crowded) continue;
            BlockPos center = new BlockPos(x, y, z);
            build(level, center, tier);
            int garrison = 3 + tier;
            for (int i = 0; i < garrison; i++) soldierIn(level, center, tier, i % 3 == 2, false);
            soldierIn(level, center, tier, false, true);
            CompoundTag entry = new CompoundTag();
            entry.putLong("p", center.asLong());
            entry.putInt("hp", 100);
            entry.putInt("tier", tier);
            entry.putBoolean("cmd", true);
            outs.add(entry);
            s.setDirty();
            Realism.broadcast(server, "The humans built a military outpost at " + x + ", " + z
                    + ". They are researching a cure! Destroy it.");
            return;
        }
    }

    private static void fall(MinecraftServer server, ServerLevel level, HordeState s, BlockPos c) {
        if (level.getBlockState(c).is(Blocks.LODESTONE)) set(level, c, Blocks.AIR);
        if (level.getBlockState(c.above()).is(Blocks.RED_BANNER)) set(level, c.above(), Blocks.AIR);
        s.essence += 30;
        s.realism.putInt("cure", Math.max(0, s.realism.getInt("cure") - 20));
        level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, c.getX() + 0.5, c.getY() + 1, c.getZ() + 0.5,
                60, 1.5, 1.0, 1.5, 0.05);
        Realism.broadcast(server, "A resistance outpost fell! +30 essence and their cure slipped back.");
    }

    /** A commander died: the outpost near it loses heart. */
    static void routed(MinecraftServer server, ServerLevel level, HordeState s, BlockPos where) {
        ListTag outs = Realism.list(s.realism, "outs");
        for (int i = 0; i < outs.size(); i++) {
            CompoundTag e = outs.getCompound(i);
            BlockPos c = BlockPos.of(e.getLong("p"));
            if (Realism.flat(c, where) > 40) continue;
            e.putInt("hp", e.getInt("hp") - 50);
            e.putBoolean("cmd", false);
            s.essence += 10;
            Realism.broadcast(server, "An outpost commander fell! The garrison panics. +10 essence.");
            return;
        }
    }

    // ---- Once a second ----

    static void tick(MinecraftServer server, ServerLevel level, HordeState s, List<ServerPlayer> players) {
        if (Realism.heartCount(s) == 0) return;
        CompoundTag r = s.realism;
        int percent = Infection.percent(s);
        int lvl = level(s), tier = tier(s);
        ListTag outs = Realism.list(r, "outs");
        boolean fog = r.getInt("wx") == 2;
        boolean finalRunning = r.getInt("final") == 1;

        List<Mob> humans = new ArrayList<>();
        for (Entity e : level.getAllEntities()) {
            if (e instanceof Mob m && m.isAlive() && m.getTags().contains(Realism.HUMAN)) humans.add(m);
        }

        if (!finalRunning && percent >= 5 && Realism.seconds % Math.max(40, 100 - 6 * lvl) == 0
                && outs.size() < Math.min(6, 1 + percent / 15)) {
            found(server, level, s, outs, tier);
        }

        int alive = 0;
        for (int i = outs.size() - 1; i >= 0; i--) {
            CompoundTag e = outs.getCompound(i);
            BlockPos c = BlockPos.of(e.getLong("p"));
            if (!level.hasChunkAt(c)) {
                alive++;
                continue;
            }
            if (!level.getBlockState(c).is(Blocks.LODESTONE) || e.getInt("hp") <= 0) {
                fall(server, level, s, c);
                outs.remove(i);
                continue;
            }
            alive++;
            int minions = level.getEntitiesOfClass(Mob.class,
                    new net.minecraft.world.phys.AABB(c.getX() - 9, c.getY() - 4, c.getZ() - 9,
                            c.getX() + 10, c.getY() + 8, c.getZ() + 10),
                    m -> m.isAlive() && m.getTags().contains(Infection.MINION)).size();
            int hp = e.getInt("hp");
            hp = minions > 0 ? hp - Math.min(20, 2 * minions) : Math.min(100, hp + 1);
            e.putInt("hp", hp);
            // The garrison refills, unless there is a fog.
            if (!fog && !finalRunning && Realism.seconds % 20 == i % 20 && humans.size() < 150) {
                int near = 0;
                for (Mob h : humans) if (h.distanceToSqr(c.getX() + 0.5, c.getY(), c.getZ() + 0.5) < 24 * 24) near++;
                if (near < 3 + 2 * tier) soldierIn(level, c, tier, level.getRandom().nextInt(3) == 0, false);
            }
        }

        // Research: every outpost adds to the cure. A finished cure strikes your hearts.
        int cure = r.getInt("cure");
        if (alive > 0 && !fog && !finalRunning && Realism.seconds % 10 == 0) cure += alive;
        if (cure >= 100) {
            cure = 0;
            cureStrike(server, level, s, players);
        }
        r.putInt("cure", cure);

        // Organized attacks: a party leaves an outpost and marches on the nearest heart.
        int interval = Math.max(100, 260 - 15 * lvl);
        if (!finalRunning && outs.size() > 0 && Realism.seconds % interval == 0 && humans.size() < 120) {
            CompoundTag from = outs.getCompound(level.getRandom().nextInt(outs.size()));
            BlockPos c = BlockPos.of(from.getLong("p"));
            if (level.hasChunkAt(c)) {
                int size = Math.min(14, 3 + lvl / 2);
                for (int i = 0; i < size; i++) {
                    Mob m = soldierIn(level, c, tier, i % 3 == 2, false);
                    if (m != null) m.addTag(Realism.MARCH);
                }
                Realism.broadcast(server, "The resistance is marching on your hearts from the outpost at "
                        + c.getX() + ", " + c.getZ() + "!");
            }
        }

        humanAi(level, s, outs, players, humans);
    }

    private static void cureStrike(MinecraftServer server, ServerLevel level, HordeState s, List<ServerPlayer> players) {
        var random = level.getRandom();
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] == 0) continue;
            BlockPos heart = BlockPos.of(s.hearts[i]);
            if (!level.hasChunkAt(heart)) continue;
            int radius = Math.max(8, s.heartRadius[i]);
            for (int k = 0; k < 60; k++) {
                int dx = random.nextInt(radius * 2 + 1) - radius;
                int dz = random.nextInt(radius * 2 + 1) - radius;
                Infection.cleanse(level, s, heart.getX() + dx, heart.getZ() + dz);
            }
            s.heartHealth[i] = Math.max(1, s.heartHealth[i] * 8 / 10);
            level.sendParticles(ParticleTypes.END_ROD, heart.getX() + 0.5, heart.getY() + 2, heart.getZ() + 0.5,
                    60, 1.5, 2.0, 1.5, 0.05);
        }
        if (!players.isEmpty()) {
            for (int i = 0; i < 2; i++) {
                Infection.newPurifier(level, s, players.get(random.nextInt(players.size())));
            }
        }
        Realism.title(server, "CURE STRIKE");
        Realism.broadcast(server, "The resistance finished a cure and used it on your hearts! Land was cleansed and "
                + "every heart lost a fifth of its health.");
    }

    /** Humans pick targets, march on hearts and shoot at hearts they cannot reach. */
    private static void humanAi(ServerLevel level, HordeState s, ListTag outs, List<ServerPlayer> players,
                                List<Mob> humans) {
        for (Mob h : humans) {
            LivingEntity target = null;
            double best = Double.MAX_VALUE;
            for (Mob m : level.getEntitiesOfClass(Mob.class, h.getBoundingBox().inflate(20),
                    x -> x.isAlive() && x.getTags().contains(Infection.MINION))) {
                double d = h.distanceToSqr(m);
                if (d < best) {
                    best = d;
                    target = m;
                }
            }
            if (target == null) {
                for (ServerPlayer p : players) {
                    if (p.isCreative() || p.isSpectator() || h.distanceTo(p) > 24) continue;
                    double d = h.distanceToSqr(p);
                    if (d < best) {
                        best = d;
                        target = p;
                    }
                }
            }
            if (target != null) {
                h.setTarget(target);
                continue;
            }
            boolean marching = h.getTags().contains(Realism.MARCH);
            if (!marching) {
                BlockPos home = null;
                for (int i = 0; i < outs.size(); i++) {
                    BlockPos c = BlockPos.of(outs.getCompound(i).getLong("p"));
                    if (home == null || Realism.flat(c, h.blockPosition()) < Realism.flat(home, h.blockPosition())) home = c;
                }
                if (home == null || Realism.flat(home, h.blockPosition()) > 40) {
                    // Their outpost is gone: join the attack.
                    h.addTag(Realism.MARCH);
                    marching = true;
                } else if (Realism.flat(home, h.blockPosition()) > 9) {
                    h.getNavigation().moveTo(home.getX() + 0.5, home.getY(), home.getZ() + 0.5, 1.0);
                }
            }
            if (marching) {
                BlockPos heart = Realism.nearestHeart(s, h.getX(), h.getZ());
                if (heart != null && Realism.flat(heart, h.blockPosition()) > 3) {
                    h.getNavigation().moveTo(heart.getX() + 0.5, heart.getY(), heart.getZ() + 0.5, 1.15);
                }
            }
        }
        // Humans near a heart wear it down, even marksmen that stand back.
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] == 0 || s.heartHealth[i] <= 0) continue;
            BlockPos heart = BlockPos.of(s.hearts[i]);
            int shooters = 0;
            for (Mob h : humans) {
                double d = h.distanceToSqr(heart.getX() + 0.5, heart.getY(), heart.getZ() + 0.5);
                if (d <= 10 * 10 && d > 2.6 * 2.6) shooters++;
            }
            if (shooters > 0) {
                s.heartHealth[i] -= Math.min(4, shooters);
                level.sendParticles(ParticleTypes.CRIT, heart.getX() + 0.5, heart.getY() + 1.5, heart.getZ() + 0.5,
                        8, 0.5, 0.5, 0.5, 0.2);
            }
        }
    }
}
