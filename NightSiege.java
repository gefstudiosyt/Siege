package dev.nightsiege;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.SharedSuggestionProvider;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public final class NightSiege implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("nightsiege");

    /** Server to client: show the skill tree. */
    public record OpenTree(int defense, int combat, int industry, int survival, int points, int baseLevel)
            implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<OpenTree> TYPE =
                new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("nightsiege", "open_tree"));
        public static final StreamCodec<RegistryFriendlyByteBuf, OpenTree> CODEC = StreamCodec.of(
                (buf, v) -> {
                    buf.writeVarInt(v.defense);
                    buf.writeVarInt(v.combat);
                    buf.writeVarInt(v.industry);
                    buf.writeVarInt(v.survival);
                    buf.writeVarInt(v.points);
                    buf.writeVarInt(v.baseLevel);
                },
                buf -> new OpenTree(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                        buf.readVarInt(), buf.readVarInt()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client to server: a skill was clicked. */
    public record BuySkill(int branch, int tier) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<BuySkill> TYPE =
                new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("nightsiege", "buy_skill"));
        public static final StreamCodec<RegistryFriendlyByteBuf, BuySkill> CODEC = StreamCodec.of(
                (buf, v) -> {
                    buf.writeVarInt(v.branch);
                    buf.writeVarInt(v.tier);
                },
                buf -> new BuySkill(buf.readVarInt(), buf.readVarInt()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server to client: show the main menu. info is text lines, flags are the switches. */
    public record OpenMenu(String info, int flags, int day, int spread) implements CustomPacketPayload {
        public static final int APOCALYPSE = 1, BASE_ON = 2, CORE = 4, SUPPLY = 8, ORITECH = 16;
        public static final int INFECTION = 1 << 20, OVERLORD = 1 << 21, PAUSED = 1 << 22, TRIALS = 1 << 23, TRUE_OVERLORD = 1 << 24, EVIL = 1 << 29;
        /** Realism mode: bit 15 = unlocked, bit 16 = switched on. */
        public static final int REALISM_UNLOCKED = 1 << 15, REALISM_ON = 1 << 16;
        public static final CustomPacketPayload.Type<OpenMenu> TYPE =
                new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("nightsiege", "open_menu"));
        public static final StreamCodec<RegistryFriendlyByteBuf, OpenMenu> CODEC = StreamCodec.of(
                (buf, v) -> {
                    buf.writeUtf(v.info);
                    buf.writeVarInt(v.flags);
                    buf.writeVarInt(v.day);
                    buf.writeVarInt(v.spread);
                },
                buf -> new OpenMenu(buf.readUtf(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    @Override
    public void onInitialize() {
        Config.load();
        PayloadTypeRegistry.playS2C().register(OpenTree.TYPE, OpenTree.CODEC);
        PayloadTypeRegistry.playS2C().register(OpenMenu.TYPE, OpenMenu.CODEC);
        Infected.register();
        Rooms.register();
        Extras.register();
        Perks.register();
        Trials.register();
        Wasteland.register();
        Infection.register();
        Realism.register();
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (source.getEntity() instanceof ServerPlayer killer) Rooms.onDeath(entity, killer);
        });
        ServerLivingEntityEvents.AFTER_DEATH.register(Infected::onDeath);
        PayloadTypeRegistry.playC2S().register(BuySkill.TYPE, BuySkill.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(BuySkill.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            if (payload.branch() < 0 || payload.branch() > 3 || payload.tier() < 0 || payload.tier() > 3) return;
            if (!canChange(player)) return;
            player.sendSystemMessage(Component.literal("[Night Siege] "
                    + HordeManager.Base.buySkill(player.server, payload.branch(), payload.tier())));
            openSkills(player);
        });
        ServerTickEvents.END_SERVER_TICK.register(HordeManager::tick);
        ServerEntityEvents.ENTITY_LOAD.register(HordeManager::onLoad);
        ServerEntityEvents.ENTITY_UNLOAD.register(HordeManager::onUnload);
        ServerLivingEntityEvents.AFTER_DEATH.register(HordeManager::onDeath);
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            Mutations.onDeath(entity);
            if (source.getEntity() instanceof ServerPlayer killer) Missions.onDeath(entity, killer);
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player) HordeManager.Stand.onPlayerDeath(player);
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            if (alive) return;
            // Supply kit first: it is only given to an empty inventory.
            HordeManager.Supply.onRespawn(newPlayer);
            HordeManager.Supply.giveMenu(newPlayer);
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                HordeManager.Supply.giveMenu(handler.getPlayer()));

        // Right-click the menu compass, or the base core, to open the main menu.
        UseItemCallback.EVENT.register((player, world, hand) -> {
            ItemStack held = player.getItemInHand(hand);
            if (player instanceof ServerPlayer serverPlayer && HordeManager.Supply.isMenu(held)) {
                openHub(serverPlayer);
                return InteractionResultHolder.success(held);
            }
            return InteractionResultHolder.pass(held);
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!(player instanceof ServerPlayer serverPlayer) || hand != InteractionHand.MAIN_HAND
                    || player.isShiftKeyDown() || world != serverPlayer.server.overworld()) {
                return InteractionResult.PASS;
            }
            HordeState s = HordeState.get(serverPlayer.server);
            if (s.baseLevel == 0 || !hit.getBlockPos().equals(HordeManager.Core.pos(s))) return InteractionResult.PASS;
            openHub(serverPlayer);
            return InteractionResult.SUCCESS;
        });

        EntitySleepEvents.ALLOW_SLEEPING.register((player, pos) -> {
            MinecraftServer server = player.level().getServer();
            if (server == null || !Config.get().blockSleeping
                    || !(HordeManager.busy(server) || HordeState.get(server).infection)) return null;
            player.displayClientMessage(Component.literal("You cannot sleep while a horde threatens"), true);
            return Player.BedSleepingProblem.OTHER_PROBLEM;
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> handler.getPlayer().sendSystemMessage(
                Component.literal("[Night Siege] Difficulty: " + (HordeState.get(server).baseMode
                        ? HordeState.get(server).baseDifficulty : HordeState.get(server).difficulty).label
                        + ". Right-click your menu compass to play.")));

        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> dispatcher.register(
                Commands.literal("horde")
                        .executes(ctx -> help(ctx.getSource()))
                        .then(Commands.literal("help").executes(ctx -> help(ctx.getSource())))
                        .then(Commands.literal("base")
                                .executes(ctx -> reply(ctx.getSource(), HordeManager.Base.info(ctx.getSource().getServer())))
                                .then(Commands.literal("menu").executes(ctx ->
                                        openMenu(ctx.getSource().getPlayerOrException(), true)))
                                .then(Commands.literal("on").requires(NightSiege::mayControl).executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    reply(ctx.getSource(), HordeManager.Base.enable(player));
                                    // No base yet: offer the difficulty choice before placing one.
                                    if (HordeState.get(player.server).baseLevel == 0) openMenu(player, true);
                                    return 1;
                                }))
                                .then(Commands.literal("place").requires(NightSiege::mayControl).executes(ctx ->
                                        reply(ctx.getSource(), HordeManager.Base.place(ctx.getSource().getPlayerOrException()))))
                                .then(Commands.literal("spec").executes(ctx ->
                                        openSpecs(ctx.getSource().getPlayerOrException())))
                                .then(Commands.literal("skills").executes(ctx ->
                                        openSkills(ctx.getSource().getPlayerOrException())))
                                .then(Commands.literal("off").requires(NightSiege::mayControl).executes(ctx ->
                                        reply(ctx.getSource(), HordeManager.Base.disable(ctx.getSource().getServer()))))
                                .then(Commands.literal("upgrade").requires(NightSiege::mayControl).executes(ctx ->
                                        reply(ctx.getSource(), HordeManager.Base.upgrade(ctx.getSource().getPlayerOrException()))))
                                .then(Commands.literal("repair").requires(NightSiege::mayControl).executes(ctx ->
                                        reply(ctx.getSource(), HordeManager.Base.repair(ctx.getSource().getPlayerOrException()))))
                                .then(Commands.literal("barricade").requires(NightSiege::mayControl).executes(ctx ->
                                        reply(ctx.getSource(), Siege.barricade(ctx.getSource().getPlayerOrException())))))
                        .then(Commands.literal("apocalypse").requires(NightSiege::mayControl).executes(ctx ->
                                reply(ctx.getSource(), HordeManager.toggleApocalypse(ctx.getSource().getServer()))))
                        .then(Commands.literal("gui").executes(ctx -> {
                            openHub(ctx.getSource().getPlayerOrException());
                            return 1;
                        }))
                        .then(Commands.literal("supply").requires(NightSiege::mayControl).executes(ctx -> {
                            toggleSupply(ctx.getSource().getPlayerOrException());
                            return 1;
                        }))
                        .then(Commands.literal("core").requires(NightSiege::mayControl).executes(ctx ->
                                reply(ctx.getSource(), HordeManager.Core.toggle(ctx.getSource().getServer()))))
                        .then(Commands.literal("basetype").requires(NightSiege::mayControl).executes(ctx ->
                                reply(ctx.getSource(), HordeManager.Base.toggleType(ctx.getSource().getServer()))))
                        .then(Commands.literal("nest").requires(NightSiege::mayControl).executes(ctx ->
                                reply(ctx.getSource(), Infected.testNest(ctx.getSource().getPlayerOrException()))))
                        .then(Commands.literal("difficulty").requires(NightSiege::mayControl)
                                .then(Commands.argument("level", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                java.util.Arrays.stream(HordeState.Level.values())
                                                        .map(l -> l.name().toLowerCase(java.util.Locale.ROOT)), builder))
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                                            String wanted = StringArgumentType.getString(ctx, "level");
                                            for (HordeState.Level l : HordeState.Level.values()) {
                                                if (l.name().equalsIgnoreCase(wanted)) {
                                                    choose(player, l);
                                                    return 1;
                                                }
                                            }
                                            return reply(ctx.getSource(), "Unknown difficulty: " + wanted);
                                        })))
                        .then(Commands.literal("infection").requires(NightSiege::mayControl)
                                .executes(ctx -> reply(ctx.getSource(), Infection.toggle(ctx.getSource().getServer(), false)))
                                .then(Commands.literal("overlord").executes(ctx ->
                                        reply(ctx.getSource(), Infection.toggle(ctx.getSource().getServer(), true))))
                                .then(Commands.literal("boost").executes(ctx ->
                                        reply(ctx.getSource(), Infection.boost(ctx.getSource().getServer())))))
                        .then(Commands.literal("evil").requires(NightSiege::mayControl)
                                .executes(ctx -> reply(ctx.getSource(), Evil.toggle(ctx.getSource().getServer()))))
                        // Realism mode stays hidden until it has been unlocked.
                        .then(Commands.literal("realism")
                                .requires(src -> mayControl(src) && Realism.unlocked(src.getServer()))
                                .executes(ctx -> reply(ctx.getSource(), Realism.toggle(ctx.getSource().getServer())))
                                .then(Commands.argument("action", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                List.of("summon", "build", "boss", "evolve", "tunnel", "possess",
                                                        "nova", "status"), builder))
                                        .executes(ctx -> reply(ctx.getSource(), Realism.run(
                                                ctx.getSource().getPlayerOrException(),
                                                StringArgumentType.getString(ctx, "action"), "")))
                                        .then(Commands.argument("what", StringArgumentType.word())
                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                        List.of("brute", "hunter", "spitter", "exploder", "guard",
                                                                "spore", "nest", "watcher", "trap",
                                                                "colossus", "brood", "king", "queen"), builder))
                                                .executes(ctx -> reply(ctx.getSource(), Realism.run(
                                                        ctx.getSource().getPlayerOrException(),
                                                        StringArgumentType.getString(ctx, "action"),
                                                        StringArgumentType.getString(ctx, "what")))))))
                        .then(Commands.literal("overlord").requires(NightSiege::mayControl)
                                .then(Commands.literal("upgrade")
                                        .then(Commands.argument("name", StringArgumentType.word())
                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                        List.of("spread", "fortitude", "brood", "corruption", "thorns"),
                                                        builder))
                                                .executes(ctx -> reply(ctx.getSource(), Infection.upgrade(
                                                        ctx.getSource().getServer(),
                                                        StringArgumentType.getString(ctx, "name"))))))
                                .then(Commands.argument("power", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                List.of("summon", "rally", "surge", "tendril"), builder))
                                        .executes(ctx -> reply(ctx.getSource(), Infection.command(
                                                ctx.getSource().getPlayerOrException(),
                                                StringArgumentType.getString(ctx, "power"))))))
                        .then(Commands.literal("heart").requires(NightSiege::mayControl).executes(ctx ->
                                reply(ctx.getSource(), Infection.plant(ctx.getSource().getPlayerOrException()))))
                        .then(Commands.literal("survivor").requires(NightSiege::mayControl).executes(ctx ->
                                reply(ctx.getSource(), Wasteland.testSurvivor(ctx.getSource().getServer()))))
                        .then(Commands.literal("weather").requires(NightSiege::mayControl).executes(ctx ->
                                reply(ctx.getSource(), Wasteland.testWeather(ctx.getSource().getServer()))))
                        .then(Commands.literal("weakpoints").executes(ctx ->
                                reply(ctx.getSource(), WeakPoints.report(ctx.getSource().getServer()))))
                        .then(Commands.literal("tracker").executes(ctx ->
                                reply(ctx.getSource(), Perks.tracker(ctx.getSource().getPlayerOrException()))))
                        .then(Commands.literal("trial").requires(NightSiege::mayControl)
                                .executes(ctx -> reply(ctx.getSource(), Trials.status(ctx.getSource().getServer())))
                                .then(Commands.argument("which", StringArgumentType.word())
                                        .executes(ctx -> reply(ctx.getSource(), Trials.start(
                                                ctx.getSource().getServer(),
                                                StringArgumentType.getString(ctx, "which"))))))
                        .then(Commands.literal("spread").requires(NightSiege::mayControl)
                                .then(Commands.argument("how", StringArgumentType.word())
                                        .executes(ctx -> reply(ctx.getSource(), Spread.choose(
                                                ctx.getSource().getServer(),
                                                StringArgumentType.getString(ctx, "how"))))))
                        .then(Commands.literal("pause").requires(NightSiege::mayControl).executes(ctx ->
                                reply(ctx.getSource(), Extras.togglePause(ctx.getSource().getServer()))))
                        .then(Commands.literal("records").executes(ctx ->
                                reply(ctx.getSource(), Extras.records(ctx.getSource().getServer()))))
                        .then(Commands.literal("guide").executes(ctx -> {
                            for (String line : Extras.guide()) {
                                ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                            }
                            return 1;
                        }))
                        .then(Commands.literal("room").requires(NightSiege::mayControl)
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                java.util.Arrays.stream(Rooms.Room.values()).map(Rooms.Room::id), builder))
                                        .executes(ctx -> reply(ctx.getSource(), Rooms.build(
                                                ctx.getSource().getPlayerOrException(),
                                                StringArgumentType.getString(ctx, "name"))))))
                        .then(Commands.literal("boss").requires(NightSiege::mayControl)
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                List.of("breacher", "mother", "nemesis"), builder))
                                        .executes(ctx -> reply(ctx.getSource(), HordeManager.testBoss(
                                                ctx.getSource().getServer(), StringArgumentType.getString(ctx, "name"))))))
                        .then(Commands.literal("laststand").requires(NightSiege::mayControl)
                                .executes(ctx -> reply(ctx.getSource(),
                                        HordeManager.Stand.prepare(ctx.getSource().getServer())))
                                .then(Commands.literal("now").executes(ctx -> reply(ctx.getSource(),
                                        HordeManager.Stand.startNow(ctx.getSource().getServer())))))
                        .then(Commands.literal("event").requires(NightSiege::mayControl)
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                HordeManager.Events.NAMES, builder))
                                        .executes(ctx -> triggerEvent(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "name")))))
                        .then(Commands.literal("menu").executes(ctx -> openMenu(ctx.getSource().getPlayerOrException(),
                                HordeState.get(ctx.getSource().getServer()).baseMode)))
                        .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
                        .then(Commands.literal("start").requires(NightSiege::mayControl)
                                .then(Commands.argument("day", IntegerArgumentType.integer(1))
                                        .executes(ctx -> {
                                            MinecraftServer server = ctx.getSource().getServer();
                                            HordeManager.stop(server);
                                            HordeManager.start(server, IntegerArgumentType.getInteger(ctx, "day"));
                                            return 1;
                                        })))
                        .then(Commands.literal("stop").requires(NightSiege::mayControl)
                                .executes(ctx -> {
                                    HordeManager.stop(ctx.getSource().getServer());
                                    ctx.getSource().sendSuccess(() -> Component.literal("Horde cancelled"), true);
                                    return 1;
                                }))
                        .then(Commands.literal("setday").requires(NightSiege::mayControl)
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

    /** Operators and the console, or the owner of a singleplayer world even without cheats. */
    private static boolean mayControl(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        return source.hasPermission(2)
                || player != null && source.getServer().isSingleplayerOwner(player.getGameProfile());
    }

    private static final Item[] ICONS = {Items.LIME_WOOL, Items.YELLOW_WOOL, Items.RED_WOOL, Items.WITHER_SKELETON_SKULL, Items.CLOCK};
    private static final int[] SLOTS = {1, 3, 5, 7};
    /** Base mode has a fifth choice; slot 4 stays free for the supply toggle. */
    private static final int[] BASE_SLOTS = {1, 2, 3, 5, 6};

    private static int[] slotsFor(HordeState.Level first) {
        return first.isBase() ? BASE_SLOTS : SLOTS;
    }
    private static final int SUPPLY_SLOT = 4;

    /** A chest-style menu, so it needs no custom screen code. */
    private static int openMenu(ServerPlayer player, boolean forBase) {
        HordeState state = HordeState.get(player.server);
        HordeState.Level current = forBase ? state.baseDifficulty : state.difficulty;
        HordeState.Level first = forBase ? HordeState.Level.BASE_EASY : HordeState.Level.EASY;
        SimpleContainer items = new SimpleContainer(9);
        HordeState.Level[] levels = HordeState.Level.values();
        int[] slots = slotsFor(first);
        for (int i = 0; i < slots.length; i++) {
            HordeState.Level l = levels[first.ordinal() + i];
            ItemStack stack = new ItemStack(ICONS[i]);
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(l.label + (l == current ? " (selected)" : "")));
            stack.set(DataComponents.LORE, new ItemLore(List.of(
                    Component.literal("Enemy count: " + percent(l.count)),
                    Component.literal("Enemy health: " + percent(l.health)),
                    Component.literal("Melee damage: " + percent(l.melee)),
                    Component.literal(forBase ? "Skill points per wave: " + l.skillPoints() : ""),
                    Component.literal(forBase ? "Upgrade costs: x" + l.costFactor() : ""))));
            items.setItem(slots[i], stack);
        }
        boolean supply = HordeState.get(player.server).supplyMode;
        ItemStack toggle = new ItemStack(Items.CHEST);
        toggle.set(DataComponents.CUSTOM_NAME, Component.literal("Supply-only mode: " + (supply ? "ON" : "OFF")));
        toggle.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Only use what the mod gives you."),
                Component.literal("Other items are set aside until"),
                Component.literal("you turn this off. Click to switch."))));
        items.setItem(SUPPLY_SLOT, toggle);
        items.setItem(8, named(Items.ARROW, "Back"));
        player.openMenu(new SimpleMenuProvider(
                (id, inventory, p) -> new DifficultyMenu(id, inventory, items, first),
                Component.literal(forBase ? "Base difficulty" : "Horde settings")));
        return 1;
    }

    private static String percent(double value) {
        return Math.round(value * 100) + "%";
    }

    private static final class DifficultyMenu extends ChestMenu {
        private final HordeState.Level first;

        DifficultyMenu(int id, Inventory inventory, SimpleContainer items, HordeState.Level first) {
            super(MenuType.GENERIC_9x1, id, inventory, items, 1);
            this.first = first;
        }

        /** Never moves items; a click on an icon picks that difficulty. */
        @Override
        public void clicked(int slot, int button, ClickType type, Player player) {
            // Undo whatever the client predicted.
            sendAllDataToRemote();
            if (!(player instanceof ServerPlayer serverPlayer)) return;
            if (slot == 8) {
                openHub(serverPlayer);
                return;
            }
            if (slot == SUPPLY_SLOT) {
                toggleSupply(serverPlayer);
                return;
            }
            int[] slots = slotsFor(first);
            for (int i = 0; i < slots.length; i++) {
                if (slots[i] == slot) {
                    choose(serverPlayer, HordeState.Level.values()[first.ordinal() + i]);
                    return;
                }
            }
        }

        @Override
        public ItemStack quickMoveStack(Player player, int slot) {
            return ItemStack.EMPTY;
        }
    }

    private static boolean canChange(ServerPlayer player) {
        // Operators, or the owner of a singleplayer world even without cheats.
        boolean allowed = player.hasPermissions(2) || player.server.isSingleplayerOwner(player.getGameProfile());
        if (!allowed) player.sendSystemMessage(Component.literal("[Night Siege] Only an operator can change this."));
        return allowed;
    }

    private static void toggleSupply(ServerPlayer player) {
        player.closeContainer();
        if (!canChange(player)) return;
        HordeState s = HordeState.get(player.server);
        s.supplyMode = !s.supplyMode;
        s.setDirty();
        player.server.getPlayerList().broadcastSystemMessage(
                Component.literal("[Night Siege] Supply-only mode " + (s.supplyMode ? "ON" : "OFF")), false);
    }

    private static void choose(ServerPlayer player, HordeState.Level level) {
        MinecraftServer server = player.server;
        player.closeContainer();
        if (!canChange(player)) return;
        HordeState s = HordeState.get(server);
        if (level.isBase() && s.baseLevel > 0) {
            player.sendSystemMessage(Component.literal("[Night Siege] Base difficulty is locked once the base is placed."));
            return;
        }
        if (level.isBase()) s.baseDifficulty = level;
        else s.difficulty = level;
        s.setDirty();
        server.getPlayerList().broadcastSystemMessage(Component.literal("[Night Siege] Difficulty set to "
                + level.label + (level.isBase() != s.baseMode ? (level.isBase()
                ? ". It applies when base mode is on." : ". It applies when base mode is off.")
                : s.hordes.isEmpty() ? "." : ", starting with the next horde.")), false);
    }

    private static final Item[] BRANCH_ICONS = {Items.SHIELD, Items.IRON_SWORD, Items.ANVIL, Items.GOLDEN_APPLE};

    /** A tree: one branch per row, skills joined left to right by connectors. */
    private static int openSkills(ServerPlayer player) {
        HordeState s = HordeState.get(player.server);
        // Players with the mod installed get the graphical tree; others get the chest version.
        if (ServerPlayNetworking.canSend(player, OpenTree.TYPE)) {
            if (player.containerMenu != player.inventoryMenu) player.closeContainer();
            ServerPlayNetworking.send(player, new OpenTree(s.skills[0], s.skills[1], s.skills[2], s.skills[3],
                    s.skillPoints, s.baseLevel));
            return 1;
        }
        SimpleContainer items = new SimpleContainer(45);
        for (int b = 0; b < 4; b++) {
            items.setItem(b * 9, named(BRANCH_ICONS[b], HordeManager.Base.BRANCHES[b],
                    "Skill points: " + s.skillPoints));
            for (int t = 0; t < 4; t++) {
                boolean owned = s.skills[b] > t;
                boolean next = s.skills[b] == t;
                Item link = owned ? Items.LIME_STAINED_GLASS_PANE
                        : next ? Items.YELLOW_STAINED_GLASS_PANE : Items.GRAY_STAINED_GLASS_PANE;
                items.setItem(b * 9 + 1 + t * 2, named(link, " "));
                Item icon = owned ? Items.ENCHANTED_BOOK : next ? Items.BOOK : Items.GRAY_DYE;
                items.setItem(b * 9 + 2 + t * 2, named(icon, HordeManager.Base.SKILL_NAMES[b][t],
                        HordeManager.Base.SKILL_TEXT[b][t],
                        owned ? "Learned" : "Cost: " + (t + 1) + ", needs base form " + (t + 2)));
            }
        }
        items.setItem(40, named(Items.ARROW, "Back"));
        player.openMenu(new SimpleMenuProvider(
                (id, inventory, p) -> new SkillMenu(id, inventory, items), Component.literal("Skill tree")));
        return 1;
    }

    private static ItemStack named(Item item, String name, String... lines) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        stack.set(DataComponents.LORE, new ItemLore(java.util.Arrays.stream(lines)
                .<Component>map(Component::literal).toList()));
        stack.remove(DataComponents.ATTRIBUTE_MODIFIERS);
        return stack;
    }

    private static final class SkillMenu extends ChestMenu {
        SkillMenu(int id, Inventory inventory, SimpleContainer items) {
            super(MenuType.GENERIC_9x5, id, inventory, items, 5);
        }

        @Override
        public void clicked(int slot, int button, ClickType type, Player player) {
            sendAllDataToRemote();
            if (!(player instanceof ServerPlayer serverPlayer) || slot < 0) return;
            if (slot == 40) {
                openHub(serverPlayer);
                return;
            }
            // Skills sit in columns 2, 4, 6 and 8 of the first four rows.
            int column = slot % 9;
            if (slot >= 36 || column < 2 || column % 2 != 0) return;
            int branch = slot / 9, tier = column / 2 - 1;
            serverPlayer.closeContainer();
            if (!canChange(serverPlayer)) return;
            serverPlayer.sendSystemMessage(Component.literal(
                    "[Night Siege] " + HordeManager.Base.buySkill(serverPlayer.server, branch, tier)));
            openSkills(serverPlayer);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int slot) {
            return ItemStack.EMPTY;
        }
    }

    private static final Item[] SPEC_ICONS = {Items.CROSSBOW, Items.OBSIDIAN, Items.PISTON};

    /** One row per specialization: the choice on the left, then its three skills. */
    private static int openSpecs(ServerPlayer player) {
        HordeState s = HordeState.get(player.server);
        SimpleContainer items = new SimpleContainer(36);
        for (int r = 0; r < 3; r++) {
            boolean chosen = s.spec == r + 1;
            items.setItem(r * 9, named(SPEC_ICONS[r], HordeManager.Base.SPECS[r] + " base",
                    chosen ? "Chosen" : s.spec == 0 ? "Click to choose (permanent)" : "Locked out",
                    "Needs base form 2", "Skill points: " + s.skillPoints));
            for (int t = 0; t < 3; t++) {
                boolean owned = chosen && s.specTier > t;
                boolean next = chosen && s.specTier == t;
                boolean closed = s.spec != 0 && !chosen;
                Item link = owned ? Items.LIME_STAINED_GLASS_PANE
                        : next ? Items.YELLOW_STAINED_GLASS_PANE
                        : closed ? Items.RED_STAINED_GLASS_PANE : Items.GRAY_STAINED_GLASS_PANE;
                items.setItem(r * 9 + 1 + t * 2, named(link, " "));
                Item icon = owned ? Items.ENCHANTED_BOOK : closed ? Items.BARRIER : Items.BOOK;
                items.setItem(r * 9 + 2 + t * 2, named(icon, HordeManager.Base.SPEC_NAMES[r][t],
                        HordeManager.Base.SPEC_TEXT[r][t],
                        owned ? "Learned" : "Cost: " + (t + 2) + ", needs base form " + (t + 2)));
            }
        }
        items.setItem(31, named(Items.ARROW, "Back"));
        player.openMenu(new SimpleMenuProvider(
                (id, inventory, p) -> new SpecMenu(id, inventory, items), Component.literal("Specialization")));
        return 1;
    }

    private static final class SpecMenu extends ChestMenu {
        SpecMenu(int id, Inventory inventory, SimpleContainer items) {
            super(MenuType.GENERIC_9x4, id, inventory, items, 4);
        }

        @Override
        public void clicked(int slot, int button, ClickType type, Player player) {
            sendAllDataToRemote();
            if (!(player instanceof ServerPlayer p) || slot < 0) return;
            if (slot == 31) {
                openHub(p);
                return;
            }
            int row = slot / 9, column = slot % 9;
            // Column 0 chooses; columns 2, 4 and 6 are skills.
            if (row > 2 || column > 6 || column % 2 != 0) return;
            p.closeContainer();
            if (!canChange(p)) return;
            String result = column == 0
                    ? HordeManager.Base.chooseSpec(p.server, row + 1)
                    : HordeManager.Base.buySpecSkill(p.server, row + 1, column / 2 - 1);
            p.sendSystemMessage(Component.literal("[Night Siege] " + result));
            openSpecs(p);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int slot) {
            return ItemStack.EMPTY;
        }
    }

    private static void sendMenu(ServerPlayer player, HordeState s) {
        int left = s.hordes.stream().mapToInt(Horde::remaining).sum();
        String info = "Day " + HordeManager.currentDay(player.server) + "  |  Enemies left: " + left
                + "  |  " + (s.baseMode ? s.baseDifficulty : s.difficulty).label + "\n"
                + HordeManager.Base.info(player.server);
        if (s.apocalypse) {
            info += "\nNemesis: " + (s.nemesisRank == 0 ? "none" : s.nemesisName + " (rank " + s.nemesisRank + ")")
                    + "  |  Nest: " + (s.nestPos == 0 ? "none" : "active, find it!")
                    + "  |  Corpses: " + s.corpses.size();
            info += "\n" + Wasteland.status(s);
        }
        if (s.infection) {
            info += "\nINFECTION " + Infection.percent(s) + "%  |  Essence: " + s.essence
                    + (s.overlordMode ? "\n" + Infection.upgradeStatus(s) : "");
        }
        if (s.trial > 0) info += "\nTRIAL " + s.trial + ": " + Trials.name(s.trial);
        if (Realism.unlocked(s)) info += "\n" + Realism.status(s);
        int flags = (s.paused ? OpenMenu.PAUSED : 0) | (s.evilMode ? OpenMenu.EVIL : 0)
                | (s.overlordWon ? OpenMenu.TRIALS : 0) | (s.trueOverlord ? OpenMenu.TRUE_OVERLORD : 0)
                | (s.trialsDone << 25)
                | (Realism.unlocked(s) ? OpenMenu.REALISM_UNLOCKED : 0) | (Realism.on(s) ? OpenMenu.REALISM_ON : 0)
                | (s.infection && !s.overlordMode ? OpenMenu.INFECTION : 0)
                | (s.infection && s.overlordMode ? OpenMenu.OVERLORD : 0) | (s.apocalypse ? OpenMenu.APOCALYPSE : 0) | (s.baseMode ? OpenMenu.BASE_ON : 0)
                | (s.coreMode ? OpenMenu.CORE : 0) | (s.supplyMode ? OpenMenu.SUPPLY : 0)
                | (s.oritechBase ? OpenMenu.ORITECH : 0);
        // Bits 5 and up mark which rooms are built.
        for (int i = 0; i < s.rooms.length; i++) if (s.rooms[i] != 0) flags |= 32 << i;
        ServerPlayNetworking.send(player, new OpenMenu(info, flags, HordeManager.currentDay(player.server),
                s.spreadMode | (s.hardSpread ? 4 : 0) | (s.spreadRevealed ? 8 : 0)));
    }

    private static final int MODE_SLOT = 3;
    /** Barricades, specialization and The Last Stand. */
    private static final int[] APOCALYPSE_SLOTS = {19, 25, 26};

    /** The main menu: everything a player needs without typing commands. */
    private static void openHub(ServerPlayer player) {
        HordeState s = HordeState.get(player.server);
        // Players with the mod installed get the graphical menu; others get the chest version.
        if (ServerPlayNetworking.canSend(player, OpenMenu.TYPE)) {
            if (player.containerMenu != player.inventoryMenu) player.closeContainer();
            sendMenu(player, s);
            return;
        }
        SimpleContainer items = new SimpleContainer(27);
        int left = s.hordes.stream().mapToInt(Horde::remaining).sum();
        items.setItem(4, named(Items.CLOCK, "Day " + HordeManager.currentDay(player.server),
                "Enemies left: " + left, "Base points: " + s.basePoints, "Skill points: " + s.skillPoints));
        items.setItem(10, named(Items.IRON_SWORD, "Difficulty", s.difficulty.label, "Also: supply-only mode"));
        items.setItem(11, named(Items.NETHERITE_SWORD, "Base difficulty", s.baseDifficulty.label,
                "Pick before placing your base"));
        items.setItem(12, named(Items.LODESTONE, "Place base here", "Places your base where you stand",
                "This locks the base difficulty"));
        items.setItem(13, named(s.baseMode ? Items.LIME_DYE : Items.GRAY_DYE,
                "Base mode: " + (s.baseMode ? "ON" : "OFF"), "Click to switch"));
        items.setItem(14, named(Items.ANVIL, "Evolve base", HordeManager.Base.info(player.server)));
        items.setItem(15, named(Items.BRICKS, "Repair base"));
        items.setItem(16, named(Items.ENCHANTED_BOOK, "Skill tree"));
        items.setItem(25, named(Items.SMITHING_TABLE, "Specialization",
                s.spec == 0 ? "Not chosen yet" : HordeManager.Base.SPECS[s.spec - 1] + " base",
                "Military, Fortress or Industrial"));
        items.setItem(19, named(Items.OAK_FENCE, "Build barricades", "A fence ring around your base",
                s.supplyMode ? "Free in supply mode" : "Costs 64 planks"));
        items.setItem(22, named(Items.PAPER, "Help"));
        items.setItem(26, named(Items.NETHER_STAR, "The Last Stand",
                s.standStartDay > 0 ? "Begins on day " + s.standStartDay : "The final siege",
                "Needs your base at its highest form", "Best score: " + s.standBest));
        items.setItem(24, named(s.coreMode ? Items.BEACON : Items.GLASS,
                "Core mode: " + (s.coreMode ? "ON" : "OFF"),
                "Enemies can destroy your base core", "Click to switch"));
        items.setItem(20, named(s.oritechBase ? Items.REDSTONE_BLOCK : Items.OAK_PLANKS,
                "Base type: " + (s.oritechBase ? "Oritech" : "Normal"),
                s.oritechBase ? "Upgrades use Oritech materials" : "Upgrades use vanilla materials",
                HordeManager.Base.oritechInstalled() ? "Click to switch before placing" : "Oritech is not installed"));
        items.setItem(MODE_SLOT, named(s.apocalypse ? Items.WITHER_SKELETON_SKULL : Items.SKELETON_SKULL,
                "Game mode: " + (s.apocalypse ? "APOCALYPSE" : "Normal"),
                "Apocalypse adds mutations, new bosses,",
                "new events, rooms, siege warfare,",
                "specializations and The Last Stand.",
                "Click to switch"));
        if (!s.apocalypse) {
            for (int slot : APOCALYPSE_SLOTS) {
                String name = items.getItem(slot).getHoverName().getString();
                items.setItem(slot, named(Items.GRAY_DYE, name, "Needs Apocalypse mode"));
            }
        }
        player.openMenu(new SimpleMenuProvider(
                (id, inventory, p) -> new HubMenu(id, inventory, items), Component.literal("Night Siege")));
    }

    private static final class HubMenu extends ChestMenu {
        HubMenu(int id, Inventory inventory, SimpleContainer items) {
            super(MenuType.GENERIC_9x3, id, inventory, items, 3);
        }

        @Override
        public void clicked(int slot, int button, ClickType type, Player player) {
            sendAllDataToRemote();
            if (!(player instanceof ServerPlayer p)) return;
            if (!HordeState.get(p.server).apocalypse
                    && java.util.Arrays.stream(APOCALYPSE_SLOTS).anyMatch(locked -> locked == slot)) {
                p.sendSystemMessage(Component.literal("[Night Siege] Turn on Apocalypse mode first."));
                return;
            }
            switch (slot) {
                case MODE_SLOT -> {
                    if (canChange(p)) {
                        p.sendSystemMessage(Component.literal(
                                "[Night Siege] " + HordeManager.toggleApocalypse(p.server)));
                    }
                    openHub(p);
                }
                case 10 -> openMenu(p, false);
                case 11 -> openMenu(p, true);
                case 16 -> openSkills(p);
                case 25 -> openSpecs(p);
                case 19 -> {
                    p.closeContainer();
                    if (canChange(p)) {
                        p.sendSystemMessage(Component.literal("[Night Siege] " + Siege.barricade(p)));
                    }
                }
                case 26 -> {
                    p.closeContainer();
                    if (canChange(p)) {
                        p.sendSystemMessage(Component.literal("[Night Siege] " + HordeManager.Stand.prepare(p.server)));
                    }
                }
                case 24 -> {
                    if (canChange(p)) {
                        p.sendSystemMessage(Component.literal("[Night Siege] " + HordeManager.Core.toggle(p.server)));
                    }
                    openHub(p);
                }
                case 20 -> {
                    if (canChange(p)) {
                        p.sendSystemMessage(Component.literal("[Night Siege] " + HordeManager.Base.toggleType(p.server)));
                    }
                    openHub(p);
                }
                case 22 -> {
                    p.closeContainer();
                    help(p.createCommandSourceStack());
                }
                case 12, 13, 14, 15 -> {
                    p.closeContainer();
                    if (!canChange(p)) return;
                    String result = switch (slot) {
                        case 12 -> HordeManager.Base.place(p);
                        case 13 -> HordeState.get(p.server).baseMode
                                ? HordeManager.Base.disable(p.server) : HordeManager.Base.enable(p);
                        case 14 -> HordeManager.Base.upgrade(p);
                        default -> HordeManager.Base.repair(p);
                    };
                    p.sendSystemMessage(Component.literal("[Night Siege] " + result));
                }
                default -> {
                }
            }
        }

        @Override
        public ItemStack quickMoveStack(Player player, int slot) {
            return ItemStack.EMPTY;
        }
    }

    /** For testing: starts an event immediately. */
    private static int triggerEvent(CommandSourceStack source, String name)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        if (!HordeManager.Events.NAMES.contains(name)) {
            return reply(source, "Events: " + String.join(", ", HordeManager.Events.NAMES));
        }
        MinecraftServer server = source.getServer();
        HordeState s = HordeState.get(server);
        if (name.equals("supply") || name.equals("settlement")) {
            ServerPlayer player = source.getPlayerOrException();
            boolean made = HordeManager.Events.spawnSite(server, s, player, name.equals("settlement"));
            return made ? 1 : reply(source, "No suitable spot found. Move and try again.");
        }
        HordeManager.stop(server);
        s.event = name;
        HordeManager.start(server, Math.max(2, HordeManager.currentDay(server)));
        return reply(source, "Started event: " + name);
    }

    private static final String[] HELP = {
            "--- Night Siege guide ---",
            "A horde comes every second night. Beat all its waves to win.",
            "Core mode (in the menu): protect the lodestone core or lose your base points.",
            "/horde menu - difficulty and supply-only mode",
            "/horde status - current day and enemies left",
            "/horde apocalypse - switch Apocalypse mode (also in the menu)",
            "--- Base mode ---",
            "1. /horde base menu - pick a base difficulty",
            "2. /horde base place - place your base where you stand",
            "/horde base - points and what the next form needs",
            "/horde base upgrade - evolve  |  /horde base skills - skill tree",
            "/horde base repair - fix walls  |  /horde base on or off",
            "/horde base spec - Military, Fortress or Industrial (permanent)",
            "--- Testing (world owner or operator) ---",
            "/horde start <day>, stop, setday <day>, laststand now",
            "/horde boss <breacher, mother or nemesis>, nest",
            "/horde gui, difficulty <name>, supply, core, basetype",
            "/horde event <name> - assault, bloodmoon, siege, hunt, blackout, migration,",
            "  supply, settlement",
            "--- Infection mode (hardest; use a spare world) ---",
            "/horde infection (twice to start), /horde heart",
            "/horde infection overlord - the version with upgrades and minions",
            "/horde overlord summon, rally, surge, tendril",
            "/horde overlord upgrade spread, fortitude, brood, corruption, thorns",
            "--- Survivors and weather (Apocalypse) ---",
            "Right-click a stranded survivor to send them to your base.",
            "/horde weakpoints - check your base design (Apocalypse)",
            "/horde guide, records, pause, tracker",
            "/horde trial <1-10> or stop (unlocks after you beat Overlord)",
            "/horde spread heart, portal or rift (before planting; harder ones unlock later)",
            "--- Rooms (Apocalypse) ---",
            "Build a roofed room near your base, then use the Rooms tab in the menu.",
            "Right-click a room's station to use it. The radio is in the Radio Room.",
            "/horde base barricade"};

    private static int help(CommandSourceStack source) {
        for (String line : HELP) source.sendSuccess(() -> Component.literal(line), false);
        return 1;
    }

    private static int reply(CommandSourceStack source, String message) {
        source.sendSuccess(() -> Component.literal("[Night Siege] " + message), false);
        return 1;
    }

    private static int status(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        int day = HordeManager.currentDay(server);
        HordeState s = HordeState.get(server);
        int left = s.hordes.stream().mapToInt(Horde::remaining).sum();
        source.sendSuccess(() -> Component.literal("Day " + day + (s.apocalypse ? ", APOCALYPSE mode" : "") + ", difficulty: " + (s.baseMode ? s.baseDifficulty.label : s.difficulty.label) + ", active hordes: " + s.hordes.size()
                + ", enemies left: " + left + (s.completed ? " (challenge complete)" : "")), false);
        return 1;
    }
}
