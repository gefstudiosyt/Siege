package dev.nightsiege;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class NightSiege implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("nightsiege");

    @Override
    public void onInitialize() {
        Config.load();
        ServerTickEvents.END_SERVER_TICK.register(HordeManager::tick);
        ServerEntityEvents.ENTITY_LOAD.register(HordeManager::onLoad);
        ServerEntityEvents.ENTITY_UNLOAD.register(HordeManager::onUnload);

        EntitySleepEvents.ALLOW_SLEEPING.register((player, pos) -> {
            MinecraftServer server = player.level().getServer();
            if (server == null || !Config.get().blockSleeping || !HordeManager.busy(server)) return null;
            player.displayClientMessage(Component.literal("You cannot sleep while a horde threatens"), true);
            return Player.BedSleepingProblem.OTHER_PROBLEM;
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> dispatcher.register(
                Commands.literal("horde")
                        .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
                        .then(Commands.literal("start").requires(src -> src.hasPermission(2))
                                .then(Commands.argument("day", IntegerArgumentType.integer(1))
                                        .executes(ctx -> {
                                            MinecraftServer server = ctx.getSource().getServer();
                                            HordeManager.stop(server);
                                            HordeManager.start(server, IntegerArgumentType.getInteger(ctx, "day"));
                                            return 1;
                                        })))
                        .then(Commands.literal("stop").requires(src -> src.hasPermission(2))
                                .executes(ctx -> {
                                    HordeManager.stop(ctx.getSource().getServer());
                                    ctx.getSource().sendSuccess(() -> Component.literal("Horde cancelled"), true);
                                    return 1;
                                }))
                        .then(Commands.literal("setday").requires(src -> src.hasPermission(2))
                                .then(Commands.argument("day", IntegerArgumentType.integer(1))
                                        .executes(ctx -> {
                                            MinecraftServer server = ctx.getSource().getServer();
                                            int day = IntegerArgumentType.getInteger(ctx, "day");
                                            HordeState s = HordeState.get(server);
                                            HordeManager.stop(server);
                                            s.startDay = server.overworld().getDayTime() / 24000L - day + 1;
                                            // A negative start day is valid here; keep currentDay from resetting it.
                                            if (s.startDay < 0) {
                                                server.overworld().setDayTime(server.overworld().getDayTime() - s.startDay * 24000L);
                                                s.startDay = 0;
                                            }
                                            s.lastWaveDay = day - 1;
                                            s.completed = false;
                                            s.setDirty();
                                            return status(ctx.getSource());
                                        })))));
    }

    private static int status(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        int day = HordeManager.currentDay(server);
        HordeState s = HordeState.get(server);
        int left = s.hordes.stream().mapToInt(Horde::remaining).sum();
        source.sendSuccess(() -> Component.literal("Day " + day + ", active hordes: " + s.hordes.size()
                + ", enemies left: " + left + (s.completed ? " (challenge complete)" : "")), false);
        return 1;
    }
}
