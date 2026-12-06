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

    /** A simple menu: a home page with a few big buttons, and one short page for each. */
    private static final class MenuScreen extends Screen {
        private static final int WIDTH = 330, HEIGHT = 236;
        private static final net.minecraft.resources.ResourceLocation BACKGROUND =
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("nightsiege", "textures/gui/menu_bg.png");
        private static final int GAME = 1, BASE = 2, APOC = 3, INFECT = 4, TRIALS = 5, TEST = 6, REALISM = 7;
        /** 0 is the home page. */
        private static int tab;
        private static int testDay;
        private final NightSiege.OpenMenu data;
        private boolean hasBackground;
        private int cell;
        private int cols = 2;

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

        private String onOff(int bit) {
            return flag(bit) ? "ON" : "OFF";
        }

        @Override
        protected void init() {
            cell = 0;
            cols = 2;
            hasBackground = net.minecraft.client.Minecraft.getInstance().getResourceManager()
                    .getResource(BACKGROUND).isPresent();
            boolean apocalypse = flag(NightSiege.OpenMenu.APOCALYPSE);
            addRenderableWidget(Button.builder(Component.literal("X"), b -> onClose())
                    .bounds(left() + WIDTH - 20, top() + 4, 16, 16).build());
            if (tab == 0) {
                int w = 180, x = (width - w) / 2, y = top() + 56;
                String[][] items = {{"Play", "" + GAME}, {"Base", "" + BASE}, {"Apocalypse", "" + APOC},
                        {"Infection", "" + INFECT}, {flag(NightSiege.OpenMenu.TRIALS) ? "Trials" : "", "" + TRIALS},
                        {flag(NightSiege.OpenMenu.REALISM_UNLOCKED) ? "Realism" : "", "" + REALISM},
                        {"Testing", "" + TEST}};
                for (String[] item : items) {
                    if (item[0].isEmpty()) continue;
                    int page = Integer.parseInt(item[1]);
                    addRenderableWidget(Button.builder(Component.literal(item[0]), b -> {
                        tab = page;
                        rebuildWidgets();
                    }).bounds(x, y, w, 20).build());
                    y += 24;
                }
                return;
            }
            addRenderableWidget(Button.builder(Component.literal("< Back"), b -> {
                tab = 0;
                rebuildWidgets();
            }).bounds(left() + 6, top() + 4, 50, 16).build());

            switch (tab) {
                case GAME -> {
                    stay("Mode: " + (apocalypse ? "APOCALYPSE" : "Normal"), "horde apocalypse");
                    stay("Supply only: " + onOff(NightSiege.OpenMenu.SUPPLY), "horde supply");
                    stay("Easy", "horde difficulty easy");
                    stay("Normal", "horde difficulty normal");
                    stay("Hard", "horde difficulty hard");
                    stay("Nightmare", "horde difficulty nightmare");
                    stay(flag(NightSiege.OpenMenu.PAUSED) ? "RESUME" : "Pause", "horde pause");
                    leave("Status", "horde status");
                    leave("Records", "horde records");
                    leave("Horde tracker", "horde tracker");
                    leave("Guide", "horde guide");
                    leave("Command list", "horde help");
                }
                case BASE -> {
                    leave("Place base here", "horde base place");
                    stay("Base mode: " + onOff(NightSiege.OpenMenu.BASE_ON),
                            flag(NightSiege.OpenMenu.BASE_ON) ? "horde base off" : "horde base on");
                    stay("Evolve base", "horde base upgrade");
                    stay("Repair", "horde base repair");
                    leave("Skill tree", "horde base skills");
                    leave("Base info", "horde base");
                    stay("Core mode: " + onOff(NightSiege.OpenMenu.CORE), "horde core");
                    stay("Type: " + (flag(NightSiege.OpenMenu.ORITECH) ? "Oritech" : "Normal"), "horde basetype");
                    stay("Base Easy", "horde difficulty base_easy");
                    stay("Base Normal", "horde difficulty base_normal");
                    stay("Base Hard", "horde difficulty base_hard");
                    stay("Base Nightmare", "horde difficulty base_nightmare");
                    stay("Base Marathon", "horde difficulty base_marathon");
                }
                case APOC -> {
                    cols = 3;
                    stay("Mode: " + (apocalypse ? "ON" : "OFF"), "horde apocalypse");
                    leave("Last Stand", "horde laststand");
                    leave("Weak points", "horde weakpoints");
                    leave("Specialization", "horde base spec");
                    stay("Barricades", "horde base barricade");
                    if (!apocalypse) return;
                    Rooms.Room[] rooms = Rooms.Room.values();
                    for (int i = 0; i < rooms.length; i++) {
                        boolean built = (data.flags() & (32 << i)) != 0;
                        leave(rooms[i].label.replace(" Room", "") + (built ? " \u2714" : ""),
                                "horde room " + rooms[i].id());
                    }
                }
                case INFECT -> {
                    cols = 3;
                    leave("Infection: " + onOff(NightSiege.OpenMenu.INFECTION), "horde infection");
                    leave("Overlord: " + onOff(NightSiege.OpenMenu.OVERLORD), "horde infection overlord");
                    stay("EVIL mode: " + onOff(NightSiege.OpenMenu.EVIL), "horde evil");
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
                    if (!flag(NightSiege.OpenMenu.OVERLORD)) return;
                    leave("Summon minion", "horde overlord summon");
                    leave("Rally minions", "horde overlord rally");
                    leave("Surge (15)", "horde overlord surge");
                    leave("Tendril (10)", "horde overlord tendril");
                    for (String name : new String[]{"spread", "fortitude", "brood", "corruption", "thorns"}) {
                        stay("Up: " + name, "horde overlord upgrade " + name);
                    }
                }
                case REALISM -> {
                    cols = 3;
                    stay("Realism: " + onOff(NightSiege.OpenMenu.REALISM_ON), "horde realism");
                    for (String name : new String[]{"brute", "hunter", "spitter", "exploder", "guard"}) {
                        stay("Summon " + name, "horde realism summon " + name);
                    }
                    for (String name : new String[]{"spore", "nest", "watcher", "trap"}) {
                        stay("Build " + name, "horde realism build " + name);
                    }
                    for (String name : new String[]{"colossus", "brood", "king", "queen"}) {
                        stay("Boss " + name, "horde realism boss " + name);
                    }
                    stay("Evolve", "horde realism evolve");
                    stay("Tunnel (40)", "horde realism tunnel");
                    stay("Possess", "horde realism possess");
                    stay("Nova", "horde realism nova");
                    stay("Status", "horde realism status");
                }
                case TRIALS -> {
                    cols = 3;
                    int done = (data.flags() >> 25) & 15;
                    int shown = done >= 10 ? 11 : 10;
                    for (int n = 1; n <= shown; n++) {
                        leave((n <= done ? "\u2714 " : "") + n + " " + Trials.shortName(n), "horde trial " + n);
                    }
                    leave("Leave trial", "horde trial stop");
                }
                default -> {
                    cols = 3;
                    int[] steps = {-10, -1, 1, 10};
                    for (int i = 0; i < steps.length; i++) {
                        int step = steps[i];
                        addRenderableWidget(Button.builder(
                                Component.literal((step > 0 ? "+" : "") + step + " day"), b -> {
                                    testDay = Math.max(1, testDay + step);
                                    rebuildWidgets();
                                }).bounds(left() + 6 + i * 80, top() + 28, 78, 16).build());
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

        /** A button that runs a command and then refreshes this menu. */
        private void stay(String label, String command) {
            add(label, command, true);
        }

        /** A button that runs a command and closes the menu. */
        private void leave(String label, String command) {
            add(label, command, false);
        }

        private void add(String label, String command, boolean refresh) {
            int w = (WIDTH - 12 - (cols - 1) * 4) / cols;
            int x = left() + 6 + cell % cols * (w + 4);
            int y = top() + 28 + cell / cols * 20;
            cell++;
            addRenderableWidget(Button.builder(Component.literal(label), b -> {
                // Closing first lets a screen opened by the command stay open.
                if (!refresh) onClose();
                var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
                if (connection == null) return;
                connection.sendCommand(command);
                if (refresh) connection.sendCommand("horde gui");
            }).bounds(x, y, w, 18).build());
        }

        @Override
        public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
            if (hasBackground) {
                g.blit(BACKGROUND, 0, 0, width, height, 0, 0, 752, 426, 752, 426);
            } else {
                g.fill(0, 0, width, height, 0xFF120505);
            }
            int x = left(), y = top();
            g.fill(x - 2, y - 2, x + WIDTH + 2, y + HEIGHT + 2, 0xFF8B1A1A);
            g.fill(x, y, x + WIDTH, y + HEIGHT, 0xC8000000);
        }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
            super.render(g, mouseX, mouseY, delta);
            if (tab == 0) {
                String title = "NIGHT SIEGE";
                g.pose().pushPose();
                g.pose().scale(2f, 2f, 1f);
                g.drawString(font, title, width / 4 - font.width(title) / 2, (top() + 12) / 2,
                        0xFFFF4040);
                g.pose().popPose();
                return;
            }
            String[] names = {"", "Play", "Base", "Apocalypse", "Infection", "Trials", "Testing", "Realism"};
            String name = names[Math.min(tab, 7)];
            g.drawString(font, name, left() + WIDTH / 2 - font.width(name) / 2, top() + 8, 0xFFFF6060);
            // The testing page is full of buttons, so it has no status text.
            if (tab == TEST) return;
            int y = top() + Math.max(120, 32 + (cell + cols - 1) / cols * 20 + 4);
            String text = data.info();
            if (tab == TRIALS) {
                int done = (data.flags() >> 25) & 15;
                int next = Math.min(done + 1, 11);
                text = done >= 11 ? "All trials beaten. You are the Infection God."
                        : "Next: " + Trials.name(next) + ". " + Trials.desc(next)
                        + " Each trial needs two presses to start.";
            }
            if (tab == APOC && !flag(NightSiege.OpenMenu.APOCALYPSE)) {
                text = "Turn Apocalypse mode on to build rooms.";
            } else if (tab == APOC) {
                text = "Build a roofed room near your base. Stand inside, face an empty spot and press a room "
                        + "button. Costs 8 iron ingots.";
            }
            for (String line : text.split("\n")) {
                for (var part : font.split(Component.literal(line), WIDTH - 12)) {
                    if (y > top() + HEIGHT - 10) return;
                    g.drawString(font, part, left() + 6, y, 0xFFE0C8C8);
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
