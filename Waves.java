package dev.nightsiege;

import com.google.gson.Gson;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.io.Reader;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads data/nightsiege/waves.json, so datapacks can replace it. */
public final class Waves {
    public static final class Wave {
        public int day;
        public int equipment;
        public Map<String, Integer> mobs = new LinkedHashMap<>();
        /** Not scaled by player count. */
        public Map<String, Integer> bosses = new LinkedHashMap<>();
    }

    private static final class File {
        List<Wave> waves;
    }

    /** The latest wave whose day is not after the requested day. */
    public static Wave forDay(MinecraftServer server, int day) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("nightsiege", "waves.json");
        try (Reader reader = server.getResourceManager().getResourceOrThrow(id).openAsReader()) {
            File file = new Gson().fromJson(reader, File.class);
            Wave best = null;
            Wave earliest = null;
            for (Wave w : file.waves) {
                if (earliest == null || w.day < earliest.day) earliest = w;
                if (w.day <= day && (best == null || w.day > best.day)) best = w;
            }
            return best != null ? best : earliest;
        } catch (Exception e) {
            NightSiege.LOGGER.error("Could not read {}", id, e);
            return null;
        }
    }
}
