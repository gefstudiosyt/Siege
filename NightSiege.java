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
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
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

    @Override
    public void onInitialize() {
        Config.load();
        ServerTickEvents.END_SERVER_TICK.register(HordeManager::tick);
        ServerEntityEvents.ENTITY_LOAD.register(HordeManager::onLoad);
        ServerEntityEvents.ENTITY_UNLOAD.register(HordeManager::onUnload);
        ServerLivingEntityEvents.AFTER_DEATH.register(HordeManager::onDeath);
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            if (!alive) HordeManager.Supply.onRespawn(newPlayer);
        });

        EntitySleepEvents.ALLOW_SLEEPING.register((player, pos) -> {
            MinecraftServer server = player.level().getServer();
            if (server == null || !Config.get().blockSleeping || !HordeManager.busy(server)) return null;
            player.displayClientMessage(Component.literal("You cannot sleep while a horde threatens"), true);
            return Player.BedSleepingProblem.OTHER_PROBLEM;
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> handler.getPlayer().sendSystemMessage(
                Component.literal("[Night Siege] Difficulty: " + (HordeState.get(server).baseMode
                        ? HordeState.get(server).baseDifficulty : HordeState.get(server).difficulty).label
                        + ". Type /horde help for the guide.")));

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
                                .then(Commands.literal("skills").executes(ctx ->
                                        openSkills(ctx.getSource().getPlayerOrException())))
                                .then(Commands.literal("off").requires(NightSiege::mayControl).executes(ctx ->
                                        reply(ctx.getSource(), HordeManager.Base.disable(ctx.getSource().getServer()))))
                                .then(Commands.literal("upgrade").requires(NightSiege::mayControl).executes(ctx ->
                                        reply(ctx.getSource(), HordeManager.Base.upgrade(ctx.getSource().getPlayerOrException()))))
                                .then(Commands.literal("repair").requires(NightSiege::mayControl).executes(ctx ->
                                        reply(ctx.getSource(), HordeManager.Base.repair(ctx.getSource().getServer())))))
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

    /** One row per branch: icon in column 0, its four skills in columns 2 to 5. */
    private static int openSkills(ServerPlayer player) {
        HordeState s = HordeState.get(player.server);
        SimpleContainer items = new SimpleContainer(36);
        for (int b = 0; b < 4; b++) {
            items.setItem(b * 9, named(BRANCH_ICONS[b], HordeManager.Base.BRANCHES[b],
                    "Skill points: " + s.skillPoints));
            for (int t = 0; t < 4; t++) {
                boolean owned = s.skills[b] > t;
                Item icon = owned ? Items.LIME_DYE : s.skills[b] == t ? Items.YELLOW_DYE : Items.GRAY_DYE;
                items.setItem(b * 9 + 2 + t, named(icon, HordeManager.Base.SKILL_NAMES[b][t],
                        HordeManager.Base.SKILL_TEXT[b][t],
                        owned ? "Learned" : "Cost: " + (t + 1) + ", needs base form " + (t + 2)));
            }
        }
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
            super(MenuType.GENERIC_9x4, id, inventory, items, 4);
        }

        @Override
        public void clicked(int slot, int button, ClickType type, Player player) {
            sendAllDataToRemote();
            if (!(player instanceof ServerPlayer serverPlayer) || slot < 0 || slot >= 36) return;
            int branch = slot / 9, tier = slot % 9 - 2;
            if (tier < 0 || tier > 3) return;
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
            "/horde menu - difficulty and supply-only mode",
            "/horde status - current day and enemies left",
            "--- Base mode ---",
            "1. /horde base menu - pick a base difficulty",
            "2. /horde base place - place your base where you stand",
            "/horde base - points and what the next form needs",
            "/horde base upgrade - evolve  |  /horde base skills - skill tree",
            "/horde base repair - fix walls  |  /horde base on or off",
            "--- Testing (world owner or operator) ---",
            "/horde start <day>, stop, setday <day>",
            "/horde event <name> - assault, bloodmoon, siege, hunt, supply, settlement"};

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
        source.sendSuccess(() -> Component.literal("Day " + day + ", difficulty: " + (s.baseMode ? s.baseDifficulty.label : s.difficulty.label) + ", active hordes: " + s.hordes.size()
                + ", enemies left: " + left + (s.completed ? " (challenge complete)" : "")), false);
        return 1;
    }
}
