package dev.nightsiege;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.List;

/** Campaign progress, saved with the world. */
public final class HordeState extends SavedData {
    /** count = enemy numbers, health and melee = mob stats, gear = equipment tier shift. */
    public enum Level {
        EASY("Easy", 0.6, 0.75, 0.7, -1),
        NORMAL("Normal", 1.0, 1.0, 1.0, 0),
        HARD("Hard", 1.4, 1.35, 1.25, 1),
        NIGHTMARE("Nightmare", 2.0, 1.75, 1.6, 2);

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

        static Level byName(String name) {
            for (Level l : values()) if (l.name().equals(name)) return l;
            return NORMAL;
        }
    }

    public Level difficulty = Level.NORMAL;
    public long startDay = -1;
    public int lastWaveDay = 0;
    /** Ticks left before the announced wave arrives, or -1. */
    public int warningTicks = -1;
    public int warningDay = 0;
    public boolean completed = false;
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
        return tag;
    }
}
