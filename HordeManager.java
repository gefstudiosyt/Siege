package dev.nightsiege;

import net.minecraft.core.particles.ParticleTypes;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.breeze.Breeze;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.*;

public final class HordeManager {
    public static final String TAG = "nightsiege_horde";
    private static final int NIGHT_START = 13000;
    private static final int SPAWNS_PER_SECOND = 12;
    private static final int MISSING_LIMIT_SECONDS = 60;
    /** Old copies of respawned mobs, removed on the next tick. */
    private static final List<Entity> STALE = new ArrayList<>();
    private static int ticks;

    public static int currentDay(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        long worldDay = server.overworld().getDayTime() / 24000L;
        if (s.startDay < 0 || worldDay < s.startDay) {
            s.startDay = worldDay;
            s.setDirty();
        }
        return (int) (worldDay - s.startDay) + 1;
    }

    public static boolean busy(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        return s.warningTicks >= 0 || !s.hordes.isEmpty() || s.standPhase > 0;
    }

    public static void tick(MinecraftServer server) {
        STALE.forEach(Entity::discard);
        STALE.clear();

        HordeState s = HordeState.get(server);
        Supply.tick(server, s);
        if (s.paused) {
            Infection.hideBar();
            return;
        }
        if (server.overworld().getDifficulty() == Difficulty.PEACEFUL) {
            s.hordes.forEach(h -> h.bar.removeAllPlayers());
            return;
        }
        List<ServerPlayer> players = overworldPlayers(server);
        Events.lengthenNight(server, s);

        if (s.warningTicks >= 0 && !players.isEmpty()) {
            if (s.warningTicks % 200 == 0 && s.warningTicks > 0) {
                announce(players, "Horde arrives in " + s.warningTicks / 20 + " seconds");
            }
            if (s.warningTicks-- == 0) start(server, s.warningDay);
            s.setDirty();
        }

        for (Horde h : s.hordes) {
            for (UUID id : h.alive.keySet()) {
                if (server.overworld().getEntity(id) instanceof Mob mob) Mutations.climb(mob);
            }
        }

        Infection.climb();
        Realism.fastTick(server);

        if (++ticks % 20 != 0) return;
        Infection.tick(server, s, players);
        Realism.tick(server, s, players);
        Missions.tick(server, s, players);
        Extras.tick(server, s, players);
        Perks.tick(server, s, players);
        Infected.tick(server, s, players);
        Rooms.tick(server, s, players);
        Wasteland.tick(server, s, players);
        WeakPoints.tick(server, s, players);
        if (!busy(server)) checkSchedule(server, s, players);
        if (!busy(server)) Events.daytime(server, s, players);
        if (s.baseMode && s.baseLevel > 0) Base.tick(server, s, players);
        // May end the hordes, so it runs before they are looped over.
        Core.tick(server, s, players);
        Stand.tick(server, s, players);
        for (Iterator<Horde> it = s.hordes.iterator(); it.hasNext(); ) {
            Horde h = it.next();
            update(server, s, h, players);
            if (h.remaining() == 0) {
                h.bar.removeAllPlayers();
                it.remove();
                // Last Stand phases have their own rewards and progression.
                if (s.standPhase > 0) {
                    Stand.phaseCleared(s, members(h, players));
                    continue;
                }
                learn(s, h);
                report(h, members(h, players));
                if (s.hordes.isEmpty()) s.event = "";
                if (s.baseMode) {
                    Base.onWaveWon(server, s, h, members(h, players));
                }
                Rooms.onWaveWon(s);
                Extras.onWaveWon(s, members(h, players));
                if (s.supplyMode) {
                    for (UUID id : h.players) s.owed.computeIfAbsent(id, k -> new ArrayList<>()).add(h.day);
                }
                announce(members(h, players), "The horde has been defeated!");
                if (h.day >= Config.get().finalDay && s.hordes.isEmpty() && !s.completed) {
                    s.completed = true;
                    announce(server.getPlayerList().getPlayers(), "Challenge complete: you survived the final horde!");
                }
            }
            s.setDirty();
        }
    }

    private static void checkSchedule(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        Config c = Config.get();
        int day = currentDay(server);
        // Infection mode has its own enemies.
        if (s.infection) return;
        // No ordinary hordes while preparing for the Last Stand.
        if (s.standStartDay > 0) return;
        if (players.isEmpty() || day <= s.lastWaveDay || day < c.firstHordeDay) return;
        if (s.completed && !c.endlessMode) return;

        // If the final day was missed (e.g. an earlier horde was still alive), it is still owed.
        boolean overdueFinal = !s.completed && day > c.finalDay;
        boolean scheduled = (day - c.firstHordeDay) % c.daysBetweenHordes == 0 || day == c.finalDay;
        if (!scheduled && !overdueFinal) return;

        long time = server.overworld().getDayTime() % 24000L;
        boolean command = Rooms.has(s, Rooms.Room.COMMAND);
        int warning = c.warningSeconds * 20 * (command ? 2 : 1);
        if (time < NIGHT_START - warning || time >= 23000) return;

        s.lastWaveDay = day;
        s.warningDay = overdueFinal ? c.finalDay : day;
        s.warningTicks = warning;
        s.setDirty();
        announce(players, "Day " + s.warningDay + ": a horde is approaching!");
        s.event = Events.rollNight(server, s, s.warningDay);
        if (!s.event.isEmpty()) announce(players, Events.warning(s.event));
        if (command) {
            announce(players, intel(server, s, players.size()));
            announce(players, "Weak points: " + WeakPoints.report(server));
        }
        for (ServerPlayer p : players) {
            p.playNotifySound(SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 64f, 1f);
        }
    }

    /** What the Command Room can tell about the coming night. */
    private static String intel(MinecraftServer server, HordeState s, int players) {
        Config c = Config.get();
        Waves.Wave wave = Waves.forDay(server, Math.min(s.warningDay, c.finalDay));
        if (wave == null) return "Command Room: no intel.";
        HordeState.Level difficulty = s.baseMode ? s.baseDifficulty : s.difficulty;
        double scale = Spread.castleMult(s) * c.enemyCountMultiplier * difficulty.count * (1 + c.extraPlayerScaling * (players - 1));
        int total = 0;
        for (int count : wave.mobs.values()) total += (int) Math.round(count * scale);
        String text = "Command Room: at least " + total + " enemies expected.";
        int day = s.warningDay;
        if (day >= 24 && day % 20 == 4) text += " The Breacher is with them.";
        if (day >= 34 && day % 20 == 14) text += " The Mother is with them.";
        if (s.nemesisRank > 0) text += " " + s.nemesisName + " has been sighted.";
        if (Infected.nestReady(server, s)) text += " Expect diggers from the nest.";
        return text;
    }

    public static void start(MinecraftServer server, int day) {
        Config c = Config.get();
        HordeState s = HordeState.get(server);
        s.warningTicks = -1;
        s.setDirty();
        Waves.Wave wave = Waves.forDay(server, Math.min(day, c.finalDay));
        if (wave == null) return;

        boolean nemesisAdded = false;
        for (List<ServerPlayer> group : group(overworldPlayers(server))) {
            Horde h = new Horde();
            h.day = day;
            s.coreDamage = 0;
            if (Core.active(s)) Core.restore(server.overworld(), s);
            h.difficulty = s.baseMode ? s.baseDifficulty : s.difficulty;
            group.forEach(p -> h.players.add(p.getUUID()));

            double scale = Spread.castleMult(s) * c.enemyCountMultiplier * h.difficulty.count * (1 + c.extraPlayerScaling * (group.size() - 1));
            if (day > c.finalDay) scale *= 1 + (day - c.finalDay) / 50.0;
            List<Horde.Pending> mobs = new ArrayList<>();
            for (Map.Entry<String, Integer> e : wave.mobs.entrySet()) {
                int count = (int) Math.round(e.getValue() * scale);
                int gear = wave.equipment == 0 ? 0 : Math.max(1, Math.min(4, wave.equipment + h.difficulty.gear));
                for (int i = 0; i < count; i++) mobs.add(new Horde.Pending(e.getKey(), gear));
            }
            for (Map.Entry<String, Integer> e : c.moddedMobs.entrySet()) {
                ResourceLocation modded = ResourceLocation.tryParse(e.getKey());
                // Entries for mods that are not installed are ignored.
                if (modded == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(modded) || day < e.getValue()) continue;
                int count = (int) Math.max(1, Math.round(Math.min(8, 2 + (day - e.getValue()) / 10) * scale));
                for (int i = 0; i < count; i++) mobs.add(new Horde.Pending(e.getKey(), 0));
            }
            if (c.adaptiveHordes) adapt(s, mobs, day, wave.equipment, group);

            if (c.specialMobs) addSpecials(s, h, mobs, day, scale, group.size());
            Events.addToWave(s.event, h, mobs, day, scale);
            int drawn = WeakPoints.noise(server, s);
            for (int i = 0; i < drawn; i++) mobs.add(new Horde.Pending("minecraft:zombie", 0));
            Collections.shuffle(mobs);

            // Bosses go first so the active-mob cap never holds them back.
            if (day == c.finalDay) {
                for (int i = 0; i < c.finalWithers; i++) h.queue.add(new Horde.Pending("minecraft:wither", i % 4 + 100));
            } else {
                wave.bosses.forEach((type, count) -> {
                    for (int i = 0; i < count; i++) h.queue.add(new Horde.Pending(type, 0));
                });
            }
            if (c.specialMobs) {
                if (day >= 50 && day % 10 == 0) h.queue.add(new Horde.Pending(Variant.WARDEN_MUTANT.id(), 0));
                if (day == 70 || day == 90 || day == c.finalDay) h.queue.add(new Horde.Pending(Variant.SIEGE_TITAN.id(), 0));
                // Days 24, 44, 64... and 34, 54, 74...
                if (s.apocalypse && day >= 24 && day % 20 == 4) h.queue.add(new Horde.Pending(Variant.BREACHER.id(), 0));
                if (s.apocalypse && day >= 34 && day % 20 == 14) h.queue.add(new Horde.Pending(Variant.MOTHER.id(), 0));
            }
            if (!nemesisAdded && s.apocalypse && c.nemesis && s.nemesisRank > 0) {
                h.queue.add(new Horde.Pending(Variant.NEMESIS.id(), 0));
                nemesisAdded = true;
            }
            h.queue.addAll(mobs);
            if (c.stagedWaves) {
                // More waves as the days go on. Bosses wait at the back for the final one.
                h.stages = Math.min(8, 3 + day / 20);
                List<Horde.Pending> bosses = h.queue.stream().filter(HordeManager::isBoss).toList();
                h.queue.removeIf(HordeManager::isBoss);
                h.queue.addAll(bosses);
            }
            h.total = h.queue.size();
            s.hordes.add(h);
            announce(group, "The day " + day + " horde is here: " + h.total + " enemies!");
        }
    }

    /** For testing: a horde containing only one boss. */
    public static String testBoss(MinecraftServer server, String name) {
        Variant v = Variant.byId("nightsiege:" + name);
        if (v != Variant.BREACHER && v != Variant.MOTHER && v != Variant.NEMESIS) {
            return "Bosses: breacher, mother, nemesis";
        }
        stop(server);
        HordeState s = HordeState.get(server);
        List<ServerPlayer> players = overworldPlayers(server);
        if (players.isEmpty()) return "A player must be in the Overworld.";
        Horde h = new Horde();
        h.day = currentDay(server);
        h.difficulty = s.baseMode ? s.baseDifficulty : s.difficulty;
        players.forEach(p -> h.players.add(p.getUUID()));
        h.queue.add(new Horde.Pending(v.id(), 0));
        h.total = 1;
        if (v == Variant.NEMESIS && s.nemesisRank == 0) Infected.createNemesis(server, s);
        s.coreDamage = 0;
        if (Core.active(s)) Core.restore(server.overworld(), s);
        s.hordes.add(h);
        s.setDirty();
        return v.label + " is coming.";
    }

    public static String toggleApocalypse(MinecraftServer server) {
        if (busy(server)) return "You cannot change the game mode during a horde.";
        HordeState s = HordeState.get(server);
        if (s.infection) return "Turn Infection mode off first.";
        s.apocalypse = !s.apocalypse;
        if (!s.apocalypse) {
            s.standStartDay = 0;
            s.mission = 0;
        }
        s.setDirty();
        String text = s.apocalypse
                ? "APOCALYPSE mode ON: mutations, new bosses and events, radio missions, siege warfare, "
                        + "specializations and The Last Stand."
                : "Apocalypse mode OFF. Your base and progress are kept.";
        announce(server.getPlayerList().getPlayers(), text);
        return "Game mode: " + (s.apocalypse ? "Apocalypse" : "Normal");
    }

