package dev.nightsiege;

import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Trials: ten harder Overlord challenges, each harsher than the last, unlocked by beating Overlord
 * mode. Beating all ten unlocks the secret eleventh, THE INFECTION GOD.
 */
public final class Trials {
    private record Def(String name, String desc, int startEssence, double heart, double radius, double essence,
                        int mutation, int purifiers, int stations, int days, int minHearts, int maxHearts,
                        int heartCost, int spacing, boolean boss) {
    }

    private static final Def[] DEFS = {
            new Def("The First Outbreak", "One Infection Heart only, and very little Essence to begin.",
                    5, 1, 1, 1, 0, 0, 0, 0, 1, 1, 25, 48, false),
            new Def("Fragile Roots", "Hearts have half the health and a short reach. Losing one hurts.",
                    10, 0.5, 0.6, 1, 0, 0, 0, 0, 1, 8, 25, 48, false),
            new Def("Essence Crisis", "Essence is very hard to get. Every upgrade and minion matters.",
                    10, 1, 1, 0.2, 0, 0, 0, 0, 1, 8, 25, 48, false),
            new Def("Mutation Nightmare", "Mutations are far deadlier, and the favoured kind changes over the days.",
                    15, 1, 1, 1, 2, 0, 0, 0, 1, 8, 25, 48, false),
            new Def("Purifier War", "Purifiers hunt your hearts and fight your minions.",
                    15, 1, 1, 1, 0, 2, 0, 0, 1, 8, 25, 48, false),
            new Def("Hearts of Destruction", "Keep three hearts alive. Each one you lose weakens your spread for good.",
                    15, 1, 1, 1, 0, 0, 0, 0, 3, 8, 60, 48, false),
            new Def("The Great Cleansing", "Cleansing stations eat your infection. Smash them before you can spread.",
                    15, 1, 1, 1, 0, 1, 2, 0, 1, 8, 25, 48, false),
            new Def("Broken Hive", "Hearts must be far apart, and losing one isolates the others.",
                    20, 1, 1, 1, 0, 1, 0, 0, 3, 8, 40, 96, false),
            new Def("World Erasure", "An all-out purge: stronger purifiers, less Essence. You have 20 days.",
                    10, 0.8, 0.8, 0.35, 2, 3, 2, 20, 1, 8, 40, 48, false),
            new Def("God of the Plague", "Everything at once. One very weak heart, almost no Essence, a final enemy "
                    + "that hunts your hearts. You have 24 days.",
                    0, 0.3, 0.7, 0.15, 3, 4, 3, 24, 1, 3, 60, 48, true),
            new Def("The Infection God", "The secret trial. Nothing is spared. You have 20 days.",
                    0, 0.25, 0.6, 0.1, 4, 5, 3, 20, 3, 3, 80, 64, true)};

    private static final String[] SHORT = {"Outbreak", "Roots", "Crisis", "Mutation", "Purifier", "Hearts",
            "Cleansing", "Hive", "Erasure", "Plague God", "Infection God"};
    private static final String SLAYER = "nightsiege_slayer";
    private static int seconds;
    private static long confirmUntil;
    private static int confirmTrial;

    public static String name(int n) {
        return n >= 1 && n <= DEFS.length ? DEFS[n - 1].name : "?";
    }

    public static String shortName(int n) {
        return n >= 1 && n <= SHORT.length ? SHORT[n - 1] : "?";
    }

    public static String desc(int n) {
        return n >= 1 && n <= DEFS.length ? DEFS[n - 1].desc : "";
    }

    private static Def def(HordeState s) {
        return s.infection && s.overlordMode && s.trial >= 1 && s.trial <= DEFS.length ? DEFS[s.trial - 1] : null;
    }

    // ---- Rules used by Infection ----

    static double heartMult(HordeState s) {
        Def d = def(s);
        return d == null ? Spread.heartMult(s) : d.heart;
    }

    static double radius(HordeState s) {
        Def d = def(s);
        return d == null ? Spread.radius(s) : d.radius;
    }

    static int essence(HordeState s, int base, RandomSource random) {
        Def d = def(s);
        return d == null ? Spread.essence(s, base, random) : (int) Math.floor(base * d.essence + random.nextDouble());
    }

    static int mutation(HordeState s) {
        Def d = def(s);
        return d == null ? Spread.mutation(s) : d.mutation;
    }

