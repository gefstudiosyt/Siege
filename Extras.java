package dev.nightsiege;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

import java.util.List;

/** Pause, horde forecast, milestone rewards, records and the guide. */
public final class Extras {
    private static final String[] GUIDE = {
            "--- Night Siege: how to play ---",
            "Hordes: one comes every few nights. Beat every wave to win rewards.",
            "Base: pick a base difficulty, press Place base, then Evolve it with points.",
            "Apocalypse: mutants, bosses, rooms, survivors, weather, a Nemesis and nests.",
            "Rooms: build a roofed room, face an empty spot, pick it in the Rooms tab.",
            "Radio: right-click the station in your Radio Room.",
            "Last Stand: the final siege, once your base is at its highest form.",
            "Infection: you spread the Nether. Overlord adds upgrades and minions.",
            "Infection changes land for good, so use a spare world.",
            "Pause: stops hordes, weather and spreading until you resume."};

    public static void register() {
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            MinecraftServer server = entity.getServer();
            if (server == null) return;
            HordeState s = HordeState.get(server);
            if (entity instanceof ServerPlayer) {
                s.streak = 0;
                s.setDirty();
            } else if (entity.getTags().contains(HordeManager.TAG) && source.getEntity() instanceof ServerPlayer) {
                s.totalKills++;
                s.setDirty();
            }
        });
    }

    public static String togglePause(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        if (!s.paused && HordeManager.busy(server)) return "You cannot pause during a horde.";
        s.paused = !s.paused;
        s.setDirty();
        return s.paused ? "Night Siege is PAUSED. Nothing new will attack." : "Night Siege has resumed.";
    }

    public static List<String> guide() {
        return List.of(GUIDE);
    }

    public static String records(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        return "Hordes beaten: " + s.hordesWon + "  |  Horde mobs killed: " + s.totalKills
                + "  |  Wins without dying: " + s.streak + " (best " + s.bestStreak + ")"
                + "  |  Last Stand best score: " + s.standBest;
    }

    /** Every fifth victory pays a bonus. */
    static void onWaveWon(HordeState s, List<ServerPlayer> players) {
        s.hordesWon++;
        s.streak++;
        s.bestStreak = Math.max(s.bestStreak, s.streak);
        s.setDirty();
        if (s.hordesWon % 5 != 0) return;
        for (ServerPlayer p : players) {
            HordeManager.Supply.give(p, Items.DIAMOND, 3, s.supplyMode);
            HordeManager.Supply.give(p, Items.GOLDEN_APPLE, 2, s.supplyMode);
            p.sendSystemMessage(Component.literal("[Night Siege] Milestone! " + s.hordesWon
                    + " hordes beaten. Bonus delivered."));
        }
    }

    /** Once a morning, says when the next horde is due. */
    static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        Config c = Config.get();
        if (players.isEmpty() || s.infection || s.standStartDay > 0 || s.standPhase > 0) return;
        if (s.completed && !c.endlessMode) return;
        int day = HordeManager.currentDay(server);
        long time = server.overworld().getDayTime() % 24000L;
        if (day <= s.forecastDay || time < 500 || time > 6000) return;
        s.forecastDay = day;
        s.setDirty();
        for (int ahead = 0; ahead <= c.daysBetweenHordes + c.firstHordeDay; ahead++) {
            int d = day + ahead;
            boolean due = d == c.finalDay
                    || d >= c.firstHordeDay && (d - c.firstHordeDay) % c.daysBetweenHordes == 0;
            if (!due) continue;
            String text = ahead == 0 ? "A horde comes TONIGHT. Get ready."
                    : "Next horde in " + ahead + (ahead == 1 ? " day." : " days.");
            for (ServerPlayer p : players) p.sendSystemMessage(Component.literal("[Night Siege] " + text));
            return;
        }
    }
}
