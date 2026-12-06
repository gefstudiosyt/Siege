package dev.nightsiege;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Realism mode, part one: minion classes, minion evolution, infection structures and infection bosses.
 */
public final class Legion {
    enum Kind {
        BRUTE("brute", "Brute", 8, 16), HUNTER("hunter", "Hunter", 6, 48), SPITTER("spitter", "Spitter", 7, 24),
        EXPLODER("exploder", "Exploder", 9, 32), GUARD("guard", "Guard", 8, 14);

        final String id, label;
        final int cost, range;

        Kind(String id, String label, int cost, int range) {
            this.id = id;
            this.label = label;
            this.cost = cost;
            this.range = range;
        }

        String tag() {
            return "nsr_" + id;
        }

        static Kind of(String id) {
            for (Kind k : values()) if (k.id.equals(id)) return k;
            return null;
        }
    }

    private static final String READY = "nsr_ready";
    /** Experience needed to reach the next evolution: 0 to 1, 1 to 2, 2 to 3. */
    private static final int[] XP_NEEDED = {60, 180, 400};
    private static final Map<UUID, Integer> XP = new HashMap<>();
    private static final List<Mob> EXPLODERS = new ArrayList<>();
    private static int lastCount;

    static int count() {
        return lastCount;
    }

    // ---- Helpers ----

    private static void setBase(Mob mob, Holder<Attribute> type, double value) {
        AttributeInstance attribute = mob.getAttribute(type);
        if (attribute != null) attribute.setBaseValue(value);
    }

    private static void add(Mob mob, Holder<Attribute> type, double amount) {
        AttributeInstance attribute = mob.getAttribute(type);
        if (attribute != null) attribute.setBaseValue(attribute.getBaseValue() + amount);
    }

