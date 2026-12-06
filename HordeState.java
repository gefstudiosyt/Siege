package dev.nightsiege;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.*;

/** Campaign progress, saved with the world. */
public final class HordeState extends SavedData {
    /** count = enemy numbers, health and melee = mob stats, gear = equipment tier shift. */
    public enum Level {
        EASY("Easy", 0.6, 0.75, 0.7, -1),
        NORMAL("Normal", 1.0, 1.0, 1.0, 0),
        HARD("Hard", 1.4, 1.35, 1.25, 1),
        NIGHTMARE("Nightmare", 2.0, 1.75, 1.6, 2),
        // Base mode only. All are harder than NIGHTMARE; keep them last and in order.
        BASE_EASY("Base Easy", 2.25, 2.0, 1.8, 2),
        BASE_NORMAL("Base Normal", 2.75, 2.5, 2.25, 3),
        BASE_HARD("Base Hard", 3.5, 3.0, 2.75, 3),
        BASE_NIGHTMARE("Base Nightmare", 4.5, 4.0, 3.5, 4),
        /** A long game: all eight forms, spread evenly over the campaign. */
        BASE_MARATHON("Base Marathon", 3.5, 3.0, 2.75, 3);

        public final String label;
        public final double count, health, melee;
        public final int gear;

        Level(String label, double count, double health, double melee, int gear) {
            this.label = label;
            this.count = count;
            this.health = health;
            this.melee = melee;
            this.gear = gear;
        }

        public boolean isBase() {
            return ordinal() >= BASE_EASY.ordinal();
        }

        /** Skill points for beating a wave: scarcer on harder base difficulties. */
        public int skillPoints() {
            return switch (this) {
                case BASE_EASY -> 3;
                case BASE_NORMAL, BASE_HARD, BASE_MARATHON -> 2;
                default -> 1;
            };
        }

        /** Multiplies the cost of evolving the base: 1 to 4. */
        public int costFactor() {
            if (this == BASE_MARATHON) return 3;
            return isBase() ? ordinal() - BASE_EASY.ordinal() + 1 : 1;
        }

        static Level byName(String name) {
            for (Level l : values()) if (l.name().equals(name)) return l;
            return NORMAL;
        }
    }

    public Level difficulty = Level.NORMAL;
    public Level baseDifficulty = Level.BASE_EASY;
    public long startDay = -1;
    public int lastWaveDay = 0;
    /** Ticks left before the announced wave arrives, or -1. */
    public int warningTicks = -1;
    public int warningDay = 0;
    public boolean completed = false;
    public boolean supplyMode = false;
    public boolean baseMode = false;
    /** 0 means no base has been built yet. */
    public int baseLevel = 0;
    public int basePoints = 0;
    public long basePos = 0;
    public int skillPoints = 0;
    /** Base specialization (0 = none, 1 Military, 2 Fortress, 3 Industrial) and its unlocked skills. */
    public int spec, specTier, lastProductionDay;
    /** Game mode: mutations, new bosses and events, radio, siege warfare, specializations, Last Stand. */
    public boolean apocalypse;
    public boolean infection, infectionWon;
    /** Infection mode with upgrades, powers, minions and Purifiers. */
    public boolean overlordMode;
    public boolean paused;
    /** Trials: unlocked by beating Overlord. trial is the running one (0 = none). */
    public boolean overlordWon, trueOverlord;
    /** How the infection spreads: 0 heart, 1 portal, 2 rift. Harder versions unlock after the first win. */
    public int spreadMode;
    public boolean hardSpread, spreadRevealed, pitBuilt, castleBase, evilMode;
    public final int[] heartTimer = new int[8];
    /** Realism mode: everything it saves (unlock, weather, outposts, structures, tunnels, final challenge). */
    public CompoundTag realism = new CompoundTag();
    public int trial, trialsDone, trialDeadline, spreadLoss;
    public final long[] stations = new long[3];
    public int hordesWon, totalKills, streak, bestStreak, forecastDay;
    /** Rescued survivors per job. weather: 0 calm, 1 acid rain, 2 toxic fog, 3 heat wave. */
    public final int[] survivors = new int[4];
    public int weather, weatherDay, morningDay;
    public final long[] hearts = new long[8];
    public final int[] heartHealth = new int[8], heartRadius = new int[8];
    public int infected, essence, infectionStage;
    /** Infection upgrades: spread, fortitude, brood, corruption, thorns. */
    public final int[] overlord = new int[5];
    public final List<Long> corpses = new ArrayList<>();
    /** The Nemesis; rank 0 means there is none. */
    public String nemesisName = "";
    public int nemesisRank;
    /** Tunnel entrance (0 = none), the day it appeared and the last day a nest was active. */
    public long nestPos;
    public int nestDay, lastNestDay;
    /** Station position of each room (0 = not built), in Rooms.Room order. */
    public final long[] rooms = new long[10];
    public int armoryArrows, samples, prisoners, prisonDay;
    /** Base blocks broken since the last repair. */
    public int wallDamage;
    /** Radio mission: target (0 = none), kills still needed and the last day to finish. */
    public int mission, missionLeft, missionDeadline, lastMissionDay;
    /** Last Stand: the day it begins (0 = not called) and the running phase (0 = none, 1 to 6). */
    public int standStartDay, standPhase, standBreak, standSeconds, standKills, swarmRound, standBest;
    /** In core mode, losing the base core loses the fight. */
    public boolean coreMode = false;
    /** Base type: false is Normal, true is Oritech. */
    public boolean oritechBase = false;
    public int coreDamage = 0;
    /** Night event for the current wave, or empty. */
    public String event = "";
    public int lastEventDay = 0;
    /** Unlocked tiers in each branch: defense, combat, industry, survival. */
    public final int[] skills = new int[4];
    /** Tactics seen in the last wave: "high", "covered", "ranged", "melee". */
    public final Set<String> tactics = new HashSet<>();
    /** One entry per player in supply mode, holding the items set aside for them. */
    public final Map<UUID, List<ItemStack>> stash = new HashMap<>();
    /** Wave days whose rewards a player has not received yet. */
    public final Map<UUID, List<Integer>> owed = new HashMap<>();
    public final List<Horde> hordes = new ArrayList<>();

