package dev.nightsiege;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.world.BossEvent;

import java.util.*;

/** One invasion against one group of players. */
public final class Horde {
    public record Pending(String type, int equipment) {
        CompoundTag save() {
            CompoundTag t = new CompoundTag();
            t.putString("type", type);
            t.putInt("equipment", equipment);
            return t;
        }

        static Pending load(CompoundTag t) {
            return new Pending(t.getString("type"), t.getInt("equipment"));
        }
    }

    public int day;
    /** Zombies that have tunnelled up during this horde. Not saved. */
    public int emerged;
    public int total;
    /** For the battle report. Not saved. */
    public final Map<UUID, Integer> playerKills = new HashMap<>();
    /** Current wave and wave count; stages is 0 when waves are turned off. */
    public int stage, stages;
    /** Mobs still to be released in this wave, its size, and its age. */
    public int stageLeft, stageSize, stageSeconds;
    /** Fixed when the wave starts. */
    public HordeState.Level difficulty = HordeState.Level.NORMAL;
    /** How the players fought this wave, used to shape the next one. */
    public int seconds, highSeconds, coveredSeconds, rangedKills, meleeKills;
    public final Set<UUID> players = new HashSet<>();
    public final Deque<Pending> queue = new ArrayDeque<>();
    public final Map<UUID, Pending> alive = new HashMap<>();
    /** Seconds each living mob has been missing from the world. Not saved. */
    public final Map<UUID, Integer> missing = new HashMap<>();
    public final ServerBossEvent bar = new ServerBossEvent(
            Component.literal("Horde"), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.PROGRESS);

    public int remaining() {
        return queue.size() + alive.size();
    }

    CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("day", day);
        tag.putInt("total", total);
        tag.putIntArray("waveState", new int[]{stage, stages, stageLeft, stageSize, stageSeconds});
        tag.putIntArray("tactics", new int[]{seconds, highSeconds, coveredSeconds, rangedKills, meleeKills});
        tag.putString("difficulty", difficulty.name());
        ListTag p = new ListTag();
        for (UUID id : players) {
            CompoundTag t = new CompoundTag();
            t.putUUID("id", id);
            p.add(t);
        }
        tag.put("players", p);
        ListTag q = new ListTag();
        for (Pending e : queue) q.add(e.save());
        tag.put("queue", q);
        ListTag a = new ListTag();
        alive.forEach((id, e) -> {
            CompoundTag t = e.save();
            t.putUUID("id", id);
            a.add(t);
        });
        tag.put("alive", a);
        return tag;
    }

    static Horde load(CompoundTag tag) {
        Horde h = new Horde();
        h.day = tag.getInt("day");
        h.total = tag.getInt("total");
        int[] w = tag.getIntArray("waveState");
        if (w.length == 5) {
            h.stage = w[0];
            h.stages = w[1];
            h.stageLeft = w[2];
            h.stageSize = w[3];
            h.stageSeconds = w[4];
        }
        int[] t = tag.getIntArray("tactics");
        if (t.length == 5) {
            h.seconds = t[0];
            h.highSeconds = t[1];
            h.coveredSeconds = t[2];
            h.rangedKills = t[3];
            h.meleeKills = t[4];
        }
        h.difficulty = HordeState.Level.byName(tag.getString("difficulty"));
        ListTag p = tag.getList("players", Tag.TAG_COMPOUND);
        for (int i = 0; i < p.size(); i++) h.players.add(p.getCompound(i).getUUID("id"));
        ListTag q = tag.getList("queue", Tag.TAG_COMPOUND);
        for (int i = 0; i < q.size(); i++) h.queue.add(Pending.load(q.getCompound(i)));
        ListTag a = tag.getList("alive", Tag.TAG_COMPOUND);
        for (int i = 0; i < a.size(); i++) {
            h.alive.put(a.getCompound(i).getUUID("id"), Pending.load(a.getCompound(i)));
        }
        return h;
    }
}
