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

/** Client side only: the graphical skill tree. */
public final class NightSiegeClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientPlayNetworking.registerGlobalReceiver(NightSiege.OpenTree.TYPE,
                (payload, context) -> context.client().setScreen(new TreeScreen(payload)));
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
