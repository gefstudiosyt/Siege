package dev.nightsiege;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;

/**
 * How the infection spreads: from Hearts, from Nether Portals you build, or from timed Rifts you open.
 * Beating any of them reveals harder versions of all three.
 */
public final class Spread {
    public static final String[] NAMES = {"Heart", "Portal", "Rift"};
    private static int seconds;

    static int mode(HordeState s) {
        return s.trial == 0 ? s.spreadMode : 0;
    }

    private static boolean hard(HordeState s) {
        return s.trial == 0 && s.hardSpread;
    }

    static double heartMult(HordeState s) {
        double v = switch (mode(s)) {
            case 1 -> 0.4;
            case 2 -> 0.35;
            default -> 1.0;
        };
        return hard(s) ? v * 0.75 : v;
    }

    static double radius(HordeState s) {
        return switch (mode(s)) {
            case 1 -> 1.2;
            case 2 -> 1.5;
            default -> 1.0;
        };
    }

    static double spread(HordeState s) {
        double v = switch (mode(s)) {
            case 1 -> 1.2;
            case 2 -> 2.0;
            default -> 1.0;
        };
        return hard(s) ? v * 0.85 : v;
    }

    static int essence(HordeState s, int base, RandomSource random) {
        double factor = switch (mode(s)) {
            case 1 -> 0.7;
            case 2 -> 0.8;
            default -> 1.0;
        };
        if (hard(s)) factor *= 0.6;
        return factor == 1.0 ? base : (int) Math.floor(base * factor + random.nextDouble());
    }

    static int mutation(HordeState s) {
        return (hard(s) ? 2 : 0) + (mode(s) == 0 ? 0 : 1);
    }

    static int maxHearts(HordeState s) {
        return switch (mode(s)) {
            case 1 -> hard(s) ? 2 : 3;
            // The stronger your base, the more rifts you can hold open.
            case 2 -> Math.max(1, Math.min(3, 1 + s.baseLevel / 3));
            default -> 8;
        };
    }

    static int cost(HordeState s) {
        return switch (mode(s)) {
            case 1 -> hard(s) ? 40 : 30;
            case 2 -> hard(s) ? 35 : 25;
            default -> 25;
        };
    }

    static int spacing(HordeState s) {
        return switch (mode(s)) {
            case 1 -> 32;
            // Rifts share the pit in the middle of your base.
            case 2 -> pit(s) ? 0 : 24;
            default -> 48;
        };
    }

