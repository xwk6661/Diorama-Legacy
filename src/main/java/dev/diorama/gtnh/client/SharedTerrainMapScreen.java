package dev.diorama.gtnh.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.resources.I18n;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.MathHelper;

import org.jspecify.annotations.Nullable;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import dev.diorama.Facing;
import dev.diorama.Projection;
import dev.diorama.bake.TileKey;
import dev.diorama.gtnh.client.LegacyWaypointBook.Point;

/** Fullscreen view of the same resident surface tiles used by the HUD, with 4-way camera rotation, entity radar, and right-click menu. */
final class SharedTerrainMapScreen extends GuiScreen {

    private static final int BUTTON_X = 6;
    private static final int BUTTON_Y = 6;
    private static final int BUTTON_WIDTH = 104;
    private static final int BUTTON_HEIGHT = 20;
    private static final int OPTIONS_X = BUTTON_X + BUTTON_WIDTH + 4;
    private static final int WAYPOINT_X = OPTIONS_X + BUTTON_WIDTH + 4;
    private static final int WAYPOINT_WIDTH = 68;
    private static final int FACING_X = WAYPOINT_X + WAYPOINT_WIDTH + 4;
    private static final int FACING_WIDTH = 86;
    private static final int LAYER_Y = BUTTON_Y + BUTTON_HEIGHT + 4;
    private final WorldClient world;
    private final @Nullable ClientMapDimension dimension;
    private final MapViewportController view = new MapViewportController(0, 0, 2, 0.25, 16);
    private boolean initialized, dragging;
    private int lastX, lastY;
    private @Nullable GuiButton facingButton;
    private @Nullable LegacyMapMenu menu;

    SharedTerrainMapScreen(WorldClient world) {
        this.world = world;
        this.dimension = ClientMapDimension.of(world);
    }

    boolean belongsTo(WorldClient current) {
        return initialized && current == world && Objects.equals(ClientMapDimension.of(current), dimension);
    }

    MapViewportController viewport() {
        return view;
    }

    @Override
    public void initGui() {
        view.resize(0, 0, width, height);
        buttonList.add(
            new GuiButton(0, BUTTON_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, I18n.format("diorama.map.recenter")));
        buttonList.add(
            new GuiButton(1, OPTIONS_X, BUTTON_Y, BUTTON_WIDTH, BUTTON_HEIGHT, I18n.format("diorama.minimap.options")));
        if (dimension != null) {
            buttonList.add(
                new GuiButton(2, WAYPOINT_X, BUTTON_Y, WAYPOINT_WIDTH, BUTTON_HEIGHT, WaypointEditScreen.text("list")));
        }
        facingButton = new GuiButton(4, FACING_X, BUTTON_Y, FACING_WIDTH, BUTTON_HEIGHT, facingLabel());
        buttonList.add(facingButton);
        if (dimension != null && dimension.surfaceTerrain()) {
            buttonList.add(new GuiButton(3, BUTTON_X, LAYER_Y, BUTTON_WIDTH, BUTTON_HEIGHT, nextLayerLabel()));
        }
        dragging = false;
        menu = null;
        if (!initialized) {
            recenterToPlayer();
            initialized = true;
        }
    }

    private String nextLayerLabel() {
        return I18n
            .format(ClientMinimap.layer(mc) == TileKey.SURFACE ? "diorama.map.show_caves" : "diorama.map.show_surface");
    }

    private String facingLabel() {
        Facing f = ClientMinimap.options().facing;
        return I18n.format("diorama.map.facing." + f.id());
    }

