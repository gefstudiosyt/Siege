package dev.nightsiege;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Random changes to ordinary horde mobs, leaning towards counters for how the players fight. */
public final class Mutations {
    private enum Type {
        ARMORED("Armored", 10, "ranged"),
        REGENERATOR("Regenerating", 20, "covered"),
        TOXIC("Toxic", 30, "melee"),
        CLIMBER("Climbing", 40, "high");

        final String label;
        final int firstDay;
        /** The player tactic that makes this mutation more common. */
        final String counters;

        Type(String label, int firstDay, String counters) {
            this.label = label;
            this.firstDay = firstDay;
            this.counters = counters;
        }

        String tag() {
            return "nightsiege_mut_" + name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    static void roll(ServerLevel level, Mob mob, int day, Set<String> tactics) {
        if (!Config.get().mutations || !(mob instanceof Monster)) return;
        if (!HordeState.get(level.getServer()).apocalypse) return;
        double chance = Math.min(0.4, 0.08 + (day - 10) * 0.003);
        if (level.getRandom().nextDouble() >= chance) return;
        List<Type> options = new ArrayList<>();
        for (Type t : Type.values()) {
            if (day < t.firstDay) continue;
            // Only walkers that cannot already climb get the climbing mutation.
            if (t == Type.CLIMBER && !(mob instanceof Zombie || mob instanceof AbstractSkeleton)) continue;
            options.add(t);
            if (tactics.contains(t.counters)) {
                options.add(t);
                options.add(t);
            }
        }
        if (options.isEmpty()) return;
        Type type = options.get(level.getRandom().nextInt(options.size()));
        mob.addTag(type.tag());
        // Laboratory research: mutants are weaker.
        HordeState state = HordeState.get(level.getServer());
        AttributeInstance health = mob.getAttribute(Attributes.MAX_HEALTH);
        if (health != null && Rooms.has(state, Rooms.Room.LABORATORY)) {
            health.setBaseValue(health.getBaseValue() * (1 - 0.1 * Rooms.level(state)));
        }
        mob.setCustomName(Component.literal(type.label + " ").append(mob.getType().getDescription()));
        if (type == Type.ARMORED) {
            AttributeInstance armor = mob.getAttribute(Attributes.ARMOR);
            if (armor != null) armor.setBaseValue(armor.getBaseValue() + 10);
            AttributeInstance knockback = mob.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
            if (knockback != null) knockback.setBaseValue(0.5);
            if (mob.getItemBySlot(EquipmentSlot.CHEST).isEmpty()) {
                mob.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                mob.setDropChance(EquipmentSlot.CHEST, 0f);
            }
        }
    }

    /** Once a second for each living horde mob. */
    static void tick(ServerLevel level, Mob mob, List<ServerPlayer> players) {
        if (mob.getTags().contains(Type.REGENERATOR.tag()) && !mob.isOnFire()
                && mob.getHealth() < mob.getMaxHealth()) {
            mob.heal(2f);
            level.sendParticles(ParticleTypes.HAPPY_VILLAGER, mob.getX(), mob.getY(1.0), mob.getZ(),
                    5, 0.3, 0.2, 0.3, 0);
        }
        if (mob.getTags().contains(Type.TOXIC.tag())) {
            level.sendParticles(ParticleTypes.ITEM_SLIME, mob.getX(), mob.getY(0.5), mob.getZ(),
                    6, 0.4, 0.4, 0.4, 0);
            for (ServerPlayer p : players) {
                if (p.distanceTo(mob) <= 2.5f) p.addEffect(new MobEffectInstance(MobEffects.POISON, 60));
            }
        }
    }

    /** Every tick, so climbing is smooth. */
    static void climb(Mob mob) {
        if (!mob.horizontalCollision || !mob.getTags().contains(Type.CLIMBER.tag())) return;
        Vec3 motion = mob.getDeltaMovement();
        mob.setDeltaMovement(motion.x, 0.22, motion.z);
        mob.resetFallDistance();
    }

    /** A Toxic mob leaves a poison cloud behind. */
    public static void onDeath(LivingEntity entity) {
        if (!entity.getTags().contains(Type.TOXIC.tag()) || !(entity.level() instanceof ServerLevel level)) return;
        AreaEffectCloud cloud = new AreaEffectCloud(level, entity.getX(), entity.getY(), entity.getZ());
        cloud.setRadius(2.5f);
        cloud.setDuration(100);
        cloud.setWaitTime(10);
        cloud.addEffect(new MobEffectInstance(MobEffects.POISON, 80));
        level.addFreshEntity(cloud);
    }
}
