package dev.nightsiege;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;

/** Apocalypse mode: flaws in the design of the base that hordes exploit. */
public final class WeakPoints {
    private static final int WINDOWS = 8, ROOF = 6;
    private static int seconds;

    private static final class Scan {
        final List<BlockPos> glass = new ArrayList<>();
        final List<BlockPos> roof = new ArrayList<>();
        final List<BlockPos> exposed = new ArrayList<>();
        int generators;
    }

    private static boolean active(HordeState s) {
        return Config.get().weakPoints && s.apocalypse && s.baseMode && s.baseLevel > 0;
    }

    private static Scan scan(ServerLevel level, HordeState s) {
        Scan result = new Scan();
        BlockPos base = BlockPos.of(s.basePos);
        if (!level.hasChunkAt(base)) return result;
        // Columns at least three blocks tall can hold up a roof.
        boolean[][] support = new boolean[25][25];
        for (int x = -12; x <= 12; x++) {
            for (int z = -12; z <= 12; z++) {
                support[x + 12][z + 12] = level.getBlockState(base.offset(x, 0, z)).blocksMotion()
                        && level.getBlockState(base.offset(x, 1, z)).blocksMotion()
                        && level.getBlockState(base.offset(x, 2, z)).blocksMotion();
                for (int y = 0; y <= 8; y++) {
                    BlockPos pos = base.offset(x, y, z);
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) continue;
                    String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
                    if (name.contains("glass")) result.glass.add(pos);
                    boolean generator = name.contains("generator") || state.is(Blocks.BLAST_FURNACE);
                    if (generator) result.generators++;
                    boolean power = generator || name.contains("battery") || name.contains("energy")
                            || state.is(Blocks.REDSTONE_BLOCK);
                    if (power && level.canSeeSky(pos.above())) result.exposed.add(pos);
                }
            }
        }
        for (int x = -7; x <= 7; x++) {
            for (int z = -7; z <= 7; z++) {
                for (int y = 3; y <= 6; y++) {
                    BlockPos pos = base.offset(x, y, z);
                    if (!level.getBlockState(pos).blocksMotion()
                            || !level.getBlockState(pos.below()).isAir()) continue;
                    boolean held = false;
                    for (int dx = -4; dx <= 4 && !held; dx++) {
                        for (int dz = -4; dz <= 4 && !held; dz++) {
                            held = support[x + dx + 12][z + dz + 12];
                        }
                    }
                    if (!held) result.roof.add(pos);
                    break;
                }
            }
        }
        return result;
    }

    public static String report(MinecraftServer server) {
        HordeState s = HordeState.get(server);
        if (!active(s)) return "Weak points need Apocalypse mode and a base.";
        ServerLevel level = server.overworld();
        if (!level.hasChunkAt(BlockPos.of(s.basePos))) return "Go closer to your base first.";
        Scan scan = scan(level, s);
        List<String> found = new ArrayList<>();
        if (scan.glass.size() >= WINDOWS) {
            found.add("Large windows (" + scan.glass.size() + " glass): zombies smash them. Use less glass.");
        }
        if (scan.roof.size() >= ROOF) {
            found.add("Unsupported roof: it can collapse. Add pillars within 4 blocks.");
        }
        if (scan.generators > 0) {
            found.add("Noisy generators (" + scan.generators + "): they attract extra zombies.");
        }
        if (!scan.exposed.isEmpty()) {
            found.add("Exposed power (" + scan.exposed.size() + "): enemies can wreck it. Put a roof over it.");
        }
        return found.isEmpty() ? "No weak points found." : String.join(" | ", found);
    }

    /** Extra zombies drawn by the noise of generators. */
    static int noise(MinecraftServer server, HordeState s) {
        if (!active(s)) return 0;
        return 3 * Math.min(4, scan(server.overworld(), s).generators);
    }

    /** Once a second during a horde. */
    static void tick(MinecraftServer server, HordeState s, List<ServerPlayer> players) {
        seconds++;
        if (!active(s) || s.hordes.isEmpty() || seconds % 3 != 0) return;
        ServerLevel level = server.overworld();
        if (!level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) return;
        Scan scan = scan(level, s);

        // Glass and exposed power break when a horde mob reaches them.
        List<BlockPos> fragile = new ArrayList<>(scan.exposed);
        if (scan.glass.size() >= WINDOWS) fragile.addAll(scan.glass);
        int broken = 0;
        for (BlockPos pos : fragile) {
            if (broken >= 2) break;
            if (protectedBlock(level.getBlockState(pos))) continue;
            if (level.getEntitiesOfClass(Mob.class, new AABB(pos).inflate(1.5),
                    m -> m.isAlive() && m.getTags().contains(HordeManager.TAG)).isEmpty()) continue;
            level.destroyBlock(pos, true);
            Siege.breached(level, pos);
            broken++;
        }

        // Now and then a piece of a weak roof gives way.
        if (scan.roof.size() >= ROOF && seconds % 15 == 0) {
            BlockPos pos = scan.roof.get(level.getRandom().nextInt(scan.roof.size()));
            BlockState state = level.getBlockState(pos);
            if (!protectedBlock(state) && !state.hasBlockEntity() && state.getDestroySpeed(level, pos) >= 0) {
                level.sendParticles(ParticleTypes.EXPLOSION, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5,
                        1, 0, 0, 0, 0);
                level.destroyBlock(pos, true);
                for (ServerPlayer p : players) {
                    p.displayClientMessage(Component.literal("Part of your unsupported roof collapsed!"), true);
                }
            }
        }
    }

    private static boolean protectedBlock(BlockState state) {
        return Config.get().protectedMods.contains(
                BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace());
    }
}