    void recenterToPlayer() {
        if (mc == null || mc.world != world || mc.player == null) return;
        double x = mc.player.posX, z = mc.player.posZ, y = mc.player.getEntityBoundingBox().minY;
        if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))
            view.recenter(Projection.u(x, z), Projection.v(x, y, z));
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (!belongsTo(mc.world)) return;
        menu = null;
        if (button.id == 0) recenterToPlayer();
        if (button.id == 1) mc.displayGuiScreen(new MinimapOptionsScreen(this));
        if (button.id == 3) {
            ClientMinimap.toggleLayer(mc);
            button.displayString = nextLayerLabel();
        }
        if (button.id == 4) {
            int steps = isShiftKeyDown() ? -1 : 1;
            ClientMinimap.rotateFacing(mc, steps);
            button.displayString = facingLabel();
        }
        if (button.id == 2) {
            ClientWaypoints session = ClientWaypoints.active(mc);
            if (session != null) mc.displayGuiScreen(new WaypointListScreen(session, this));
        }
    }

    @Override
    protected void keyTyped(char character, int keyCode) throws IOException {
        if (keyCode == Keyboard.KEY_ESCAPE && menu != null) {
            menu = null;
            return;
        }
        if (ClientProxy.isMapKey(keyCode)) {
            if (!Keyboard.isRepeatEvent()) mc.displayGuiScreen(null);
            return;
        }
        if (ClientProxy.isTurnMapKey(keyCode) && !Keyboard.isRepeatEvent()) {
            menu = null;
            ClientMinimap.rotateFacing(mc, isShiftKeyDown() ? -1 : 1);
            if (facingButton != null) facingButton.displayString = facingLabel();
            return;
        }
        if (!Keyboard.isRepeatEvent()) {
            if (keyCode == Keyboard.KEY_SPACE) {
                menu = null;
                recenterToPlayer();
                return;
            }
            if (keyCode == Keyboard.KEY_C && dimension != null && dimension.surfaceTerrain()) {
                menu = null;
                ClientMinimap.toggleLayer(mc);
                for (GuiButton b : buttonList) {
                    if (b.id == 3) b.displayString = nextLayerLabel();
                }
                return;
            }
            if (keyCode == Keyboard.KEY_L) {
                ClientMinimap.options().dayNight = ClientMinimap.options().dayNight.next();
                ClientMinimap.saveOptions();
                return;
            }
        }
        super.keyTyped(character, keyCode);
    }

    @Override
    public void handleMouseInput() throws IOException {
        if (Mouse.getEventButtonState() && ClientProxy.isMapMouseButton(Mouse.getEventButton())) {
            mc.displayGuiScreen(null);
            return;
        }
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            menu = null;
            double x = (double) Mouse.getEventX() * width / mc.displayWidth;
            double y = height - (double) Mouse.getEventY() * height / mc.displayHeight - 1;
            view.zoomAt(x, y, wheel > 0 ? 1 : -1);
        }
    }

    private boolean isOverControls(int x, int y) {
        boolean controls = y >= BUTTON_Y && y < BUTTON_Y + BUTTON_HEIGHT
            && ((x >= BUTTON_X && x < BUTTON_X + BUTTON_WIDTH) || (x >= OPTIONS_X && x < OPTIONS_X + BUTTON_WIDTH)
                || (x >= WAYPOINT_X && x < WAYPOINT_X + WAYPOINT_WIDTH && dimension != null)
                || (x >= FACING_X && x < FACING_X + FACING_WIDTH));
        controls |= dimension != null && dimension.surfaceTerrain()
            && x >= BUTTON_X
            && x < BUTTON_X + BUTTON_WIDTH
            && y >= LAYER_Y
            && y < LAYER_Y + BUTTON_HEIGHT;
        return controls;
    }

    @Override
    protected void mouseClicked(int x, int y, int button) throws IOException {
        if (menu != null) {
            if (button == 0 && menu.contains(x, y)) {
                if (menu.click(x, y)) menu = null;
                return;
            }
            if (button != 1) {
                menu = null;
                if (isOverControls(x, y)) {
                    super.mouseClicked(x, y, button);
                }
                return;
            }
        }
        super.mouseClicked(x, y, button);
        if (isOverControls(x, y)) return;
        if (button == 0) {
            dragging = true;
            lastX = x;
            lastY = y;
        } else if (button == 1 && belongsTo(mc.world)) {
            openContextMenu(x, y);
        }
    }

    private void openContextMenu(int mouseX, int mouseY) {
        int hitIndex = hoveredWaypointIndex(mouseX, mouseY);
        if (hitIndex >= 0) {
            List<Point> points = ClientWaypoints.visibleBook(mc);
            if (hitIndex < points.size()) {
                menu = new LegacyMapMenu(waypointMenuItems(hitIndex, points.get(hitIndex)), fontRenderer, mouseX, mouseY, width, height);
                return;
            }
        }
        int[] picked = ClientMinimap.pickWorldPos(mc, view.projectedU(mouseX), view.projectedV(mouseY), ClientMinimap.layer(mc));
        if (picked == null) {
            menu = null;
            return;
        }
        menu = new LegacyMapMenu(spotMenuItems(picked[0], picked[1], picked[2]), fontRenderer, mouseX, mouseY, width, height);
    }

    private List<LegacyMapMenu.Item> spotMenuItems(int wx, int wy, int wz) {
        List<LegacyMapMenu.Item> items = new ArrayList<>();
        items.add(LegacyMapMenu.Item.info(wx + ", " + wy + ", " + wz));
        if (ClientMinimap.options().allowTeleport) {
            items.add(LegacyMapMenu.Item.action(I18n.format("diorama.menu.teleport_here"), mc.player != null, () -> {
                teleportTo(wx, wy, wz);
                mc.displayGuiScreen(null);
            }));
        }
        ClientWaypoints session = ClientWaypoints.active(mc);
        boolean canAdd = session != null && session.writable() && session.points().size() < LegacyWaypointBook.MAX_POINTS;
        items.add(LegacyMapMenu.Item.action(I18n.format("diorama.menu.add_waypoint"), canAdd, () -> {
            if (session != null) WaypointEditScreen.openAt(mc, session, this, wx, wy, wz);
        }));
        items.add(LegacyMapMenu.Item.action(I18n.format("diorama.menu.face_here"), mc.player != null, () -> {
            faceTowards(wx, wz);
            mc.displayGuiScreen(null);
        }));
        String coords = wx + " " + wy + " " + wz;
        items.add(LegacyMapMenu.Item.stays(
            I18n.format("diorama.menu.copy_coordinates"),
            I18n.format("diorama.menu.copied"),
            () -> GuiScreen.setClipboardString(coords)));
        return items;
    }

    private List<LegacyMapMenu.Item> waypointMenuItems(int index, Point point) {
        List<LegacyMapMenu.Item> items = new ArrayList<>();
        items.add(LegacyMapMenu.Item.title(point.name()));
        items.add(LegacyMapMenu.Item.info(point.x() + ", " + point.y() + ", " + point.z()));
        if (ClientMinimap.options().allowTeleport) {
            items.add(LegacyMapMenu.Item.action(I18n.format("diorama.menu.teleport_here"), mc.player != null, () -> {
                teleportTo(point.x(), point.y(), point.z());
                mc.displayGuiScreen(null);
            }));
        }
        ClientWaypoints session = ClientWaypoints.active(mc);
        boolean editable = session != null && session.writable() && index < session.points().size();
        items.add(LegacyMapMenu.Item.action(I18n.format("diorama.waypoint.edit"), editable, () -> {
            if (session != null && index < session.points().size()) {
                mc.displayGuiScreen(new WaypointEditScreen(session, this, index, session.points().get(index)));
            }
        }));
        items.add(LegacyMapMenu.Item.action(I18n.format("diorama.menu.face_here"), mc.player != null, () -> {
            faceTowards(point.x(), point.z());
            mc.displayGuiScreen(null);
        }));
        String coords = point.x() + " " + point.y() + " " + point.z();
        items.add(LegacyMapMenu.Item.stays(
            I18n.format("diorama.menu.copy_coordinates"),
            I18n.format("diorama.menu.copied"),
            () -> GuiScreen.setClipboardString(coords)));
        if (editable) {
            items.add(LegacyMapMenu.Item.action(I18n.format("diorama.menu.hide_waypoint"), true, () -> {
                if (session != null && index < session.points().size()) {
                    Point p = session.points().get(index);
                    session.change(mc, book -> book.replace(index, new Point(p.name(), p.x(), p.y(), p.z(), false)));
                }
            }));
            items.add(LegacyMapMenu.Item.confirmed(
                I18n.format("diorama.waypoint.delete"),
                I18n.format("diorama.waypoint.confirm_delete"),
                () -> {
                    if (session != null && index < session.points().size()) {
                        session.change(mc, book -> book.remove(index));
                    }
                }));
        }
        return items;
    }

    private void teleportTo(int x, int y, int z) {
        if (mc == null || mc.player == null) return;
        mc.player.sendChatMessage("/tp " + x + " " + y + " " + z);
    }

    private void faceTowards(int x, int z) {
        if (mc == null || mc.player == null) return;
        double dx = (x + 0.5) - mc.player.posX;
        double dz = (z + 0.5) - mc.player.posZ;
        if (dx * dx + dz * dz < 1e-6) return;
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        mc.player.rotationYaw = MathHelper.wrapDegrees(yaw);
        mc.player.prevRotationYaw = mc.player.rotationYaw;
    }

    private int hoveredWaypointIndex(int mouseX, int mouseY) {
        if (!belongsTo(mc.world)) return -1;
        List<Point> points = ClientWaypoints.visibleBook(mc);
        int best = -1;
        double closest = 64.0;
        for (int i = 0; i < points.size(); i++) {
            Point point = points.get(i);
            if (!point.enabled()) continue;
            double px = view.screenX(Projection.u(point.x() + .5, point.z() + .5));
            double py = view.screenY(Projection.v(point.x() + .5, point.y(), point.z() + .5));
            double distance = (px - mouseX) * (px - mouseX) + (py - mouseY) * (py - mouseY);
            if (distance < closest) {
                closest = distance;
                best = i;
            }
        }
        return best;
    }

    @Override
    protected void mouseClickMove(int x, int y, int button, long elapsed) {
        if (button != 0 || !dragging) return;
        view.panBy(x - lastX, y - lastY);
        lastX = x;
        lastY = y;
    }

    @Override
    protected void mouseReleased(int x, int y, int state) {
        super.mouseReleased(x, y, state);
        if (state == 0) dragging = false;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawRect(0, 0, width, height, 0xFF111820);
        ClientMinimap.drawMap(mc, this);
        List<LegacyRadar.Blip> radarBlips = belongsTo(mc.world)
            ? LegacyRadar.collectFullscreen(mc, view, width, height, partialTicks)
            : List.of();
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();
        int guiScale = Math.max(1, new net.minecraft.client.gui.ScaledResolution(mc).getScaleFactor());
        if (!radarBlips.isEmpty()) {
            LegacyRadar.drawBlips(mc, tess, buf, radarBlips, Boolean.FALSE, guiScale);
        }
        drawWaypoints(mouseX, mouseY);
        if (!radarBlips.isEmpty()) {
            LegacyRadar.drawBlips(mc, tess, buf, radarBlips, Boolean.TRUE, guiScale);
            LegacyRadar.drawNameTags(tess, buf, fontRenderer, radarBlips, 2, 2, width - 2, height - 2, false);
        }
        if (belongsTo(mc.world)) {
            String status = dimension == null ? I18n.format("diorama.map.unsupported_dimension")
                : dimension.isVanilla() ? I18n.format("diorama.map.dimension." + dimension.suffix())
                : "Dim " + dimension.id();
            int bottom = height - fontRenderer.FONT_HEIGHT - 6;
            drawString(fontRenderer, status, 6, bottom, 0xFFDDDDDD);
            int layer = ClientMinimap.layer(mc);
            if (layer != TileKey.SURFACE) {
                drawString(
                    fontRenderer,
                    I18n.format("diorama.map.cave_layer", Math.min(256, layer)),
                    6,
                    bottom - 12,
                    0xFFDDDDDD);
            }
            if (!isOverControls(mouseX, mouseY) && (menu == null || !menu.contains(mouseX, mouseY))) {
                int[] hoverPos = cachedPickWorldPos(mouseX, mouseY, layer);
                if (hoverPos != null) {
                    String coordText = hoverPos[0] + ", " + hoverPos[1] + ", " + hoverPos[2];
                    int cw = fontRenderer.getStringWidth(coordText);
                    drawString(fontRenderer, coordText, width - cw - 6, bottom, 0xFFDDDDDD);
                }
            }
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
        if (belongsTo(mc.world) && !radarBlips.isEmpty() && menu == null && !isOverControls(mouseX, mouseY)) {
            LegacyRadar.Blip hovered = LegacyRadar.underCursor(radarBlips, mouseX, mouseY);
            Entity viewer = mc.getRenderViewEntity();
            if (hovered != null && viewer != null) {
                drawHoveringText(LegacyRadar.describe(hovered, viewer), mouseX, mouseY);
            }
        }
        if (menu != null) {
            menu.draw(mouseX, mouseY);
        }
    }

    private void drawWaypoints(int mouseX, int mouseY) {
        if (!belongsTo(mc.world)) return;
        List<Point> points = ClientWaypoints.visibleBook(mc);
        if (points.isEmpty()) return;
        Point hovered = null;
        double closest = 100.0;
        boolean canHover = menu == null && !isOverControls(mouseX, mouseY);
        if (canHover) {
            for (Point point : points) {
                if (!point.enabled()) continue;
                double px = view.screenX(Projection.u(point.x() + .5, point.z() + .5));
                double py = view.screenY(Projection.v(point.x() + .5, point.y(), point.z() + .5));
                if (px < 4 || px > width - 4 || py < 4 || py > height - 4) continue;
                double distance = (px - mouseX) * (px - mouseX) + (py - mouseY) * (py - mouseY);
                if (distance < closest) {
                    closest = distance;
                    hovered = point;
                }
            }
        }
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();
        net.minecraft.client.renderer.GlStateManager.disableTexture2D();
        net.minecraft.client.renderer.GlStateManager.enableBlend();
        net.minecraft.client.renderer.GlStateManager.tryBlendFuncSeparate(
            net.minecraft.client.renderer.GlStateManager.SourceFactor.SRC_ALPHA,
            net.minecraft.client.renderer.GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
            net.minecraft.client.renderer.GlStateManager.SourceFactor.ONE,
            net.minecraft.client.renderer.GlStateManager.DestFactor.ZERO);
        buf.begin(org.lwjgl.opengl.GL11.GL_QUADS, net.minecraft.client.renderer.vertex.DefaultVertexFormats.POSITION_COLOR);
        for (Point point : points) {
            if (!point.enabled()) continue;
            double px = view.screenX(Projection.u(point.x() + .5, point.z() + .5));
            double py = view.screenY(Projection.v(point.x() + .5, point.y(), point.z() + .5));
            if (px < 4 || px > width - 4 || py < 4 || py > height - 4) continue;
            boolean isHovered = point == hovered;
            int alpha = isHovered ? 0xFF : 0x70;
            double outer = isHovered ? 5.0 : 3.5;
            double inner = isHovered ? 3.2 : 2.1;
            int fillRgb = point.displayColor() & 0xFFFFFF;
            emitDiamond(buf, px, py, outer, (alpha << 24) | 0x1A1D21);
            emitDiamond(buf, px, py, inner, (alpha << 24) | fillRgb);
        }
        tess.draw();
        net.minecraft.client.renderer.GlStateManager.enableTexture2D();
        if (hovered != null && canHover) {
            String name = fontRenderer.trimStringToWidth(hovered.name(), Math.max(0, width - 8));
            int tx = Math.max(3, Math.min(mouseX + 9, width - fontRenderer.getStringWidth(name) - 3));
            int ty = Math.max(2, mouseY - 11);
            drawRect(tx - 2, ty - 1, tx + fontRenderer.getStringWidth(name) + 2, ty + fontRenderer.FONT_HEIGHT, 0xA0101418);
            drawString(fontRenderer, name, tx, ty, hovered.displayColor());
        }
    }

    private static boolean isDeathName(String name) {
        return name != null && (name.startsWith("Death") || name.startsWith("死亡"));
    }

    private static void emitDiamond(BufferBuilder buf, double cx, double cy, double r, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int cr = (argb >>> 16) & 0xFF;
        int cg = (argb >>> 8) & 0xFF;
        int cb = argb & 0xFF;
        buf.pos(cx, cy - r, 0).color(cr, cg, cb, a).endVertex();
        buf.pos(cx - r, cy, 0).color(cr, cg, cb, a).endVertex();
        buf.pos(cx, cy + r, 0).color(cr, cg, cb, a).endVertex();
        buf.pos(cx + r, cy, 0).color(cr, cg, cb, a).endVertex();
    }

    @Override
    public void updateScreen() {
        if (!belongsTo(mc.world)) mc.displayGuiScreen(null);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    private int lastPickX = Integer.MIN_VALUE;
    private int lastPickY = Integer.MIN_VALUE;
    private double lastPickCenterU = Double.NaN;
    private double lastPickCenterV = Double.NaN;
    private double lastPickZoom = Double.NaN;
    private int lastPickLayer = Integer.MIN_VALUE;
    private @Nullable Facing lastPickFacing;
    private long lastPickAtMs;
    private int @Nullable [] lastPickPos;

    private int @Nullable [] cachedPickWorldPos(int mouseX, int mouseY, int layer) {
        long now = System.currentTimeMillis();
        Facing curFacing = Projection.facing();
        if (mouseX == lastPickX && mouseY == lastPickY
            && view.centerU() == lastPickCenterU && view.centerV() == lastPickCenterV
            && view.pixelsPerUnit() == lastPickZoom && layer == lastPickLayer
            && curFacing == lastPickFacing && (now - lastPickAtMs) < 250L) {
            return lastPickPos;
        }
        lastPickX = mouseX;
        lastPickY = mouseY;
        lastPickCenterU = view.centerU();
        lastPickCenterV = view.centerV();
        lastPickZoom = view.pixelsPerUnit();
        lastPickLayer = layer;
        lastPickFacing = curFacing;
        lastPickAtMs = now;
        lastPickPos = ClientMinimap.pickWorldPos(mc, view.projectedU(mouseX), view.projectedV(mouseY), layer);
        return lastPickPos;
    }
}