    private static final SavedData.Factory<HordeState> FACTORY = new SavedData.Factory<>(
            HordeState::new, HordeState::load, DataFixTypes.SAVED_DATA_COMMAND_STORAGE);

    public static HordeState get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, "nightsiege");
    }

    private static HordeState load(CompoundTag tag, HolderLookup.Provider registries) {
        HordeState s = new HordeState();
        s.startDay = tag.getLong("startDay");
        s.difficulty = Level.byName(tag.getString("difficulty"));
        s.lastWaveDay = tag.getInt("lastWaveDay");
        s.warningTicks = tag.getInt("warningTicks");
        s.warningDay = tag.getInt("warningDay");
        s.completed = tag.getBoolean("completed");
        ListTag list = tag.getList("hordes", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) s.hordes.add(Horde.load(list.getCompound(i)));
        s.supplyMode = tag.getBoolean("supplyMode");
        s.baseMode = tag.getBoolean("baseMode");
        Level chosen = Level.byName(tag.getString("baseDifficulty"));
        if (chosen.isBase()) s.baseDifficulty = chosen;
        s.baseLevel = tag.getInt("baseLevel");
        s.basePoints = tag.getInt("basePoints");
        s.basePos = tag.getLong("basePos");
        s.skillPoints = tag.getInt("skillPoints");
        s.apocalypse = tag.getBoolean("apocalypse");
        s.infection = tag.getBoolean("infection");
        int[] savedSurvivors = tag.getIntArray("survivors");
        System.arraycopy(savedSurvivors, 0, s.survivors, 0, Math.min(savedSurvivors.length, s.survivors.length));
        s.weather = tag.getInt("weather");
        s.weatherDay = tag.getInt("weatherDay");
        s.morningDay = tag.getInt("morningDay");
        s.infectionWon = tag.getBoolean("infectionWon");
        s.overlordMode = tag.getBoolean("overlordMode");
        s.paused = tag.getBoolean("paused");
        s.overlordWon = tag.getBoolean("overlordWon");
        s.spreadMode = tag.getInt("spreadMode");
        s.hardSpread = tag.getBoolean("hardSpread");
        s.evilMode = tag.getBoolean("evilMode");
        s.pitBuilt = tag.getBoolean("pitBuilt");
        s.castleBase = tag.getBoolean("castleBase");
        s.realism = tag.getCompound("realism");
        s.spreadRevealed = tag.getBoolean("spreadRevealed");
        int[] savedTimers = tag.getIntArray("heartTimer");
        System.arraycopy(savedTimers, 0, s.heartTimer, 0, Math.min(savedTimers.length, s.heartTimer.length));
        s.trueOverlord = tag.getBoolean("trueOverlord");
        s.trial = tag.getInt("trial");
        s.trialsDone = tag.getInt("trialsDone");
        s.trialDeadline = tag.getInt("trialDeadline");
        s.spreadLoss = tag.getInt("spreadLoss");
        long[] savedStations = tag.getLongArray("stations");
        System.arraycopy(savedStations, 0, s.stations, 0, Math.min(savedStations.length, s.stations.length));
        s.hordesWon = tag.getInt("hordesWon");
        s.totalKills = tag.getInt("totalKills");
        s.streak = tag.getInt("streak");
        s.bestStreak = tag.getInt("bestStreak");
        s.forecastDay = tag.getInt("forecastDay");
        long[] savedHearts = tag.getLongArray("hearts");
        System.arraycopy(savedHearts, 0, s.hearts, 0, Math.min(savedHearts.length, s.hearts.length));
        int[] savedHealth = tag.getIntArray("heartHealth");
        System.arraycopy(savedHealth, 0, s.heartHealth, 0, Math.min(savedHealth.length, s.heartHealth.length));
        int[] savedRadius = tag.getIntArray("heartRadius");
        System.arraycopy(savedRadius, 0, s.heartRadius, 0, Math.min(savedRadius.length, s.heartRadius.length));
        s.infected = tag.getInt("infected");
        s.essence = tag.getInt("essence");
        s.infectionStage = tag.getInt("infectionStage");
        int[] savedOverlord = tag.getIntArray("overlord");
        System.arraycopy(savedOverlord, 0, s.overlord, 0, Math.min(savedOverlord.length, s.overlord.length));
        for (long corpse : tag.getLongArray("corpses")) s.corpses.add(corpse);
        s.nemesisName = tag.getString("nemesisName");
        s.nemesisRank = tag.getInt("nemesisRank");
        long[] savedRooms = tag.getLongArray("rooms");
        System.arraycopy(savedRooms, 0, s.rooms, 0, Math.min(savedRooms.length, s.rooms.length));
        s.armoryArrows = tag.getInt("armoryArrows");
        s.samples = tag.getInt("samples");
        s.prisoners = tag.getInt("prisoners");
        s.prisonDay = tag.getInt("prisonDay");
        s.nestPos = tag.getLong("nestPos");
        s.nestDay = tag.getInt("nestDay");
        s.lastNestDay = tag.getInt("lastNestDay");
        s.spec = tag.getInt("spec");
        s.specTier = tag.getInt("specTier");
        s.lastProductionDay = tag.getInt("lastProductionDay");
        s.wallDamage = tag.getInt("wallDamage");
        s.mission = tag.getInt("mission");
        s.missionLeft = tag.getInt("missionLeft");
        s.missionDeadline = tag.getInt("missionDeadline");
        s.lastMissionDay = tag.getInt("lastMissionDay");
        s.standStartDay = tag.getInt("standStartDay");
        s.standPhase = tag.getInt("standPhase");
        s.standBreak = tag.getInt("standBreak");
        s.standSeconds = tag.getInt("standSeconds");
        s.standKills = tag.getInt("standKills");
        s.swarmRound = tag.getInt("swarmRound");
        s.standBest = tag.getInt("standBest");
        s.coreMode = tag.getBoolean("coreMode");
        s.oritechBase = tag.getBoolean("oritechBase");
        s.coreDamage = tag.getInt("coreDamage");
        s.event = tag.getString("event");
        s.lastEventDay = tag.getInt("lastEventDay");
        int[] unlocked = tag.getIntArray("skills");
        System.arraycopy(unlocked, 0, s.skills, 0, Math.min(unlocked.length, s.skills.length));
        for (String t : tag.getString("tactics").split(",")) if (!t.isEmpty()) s.tactics.add(t);
        ListTag saved = tag.getList("players", Tag.TAG_COMPOUND);
        for (int i = 0; i < saved.size(); i++) {
            CompoundTag p = saved.getCompound(i);
            UUID id = p.getUUID("id");
            if (p.contains("stash")) {
                ListTag items = p.getList("stash", Tag.TAG_COMPOUND);
                List<ItemStack> stacks = new ArrayList<>();
                for (int j = 0; j < items.size(); j++) {
                    ItemStack stack = ItemStack.parseOptional(registries, items.getCompound(j));
                    if (!stack.isEmpty()) stacks.add(stack);
                }
                s.stash.put(id, stacks);
            }
            List<Integer> days = new ArrayList<>();
            for (int day : p.getIntArray("owed")) days.add(day);
            if (!days.isEmpty()) s.owed.put(id, days);
        }
        return s;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putLong("startDay", startDay);
        tag.putString("difficulty", difficulty.name());
        tag.putInt("lastWaveDay", lastWaveDay);
        tag.putInt("warningTicks", warningTicks);
        tag.putInt("warningDay", warningDay);
        tag.putBoolean("completed", completed);
        ListTag list = new ListTag();
        for (Horde h : hordes) list.add(h.save());
        tag.put("hordes", list);
        tag.putBoolean("supplyMode", supplyMode);
        tag.putBoolean("baseMode", baseMode);
        tag.putString("baseDifficulty", baseDifficulty.name());
        tag.putInt("baseLevel", baseLevel);
        tag.putInt("basePoints", basePoints);
        tag.putLong("basePos", basePos);
        tag.putInt("skillPoints", skillPoints);
        tag.putBoolean("apocalypse", apocalypse);
        tag.putBoolean("infection", infection);
        tag.putIntArray("survivors", survivors.clone());
        tag.putInt("weather", weather);
        tag.putInt("weatherDay", weatherDay);
        tag.putInt("morningDay", morningDay);
        tag.putBoolean("infectionWon", infectionWon);
        tag.putBoolean("overlordMode", overlordMode);
        tag.putBoolean("paused", paused);
        tag.putBoolean("overlordWon", overlordWon);
        tag.putInt("spreadMode", spreadMode);
        tag.putBoolean("hardSpread", hardSpread);
        tag.putBoolean("evilMode", evilMode);
        tag.putBoolean("pitBuilt", pitBuilt);
        tag.putBoolean("castleBase", castleBase);
        tag.put("realism", realism);
        tag.putBoolean("spreadRevealed", spreadRevealed);
        tag.putIntArray("heartTimer", heartTimer.clone());
        tag.putBoolean("trueOverlord", trueOverlord);
        tag.putInt("trial", trial);
        tag.putInt("trialsDone", trialsDone);
        tag.putInt("trialDeadline", trialDeadline);
        tag.putInt("spreadLoss", spreadLoss);
        tag.putLongArray("stations", stations.clone());
        tag.putInt("hordesWon", hordesWon);
        tag.putInt("totalKills", totalKills);
        tag.putInt("streak", streak);
        tag.putInt("bestStreak", bestStreak);
        tag.putInt("forecastDay", forecastDay);
        tag.putLongArray("hearts", hearts.clone());
        tag.putIntArray("heartHealth", heartHealth.clone());
        tag.putIntArray("heartRadius", heartRadius.clone());
        tag.putInt("infected", infected);
        tag.putInt("essence", essence);
        tag.putInt("infectionStage", infectionStage);
        tag.putIntArray("overlord", overlord.clone());
        tag.putLongArray("corpses", corpses.stream().mapToLong(Long::longValue).toArray());
        tag.putString("nemesisName", nemesisName);
        tag.putInt("nemesisRank", nemesisRank);
        tag.putLongArray("rooms", rooms.clone());
        tag.putInt("armoryArrows", armoryArrows);
        tag.putInt("samples", samples);
        tag.putInt("prisoners", prisoners);
        tag.putInt("prisonDay", prisonDay);
        tag.putLong("nestPos", nestPos);
        tag.putInt("nestDay", nestDay);
        tag.putInt("lastNestDay", lastNestDay);
        tag.putInt("spec", spec);
        tag.putInt("specTier", specTier);
        tag.putInt("lastProductionDay", lastProductionDay);
        tag.putInt("wallDamage", wallDamage);
        tag.putInt("mission", mission);
        tag.putInt("missionLeft", missionLeft);
        tag.putInt("missionDeadline", missionDeadline);
        tag.putInt("lastMissionDay", lastMissionDay);
        tag.putInt("standStartDay", standStartDay);
        tag.putInt("standPhase", standPhase);
        tag.putInt("standBreak", standBreak);
        tag.putInt("standSeconds", standSeconds);
        tag.putInt("standKills", standKills);
        tag.putInt("swarmRound", swarmRound);
        tag.putInt("standBest", standBest);
        tag.putBoolean("coreMode", coreMode);
        tag.putBoolean("oritechBase", oritechBase);
        tag.putInt("coreDamage", coreDamage);
        tag.putString("event", event);
        tag.putInt("lastEventDay", lastEventDay);
        tag.putIntArray("skills", skills.clone());
        tag.putString("tactics", String.join(",", tactics));
        Set<UUID> ids = new HashSet<>(stash.keySet());
        ids.addAll(owed.keySet());
        ListTag saved = new ListTag();
        for (UUID id : ids) {
            CompoundTag p = new CompoundTag();
            p.putUUID("id", id);
            if (stash.containsKey(id)) {
                ListTag items = new ListTag();
                for (ItemStack stack : stash.get(id)) items.add(stack.save(registries));
                p.put("stash", items);
            }
            p.putIntArray("owed", owed.getOrDefault(id, List.of()).stream().mapToInt(Integer::intValue).toArray());
            saved.add(p);
        }
        tag.put("players", saved);
        return tag;
    }
}
