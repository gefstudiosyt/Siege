package dev.nightsiege;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Realism mode, part four: possession. For a minute you ride a zombie or one of your minions and steer it with
 * your movement keys. It fights what it touches, humans ignore a possessed wild zombie, and sneaking lets go.
 */
public final class Possess {
    static final String TAG = "nsr_possessed";
    private static final int DURATION = 60 * 20;
    private static final int COOLDOWN = 30 * 20;

    private static final class Session {
        final UUID mob;
        int ticks = DURATION;
        boolean wasMutated;
        boolean hadNoAi;
        boolean wasInvulnerable;
        Component name;

        Session(UUID mob) {
            this.mob = mob;
        }
    }

    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    private static final Map<UUID, Long> READY = new HashMap<>();

    /** /horde realism possess: start, or stop if you are already possessing. */
    static String toggle(ServerPlayer player) {
        if (SESSIONS.containsKey(player.getUUID())) {
            end(player);
            return "You return to your own body.";
        }
        long now = player.server.getTickCount();
        long ready = READY.getOrDefault(player.getUUID(), 0L);
        if (ready > now) return "Your mind needs " + (ready - now) / 20 + " more seconds to recover.";
        ServerLevel level = player.serverLevel();
        Vec3 look = player.getLookAngle();
        Mob best = null;
        double bestDot = 0.9;
        for (Mob m : level.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(20),
                e -> e.isAlive() && !e.getTags().contains(TAG) && !e.getTags().contains(Realism.HUMAN)
                        && (e instanceof Zombie || e.getTags().contains(Infection.MINION)))) {
            Vec3 to = m.getEyePosition().subtract(player.getEyePosition()).normalize();
            double dot = look.dot(to);
            if (dot > bestDot) {
                bestDot = dot;
                best = m;
            }
        }
        if (best == null) return "Look straight at a zombie or one of your minions (within 20 blocks).";
        Session session = new Session(best.getUUID());
        session.wasMutated = best.getTags().contains(Infection.MUTATED);
        session.hadNoAi = best.isNoAi();
        session.wasInvulnerable = player.isInvulnerable();
        session.name = best.getCustomName();
        best.removeTag(Infection.MUTATED);
        best.addTag(TAG);
        best.setNoAi(true);
        best.setTarget(null);
        best.setCustomName(Component.literal("Possessed " + best.getType().getDescription().getString()));
        if (!player.startRiding(best, true)) {
            best.removeTag(TAG);
            best.setNoAi(session.hadNoAi);
            best.setCustomName(session.name);
            if (session.wasMutated) best.addTag(Infection.MUTATED);
            return "The host resisted. Try again.";
        }
        player.setInvulnerable(true);
        player.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, DURATION + 40, 0, false, false, false));
        SESSIONS.put(player.getUUID(), session);
        return "You possess the " + best.getType().getDescription().getString() + ". Move with WASD, look to turn, "
                + "sneak to let go. 60 seconds. A wild zombie burns out when you leave it.";
    }

    static boolean any() {
        return !SESSIONS.isEmpty();
    }

    /** Ends one player's possession, if there is one. */
    static void end(ServerPlayer player) {
        if (player == null) return;
        Session session = SESSIONS.remove(player.getUUID());
        if (session == null) return;
        Entity found = player.server.overworld().getEntity(session.mob);
        finish(player.server, player, found instanceof Mob m ? m : null, session);
    }

    static void endAll(MinecraftServer server) {
        for (UUID id : new ArrayList<>(SESSIONS.keySet())) {
            Session session = SESSIONS.remove(id);
            if (session == null) continue;
            Entity found = server.overworld().getEntity(session.mob);
            finish(server, server.getPlayerList().getPlayer(id), found instanceof Mob m ? m : null, session);
        }
    }

    private static void finish(MinecraftServer server, ServerPlayer player, Mob mob, Session session) {
        if (player != null) {
            if (mob != null && player.getVehicle() == mob) player.stopRiding();
            player.setInvulnerable(session.wasInvulnerable);
            player.removeEffect(MobEffects.INVISIBILITY);
            READY.put(player.getUUID(), server.getTickCount() + (long) COOLDOWN);
            player.displayClientMessage(Component.literal("You are back in your own body."), true);
        }
        if (mob == null) return;
        mob.removeTag(TAG);
        mob.setNoAi(session.hadNoAi);
        mob.setCustomName(session.name);
        if (session.wasMutated && mob.isAlive()) {
            // A wild zombie is used up.
            if (mob.level() instanceof ServerLevel level) {
                level.sendParticles(ParticleTypes.SOUL, mob.getX(), mob.getY() + 1, mob.getZ(), 25, 0.3, 0.6, 0.3, 0.04);
            }
            mob.kill();
        }
    }

    /** Every tick: steer each possessed host from the rider's keys. */
    static void fastTick(MinecraftServer server) {
        if (SESSIONS.isEmpty()) return;
        ServerLevel level = server.overworld();
        Iterator<Map.Entry<UUID, Session>> it = SESSIONS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Session> entry = it.next();
            Session session = entry.getValue();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            Entity found = level.getEntity(session.mob);
            Mob mob = found instanceof Mob m ? m : null;
            boolean done = player == null || mob == null || !mob.isAlive() || !player.isAlive()
                    || player.getVehicle() != mob || --session.ticks <= 0;
            if (done) {
                it.remove();
                finish(server, player, mob, session);
                continue;
            }
            steer(level, player, mob);
            if (session.ticks % 20 == 0) {
                player.displayClientMessage(Component.literal("Possessing: " + session.ticks / 20
                        + " s left (sneak to leave)"), true);
            }
            if (session.ticks % 10 == 0) strike(level, mob);
        }
    }

    private static void steer(ServerLevel level, ServerPlayer player, Mob mob) {
        double forward = player.zza, strafe = player.xxa;
        double yaw = Math.toRadians(player.getYRot());
        double sin = Math.sin(yaw), cos = Math.cos(yaw);
        double vx = -sin * forward + cos * strafe;
        double vz = cos * forward + sin * strafe;
        double length = Math.sqrt(vx * vx + vz * vz);
        if (length > 1) {
            vx /= length;
            vz /= length;
        }
        AttributeInstance speed = mob.getAttribute(Attributes.MOVEMENT_SPEED);
        double base = 0.2 * Math.max(0.6, Math.min(2.0, (speed == null ? 0.23 : speed.getValue()) / 0.23));
        Vec3 old = mob.getDeltaMovement();
        double y = old.y;
        if (mob.horizontalCollision && length > 0.1) {
            // Walk into a wall to climb it.
            y = Math.max(y, 0.25);
            mob.resetFallDistance();
        }
        mob.setDeltaMovement(vx * base, y, vz * base);
        mob.setYRot(player.getYRot());
        mob.setXRot(player.getXRot());
        mob.setYHeadRot(player.getYRot());
    }

    /** Twice a second the host hits the nearest enemy within reach. */
    private static void strike(ServerLevel level, Mob mob) {
        Mob target = null;
        for (Mob m : Realism.enemiesNear(level, mob.getX(), mob.getY(), mob.getZ(), 2.6)) {
            if (m == mob) continue;
            if (target == null || mob.distanceToSqr(m) < mob.distanceToSqr(target)) target = m;
        }
        if (target == null) return;
        AttributeInstance damage = mob.getAttribute(Attributes.ATTACK_DAMAGE);
        target.hurt(level.damageSources().mobAttack(mob), damage == null ? 4f : (float) damage.getValue());
        mob.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
    }

    /** Frees any host that kept the possessed tag, for example after a crash. */
    static void cleanup(ServerLevel level) {
        Set<UUID> live = new HashSet<>();
        for (Session session : SESSIONS.values()) live.add(session.mob);
        List<Mob> stuck = new ArrayList<>();
        for (Entity e : level.getAllEntities()) {
            if (e instanceof Mob m && m.getTags().contains(TAG) && !live.contains(m.getUUID())) stuck.add(m);
        }
        for (Mob m : stuck) {
            m.removeTag(TAG);
            m.setNoAi(false);
            m.setCustomName(null);
        }
    }
}
