package dev.nightsiege;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;

/**
 * Realism mode: the secret last mode. It is unlocked by beating all eleven trials and then doing a ritual at an
 * Infection Heart. It runs on top of Overlord mode and adds minion classes, structures, bosses, a human resistance,
 * an underground hive, possession, weather, a heart network and the Final Evolution.
 * Everything it saves lives in one tag, HordeState.realism.
 */
public final class Realism {
    /** Every Realism minion (classes and bosses). Infection's own minion leader leaves these alone. */
    static final String CLASSED = "nsr";
    static final String HUMAN = "nsr_human";
    static final String COMMANDER = "nsr_commander";
    static final String FINAL = "nsr_final";
    static final String MARCH = "nsr_march";
    static final String BOSS = "nsr_boss";

    private static final ServerBossEvent FINAL_BAR = new ServerBossEvent(Component.literal("The Final Evolution"),
            BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.NOTCHED_10);
    static int seconds;
    private static boolean active;
    private static double networkMult = 1.0;
    private static int biggestGroup = 1;
    private static long novaReady;

    public static void register() {
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            Possess.endAll(server);
            FINAL_BAR.removeAllPlayers();
            active = false;
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> Possess.end(handler.player));
        // A possessed minion cannot be hit by the player who rides it.
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) ->
                !(source.getEntity() instanceof ServerPlayer && entity.getTags().contains(Possess.TAG)));
        ServerLivingEntityEvents.AFTER_DEATH.register(Realism::onDeath);
    }

    // ---- Small helpers the other Realism files use ----

    static boolean unlocked(HordeState s) {
        return s.realism.getBoolean("unlocked");
    }

    static boolean unlocked(MinecraftServer server) {
        return unlocked(HordeState.get(server));
    }

    /** Realism runs only on top of Overlord mode, and never inside a trial. */
    static boolean on(HordeState s) {
        return s.realism.getBoolean("on") && s.infection && s.overlordMode && s.trial == 0;
    }

    /** A list inside the Realism tag that is safe to edit in place. */
    static ListTag list(CompoundTag tag, String key) {
        if (!tag.contains(key, 9)) tag.put(key, new ListTag());
        return tag.getList(key, 10);
    }

    static void mult(Mob mob, Holder<Attribute> type, double factor) {
        AttributeInstance attribute = mob.getAttribute(type);
        if (attribute != null) attribute.setBaseValue(attribute.getBaseValue() * factor);
    }

    static void title(MinecraftServer server, String text) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(text)));
            p.playNotifySound(SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 64f, 0.7f);
        }
    }

    static void broadcast(MinecraftServer server, String text) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            p.sendSystemMessage(Component.literal("[Night Siege] " + text));
        }
    }

    static int heartCount(HordeState s) {
        int count = 0;
        for (long heart : s.hearts) if (heart != 0) count++;
        return count;
    }

    /** The closest heart to a point, at any distance, or null. */
    static BlockPos nearestHeart(HordeState s, double x, double z) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (long packed : s.hearts) {
            if (packed == 0) continue;
            BlockPos heart = BlockPos.of(packed);
            double dx = heart.getX() + 0.5 - x, dz = heart.getZ() + 0.5 - z;
            double distance = dx * dx + dz * dz;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = heart;
            }
        }
        return best;
    }

    static double flat(BlockPos a, BlockPos b) {
        double dx = a.getX() - b.getX(), dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** An enemy of the infection: a mutated defender, a Purifier or one of the resistance. */
    static boolean isEnemy(Mob mob) {
        if (!mob.isAlive() || mob.getTags().contains(Infection.MINION)) return false;
        return mob.getTags().contains(Infection.MUTATED) || mob.getTags().contains(Infection.PURIFIER)
                || mob.getTags().contains(HUMAN);
    }

    static List<Mob> enemiesNear(ServerLevel level, double x, double y, double z, double radius) {
        return level.getEntitiesOfClass(Mob.class,
                new AABB(x - radius, y - radius, z - radius, x + radius, y + radius, z + radius), Realism::isEnemy);
    }

    static ServerPlayer nearestPlayer(List<ServerPlayer> players, Entity entity) {
        ServerPlayer best = null;
        for (ServerPlayer p : players) {
            if (best == null || p.distanceToSqr(entity) < best.distanceToSqr(entity)) best = p;
        }
        return best;
    }

    // ---- The secret: how Realism mode is found ----

    /** Said once, when the eleventh trial is beaten. */
    static void hint(MinecraftServer server) {
        broadcast(server, "A whisper rises from your hearts: \"Bring the star, the totem and the black ingot to a heart. "
                + "There is one more mode, and only gods may enter.\"");
    }

    /** Throw a Nether Star, a Totem of Undying and a Netherite Ingot next to a heart. */
    private static void ritual(MinecraftServer server, ServerLevel level, HordeState s) {
        if (unlocked(s) || s.trialsDone < 11 || !s.infection) return;
        for (long packed : s.hearts) {
            if (packed == 0) continue;
            BlockPos heart = BlockPos.of(packed);
            if (!level.hasChunkAt(heart)) continue;
            ItemEntity star = null, totem = null, ingot = null;
            for (ItemEntity e : level.getEntitiesOfClass(ItemEntity.class, new AABB(heart).inflate(3))) {
                ItemStack stack = e.getItem();
                if (star == null && stack.is(Items.NETHER_STAR)) star = e;
                else if (totem == null && stack.is(Items.TOTEM_OF_UNDYING)) totem = e;
                else if (ingot == null && stack.is(Items.NETHERITE_INGOT)) ingot = e;
            }
            if (star == null || totem == null || ingot == null) continue;
            take(star);
            take(totem);
            take(ingot);
            s.realism.putBoolean("unlocked", true);
            s.setDirty();
            level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, heart.getX() + 0.5, heart.getY() + 1.5, heart.getZ() + 0.5,
                    120, 0.8, 1.2, 0.8, 0.08);
            level.playSound(null, heart, SoundEvents.WITHER_SPAWN, SoundSource.BLOCKS, 1f, 0.5f);
            title(server, "REALISM");
            broadcast(server, "The star, the totem and the black ingot sink into the heart. The last mode is awake: "
                    + "REALISM. Open the menu (a new Realism button appeared) or use /horde realism.");
            return;
        }
    }

    private static void take(ItemEntity entity) {
        ItemStack stack = entity.getItem();
        stack.shrink(1);
        if (stack.isEmpty()) entity.discard();
    }

    /** Switches Realism mode on or off. Hidden until unlocked. */
    public static String toggle(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        if (!unlocked(s)) return "There is nothing here.";
        boolean now = !s.realism.getBoolean("on");
        s.realism.putBoolean("on", now);
        s.setDirty();
        if (now) {
            broadcast(server, "REALISM MODE ON. Humans fight back, your minions evolve, the weather turns. "
                    + "It needs Infection and Overlord mode to be on.");
            return "Realism mode ON" + (s.infection && s.overlordMode ? "." : ". Turn Infection and Overlord mode on too.");
        }
        Possess.endAll(server);
        FINAL_BAR.removeAllPlayers();
        s.realism.putInt("final", 0);
        discard(server.overworld());
        broadcast(server, "Realism mode off. The resistance goes home.");
        return "Realism mode OFF.";
    }

    /** Removes the human resistance and anything left over from the final. */
    private static void discard(ServerLevel level) {
        List<Entity> found = new ArrayList<>();
        for (Entity e : level.getAllEntities()) {
            if (e.getTags().contains(HUMAN) || e.getTags().contains(FINAL)) found.add(e);
        }
        found.forEach(Entity::discard);
    }

    // ---- Menu and command text ----

    static String status(HordeState s) {
        if (!unlocked(s)) return "";
        if (!on(s)) return "REALISM is OFF.";
        String[] weather = {"clear", "BLOOD RAIN", "PLAGUE FOG", "CRIMSON STORM"};
        int wx = Math.max(0, Math.min(3, s.realism.getInt("wx")));
        return "REALISM  |  Cure " + s.realism.getInt("cure") + "%  |  Outposts "
                + s.realism.getList("outs", 10).size() + "  |  Network " + biggestGroup + "  |  " + weather[wx]
                + (s.realism.getInt("final") == 1 ? "  |  FINAL WAVE " + s.realism.getInt("fw") + "/5" : "")
                + (s.realism.getBoolean("plague") ? "  |  PLAGUE LORD" : "");
    }

    private static String detail(HordeState s) {
        return status(s) + "\nStructures: " + s.realism.getList("structs", 10).size() + "  |  Tunnels: "
                + s.realism.getList("tuns", 10).size() + "  |  Classed minions: " + Legion.count()
                + "\nSummon: brute hunter spitter exploder guard  |  Build: spore nest watcher trap"
                + "\nBosses: colossus brood king queen  |  Also: evolve, tunnel, possess, nova";
    }

    /** /horde realism <action> [what] */
    public static String run(ServerPlayer player, String action, String what) {
        HordeState s = HordeState.get(player.server);
        if (!unlocked(s)) return "There is nothing here.";
        if (action.equals("status")) return detail(s);
        if (!on(s)) return "Turn Realism mode on first. It needs Infection and Overlord mode.";
        if (player.serverLevel() != player.server.overworld()) return "Realism only works in the Overworld.";
        return switch (action) {
            case "summon" -> Legion.summon(player, what);
            case "build" -> Legion.build(player, what);
            case "boss" -> Legion.boss(player, what);
            case "evolve" -> Legion.evolve(player);
            case "tunnel" -> Hive.dig(player);
            case "possess" -> Possess.toggle(player);
            case "nova" -> nova(player, s);
            default -> "Realism actions: summon, build, boss, evolve, tunnel, possess, nova, status";
        };
    }

    // ---- Death: experience for minions, a routed outpost when its commander falls ----

    private static void onDeath(LivingEntity entity, DamageSource source) {
        MinecraftServer server = entity.getServer();
        if (server == null || !(entity.level() instanceof ServerLevel level)) return;
        if (entity instanceof Mob dead && dead.getTags().contains(CLASSED)) Legion.forget(dead);
        HordeState s = HordeState.get(server);
        if (!on(s)) return;
        if (entity.getTags().contains(COMMANDER)) Resistance.routed(server, level, s, entity.blockPosition());
        if (!(entity instanceof Mob victim) || !isEnemy(victim)) return;
        if (source.getEntity() instanceof Mob killer && killer.getTags().contains(CLASSED)) {
            Legion.addXp(killer, victim.getMaxHealth() >= 100 ? 40 : 10);
        }
        // Everyone who watched the fight learns a little.
        for (Mob m : level.getEntitiesOfClass(Mob.class, victim.getBoundingBox().inflate(16),
                other -> other.isAlive() && other.getTags().contains(CLASSED))) {
            Legion.addXp(m, 3);
        }
    }

    // ---- Once a second ----

    static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        ServerLevel level = server.overworld();
        seconds++;
        if (players.isEmpty()) return;
        ritual(server, level, s);
        lord(level, s, players);
        if (seconds % 10 == 0) Possess.cleanup(level);
        if (!on(s)) {
            if (active) {
                active = false;
                FINAL_BAR.removeAllPlayers();
                Possess.endAll(server);
            }
            return;
        }
        active = true;
        if (s.infectionWon) {
            FINAL_BAR.removeAllPlayers();
            return;
        }
        Legion.tick(server, level, s, players);
        Resistance.tick(server, level, s, players);
        Hive.tick(server, level, s);
        network(server, level, s);
        weather(server, level, s, players);
        finalTick(server, level, s, players);
        s.setDirty();
    }

    /** Every tick. */
    static void fastTick(MinecraftServer server) {
        Possess.fastTick(server);
        if (!active) return;
        if (server.getTickCount() % 4 == 0) Legion.fastTick(server.overworld());
    }

    // ---- 8. Heart Network ----

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    /** Hearts within 96 blocks of each other, or joined by a tunnel, form a network. */
    private static void network(MinecraftServer server, ServerLevel level, HordeState s) {
        int n = s.hearts.length;
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        for (int i = 0; i < n; i++) {
            if (s.hearts[i] == 0) continue;
            for (int j = i + 1; j < n; j++) {
                if (s.hearts[j] == 0) continue;
                BlockPos a = BlockPos.of(s.hearts[i]), b = BlockPos.of(s.hearts[j]);
                if (flat(a, b) <= 96 || Hive.connected(s, s.hearts[i], s.hearts[j])) {
                    parent[find(parent, i)] = find(parent, j);
                }
            }
        }
        int[] size = new int[n];
        for (int i = 0; i < n; i++) if (s.hearts[i] != 0) size[find(parent, i)]++;
        biggestGroup = 1;
        for (int i = 0; i < n; i++) biggestGroup = Math.max(biggestGroup, size[i]);
        networkMult = 1.0 + 0.15 * (biggestGroup - 1);
        if (biggestGroup < 2) return;
        int max = Infection.heartHealth(s);
        for (int i = 0; i < n; i++) {
            if (s.hearts[i] == 0) continue;
            int group = size[find(parent, i)];
            if (group < 2) continue;
            BlockPos here = BlockPos.of(s.hearts[i]);
            if (seconds % 2 == 0 && s.heartHealth[i] > 0 && s.heartHealth[i] < max) {
                s.heartHealth[i] = Math.min(max, s.heartHealth[i] + group - 1);
            }
            if (seconds % 5 == 0 && level.hasChunkAt(here)) {
                // A thin line of soul fire to the nearest heart in the same network.
                BlockPos near = null;
                for (int j = 0; j < n; j++) {
                    if (j == i || s.hearts[j] == 0 || find(parent, j) != find(parent, i)) continue;
                    BlockPos other = BlockPos.of(s.hearts[j]);
                    if (near == null || flat(here, other) < flat(here, near)) near = other;
                }
                if (near != null) {
                    for (int step = 1; step < 8; step++) {
                        double t = step / 8.0;
                        level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                                here.getX() + 0.5 + (near.getX() - here.getX()) * t,
                                here.getY() + 2.0 + 1.5 * Math.sin(t * Math.PI),
                                here.getZ() + 0.5 + (near.getZ() - here.getZ()) * t, 1, 0, 0, 0, 0);
                    }
                }
            }
        }
        if (seconds % 30 == 0) {
            s.essence += biggestGroup - 1;
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                p.displayClientMessage(Component.literal("Heart network of " + biggestGroup + ": +"
                        + (biggestGroup - 1) + " essence"), true);
            }
        }
    }

    /** More hearts in one network means faster spreading, and blood rain doubles it. */
    static double spreadMult(HordeState s) {
        if (!on(s)) return 1.0;
        return networkMult * (s.realism.getInt("wx") == 1 ? 2.0 : 1.0);
    }

    /** Losing a heart hurts every heart within 96 blocks, and cuts the tunnels it had. */
    static void heartLost(MinecraftServer server, ServerLevel level, HordeState s, BlockPos lost) {
        if (!on(s)) return;
        int hit = 0;
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] == 0) continue;
            BlockPos other = BlockPos.of(s.hearts[i]);
            if (flat(other, lost) > 96) continue;
            s.heartHealth[i] = Math.max(1, s.heartHealth[i] * 7 / 10);
            s.heartRadius[i] = Math.max(4, s.heartRadius[i] - 8);
            level.sendParticles(ParticleTypes.SOUL, other.getX() + 0.5, other.getY() + 1.5, other.getZ() + 0.5,
                    30, 0.5, 1.0, 0.5, 0.05);
            hit++;
        }
        Hive.heartLost(s, lost.asLong());
        if (hit > 0) broadcast(server, "The Heart Network shudders! " + hit + " nearby heart(s) were weakened.");
    }

    // ---- 7. Infection Weather ----

    private static void weather(MinecraftServer server, ServerLevel level, HordeState s, List<ServerPlayer> players) {
        CompoundTag r = s.realism;
        int wx = r.getInt("wx");
        var random = level.getRandom();
        if (wx != 0) {
            int left = r.getInt("wxLeft") - 1;
            if (left <= 0) {
                r.putInt("wx", 0);
                r.putInt("wxNext", 240 + random.nextInt(240));
                level.setWeatherParameters(6000, 0, false, false);
                broadcast(server, "The weather settles.");
                return;
            }
            r.putInt("wxLeft", left);
            for (ServerPlayer p : players) {
                if (wx == 1) {
                    p.serverLevel().sendParticles(ParticleTypes.CRIMSON_SPORE, p.getX(), p.getY() + 4, p.getZ(),
                            40, 9, 3, 9, 0);
                } else if (wx == 2) {
                    p.serverLevel().sendParticles(ParticleTypes.WHITE_ASH, p.getX(), p.getY() + 2, p.getZ(),
                            40, 9, 2, 9, 0);
                    for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(64),
                            e -> e.isAlive() && e.getTags().contains(HUMAN))) {
                        m.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 60, 1));
                        m.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 60, 0));
                    }
                } else {
                    p.serverLevel().sendParticles(ParticleTypes.SOUL_FIRE_FLAME, p.getX(), p.getY() + 3, p.getZ(),
                            25, 9, 3, 9, 0.01);
                    for (Mob m : level.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(64),
                            e -> e.isAlive() && e.getTags().contains(Infection.MINION))) {
                        m.addEffect(new MobEffectInstance(MobEffects.DAMAGE_BOOST, 60, 1));
                        m.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SPEED, 60, 1));
                        m.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 60, 0));
                    }
                }
            }
            if (wx == 1 && seconds % 10 == 0) s.essence++;
            return;
        }
        int next = r.getInt("wxNext");
        if (next <= 0) {
            r.putInt("wxNext", 200 + random.nextInt(200));
            return;
        }
        r.putInt("wxNext", next - 1);
        if (next - 1 > 0) return;
        int kind = 1 + random.nextInt(3);
        int length = 100 + random.nextInt(60);
        r.putInt("wx", kind);
        r.putInt("wxLeft", length);
        switch (kind) {
            case 1 -> {
                level.setWeatherParameters(0, length * 20 + 200, true, false);
                title(server, "BLOOD RAIN");
                broadcast(server, "Blood Rain falls. The infection spreads twice as fast.");
            }
            case 2 -> {
                title(server, "PLAGUE FOG");
                broadcast(server, "Plague Fog rolls in. The humans are weak and their research stops.");
            }
            default -> {
                level.setWeatherParameters(0, length * 20 + 200, true, true);
                title(server, "CRIMSON STORM");
                broadcast(server, "A Crimson Storm! Your minions are faster, stronger and tougher.");
            }
        }
    }

    // ---- 10. The Final Evolution ----

    /**
     * Called when the infection reaches 100 percent. In Realism mode this does not end the game: it starts
     * the Final Evolution instead. Returns true when Realism has taken over.
     */
    static boolean finalStart(MinecraftServer server, HordeState s) {
        if (!on(s)) return false;
        int state = s.realism.getInt("final");
        if (state == 1) return true;
        s.realism.putInt("final", 1);
        s.realism.putInt("fw", 0);
        s.realism.putInt("ft", 20);
        s.setDirty();
        title(server, "THE FINAL EVOLUTION");
        broadcast(server, "The world is 100% infected, but the whole world is coming for you. Survive 5 waves of "
                + "humans from every direction and keep at least one heart alive. Then you become the PLAGUE LORD.");
        return true;
    }

    private static void finalTick(MinecraftServer server, ServerLevel level, HordeState s, List<ServerPlayer> players) {
        CompoundTag r = s.realism;
        if (r.getInt("final") != 1) {
            FINAL_BAR.removeAllPlayers();
            return;
        }
        int hearts = heartCount(s);
        if (hearts == 0) {
            r.putInt("final", 0);
            FINAL_BAR.removeAllPlayers();
            discard(level);
            title(server, "THE FINAL EVOLUTION FAILED");
            broadcast(server, "Your last heart fell. Plant a new heart and reach 100% again to retry.");
            return;
        }
        int wave = r.getInt("fw");
        int timer = r.getInt("ft") - 1;
        int alive = 0;
        for (Entity e : level.getAllEntities()) if (e.isAlive() && e.getTags().contains(FINAL)) alive++;
        FINAL_BAR.removeAllPlayers();
        players.forEach(FINAL_BAR::addPlayer);
        FINAL_BAR.setName(Component.literal("FINAL EVOLUTION  |  Wave " + Math.max(1, wave) + "/5  |  Humans "
                + alive + "  |  Hearts " + hearts));
        FINAL_BAR.setProgress(Math.min(1f, wave / 5f));
        if (wave < 5) {
            if (timer <= 0) {
                wave++;
                r.putInt("fw", wave);
                timer = wave == 5 ? 180 : 75;
                spawnWave(server, level, s, players, wave);
            }
            r.putInt("ft", timer);
            return;
        }
        r.putInt("ft", timer);
        if ((alive == 0 && timer < 170) || timer <= 0) finalWon(server, level, s, players);
    }

    private static void spawnWave(MinecraftServer server, ServerLevel level, HordeState s,
                                  List<ServerPlayer> players, int wave) {
        int hearts = heartCount(s);
        int per = Math.min(3 + 2 * wave, Math.max(3, 80 / Math.max(1, hearts)));
        int tier = Math.min(3, 1 + wave / 2);
        int made = 0;
        for (long packed : s.hearts) {
            if (packed == 0) continue;
            BlockPos heart = BlockPos.of(packed);
            if (!level.hasChunkAt(heart)) continue;
            for (int i = 0; i < per; i++) {
                Mob m = Resistance.soldier(level, heart.getX(), heart.getZ(), 30, 60, tier, i % 3 == 2, false);
                if (m == null) continue;
                m.addTag(FINAL);
                m.addTag(MARCH);
                made++;
            }
            if (wave >= 3) {
                Mob boss = Resistance.soldier(level, heart.getX(), heart.getZ(), 30, 60, 3, false, true);
                if (boss != null) {
                    boss.addTag(FINAL);
                    boss.addTag(MARCH);
                    made++;
                }
            }
            if (wave == 5) {
                Mob beast = Resistance.beast(level, heart.getX(), heart.getZ(), 30, 60);
                if (beast != null) {
                    beast.addTag(FINAL);
                    beast.addTag(MARCH);
                    made++;
                }
            }
        }
        ServerPlayer target = players.get(level.getRandom().nextInt(players.size()));
        for (int i = 0; i < Math.min(2, wave); i++) Infection.newPurifier(level, s, target);
        title(server, "WAVE " + wave + " OF 5");
        broadcast(server, "Wave " + wave + ": " + made + " humans are marching on your hearts from every direction!");
    }

    private static void finalWon(MinecraftServer server, ServerLevel level, HordeState s, List<ServerPlayer> players) {
        CompoundTag r = s.realism;
        r.putInt("final", 0);
        r.putInt("fw", 0);
        r.putInt("ft", 0);
        r.putBoolean("plague", true);
        FINAL_BAR.removeAllPlayers();
        discard(level);
        s.infected = Math.max(s.infected, Math.max(100, Config.get().infectionGoal));
        s.infectionWon = true;
        s.setDirty();
        title(server, "PLAGUE LORD");
        broadcast(server, "The resistance is broken. You evolved into the ULTIMATE PLAGUE LORD! "
                + "You are now stronger and fireproof forever, and /horde realism nova is yours.");
        Trials.won(server, s);
        for (ServerPlayer p : players) {
            Trials.applyTitle(server, p, s);
            level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, p.getX(), p.getY() + 1, p.getZ(), 80, 0.8, 1.2, 0.8, 0.1);
        }
    }

    // ---- Plague Lord powers ----

    private static void lord(ServerLevel level, HordeState s, List<ServerPlayer> players) {
        if (!s.realism.getBoolean("plague")) return;
        for (ServerPlayer p : players) {
            p.addEffect(new MobEffectInstance(MobEffects.DAMAGE_BOOST, 80, 1, true, false, true));
            p.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 80, 0, true, false, true));
            p.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SPEED, 80, 0, true, false, true));
            p.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 80, 0, true, false, true));
            if (seconds % 2 == 0) {
                p.serverLevel().sendParticles(ParticleTypes.SOUL_FIRE_FLAME, p.getX(), p.getY() + 0.3, p.getZ(),
                        3, 0.4, 0.2, 0.4, 0.01);
            }
        }
    }

    /** The Plague Lord's nova: it kills the enemies around you and heals every heart. */
    private static String nova(ServerPlayer player, HordeState s) {
        if (!s.realism.getBoolean("plague")) return "Only a Plague Lord can do that.";
        long now = player.server.getTickCount();
        if (now < novaReady) return "The nova recharges in " + (novaReady - now) / 20 + " seconds.";
        novaReady = now + 90 * 20;
        ServerLevel level = player.serverLevel();
        int hit = 0;
        for (Mob m : level.getEntitiesOfClass(Mob.class, player.getBoundingBox().inflate(32), Realism::isEnemy)) {
            m.hurt(level.damageSources().playerAttack(player), 150f);
            hit++;
        }
        int max = Infection.heartHealth(s);
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] != 0) s.heartHealth[i] = Math.min(max, s.heartHealth[i] + 100);
        }
        s.essence += 20;
        s.setDirty();
        for (int angle = 0; angle < 360; angle += 10) {
            for (int radius = 4; radius <= 28; radius += 6) {
                level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                        player.getX() + Math.cos(Math.toRadians(angle)) * radius, player.getY() + 0.5,
                        player.getZ() + Math.sin(Math.toRadians(angle)) * radius, 1, 0, 0, 0, 0);
            }
        }
        level.playSound(null, player.blockPosition(), SoundEvents.WARDEN_ROAR, SoundSource.PLAYERS, 1f, 0.5f);
        return "NOVA! " + hit + " enemies hit, hearts healed, +20 essence.";
    }
}
