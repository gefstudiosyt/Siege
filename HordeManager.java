package dev.nightsiege;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
        return s.warningTicks >= 0 || !s.hordes.isEmpty();
    }

    public static void tick(MinecraftServer server) {
        STALE.forEach(Entity::discard);
        STALE.clear();

        HordeState s = HordeState.get(server);
        Supply.tick(server, s);
        if (server.overworld().getDifficulty() == Difficulty.PEACEFUL) {
            s.hordes.forEach(h -> h.bar.removeAllPlayers());
            return;
        }
        List<ServerPlayer> players = overworldPlayers(server);

        if (s.warningTicks >= 0 && !players.isEmpty()) {
            if (s.warningTicks % 200 == 0 && s.warningTicks > 0) {
                announce(players, "Horde arrives in " + s.warningTicks / 20 + " seconds");
            }
            if (s.warningTicks-- == 0) start(server, s.warningDay);
            s.setDirty();
        }

        if (++ticks % 20 != 0) return;
        if (!busy(server)) checkSchedule(server, s, players);
        for (Iterator<Horde> it = s.hordes.iterator(); it.hasNext(); ) {
            Horde h = it.next();
            update(server, s, h, players);
            if (h.remaining() == 0) {
                h.bar.removeAllPlayers();
                it.remove();
                learn(s, h);
                if (s.baseMode) {
                    s.basePoints += h.difficulty.points();
                    announce(members(h, players), "Base points earned: " + h.difficulty.points()
                            + ". Type /horde base to see your upgrades.");
                }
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
        if (players.isEmpty() || day <= s.lastWaveDay || day < c.firstHordeDay) return;
        if (s.completed && !c.endlessMode) return;

        // If the final day was missed (e.g. an earlier horde was still alive), it is still owed.
        boolean overdueFinal = !s.completed && day > c.finalDay;
        boolean scheduled = (day - c.firstHordeDay) % c.daysBetweenHordes == 0 || day == c.finalDay;
        if (!scheduled && !overdueFinal) return;

        long time = server.overworld().getDayTime() % 24000L;
        int warning = c.warningSeconds * 20;
        if (time < NIGHT_START - warning || time >= 23000) return;

        s.lastWaveDay = day;
        s.warningDay = overdueFinal ? c.finalDay : day;
        s.warningTicks = warning;
        s.setDirty();
        announce(players, "Day " + s.warningDay + ": a horde is approaching!");
        for (ServerPlayer p : players) {
            p.playNotifySound(SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 64f, 1f);
        }
    }

    public static void start(MinecraftServer server, int day) {
        Config c = Config.get();
        HordeState s = HordeState.get(server);
        s.warningTicks = -1;
        s.setDirty();
        Waves.Wave wave = Waves.forDay(server, Math.min(day, c.finalDay));
        if (wave == null) return;

        for (List<ServerPlayer> group : group(overworldPlayers(server))) {
            Horde h = new Horde();
            h.day = day;
            h.difficulty = s.baseMode ? s.baseDifficulty : s.difficulty;
            group.forEach(p -> h.players.add(p.getUUID()));

            double scale = c.enemyCountMultiplier * h.difficulty.count * (1 + c.extraPlayerScaling * (group.size() - 1));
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
            Collections.shuffle(mobs);

            // Bosses go first so the active-mob cap never holds them back.
            if (day == c.finalDay) {
                for (int i = 0; i < c.finalWithers; i++) h.queue.add(new Horde.Pending("minecraft:wither", i % 4 + 100));
            } else {
                wave.bosses.forEach((type, count) -> {
                    for (int i = 0; i < count; i++) h.queue.add(new Horde.Pending(type, 0));
                });
            }
            h.queue.addAll(mobs);
            h.total = h.queue.size();
            s.hordes.add(h);
            announce(group, "The day " + day + " horde is here: " + h.total + " enemies!");
        }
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
        }

        RandomSource random = level.getRandom();
        h.seconds++;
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
                aggro(mob, target);
            } else if (h.missing.merge(id, 1, Integer::sum) > MISSING_LIMIT_SECONDS) {
                // Stuck in an unloaded chunk or another dimension: spawn a replacement.
                h.queue.addFirst(h.alive.remove(id));
                h.missing.remove(id);
            }
        }

        int budget = Math.min(SPAWNS_PER_SECOND, h.queue.size());
        for (int i = 0; i < budget && h.alive.size() < c.maxActiveMobs && !h.queue.isEmpty(); i++) {
            Horde.Pending next = h.queue.poll();
            ServerPlayer target = group.get(random.nextInt(group.size()));
            if (!spawn(level, h, next, target)) h.queue.addLast(next);
        }
    }

    /** Returns false if it should be retried later. */
    private static boolean spawn(ServerLevel level, Horde h, Horde.Pending pending, ServerPlayer target) {
        ResourceLocation id = ResourceLocation.tryParse(pending.type());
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

        BlockPos pos;
        if (mob instanceof WitherBoss && pending.equipment() >= 100) {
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
        scaleAttribute(mob.getAttribute(Attributes.MAX_HEALTH), h.difficulty.health);
        scaleAttribute(mob.getAttribute(Attributes.ATTACK_DAMAGE), h.difficulty.melee);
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
        for (Horde h : s.hordes) {
            if (!h.players.contains(source.getEntity().getUUID())) continue;
            if (source.is(DamageTypeTags.IS_PROJECTILE)) h.rangedKills++;
            else h.meleeKills++;
        }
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
                if (level.getDifficulty() == Difficulty.PEACEFUL) h.queue.add(p);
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
                    if (stack.isEmpty() || isSupply(stack)) continue;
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
                if (isSupply(inventory.getItem(i))) inventory.removeItemNoUpdate(i);
            }
            for (ItemStack stack : s.stash.remove(p.getUUID())) {
                if (!inventory.add(stack)) p.drop(stack, false);
            }
            s.owed.remove(p.getUUID());
            s.setDirty();
        }

        private static void give(ServerPlayer p, Item item, int count) {
            ItemStack stack = new ItemStack(item, count);
            CompoundTag mark = new CompoundTag();
            mark.putBoolean(MARK, true);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(mark));
            if (!p.getInventory().add(stack)) p.drop(stack, false);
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

    /** Base mode: a fortress that is upgraded with points from defeated waves. */
    public static final class Base {
        private static final int MAX_LEVEL = 5;
        private static final Block[] WALLS = {
                Blocks.OAK_PLANKS, Blocks.COBBLESTONE, Blocks.STONE_BRICKS, Blocks.DEEPSLATE_BRICKS, Blocks.OBSIDIAN};

        public static String info(MinecraftServer server) {
            HordeState s = HordeState.get(server);
            String text = "Base mode " + (s.baseMode ? "ON" : "OFF") + ", base difficulty: " + s.baseDifficulty.label
                    + ", base level " + s.baseLevel + "/" + MAX_LEVEL + ", points: " + s.basePoints;
            if (s.baseLevel > 0 && s.baseLevel < MAX_LEVEL) text += ", next upgrade costs " + s.baseLevel;
            return text;
        }

        /** Each method returns a message for the player. */
        public static String enable(ServerPlayer player) {
            MinecraftServer server = player.server;
            HordeState s = HordeState.get(server);
            if (busy(server)) return "Wait until the current horde is over.";
            if (s.baseMode) return "Base mode is already on.";
            if (s.baseLevel == 0) {
                ServerLevel level = server.overworld();
                if (player.serverLevel() != level) return "Build your base in the Overworld.";
                BlockPos origin = player.blockPosition();
                if (origin.getY() - 1 <= level.getMinBuildHeight() || origin.getY() + 9 >= level.getMaxBuildHeight()) {
                    return "You cannot build a base at this height.";
                }
                // Never overwrite chests, other containers or unbreakable blocks.
                for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-7, -1, -7), origin.offset(7, 8, 7))) {
                    if (level.getBlockEntity(pos) != null || level.getBlockState(pos).getDestroySpeed(level, pos) < 0) {
                        return "Something here would be destroyed (such as a chest). Try an open area.";
                    }
                }
                for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-7, 0, -7), origin.offset(7, 8, 7))) {
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                }
                for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-7, -1, -7), origin.offset(7, -1, 7))) {
                    level.setBlock(pos, Blocks.OAK_PLANKS.defaultBlockState(), 3);
                }
                s.basePos = origin.asLong();
                s.baseLevel = 1;
                build(level, origin, 1);
                put(level, origin.offset(-5, 0, -5), Blocks.CRAFTING_TABLE);
                put(level, origin.offset(-4, 0, -5), Blocks.FURNACE);
            }
            s.baseMode = true;
            s.setDirty();
            return "Base mode ON. Hordes are now harder than Nightmare.";
        }

        public static String disable(MinecraftServer server) {
            HordeState s = HordeState.get(server);
            if (busy(server)) return "You cannot leave base mode during a horde.";
            s.baseMode = false;
            s.setDirty();
            return "Base mode OFF. Your base and points are kept.";
        }

        public static String upgrade(MinecraftServer server) {
            HordeState s = HordeState.get(server);
            if (!s.baseMode) return "Turn base mode on first: /horde base on";
            if (busy(server)) return "You cannot upgrade during a horde.";
            if (s.baseLevel >= MAX_LEVEL) return "Your base is already at the highest level.";
            if (s.basePoints < s.baseLevel) return "You need " + s.baseLevel + " points. You have " + s.basePoints + ".";
            BlockPos origin = BlockPos.of(s.basePos);
            if (!server.overworld().hasChunkAt(origin)) return "Go closer to your base first.";
            s.basePoints -= s.baseLevel;
            s.baseLevel++;
            build(server.overworld(), origin, s.baseLevel);
            s.setDirty();
            return "Base upgraded to level " + s.baseLevel + "!";
        }

        public static String repair(MinecraftServer server) {
            HordeState s = HordeState.get(server);
            if (!s.baseMode) return "Turn base mode on first: /horde base on";
            if (busy(server)) return "You cannot repair during a horde.";
            BlockPos origin = BlockPos.of(s.basePos);
            if (!server.overworld().hasChunkAt(origin)) return "Go closer to your base first.";
            build(server.overworld(), origin, s.baseLevel);
            return "Base repaired.";
        }

        private static void build(ServerLevel level, BlockPos origin, int tier) {
            Block wall = WALLS[tier - 1];
            for (int x = -7; x <= 7; x++) {
                for (int z = -7; z <= 7; z++) {
                    int ring = Math.max(Math.abs(x), Math.abs(z));
                    boolean doorway = x == 0 && z > 0;
                    if (ring <= 6) {
                        put(level, origin.offset(x, -1, z), wall);
                        put(level, origin.offset(x, 4, z), wall);
                    }
                    if (ring == 6 || (ring == 7 && tier >= 4)) {
                        for (int y = 0; y < 4; y++) {
                            if (!(doorway && y < 2)) put(level, origin.offset(x, y, z), wall);
                        }
                    }
                    // Battlements and corner towers.
                    if (tier >= 3 && ring == 6) {
                        if ((x + z) % 2 == 0) put(level, origin.offset(x, 5, z), wall);
                        if (Math.abs(x) == 6 && Math.abs(z) == 6) {
                            for (int y = 5; y <= 7; y++) put(level, origin.offset(x, y, z), wall);
                        }
                    }
                }
            }
            for (int x : new int[]{-4, 4}) {
                for (int z : new int[]{-4, 4}) {
                    put(level, origin.offset(x, 0, z), tier >= 5 ? Blocks.GLOWSTONE : Blocks.TORCH);
                }
            }
            BlockPos door = origin.offset(0, 0, 6);
            if (level.getBlockState(door).canBeReplaced() && level.getBlockState(door.above()).canBeReplaced()) {
                BlockState state = Blocks.SPRUCE_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.NORTH);
                level.setBlock(door, state.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER), 18);
                level.setBlock(door.above(), state.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), 18);
            }
        }

        /** Fills gaps and upgrades earlier base blocks, but leaves anything else the player placed. */
        private static void put(ServerLevel level, BlockPos pos, Block block) {
            BlockState old = level.getBlockState(pos);
            boolean ours = Arrays.stream(WALLS).anyMatch(old::is) || old.is(Blocks.TORCH);
            if (!old.canBeReplaced() && !ours) return;
            AABB space = new AABB(pos);
            if (block != Blocks.TORCH && level.players().stream().anyMatch(p -> p.getBoundingBox().intersects(space))) return;
            level.setBlock(pos, block.defaultBlockState(), 3);
        }
    }
}
