package dev.nightsiege;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.List;

/**
 * Realism mode, part three: the Underground Hive. Tunnels join your hearts. They are dug a little at a time,
 * minions use them to reach a heart that is under attack, and enemies that walk over them can find them and
 * make them collapse.
 */
public final class Hive {
    private static final int STEPS_PER_SECOND = 10;
    private static final int MAX_TUNNELS = 6;

    /** Two hearts are joined when a finished tunnel runs between them. */
    static boolean connected(HordeState s, long a, long b) {
        ListTag tunnels = s.realism.getList("tuns", 10);
        for (int i = 0; i < tunnels.size(); i++) {
            CompoundTag t = tunnels.getCompound(i);
            if (t.getInt("dug") <= t.getInt("len")) continue;
            long x = t.getLong("a"), y = t.getLong("b");
            if (x == a && y == b || x == b && y == a) return true;
        }
        return false;
    }

    private static boolean linked(HordeState s, long a, long b) {
        ListTag tunnels = s.realism.getList("tuns", 10);
        for (int i = 0; i < tunnels.size(); i++) {
            CompoundTag t = tunnels.getCompound(i);
            long x = t.getLong("a"), y = t.getLong("b");
            if (x == a && y == b || x == b && y == a) return true;
        }
        return false;
    }

    /** A lost heart takes its tunnels with it. */
    static void heartLost(HordeState s, long heart) {
        ListTag tunnels = s.realism.getList("tuns", 10);
        for (int i = tunnels.size() - 1; i >= 0; i--) {
            CompoundTag t = tunnels.getCompound(i);
            if (t.getLong("a") == heart || t.getLong("b") == heart) tunnels.remove(i);
        }
    }

    /** /horde realism tunnel: start digging between the two closest hearts that are not joined yet. */
    static String dig(ServerPlayer player) {
        HordeState s = HordeState.get(player.server);
        ServerLevel level = player.serverLevel();
        ListTag tunnels = Realism.list(s.realism, "tuns");
        if (tunnels.size() >= MAX_TUNNELS) return "You already have " + MAX_TUNNELS + " tunnels.";
        if (s.essence < 40) return "A tunnel costs 40 essence. You have " + s.essence + ".";
        int bestI = -1, bestJ = -1;
        double best = Double.MAX_VALUE;
        for (int i = 0; i < s.hearts.length; i++) {
            if (s.hearts[i] == 0) continue;
            for (int j = i + 1; j < s.hearts.length; j++) {
                if (s.hearts[j] == 0 || linked(s, s.hearts[i], s.hearts[j])) continue;
                double distance = Realism.flat(BlockPos.of(s.hearts[i]), BlockPos.of(s.hearts[j]));
                if (distance < 12 || distance > 128 || distance >= best) continue;
                best = distance;
                bestI = i;
                bestJ = j;
            }
        }
        if (bestI < 0) return "You need two hearts 12 to 128 blocks apart that are not joined by a tunnel yet.";
        BlockPos a = BlockPos.of(s.hearts[bestI]), b = BlockPos.of(s.hearts[bestJ]);
        CompoundTag t = new CompoundTag();
        t.putLong("a", a.asLong());
        t.putLong("b", b.asLong());
        t.putInt("len", Math.max(Math.abs(b.getX() - a.getX()), Math.abs(b.getZ() - a.getZ())));
        t.putInt("dug", 0);
        t.putInt("ty", Math.max(level.getMinBuildHeight() + 8, Math.min(a.getY(), b.getY()) - 10));
        t.putInt("found", 0);
        tunnels.add(t);
        s.essence -= 40;
        s.setDirty();
        return "Your minions start digging a tunnel (" + (int) best + " blocks). Keep both hearts' land loaded. "
                + "Enemies walking above it may find it.";
    }

    private static void set(ServerLevel level, BlockPos pos, Block block) {
        level.setBlock(pos, block.defaultBlockState(), 2);
    }

