package dev.nightsiege;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Kill combos, scrap, Second Wind, the horde tracker and the countdown. */
public final class Perks {
    private static final Set<UUID> USED = new HashSet<>();
    private static final Map<UUID, Long> LAST_KILL = new HashMap<>();
    private static final Map<UUID, Integer> COMBO = new HashMap<>();

    public static void register() {
        // Second Wind: the first deadly hit in a horde leaves you at four hearts instead.
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (!(entity instanceof ServerPlayer p) || amount < p.getHealth()) return true;
            HordeState s = HordeState.get(p.server);
            if (s.infection || s.hordes.isEmpty() || !USED.add(p.getUUID())) return true;
            p.setHealth(8f);
            p.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 200, 1));
            p.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 100, 1));
            p.sendSystemMessage(Component.literal("[Night Siege] SECOND WIND! It only works once per horde."));
            return false;
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (!entity.getTags().contains(HordeManager.TAG) || !(source.getEntity() instanceof ServerPlayer p)) return;
            MinecraftServer server = p.server;
            HordeState s = HordeState.get(server);
            // Scrap: one kill in ten drops iron nuggets.
            if (p.getRandom().nextInt(10) == 0) HordeManager.Supply.give(p, Items.IRON_NUGGET, 3, s.supplyMode);
            // Combo: kills within five seconds of each other build up bonus experience.
            long now = server.getTickCount();
            long last = LAST_KILL.getOrDefault(p.getUUID(), -1000L);
            int combo = now - last <= 100 && now >= last ? COMBO.getOrDefault(p.getUUID(), 0) + 1 : 1;
            LAST_KILL.put(p.getUUID(), now);
            COMBO.put(p.getUUID(), combo);
            if (combo >= 3) {
                p.giveExperiencePoints(combo);
                p.displayClientMessage(Component.literal("COMBO x" + combo), true);
            }
        });
    }

    /** Once a second. */
    static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        if (s.hordes.isEmpty()) USED.clear();
        if (s.warningTicks > 0 && s.warningTicks <= 600) {
            for (ServerPlayer p : players) {
                p.displayClientMessage(Component.literal("Horde arrives in " + s.warningTicks / 20 + " s"), true);
            }
        }
    }

    public static String tracker(ServerPlayer player) {
        HordeState s = HordeState.get(player.server);
        ServerLevel level = player.server.overworld();
        Entity nearest = null;
        for (Horde h : s.hordes) {
            for (UUID id : h.alive.keySet()) {
                Entity e = level.getEntity(id);
                if (e != null && (nearest == null || e.distanceToSqr(player) < nearest.distanceToSqr(player))) nearest = e;
            }
        }
        if (nearest == null) return "No horde enemies are alive.";
        double dx = nearest.getX() - player.getX(), dz = nearest.getZ() - player.getZ();
        String side = Math.abs(dz) >= Math.abs(dx) ? (dz < 0 ? "north" : "south") : (dx < 0 ? "west" : "east");
        return "Nearest enemy: " + Math.round(nearest.distanceTo(player)) + " blocks " + side + ".";
    }
}
