package dev.diorama.gtnh.client;

import java.io.IOException;
import java.util.Locale;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;

import org.lwjgl.input.Keyboard;

/** Two-page options screen for minimap display, 3D waypoints, entity radar, and map controls. */
final class MinimapOptionsScreen extends GuiScreen {

    private static final String LABEL = "diorama.minimap.options";
    private final SharedTerrainMapScreen parent;
    private final MinimapOptions options = ClientMinimap.options();
    private int page = 0;
    private boolean saveFailed;

    MinimapOptionsScreen(SharedTerrainMapScreen parent) {
        this.parent = parent;
    }

    @Override
    public void initGui() {
        buttonList.clear();
        int colWidth = Math.min(164, Math.max(100, (width - 24) / 2));
        int gap = 8;
        int totalW = colWidth * 2 + gap;
        int leftX = (width - totalW) / 2;
        int rightX = leftX + colWidth + gap;
        int topY = Math.max(30, (height - 160) / 2);

        if (page == 0) {
            buttonList.add(new GuiButton(0, leftX, topY, colWidth, 20, label(0)));
            buttonList.add(new GuiButton(1, leftX, topY + 24, colWidth, 20, label(1)));
            buttonList.add(new GuiButton(2, leftX, topY + 48, colWidth, 20, label(2)));
            buttonList.add(new GuiButton(3, leftX, topY + 72, colWidth, 20, label(3)));
            buttonList.add(new GuiButton(4, leftX, topY + 96, colWidth, 20, label(4)));

            buttonList.add(new GuiButton(5, rightX, topY, colWidth, 20, label(5)));
            buttonList.add(new GuiButton(6, rightX, topY + 24, colWidth, 20, label(6)));
            buttonList.add(new GuiButton(7, rightX, topY + 48, colWidth, 20, label(7)));
            buttonList.add(new GuiButton(8, rightX, topY + 72, colWidth, 20, label(8)));
            buttonList.add(new GuiButton(9, rightX, topY + 96, colWidth, 20, label(9)));
        } else {
            buttonList.add(new GuiButton(11, leftX, topY, colWidth, 20, label(11)));
            buttonList.add(new GuiButton(12, leftX, topY + 24, colWidth, 20, label(12)));
            buttonList.add(new GuiButton(13, leftX, topY + 48, colWidth, 20, label(13)));
            buttonList.add(new GuiButton(17, leftX, topY + 72, colWidth, 20, label(17)));

            buttonList.add(new GuiButton(14, rightX, topY, colWidth, 20, label(14)));
            buttonList.add(new GuiButton(16, rightX, topY + 24, colWidth, 20, label(16)));
            buttonList.add(new GuiButton(15, rightX, topY + 48, colWidth, 20, label(15)));
            buttonList.add(new GuiButton(18, rightX, topY + 72, colWidth, 20, label(18)));
        }

        // Bottom row: Page switch + Done
        buttonList.add(new GuiButton(20, leftX, topY + 128, colWidth, 20, label(20)));
        buttonList.add(new GuiButton(10, rightX, topY + 128, colWidth, 20, I18n.format("gui.done")));
    }