    /** Digs one step: a 3 by 3 tunnel, a sealed shell around it, a floor, and a light now and then. */
    private static void carve(ServerLevel level, int x, int ty, int z, int step) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -1; dy <= 3; dy++) {
                    BlockPos p = new BlockPos(x + dx, ty + dy, z + dz);
                    BlockState state = level.getBlockState(p);
                    boolean inside = Math.abs(dx) <= 1 && Math.abs(dz) <= 1 && dy >= 0 && dy <= 2;
                    if (inside) {
                        if (state.is(Blocks.BEDROCK) || Infection.isHeart(state)) continue;
                        if (!state.isAir()) set(level, p, Blocks.AIR);
                    } else if (!state.getFluidState().isEmpty() || dy == -1 && state.isAir()) {
                        set(level, p, Blocks.BLACKSTONE);
                    }
                }
            }
        }
        set(level, new BlockPos(x, ty - 1, z), Blocks.SOUL_SOIL);
        if (step % 6 == 0) set(level, new BlockPos(x, ty + 3, z), Blocks.SHROOMLIGHT);
    }

    /** A ladder shaft up to the heart, two blocks beside it. */
    private static void shaft(ServerLevel level, BlockPos heart, int ty) {
        int x = heart.getX() + 2, z = heart.getZ();
        if (!level.hasChunkAt(new BlockPos(x, 0, z))) return;
        for (int y = ty; y <= heart.getY(); y++) {
            set(level, new BlockPos(x, y, z), Blocks.AIR);
            set(level, new BlockPos(x, y, z + 1), Blocks.BLACKSTONE);
            level.setBlock(new BlockPos(x, y, z),
                    Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.NORTH), 2);
        }
    }

    private static int stepX(BlockPos a, BlockPos b, int len, int step) {
        return a.getX() + (int) Math.round((b.getX() - a.getX()) * (double) step / Math.max(1, len));
    }

    private static int stepZ(BlockPos a, BlockPos b, int len, int step) {
        return a.getZ() + (int) Math.round((b.getZ() - a.getZ()) * (double) step / Math.max(1, len));
    }

    private static boolean heartAlive(HordeState s, long packed) {
        for (long heart : s.hearts) if (heart == packed) return true;
        return false;
    }

    static void tick(MinecraftServer server, ServerLevel level, HordeState s) {
        ListTag tunnels = Realism.list(s.realism, "tuns");
        for (int i = tunnels.size() - 1; i >= 0; i--) {
            CompoundTag t = tunnels.getCompound(i);
            if (!heartAlive(s, t.getLong("a")) || !heartAlive(s, t.getLong("b"))) {
                tunnels.remove(i);
                continue;
            }
            BlockPos a = BlockPos.of(t.getLong("a")), b = BlockPos.of(t.getLong("b"));
            int len = t.getInt("len"), ty = t.getInt("ty"), dug = t.getInt("dug");
            if (dug <= len) {
                for (int k = 0; k < STEPS_PER_SECOND && dug <= len; k++) {
                    int x = stepX(a, b, len, dug), z = stepZ(a, b, len, dug);
                    if (!level.hasChunkAt(new BlockPos(x, 0, z))) break;
                    carve(level, x, ty, z, dug);
                    if (dug == 0) shaft(level, a, ty);
                    if (dug == len) shaft(level, b, ty);
                    dug++;
                }
                t.putInt("dug", dug);
                if (dug > len) {
                    Realism.broadcast(server, "Your tunnel is finished. Minions can now travel between those hearts.");
                }
                continue;
            }
            // Finished: enemies above it may discover it.
            int seen = 0, where = -1;
            for (int step = 0; step <= len; step += 16) {
                int x = stepX(a, b, len, step), z = stepZ(a, b, len, step);
                if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
                int n = Realism.enemiesNear(level, x + 0.5, ty + 8, z + 0.5, 8).size();
                if (n > 0) {
                    seen += n;
                    where = step;
                }
            }
            int found = t.getInt("found");
            found = seen > 0 ? found + seen : Math.max(0, found - 1);
            t.putInt("found", found);
            if (found >= 60 && where >= 0) {
                collapse(level, a, b, len, ty, where);
                tunnels.remove(i);
                Realism.broadcast(server, "The humans found your tunnel and brought it down!");
            }
        }
        if (Realism.seconds % 5 == 0) reinforce(level, s, tunnels);
    }

    private static void collapse(ServerLevel level, BlockPos a, BlockPos b, int len, int ty, int center) {
        for (int step = Math.max(0, center - 8); step <= Math.min(len, center + 8); step++) {
            int x = stepX(a, b, len, step), z = stepZ(a, b, len, step);
            if (!level.hasChunkAt(new BlockPos(x, 0, z))) continue;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dy = 0; dy <= 2; dy++) {
                        BlockPos p = new BlockPos(x + dx, ty + dy, z + dz);
                        if (level.getBlockState(p).isAir()) set(level, p, Blocks.GRAVEL);
                    }
                }
            }
        }
    }

    /** Idle minions near one end of a finished tunnel rush to the other end if that heart is under attack. */
    private static void reinforce(ServerLevel level, HordeState s, ListTag tunnels) {
        var random = level.getRandom();
        for (int i = 0; i < tunnels.size(); i++) {
            CompoundTag t = tunnels.getCompound(i);
            if (t.getInt("dug") <= t.getInt("len")) continue;
            long[] ends = {t.getLong("a"), t.getLong("b")};
            for (int e = 0; e < 2; e++) {
                BlockPos attacked = BlockPos.of(ends[e]);
                BlockPos safe = BlockPos.of(ends[1 - e]);
                if (!level.hasChunkAt(attacked) || !level.hasChunkAt(safe)) continue;
                if (Realism.enemiesNear(level, attacked.getX() + 0.5, attacked.getY(), attacked.getZ() + 0.5, 14).isEmpty()) {
                    continue;
                }
                List<Mob> idle = level.getEntitiesOfClass(Mob.class, new AABB(safe).inflate(16),
                        m -> m.isAlive() && m.getTags().contains(Realism.CLASSED)
                                && !m.getTags().contains(Realism.BOSS) && m.getTarget() == null
                                && !m.getTags().contains(Possess.TAG));
                int sent = 0;
                for (Mob m : idle) {
                    if (sent >= 4) break;
                    level.sendParticles(ParticleTypes.REVERSE_PORTAL, m.getX(), m.getY() + 1, m.getZ(), 20, 0.3, 0.6, 0.3, 0.05);
                    m.teleportTo(attacked.getX() + 0.5 + random.nextInt(7) - 3, attacked.getY() + 1,
                            attacked.getZ() + 0.5 + random.nextInt(7) - 3);
                    sent++;
                }
                if (sent > 0) {
                    for (ServerPlayer p : level.getServer().getPlayerList().getPlayers()) {
                        p.displayClientMessage(Component.literal("Minions rush through the hive to the heart at "
                                + attacked.getX() + ", " + attacked.getZ()), true);
                    }
                }
            }
        }
    }
}