    public static void stop(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        for (Horde h : s.hordes) {
            h.bar.removeAllPlayers();
            for (UUID id : h.alive.keySet()) {
                for (ServerLevel level : server.getAllLevels()) {
                    Entity e = level.getEntity(id);
                    if (e != null) STALE.add(e);
                }
            }
        }
        // Mobs in unloaded chunks are removed when they next load.
        s.hordes.clear();
        s.warningTicks = -1;
        s.standStartDay = 0;
        s.standPhase = 0;
        s.standBreak = 0;
        s.event = "";
        s.setDirty();
    }

    private static void update(MinecraftServer server, HordeState s, Horde h, List<ServerPlayer> players) {
        Config c = Config.get();
        ServerLevel level = server.overworld();

        // Late joiners near a member share that horde.
        for (ServerPlayer p : players) {
            if (s.hordes.stream().noneMatch(o -> o.players.contains(p.getUUID()))
                    && members(h, players).stream().anyMatch(m -> m.distanceTo(p) <= c.playerGroupDistance)) {
                h.players.add(p.getUUID());
            }
        }
        List<ServerPlayer> group = members(h, players);

        h.bar.removeAllPlayers();
        if (group.isEmpty()) return;
        if (c.bossBar) {
            group.forEach(h.bar::addPlayer);
            h.bar.setName(Component.literal("Day " + h.day + " Horde: " + h.remaining() + " enemies left"));
            h.bar.setProgress(h.total == 0 ? 0f : Math.min(1f, h.remaining() / (float) h.total));
            if (s.standPhase > 0) {
                h.bar.setName(Component.literal("THE LAST STAND - " + Stand.PHASES[s.standPhase - 1]
                        + (s.standPhase < 6 ? "  " + h.remaining() + " left" : "")));
            }
            if (h.stages > 0) {
                // The bar fills as you progress; the squares show waves, with flags on the huge ones.
                StringBuilder track = new StringBuilder();
                for (int i = 1; i <= h.stages; i++) {
                    track.append(isFlag(h, i) ? "\u2691" : i <= h.stage ? "\u25A0" : "\u25A1");
                }
                h.bar.setName(Component.literal("Day " + h.day + "  Wave " + h.stage + "/" + h.stages
                        + "  " + track + "  " + h.remaining() + " left"));
                h.bar.setProgress(h.total == 0 ? 0f
                        : Math.max(0f, Math.min(1f, 1f - h.remaining() / (float) h.total)));
            }
        }

        RandomSource random = level.getRandom();
        h.seconds++;
        if (s.event.equals("blackout") && h.seconds % 15 == 1) {
            for (ServerPlayer p : group) p.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 120));
        }
        if (group.stream().anyMatch(p -> level.canSeeSky(p.blockPosition())
                && heightAboveGround(level, p) >= 4)) h.highSeconds++;
        if (group.stream().anyMatch(p -> !level.canSeeSky(p.blockPosition()))) h.coveredSeconds++;
        for (UUID id : new ArrayList<>(h.alive.keySet())) {
            Entity e = level.getEntity(id);
            if (e instanceof Mob mob && mob.isAlive()) {
                h.missing.remove(id);
                ServerPlayer target = nearest(group, mob);
                // Bring back stragglers.
                if (mob.distanceTo(target) > c.maxSpawnDistance + 40) {
                    BlockPos pos = findSpot(level, target, mob, h.alive.get(id).type());
                    if (pos != null) mob.teleportTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
                }
                if (Infected.escape(level, s, mob)) continue;
                // Special mobs have their own tricks; ordinary zombies hunt.
                if (Variant.of(mob) != null || !Infected.hunt(level, s, mob, target)) aggro(mob, target);
                ability(level, s, h, mob, target, group);
                Mutations.tick(level, mob, group);
                if (s.event.equals("bloodmoon")) {
                    mob.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SPEED, 40, 0, false, false));
                    mob.addEffect(new MobEffectInstance(MobEffects.DAMAGE_BOOST, 40, 0, false, false));
                }
            } else if (h.missing.merge(id, 1, Integer::sum) > MISSING_LIMIT_SECONDS) {
                // Stuck in an unloaded chunk or another dimension: spawn a replacement.
                h.queue.addFirst(h.alive.remove(id));
                h.stageLeft++;
                h.missing.remove(id);
            }
        }

        // A mature nest sends zombies up inside the defences.
        if (h.emerged < 8 && h.seconds % 20 == 10 && Infected.nestReady(server, s)) {
            emerge(level, s, h, group.get(random.nextInt(group.size())));
        }

        if (h.stages > 0) advanceWave(h, group);
        int budget = Math.min(SPAWNS_PER_SECOND, h.queue.size());
        for (int i = 0; i < budget && h.alive.size() < c.maxActiveMobs && !h.queue.isEmpty(); i++) {
            if (h.stages > 0 && h.stageLeft <= 0) break;
            Horde.Pending next = h.queue.poll();
            if (h.stages > 0 && h.stage < h.stages && isBoss(next)) {
                h.queue.addLast(next);
                continue;
            }
            ServerPlayer target = group.get(random.nextInt(group.size()));
            if (!spawn(level, h, next, target)) h.queue.addLast(next);
            else h.stageLeft--;
        }
    }

    /** Returns false if it should be retried later. */
    private static boolean spawn(ServerLevel level, Horde h, Horde.Pending pending, ServerPlayer target) {
        return spawn(level, h, pending, target, null);
    }

    /** forced is the exact spawn block, or null to find one at a distance. */
    private static boolean spawn(ServerLevel level, Horde h, Horde.Pending pending, ServerPlayer target,
                                 BlockPos forced) {
        Variant variant = Variant.byId(pending.type());
        ResourceLocation id = ResourceLocation.tryParse(variant == null ? pending.type() : variant.base);
        Optional<EntityType<?>> type = id == null ? Optional.empty() : BuiltInRegistries.ENTITY_TYPE.getOptional(id);
        Entity entity = null;
        try {
            if (type.isPresent()) entity = type.get().create(level);
        } catch (Exception e) {
            NightSiege.LOGGER.warn("Could not create {}", pending.type(), e);
        }
        if (!(entity instanceof Mob mob)) {
            NightSiege.LOGGER.warn("Skipping unknown or non-mob entity {}", pending.type());
            if (entity != null) entity.discard();
            return true;
        }

        // Size must be set before looking for a spot, so large mobs do not spawn inside blocks.
        if (variant != null) {
            AttributeInstance size = mob.getAttribute(Attributes.SCALE);
            if (size != null) size.setBaseValue(variant.size);
            mob.refreshDimensions();
        }

        BlockPos pos;
        if (forced != null) {
            pos = forced;
        } else if (mob instanceof WitherBoss && pending.equipment() >= 100) {
            // Final withers: north, south, east, west.
            int[][] dirs = {{0, -1}, {0, 1}, {1, 0}, {-1, 0}};
            int[] d = dirs[(pending.equipment() - 100) % 4];
            int x = target.getBlockX() + d[0] * Config.get().minSpawnDistance;
            int z = target.getBlockZ() + d[1] * Config.get().minSpawnDistance;
            if (!level.hasChunkAt(new BlockPos(x, 0, z))) return false;
            int y = Math.max(level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z), target.getBlockY()) + 4;
            pos = new BlockPos(x, y, z);
        } else {
            pos = findSpot(level, target, mob, pending.type());
        }
        if (pos == null) return false;

        mob.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, level.getRandom().nextFloat() * 360f, 0f);
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null);
        mob.addTag(TAG);
        mob.setPersistenceRequired();
        Equipment.apply(level, mob, pending.equipment() >= 100 ? 0 : pending.equipment());
        AttributeInstance follow = mob.getAttribute(Attributes.FOLLOW_RANGE);
        if (follow != null && follow.getBaseValue() < 80) follow.setBaseValue(80);
        if (mob instanceof AbstractPiglin piglin) piglin.setImmuneToZombification(true);
        if (variant != null) {
            variant.apply(mob);
            if (variant == Variant.NEMESIS) Infected.empower(mob, HordeState.get(level.getServer()));
        } else if (!(mob instanceof WitherBoss)) {
            Mutations.roll(level, mob, h.day, HordeState.get(level.getServer()).tactics);
        }
        double castle = Spread.castleMult(HordeState.get(level.getServer()));
        scaleAttribute(mob.getAttribute(Attributes.MAX_HEALTH), h.difficulty.health * castle);
        scaleAttribute(mob.getAttribute(Attributes.ATTACK_DAMAGE), h.difficulty.melee * castle);
        mob.setHealth(mob.getMaxHealth());
        // Must come after the health change: it starts the wither at partial health.
        if (mob instanceof WitherBoss wither) wither.makeInvulnerable();

        // Register before adding, so the load event does not treat it as stale.
        h.alive.put(mob.getUUID(), pending);
        if (!level.addFreshEntity(mob)) {
            h.alive.remove(mob.getUUID());
            return false;
        }
        aggro(mob, target);
        return true;
    }

    /** A zombie digs up near the base, or near a player who is away from it. */
    private static void emerge(ServerLevel level, HordeState s, Horde h, ServerPlayer target) {
        BlockPos anchor = target.blockPosition();
        if (s.baseLevel > 0 && anchor.closerThan(BlockPos.of(s.basePos), 48)) anchor = BlockPos.of(s.basePos);
        RandomSource random = level.getRandom();
        for (int attempt = 0; attempt < 24; attempt++) {
            BlockPos pos = anchor.offset(random.nextInt(11) - 5, 0, random.nextInt(11) - 5);
            if (!level.hasChunkAt(pos) || !level.getBlockState(pos.below()).blocksMotion()
                    || level.getBlockState(pos).blocksMotion() || level.getBlockState(pos.above()).blocksMotion()
                    || !level.getFluidState(pos).isEmpty()) continue;
            if (!spawn(level, h, new Horde.Pending("minecraft:zombie", 0), target, pos)) return;
            if (h.emerged++ == 0) {
                announce(members(h, overworldPlayers(level.getServer())), "Something is digging up from below!");
            }
            h.total++;
            level.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, pos.getX() + 0.5, pos.getY() + 0.2,
                    pos.getZ() + 0.5, 20, 0.4, 0.1, 0.4, 0.01);
            level.playSound(null, pos, SoundEvents.RAVAGER_ROAR, SoundSource.HOSTILE, 1f, 0.5f);
            return;
        }
    }

    /** Rough pillar or wall-top check: compares the player with the ground a few blocks away. */
    private static int heightAboveGround(ServerLevel level, ServerPlayer p) {
        int lowest = p.getBlockY();
        int[][] offsets = {{5, 0}, {-5, 0}, {0, 5}, {0, -5}};
        for (int[] o : offsets) {
            lowest = Math.min(lowest, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    p.getBlockX() + o[0], p.getBlockZ() + o[1]));
        }
        return p.getBlockY() - lowest;
    }

    public static void onDeath(LivingEntity entity, DamageSource source) {
        if (!entity.getTags().contains(TAG) || !(source.getEntity() instanceof ServerPlayer)) return;
        HordeState s = HordeState.get(entity.getServer());
        Variant boss = entity instanceof Mob mob ? Variant.of(mob) : null;
        if ((boss == Variant.BREACHER || boss == Variant.MOTHER) && source.getEntity() instanceof ServerPlayer killer) {
            Supply.give(killer, Items.DIAMOND, 4, s.supplyMode);
            Supply.give(killer, Items.GOLDEN_APPLE, 2, s.supplyMode);
            announce(overworldPlayers(killer.server), boss.label + " has fallen!");
        }
        for (Horde h : s.hordes) {
            if (!h.players.contains(source.getEntity().getUUID())) continue;
            h.playerKills.merge(source.getEntity().getUUID(), 1, Integer::sum);
            if (s.standPhase > 0) {
                s.standKills++;
                s.setDirty();
            }
            if (source.is(DamageTypeTags.IS_PROJECTILE)) h.rangedKills++;
            else h.meleeKills++;
        }
    }

    /** Shown after a victory. */
    private static void report(Horde h, List<ServerPlayer> players) {
        String time = h.seconds / 60 + "m " + h.seconds % 60 + "s";
        announce(players, "Battle report: " + h.total + " enemies beaten in " + time);
        players.stream()
                .sorted(Comparator.comparingInt((ServerPlayer p) -> h.playerKills.getOrDefault(p.getUUID(), 0)).reversed())
                .forEach(p -> announce(players,
                        p.getGameProfile().getName() + ": " + h.playerKills.getOrDefault(p.getUUID(), 0) + " kills"));
    }

    private static void learn(HordeState s, Horde h) {
        s.tactics.clear();
        if (h.seconds > 0 && h.highSeconds * 3 > h.seconds) s.tactics.add("high");
        if (h.seconds > 0 && h.coveredSeconds * 2 > h.seconds) s.tactics.add("covered");
        int kills = h.rangedKills + h.meleeKills;
        if (kills >= 5) s.tactics.add(h.rangedKills * 2 > kills ? "ranged" : "melee");
        s.setDirty();
    }

    /** Adds counters to the last wave's tactics, without introducing mobs before their normal day. */
    private static void adapt(HordeState s, List<Horde.Pending> mobs, int day, int gear, List<ServerPlayer> group) {
        int extra = Math.max(2, mobs.size() / 8);
        List<String> notes = new ArrayList<>();
        for (String tactic : s.tactics) {
            String type = switch (tactic) {
                case "high" -> day >= 42 ? "minecraft:phantom" : "minecraft:spider";
                case "covered" -> day >= 6 ? "minecraft:creeper" : null;
                case "ranged" -> day >= 8 ? "minecraft:spider" : null;
                case "melee" -> day >= 4 ? "minecraft:skeleton" : null;
                default -> null;
            };
            if (type == null) continue;
            for (int i = 0; i < extra; i++) mobs.add(new Horde.Pending(type, gear));
            notes.add(type.substring(type.indexOf(':') + 1) + "s");
        }
        if (!notes.isEmpty()) announce(group, "The horde has adapted: extra " + String.join(", ", notes));
    }

    /** Special mobs are vanilla mobs with changed stats and abilities. */
    private enum Variant {
        //            name              vanilla base            health speed damage size
        RUNNER("Runner", "minecraft:zombie", 0.7, 1.45, 1.0, 0.9),
        CRAWLER("Crawler", "minecraft:cave_spider", 1.5, 1.15, 1.0, 1.0),
        BRUTE("Brute", "minecraft:zombie", 3.0, 0.85, 1.5, 1.3),
        SCREAMER("Screamer", "minecraft:husk", 1.5, 1.0, 1.0, 1.1),
        STALKER("Stalker", "minecraft:zombie", 1.2, 1.25, 1.3, 1.0),
        DEMOLISHER("Demolisher", "minecraft:zombie", 2.0, 1.0, 1.0, 1.15),
        WARDEN_MUTANT("Warden Mutant", "minecraft:ravager", 2.0, 1.1, 1.2, 1.25),
        SIEGE_TITAN("Siege Titan", "minecraft:zombie", 15.0, 0.95, 2.0, 3.0),
        HUNTER("The Hunter", "minecraft:vindicator", 5.0, 1.15, 1.2, 1.25),
        BREACHER("The Breacher", "minecraft:ravager", 3.0, 0.9, 1.2, 1.5),
        MOTHER("The Mother", "minecraft:husk", 20.0, 0.7, 1.5, 2.2),
        NEMESIS("Nemesis", "minecraft:husk", 4.0, 1.15, 1.3, 1.2);

        final String label, base;
        final double health, speed, damage, size;

        Variant(String label, String base, double health, double speed, double damage, double size) {
            this.label = label;
            this.base = base;
            this.health = health;
            this.speed = speed;
            this.damage = damage;
            this.size = size;
        }

        String id() {
            return "nightsiege:" + name().toLowerCase(Locale.ROOT);
        }

        String tag() {
            return "nightsiege_" + name().toLowerCase(Locale.ROOT);
        }

        static Variant byId(String id) {
            for (Variant v : values()) if (v.id().equals(id)) return v;
            return null;
        }

        static Variant of(Mob mob) {
            for (Variant v : values()) if (mob.getTags().contains(v.tag())) return v;
            return null;
        }

        void apply(Mob mob) {
            mob.addTag(tag());
            mob.setCustomName(Component.literal(label));
            mob.setCustomNameVisible(this == WARDEN_MUTANT || this == SIEGE_TITAN || this == HUNTER
                    || this == BREACHER || this == MOTHER);
            if (mob instanceof Zombie zombie) zombie.setBaby(false);
            scaleAttribute(mob.getAttribute(Attributes.MAX_HEALTH), health);
            scaleAttribute(mob.getAttribute(Attributes.MOVEMENT_SPEED), speed);
            scaleAttribute(mob.getAttribute(Attributes.ATTACK_DAMAGE), damage);
            AttributeInstance scale = mob.getAttribute(Attributes.SCALE);
            if (scale != null) scale.setBaseValue(size);
            if (this == SIEGE_TITAN || this == BREACHER || this == MOTHER) {
                AttributeInstance knockback = mob.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
                if (knockback != null) knockback.setBaseValue(1.0);
            }
            if (this == DEMOLISHER) {
                mob.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_PICKAXE));
                mob.setDropChance(EquipmentSlot.MAINHAND, 0f);
            }
        }
    }

    private static void addSpecials(HordeState s, Horde h, List<Horde.Pending> mobs, int day, double scale, int players) {
        addSpecial(mobs, Variant.RUNNER, day, 4, Math.min(10, 2 + day / 10), scale);
        addSpecial(mobs, Variant.CRAWLER, day, 14, 1 + (day - 14) / 12, scale);
        addSpecial(mobs, Variant.BRUTE, day, 16, 1 + (day - 16) / 20, scale);
        addSpecial(mobs, Variant.SCREAMER, day, 30, day >= 70 ? 2 : 1, 1);
        addSpecial(mobs, Variant.STALKER, day, 36, 1 + (day - 36) / 24, scale);
        addSpecial(mobs, Variant.DEMOLISHER, day, 42, 1 + (day - 42) / 20, scale);
        // Reactions: lone players attract hunters, strong bases attract wreckers.
        if (players == 1) addSpecial(mobs, Variant.STALKER, day, 36, 1, 1);
        if (s.baseMode && (s.baseLevel >= 3 || s.skills[0] >= 2)) {
            addSpecial(mobs, Variant.DEMOLISHER, day, 20, Math.max(1, s.baseLevel - 1), 1);
        }
    }

    private static void addSpecial(List<Horde.Pending> mobs, Variant v, int day, int firstDay, int count, double scale) {
        if (day < firstDay) return;
        int total = (int) Math.max(1, Math.round(count * scale));
        for (int i = 0; i < total; i++) mobs.add(new Horde.Pending(v.id(), 0));
    }

    /** Called once a second for each living horde mob. */
    private static void ability(ServerLevel level, HordeState s, Horde h, Mob mob, ServerPlayer target,
                                List<ServerPlayer> group) {
        Variant v = Variant.of(mob);
        boolean breaker = v == Variant.BRUTE || v == Variant.DEMOLISHER || v == Variant.SIEGE_TITAN
                || v == Variant.BREACHER;
        Vec3 goal = target.position();
        // Breakers and about one in four ordinary mobs march on the core.
        if (Core.active(s) && (breaker || (v == null && Math.floorMod(mob.getUUID().hashCode(), 4) == 0))) {
            goal = Vec3.atBottomCenterOf(Core.pos(s));
            mob.getNavigation().moveTo(goal.x, goal.y, goal.z, 1.0);
        }
        if (v == null) return;
        // Iron Wall: near the base, breakers only get through every fourth second.
        boolean held = Base.has(s, 2, 1) && h.seconds % 4 != 0
                && mob.position().distanceTo(Vec3.atBottomCenterOf(BlockPos.of(s.basePos))) <= 18;
        switch (v) {
            case BRUTE -> {
                if (!held && h.seconds % 3 == 0) breakWalls(level, mob, goal, 2.5f, 2);
            }
            case DEMOLISHER -> {
                if (!held) breakWalls(level, mob, goal, 4f, 2);
            }
            case HUNTER -> {
                if (!target.isCreative()) mob.setTarget(target);
                mob.addEffect(new MobEffectInstance(MobEffects.GLOWING, 40, 0, false, false));
                if (!held) breakWalls(level, mob, goal, 4f, 2);
            }
            case SIEGE_TITAN -> {
                if (!held) breakWalls(level, mob, goal, 4f, 5);
            }
            case BREACHER -> {
                if (!held) breakWalls(level, mob, goal, 4f, 4, 1);
                double away = mob.distanceTo(target);
                if (h.seconds % 10 == 0 && away > 6 && away < 24) {
                    Vec3 rush = target.position().subtract(mob.position()).normalize().scale(1.4);
                    mob.setDeltaMovement(rush.x, 0.3, rush.z);
                    level.playSound(null, mob.blockPosition(), SoundEvents.RAVAGER_ROAR, SoundSource.HOSTILE, 3f, 0.8f);
                }
            }
            case MOTHER -> {
                // Up to six broods.
                long broods = mob.getTags().stream().filter(t -> t.startsWith("nightsiege_brood")).count();
                if (h.seconds % 10 == 0 && broods < 6 && mob.distanceTo(target) < 64) {
                    mob.addTag("nightsiege_brood" + broods);
                    level.playSound(null, mob.blockPosition(), SoundEvents.GHAST_SCREAM, SoundSource.HOSTILE, 3f, 0.6f);
                    h.queue.addFirst(new Horde.Pending(Variant.CRAWLER.id(), 0));
                    for (int i = 0; i < 2; i++) h.queue.addFirst(new Horde.Pending(Variant.RUNNER.id(), 0));
                    h.total += 3;
                    h.stageLeft += 3;
                }
            }
            case NEMESIS -> {
                // From rank 3 it knows where you live.
                if (s.nemesisRank >= 3) {
                    if (s.baseLevel > 0 && mob.distanceTo(target) > 16) {
                        goal = Vec3.atBottomCenterOf(BlockPos.of(s.basePos));
                        mob.getNavigation().moveTo(goal.x, goal.y, goal.z, 1.0);
                    }
                    mob.addEffect(new MobEffectInstance(MobEffects.GLOWING, 40, 0, false, false));
                    if (!held) breakWalls(level, mob, goal, 4f, 2);
                }
            }
            case SCREAMER -> {
                // At most three calls for help per Screamer.
                long calls = mob.getTags().stream().filter(t -> t.startsWith("nightsiege_call")).count();
                if (h.seconds % 15 == 0 && calls < 3 && mob.distanceTo(target) < 40) {
                    mob.addTag("nightsiege_call" + calls);
                    level.playSound(null, mob.blockPosition(), SoundEvents.GHAST_SCREAM, SoundSource.HOSTILE, 3f, 1.4f);
                    for (int i = 0; i < 2; i++) h.queue.addFirst(new Horde.Pending(Variant.RUNNER.id(), 0));
                    h.total += 2;
                    h.stageLeft += 2;
                }
            }
            case STALKER -> {
                // Prefer whoever is farthest from their teammates.
                ServerPlayer lonely = Collections.max(group, Comparator.comparingDouble(p -> group.stream()
                        .filter(o -> o != p).mapToDouble(o -> o.distanceToSqr(p)).min().orElse(0)));
                if (!lonely.isCreative()) mob.setTarget(lonely);
                if (mob.distanceTo(lonely) > 8) {
                    mob.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, 30, 0, false, false));
                }
            }
            case WARDEN_MUTANT -> {
                if (h.seconds % 12 == 0) {
                    level.playSound(null, mob.blockPosition(), SoundEvents.WARDEN_ROAR, SoundSource.HOSTILE, 3f, 1f);
                    for (ServerPlayer p : group) {
                        if (p.distanceTo(mob) <= 16) p.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 100));
                    }
                }
            }
            default -> {
            }
        }
    }

    /** Breaks blocks in the way. Chests and other containers are always spared. */
    private static void breakWalls(ServerLevel level, Mob mob, Vec3 goal, float maxHardness, int height) {
        breakWalls(level, mob, goal, maxHardness, height, 0);
    }

    /** halfWidth 0 breaks one column, 1 breaks three. */
    private static void breakWalls(ServerLevel level, Mob mob, Vec3 goal, float maxHardness, int height,
                                   int halfWidth) {
        if (!level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) return;
        if (!mob.horizontalCollision && !(mob.getNavigation().isDone() && mob.position().distanceTo(goal) > 3)) return;
        Direction facing = Direction.getNearest(goal.x - mob.getX(), 0, goal.z - mob.getZ());
        int reach = mob.getBbWidth() > 1f ? 2 : 1;
        for (int i = 0; i < height * (2 * halfWidth + 1); i++) {
            int y = i % height, side = i / height - halfWidth;
            BlockPos pos = mob.blockPosition().relative(facing, reach)
                    .relative(facing.getClockWise(), side).above(y);
            BlockState state = level.getBlockState(pos);
            float hardness = state.getDestroySpeed(level, pos);
            if (!state.isAir() && !state.is(Blocks.LODESTONE) && !state.hasBlockEntity()
                    && !Config.get().protectedMods.contains(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace()) && hardness >= 0 && hardness <= maxHardness) {
                level.destroyBlock(pos, true, mob);
                Siege.breached(level, pos);
            }
        }
    }

    /** The halfway wave and the last wave are the huge ones. */
    private static boolean isFlag(Horde h, int stage) {
        return stage == h.stages || stage == (h.stages + 1) / 2;
    }

    private static boolean isBoss(Horde.Pending p) {
        return p.type().equals("minecraft:wither") || p.type().equals(Variant.WARDEN_MUTANT.id())
                || p.type().equals(Variant.SIEGE_TITAN.id()) || p.type().equals(Variant.BREACHER.id())
                || p.type().equals(Variant.MOTHER.id()) || p.type().equals(Variant.NEMESIS.id());
    }

    /** Starts the next wave once this one is mostly beaten, or after a time limit. */
    private static void advanceWave(Horde h, List<ServerPlayer> group) {
        h.stageSeconds++;
        if (h.stage > 0) {
            if (h.stage >= h.stages) {
                // Anything left over belongs to the final wave.
                h.stageLeft = h.queue.size();
                return;
            }
            boolean beaten = h.alive.size() <= h.stageSize / 4 && h.stageSeconds >= 8;
            boolean overdue = h.stageSeconds >= Math.max(10, Config.get().maxSecondsBetweenWaves);
            // If only held-back bosses remain queued, this wave has nothing more to release.
            boolean releasing = h.stageLeft > 0 && !h.queue.stream().allMatch(HordeManager::isBoss);
            if (releasing || !(beaten || overdue)) return;
        }
        h.stage++;
        h.stageSeconds = 0;

        // Share the remaining mobs between the remaining waves; huge waves count double.
        int weights = 0;
        for (int i = h.stage; i <= h.stages; i++) weights += isFlag(h, i) ? 2 : 1;
        int weight = isFlag(h, h.stage) ? 2 : 1;
        h.stageSize = h.stage >= h.stages ? h.queue.size()
                : (int) Math.ceil(h.queue.size() * weight / (double) weights);
        h.stageLeft = h.stageSize;

        if (h.stage == h.stages) {
            List<Horde.Pending> bosses = h.queue.stream().filter(HordeManager::isBoss).toList();
            h.queue.removeIf(HordeManager::isBoss);
            for (int i = bosses.size() - 1; i >= 0; i--) h.queue.addFirst(bosses.get(i));
        }
        if (isFlag(h, h.stage)) {
            String text = h.stage == h.stages ? "FINAL WAVE!" : "A huge wave is approaching!";
            for (ServerPlayer p : group) {
                p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(text)));
                p.playNotifySound(SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 64f, 1f);
            }
        }
    }

    private static void scaleAttribute(AttributeInstance attribute, double factor) {
        if (attribute != null) attribute.setBaseValue(attribute.getBaseValue() * factor);
    }

    private static BlockPos findSpot(ServerLevel level, ServerPlayer target, Mob mob, String type) {
        Config c = Config.get();
        RandomSource random = level.getRandom();
        boolean shulker = type.equals("minecraft:shulker");
        boolean flying = type.equals("minecraft:phantom") || type.equals("minecraft:ghast")
                || type.equals("minecraft:vex") || type.equals("minecraft:wither");
        // Shulkers cannot walk, so they start within firing range.
        int min = shulker ? 10 : c.minSpawnDistance;
        int max = shulker ? 16 : c.maxSpawnDistance;

        for (int attempt = 0; attempt < 24; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double distance = min + random.nextDouble() * (max - min);
            int x = (int) Math.floor(target.getX() + Math.cos(angle) * distance);
            int z = (int) Math.floor(target.getZ() + Math.sin(angle) * distance);
            if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;

            int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            int y = surface;
            if (flying) {
                y = Math.max(surface, target.getBlockY()) + 10 + random.nextInt(10);
            } else if (target.getBlockY() < surface - 8 && attempt < 16) {
                // Player is underground: try caves near their height first.
                y = target.getBlockY() - 6 + random.nextInt(13);
                if (!level.getBlockState(new BlockPos(x, y - 1, z)).blocksMotion()) continue;
            }
            BlockPos pos = new BlockPos(x, y, z);
            if (!level.getWorldBorder().isWithinBounds(pos)) continue;
            double oldX = mob.getX(), oldY = mob.getY(), oldZ = mob.getZ();
            mob.setPos(x + 0.5, y, z + 0.5);
            boolean fits = level.noCollision(mob) && !level.containsAnyLiquid(mob.getBoundingBox());
            mob.setPos(oldX, oldY, oldZ);
            if (fits) return pos;
        }
        return null;
    }

    private static void aggro(Mob mob, ServerPlayer target) {
        if (target.isCreative() || target.isSpectator()) return;
        if (mob instanceof AbstractPiglin piglin) {
            piglin.getBrain().setMemoryWithExpiry(MemoryModuleType.ANGRY_AT, target.getUUID(), 600L);
        } else if (mob instanceof Breeze breeze) {
            breeze.getBrain().setMemory(MemoryModuleType.ATTACK_TARGET, target);
        }
        if (mob instanceof NeutralMob neutral) {
            neutral.setPersistentAngerTarget(target.getUUID());
            neutral.setRemainingPersistentAngerTime(600);
        }
        if (mob.getTarget() == null || !mob.getTarget().isAlive()) mob.setTarget(target);
        if (mob.getNavigation().isDone() && mob.distanceTo(target) > 16) {
            mob.getNavigation().moveTo(target, 1.0);
        }
    }

    public static void onUnload(Entity entity, ServerLevel level) {
        if (!entity.getTags().contains(TAG)) return;
        Entity.RemovalReason reason = entity.getRemovalReason();
        if (reason == null || !reason.shouldDestroy()) return;
        HordeState s = HordeState.get(level.getServer());
        for (Horde h : s.hordes) {
            Horde.Pending p = h.alive.remove(entity.getUUID());
            if (p != null) {
                // Peaceful difficulty removes monsters; that does not count as a kill.
                if (level.getDifficulty() == Difficulty.PEACEFUL) {
                    h.queue.add(p);
                    h.stageLeft++;
                }
                h.missing.remove(entity.getUUID());
                s.setDirty();
            }
        }
    }

    public static void onLoad(Entity entity, ServerLevel level) {
        if (!entity.getTags().contains(TAG)) return;
        HordeState s = HordeState.get(level.getServer());
        if (s.hordes.stream().noneMatch(h -> h.alive.containsKey(entity.getUUID()))) STALE.add(entity);
    }

    private static List<ServerPlayer> overworldPlayers(MinecraftServer server) {
        return server.overworld().players().stream().filter(p -> !p.isSpectator() && p.isAlive()).toList();
    }

    /** Overworld players in this horde. If none of the original members are online, it waits. */
    private static List<ServerPlayer> members(Horde h, List<ServerPlayer> players) {
        return players.stream().filter(p -> h.players.contains(p.getUUID())).toList();
    }

    private static List<List<ServerPlayer>> group(List<ServerPlayer> players) {
        List<List<ServerPlayer>> groups = new ArrayList<>();
        List<ServerPlayer> left = new ArrayList<>(players);
        while (!left.isEmpty()) {
            List<ServerPlayer> g = new ArrayList<>();
            g.add(left.remove(0));
            for (int i = 0; i < g.size(); i++) {
                ServerPlayer a = g.get(i);
                for (Iterator<ServerPlayer> it = left.iterator(); it.hasNext(); ) {
                    ServerPlayer b = it.next();
                    if (a.distanceTo(b) <= Config.get().playerGroupDistance) {
                        g.add(b);
                        it.remove();
                    }
                }
            }
            groups.add(g);
        }
        return groups;
    }

    private static ServerPlayer nearest(List<ServerPlayer> players, Entity e) {
        return Collections.min(players, Comparator.comparingDouble(p -> p.distanceToSqr(e)));
    }

    private static void announce(List<ServerPlayer> players, String message) {
        if (!Config.get().announcements) return;
        for (ServerPlayer p : players) {
            p.sendSystemMessage(Component.literal("[Night Siege] " + message));
            if (message.endsWith("approaching!")) {
                p.connection.send(new ClientboundSetTitleTextPacket(Component.literal("A horde is approaching")));
            }
        }
    }

    /** Supply-only mode: players may only carry items the mod gave them. */
    public static final class Supply {
        private static final String MARK = "nightsiege_supply";

        static void tick(MinecraftServer server, HordeState s) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (!p.isAlive() || p.isCreative() || p.isSpectator()) continue;
                UUID id = p.getUUID();
                if (!s.supplyMode) {
                    if (s.stash.containsKey(id)) restore(p, s);
                    continue;
                }
                boolean isNew = !s.stash.containsKey(id);
                List<ItemStack> stash = s.stash.computeIfAbsent(id, k -> new ArrayList<>());
                Inventory inventory = p.getInventory();
                for (int i = 0; i < inventory.getContainerSize(); i++) {
                    ItemStack stack = inventory.getItem(i);
                    if (stack.isEmpty() || isSupply(stack) || Config.get().supplyAllowedMods.contains(
                            BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace())) continue;
                    // Set aside rather than deleted; returned when the mode is turned off.
                    stash(stash, inventory.removeItemNoUpdate(i));
                    s.setDirty();
                }
                if (isNew) {
                    starterKit(p);
                    s.setDirty();
                }
                List<Integer> days = s.owed.remove(id);
                if (days != null) {
                    days.forEach(day -> reward(p, day));
                    s.setDirty();
                }
            }
        }

        public static void onRespawn(ServerPlayer p) {
            if (HordeState.get(p.server).supplyMode && p.getInventory().isEmpty()) {
                give(p, Items.STONE_SWORD, 1);
                give(p, Items.BREAD, 4);
            }
        }

        private static final String MENU_MARK = "nightsiege_menu";

        static boolean isMenu(ItemStack stack) {
            return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).contains(MENU_MARK);
        }

        /** Gives the menu compass if the player has none. Supply mode always allows it. */
        static void giveMenu(ServerPlayer p) {
            if (!Config.get().menuItem) return;
            Inventory inventory = p.getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                if (isMenu(inventory.getItem(i))) return;
            }
            ItemStack stack = new ItemStack(Items.RECOVERY_COMPASS);
            CompoundTag mark = new CompoundTag();
            mark.putBoolean(MARK, true);
            mark.putBoolean(MENU_MARK, true);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(mark));
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("Night Siege Menu (right-click)"));
            inventory.add(stack);
        }

        private static boolean isSupply(ItemStack stack) {
            return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).contains(MARK);
        }

        private static void stash(List<ItemStack> stash, ItemStack stack) {
            for (ItemStack other : stash) {
                if (ItemStack.isSameItemSameComponents(other, stack)
                        && other.getCount() + stack.getCount() <= other.getMaxStackSize()) {
                    other.grow(stack.getCount());
                    return;
                }
            }
            stash.add(stack);
        }

        private static void restore(ServerPlayer p, HordeState s) {
            Inventory inventory = p.getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                if (isSupply(inventory.getItem(i)) && !isMenu(inventory.getItem(i))) {
                    inventory.removeItemNoUpdate(i);
                }
            }
            for (ItemStack stack : s.stash.remove(p.getUUID())) {
                if (!inventory.add(stack)) p.drop(stack, false);
            }
            s.owed.remove(p.getUUID());
            s.setDirty();
        }

        private static void give(ServerPlayer p, Item item, int count) {
            give(p, item, count, true);
        }

        /** Marked items are the ones supply mode allows. */
        static void give(ServerPlayer p, Item item, int count, boolean marked) {
            ItemStack stack = stack(item, count, marked);
            if (!p.getInventory().add(stack)) p.drop(stack, false);
        }

        static ItemStack stack(Item item, int count, boolean marked) {
            ItemStack stack = new ItemStack(item, count);
            if (marked) {
                CompoundTag mark = new CompoundTag();
                mark.putBoolean(MARK, true);
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(mark));
            }
            return stack;
        }

        private static void starterKit(ServerPlayer p) {
            for (Item item : new Item[]{Items.STONE_SWORD, Items.BOW, Items.SHIELD, Items.LEATHER_HELMET,
                    Items.LEATHER_CHESTPLATE, Items.LEATHER_LEGGINGS, Items.LEATHER_BOOTS}) give(p, item, 1);
            give(p, Items.ARROW, 32);
            give(p, Items.BREAD, 24);
            give(p, Items.COBBLESTONE, 64);
            give(p, Items.OAK_DOOR, 2);
            give(p, Items.TORCH, 24);
            p.sendSystemMessage(Component.literal("[Night Siege] Supply mode: you can only use what the mod gives you."));
        }

        private static void reward(ServerPlayer p, int day) {
            give(p, Items.COOKED_BEEF, 16);
            give(p, Items.ARROW, 32);
            give(p, Items.COBBLESTONE, 64);
            give(p, Items.TORCH, 8);
            give(p, Items.GOLDEN_APPLE, 1 + day / 30);

            boolean late = day >= 60;
            Item[] armor = late
                    ? new Item[]{Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE, Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS}
                    : new Item[]{Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_BOOTS};
            give(p, armor[p.getRandom().nextInt(armor.length)], 1);
            if (day % 8 == 0 || day % 10 == 0) {
                give(p, late ? Items.DIAMOND_SWORD : Items.IRON_SWORD, 1);
                give(p, Items.BOW, 1);
                give(p, Items.SHIELD, 1);
            }
            p.sendSystemMessage(Component.literal("[Night Siege] Supplies received for the day " + day + " wave."));
        }
    }

    /** Base mode: a placed outpost with five forms and a four-branch skill tree. */
    public static final class Base {
        private static final String[] FORMS = {
                "Camp", "Outpost", "Fort", "Stronghold", "Citadel", "Bastion", "Sanctum", "Legend"};
        private static final String[] CASTLE_FORMS = {"Watch Camp", "Motte", "Wooden Keep", "Stone Keep", "Fortress",
                "Castle", "Great Castle", "Citadel", "Royal Castle", "Dark Throne"};

        private static String[] forms(HordeState s) {
            return s.castleBase ? CASTLE_FORMS : FORMS;
        }

        private static final Block[] WALLS = {
                Blocks.DIRT, Blocks.COBBLESTONE, Blocks.STONE_BRICKS, Blocks.DEEPSLATE_BRICKS, Blocks.OBSIDIAN};
        public static final String[] BRANCHES = {"Defense", "Combat", "Industry", "Survival"};
        public static final String[][] SKILL_NAMES = {
                {"Reinforced", "Spike Field", "Watchtower", "Auto Defense"},
                {"Sharpened", "Swift Fighter", "Iron Guards", "Champion"},
                {"Salvage", "Auto Repair", "Workshop", "Foundry"},
                {"Rations", "Recovery", "Vitality", "Golden Harvest"}};
        public static final String[][] SKILL_TEXT = {
                {"Resistance near your base", "Enemies at your walls take damage",
                        "Enemies near your base glow", "Your base strikes the nearest enemy"},
                {"Strength during hordes", "Speed during hordes",
                        "Two iron golems guard the base", "Stronger Strength during hordes"},
                {"Iron and arrows after a wave", "Base repairs itself after a wave",
                        "Blocks and torches after a wave", "Diamonds after a wave"},
                {"Bread after a wave", "Regeneration near your base",
                        "Extra hearts near your base", "Golden apples after a wave"}};

        public static final String[] SPECS = {"Military", "Fortress", "Industrial"};
        public static final String[][] SPEC_NAMES = {
                {"Armory", "Turrets", "Army"},
                {"Iron Wall", "Traps", "Last Bastion"},
                {"Production", "Engineering", "Factory"}};
        public static final String[][] SPEC_TEXT = {
                {"Arrows and iron after each wave", "Turrets shoot two enemies near your base",
                        "Three soldier golems join the fight"},
                {"Walls break slower, core has +100 health", "Enemies near your base are slowed",
                        "Core takes half damage and heals"},
                {"Iron, gold and coal after each wave", "Haste at home, upgrades need 25% less",
                        "Free supplies once a day at your base"}};

        /** True if the base follows the specialization (1-3) and has at least that many of its skills. */
        static boolean has(HordeState s, int spec, int tier) {
            return s.apocalypse && s.baseMode && s.baseLevel > 0 && s.spec == spec && s.specTier >= tier;
        }

        /** Picks a specialization (spec 1-3). The choice is permanent. */
        public static String chooseSpec(MinecraftServer server, int spec) {
            HordeState s = HordeState.get(server);
            if (!s.apocalypse) return "Specializations need Apocalypse mode.";
            if (!s.baseMode || s.baseLevel == 0) return "Turn base mode on and place a base first.";
            if (busy(server)) return "You cannot choose during a horde.";
            if (s.spec != 0) return "Your base is already " + SPECS[s.spec - 1] + ". The choice is permanent.";
            if (s.baseLevel < 2) return "Your base must be an " + forms(s)[1] + " first.";
            s.spec = spec;
            s.setDirty();
            return "Your base is now a " + SPECS[spec - 1] + " base!";
        }

        /** Buys the given skill (0-2) of the chosen specialization. */
        public static String buySpecSkill(MinecraftServer server, int spec, int tier) {
            HordeState s = HordeState.get(server);
            if (!s.apocalypse) return "Specializations need Apocalypse mode.";
            if (!s.baseMode || s.baseLevel == 0) return "Turn base mode on and place a base first.";
            if (busy(server)) return "You cannot learn skills during a horde.";
            if (s.spec == 0) return "Choose a specialization first.";
            if (s.spec != spec) return "That skill belongs to another specialization.";
            if (s.specTier > tier) return "You already have that skill.";
            if (s.specTier < tier) return "Unlock the skill before it first.";
            if (s.baseLevel < tier + 2) return "Your base must be a " + forms(s)[tier + 1] + " first.";
            int price = tier + 2;
            if (s.skillPoints < price) return "You need " + price + " skill points. You have " + s.skillPoints + ".";
            s.skillPoints -= price;
            s.specTier++;
            s.setDirty();
            return "Learned " + SPEC_NAMES[spec - 1][tier] + "!";
        }

        public static String info(MinecraftServer server) {
            HordeState s = HordeState.get(server);
            String form = s.baseLevel == 0 ? "not placed" : forms(s)[s.baseLevel - 1] + " (" + s.baseLevel + "/" + maxLevel(s) + ")";
            String text = (s.oritechBase ? "Oritech base. " : "Normal base. ") + "Base mode " + (s.baseMode ? "ON" : "OFF") + ", " + s.baseDifficulty.label
                    + ", base: " + form + ", base points: " + s.basePoints + ", skill points: " + s.skillPoints;
            if (s.spec != 0) text += ", " + SPECS[s.spec - 1] + " base";
            if (s.baseLevel > 0 && s.baseLevel < maxLevel(s)) {
                text += ", next form costs " + cost(s) + " points";
                if (needsMaterials(s)) text += " and " + describe(s);
            }
            return text;
        }

        /** Easy 5 forms, Normal 6, Hard 7, Nightmare 8. */
        static int maxLevel(HordeState s) {
            if (s.castleBase) return 10;
            if (s.baseDifficulty == HordeState.Level.BASE_MARATHON) return 8;
            return 4 + s.baseDifficulty.costFactor();
        }

        private static int cost(HordeState s) {
            // Marathon: every evolution takes 6 waves (12 days with the default schedule).
            if (s.baseDifficulty == HordeState.Level.BASE_MARATHON) return 6;
            if (s.castleBase) return 2 + s.baseLevel / 2;
            // The bonus forms are cheap, so all of them can be reached within the campaign.
            return s.baseLevel >= 5 ? 2 : s.baseLevel * s.baseDifficulty.costFactor();
        }

        private record Material(Item item, int count, String name) {
        }

        public static boolean oritechInstalled() {
            return FabricLoader.getInstance().isModLoaded("oritech");
        }

        public static String toggleType(MinecraftServer server) {
            HordeState s = HordeState.get(server);
            if (s.baseLevel > 0) return "The base type is locked once the base is placed.";
            if (!s.oritechBase && !oritechInstalled()) return "Install Oritech to choose the Oritech base.";
            s.oritechBase = !s.oritechBase;
            s.setDirty();
            return "Base type: " + (s.oritechBase ? "Oritech" : "Normal");
        }

        /** Adds an Oritech cost, skipping names the installed version does not have. */
        private static void need(List<Material> list, String name, int count) {
            BuiltInRegistries.ITEM.getOptional(ResourceLocation.fromNamespaceAndPath("oritech", name))
                    .ifPresent(item -> list.add(new Material(item, count, name.replace('_', ' '))));
        }

        private static List<Material> oritechMaterials(HordeState s) {
            int f = s.baseDifficulty.costFactor();
            List<Material> list = new ArrayList<>();
            switch (s.baseLevel + 1) {
                case 2 -> need(list, "nickel_ingot", 8 * f);
                case 3 -> need(list, "steel_ingot", 8 * f);
                case 4 -> {
                    need(list, "steel_ingot", 16 * f);
                    need(list, "plastic_sheet", 8 * f);
                }
                case 5 -> {
                    need(list, "adamant_ingot", 4 * f);
                    need(list, "processing_unit", 2 * f);
                }
                case 6 -> {
                    need(list, "adamant_ingot", 8 * f);
                    need(list, "energite_ingot", 4 * f);
                }
                case 7 -> {
                    need(list, "energite_ingot", 8 * f);
                    need(list, "processing_unit", 8 * f);
                }
                default -> {
                    need(list, "energite_ingot", 12 * f);
                    need(list, "adamant_ingot", 12 * f);
                    need(list, "duratium_ingot", 4 * f);
                }
            }
            return list;
        }

        /** Machines handed out when an Oritech base reaches a new form. */
        private static void oritechReward(ServerPlayer p, HordeState s) {
            boolean marked = s.supplyMode;
            String[] rewards = switch (s.baseLevel) {
                case 2 -> new String[]{"pulverizer_block", "basic_generator_block"};
                case 3 -> new String[]{"powered_furnace_block", "energy_pipe"};
                case 4 -> new String[]{"assembler_block", "foundry_block"};
                case 5 -> new String[]{"centrifuge_block", "big_solar_panel_block"};
                case 6 -> new String[]{"laser_arm_block"};
                case 7 -> new String[]{"advanced_battery"};
                default -> new String[]{"exo_chestplate"};
            };
            for (String name : rewards) {
                giveModded(p, "oritech:" + name, name.equals("energy_pipe") ? 16 : 1, marked);
            }
        }

        /** Materials for the next form, multiplied by 1 (Easy) to 4 (Nightmare). */
        private static List<Material> materials(HordeState s) {
            List<Material> list = fullMaterials(s);
            // Industrial Engineering: a quarter off.
            if (!has(s, 3, 2)) return list;
            return list.stream()
                    .map(m -> new Material(m.item(), (m.count() * 3 + 3) / 4, m.name()))
                    .toList();
        }

        private static List<Material> fullMaterials(HordeState s) {
            if (s.oritechBase) {
                List<Material> list = oritechMaterials(s);
                // Falls back to vanilla costs if Oritech has been removed.
                if (!list.isEmpty()) return list;
            }
            int f = s.baseDifficulty.costFactor();
            Material cobble = new Material(Items.COBBLESTONE, 32 * f, "cobblestone");
            return switch (s.baseLevel + 1) {
                case 2 -> List.of(cobble);
                case 3 -> List.of(cobble, new Material(Items.IRON_INGOT, 8 * f, "iron ingots"));
                case 4 -> List.of(new Material(Items.IRON_INGOT, 16 * f, "iron ingots"),
                        new Material(Items.GOLD_INGOT, 8 * f, "gold ingots"));
                case 5 -> List.of(new Material(Items.DIAMOND, 4 * f, "diamonds"),
                        new Material(Items.OBSIDIAN, 8 * f, "obsidian"));
                case 6 -> List.of(new Material(Items.DIAMOND, 6 * f, "diamonds"),
                        new Material(Items.OBSIDIAN, 16 * f, "obsidian"));
                case 7 -> List.of(new Material(Items.DIAMOND, 8 * f, "diamonds"),
                        new Material(Items.OBSIDIAN, 24 * f, "obsidian"));
                default -> List.of(new Material(Items.DIAMOND, 10 * f, "diamonds"),
                        new Material(Items.OBSIDIAN, 32 * f, "obsidian"),
                        new Material(Items.NETHERITE_SCRAP, 2 * f, "netherite scrap"));
            };
        }

        /** Supply mode cannot gather materials, so it only pays points. */
        private static boolean needsMaterials(HordeState s) {
            return Config.get().upgradeMaterials && !s.supplyMode;
        }

        private static String describe(HordeState s) {
            return String.join(", ", materials(s).stream().map(m -> m.count() + " " + m.name()).toList());
        }

        private static int count(Inventory inventory, Item item) {
            int total = 0;
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                if (inventory.getItem(i).is(item)) total += inventory.getItem(i).getCount();
            }
            return total;
        }

        private static void take(Inventory inventory, Item item, int amount) {
            for (int i = 0; i < inventory.getContainerSize() && amount > 0; i++) {
                ItemStack stack = inventory.getItem(i);
                if (!stack.is(item)) continue;
                int used = Math.min(amount, stack.getCount());
                stack.shrink(used);
                amount -= used;
            }
        }

        /** Each method returns a message for the player. */
        public static String enable(ServerPlayer player) {
            HordeState s = HordeState.get(player.server);
            if (busy(player.server)) return "Wait until the current horde is over.";
            if (s.baseLevel == 0) {
                return "Choose a difficulty, stand where you want your base, then type /horde base place";
            }
            s.baseMode = true;
            s.setDirty();
            return "Base mode ON.";
        }

        public static String place(ServerPlayer player) {
            MinecraftServer server = player.server;
            HordeState s = HordeState.get(server);
            if (busy(server)) return "Wait until the current horde is over.";
            if (s.baseLevel > 0) return "You already have a base. Type /horde base on";
            ServerLevel level = server.overworld();
            if (player.serverLevel() != level) return "Place your base in the Overworld.";
            BlockPos origin = player.blockPosition();
            if (origin.getY() - 1 <= level.getMinBuildHeight() || origin.getY() + 9 >= level.getMaxBuildHeight()) {
                return "You cannot place a base at this height.";
            }
            s.basePos = origin.asLong();
            if (!oritechInstalled()) s.oritechBase = false;
            s.castleBase = s.infection && s.overlordMode && s.trial == 0 && s.spreadMode == 2;
            s.baseLevel = 1;
            s.baseMode = true;
            s.setDirty();
            build(level, origin, 1, s.baseDifficulty, s.oritechBase);
            put(level, origin.offset(0, 0, -2), Blocks.LODESTONE);
            startingSupplies(player, s);
            return "Base placed: " + s.baseDifficulty.label + ". The difficulty is now locked.";
        }

        private static void startingSupplies(ServerPlayer p, HordeState s) {
            boolean marked = s.supplyMode;
            switch (s.baseDifficulty) {
                case BASE_EASY -> {
                    Supply.give(p, Items.IRON_SWORD, 1, marked);
                    Supply.give(p, Items.BOW, 1, marked);
                    Supply.give(p, Items.ARROW, 64, marked);
                    Supply.give(p, Items.BREAD, 32, marked);
                    Supply.give(p, Items.COBBLESTONE, 64, marked);
                }
                case BASE_NORMAL -> {
                    Supply.give(p, Items.STONE_SWORD, 1, marked);
                    Supply.give(p, Items.BREAD, 12, marked);
                    Supply.give(p, Items.COBBLESTONE, 32, marked);
                }
                case BASE_HARD, BASE_MARATHON -> {
                    Supply.give(p, Items.WOODEN_SWORD, 1, marked);
                    Supply.give(p, Items.BREAD, 6, marked);
                }
                default -> Supply.give(p, Items.BREAD, 2, marked);
            }
        }

        public static String disable(MinecraftServer server) {
            HordeState s = HordeState.get(server);
            if (busy(server)) return "You cannot leave base mode during a horde.";
            s.baseMode = false;
            s.setDirty();
            return "Base mode OFF. Your base, points and skills are kept.";
        }

        public static String upgrade(ServerPlayer player) {
            MinecraftServer server = player.server;
            HordeState s = HordeState.get(server);
            if (!s.baseMode || s.baseLevel == 0) return "Turn base mode on and place a base first.";
            if (Spread.pit(s) && !Spread.viaPit) return "Throw a diamond into the base pit to upgrade your base.";
            if (busy(server)) return "You cannot upgrade during a horde.";
            if (s.baseLevel >= maxLevel(s)) return "Your base is already a " + forms(s)[s.baseLevel - 1] + ", the highest form.";
            if (s.basePoints < cost(s)) return "You need " + cost(s) + " base points. You have " + s.basePoints + ".";
            BlockPos origin = BlockPos.of(s.basePos);
            if (!server.overworld().hasChunkAt(origin)) return "Go closer to your base first.";
            if (needsMaterials(s)) {
                // Check everything before taking anything.
                for (Material m : materials(s)) {
                    if (count(player.getInventory(), m.item()) < m.count()) {
                        return "You need these in your inventory: " + describe(s);
                    }
                }
                for (Material m : materials(s)) take(player.getInventory(), m.item(), m.count());
            }
            s.basePoints -= cost(s);
            s.baseLevel++;
            s.wallDamage = 0;
            s.setDirty();
            build(server.overworld(), origin, s.baseLevel, s.baseDifficulty, s.oritechBase);
            if (s.oritechBase) oritechReward(player, s);
            return "Your base evolved into a " + forms(s)[s.baseLevel - 1] + "!";
        }

        public static String repair(ServerPlayer player) {
            MinecraftServer server = player.server;
            HordeState s = HordeState.get(server);
            if (!s.baseMode || s.baseLevel == 0) return "Turn base mode on and place a base first.";
            if (busy(server)) return "You cannot repair during a horde.";
            BlockPos origin = BlockPos.of(s.basePos);
            if (!server.overworld().hasChunkAt(origin)) return "Go closer to your base first.";
            String missing = Siege.payRepair(player, s);
            if (missing != null) return missing;
            build(server.overworld(), origin, s.baseLevel, s.baseDifficulty, s.oritechBase);
            s.wallDamage = 0;
            s.setDirty();
            return "Base repaired.";
        }

        /** Buys the given tier (0-3) of a branch (0-3). */
        public static String buySkill(MinecraftServer server, int branch, int tier) {
            HordeState s = HordeState.get(server);
            if (!s.baseMode || s.baseLevel == 0) return "Turn base mode on and place a base first.";
            if (busy(server)) return "You cannot learn skills during a horde.";
            if (s.skills[branch] > tier) return "You already have that skill.";
            if (s.skills[branch] < tier) return "Unlock the skill before it first.";
            if (s.baseLevel < tier + 2) return "Your base must be a " + forms(s)[tier + 1] + " first.";
            int price = tier + 1;
            if (s.skillPoints < price) return "You need " + price + " skill points. You have " + s.skillPoints + ".";
            s.skillPoints -= price;
            s.skills[branch]++;
            s.setDirty();
            return "Learned " + SKILL_NAMES[branch][tier] + "!";
        }

        static void onWaveWon(MinecraftServer server, HordeState s, Horde h, List<ServerPlayer> players) {
            s.basePoints++;
            s.skillPoints += h.difficulty.skillPoints();
            s.setDirty();
            announce(players, "+1 base point, +" + h.difficulty.skillPoints() + " skill points. Type /horde base skills");
            if (s.baseLevel == 0) return;
            int industry = s.skills[2], survival = s.skills[3];
            boolean marked = s.supplyMode;
            for (ServerPlayer p : players) {
                if (industry >= 1) {
                    Supply.give(p, Items.IRON_INGOT, 4, marked);
                    Supply.give(p, Items.ARROW, 16, marked);
                }
                if (industry >= 3) {
                    Supply.give(p, Items.COBBLESTONE, 64, marked);
                    Supply.give(p, Items.TORCH, 16, marked);
                }
                if (industry >= 4) Supply.give(p, Items.DIAMOND, 2, marked);
                if (industry >= 1) giveModded(p, "oritech:nickel_ingot", 4, marked);
                if (industry >= 3) giveModded(p, "oritech:plastic_sheet", 8, marked);
                if (industry >= 4) giveModded(p, "oritech:steel_ingot", 4, marked);
                if (survival >= 1) Supply.give(p, Items.BREAD, 8, marked);
                if (survival >= 4) Supply.give(p, Items.GOLDEN_APPLE, 2, marked);
                if (has(s, 1, 1)) {
                    Supply.give(p, Items.ARROW, 48, marked);
                    Supply.give(p, Items.IRON_INGOT, 4, marked);
                }
                if (has(s, 3, 1)) {
                    Supply.give(p, Items.IRON_INGOT, 8, marked);
                    Supply.give(p, Items.GOLD_INGOT, 4, marked);
                    Supply.give(p, Items.COAL, 16, marked);
                }
            }
            BlockPos origin = BlockPos.of(s.basePos);
            if (industry >= 2 && server.overworld().hasChunkAt(origin)) {
                s.wallDamage = 0;
                build(server.overworld(), origin, s.baseLevel, s.baseDifficulty, s.oritechBase);
            }
        }

        /** Does nothing if the mod that owns the item is not installed. */
        private static void giveModded(ServerPlayer p, String id, int count, boolean marked) {
            BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(id))
                    .ifPresent(item -> Supply.give(p, item, count, marked));
        }

        /** Runs once a second while base mode is on. */
        static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
            ServerLevel level = server.overworld();
            BlockPos origin = BlockPos.of(s.basePos);
            Vec3 center = Vec3.atBottomCenterOf(origin);
            boolean fighting = !s.hordes.isEmpty();
            int defense = s.skills[0], combat = s.skills[1], survival = s.skills[3];

            for (ServerPlayer p : players) {
                boolean home = p.position().distanceTo(center) <= 16;
                if (home && defense >= 1) effect(p, MobEffects.DAMAGE_RESISTANCE, 0);
                if (home && survival >= 2) effect(p, MobEffects.REGENERATION, 0);
                if (home && survival >= 3) effect(p, MobEffects.HEALTH_BOOST, 1);
                if (fighting && combat >= 1) effect(p, MobEffects.DAMAGE_BOOST, combat >= 4 ? 1 : 0);
                if (fighting && combat >= 2) effect(p, MobEffects.MOVEMENT_SPEED, 0);
                if (home && has(s, 3, 2)) effect(p, MobEffects.DIG_SPEED, 0);
            }
            if (has(s, 3, 3)) produce(server, s, players, center);
            if (!fighting || !level.hasChunkAt(origin)) return;

            List<Mob> enemies = level.getEntitiesOfClass(Mob.class, new AABB(origin).inflate(32),
                    m -> m.isAlive() && m.getTags().contains(TAG));
            Mob nearest = null;
            boolean powered = !s.event.equals("blackout") || Rooms.has(s, Rooms.Room.GENERATOR);
            for (Mob m : enemies) {
                double distance = m.position().distanceTo(center);
                if (defense >= 2 && distance <= 10) m.hurt(level.damageSources().magic(), 2f);
                if (powered && defense >= 3) m.addEffect(new MobEffectInstance(MobEffects.GLOWING, 60, 0, false, false));
                if (distance <= 20 && (nearest == null || distance < nearest.position().distanceTo(center))) nearest = m;
            }
            if (powered && defense >= 4 && nearest != null) nearest.hurt(level.damageSources().magic(), 6f);

            if (has(s, 2, 2)) {
                for (Mob m : enemies) {
                    if (m.position().distanceTo(center) <= 14) {
                        m.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 40, 1, false, false));
                    }
                }
            }
            if (powered && has(s, 1, 2)) {
                List<Mob> targets = enemies.stream()
                        .filter(m -> m.isAlive() && m.position().distanceTo(center) <= 24)
                        .sorted(Comparator.comparingDouble((Mob m) -> m.position().distanceToSqr(center)))
                        .limit(2)
                        .toList();
                for (Mob m : targets) {
                    m.hurt(level.damageSources().magic(), Rooms.has(s, Rooms.Room.GENERATOR) ? 6f : 4f);
                    level.sendParticles(ParticleTypes.CRIT, m.getX(), m.getY(0.5), m.getZ(), 12, 0.3, 0.4, 0.3, 0.1);
                }
                if (!targets.isEmpty()) {
                    level.playSound(null, origin, SoundEvents.ARROW_SHOOT, SoundSource.BLOCKS, 1.5f, 0.8f);
                }
            }

            if (combat >= 3 && !enemies.isEmpty()) golems(level, origin, "nightsiege_guard", 2, 2.5);
            if (has(s, 1, 3) && !enemies.isEmpty()) golems(level, origin, "nightsiege_soldier", 3, -1.5);
            if (Rooms.has(s, Rooms.Room.BARRACKS) && !enemies.isEmpty()) {
                golems(level, origin, "nightsiege_barracks", 1, 1.5);
            }
        }

        /** Adds one golem per call until the base has the wanted number with this tag. */
        private static void golems(ServerLevel level, BlockPos origin, String tag, int wanted, double offset) {
            int present = level.getEntitiesOfClass(IronGolem.class, new AABB(origin).inflate(48),
                    g -> g.isAlive() && g.getTags().contains(tag)).size();
            if (present >= wanted) return;
            IronGolem golem = EntityType.IRON_GOLEM.create(level);
            if (golem == null) return;
            golem.moveTo(origin.getX() + offset, origin.getY(), origin.getZ() + 0.5, 0f, 0f);
            golem.setPlayerCreated(true);
            golem.addTag(tag);
            if (level.noCollision(golem)) level.addFreshEntity(golem);
        }

        /** Industrial Factory: once a day, players at home collect what the base made. */
        private static void produce(MinecraftServer server, HordeState s, List<ServerPlayer> players, Vec3 center) {
            int day = currentDay(server);
            if (day <= s.lastProductionDay) return;
            List<ServerPlayer> home = players.stream().filter(p -> p.position().distanceTo(center) <= 24).toList();
            if (home.isEmpty()) return;
            s.lastProductionDay = day;
            s.setDirty();
            for (ServerPlayer p : home) {
                Supply.give(p, Items.IRON_INGOT, 8, s.supplyMode);
                Supply.give(p, Items.DIAMOND, 1, s.supplyMode);
                Supply.give(p, Items.ARROW, 16, s.supplyMode);
                Supply.give(p, Items.BREAD, 4, s.supplyMode);
            }
            announce(home, "Your factory delivered today's supplies.");
        }

        private static void effect(ServerPlayer p, Holder<MobEffect> type, int amplifier) {
            p.addEffect(new MobEffectInstance(type, 60, amplifier, true, false, true));
        }

        /** Never flattens terrain: it only fills open space, ground and earlier base blocks. */
        private static void build(ServerLevel level, BlockPos origin, int tier, HordeState.Level difficulty,
                                  boolean oritech) {
            HordeState hs = HordeState.get(level.getServer());
            buildRaw(level, origin, hs.castleBase ? Math.min(tier, 8) : tier, difficulty, oritech);
            if (hs.castleBase) Spread.castleExtras(level, origin, tier);
            // Overlord + Rift mode: the base gets a rift pit and slowly turns into the Nether.
            Spread.finish(level, origin, tier);
        }

        private static void buildRaw(ServerLevel level, BlockPos origin, int tier, HordeState.Level difficulty,
                                     boolean oritech) {
            Block wall = WALLS[Math.min(tier, WALLS.length) - 1];
            // Oritech bases get machine plating floors. Walls stay vanilla so hordes can still attack them.
            Block plating = oritech ? BuiltInRegistries.BLOCK
                    .getOptional(ResourceLocation.fromNamespaceAndPath("oritech", "machine_plating_block"))
                    .orElse(null) : null;
            if (tier == 1) {
                // Easy 9x9 dirt, Normal 5x5 dirt, Hard and Nightmare only the marker.
                int radius = difficulty == HordeState.Level.BASE_EASY ? 4
                        : difficulty == HordeState.Level.BASE_NORMAL ? 2 : -1;
                for (int x = -radius; x <= radius; x++) {
                    for (int z = -radius; z <= radius; z++) floor(level, origin.offset(x, -1, z), plating != null ? plating : Blocks.DIRT);
                }
                if (difficulty == HordeState.Level.BASE_EASY) {
                    for (int x : new int[]{-4, 4}) {
                        for (int z : new int[]{-4, 4}) put(level, origin.offset(x, 0, z), Blocks.TORCH);
                    }
                    put(level, origin.offset(-3, 0, -3), Blocks.CRAFTING_TABLE);
                }
                return;
            }
            for (int x = -7; x <= 7; x++) {
                for (int z = -7; z <= 7; z++) {
                    int ring = Math.max(Math.abs(x), Math.abs(z));
                    boolean doorway = x == 0 && z > 0;
                    if (ring <= 6) floor(level, origin.offset(x, -1, z), plating != null ? plating : wall);
                    // Roof from Stronghold up.
                    if (ring <= 6 && tier >= 4) put(level, origin.offset(x, 4, z), wall);
                    if (ring == 6 || (ring == 7 && tier >= 4)) {
                        int height = tier == 2 ? 3 : 4;
                        for (int y = 0; y < height; y++) {
                            if (!(doorway && y < 2)) put(level, origin.offset(x, y, z), wall);
                        }
                    }
                    if (tier >= 3 && ring == 6) {
                        if ((x + z) % 2 == 0) put(level, origin.offset(x, 5, z), wall);
                        if (Math.abs(x) == 6 && Math.abs(z) == 6) {
                            for (int y = 4; y <= 7; y++) put(level, origin.offset(x, y, z), wall);
                        }
                    }
                }
            }
            for (int x : new int[]{-4, 4}) {
                for (int z : new int[]{-4, 4}) {
                    put(level, origin.offset(x, 0, z), tier >= 5 ? Blocks.GLOWSTONE : Blocks.TORCH);
                }
            }
            // Bastion: an outer wall. Sanctum: lit outer towers. Legend: a third, taller wall.
            if (tier >= 6) ring(level, origin, 9, 3, Blocks.OBSIDIAN);
            if (tier >= 7) {
                for (int x : new int[]{-9, 9}) {
                    for (int z : new int[]{-9, 9}) {
                        for (int y = 3; y <= 6; y++) put(level, origin.offset(x, y, z), Blocks.OBSIDIAN);
                        put(level, origin.offset(x, 7, z), Blocks.SEA_LANTERN);
                    }
                }
            }
            if (tier >= 8) ring(level, origin, 11, 5, Blocks.CRYING_OBSIDIAN);

            put(level, origin.offset(-5, 0, -5), Blocks.CRAFTING_TABLE);
            put(level, origin.offset(-4, 0, -5), Blocks.FURNACE);
            if (tier >= 3) put(level, origin.offset(4, 0, -5), Blocks.ANVIL);
            if (tier >= 4) put(level, origin.offset(5, 0, -5), Blocks.ENCHANTING_TABLE);

            BlockPos door = origin.offset(0, 0, 6);
            if (level.getBlockState(door).canBeReplaced() && level.getBlockState(door.above()).canBeReplaced()) {
                BlockState state = Blocks.SPRUCE_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH);
                level.setBlock(door, state.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER), 18);
                level.setBlock(door.above(), state.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), 18);
            }
        }

        /** A square wall with a gap for the entrance. */
        private static void ring(ServerLevel level, BlockPos origin, int radius, int height, Block block) {
            for (int x = -radius; x <= radius; x++) {
                for (int z = -radius; z <= radius; z++) {
                    if (Math.max(Math.abs(x), Math.abs(z)) != radius) continue;
                    for (int y = 0; y < height; y++) {
                        if (!(x == 0 && z > 0 && y < 2)) put(level, origin.offset(x, y, z), block);
                    }
                }
            }
        }

        private static boolean isBaseBlock(BlockState state) {
            return Arrays.stream(WALLS).anyMatch(block -> state.is(block));
        }

        private static void floor(ServerLevel level, BlockPos pos, Block block) {
            BlockState old = level.getBlockState(pos);
            if (old.canBeReplaced() || isBaseBlock(old) || old.is(BlockTags.DIRT) || old.is(BlockTags.SAND)
                    || old.is(BlockTags.BASE_STONE_OVERWORLD)) {
                level.setBlock(pos, block.defaultBlockState(), 3);
            }
        }

        /** Fills gaps and upgrades earlier base blocks, but leaves anything else the player placed. */
        private static void put(ServerLevel level, BlockPos pos, Block block) {
            BlockState old = level.getBlockState(pos);
            if (!old.canBeReplaced() && !isBaseBlock(old) && !old.is(Blocks.TORCH)) return;
            AABB space = new AABB(pos);
            if (block != Blocks.TORCH && level.players().stream().anyMatch(p -> p.getBoundingBox().intersects(space))) return;
            level.setBlock(pos, block.defaultBlockState(), 3);
        }
    }

    /** Night events change a wave; day events add something to find in the world. */
    public static final class Events {
        public static final List<String> NAMES = List.of(
                "assault", "bloodmoon", "siege", "hunt", "blackout", "migration", "supply", "settlement");

        /** Harder difficulties see events more often. */
        private static boolean happens(MinecraftServer server, HordeState s) {
            HordeState.Level d = s.baseMode ? s.baseDifficulty : s.difficulty;
            int tier = d.isBase() ? d.costFactor() - 1 : d.ordinal();
            return server.overworld().getRandom().nextDouble() < 0.25 + 0.17 * tier;
        }

        static String rollNight(MinecraftServer server, HordeState s, int day) {
            if (!Config.get().events || day < 6 || day >= Config.get().finalDay || !happens(server, s)) return "";
            List<String> options = new ArrayList<>(List.of("assault", "bloodmoon"));
            if (day >= 16) options.add("siege");
            if (day >= 20) options.add("hunt");
            if (s.apocalypse && day >= 12) options.add("blackout");
            if (s.apocalypse && day >= 18) options.add("migration");
            return options.get(server.overworld().getRandom().nextInt(options.size()));
        }

        static String warning(String event) {
            return switch (event) {
                case "assault" -> "WARNING: Horde Assault. A much larger wave is coming.";
                case "bloodmoon" -> "WARNING: Blood Moon. A long night, and enemies are faster and stronger.";
                case "siege" -> "WARNING: Siege Night. Wall breakers are coming.";
                case "hunt" -> "WARNING: The Hunt. Something is tracking you, and walls will not stop it.";
                case "blackout" -> "WARNING: Blackout. Darkness falls, and base turrets and watchtower go offline.";
                case "migration" -> "WARNING: Migration. A huge river of the infected is passing through.";
                default -> "";
            };
        }

        static void addToWave(String event, Horde h, List<Horde.Pending> mobs, int day, double scale) {
            switch (event) {
                case "assault" -> {
                    int extra = Math.max(4, mobs.size() / 2);
                    for (int i = 0; i < extra; i++) mobs.add(new Horde.Pending("minecraft:zombie", 0));
                }
                case "bloodmoon" -> addSpecial(mobs, Variant.RUNNER, day, 1, 4, scale);
                case "siege" -> {
                    addSpecial(mobs, Variant.DEMOLISHER, day, 1, 2 + day / 25, scale);
                    addSpecial(mobs, Variant.BRUTE, day, 1, 2, scale);
                }
                case "hunt" -> h.queue.add(new Horde.Pending(Variant.HUNTER.id(), 0));
                case "blackout" -> addSpecial(mobs, Variant.STALKER, day, 1, 2, scale);
                case "migration" -> {
                    int crowd = Math.max(20, mobs.size());
                    for (int i = 0; i < crowd; i++) mobs.add(new Horde.Pending("minecraft:zombie", 0));
                }
                default -> {
                }
            }
            Collections.shuffle(mobs);
        }

        /** A Blood Moon night passes at half speed. */
        static void lengthenNight(MinecraftServer server, HordeState s) {
            if (!s.event.equals("bloodmoon") || s.hordes.isEmpty() || server.getTickCount() % 2 != 0) return;
            ServerLevel level = server.overworld();
            long time = level.getDayTime() % 24000L;
            if (time >= 13000 && time < 23000 && level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)) {
                level.setDayTime(level.getDayTime() - 1);
            }
        }

        /** At most one roll per day, on mornings without a horde. */
        static void daytime(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
            Config c = Config.get();
            int day = currentDay(server);
            long time = server.overworld().getDayTime() % 24000L;
            if (!c.events || players.isEmpty() || day < 3 || day <= s.lastEventDay || time < 1000 || time > 6000) return;
            if (day >= c.firstHordeDay && (day - c.firstHordeDay) % c.daysBetweenHordes == 0) return;
            s.lastEventDay = day;
            s.setDirty();
            if (!happens(server, s)) return;
            RandomSource random = server.overworld().getRandom();
            ServerPlayer near = players.get(random.nextInt(players.size()));
            spawnSite(server, s, near, random.nextInt(3) == 0);
        }

        /** Creates a supply drop or lost settlement 60 to 100 blocks from the player. */
        public static boolean spawnSite(MinecraftServer server, HordeState s, ServerPlayer player, boolean settlement) {
            ServerLevel level = server.overworld();
            RandomSource random = level.getRandom();
            for (int attempt = 0; attempt < 32; attempt++) {
                double angle = random.nextDouble() * Math.PI * 2;
                double distance = 60 + random.nextDouble() * 40;
                int x = (int) Math.floor(player.getX() + Math.cos(angle) * distance);
                int z = (int) Math.floor(player.getZ() + Math.sin(angle) * distance);
                if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
                BlockPos pos = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
                BlockState here = level.getBlockState(pos);
                if (!here.canBeReplaced() || !here.getFluidState().isEmpty()
                        || !level.getBlockState(pos.below()).blocksMotion()) continue;

                if (settlement) {
                    for (int dx = -3; dx <= 3; dx++) {
                        for (int dz = -3; dz <= 3; dz++) Base.floor(level, pos.offset(dx, -1, dz), Blocks.COBBLESTONE);
                    }
                    for (int dx : new int[]{-3, 3}) {
                        for (int dz : new int[]{-3, 3}) Base.put(level, pos.offset(dx, 0, dz), Blocks.TORCH);
                    }
                    Base.put(level, pos.offset(2, 0, 0), Blocks.CAMPFIRE);
                }
                level.setBlock(pos, Blocks.BARREL.defaultBlockState(), 3);
                if (level.getBlockEntity(pos) instanceof BarrelBlockEntity barrel) fill(barrel, s.supplyMode, settlement);

                if (settlement) {
                    defender(level, EntityType.IRON_GOLEM, pos.offset(-2, 0, 0));
                    defender(level, EntityType.VILLAGER, pos.offset(0, 0, 2));
                    defender(level, EntityType.VILLAGER, pos.offset(0, 0, -2));
                } else {
                    for (int dx : new int[]{-3, 3}) guard(level, EntityType.ZOMBIE, pos.offset(dx, 0, 0));
                    for (int dz : new int[]{-3, 3}) guard(level, EntityType.SKELETON, pos.offset(0, 0, dz));
                }
                announce(overworldPlayers(server), (settlement ? "A lost settlement was spotted" : "A supply drop landed")
                        + " at X " + pos.getX() + ", Y " + pos.getY() + ", Z " + pos.getZ());
                return true;
            }
            return false;
        }

        private static void fill(BarrelBlockEntity barrel, boolean marked, boolean settlement) {
            Item[] items = {Items.BREAD, Items.ARROW, Items.IRON_INGOT, Items.GOLDEN_APPLE, Items.COBBLESTONE};
            int[] counts = {16, 32, 8, 2, 64};
            for (int i = 0; i < items.length; i++) {
                barrel.setItem(i * 2, Supply.stack(items[i], counts[i], marked));
            }
            if (settlement) barrel.setItem(13, Supply.stack(Items.DIAMOND, 3, marked));
        }

        private static <T extends Mob> T defender(ServerLevel level, EntityType<T> type, BlockPos pos) {
            T mob = type.create(level);
            if (mob == null) return null;
            mob.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0f, 0f);
            mob.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null);
            mob.setPersistenceRequired();
            if (mob instanceof IronGolem golem) golem.setPlayerCreated(true);
            if (level.noCollision(mob)) level.addFreshEntity(mob);
            return mob;
        }

        /** Ordinary hostile mobs, not part of any horde. Helmets stop them burning. */
        private static <T extends Mob> void guard(ServerLevel level, EntityType<T> type, BlockPos pos) {
            T mob = defender(level, type, pos);
            if (mob != null) mob.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        }
    }

    /** The lodestone placed with the base. If enemies wear it down, the horde is lost. */
    public static final class Core {
        static boolean active(HordeState s) {
            // The Last Stand always puts the core at risk.
            return Config.get().baseCore && s.baseLevel > 0 && ((s.coreMode && s.baseMode) || s.standPhase > 0);
        }

        public static String toggle(MinecraftServer server) {
            HordeState s = HordeState.get(server);
            if (busy(server)) return "You cannot switch core mode during a horde.";
            if (!Config.get().baseCore) return "Core mode is disabled in the config file.";
            s.coreMode = !s.coreMode;
            s.coreDamage = 0;
            s.setDirty();
            if (!s.coreMode) return "Core mode OFF.";
            return "Core mode ON. With base mode on and a base placed, protect the lodestone or lose.";
        }

        static BlockPos pos(HordeState s) {
            return BlockPos.of(s.basePos).offset(0, 0, -2);
        }

        public static int maxHealth(HordeState s) {
            return 100 + 50 * Math.max(0, s.baseLevel - 1) + 25 * s.skills[0]
                    + (Base.has(s, 2, 1) ? 100 : 0);
        }

        static void restore(ServerLevel level, HordeState s) {
            if (level.hasChunkAt(pos(s)) && level.getBlockState(pos(s)).canBeReplaced()) {
                level.setBlock(pos(s), Blocks.LODESTONE.defaultBlockState(), 3);
            }
        }

        /** Once a second: each enemy next to the core damages it. */
        static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
            if (!active(s) || s.hordes.isEmpty()) return;
            ServerLevel level = server.overworld();
            BlockPos core = pos(s);
            if (!level.hasChunkAt(core)) return;
            int damage = 0;
            for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(core).inflate(2.5),
                    mob -> mob.isAlive() && mob.getTags().contains(TAG))) {
                Variant v = Variant.of(m);
                damage += v == Variant.SIEGE_TITAN || v == Variant.BREACHER ? 5 : 1;
            }
            if (damage == 0) {
                if (Base.has(s, 2, 3) && s.coreDamage > 0) {
                    s.coreDamage--;
                    s.setDirty();
                }
                return;
            }
            damage = Math.min(10, damage);
            // Last Bastion halves it, rounding up.
            if (Base.has(s, 2, 3)) damage = (damage + 1) / 2;
            s.coreDamage += damage;
            s.setDirty();

            int left = maxHealth(s) - s.coreDamage;
            if (left > 0) {
                for (ServerPlayer p : players) {
                    p.displayClientMessage(Component.literal("Your base core is under attack: "
                            + left + "/" + maxHealth(s)), true);
                }
                return;
            }
            // Defeat: no rewards, and saved base points are lost. Forms and skills are kept.
            s.basePoints = 0;
            if (s.standPhase > 0) Stand.finish(server, s, "The base core was destroyed.");
            s.coreDamage = 0;
            stop(server);
            announce(players, "DEFEAT! Your base core was destroyed. Your saved base points are lost.");
        }
    }

    /** The endgame: a preparation period, then a six-phase siege and a score. */
    public static final class Stand {
        static final String[] PHASES = {
                "Scouts", "First Wave", "The Breach", "Elite Wave", "The Boss", "Endless Swarm"};

        public static String prepare(MinecraftServer server) {
            HordeState s = HordeState.get(server);
            if (busy(server)) return "Wait until the current horde is over.";
            if (!s.apocalypse) return "The Last Stand needs Apocalypse mode.";
            if (s.standStartDay > 0) return "The Last Stand arrives on day " + s.standStartDay + ".";
            if (!s.baseMode || s.baseLevel == 0 || s.baseLevel < Base.maxLevel(s)) {
                return "Locked: turn base mode on and evolve your base to its highest form.";
            }
            s.standStartDay = currentDay(server) + Math.max(1, Config.get().lastStandPrepDays);
            s.setDirty();
            announce(overworldPlayers(server), "A catastrophe is coming. The Last Stand begins on the night of day "
                    + s.standStartDay + ". Prepare!");
            return "The countdown has begun.";
        }

        /** Starts at once, skipping the requirements. For testing. */
        public static String startNow(MinecraftServer server) {
            if (HordeState.get(server).infection) return "Turn Infection mode off first.";
            stop(server);
            HordeState s = HordeState.get(server);
            s.apocalypse = true;
            begin(server, s);
            return "The Last Stand has begun.";
        }

        private static void begin(MinecraftServer server, HordeState s) {
            s.standStartDay = 0;
            s.warningTicks = -1;
            s.event = "";
            s.standPhase = 1;
            s.standBreak = 10;
            s.standSeconds = 0;
            s.standKills = 0;
            s.swarmRound = 0;
            s.coreDamage = 0;
            s.setDirty();
            if (Core.active(s)) Core.restore(server.overworld(), s);
            title(overworldPlayers(server), "THE LAST STAND");
        }

        /** Runs once a second. */
        static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
            if (players.isEmpty()) return;
            if (s.standPhase == 0) {
                if (s.standStartDay == 0 || !s.hordes.isEmpty()) return;
                int day = currentDay(server);
                long time = server.overworld().getDayTime() % 24000L;
                if (day > s.standStartDay || (day == s.standStartDay && time >= 13000)) begin(server, s);
                return;
            }
            s.standSeconds++;
            s.setDirty();
            if (s.hordes.isEmpty()) {
                if (s.standBreak > 0) s.standBreak--;
                else spawnPhase(s, players);
            } else if (s.standPhase == 6) {
                // The swarm never runs out; each refill is larger.
                Horde h = s.hordes.get(0);
                if (h.queue.size() < 10) {
                    int size = 20 + 5 * s.swarmRound++;
                    for (int i = 0; i < size; i++) {
                        String type = i % 5 == 0 ? Variant.RUNNER.id()
                                : i % 7 == 0 ? Variant.CRAWLER.id() : "minecraft:zombie";
                        h.queue.add(new Horde.Pending(type, Math.min(4, s.swarmRound / 2)));
                    }
                    h.total += size;
                }
            }
        }

        private static void spawnPhase(HordeState s, List<ServerPlayer> players) {
            Horde h = new Horde();
            h.day = Config.get().finalDay;
            h.difficulty = s.baseMode ? s.baseDifficulty : s.difficulty;
            players.forEach(p -> h.players.add(p.getUUID()));
            double scale = Spread.castleMult(s) * Config.get().enemyCountMultiplier * h.difficulty.count
                    * (1 + Config.get().extraPlayerScaling * (players.size() - 1));
            switch (s.standPhase) {
                case 1 -> {
                    add(h, Variant.RUNNER.id(), 6, 0, scale);
                    add(h, Variant.STALKER.id(), 2, 0, scale);
                }
                case 2 -> {
                    add(h, "minecraft:zombie", 18, 2, scale);
                    add(h, "minecraft:skeleton", 8, 2, scale);
                }
                case 3 -> {
                    h.queue.add(new Horde.Pending(Variant.BREACHER.id(), 0));
                    add(h, Variant.BRUTE.id(), 4, 0, scale);
                    add(h, Variant.DEMOLISHER.id(), 3, 0, scale);
                    add(h, "minecraft:zombie", 10, 3, scale);
                }
                case 4 -> {
                    add(h, Variant.HUNTER.id(), 1, 0, scale);
                    add(h, Variant.SCREAMER.id(), 1, 0, scale);
                    add(h, "minecraft:wither_skeleton", 6, 4, scale);
                    add(h, "minecraft:vindicator", 5, 0, scale);
                }
                case 5 -> {
                    h.queue.add(new Horde.Pending(Variant.SIEGE_TITAN.id(), 0));
                    h.queue.add(new Horde.Pending(Variant.WARDEN_MUTANT.id(), 0));
                    h.queue.add(new Horde.Pending(Variant.MOTHER.id(), 0));
                    add(h, "minecraft:zombie", 10, 4, scale);
                }
                default -> add(h, "minecraft:zombie", 20, 1, scale);
            }
            h.total = h.queue.size();
            s.hordes.add(h);
            title(players, "Phase " + s.standPhase + ": " + PHASES[s.standPhase - 1]);
        }

        private static void add(Horde h, String type, int count, int gear, double scale) {
            int total = (int) Math.max(1, Math.round(count * scale));
            for (int i = 0; i < total; i++) h.queue.add(new Horde.Pending(type, gear));
        }

        static void phaseCleared(HordeState s, List<ServerPlayer> players) {
            for (ServerPlayer p : players) {
                Supply.give(p, Items.COOKED_BEEF, 8, s.supplyMode);
                Supply.give(p, Items.ARROW, 32, s.supplyMode);
                Supply.give(p, Items.GOLDEN_APPLE, 2, s.supplyMode);
            }
            if (s.standPhase == 5) {
                title(players, "VICTORY!");
                announce(players, "The boss has fallen. Now survive the Endless Swarm for a higher score.");
            }
            s.standPhase = Math.min(6, s.standPhase + 1);
            s.standBreak = 20;
            s.setDirty();
        }

        public static void onPlayerDeath(ServerPlayer player) {
            MinecraftServer server = player.server;
            HordeState s = HordeState.get(server);
            // The swarm ends when nobody is left standing.
            if (s.standPhase == 6 && overworldPlayers(server).isEmpty()) {
                finish(server, s, "The swarm overwhelmed you.");
                stop(server);
            }
        }

        static void finish(MinecraftServer server, HordeState s, String reason) {
            int cleared = s.standPhase - 1;
            int skills = s.skills[0] + s.skills[1] + s.skills[2] + s.skills[3] + s.specTier;
            int coreLeft = Math.max(0, Core.maxHealth(s) - s.coreDamage);
            double multiplier = (s.baseMode ? s.baseDifficulty : s.difficulty).count;
            int score = (int) ((cleared * 1000 + s.standKills * 10 + s.standSeconds + s.baseLevel * 500
                    + skills * 200 + coreLeft * 5 + currentDay(server) * 20) * multiplier);
            s.standBest = Math.max(s.standBest, score);
            s.setDirty();
            List<ServerPlayer> everyone = server.getPlayerList().getPlayers();
            announce(everyone, "THE LAST STAND IS OVER. " + reason
                    + (cleared >= 5 ? " You beat the boss: VICTORY." : ""));
            announce(everyone, "Phases cleared: " + cleared + ", kills: " + s.standKills + ", time: "
                    + s.standSeconds / 60 + "m " + s.standSeconds % 60 + "s");
            announce(everyone, "Final score: " + score + "  (best: " + s.standBest + ")");
        }

        private static void title(List<ServerPlayer> players, String text) {
            for (ServerPlayer p : players) {
                p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(text)));
                p.playNotifySound(SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 64f, 1f);
            }
        }
    }
}