    static int maxHearts(HordeState s) {
        Def d = def(s);
        return d == null ? Spread.maxHearts(s) : d.maxHearts;
    }

    static int heartCost(HordeState s, boolean first) {
        Def d = def(s);
        return first ? 0 : d == null ? Spread.cost(s) : d.heartCost;
    }

    static int spacing(HordeState s) {
        Def d = def(s);
        return d == null ? Spread.spacing(s) : d.spacing;
    }

    private static int stationsAlive(HordeState s) {
        int count = 0;
        for (long station : s.stations) if (station != 0) count++;
        return count;
    }

    /** How strongly the infection spreads right now, from 0 to 1. */
    static double spread(HordeState s, int hearts) {
        Def d = def(s);
        if (d == null) return Spread.spread(s);
        double factor = Math.max(0.2, 1 - s.spreadLoss / 100.0);
        if (d.minHearts > 1) factor *= Math.min(1.0, hearts / (double) d.minHearts);
        if (stationsAlive(s) > 0) factor *= 0.35;
        return factor;
    }

    static String pick(ServerLevel level, String[] mutations) {
        HordeState s = HordeState.get(level.getServer());
        Def d = def(s);
        if (d != null && d.mutation >= 2 && level.getRandom().nextFloat() < 0.6f) {
            return mutations[(HordeManager.currentDay(level.getServer()) / 3) % mutations.length];
        }
        return mutations[level.getRandom().nextInt(mutations.length)];
    }

    /** Ash makes every trial defender tougher. */
    static void empower(ServerLevel level, Mob mob) {
        if (def(HordeState.get(level.getServer())) == null) return;
        AttributeInstance health = mob.getAttribute(Attributes.MAX_HEALTH);
        if (health != null) health.setBaseValue(health.getBaseValue() * (1.25 + 0.1 * HordeState.get(level.getServer()).trial));
        if (mob instanceof Zombie && !mob.hasCustomName()) mob.setCustomName(Component.literal("Ash Zombie"));
    }

    static void heartLost(HordeState s) {
        Def d = def(s);
        if (d == null) return;
        if (d.minHearts > 1) s.spreadLoss = Math.min(80, s.spreadLoss + 15);
        if (d.spacing >= 96) {
            for (int i = 0; i < s.hearts.length; i++) {
                if (s.hearts[i] != 0) s.heartRadius[i] = Math.max(4, s.heartRadius[i] * 3 / 4);
            }
        }
    }

    static String label(MinecraftServer server, HordeState s) {
        Def d = def(s);
        if (d == null) return "";
        String text = "Trial " + s.trial + ": " + d.name + "  |  ";
        if (d.days > 0) text += Math.max(0, s.trialDeadline - HordeManager.currentDay(server) + 1) + " days left  |  ";
        return text;
    }

    // ---- Starting and finishing ----

