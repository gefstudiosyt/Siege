package dev.nightsiege;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.List;

/** Apocalypse mode: survivors to rescue, and dangerous weather. */
public final class Wasteland {
    private static final String STRANDED = "nightsiege_stranded";
    private static final String SAVED = "nightsiege_survivor";
    private static final String[] JOBS = {"Farmer", "Fletcher", "Miner", "Medic"};
    private static final String[] WEATHER = {"Acid Rain", "Toxic Fog", "Heat Wave"};
    private static int seconds;

    /** Three survivors, or six with a Barracks. */
    private static int capacity(HordeState s) {
        return Rooms.has(s, Rooms.Room.BARRACKS) ? 6 : 3;
    }

    private static int count(HordeState s) {
        int total = 0;
        for (int n : s.survivors) total += n;
        return total;
    }

    static String status(HordeState s) {
        return "Survivors: " + count(s) + "/" + capacity(s) + "  |  Weather: "
                + (s.weather == 0 ? "calm" : WEATHER[s.weather - 1]);
    }

    private static int job(Villager villager) {
        for (int i = 0; i < JOBS.length; i++) {
            if (villager.getTags().contains("nightsiege_job" + i)) return i;
        }
        return 0;
    }

    public static void register() {
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (!(player instanceof ServerPlayer p) || !(entity instanceof Villager villager)) {
                return InteractionResult.PASS;
            }
            boolean stranded = villager.getTags().contains(STRANDED);
            if (!stranded && !villager.getTags().contains(SAVED)) return InteractionResult.PASS;
            // Handled once; this also stops the trading screen.
            if (hand != InteractionHand.MAIN_HAND) return InteractionResult.SUCCESS;
            HordeState s = HordeState.get(p.server);
            int job = job(villager);
            if (stranded) rescue(p, s, villager, job);
            else p.sendSystemMessage(Component.literal("[Night Siege] " + JOBS[job]
                    + " survivor. Delivers supplies every morning."));
            return InteractionResult.SUCCESS;
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (!(entity instanceof Villager villager) || !villager.getTags().contains(SAVED)) return;
            MinecraftServer server = entity.getServer();
            if (server == null) return;
            HordeState s = HordeState.get(server);
            int job = job(villager);
            s.survivors[job] = Math.max(0, s.survivors[job] - 1);
            s.setDirty();
            broadcast(server, "A " + JOBS[job] + " survivor has died.");
        });
    }

    private static void rescue(ServerPlayer p, HordeState s, Villager villager, int job) {
        String problem = !s.apocalypse ? "Survivors only matter in Apocalypse mode."
                : !s.baseMode || s.baseLevel == 0 ? "You need a base to take them to."
                : count(s) >= capacity(s) ? "Your base is full. A Barracks makes more room." : null;
        BlockPos base = BlockPos.of(s.basePos);
        ServerLevel level = p.server.overworld();
        if (problem == null && (villager.level() != level || !level.hasChunkAt(base))) {
            problem = "Your base is too far away to send them.";
        }
        if (problem != null) {
            p.sendSystemMessage(Component.literal("[Night Siege] " + problem));
            return;
        }
        villager.removeTag(STRANDED);
        villager.addTag(SAVED);
        villager.setCustomName(Component.literal(JOBS[job]));
        villager.teleportTo(base.getX() + 0.5, base.getY(), base.getZ() + 1.5);
        s.survivors[job]++;
        s.setDirty();
        p.sendSystemMessage(Component.literal("[Night Siege] " + JOBS[job] + " rescued! "
                + count(s) + "/" + capacity(s) + " survivors."));
    }

    /** Places a stranded survivor 40 to 60 blocks from the base. */
    private static BlockPos strand(ServerLevel level, HordeState s) {
        RandomSource random = level.getRandom();
        BlockPos base = BlockPos.of(s.basePos);
        for (int attempt = 0; attempt < 24; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double distance = 40 + random.nextDouble() * 20;
            int x = (int) Math.floor(base.getX() + Math.cos(angle) * distance);
            int z = (int) Math.floor(base.getZ() + Math.sin(angle) * distance);
            if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
            BlockPos pos = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
            Villager villager = EntityType.VILLAGER.create(level);
            if (villager == null) return null;
            villager.moveTo(x + 0.5, pos.getY(), z + 0.5, 0f, 0f);
            if (!level.noCollision(villager) || level.containsAnyLiquid(villager.getBoundingBox())) continue;
            villager.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null);
            villager.addTag(STRANDED);
            villager.addTag("nightsiege_job" + random.nextInt(JOBS.length));
            villager.setCustomName(Component.literal("Stranded Survivor"));
            villager.setCustomNameVisible(true);
            villager.setPersistenceRequired();
            level.addFreshEntity(villager);
            return pos;
        }
        return null;
    }

    public static String testSurvivor(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        if (!s.apocalypse || !s.baseMode || s.baseLevel == 0) return "Needs Apocalypse mode and a base.";
        BlockPos pos = strand(server.overworld(), s);
        if (pos == null) return "No spot found. Go closer to your base.";
        return "A survivor is calling from " + pos.getX() + " " + pos.getY() + " " + pos.getZ()
                + ". Right-click them.";
    }

    public static String testWeather(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        if (!s.apocalypse) return "Turn on Apocalypse mode first.";
        // Cycles through the three kinds.
        begin(server, s, s.weather % WEATHER.length + 1);
        return WEATHER[s.weather - 1] + " started.";
    }

    private static void begin(MinecraftServer server, HordeState s, int kind) {
        s.weather = kind;
        s.weatherDay = HordeManager.currentDay(server);
        s.setDirty();
        if (kind == 1) server.overworld().setWeatherParameters(0, 12000, true, false);
        String advice = kind == 1 ? "Wear a helmet or stay under a roof."
                : kind == 2 ? "Stay indoors." : "Stay in the shade or you will starve faster.";
        broadcast(server, "WEATHER WARNING: " + WEATHER[kind - 1] + ". " + advice);
    }

    /** Runs once a second. */
    static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        seconds++;
        ServerLevel level = server.overworld();
        if (!s.apocalypse) {
            s.weather = 0;
            return;
        }
        if (players.isEmpty()) return;
        int day = HordeManager.currentDay(server);
        long time = level.getDayTime() % 24000L;

        // Weather lasts until the next day.
        if (s.weather != 0 && day > s.weatherDay) {
            if (s.weather == 1) level.setWeatherParameters(12000, 0, false, false);
            s.weather = 0;
            s.setDirty();
            broadcast(server, "The sky is clearing.");
        }

        if (day > s.morningDay && time >= 1000 && time <= 6000) {
            s.morningDay = day;
            s.setDirty();
            if (Config.get().weather && s.weather == 0 && day >= 4 && level.getRandom().nextFloat() < 0.25f) {
                begin(server, s, 1 + level.getRandom().nextInt(WEATHER.length));
            }
            if (Config.get().survivors && s.baseMode && s.baseLevel > 0) {
                deliver(s, players);
                if (count(s) < capacity(s) && day >= 3 && level.getRandom().nextFloat() < 0.35f) {
                    BlockPos pos = strand(level, s);
                    if (pos != null) {
                        broadcast(server, "A survivor is calling for help at X " + pos.getX() + ", Z "
                                + pos.getZ() + ".");
                    }
                }
            }
        }

        if (s.weather == 0) return;
        for (ServerPlayer p : players) {
            if (p.isCreative() || !level.canSeeSky(p.blockPosition())) continue;
            if (s.weather == 1) {
                // Never takes a player below two hearts.
                if (seconds % 4 == 0 && p.getItemBySlot(EquipmentSlot.HEAD).isEmpty() && p.getHealth() > 5f) {
                    p.hurt(level.damageSources().magic(), 1f);
                }
            } else if (s.weather == 2) {
                level.sendParticles(ParticleTypes.SPORE_BLOSSOM_AIR, p.getX(), p.getY() + 1, p.getZ(),
                        60, 6, 2, 6, 0);
                p.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 60, 0, true, false, true));
                if (seconds % 20 == 0) p.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 80));
            } else if (time < 12000) {
                p.addEffect(new MobEffectInstance(MobEffects.HUNGER, 60, 0, true, false, true));
            }
        }
    }

    /** Each saved survivor hands out something every morning. */
    private static void deliver(HordeState s, List<ServerPlayer> players) {
        if (count(s) == 0) return;
        for (ServerPlayer p : players) {
            if (s.survivors[0] > 0) HordeManager.Supply.give(p, Items.BREAD, 4 * s.survivors[0], s.supplyMode);
            if (s.survivors[1] > 0) HordeManager.Supply.give(p, Items.ARROW, 12 * s.survivors[1], s.supplyMode);
            if (s.survivors[2] > 0) HordeManager.Supply.give(p, Items.IRON_INGOT, 3 * s.survivors[2], s.supplyMode);
            if (s.survivors[3] > 0) HordeManager.Supply.give(p, Items.GOLDEN_APPLE, s.survivors[3], s.supplyMode);
            p.sendSystemMessage(Component.literal("[Night Siege] Your survivors delivered supplies."));
        }
    }

    private static void broadcast(MinecraftServer server, String text) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) p.sendSystemMessage(Component.literal(text));
    }
}
