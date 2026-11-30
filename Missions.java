package dev.nightsiege;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.Items;

import java.util.List;

/** Radio missions: a hunting job that must be finished before the end of the next day. */
public final class Missions {
    private static final String[] TARGETS = {"zombies", "skeletons", "spiders", "creepers"};
    private static final int[] COUNTS = {12, 8, 8, 4};

    public static String status(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        if (s.mission == 0) return "The radio is quiet.";
        return "Radio mission: " + s.missionLeft + " more " + TARGETS[s.mission - 1]
                + " to kill, before day " + (s.missionDeadline + 1) + ".";
    }

    /** Runs once a second. */
    static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        if (!Config.get().radioMissions || players.isEmpty()) return;
        int day = HordeManager.currentDay(server);
        if (s.mission != 0) {
            if (day > s.missionDeadline) {
                s.mission = 0;
                s.setDirty();
                broadcast(players, "[Radio] Too late. The mission is lost.");
            }
            return;
        }
        long time = server.overworld().getDayTime() % 24000L;
        if (!s.apocalypse || day < 3 || day <= s.lastMissionDay || time < 1000 || time > 6000 || HordeManager.busy(server)) return;
        s.lastMissionDay = day;
        s.setDirty();
        if (server.overworld().getRandom().nextFloat() < 0.4f) offer(server);
    }

    public static String offer(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        s.mission = 1 + server.overworld().getRandom().nextInt(TARGETS.length);
        s.missionLeft = COUNTS[s.mission - 1];
        s.missionDeadline = HordeManager.currentDay(server) + 1;
        s.setDirty();
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        broadcast(players, "[Radio] ...survivors need help. " + status(server));
        for (ServerPlayer p : players) {
            p.playNotifySound(SoundEvents.BELL_BLOCK, SoundSource.PLAYERS, 1f, 1.6f);
        }
        return "A new radio mission has arrived.";
    }

    public static void onDeath(LivingEntity entity, ServerPlayer killer) {
        MinecraftServer server = killer.server;
        HordeState s = HordeState.get(server);
        boolean counts = switch (s.mission) {
            case 1 -> entity instanceof Zombie;
            case 2 -> entity instanceof AbstractSkeleton;
            case 3 -> entity instanceof Spider;
            case 4 -> entity instanceof Creeper;
            default -> false;
        };
        if (!counts) return;
        s.missionLeft--;
        s.setDirty();
        if (s.missionLeft > 0) {
            killer.displayClientMessage(Component.literal("Radio mission: " + s.missionLeft + " left"), true);
            return;
        }
        s.mission = 0;
        if (s.baseMode) s.skillPoints++;
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        for (ServerPlayer p : players) {
            HordeManager.Supply.give(p, Items.IRON_INGOT, 6, s.supplyMode);
            HordeManager.Supply.give(p, Items.BREAD, 8, s.supplyMode);
            HordeManager.Supply.give(p, Items.ARROW, 16, s.supplyMode);
            HordeManager.Supply.give(p, Items.GOLDEN_APPLE, 1, s.supplyMode);
        }
        broadcast(players, "[Radio] Mission complete! Supplies delivered"
                + (s.baseMode ? " and +1 skill point." : "."));
    }

    private static void broadcast(List<ServerPlayer> players, String text) {
        for (ServerPlayer p : players) p.sendSystemMessage(Component.literal(text));
    }
}
