package dev.nightsiege;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;

/** Client side only: the main menu and the graphical skill tree. */
public final class NightSiegeClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(NightSiege.OpenTree.TYPE,
                (payload, context) -> context.client().setScreen(new TreeScreen(payload)));
        ClientPlayNetworking.registerGlobalReceiver(NightSiege.OpenMenu.TYPE,
                (payload, context) -> context.client().setScreen(new MenuScreen(payload)));
    }

    /** Every command as a button, in four tabs. Buttons simply run the command. */
    private static final class MenuScreen extends Screen {
        private static final int WIDTH = 318, HEIGHT = 232;
        private static final String[] TABS = {"Game", "Base", "Apoc", "Rooms", "Infect", "Test"};
        private static final String[] TRIAL_TABS = {"Game", "Base", "Apoc", "Rooms", "Infect", "Test", "Trials"};
        private static int tab;
        private static int testDay;
        private final NightSiege.OpenMenu data;
        /** Next free button cell in the three-column grid. */
        private int cell;

        MenuScreen(NightSiege.OpenMenu data) {
            super(Component.literal("NIGHT SIEGE"));
            this.data = data;
            if (testDay == 0) testDay = Math.max(2, data.day());
        }

        private int left() {
            return (width - WIDTH) / 2;
        }

        private int top() {
            return (height - HEIGHT) / 2;
        }

        private boolean flag(int bit) {
            return (data.flags() & bit) != 0;
        }

        @Override
        protected void init() {
            cell = 0;
            String[] tabs = flag(NightSiege.OpenMenu.TRIALS) ? TRIAL_TABS : TABS;
            if (tab >= tabs.length) tab = 0;
            for (int i = 0; i < tabs.length; i++) {
                int index = i;
                Button button = Button.builder(Component.literal(tabs[i]), b -> {
                    tab = index;
                    rebuildWidgets();
                }).bounds(left() + 4 + i * 45, top() + 20, 43, 18).build();
                button.active = tab != i;
                addRenderableWidget(button);
            }
            addRenderableWidget(Button.builder(Component.literal("X"), b -> onClose())
                    .bounds(left() + WIDTH - 20, top() + 2, 16, 16).build());

            boolean apocalypse = flag(NightSiege.OpenMenu.APOCALYPSE);
            switch (tab) {
                case 0 -> {
                    stay("Mode: " + (apocalypse ? "APOCALYPSE" : "Normal"), "horde apocalypse");
                    stay("Supply only: " + onOff(NightSiege.OpenMenu.SUPPLY), "horde supply");
                    leave("Status", "horde status");
                    leave("Guide", "horde guide");
                    // Starting takes two presses; the server explains in chat.
                    leave("Infection: " + onOff(NightSiege.OpenMenu.INFECTION), "horde infection");
                    leave("Overlord: " + onOff(NightSiege.OpenMenu.OVERLORD), "horde infection overlord");
                    cell = 6;
                    stay("Easy", "horde difficulty easy");
                    stay("Normal", "horde difficulty normal");
                    stay("Hard", "horde difficulty hard");
                    stay("Nightmare", "horde difficulty nightmare");
                    stay(flag(NightSiege.OpenMenu.PAUSED) ? "RESUME" : "Pause", "horde pause");
                    leave("Records", "horde records");
                    leave("Horde tracker", "horde tracker");
                    leave("Command list", "horde help");
                }
                case 1 -> {
                    leave("Place base here", "horde base place");
                    stay("Base mode: " + onOff(NightSiege.OpenMenu.BASE_ON),
                            flag(NightSiege.OpenMenu.BASE_ON) ? "horde base off" : "horde base on");
                    stay("Evolve base", "horde base upgrade");
                    stay("Repair", "horde base repair");
                    stay("Barricades", "horde base barricade");
                    leave("Base info", "horde base");
                    leave("Skill tree", "horde base skills");
                    leave("Specialization", "horde base spec");
                    stay("Core mode: " + onOff(NightSiege.OpenMenu.CORE), "horde core");
                    stay("Type: " + (flag(NightSiege.OpenMenu.ORITECH) ? "Oritech" : "Normal"), "horde basetype");
                    cell = 12;
                    stay("Base Easy", "horde difficulty base_easy");
                    stay("Base Normal", "horde difficulty base_normal");
                    stay("Base Hard", "horde difficulty base_hard");
                    stay("Base Nightmare", "horde difficulty base_nightmare");
                    stay("Base Marathon", "horde difficulty base_marathon");
                }
                case 2 -> {
                    stay("Mode: " + (apocalypse ? "APOCALYPSE" : "Normal"), "horde apocalypse");
                    leave("The Last Stand", "horde laststand");
                    leave("Specialization", "horde base spec");
                    stay("Barricades", "horde base barricade");
                    leave("Skill tree", "horde base skills");
                    leave("Weak points", "horde weakpoints");
                }
                case 3 -> {
                    if (!apocalypse) return;
                    Rooms.Room[] rooms = Rooms.Room.values();
                    for (int i = 0; i < rooms.length; i++) {
                        boolean built = (data.flags() & (32 << i)) != 0;
                        String label = rooms[i].label.replace(" Room", "") + (built ? " \u2714" : "");
                        // The button closes the menu so the result can be seen.
                        leave(label, "horde room " + rooms[i].id());
                    }
                }
                case 4 -> {
                    leave("Infection: " + onOff(NightSiege.OpenMenu.INFECTION), "horde infection");
                    leave("Overlord: " + onOff(NightSiege.OpenMenu.OVERLORD), "horde infection overlord");
                    int spread = data.spread();
                    int how = spread & 3;
                    boolean harder = (spread & 4) != 0;
                    leave(how == 0 ? "Plant heart" : how == 1 ? "Build portal" : "Open rift", "horde heart");
                    String[] ways = {"Heart", "Portal", "Rift"};
                    for (int i = 0; i < 3; i++) {
                        stay((how == i && !harder ? "> " : "") + ways[i], "horde spread " + ways[i].toLowerCase());
                    }
                    if ((spread & 8) != 0) {
                        for (int i = 0; i < 3; i++) {
                            stay((how == i && harder ? "> " : "") + ways[i] + " +",
                                    "horde spread " + ways[i].toLowerCase() + "_hard");
                        }
                    }
                    // Powers and upgrades belong to Overlord mode only.
                    if (!flag(NightSiege.OpenMenu.OVERLORD)) return;
                    leave("Summon minion", "horde overlord summon");
                    leave("Rally minions", "horde overlord rally");
                    leave("Surge (15)", "horde overlord surge");
                    leave("Tendril (10)", "horde overlord tendril");
                    for (String name : new String[]{"spread", "fortitude", "brood", "corruption", "thorns"}) {
                        stay("Up: " + name, "horde overlord upgrade " + name);
                    }
                }
                case 6 -> {
                    int done = (data.flags() >> 25) & 15;
                    int shown = done >= 10 ? 11 : 10;
                    for (int n = 1; n <= shown; n++) {
                        leave((n <= done ? "\u2714 " : "") + n + " " + Trials.shortName(n), "horde trial " + n);
                    }
                    leave("Leave trial", "horde trial stop");
                }
                default -> {
                    int[] steps = {-10, -1, 1, 10};
                    for (int i = 0; i < steps.length; i++) {
                        int step = steps[i];
                        addRenderableWidget(Button.builder(
                                Component.literal((step > 0 ? "+" : "") + step + " day"), b -> {
                                    testDay = Math.max(1, testDay + step);
                                    rebuildWidgets();
                                }).bounds(left() + 6 + i * 77, top() + 42, 75, 18).build());
                    }
                    cell = 3;
                    leave("Start day " + testDay, "horde start " + testDay);
                    stay("Set day " + testDay, "horde setday " + testDay);
                    stay("Stop horde", "horde stop");
                    leave("Last Stand now", "horde laststand now");
                    leave("Breacher", "horde boss breacher");
                    leave("Mother", "horde boss mother");
                    leave("Nemesis", "horde boss nemesis");
                    leave("Dig a nest", "horde nest");
                    leave("Call survivor", "horde survivor");
                    leave("Next weather", "horde weather");
                    leave("Infection +25%", "horde infection boost");
                    for (String event : new String[]{"assault", "bloodmoon", "siege", "hunt", "blackout",
                            "migration", "supply", "settlement"}) {
                        leave("Event: " + event, "horde event " + event);
                    }
                }
            }
        }

        private String onOff(int bit) {
            return flag(bit) ? "ON" : "OFF";
        }

        /** A button that runs a command and then refreshes this menu. */
        private void stay(String label, String command) {
            add(label, command, true);
        }

        /** A button that runs a command and closes the menu. */
        private void leave(String label, String command) {
            add(label, command, false);
        }

        private void add(String label, String command, boolean refresh) {
            int x = left() + 6 + cell % 3 * 103;
            int y = top() + 42 + cell / 3 * 20;
            cell++;
            addRenderableWidget(Button.builder(Component.literal(label), b -> {
                // Closing first lets a screen opened by the command stay open.
                if (!refresh) onClose();
                var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
                if (connection == null) return;
                connection.sendCommand(command);
                if (refresh) connection.sendCommand("horde gui");
            }).bounds(x, y, 101, 18).build());
        }

        @Override
        public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
            super.renderBackground(g, mouseX, mouseY, delta);
            int x = left(), y = top();
            g.fill(x - 2, y - 2, x + WIDTH + 2, y + HEIGHT + 2, 0xFF8A7440);
            g.fill(x, y, x + WIDTH, y + HEIGHT, 0xF0262218);
            g.fill(x, y, x + WIDTH, y + 19, 0xFF3D3522);
        }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            g.drawString(font, "NIGHT SIEGE", left() + 8, top() + 6, 0xFFF2D67A);
            // The testing tab is full of buttons, so it has no status text.
            if (tab == 5) return;
            int y = top() + Math.max(124, 46 + (cell + 2) / 3 * 20);
            String text = data.info();
            if (tab == 6) {
                int done = (data.flags() >> 25) & 15;
                int next = Math.min(done + 1, 11);
                text = done >= 11 ? "All trials beaten. You are the Infection God."
                        : "Next: " + Trials.name(next) + ". " + Trials.desc(next)
                        + " Each trial needs two presses to start.";
            }
            if (tab == 3) {
                text = flag(NightSiege.OpenMenu.APOCALYPSE)
                        ? "Build a roofed room near your base. Stand inside, face an empty spot and "
                        + "press a button. Costs 8 iron ingots. Right-click the station to use the room."
                        : "Rooms are Apocalypse mode only. Switch it on in the Game tab.";
            }
            for (String line : text.split("\n")) {
                for (var part : font.split(Component.literal(line), WIDTH - 12)) {
                    if (y > top() + HEIGHT - 10) return;
                    g.drawString(font, part, left() + 6, y, 0xFFCFC3A0);
                    y += 10;
                }
            }
        }

        @Override
        public boolean isPauseScreen() {
            return false;
        }
    }

    private static final class TreeScreen extends Screen {
        private static final int WIDTH = 300, HEIGHT = 212, NODE = 24;
        private static final Item[] ICONS = {Items.SHIELD, Items.IRON_SWORD, Items.ANVIL, Items.GOLDEN_APPLE};
        private final NightSiege.OpenTree data;

        TreeScreen(NightSiege.OpenTree data) {
            super(Component.literal("SKILL TREE"));
            this.data = data;
        }

        private int left() {
            return (width - WIDTH) / 2;
        }

        private int top() {
            return (height - HEIGHT) / 2;
        }

        private int nodeX(int tier) {
            return left() + 112 + tier * 48;
        }

        private int nodeY(int branch) {
            return top() + 34 + branch * 40;
        }

        private int owned(int branch) {
            return new int[]{data.defense(), data.combat(), data.industry(), data.survival()}[branch];
        }

        @Override
        protected void init() {
            addRenderableWidget(Button.builder(Component.literal("Close"), button -> onClose())
                    .bounds(left() + WIDTH - 58, top() + HEIGHT - 22, 50, 16).build());
        }

        @Override
        public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
            super.renderBackground(g, mouseX, mouseY, delta);
            int x = left(), y = top();
            g.fill(x - 2, y - 2, x + WIDTH + 2, y + HEIGHT + 2, 0xFF8A7440);
            g.fill(x, y, x + WIDTH, y + HEIGHT, 0xF0262218);
            g.fill(x, y, x + WIDTH, y + 20, 0xFF3D3522);
        }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            g.drawString(font, "SKILL TREE", left() + 8, top() + 6, 0xFFF2D67A);
            String points = "Skill points: " + data.points();
            g.drawString(font, points, left() + WIDTH - 8 - font.width(points), top() + 6, 0xFFFFFFFF);

            // Root node and the trunk that feeds the four branches.
            int rootX = left() + 56, rootY = top() + 94;
            int trunk = left() + 94;
            g.fill(rootX + NODE, rootY + 11, trunk, rootY + 13, 0xFFE0C060);
            g.fill(trunk, nodeY(0) + 11, trunk + 2, nodeY(3) + 13, 0xFFE0C060);
            drawNode(g, rootX, rootY, 0xFFE0C060, new ItemStack(Items.LODESTONE));

            List<Component> tooltip = null;
            for (int b = 0; b < 4; b++) {
                g.drawString(font, HordeManager.Base.BRANCHES[b], left() + 8, nodeY(b) + 8, 0xFFCFC3A0);
                for (int t = 0; t < 4; t++) {
                    int x = nodeX(t), y = nodeY(b);
                    boolean learned = owned(b) > t;
                    boolean next = owned(b) == t;
                    int color = learned ? 0xFF55D655 : next ? 0xFFE8C84A : 0xFF55503F;
                    int from = t == 0 ? trunk + 2 : nodeX(t - 1) + NODE;
                    g.fill(from, y + 11, x, y + 13, color);
                    drawNode(g, x, y, color, new ItemStack(ICONS[b]));
                    g.drawString(font, String.valueOf(t + 1), x + NODE - 5, y + NODE - 7, 0xFFFFFFFF);
                    if (inside(mouseX, mouseY, x, y)) {
                        tooltip = List.of(
                                Component.literal(HordeManager.Base.SKILL_NAMES[b][t]),
                                Component.literal(HordeManager.Base.SKILL_TEXT[b][t]),
                                Component.literal(learned ? "Learned"
                                        : "Cost: " + (t + 1) + ", needs base form " + (t + 2)));
                    }
                }
            }
            if (data.baseLevel() == 0) {
                g.drawString(font, "Place a base to learn skills", left() + 8, top() + HEIGHT - 18, 0xFFFF8080);
            }
            if (tooltip != null) g.renderComponentTooltip(font, tooltip, mouseX, mouseY);
        }

        private void drawNode(GuiGraphics g, int x, int y, int border, ItemStack icon) {
            g.fill(x, y, x + NODE, y + NODE, border);
            g.fill(x + 2, y + 2, x + NODE - 2, y + NODE - 2, 0xFF15130E);
            g.renderItem(icon, x + 4, y + 4);
        }

        private boolean inside(double mouseX, double mouseY, int x, int y) {
            return mouseX >= x && mouseX < x + NODE && mouseY >= y && mouseY < y + NODE;
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button == 0) {
                for (int b = 0; b < 4; b++) {
                    for (int t = 0; t < 4; t++) {
                        if (inside(mouseX, mouseY, nodeX(t), nodeY(b))) {
                            // The server checks the purchase and sends back the updated tree.
                            ClientPlayNetworking.send(new NightSiege.BuySkill(b, t));
                            return true;
                        }
                    }
                }
            }
            return super.mouseClicked(mouseX, mouseY, button);
        }

        @Override
        public boolean isPauseScreen() {
            return false;
        }
    }
}