    /** Picks how to spread. Names: heart, portal, rift, and the same with _hard once revealed. */
    public static String choose(MinecraftServer server, String name) {
        HordeState s = HordeState.get(server);
        if (s.trial > 0) return "A trial is running. Use /horde trial stop first.";
        for (long heart : s.hearts) {
            if (heart != 0) return "Change this before you plant your first heart or portal.";
        }
        boolean wantsHard = name.endsWith("_hard");
        String base = wantsHard ? name.substring(0, name.length() - 5) : name;
        int mode = -1;
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equalsIgnoreCase(base)) mode = i;
        if (mode < 0) return "Choose heart, portal or rift.";
        if (wantsHard && !s.spreadRevealed) return "That is not unlocked yet.";
        s.spreadMode = mode;
        s.hardSpread = wantsHard;
        s.setDirty();
        return switch (mode) {
            case 1 -> "PORTAL (hard): you can only spread by building Nether portals, and they are fragile." + (wantsHard ? " (hard)" : "");
            case 2 -> "RIFT: needs your base. Open rifts near it; each spreads fast, then collapses." + (wantsHard ? " (hard)" : "");
            default -> "HEART: spread from Infection Hearts." + (wantsHard ? " (hard)" : "");
        };
    }

    /** A castle base (Overlord + Rift before placing it) makes everything four times as hard. */
    static double castleMult(HordeState s) {
        return s.castleBase && s.baseMode ? 4.0 : 1.0;
    }

    private static void wall(ServerLevel level, BlockPos p, net.minecraft.world.level.block.Block b) {
        net.minecraft.world.level.block.state.BlockState old = level.getBlockState(p);
        if (old.canBeReplaced() || old.is(Blocks.DIRT) || old.is(Blocks.GRASS_BLOCK) || old.is(Blocks.STONE)) {
            level.setBlock(p, b.defaultBlockState(), 2);
        }
    }

    /** Makes the base look like a castle: battlements, corner towers, a gatehouse, then keep towers, banners and a throne. */
    static void castleExtras(ServerLevel level, BlockPos o, int tier) {
        net.minecraft.world.level.block.Block[] mats = {Blocks.OAK_PLANKS, Blocks.OAK_PLANKS, Blocks.COBBLESTONE,
                Blocks.STONE_BRICKS, Blocks.STONE_BRICKS, Blocks.STONE_BRICKS, Blocks.DEEPSLATE_BRICKS,
                Blocks.DEEPSLATE_BRICKS, Blocks.POLISHED_BLACKSTONE_BRICKS, Blocks.OBSIDIAN};
        net.minecraft.world.level.block.Block b = mats[Math.min(tier, 10) - 1];
        // Battlements on top of the main wall.
        if (tier >= 2) {
            int top = tier == 2 ? 3 : 4;
            for (int x = -6; x <= 6; x++) {
                for (int z = -6; z <= 6; z++) {
                    if (Math.max(Math.abs(x), Math.abs(z)) == 6 && (x + z) % 2 == 0) wall(level, o.offset(x, top, z), b);
                }
            }
        }
        // Corner towers.
        if (tier >= 3) {
            int h = 4 + tier;
            for (int sx : new int[]{-1, 1}) {
                for (int sz : new int[]{-1, 1}) {
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            boolean edge = Math.abs(dx) == 1 || Math.abs(dz) == 1;
                            for (int y = 0; y <= h; y++) {
                                if (edge || y == h) wall(level, o.offset(sx * 7 + dx, y, sz * 7 + dz), b);
                            }
                            if (edge && (dx + dz) % 2 == 0) wall(level, o.offset(sx * 7 + dx, h + 1, sz * 7 + dz), b);
                        }
                    }
                    wall(level, o.offset(sx * 7, h, sz * 7), Blocks.AIR);
                    level.setBlock(o.offset(sx * 7, h, sz * 7), Blocks.TORCH.defaultBlockState(), 2);
                }
            }
        }
        // Gatehouse around the door.
        if (tier >= 4) {
            for (int y = 0; y <= 5; y++) {
                wall(level, o.offset(-2, y, 7), b);
                wall(level, o.offset(2, y, 7), b);
            }
            for (int x = -2; x <= 2; x++) wall(level, o.offset(x, 5, 7), b);
            for (int x = -2; x <= 2; x += 2) wall(level, o.offset(x, 6, 7), b);
        }
        // Outer curtain wall.
        if (tier >= 5) {
            for (int x = -10; x <= 10; x++) {
                for (int z = -10; z <= 10; z++) {
                    if (Math.max(Math.abs(x), Math.abs(z)) != 10 || (x == 0 && z > 0)) continue;
                    for (int y = 0; y < 3; y++) wall(level, o.offset(x, y, z), b);
                    if ((x + z) % 2 == 0) wall(level, o.offset(x, 3, z), b);
                }
            }
        }
        // Keep towers inside, with torches on top.
        if (tier >= 6) {
            for (int sx : new int[]{-1, 1}) {
                for (int sz : new int[]{-1, 1}) {
                    for (int y = 0; y <= 6; y++) wall(level, o.offset(sx * 3, y, sz * 3), b);
                    level.setBlock(o.offset(sx * 3, 7, sz * 3), Blocks.LANTERN.defaultBlockState(), 2);
                }
            }
        }
        // Banners on the gatehouse and walls.
        if (tier >= 7) {
            for (int x : new int[]{-2, 2}) level.setBlock(o.offset(x, 3, 8), Blocks.RED_BANNER.defaultBlockState(), 2);
            for (int x : new int[]{-4, 4}) level.setBlock(o.offset(x, 1, -5), Blocks.RED_CARPET.defaultBlockState(), 2);
        }
        // Throne room.
        if (tier >= 8) {
            level.setBlock(o.offset(0, 0, -5), Blocks.GOLD_BLOCK.defaultBlockState(), 2);
            level.setBlock(o.offset(0, 1, -5), Blocks.RED_CARPET.defaultBlockState(), 2);
            for (int x = -2; x <= 2; x++) level.setBlock(o.offset(x, 0, -4), Blocks.RED_CARPET.defaultBlockState(), 2);
        }
        // Great towers in the middle of each wall.
        if (tier >= 9) {
            for (int[] p : new int[][]{{-7, 0}, {7, 0}, {0, -7}}) {
                for (int y = 0; y <= 9; y++) wall(level, o.offset(p[0], y, p[1]), b);
                level.setBlock(o.offset(p[0], 10, p[1]), Blocks.SEA_LANTERN.defaultBlockState(), 2);
            }
        }
        // The crown: the Dark Throne.
        if (tier >= 10) {
            level.setBlock(o.offset(0, 0, -5), Blocks.NETHERITE_BLOCK.defaultBlockState(), 2);
            for (int y = 1; y <= 3; y++) wall(level, o.offset(0, y, -6), Blocks.CRYING_OBSIDIAN);
            level.setBlock(o.offset(-1, 1, -6), Blocks.SOUL_LANTERN.defaultBlockState(), 2);
            level.setBlock(o.offset(1, 1, -6), Blocks.SOUL_LANTERN.defaultBlockState(), 2);
        }
    }

    private static int hordeClock = 60;

    /** Rift mode with a base: a horde of armored mutants marches on the base every 5 minutes. */
    private static void baseHordes(MinecraftServer server, ServerLevel level, HordeState s, BlockPos origin) {
        if (!s.infection || s.trial != 0 || s.spreadMode != 2 || !s.baseMode || s.baseLevel == 0
                || s.infectionWon || !level.hasChunkAt(origin)) {
            hordeClock = 60;
            return;
        }
        // Mobs that have no target walk toward the base.
        if (seconds % 5 == 0) {
            net.minecraft.world.phys.AABB area = new net.minecraft.world.phys.AABB(origin.getX() - 90,
                    origin.getY() - 40, origin.getZ() - 90, origin.getX() + 90, origin.getY() + 40, origin.getZ() + 90);
            for (net.minecraft.world.entity.Mob m : level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                    area, e -> e.isAlive() && e.getTags().contains(Infection.SPAWNED) && e.getTarget() == null)) {
                m.getNavigation().moveTo(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5, 1.1);
            }
        }
        hordeClock--;
        if (hordeClock == 30) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                p.sendSystemMessage(Component.literal("[Night Siege] A horde is marching on your base. 30 seconds!"));
            }
        }
        if (hordeClock > 0) return;
        hordeClock = 300;
        int percent = Infection.percent(s);
        int stage = Math.max(1, s.baseLevel / 2 + percent / 25);
        int size = (int) Math.min(90, (8 + 3 * s.baseLevel + percent / 8) * castleMult(s));
        net.minecraft.world.entity.EntityType<?>[] kinds = {net.minecraft.world.entity.EntityType.ZOMBIE,
                net.minecraft.world.entity.EntityType.ZOMBIE, net.minecraft.world.entity.EntityType.HUSK,
                net.minecraft.world.entity.EntityType.SKELETON, net.minecraft.world.entity.EntityType.SPIDER,
                net.minecraft.world.entity.EntityType.VINDICATOR, net.minecraft.world.entity.EntityType.CREEPER};
        for (int i = 0; i < size; i++) {
            net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.Mob> type =
                    (net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.Mob>)
                            kinds[level.getRandom().nextInt(Math.min(kinds.length, 4 + stage))];
            Infection.spawnAt(level, s, origin.getX(), origin.getZ(), origin.getY(), type, stage, null);
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            p.sendSystemMessage(Component.literal("[Night Siege] The horde has arrived! Defend your base."));
            p.playNotifySound(net.minecraft.sounds.SoundEvents.RAID_HORN.value(),
                    net.minecraft.sounds.SoundSource.HOSTILE, 64f, 1f);
        }
    }

    /** Set while the pit itself is doing an upgrade. */
    static boolean viaPit;

    static final String[] OFFER_NAMES = {"spread", "fortitude", "brood", "corruption", "thorns"};

    private static net.minecraft.world.item.Item[] offerItems() {
        return new net.minecraft.world.item.Item[]{net.minecraft.world.item.Items.ENDER_PEARL,
                net.minecraft.world.item.Items.OBSIDIAN, net.minecraft.world.item.Items.BONE,
                net.minecraft.world.item.Items.MAGMA_BLOCK, net.minecraft.world.item.Items.BLAZE_ROD};
    }

    /** With Overlord + Rift, upgrades only happen by throwing items into the pit. */
    private static void offerings(MinecraftServer server, ServerLevel level, HordeState s, BlockPos origin) {
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(origin.getX() - 2, origin.getY() - 4,
                origin.getZ() - 2, origin.getX() + 3, origin.getY() + 1, origin.getZ() + 3);
        for (net.minecraft.world.entity.item.ItemEntity entity
                : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box)) {
            net.minecraft.world.item.ItemStack stack = entity.getItem();
            ServerPlayer near = null;
            double best = 1e9;
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                double d = p.distanceToSqr(entity);
                if (d < best) { best = d; near = p; }
            }
            if (near == null) continue;
            String result = null;
            viaPit = true;
            try {
                if (stack.is(net.minecraft.world.item.Items.DIAMOND)) {
                    result = HordeManager.Base.upgrade(near);
                } else {
                    net.minecraft.world.item.Item[] items = offerItems();
                    for (int i = 0; i < items.length; i++) {
                        if (stack.is(items[i])) result = Infection.upgrade(server, OFFER_NAMES[i]);
                    }
                }
            } finally {
                viaPit = false;
            }
            if (result == null) continue; // other items just fall in the pit
            boolean done = result.contains("is now level") || result.contains("evolved");
            if (done) {
                stack.shrink(1);
                if (stack.isEmpty()) entity.discard();
                level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, entity.getX(), entity.getY() + 0.5, entity.getZ(),
                        30, 0.4, 0.4, 0.4, 0.05);
            }
            near.sendSystemMessage(Component.literal("[Night Siege] " + result));
        }
    }

    /** True when Overlord and Rift mode are both on and a base exists. */
    static boolean pit(HordeState s) {
        return s.infection && s.overlordMode && s.trial == 0 && s.spreadMode == 2 && s.baseMode
                && s.baseLevel > 0;
    }

    /** Rifts open inside the base pit, three side by side. */
    static BlockPos riftSpot(HordeState s, BlockPos fallback) {
        if (!pit(s)) return fallback;
        BlockPos origin = BlockPos.of(s.basePos);
        for (int dx : new int[]{0, -1, 1}) {
            BlockPos spot = origin.offset(dx, -3, 0);
            boolean taken = false;
            for (long heart : s.hearts) if (heart == spot.asLong()) taken = true;
            if (!taken) return spot;
        }
        return fallback;
    }

    /** Carves the rift pit and gives the base a Nether look that grows with each upgrade. */
    public static void finish(ServerLevel level, BlockPos origin, int tier) {
        HordeState s = HordeState.get(level.getServer());
        if (!pit(s)) return;
        for (int x = -12; x <= 12; x++) {
            for (int z = -12; z <= 12; z++) {
                for (int y = -1; y <= 8; y++) {
                    BlockPos p = origin.offset(x, y, z);
                    net.minecraft.world.level.block.state.BlockState state = level.getBlockState(p);
                    net.minecraft.world.level.block.Block to = null;
                    if (tier >= 2 && y == -1 && Math.abs(x) <= 7 && Math.abs(z) <= 7 && state.is(Blocks.DIRT)) {
                        to = Blocks.NETHERRACK;
                    } else if (tier >= 3 && state.is(Blocks.COBBLESTONE)) {
                        to = Blocks.BLACKSTONE;
                    } else if (tier >= 4 && state.is(Blocks.STONE_BRICKS)) {
                        to = Blocks.NETHER_BRICKS;
                    } else if (tier >= 4 && state.is(Blocks.TORCH)) {
                        to = Blocks.SOUL_TORCH;
                    } else if (tier >= 5 && state.is(Blocks.DEEPSLATE_BRICKS)) {
                        to = Blocks.POLISHED_BLACKSTONE_BRICKS;
                    }
                    if (to != null) level.setBlock(p, to.defaultBlockState(), 2);
                }
            }
        }
        // The pit: three wide, three deep, with a dark rim.
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) == 2) {
                    level.setBlock(origin.offset(dx, -1, dz), Blocks.POLISHED_BLACKSTONE.defaultBlockState(), 2);
                    continue;
                }
                for (int dy = -1; dy >= -3; dy--) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    if (!Infection.isHeart(level.getBlockState(p))) level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
                }
                level.setBlock(origin.offset(dx, -4, dz), Blocks.SOUL_SAND.defaultBlockState(), 2);
            }
        }
    }

    /** Rifts last longer the more your base has evolved. */
    private static int riftSeconds(HordeState s) {
        return (hard(s) ? 60 : 75) + 8 * s.baseLevel;
    }

    /** Rift mode works from your base: rifts open only within 64 blocks of it. Returns a refusal or null. */
    static String check(HordeState s, BlockPos pos) {
        if (mode(s) != 2) return null;
        if (!s.baseMode || s.baseLevel == 0) {
            return "Rift mode needs your base. Turn on base mode and place a base first.";
        }
        if (!pos.closerThan(BlockPos.of(s.basePos), 64)) return "Rifts can only open within 64 blocks of your base.";
        return null;
    }

    static String planted(HordeState s) {
        return switch (mode(s)) {
            case 1 -> "Portal built. Defend it!";
            case 2 -> "A rift tears open. It will collapse in " + riftSeconds(s) + " seconds.";
            default -> "Heart planted. Defend it!";
        };
    }

    /** Builds the heart, portal or rift at pos for the given slot. */
    static void place(ServerLevel level, BlockPos pos, HordeState s, Direction facing, int slot) {
        s.heartTimer[slot] = 0;
        switch (mode(s)) {
            case 1 -> {
                Direction along = facing.getClockWise();
                for (int a = -1; a <= 2; a++) {
                    for (int y = 0; y <= 4; y++) {
                        boolean frame = a == -1 || a == 2 || y == 0 || y == 4;
                        level.setBlock(pos.relative(along, a).above(y), frame
                                ? Blocks.OBSIDIAN.defaultBlockState()
                                : Blocks.NETHER_PORTAL.defaultBlockState()
                                .setValue(NetherPortalBlock.AXIS, along.getAxis()), 2);
                    }
                }
            }
            case 2 -> {
                level.setBlock(pos, Blocks.GILDED_BLACKSTONE.defaultBlockState(), 3);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        BlockPos ground = pos.offset(dx, -1, dz);
                        if ((dx != 0 || dz != 0) && level.getBlockState(ground).blocksMotion()) {
                            level.setBlock(ground, Blocks.SOUL_SAND.defaultBlockState(), 3);
                        }
                    }
                }
                s.heartTimer[slot] = riftSeconds(s);
            }
            default -> level.setBlock(pos, (s.trueOverlord ? Blocks.CRYING_OBSIDIAN : Blocks.RESPAWN_ANCHOR)
                    .defaultBlockState(), 3);
        }
    }

    /** Removes what a destroyed heart, portal or rift leaves behind. */
    static void clear(ServerLevel level, BlockPos pos) {
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = 0; dy <= 4; dy++) {
                    BlockPos p = pos.offset(dx, dy, dz);
                    if (level.getBlockState(p).is(Blocks.NETHER_PORTAL)) level.removeBlock(p, false);
                }
            }
        }
        level.removeBlock(pos, false);
    }

    /** Once a second while the infection runs. */
    static void tick(MinecraftServer server, ServerLevel level, HordeState s) {
        if (s.trial != 0 || s.spreadMode == 0) return;
        seconds++;
        // Without hearts to farm from, a slow trickle keeps you going.
        if (seconds % 20 == 0) {
            s.essence++;
            s.setDirty();
        }
        BlockPos origin = BlockPos.of(s.basePos);
        if (pit(s) && !s.pitBuilt && level.hasChunkAt(origin)) {
            s.pitBuilt = true;
            s.setDirty();
            finish(level, origin, s.baseLevel);
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                p.sendSystemMessage(Component.literal("[Night Siege] Your base cracks open. "
                        + "A pit in the middle is where your rifts will open, and the walls turn to Nether stone."));
            }
        }
        if (pit(s) && s.pitBuilt) offerings(server, level, s, origin);
        baseHordes(server, level, s, origin);
        if (s.spreadMode != 2) return;
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] == 0 || s.heartTimer[i] <= 0) continue;
            BlockPos pos = BlockPos.of(s.hearts[i]);
            if (--s.heartTimer[i] > 0) {
                level.sendParticles(ParticleTypes.REVERSE_PORTAL, pos.getX() + 0.5, pos.getY() + 1.0,
                        pos.getZ() + 0.5, 20, 0.6, 1.0, 0.6, 0.05);
                continue;
            }
            if (level.hasChunkAt(pos) && Infection.isHeart(level.getBlockState(pos))) clear(level, pos);
            s.hearts[i] = 0;
            s.heartHealth[i] = 0;
            s.setDirty();
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                p.sendSystemMessage(Component.literal("A rift collapsed. The land it infected stays infected."));
            }
        }
    }

    /** The first win in any mode reveals the harder versions. */
    static void won(MinecraftServer server, HordeState s) {
        if (s.spreadRevealed) return;
        s.spreadRevealed = true;
        s.setDirty();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            p.sendSystemMessage(Component.literal("[Night Siege] The Nether shows you more. "
                    + "Harder versions of Heart, Portal and Rift are now in the Infect tab."));
        }
    }
}
