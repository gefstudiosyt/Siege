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
    /** Runners, Brutes, Screamers and the other special mobs. */
    public boolean specialMobs = true;
    public boolean events = true;
    /** Days to prepare between calling the Last Stand and the siege. */
    public int lastStandPrepDays = 3;
    /** Armored, Regenerating, Toxic and Climbing horde mobs. */
    public boolean mutations = true;
    public boolean radioMissions = true;
    public boolean survivors = true;
    public boolean weather = true;
    public boolean weakPoints = true;
    /** Infection mode: ground columns to corrupt to win, and columns tried per heart per second. */
    public int infectionGoal = 15000;
    public int infectionSpreadPerSecond = 80;
    /** Apocalypse mode: zombies that search, eat corpses, hold grudges and tunnel. */
    public boolean smartZombies = true;
    public boolean corpses = true;
    public boolean nemesis = true;
    public boolean nests = true;
    /** Repairing broken base walls costs cobblestone. */
    public boolean repairsCostMaterials = true;
    public boolean menuItem = true;
    /** Supply mode lets players keep items from these mods. */
    public java.util.List<String> supplyAllowedMods = new java.util.ArrayList<>(java.util.List.of("oritech"));
    /** Horde wall breakers never break blocks from these mods. */
    public java.util.List<String> protectedMods = new java.util.ArrayList<>(java.util.List.of("oritech"));
    /** In base mode, enemies can destroy the lodestone core and defeat you. */
    public boolean baseCore = true;
    /** Each horde arrives in several waves with flags, instead of one stream. */
    public boolean stagedWaves = true;
    public int maxSecondsBetweenWaves = 45;
    public boolean upgradeMaterials = true;
    /** Mobs from other mods, as "modid:mob" -> first day it can appear. */
    public java.util.Map<String, Integer> moddedMobs = new java.util.LinkedHashMap<>();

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
        if (supplyAllowedMods == null) supplyAllowedMods = new java.util.ArrayList<>();
        if (protectedMods == null) protectedMods = new java.util.ArrayList<>();
        daysBetweenHordes = Math.max(1, daysBetweenHordes);
        firstHordeDay = Math.max(1, firstHordeDay);
        warningSeconds = Math.max(0, warningSeconds);
        minSpawnDistance = Math.max(8, minSpawnDistance);
        maxSpawnDistance = Math.max(minSpawnDistance, maxSpawnDistance);
        maxActiveMobs = Math.max(1, maxActiveMobs);
    }
}