    public static void register() {
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                applyTitle(server, handler.player, HordeState.get(server)));
    }

    public static String start(MinecraftServer server, String what) {
        HordeState s = HordeState.get(server);
        if (what.equals("stop")) {
            if (s.trial == 0) return "No trial is running.";
            Infection.shutdown(server);
            return "The trial is over. Changed land stays changed.";
        }
        if (!s.overlordWon) return "Beat Overlord mode first. Then the Trials unlock.";
        int n;
        try {
            n = Integer.parseInt(what);
        } catch (NumberFormatException e) {
            return "Use /horde trial <1-" + (s.trialsDone >= 10 ? 11 : 10) + "> or /horde trial stop";
        }
        if (n < 1 || n > DEFS.length) return "There is no trial " + n + ".";
        if (n == 11 && s.trialsDone < 10) return "That trial is a secret. Beat the first ten.";
        if (n > s.trialsDone + 1) return "Beat trial " + (s.trialsDone + 1) + " first.";
        if (HordeManager.busy(server)) return "Wait until the current horde is over.";
        long now = server.getTickCount();
        if (confirmTrial != n || now > confirmUntil || confirmUntil - now > 600) {
            confirmTrial = n;
            confirmUntil = now + 600;
            return "TRIAL " + n + ": " + DEFS[n - 1].name + ". " + DEFS[n - 1].desc
                    + " This resets your hearts, essence and upgrades, and changes more land for good. "
                    + "Press again within 30 seconds to start.";
        }
        confirmUntil = 0;
        confirmTrial = 0;
        Def d = DEFS[n - 1];
        ServerLevel level = server.overworld();
        for (long heart : s.hearts) {
            BlockPos pos = BlockPos.of(heart);
            if (heart != 0 && level.hasChunkAt(pos) && Infection.isHeart(level.getBlockState(pos))) {
                level.removeBlock(pos, false);
            }
        }
        for (long station : s.stations) {
            BlockPos pos = BlockPos.of(station);
            if (station != 0 && level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.SEA_LANTERN)) {
                level.removeBlock(pos, false);
            }
        }
        Infection.discard(server, true);
        java.util.Arrays.fill(s.hearts, 0L);
        java.util.Arrays.fill(s.heartHealth, 0);
        java.util.Arrays.fill(s.heartRadius, 0);
        java.util.Arrays.fill(s.overlord, 0);
        java.util.Arrays.fill(s.stations, 0L);
        s.infected = 0;
        s.infectionStage = 0;
        s.infectionWon = false;
        s.spreadLoss = 0;
        s.essence = d.startEssence;
        s.trial = n;
        s.trialDeadline = d.days > 0 ? HordeManager.currentDay(server) + d.days : 0;
        s.infection = true;
        s.overlordMode = true;
        s.apocalypse = false;
        s.standStartDay = 0;
        s.mission = 0;
        s.setDirty();
        title(server, "TRIAL " + n);
        broadcast(server, "TRIAL " + n + ": " + d.name + ". " + d.desc + " Plant your heart with the Infect tab.");
        return "Trial " + n + " started.";
    }

    /** Called when the infection reaches 100 percent. */
    static void won(MinecraftServer server, HordeState s) {
        if (s.trial == 0) Spread.won(server, s);
        if (s.trial == 0) {
            if (s.overlordMode && !s.overlordWon) {
                s.overlordWon = true;
                s.setDirty();
                broadcast(server, "You beat the hardest game mode ever... or did you? "
                        + "Check the menu. Something new is waiting there.");
            }
            return;
        }
        int n = s.trial;
        if (n <= s.trialsDone) {
            broadcast(server, "Trial " + n + " beaten again. No new rewards.");
            return;
        }
        s.trialsDone = n;
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        for (ServerPlayer p : players) reward(p, s, n);
        broadcast(server, "TRIAL " + n + " BEATEN: " + DEFS[n - 1].name + "! Rewards delivered.");
        if (n == 10) {
            s.trueOverlord = true;
            broadcast(server, "You are the TRUE OVERLORD! New heart look, a new servant mutation and a "
                    + "secret eleventh trial are unlocked.");
        }
        if (n == 11) {
            broadcast(server, "You are THE INFECTION GOD.");
            Realism.hint(server);
        }
        s.setDirty();
        for (ServerPlayer p : players) applyTitle(server, p, s);
    }

    private static void reward(ServerPlayer p, HordeState s, int n) {
        HordeManager.Supply.give(p, Items.DIAMOND, 2 * n, s.supplyMode);
        if (n >= 5) HordeManager.Supply.give(p, Items.NETHERITE_SCRAP, n / 2, s.supplyMode);
        if (n == 1) {
            String[] names = {"Helmet", "Chestplate", "Leggings", "Boots"};
            net.minecraft.world.item.Item[] items = {Items.LEATHER_HELMET, Items.LEATHER_CHESTPLATE,
                    Items.LEATHER_LEGGINGS, Items.LEATHER_BOOTS};
            for (int i = 0; i < items.length; i++) {
                ItemStack stack = new ItemStack(items[i]);
                stack.set(DataComponents.CUSTOM_NAME, Component.literal("Ashen " + names[i]));
                stack.set(DataComponents.DYED_COLOR, new DyedItemColor(0x4A4A4A, false));
                if (!p.getInventory().add(stack)) p.drop(stack, false);
            }
            p.sendSystemMessage(Component.literal("[Night Siege] You got the Ashen armor set. "
                    + "Wearing all four pieces protects you from ash storms and fire."));
        }
        if (n == 10) {
            HordeManager.Supply.give(p, Items.NETHER_STAR, 1, s.supplyMode);
            HordeManager.Supply.give(p, Items.NETHERITE_INGOT, 4, s.supplyMode);
        }
        if (n == 11) {
            HordeManager.Supply.give(p, Items.TOTEM_OF_UNDYING, 2, s.supplyMode);
            HordeManager.Supply.give(p, Items.NETHERITE_INGOT, 8, s.supplyMode);
        }
    }

    /** A chat and name-tag title for the True Overlord and the Infection God. */
    static void applyTitle(MinecraftServer server, ServerPlayer p, HordeState s) {
        if (!s.trueOverlord) return;
        Scoreboard board = server.getScoreboard();
        PlayerTeam team = board.getPlayerTeam("ns_title");
        if (team == null) team = board.addPlayerTeam("ns_title");
        // Never pull a player out of a team they chose.
        if (p.getTeam() != null && !"ns_title".equals(p.getTeam().getName())) return;
        boolean god = s.trialsDone >= 11;
        boolean lord = s.realism.getBoolean("plague");
        team.setPlayerPrefix(Component.literal(lord ? "[Plague Lord] " : god ? "[Infection God] " : "[True Overlord] ")
                .withStyle(god || lord ? ChatFormatting.DARK_RED : ChatFormatting.DARK_PURPLE));
        board.addPlayerToTeam(p.getScoreboardName(), team);
    }

    // ---- Once a second while a trial runs ----

    static void tick(MinecraftServer server, ServerLevel level, HordeState s, List<ServerPlayer> players) {
        Def d = def(s);
        if (d == null) return;
        seconds++;
        if (d.days > 0 && HordeManager.currentDay(server) > s.trialDeadline) {
            broadcast(server, "TIME IS UP! The world purged your infection. The trial is failed.");
            title(server, "TRIAL FAILED");
            Infection.shutdown(server);
            return;
        }
        ash(level, players);
        if (stationsOn(d)) stations(server, level, s, d);
        if (d.purifiers > 0) {
            ServerPlayer target = players.get(level.getRandom().nextInt(players.size()));
            int present = level.getEntitiesOfClass(Mob.class, target.getBoundingBox().inflate(96),
                    m -> m.isAlive() && m.getTags().contains(Infection.PURIFIER)).size();
            if (seconds % Math.max(15, 75 - 12 * d.purifiers) == 0 && present < 2 + d.purifiers) {
                Infection.newPurifier(level, s, target);
            }
            if (d.purifiers >= 2) hunt(level, s, players, Infection.PURIFIER, 3);
        }
        if (d.boss && Infection.percent(s) >= 50) {
            ServerPlayer target = players.get(level.getRandom().nextInt(players.size()));
            boolean present = !level.getEntitiesOfClass(Mob.class, target.getBoundingBox().inflate(128),
                    m -> m.isAlive() && m.getTags().contains(SLAYER)).isEmpty();
            if (!present && seconds % 90 == 0) {
                Infection.spawn(level, s, target, EntityType.RAVAGER, 3, "The Plague Slayer");
                for (Mob m : level.getEntitiesOfClass(Mob.class, target.getBoundingBox().inflate(64),
                        mob -> mob.hasCustomName() && "The Plague Slayer".equals(mob.getCustomName().getString()))) {
                    m.addTag(SLAYER);
                    AttributeInstance health = m.getAttribute(Attributes.MAX_HEALTH);
                    if (health != null) health.setBaseValue(health.getBaseValue() * 3);
                    m.setHealth(m.getMaxHealth());
                }
                broadcast(server, "The Plague Slayer is hunting your hearts!");
            }
            hunt(level, s, players, SLAYER, 12);
        }
    }

    private static boolean stationsOn(Def d) {
        return d.stations > 0;
    }

    /** Ash storms: two minutes in every five. */
    private static void ash(ServerLevel level, List<ServerPlayer> players) {
        int phase = seconds % 300;
        if (phase == 0) broadcastTo(players, "An ash storm rolls in. Visibility drops.");
        if (phase == 120) broadcastTo(players, "The ash storm passes.");
        if (phase >= 120) return;
        for (ServerPlayer p : players) {
            level.sendParticles(ParticleTypes.WHITE_ASH, p.getX(), p.getY() + 2, p.getZ(), 40, 6, 3, 6, 0);
            if (fullyAshen(p)) {
                p.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 60, 0, true, false, true));
            } else if (level.canSeeSky(p.blockPosition())) {
                p.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 80, 0, true, false, false));
            }
        }
    }

    private static boolean fullyAshen(ServerPlayer p) {
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            if (!p.getItemBySlot(slot).getHoverName().getString().startsWith("Ashen ")) return false;
        }
        return true;
    }

    private static void stations(MinecraftServer server, ServerLevel level, HordeState s, Def d) {
        int alive = 0;
        for (int i = 0; i < s.stations.length; i++) {
            if (s.stations[i] == 0) continue;
            BlockPos pos = BlockPos.of(s.stations[i]);
            if (!level.hasChunkAt(pos)) {
                alive++;
                continue;
            }
            if (!level.getBlockState(pos).is(Blocks.SEA_LANTERN)) {
                s.stations[i] = 0;
                s.essence += 10;
                s.setDirty();
                broadcast(server, "A cleansing station was destroyed! +10 essence.");
                continue;
            }
            alive++;
            for (int n = 0; n < 6; n++) {
                Infection.cleanse(level, s, pos.getX() + level.getRandom().nextInt(21) - 10,
                        pos.getZ() + level.getRandom().nextInt(21) - 10);
            }
            level.sendParticles(ParticleTypes.END_ROD, pos.getX() + 0.5, pos.getY() + 1.5, pos.getZ() + 0.5,
                    8, 0.3, 1.0, 0.3, 0.02);
        }
        if (alive >= d.stations || seconds % 30 != 0) return;
        long heart = 0;
        for (long h : s.hearts) if (h != 0) heart = h;
        if (heart == 0) return;
        BlockPos center = BlockPos.of(heart);
        for (int attempt = 0; attempt < 12; attempt++) {
            double angle = level.getRandom().nextDouble() * Math.PI * 2;
            double distance = 30 + level.getRandom().nextDouble() * 15;
            int x = (int) Math.floor(center.getX() + Math.cos(angle) * distance);
            int z = (int) Math.floor(center.getZ() + Math.sin(angle) * distance);
            if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
            BlockPos pos = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
            if (!level.getBlockState(pos).canBeReplaced() || !level.getBlockState(pos.below()).blocksMotion()) continue;
            for (int i = 0; i < s.stations.length; i++) {
                if (s.stations[i] != 0) continue;
                level.setBlock(pos, Blocks.SEA_LANTERN.defaultBlockState(), 3);
                s.stations[i] = pos.asLong();
                s.setDirty();
                broadcast(server, "A cleansing station appeared at X " + x + ", Z " + z
                        + ". Destroy it before it eats your infection.");
                return;
            }
        }
    }

    /** Sends tagged mobs at the nearest heart, and damages it when they arrive. */
    private static void hunt(ServerLevel level, HordeState s, List<ServerPlayer> players, String tag, int damage) {
        Set<UUID> seen = new HashSet<>();
        for (ServerPlayer p : players) {
            for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(96),
                    mob -> mob.isAlive() && mob.getTags().contains(tag))) {
                if (!seen.add(m.getUUID())) continue;
                int best = -1;
                double bestDistance = Double.MAX_VALUE;
                for (int i = 0; i < s.hearts.length; i++) {
                    if (s.hearts[i] == 0) continue;
                    double distance = Vec3.atBottomCenterOf(BlockPos.of(s.hearts[i])).distanceToSqr(m.position());
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = i;
                    }
                }
                if (best < 0) continue;
                Vec3 at = Vec3.atBottomCenterOf(BlockPos.of(s.hearts[best]));
                m.getNavigation().moveTo(at.x, at.y, at.z, 1.2);
                if (bestDistance < 12) {
                    s.heartHealth[best] -= damage;
                    s.setDirty();
                }
            }
        }
    }

    private static void title(MinecraftServer server, String text) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(text)));
            p.playNotifySound(SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 64f, 0.5f);
        }
    }

    private static void broadcast(MinecraftServer server, String text) {
        broadcastTo(server.getPlayerList().getPlayers(), text);
    }

    private static void broadcastTo(List<ServerPlayer> players, String text) {
        for (ServerPlayer p : players) p.sendSystemMessage(Component.literal(text));
    }

    /** What the status command says. */
    public static String status(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        if (!s.overlordWon) return "Trials are locked. Beat Overlord mode first.";
        return "Trials beaten: " + s.trialsDone + "/10" + (s.trialsDone >= 10 ? " (secret 11th unlocked)" : "")
                + (s.trial > 0 ? "  |  Now running: " + name(s.trial) : "")
                + (s.trueOverlord ? "  |  Title: " + (s.trialsDone >= 11 ? "Infection God" : "True Overlord") : "");
    }
}