    private String label(int id) {
        return switch (id) {
            case 0 -> I18n.format(LABEL + ".visible", state(options.visible));
            case 1 -> I18n.format(LABEL + ".zoom", options.zoomLabel());
            case 2 -> I18n.format(LABEL + ".size", options.size());
            case 3 -> I18n.format(LABEL + ".corner", I18n.format(LABEL + ".corner." + options.corner.name().toLowerCase(Locale.ROOT)));
            case 4 -> I18n.format(LABEL + ".opacity", options.opacity());
            case 5 -> I18n.format(LABEL + ".lock_north", state(options.lockNorth));
            case 6 -> I18n.format(LABEL + ".facing", I18n.format("diorama.map.facing." + options.facing.id()));
            case 7 -> I18n.format(LABEL + ".style", I18n.format(LABEL + ".style." + options.styleKey()));
            case 8 -> I18n.format(LABEL + ".coordinates", state(options.coordinates));
            case 9 -> I18n.format(LABEL + ".biome", state(options.biome));
            case 11 -> I18n.format(LABEL + ".waypoints_world", state(options.waypointsInWorld));
            case 12 -> I18n.format(LABEL + ".waypoint_beams", state(options.waypointBeams));
            case 13 -> I18n.format(LABEL + ".death_waypoints", state(options.deathWaypoints));
            case 14 -> I18n.format(LABEL + ".radar", state(options.radar));
            case 15 -> I18n.format(LABEL + ".allow_teleport", state(options.allowTeleport));
            case 16 -> I18n.format(LABEL + ".radar_style", I18n.format(LABEL + ".radar_style." + options.radarStyle.name().toLowerCase(Locale.ROOT)));
            case 17 -> I18n.format(LABEL + ".day_night", I18n.format(LABEL + ".day_night." + options.dayNight.name().toLowerCase(Locale.ROOT)));
            case 18 -> I18n.format(LABEL + ".auto_caves", state(options.autoCaves));
            case 20 -> I18n.format(page == 0 ? LABEL + ".page_features" : LABEL + ".page_minimap");
            default -> I18n.format("gui.done");
        };
    }

    private static String state(boolean enabled) {
        return I18n.format(enabled ? "options.on" : "options.off");
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (!parent.belongsTo(mc.world)) {
            mc.displayGuiScreen(null);
            return;
        }
        switch (button.id) {
            case 0 -> options.visible = !options.visible;
            case 1 -> options.cycleZoom();
            case 2 -> options.cycleSize();
            case 3 -> options.corner = options.corner.next();
            case 4 -> options.cycleOpacity();
            case 5 -> options.lockNorth = !options.lockNorth;
            case 6 -> {
                ClientMinimap.rotateFacing(mc, isShiftKeyDown() ? -1 : 1);
                button.displayString = label(button.id);
                return;
            }
            case 7 -> {
                options.cycleStyle();
                saveFailed = !ClientMinimap.saveOptions();
                ClientMinimap.applyStyle(mc);
                button.displayString = label(button.id);
                return;
            }
            case 8 -> options.coordinates = !options.coordinates;
            case 9 -> options.biome = !options.biome;
            case 11 -> options.waypointsInWorld = !options.waypointsInWorld;
            case 12 -> options.waypointBeams = !options.waypointBeams;
            case 13 -> options.deathWaypoints = !options.deathWaypoints;
            case 14 -> options.radar = !options.radar;
            case 15 -> options.allowTeleport = !options.allowTeleport;
            case 16 -> options.radarStyle = options.radarStyle.next();
            case 17 -> options.dayNight = options.dayNight.next();
            case 18 -> options.autoCaves = !options.autoCaves;
            case 20 -> {
                page = 1 - page;
                initGui();
                return;
            }
            case 10 -> {
                mc.displayGuiScreen(parent);
                return;
            }
            default -> {
                return;
            }
        }
        saveFailed = !ClientMinimap.saveOptions();
        button.displayString = label(button.id);
    }

    @Override
    protected void keyTyped(char character, int code) throws IOException {
        if (code == Keyboard.KEY_ESCAPE) mc.displayGuiScreen(parent.belongsTo(mc.world) ? parent : null);
        else super.keyTyped(character, code);
    }

    @Override
    public void updateScreen() {
        if (!parent.belongsTo(mc.world)) mc.displayGuiScreen(null);
    }

    @Override
    public void drawScreen(int x, int y, float delta) {
        drawDefaultBackground();
        int topY = Math.max(30, (height - 160) / 2);
        String title = I18n.format(LABEL) + " (" + (page + 1) + "/2)";
        drawCenteredString(fontRenderer, title, width / 2, topY - 16, -1);
        if (saveFailed) {
            drawCenteredString(
                fontRenderer,
                I18n.format(LABEL + ".save_failed"),
                width / 2,
                topY + 154,
                0xFFFF7777);
        }
        super.drawScreen(x, y, delta);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