    static void noDrops(Mob mob) {
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND,
                EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            mob.setDropChance(slot, 0f);
        }
    }

    static Kind kindOf(Mob mob) {
        for (Kind k : Kind.values()) if (mob.getTags().contains(k.tag())) return k;
        return null;
    }

    /** How many times a minion has evolved, 0 to 3. */
    static int rank(Mob mob) {
        if (mob.getTags().contains("nsr_lv3")) return 3;
        if (mob.getTags().contains("nsr_lv2")) return 2;
        if (mob.getTags().contains("nsr_lv1")) return 1;
        return 0;
    }

    private static boolean every(Mob mob, int seconds) {
        return (Realism.seconds + Math.floorMod(mob.getUUID().hashCode(), seconds)) % seconds == 0;
    }

    private static int cap(HordeState s) {
        int nests = 0;
        ListTag list = s.realism.getList("structs", 10);
        for (int i = 0; i < list.size(); i++) if (list.getCompound(i).getInt("t") == 1) nests++;
        return 6 + 3 * s.overlord[2] + 2 * nests;
    }

    private static int countNear(ServerLevel level, ServerPlayer player) {
        return level.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(160),
                m -> m.isAlive() && m.getTags().contains(Realism.CLASSED) && !m.getTags().contains(Realism.BOSS)).size();
    }

    static void forget(Mob mob) {
        XP.remove(mob.getUUID());
    }

    // ---- 1. Minion classes ----

    static String summon(ServerPlayer player, String id) {
        Kind kind = Kind.of(id);
        if (kind == null) return "Classes: brute (tank), hunter (chaser), spitter (ranged), exploder (blast), guard (protects hearts)";
        HordeState s = HordeState.get(player.server);
        ServerLevel level = player.serverLevel();
        if (Realism.heartCount(s) == 0) return "Plant a heart first.";
        if (s.essence < kind.cost) return "A " + kind.label + " costs " + kind.cost + " essence. You have " + s.essence + ".";
        int have = countNear(level, player);
        int cap = cap(s);
        if (have >= cap) return "You can only keep " + cap + " class minions. Nests and the brood upgrade raise this.";
        Mob mob = create(level, kind, player.getX(), player.getY(), player.getZ());
        if (mob == null) return "The minion could not form.";
        s.essence -= kind.cost;
        s.setDirty();
        return "A " + kind.label + " rises. (" + (have + 1) + "/" + cap + ")";
    }

    /** Makes one class minion. Used by the summon command and by Nests. */
    static Mob create(ServerLevel level, Kind kind, double x, double y, double z) {
        EntityType<? extends Mob> type = switch (kind) {
            case BRUTE -> EntityType.ZOMBIFIED_PIGLIN;
            case HUNTER -> EntityType.SPIDER;
            case SPITTER -> EntityType.BOGGED;
            case EXPLODER -> EntityType.ZOMBIE;
            case GUARD -> EntityType.WITHER_SKELETON;
        };
        Mob mob = type.create(level);
        if (mob == null) return null;
        mob.moveTo(x, y, z, 0f, 0f);
        if (kind != Kind.HUNTER) {
            mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.EVENT, null);
        }
        mob.addTag(Infection.MINION);
        mob.addTag(Realism.CLASSED);
        mob.addTag(kind.tag());
        switch (kind) {
            case BRUTE -> {
                Realism.mult(mob, Attributes.MAX_HEALTH, 3.0);
                Realism.mult(mob, Attributes.ATTACK_DAMAGE, 1.5);
                Realism.mult(mob, Attributes.MOVEMENT_SPEED, 0.9);
                Realism.mult(mob, Attributes.SCALE, 1.25);
                add(mob, Attributes.ARMOR, 8);
                setBase(mob, Attributes.KNOCKBACK_RESISTANCE, 0.7);
                mob.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
                mob.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
            }
            case HUNTER -> {
                Realism.mult(mob, Attributes.MAX_HEALTH, 2.5);
                Realism.mult(mob, Attributes.ATTACK_DAMAGE, 2.5);
                Realism.mult(mob, Attributes.MOVEMENT_SPEED, 1.5);
            }
            case SPITTER -> {
                Realism.mult(mob, Attributes.MAX_HEALTH, 2.0);
                Realism.mult(mob, Attributes.MOVEMENT_SPEED, 1.1);
            }
            case EXPLODER -> {
                Realism.mult(mob, Attributes.MAX_HEALTH, 2.0);
                Realism.mult(mob, Attributes.MOVEMENT_SPEED, 1.25);
                mob.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.TNT));
            }
            case GUARD -> {
                Realism.mult(mob, Attributes.MAX_HEALTH, 3.0);
                Realism.mult(mob, Attributes.ATTACK_DAMAGE, 1.5);
                add(mob, Attributes.ARMOR, 6);
                setBase(mob, Attributes.KNOCKBACK_RESISTANCE, 0.5);
                mob.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
            }
        }
        noDrops(mob);
        mob.setHealth(mob.getMaxHealth());
        mob.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, MobEffectInstance.INFINITE_DURATION));
        mob.setCustomName(Component.literal(kind.label));
        mob.setCustomNameVisible(true);
        mob.setPersistenceRequired();
        level.addFreshEntity(mob);
        return mob;
    }

    // ---- 6. Minion evolution ----

    static void addXp(Mob mob, int amount) {
        if (mob.getTags().contains(Realism.BOSS)) return;
        int rank = rank(mob);
        if (rank >= 3) return;
        int xp = XP.merge(mob.getUUID(), amount, Integer::sum);
        if (xp >= XP_NEEDED[rank] && !mob.getTags().contains(READY)) {
            mob.addTag(READY);
            if (mob.level() instanceof ServerLevel level) {
                level.sendParticles(ParticleTypes.END_ROD, mob.getX(), mob.getY() + 2, mob.getZ(), 20, 0.4, 0.6, 0.4, 0.05);
            }
        }
    }

    static String evolve(ServerPlayer player) {
        HordeState s = HordeState.get(player.server);
        ServerLevel level = player.serverLevel();
        int done = 0, ready = 0, broke = 0;
        for (Mob m : level.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(48),
                e -> e.isAlive() && e.getTags().contains(READY))) {
            ready++;
            int rank = rank(m);
            int cost = 10 * (rank + 1);
            if (s.essence < cost) {
                broke++;
                continue;
            }
            s.essence -= cost;
            upgrade(level, m, rank + 1);
            done++;
        }
        s.setDirty();
        if (ready == 0) return "No minion is ready. Minions near you gain experience by fighting; ready ones sparkle.";
        if (done == 0) return "Evolving costs 10, 20 or 30 essence each. You have " + s.essence + ".";
        return done + " minion(s) evolved." + (broke > 0 ? " " + broke + " more need more essence." : "");
    }

    private static void upgrade(ServerLevel level, Mob m, int rank) {
        m.removeTag(READY);
        m.removeTag("nsr_lv" + (rank - 1));
        m.addTag("nsr_lv" + rank);
        Kind kind = kindOf(m);
        Realism.mult(m, Attributes.MAX_HEALTH, 1.35);
        Realism.mult(m, Attributes.ATTACK_DAMAGE, 1.2);
        Realism.mult(m, Attributes.SCALE, 1.06);
        m.setHealth(m.getMaxHealth());
        Item[][] sets = {
                {Items.CHAINMAIL_HELMET, Items.CHAINMAIL_CHESTPLATE, Items.CHAINMAIL_LEGGINGS, Items.CHAINMAIL_BOOTS},
                {Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_BOOTS},
                {Items.NETHERITE_HELMET, Items.NETHERITE_CHESTPLATE, Items.NETHERITE_LEGGINGS, Items.NETHERITE_BOOTS}};
        EquipmentSlot[] slots = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
        for (int i = 0; i < slots.length; i++) {
            if (i == 0 && kind == Kind.EXPLODER) continue;
            m.setItemSlot(slots[i], new ItemStack(sets[rank - 1][i]));
            m.setDropChance(slots[i], 0f);
        }
        if (kind == Kind.HUNTER) Realism.mult(m, Attributes.MOVEMENT_SPEED, 1.1);
        if (kind == Kind.BRUTE || kind == Kind.GUARD) add(m, Attributes.ARMOR, 4);
        String[] titles = {"", "Veteran", "Elite", "Champion"};
        ChatFormatting[] colors = {ChatFormatting.WHITE, ChatFormatting.GREEN, ChatFormatting.AQUA, ChatFormatting.GOLD};
        m.setCustomName(Component.literal("[" + titles[rank] + "] " + (kind == null ? "Minion" : kind.label))
                .withStyle(colors[rank]));
        if (rank >= 3) m.addEffect(new MobEffectInstance(MobEffects.GLOWING, MobEffectInstance.INFINITE_DURATION));
        level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, m.getX(), m.getY() + 1, m.getZ(), 40, 0.4, 0.8, 0.4, 0.08);
        level.playSound(null, m.blockPosition(), SoundEvents.WITHER_SPAWN, SoundSource.HOSTILE, 0.4f, 1.6f);
    }

    // ---- Once a second ----

    static void tick(MinecraftServer server, ServerLevel level, HordeState s, List<ServerPlayer> players) {
        Set<Mob> all = new LinkedHashSet<>();
        for (ServerPlayer p : players) {
            all.addAll(level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(128),
                    m -> m.isAlive() && m.getTags().contains(Realism.CLASSED)));
        }
        EXPLODERS.clear();
        int[] guards = new int[s.hearts.length];
        int counted = 0;
        for (Mob m : all) {
            if (m.getTags().contains(Possess.TAG)) {
                if (m.getTags().contains(Kind.EXPLODER.tag())) EXPLODERS.add(m);
                continue;
            }
            if (m.getTarget() instanceof ServerPlayer) m.setTarget(null);
            if (m.getTags().contains(Realism.BOSS)) {
                bossTick(level, s, players, m);
                continue;
            }
            Kind kind = kindOf(m);
            if (kind == null) continue;
            counted++;
            classTick(level, s, players, m, kind, guards);
            if (kind == Kind.EXPLODER) EXPLODERS.add(m);
        }
        lastCount = counted;
        int max = Infection.heartHealth(s);
        for (int i = 0; i < guards.length; i++) {
            if (guards[i] > 0 && s.hearts[i] != 0 && s.heartHealth[i] > 0) {
                s.heartHealth[i] = Math.min(max, s.heartHealth[i] + Math.min(6, guards[i]));
            }
        }
        structures(server, level, s);
    }

    private static int heartIndex(HordeState s, BlockPos heart) {
        for (int i = 0; i < s.hearts.length; i++) if (s.hearts[i] == heart.asLong()) return i;
        return -1;
    }

    private static void classTick(ServerLevel level, HordeState s, List<ServerPlayer> players, Mob m, Kind kind,
                                  int[] guards) {
        int rank = rank(m);
        BlockPos heart = Realism.nearestHeart(s, m.getX(), m.getZ());
        double heartDistance = heart == null ? 0 : Realism.flat(heart, m.blockPosition());
        Mob enemy = null;
        for (Mob e : Realism.enemiesNear(level, m.getX(), m.getY(), m.getZ(), kind.range)) {
            if (enemy == null || m.distanceToSqr(e) < m.distanceToSqr(enemy)) enemy = e;
        }
        // A Guard that wandered off goes home first, unless an enemy is right next to it.
        if (kind == Kind.GUARD && heart != null && heartDistance > 16 && (enemy == null || m.distanceTo(enemy) > 6)) {
            enemy = null;
        }
        if (kind == Kind.GUARD && heart != null && heartDistance <= 12) {
            int index = heartIndex(s, heart);
            if (index >= 0) guards[index] += rank >= 2 ? 2 : 1;
        }
        if (Realism.seconds % 10 == 0) addXp(m, 1);
        if (m.getTags().contains(READY) && every(m, 2)) {
            level.sendParticles(ParticleTypes.END_ROD, m.getX(), m.getY() + 2.2, m.getZ(), 3, 0.2, 0.2, 0.2, 0.02);
        }
        if (enemy != null) {
            m.setTarget(enemy);
            if (kind == Kind.BRUTE || kind == Kind.GUARD) {
                // Defenders go for the tank.
                if (enemy.getTarget() == null || level.getRandom().nextInt(3) == 0) enemy.setTarget(m);
            }
            if (kind == Kind.HUNTER) m.getNavigation().moveTo(enemy, 1.4);
            if (kind == Kind.EXPLODER) m.getNavigation().moveTo(enemy, 1.25);
            if (every(m, 5)) addXp(m, 1);
            switch (kind) {
                case BRUTE -> {
                    if (rank >= 2 && every(m, 8)) slam(level, m, rank);
                }
                case HUNTER -> {
                    if (rank >= 2 && every(m, 6)) pounce(m, enemy);
                    if (rank >= 3 && m.distanceTo(enemy) < 3.5f) {
                        enemy.addEffect(new MobEffectInstance(MobEffects.WITHER, 60, 0));
                    }
                }
                case SPITTER -> {
                    if (every(m, 3)) spit(level, m, enemy, rank);
                }
                case GUARD -> {
                    if (rank >= 3) thorns(level, m);
                }
                default -> {
                }
            }
            return;
        }
        ServerPlayer owner = Realism.nearestPlayer(players, m);
        if (kind == Kind.GUARD && heart != null) {
            if (heartDistance > 60) {
                m.teleportTo(heart.getX() + 0.5, heart.getY() + 1, heart.getZ() + 0.5);
            } else if (heartDistance > 10) {
                m.getNavigation().moveTo(heart.getX() + 0.5, heart.getY(), heart.getZ() + 0.5, 1.1);
            }
        } else if (owner != null) {
            float distance = m.distanceTo(owner);
            if (distance > 40) m.teleportTo(owner.getX(), owner.getY(), owner.getZ());
            else if (distance > 8) m.getNavigation().moveTo(owner, 1.2);
        }
    }

    private static void slam(ServerLevel level, Mob m, int rank) {
        double radius = rank >= 3 ? 6 : 4;
        List<Mob> hit = Realism.enemiesNear(level, m.getX(), m.getY(), m.getZ(), radius);
        if (hit.isEmpty()) return;
        for (Mob e : hit) {
            e.hurt(level.damageSources().mobAttack(m), rank >= 3 ? 10f : 6f);
            e.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 60, 1));
            if (rank >= 3) e.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 80, 0));
        }
        level.sendParticles(ParticleTypes.EXPLOSION, m.getX(), m.getY() + 0.3, m.getZ(), 3, radius / 3, 0.2, radius / 3, 0);
        level.playSound(null, m.blockPosition(), SoundEvents.ANVIL_USE, SoundSource.HOSTILE, 1f, 0.6f);
    }

    private static void pounce(Mob m, LivingEntity target) {
        double distance = m.distanceTo(target);
        if (distance < 4 || distance > 14) return;
        Vec3 direction = target.position().subtract(m.position()).normalize();
        m.setDeltaMovement(direction.x, 0.45, direction.z);
    }

    private static void spit(ServerLevel level, Mob m, LivingEntity target, int rank) {
        if (m.distanceTo(target) > 20 || !m.hasLineOfSight(target)) return;
        target.hurt(level.damageSources().mobAttack(m), 3f + 2f * rank);
        target.addEffect(new MobEffectInstance(MobEffects.POISON, 60 + 20 * rank, 1));
        if (rank >= 2) target.addEffect(new MobEffectInstance(MobEffects.WITHER, 40, 0));
        for (int step = 1; step <= 6; step++) {
            double t = step / 6.0;
            level.sendParticles(ParticleTypes.ITEM_SLIME, m.getX() + (target.getX() - m.getX()) * t,
                    m.getY() + 1.4 + (target.getY() - m.getY()) * t, m.getZ() + (target.getZ() - m.getZ()) * t,
                    2, 0.05, 0.05, 0.05, 0);
        }
    }

    private static void thorns(ServerLevel level, Mob m) {
        for (Mob e : Realism.enemiesNear(level, m.getX(), m.getY(), m.getZ(), 3)) {
            e.hurt(level.damageSources().mobAttack(m), 2f);
            e.igniteForSeconds(2f);
        }
    }

    /** Every four ticks: an Exploder that touches an enemy blows up. It never breaks blocks. */
    static void fastTick(ServerLevel level) {
        for (Mob m : EXPLODERS) {
            if (!m.isAlive()) continue;
            if (!Realism.enemiesNear(level, m.getX(), m.getY(), m.getZ(), 2.4).isEmpty()) explode(level, m);
        }
    }

    private static void explode(ServerLevel level, Mob m) {
        int rank = rank(m);
        double radius = 3.5 + rank;
        float damage = 16f + 6f * rank;
        for (Mob e : Realism.enemiesNear(level, m.getX(), m.getY(), m.getZ(), radius)) {
            e.hurt(level.damageSources().mobAttack(m), damage);
            if (rank >= 3) e.igniteForSeconds(4f);
        }
        level.sendParticles(ParticleTypes.EXPLOSION, m.getX(), m.getY() + 0.8, m.getZ(), 8, radius / 3, 0.5, radius / 3, 0);
        level.sendParticles(ParticleTypes.FLAME, m.getX(), m.getY() + 0.8, m.getZ(), 30, radius / 3, 0.5, radius / 3, 0.05);
        level.playSound(null, m.blockPosition(), SoundEvents.FIRECHARGE_USE, SoundSource.HOSTILE, 2f, 0.5f);
        XP.remove(m.getUUID());
        m.kill();
    }

    // ---- 2. Infection structures ----

    private static final String[] S_IDS = {"spore", "nest", "watcher", "trap"};
    private static final String[] S_NAMES = {"Spore Tower", "Nest", "Watcher", "Corruption Trap"};
    private static final int[] S_COST = {30, 45, 20, 25};
    private static final int[] S_MAX = {4, 3, 4, 6};
    private static final int[] S_HP = {80, 100, 60, 40};

    private static BlockPos indicator(int t, BlockPos base) {
        return switch (t) {
            case 0, 2 -> base.above(4);
            case 1 -> base.above(2);
            default -> base.below();
        };
    }

    private static Block expected(int t) {
        return switch (t) {
            case 0 -> Blocks.SHROOMLIGHT;
            case 1 -> Blocks.NETHER_WART_BLOCK;
            case 2 -> Blocks.GLOWSTONE;
            default -> Blocks.SOUL_SOIL;
        };
    }

    private static void set(ServerLevel level, BlockPos pos, Block block) {
        level.setBlock(pos, block.defaultBlockState(), 2);
    }

    private static final Direction[] SIDES = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    private static void place(ServerLevel level, int t, BlockPos b) {
        switch (t) {
            case 0 -> {
                for (int y = 0; y < 4; y++) set(level, b.above(y), Blocks.CRIMSON_STEM);
                set(level, b.above(4), Blocks.SHROOMLIGHT);
                for (Direction d : SIDES) set(level, b.above(3).relative(d), Blocks.NETHER_WART_BLOCK);
            }
            case 1 -> {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) set(level, b.offset(dx, 0, dz), Blocks.NETHER_WART_BLOCK);
                }
                set(level, b.above(1), Blocks.NETHER_WART_BLOCK);
                for (Direction d : SIDES) set(level, b.above(1).relative(d), Blocks.NETHER_WART_BLOCK);
                set(level, b.above(2), Blocks.NETHER_WART_BLOCK);
            }
            case 2 -> {
                for (int y = 0; y < 4; y++) set(level, b.above(y), Blocks.BLACKSTONE);
                set(level, b.above(4), Blocks.GLOWSTONE);
            }
            default -> {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) set(level, b.offset(dx, -1, dz), Blocks.SOUL_SOIL);
                }
            }
        }
    }

    private static void demolish(ServerLevel level, int t, BlockPos b) {
        switch (t) {
            case 0, 2 -> {
                for (int y = 0; y <= 4; y++) set(level, b.above(y), Blocks.AIR);
                if (t == 0) for (Direction d : SIDES) set(level, b.above(3).relative(d), Blocks.AIR);
            }
            case 1 -> {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = 0; dy <= 2; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            BlockPos p = b.offset(dx, dy, dz);
                            if (level.getBlockState(p).is(Blocks.NETHER_WART_BLOCK)) set(level, p, Blocks.AIR);
                        }
                    }
                }
            }
            default -> {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) set(level, b.offset(dx, -1, dz), Blocks.NETHERRACK);
                }
            }
        }
    }

    private static int structureCount(HordeState s, int t) {
        int count = 0;
        ListTag list = s.realism.getList("structs", 10);
        for (int i = 0; i < list.size(); i++) if (list.getCompound(i).getInt("t") == t) count++;
        return count;
    }

    static String build(ServerPlayer player, String id) {
        int t = -1;
        for (int i = 0; i < S_IDS.length; i++) if (S_IDS[i].equals(id)) t = i;
        if (t < 0) return "Structures: spore (spreads infection), nest (makes minions), watcher (sees enemies), "
                + "trap (hurts enemies)";
        HordeState s = HordeState.get(player.server);
        ServerLevel level = player.serverLevel();
        BlockPos heart = Realism.nearestHeart(s, player.getX(), player.getZ());
        if (heart == null || Realism.flat(heart, player.blockPosition()) > 64) {
            return "Stand within 64 blocks of one of your hearts.";
        }
        if (structureCount(s, t) >= S_MAX[t]) return "You already have the most " + S_NAMES[t] + "s allowed (" + S_MAX[t] + ").";
        if (s.essence < S_COST[t]) return "A " + S_NAMES[t] + " costs " + S_COST[t] + " essence. You have " + s.essence + ".";
        BlockPos base = player.blockPosition().relative(player.getDirection(), 2);
        if (!level.getBlockState(base.below()).blocksMotion()) return "Face flat, solid ground.";
        for (int dy = 0; dy < 6; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockState state = level.getBlockState(base.offset(dx, dy, dz));
                    if (!state.isAir() && !(state.canBeReplaced() && state.getFluidState().isEmpty())) {
                        return "Not enough room. Face an open, flat spot.";
                    }
                }
            }
        }
        place(level, t, base);
        s.essence -= S_COST[t];
        CompoundTag entry = new CompoundTag();
        entry.putInt("t", t);
        entry.putLong("p", base.asLong());
        entry.putInt("hp", S_HP[t]);
        entry.putInt("n", t == 3 ? 12 : 0);
        Realism.list(s.realism, "structs").add(entry);
        s.setDirty();
        level.playSound(null, base, SoundEvents.WITHER_SPAWN, SoundSource.BLOCKS, 0.6f, 1.4f);
        return S_NAMES[t] + " built.";
    }

    private static void structures(MinecraftServer server, ServerLevel level, HordeState s) {
        ListTag list = Realism.list(s.realism, "structs");
        var random = level.getRandom();
        for (int i = list.size() - 1; i >= 0; i--) {
            CompoundTag e = list.getCompound(i);
            int t = e.getInt("t");
            BlockPos base = BlockPos.of(e.getLong("p"));
            if (!level.hasChunkAt(base)) continue;
            if (!level.getBlockState(indicator(t, base)).is(expected(t))) {
                list.remove(i);
                Realism.broadcast(server, "A " + S_NAMES[t] + " was destroyed!");
                continue;
            }
            double cx = base.getX() + 0.5, cy = base.getY() + 1, cz = base.getZ() + 0.5;
            List<Mob> close = Realism.enemiesNear(level, cx, cy, cz, 3.5);
            int hp = e.getInt("hp");
            hp = close.isEmpty() ? Math.min(S_HP[t], hp + 1) : hp - 4 * close.size();
            if (hp <= 0) {
                demolish(level, t, base);
                list.remove(i);
                Realism.broadcast(server, "Enemies tore down a " + S_NAMES[t] + "!");
                continue;
            }
            e.putInt("hp", hp);
            int n = e.getInt("n");
            switch (t) {
                case 0 -> {
                    for (int k = 0; k < 3; k++) {
                        int x = base.getX() + random.nextInt(25) - 12;
                        int z = base.getZ() + random.nextInt(25) - 12;
                        Infection.claim(level, s, x, z);
                    }
                    level.sendParticles(ParticleTypes.CRIMSON_SPORE, cx, cy + 4, cz, 12, 1.5, 1, 1.5, 0);
                }
                case 1 -> {
                    n++;
                    if (n >= 25) {
                        n = 0;
                        Kind kind = Kind.values()[random.nextInt(Kind.values().length)];
                        int have = 0;
                        for (ServerPlayer p : server.getPlayerList().getPlayers()) have = Math.max(have, countNear(level, p));
                        if (have < cap(s)) {
                            create(level, kind, cx, cy + 3.2, cz);
                            level.sendParticles(ParticleTypes.SOUL, cx, cy + 3, cz, 15, 0.4, 0.4, 0.4, 0.03);
                        }
                    }
                    e.putInt("n", n);
                }
                case 2 -> {
                    List<Mob> seen = Realism.enemiesNear(level, cx, cy, cz, 40);
                    for (Mob m : seen) m.addEffect(new MobEffectInstance(MobEffects.GLOWING, 40, 0, true, false));
                    if (n > 0) n--;
                    if (!seen.isEmpty() && n <= 0) {
                        n = 20;
                        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                            p.displayClientMessage(Component.literal("Watcher sees " + seen.size() + " enemies near "
                                    + base.getX() + ", " + base.getZ()), false);
                        }
                    }
                    e.putInt("n", n);
                    level.sendParticles(ParticleTypes.END_ROD, cx, cy + 4.5, cz, 2, 0.1, 0.1, 0.1, 0.01);
                }
                default -> {
                    List<Mob> victims = Realism.enemiesNear(level, cx, cy, cz, 7);
                    if (!victims.isEmpty() && n > 0) {
                        int struck = 0;
                        for (Mob m : victims) {
                            if (struck++ >= 6) break;
                            m.hurt(level.damageSources().magic(), 5f);
                            m.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 60, 1));
                            m.addEffect(new MobEffectInstance(MobEffects.WITHER, 60, 0));
                        }
                        level.sendParticles(ParticleTypes.SOUL, cx, cy + 0.5, cz, 25, 1.5, 0.3, 1.5, 0.05);
                        n--;
                        e.putInt("n", n);
                        if (n <= 0) {
                            demolish(level, t, base);
                            list.remove(i);
                            Realism.broadcast(server, "A Corruption Trap burned out.");
                        }
                    }
                }
            }
        }
    }

    // ---- 3. Infection bosses ----

    private static final String[] B_IDS = {"colossus", "brood", "king", "queen"};
    private static final String[] B_NAMES = {"Plague Colossus", "Brood Mother", "Hollow King", "Ember Queen"};
    private static final int[] B_COST = {150, 180, 220, 180};

    static String boss(ServerPlayer player, String id) {
        int b = -1;
        for (int i = 0; i < B_IDS.length; i++) if (B_IDS[i].equals(id)) b = i;
        if (b < 0) return "Bosses: colossus (150), brood (180), king (220), queen (180). Each costs essence and only one of each can live.";
        HordeState s = HordeState.get(player.server);
        ServerLevel level = player.serverLevel();
        if (Realism.heartCount(s) == 0) return "Plant a heart first.";
        if (s.essence < B_COST[b]) return "The " + B_NAMES[b] + " costs " + B_COST[b] + " essence. You have " + s.essence + ".";
        for (Entity e : level.getAllEntities()) {
            if (e.isAlive() && e.getTags().contains("nsr_b_" + B_IDS[b])) return "Your " + B_NAMES[b] + " is already alive.";
        }
        EntityType<? extends Mob> type = switch (b) {
            case 0 -> EntityType.RAVAGER;
            case 1 -> EntityType.SPIDER;
            case 2 -> EntityType.WITHER_SKELETON;
            default -> EntityType.BLAZE;
        };
        Mob mob = type.create(level);
        if (mob == null) return "The boss could not form.";
        mob.moveTo(player.getX(), player.getY(), player.getZ(), player.getYRot(), 0f);
        if (b != 1) mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.EVENT, null);
        mob.addTag(Infection.MINION);
        mob.addTag(Realism.CLASSED);
        mob.addTag(Realism.BOSS);
        mob.addTag("nsr_b_" + B_IDS[b]);
        switch (b) {
            case 0 -> {
                Realism.mult(mob, Attributes.MAX_HEALTH, 4.0);
                Realism.mult(mob, Attributes.ATTACK_DAMAGE, 2.0);
                Realism.mult(mob, Attributes.SCALE, 1.4);
                add(mob, Attributes.ARMOR, 10);
                setBase(mob, Attributes.KNOCKBACK_RESISTANCE, 1.0);
            }
            case 1 -> {
                Realism.mult(mob, Attributes.MAX_HEALTH, 12.0);
                Realism.mult(mob, Attributes.ATTACK_DAMAGE, 3.0);
                Realism.mult(mob, Attributes.SCALE, 2.5);
            }
            case 2 -> {
                Realism.mult(mob, Attributes.MAX_HEALTH, 10.0);
                Realism.mult(mob, Attributes.ATTACK_DAMAGE, 2.5);
                Realism.mult(mob, Attributes.SCALE, 1.6);
                add(mob, Attributes.ARMOR, 8);
                mob.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.NETHERITE_HELMET));
                mob.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.NETHERITE_CHESTPLATE));
            }
            default -> {
                Realism.mult(mob, Attributes.MAX_HEALTH, 9.0);
                Realism.mult(mob, Attributes.SCALE, 1.5);
            }
        }
        noDrops(mob);
        mob.setHealth(mob.getMaxHealth());
        mob.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, MobEffectInstance.INFINITE_DURATION));
        mob.addEffect(new MobEffectInstance(MobEffects.GLOWING, MobEffectInstance.INFINITE_DURATION));
        ChatFormatting[] colors = {ChatFormatting.DARK_GREEN, ChatFormatting.DARK_PURPLE, ChatFormatting.DARK_AQUA,
                ChatFormatting.GOLD};
        mob.setCustomName(Component.literal(B_NAMES[b]).withStyle(colors[b]));
        mob.setCustomNameVisible(true);
        mob.setPersistenceRequired();
        level.addFreshEntity(mob);
        s.essence -= B_COST[b];
        s.setDirty();
        Realism.title(player.server, B_NAMES[b].toUpperCase(java.util.Locale.ROOT));
        return "The " + B_NAMES[b] + " has risen to defend your land.";
    }

    private static void bossTick(ServerLevel level, HordeState s, List<ServerPlayer> players, Mob m) {
        int b = -1;
        for (int i = 0; i < B_IDS.length; i++) if (m.getTags().contains("nsr_b_" + B_IDS[i])) b = i;
        if (b < 0) return;
        BlockPos heart = Realism.nearestHeart(s, m.getX(), m.getZ());
        Mob enemy = null;
        for (Mob e : Realism.enemiesNear(level, m.getX(), m.getY(), m.getZ(), 24)) {
            if (enemy == null || m.distanceToSqr(e) < m.distanceToSqr(enemy)) enemy = e;
        }
        if (Realism.seconds % 5 == 0 && m.getHealth() < m.getMaxHealth()) m.heal(4f);
        if (enemy == null) {
            // Defend the territory: stay near a heart, or near the player when there is none.
            if (heart != null && Realism.flat(heart, m.blockPosition()) > 24) {
                m.getNavigation().moveTo(heart.getX() + 0.5, heart.getY(), heart.getZ() + 0.5, 1.0);
            } else if (heart == null) {
                ServerPlayer owner = Realism.nearestPlayer(players, m);
                if (owner != null && m.distanceTo(owner) > 12) m.getNavigation().moveTo(owner, 1.0);
            }
            return;
        }
        m.setTarget(enemy);
        m.getNavigation().moveTo(enemy, 1.15);
        switch (b) {
            case 0 -> {
                if (every(m, 6)) {
                    List<Mob> hit = Realism.enemiesNear(level, m.getX(), m.getY(), m.getZ(), 7);
                    for (Mob e : hit) {
                        e.hurt(level.damageSources().mobAttack(m), 10f);
                        e.setDeltaMovement(e.getDeltaMovement().add(0, 0.7, 0));
                        e.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 40, 1));
                    }
                    if (!hit.isEmpty()) {
                        level.sendParticles(ParticleTypes.EXPLOSION, m.getX(), m.getY() + 0.3, m.getZ(), 6, 2.5, 0.2, 2.5, 0);
                        level.playSound(null, m.blockPosition(), SoundEvents.RAVAGER_ROAR, SoundSource.HOSTILE, 1.5f, 0.6f);
                    }
                }
            }
            case 1 -> {
                if (every(m, 8)) {
                    int temps = level.getEntitiesOfClass(Mob.class, m.getBoundingBox().inflate(40),
                            e -> e.isAlive() && e.getTags().contains("nsr_temp")).size();
                    for (int k = 0; k < 3 && temps + k < 9; k++) {
                        Mob spider = EntityType.CAVE_SPIDER.create(level);
                        if (spider == null) continue;
                        spider.moveTo(m.getX() + k - 1, m.getY() + 0.5, m.getZ() + 1, 0f, 0f);
                        spider.addTag(Infection.MINION);
                        spider.addTag("nsr_temp");
                        Realism.mult(spider, Attributes.MAX_HEALTH, 1.5);
                        spider.setHealth(spider.getMaxHealth());
                        spider.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, MobEffectInstance.INFINITE_DURATION));
                        level.addFreshEntity(spider);
                    }
                }
            }
            case 2 -> {
                if (every(m, 7)) {
                    List<Mob> hit = Realism.enemiesNear(level, m.getX(), m.getY(), m.getZ(), 10);
                    for (Mob e : hit) {
                        e.hurt(level.damageSources().mobAttack(m), 6f);
                        e.addEffect(new MobEffectInstance(MobEffects.WITHER, 100, 1));
                    }
                    if (!hit.isEmpty()) {
                        level.sendParticles(ParticleTypes.SOUL, m.getX(), m.getY() + 1, m.getZ(), 60, 4, 1, 4, 0.05);
                    }
                }
            }
            default -> {
                if (every(m, 7)) {
                    List<Mob> hit = Realism.enemiesNear(level, m.getX(), m.getY(), m.getZ(), 9);
                    for (Mob e : hit) {
                        e.hurt(level.damageSources().mobAttack(m), 6f);
                        e.igniteForSeconds(6f);
                    }
                    if (!hit.isEmpty()) {
                        level.sendParticles(ParticleTypes.FLAME, m.getX(), m.getY() + 1, m.getZ(), 80, 4, 1, 4, 0.05);
                    }
                }
            }
        }
    }
}
