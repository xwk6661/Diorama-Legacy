package dev.diorama.gtnh.client;

import java.util.List;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;

import org.jspecify.annotations.Nullable;

/**
 * Right-click popup context menu on the fullscreen map, modeled on upstream MapMenu.java.
 */
final class LegacyMapMenu {

    private static final int ROW = 13;
    private static final int PAD = 4;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int INFO = 0xFF9BA3AE;
    private static final int OFF = 0xFF5C636D;
    private static final int CONFIRM = 0xFFFF7A70;
    private static final int DONE = 0xFF7FD17F;

    static final class Item {

        private final String label;
        private final @Nullable Runnable action;
        private final boolean active;
        private final @Nullable String confirm;
        private final boolean stays;
        private boolean armed;

        private Item(String label, @Nullable Runnable action, boolean active, @Nullable String confirm, boolean stays) {
            this.label = label;
            this.action = action;
            this.active = active;
            this.confirm = confirm;
            this.stays = stays;
        }

        static Item info(String label) {
            return new Item(label, null, false, null, false);
        }

        static Item title(String label) {
            return new Item(label, null, true, null, false);
        }

        static Item action(String label, boolean active, Runnable action) {
            return new Item(label, action, active, null, false);
        }

        static Item confirmed(String label, String confirm, Runnable action) {
            return new Item(label, action, true, confirm, false);
        }

        static Item stays(String label, String done, Runnable action) {
            return new Item(label, action, true, done, true);
        }

        private String shown() {
            return this.armed && this.confirm != null ? this.confirm : this.label;
        }

        private boolean clickable() {
            return this.action != null && this.active;
        }
    }

    private final List<Item> items;
    private final FontRenderer font;
    private final int x;
    private final int y;
    private final int width;

    LegacyMapMenu(List<Item> items, FontRenderer font, int cursorX, int cursorY, int screenWidth, int screenHeight) {
        this.items = items;
        this.font = font;
        this.width = measure();
        int height = height();
        this.x = Math.max(2, Math.min(cursorX, screenWidth - this.width - 2));
        this.y = Math.max(2, Math.min(cursorY, screenHeight - height - 2));
    }

    private int measure() {
        int widest = 0;
        for (Item item : items) {
            widest = Math.max(widest, font.getStringWidth(item.label));
            if (item.confirm != null) widest = Math.max(widest, font.getStringWidth(item.confirm));
        }
        return widest + PAD * 2 + 6;
    }

    private int height() {
        return items.size() * ROW + 4;
    }

    boolean contains(int mouseX, int mouseY) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height();
    }

    private @Nullable Item under(int mouseX, int mouseY) {
        if (!contains(mouseX, mouseY)) return null;
        int row = (mouseY - y - 2) / ROW;
        return row >= 0 && row < items.size() ? items.get(row) : null;
    }

    /** Returns true if an action ran and the menu should close. */
    boolean click(int mouseX, int mouseY) {
        Item item = under(mouseX, mouseY);
        if (item == null || !item.clickable()) return false;
        if (item.stays) {
            item.action.run();
            item.armed = true;
            return false;
        }
        if (item.confirm != null && !item.armed) {
            item.armed = true;
            return false;
        }
        item.action.run();
        return true;
    }

    void draw(int mouseX, int mouseY) {
        int h = height();
        Gui.drawRect(x - 1, y - 1, x + width + 1, y + h + 1, 0xFF3A4048);
        Gui.drawRect(x, y, x + width, y + h, 0xF0101418);
        Item hovered = under(mouseX, mouseY);
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            int top = y + 2 + i * ROW;
            if (item == hovered && item.clickable()) {
                Gui.drawRect(x + 1, top, x + width - 1, top + ROW, 0xFF2D3A4E);
            }
            int colour = item.action == null ? (item.active ? TEXT : INFO)
                : !item.active ? OFF
                : !item.armed ? TEXT
                : item.stays ? DONE : CONFIRM;
            font.drawString(item.shown(), x + PAD + 2, top + 2, colour);
        }
    }
}
