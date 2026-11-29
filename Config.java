package dev.nightsiege;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** config/nightsiege.json */
public final class Config {
    public int daysBetweenHordes = 2;
    public int firstHordeDay = 2;
    public int finalDay = 100;
    public int warningSeconds = 60;
    public int minSpawnDistance = 30;
    public int maxSpawnDistance = 50;
    public double enemyCountMultiplier = 1.0;
    public double extraPlayerScaling = 0.5;
    public int maxActiveMobs = 80;
    public int playerGroupDistance = 128;
    public boolean blockSleeping = true;
    public boolean sunlightProtection = true;
    public boolean bossBar = true;
    public boolean announcements = true;
    public float equipmentDropChance = 0.03f;
    public int finalWithers = 4;
    public boolean endlessMode = false;
    public boolean adaptiveHordes = true;
    /** Mobs from other mods, as "modid:mob" -> first day it can appear. */
    public java.util.Map<String, Integer> moddedMobs = new java.util.LinkedHashMap<>();
    public boolean adaptiveMobs = true;
    public boolean includeModdedMobs = true;
    public int moddedMobFirstDay = 10;
    /** Extra modded enemies, as a share of the wave size. */
    public double moddedMobShare = 0.15;
    /** Modded mobs with more health than this are treated as bosses and left out. */
    public float moddedMobMaxHealth = 100f;
    /** Entity ids ("somemod:thing") or whole mods ("somemod"). */
    public java.util.List<String> moddedMobBlacklist = new java.util.ArrayList<>();

    private static Config instance = new Config();

    public static Config get() {
        return instance;
    }

    public static void load() {
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        Path path = FabricLoader.getInstance().getConfigDir().resolve("nightsiege.json");
        try {
            if (Files.exists(path)) {
                Config read = gson.fromJson(Files.readString(path), Config.class);
                if (read != null) instance = read;
            }
            instance.sanitize();
            Files.writeString(path, gson.toJson(instance));
        } catch (IOException | RuntimeException e) {
            NightSiege.LOGGER.error("Could not load {}, using defaults", path, e);
            instance = new Config();
        }
    }

    private void sanitize() {
        if (moddedMobs == null) moddedMobs = new java.util.LinkedHashMap<>();
        daysBetweenHordes = Math.max(1, daysBetweenHordes);
        firstHordeDay = Math.max(1, firstHordeDay);
        warningSeconds = Math.max(0, warningSeconds);
        minSpawnDistance = Math.max(8, minSpawnDistance);
        maxSpawnDistance = Math.max(minSpawnDistance, maxSpawnDistance);
        maxActiveMobs = Math.max(1, maxActiveMobs);
        moddedMobShare = Math.max(0, Math.min(1, moddedMobShare));
        if (moddedMobBlacklist == null) moddedMobBlacklist = new java.util.ArrayList<>();
    }
}
