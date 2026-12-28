package dev.diorama.gtnh.client;

import java.nio.Buffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.entity.Entity;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.util.glu.GLU;

import dev.diorama.gtnh.client.LegacyWaypointBook.Point;

/**
 * Renders 3D vertical beacon beams in RenderWorldLastEvent, projects enabled
 * waypoints with GLU.gluProject using reusable static buffers, and draws 2D
 * diamond pins + distance labels in RenderGameOverlayEvent.Post.
 */
final class LegacyWaypointRenderer {

    /** Matches upstream WaypointBeams.HEIGHT (256 blocks above the waypoint) with a smooth 96-block tip fade. */
    private static final double BEAM_HEIGHT = 256.0;
    private static final double BEAM_TIP_FADE = 96.0;
    private static final float CORE_WIDTH = 0.4F;
    private static final float EDGE_WIDTH = 0.8F;
    private static final float CORE_MIN_PX = 2.0F;
    private static final float EDGE_MIN_PX = 5.0F;
    private static final float CORE_ALPHA = 0.9F;
    private static final float EDGE_ALPHA = 0.45F;
    private static final double FADE_GONE = 3.0;
    private static final double FADE_FULL = 12.0;
    private static final double DIM_FROM = 256.0;
    private static final double DIM_TO = 2048.0;
    private static final float FAR_ALPHA = 0.7F;
    private static final float CLIP_NEAR = 0.05F;

    private static final float NAME_RADIUS_PX = 40.0F;
    private static final double NAME_DISTANCE = 48.0;
    private static final double PIN_Y_OFFSET = 1.5;

    private static final int COLOR_WAYPOINT = 0xFFFFC53D;
    private static final int COLOR_DEATH = 0xFFE5484D;

    private static final FloatBuffer MODELVIEW = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer PROJECTION = BufferUtils.createFloatBuffer(16);
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(16);
    private static final FloatBuffer WIN_POS = BufferUtils.createFloatBuffer(3);

    private final List<ProjectedPin> pinPool = new ArrayList<>();
    private int pinCount;
    private int vpWidth;
    private int vpHeight;
    private boolean hasProjection;

    private static final class ProjectedPin {
        String name = "";
        int color;
        float winX;
        float winY;
        double distance;
    }

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        pinCount = 0;
        hasProjection = false;

        Minecraft mc = Minecraft.getMinecraft();
        MinimapOptions opts = ClientMinimap.options();
        if (mc.world == null || mc.player == null || !opts.waypointsInWorld) return;

        Entity view = mc.getRenderViewEntity();
        if (view == null) view = mc.player;

        List<Point> points = ClientWaypoints.visibleBook(mc);
        if (points.isEmpty()) return;

        ((Buffer) MODELVIEW).clear();
        ((Buffer) PROJECTION).clear();
        ((Buffer) VIEWPORT).clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MODELVIEW);
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, PROJECTION);
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);

        int vw = VIEWPORT.get(2);
        int vh = VIEWPORT.get(3);
        if (vw <= 0 || vh <= 0) return;
        vpWidth = vw;
        vpHeight = vh;
        float focal = Math.abs(PROJECTION.get(5));
        if (focal < 1.0E-4F) focal = 1.0F;

        float partial = event.getPartialTicks();
        double camX = view.lastTickPosX + (view.posX - view.lastTickPosX) * partial;
        double camY = view.lastTickPosY + (view.posY - view.lastTickPosY) * partial;
        double camZ = view.lastTickPosZ + (view.posZ - view.lastTickPosZ) * partial;

        for (int i = 0, n = points.size(); i < n; i++) {
            Point p = points.get(i);
            if (!p.enabled()) continue;

            float rx = (float) (p.x() + 0.5 - camX);
            float ry = (float) (p.y() + PIN_Y_OFFSET - camY);
            float rz = (float) (p.z() + 0.5 - camZ);

            if (clipW(rx, ry, rz) <= CLIP_NEAR) continue;

            ((Buffer) WIN_POS).clear();
            if (!GLU.gluProject(rx, ry, rz, MODELVIEW, PROJECTION, VIEWPORT, WIN_POS)) continue;
            float winZ = WIN_POS.get(2);
            if (winZ <= 0.0F || winZ >= 1.0F) continue;

            ProjectedPin pin = obtainPin(pinCount++);
            pin.name = p.name();
            pin.color = p.displayColor();
            pin.winX = WIN_POS.get(0);
            pin.winY = WIN_POS.get(1);
            pin.distance = Math.sqrt(rx * rx + ry * ry + rz * rz);
        }
        hasProjection = true;

        if (!opts.waypointBeams) return;

        try (ProbeGlState state = new ProbeGlState()) {
            GlStateManager.disableTexture2D();
            GlStateManager.disableLighting();
            GlStateManager.disableAlpha();
            GlStateManager.disableCull();
            GlStateManager.enableDepth();
            GlStateManager.depthMask(false);
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ZERO);

            Tessellator tess = Tessellator.getInstance();
            BufferBuilder buf = tess.getBuffer();
            boolean started = false;

            for (int i = 0, n = points.size(); i < n; i++) {
                Point p = points.get(i);
                if (!p.enabled()) continue;

                double dx = p.x() + 0.5 - camX;
                double dz = p.z() + 0.5 - camZ;
                double ground = Math.sqrt(dx * dx + dz * dz);
                if (ground <= FADE_GONE) continue;

                double dy = p.y() + 1.0 - camY;
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                float near = (float) Math.min(1.0, (ground - FADE_GONE) / (FADE_FULL - FADE_GONE));
                float far = 1.0F - (1.0F - FAR_ALPHA)
                    * (float) Math.max(0.0, Math.min(1.0, (dist - DIM_FROM) / (DIM_TO - DIM_FROM)));
                float strength = near * (2.0F - near) * far;

                int rgb = p.displayColor() & 0xFFFFFF;
                int edgeRgb = edgeColor(rgb);
                int coreRgb = coreColor(rgb);
                int edgeA = clampAlpha(EDGE_ALPHA * strength);
                int coreA = clampAlpha(CORE_ALPHA * strength);

                double baseY = p.y();
                double y0 = baseY - camY;
                double y1 = baseY + (BEAM_HEIGHT - BEAM_TIP_FADE) - camY;
                double y2 = baseY + BEAM_HEIGHT - camY;

                float ez0 = -(MODELVIEW.get(2) * (float) dx + MODELVIEW.get(6) * (float) y0 + MODELVIEW.get(10) * (float) dz + MODELVIEW.get(14));
                float ez2 = -(MODELVIEW.get(2) * (float) dx + MODELVIEW.get(6) * (float) y2 + MODELVIEW.get(10) * (float) dz + MODELVIEW.get(14));
                if (ez0 <= CLIP_NEAR && ez2 <= CLIP_NEAR) continue;
                if (ez0 < CLIP_NEAR && ez2 > ez0) {
                    double frac = (CLIP_NEAR - ez0) / (double) (ez2 - ez0);
                    y0 = y0 + (y2 - y0) * frac;
                    ez0 = CLIP_NEAR;
                } else if (ez2 < CLIP_NEAR && ez0 > ez2) {
                    double frac = (CLIP_NEAR - ez2) / (double) (ez0 - ez2);
                    y2 = y2 + (y0 - y2) * frac;
                    ez2 = CLIP_NEAR;
                }
                if (y1 < y0) y1 = y0;
                if (y1 > y2) y1 = y2;
                float ezRef = Math.max(CLIP_NEAR, Math.min(ez0, ez2));
                float worldPerPx = 2.0F * ezRef / (focal * vh);
                float edgeHalf = Math.max(EDGE_WIDTH, EDGE_MIN_PX * worldPerPx) * 0.5F;
                float coreHalf = Math.max(CORE_WIDTH, CORE_MIN_PX * worldPerPx) * 0.5F;

                double rightX = -dz / ground;
                double rightZ = dx / ground;

                if (!started) {
                    buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
                    started = true;
                }
                emitBeam(buf, dx, dz, rightX, rightZ, edgeHalf, y0, y1, y2, edgeRgb, edgeA);
                emitBeam(buf, dx, dz, rightX, rightZ, coreHalf, y0, y1, y2, coreRgb, coreA);
            }

            if (started) tess.draw();
        }
    }

    @SubscribeEvent
    public void onRenderOverlay(RenderGameOverlayEvent.Post event) {
        if (event.getType() != RenderGameOverlayEvent.ElementType.ALL) return;
        if (!hasProjection || pinCount == 0) return;

        Minecraft mc = Minecraft.getMinecraft();
        MinimapOptions opts = ClientMinimap.options();
        if (mc.world == null || mc.player == null || mc.gameSettings.hideGUI || !opts.waypointsInWorld) return;

        ScaledResolution res = event.getResolution();
        int sw = res.getScaledWidth();
        int sh = res.getScaledHeight();
        float halfW = sw * 0.5F;
        float halfH = sh * 0.5F;
        FontRenderer font = mc.fontRenderer;
        if (font == null) return;

        try (ProbeGlState state = new ProbeGlState()) {
            GlStateManager.disableLighting();
            GlStateManager.disableDepth();
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ZERO);

            Tessellator tess = Tessellator.getInstance();
            BufferBuilder buf = tess.getBuffer();

            for (int i = 0; i < pinCount; i++) {
                ProjectedPin pin = pinPool.get(i);
                float sx = pin.winX * sw / vpWidth;
                float sy = (vpHeight - pin.winY) * sh / vpHeight;

                if (sx < -48.0F || sx > sw + 48.0F || sy < -32.0F || sy > sh + 32.0F) continue;

                boolean nearCrosshair = Math.hypot(sx - halfW, sy - halfH) < NAME_RADIUS_PX;
                boolean focused = nearCrosshair || pin.distance < NAME_DISTANCE;
                float alpha = focused ? 1.0F : 0.72F;
                int aByte = clampAlpha(alpha);

                String distText = formatDistance(pin.distance);
                String label = focused ? pin.name + " \u00B7 " + distText : distText;
                int tw = font.getStringWidth(label);
                int tx = Math.round(sx - tw * 0.5F);
                int ty = Math.round(sy + 7.0F);

                GlStateManager.disableTexture2D();
                buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
                emitDiamond(buf, sx, sy, 4.5F, (aByte << 24) | 0x1A1D21);
                emitDiamond(buf, sx, sy, 3.0F, (aByte << 24) | (pin.color & 0xFFFFFF));
                emitRect(buf, tx - 2, ty - 1, tx + tw + 2, ty + font.FONT_HEIGHT,
                    (clampAlpha(0.5F * alpha) << 24));
                tess.draw();

                GlStateManager.enableTexture2D();
                font.drawString(label, tx, ty, (aByte << 24) | (focused ? 0xFFFFFF : 0xD0D4D9));
            }
        }
    }

    private static void emitBeam(BufferBuilder buf, double dx, double dz,
        double rightX, double rightZ, float halfW,
        double y0, double y1, double y2, int rgb, int alpha) {
        if (alpha <= 0) return;
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;
        double lx = dx - rightX * halfW;
        double lz = dz - rightZ * halfW;
        double rx = dx + rightX * halfW;
        double rz = dz + rightZ * halfW;

        buf.pos(lx, y0, lz).color(r, g, b, alpha).endVertex();
        buf.pos(rx, y0, rz).color(r, g, b, alpha).endVertex();
        buf.pos(rx, y1, rz).color(r, g, b, alpha).endVertex();
        buf.pos(lx, y1, lz).color(r, g, b, alpha).endVertex();

        buf.pos(lx, y1, lz).color(r, g, b, alpha).endVertex();
        buf.pos(rx, y1, rz).color(r, g, b, alpha).endVertex();
        buf.pos(rx, y2, rz).color(r, g, b, 0).endVertex();
        buf.pos(lx, y2, lz).color(r, g, b, 0).endVertex();
    }

    private static void emitDiamond(BufferBuilder buf, float cx, float cy, float radius, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        buf.pos(cx, cy - radius, 0).color(r, g, b, a).endVertex();
        buf.pos(cx - radius, cy, 0).color(r, g, b, a).endVertex();
        buf.pos(cx, cy + radius, 0).color(r, g, b, a).endVertex();
        buf.pos(cx + radius, cy, 0).color(r, g, b, a).endVertex();
    }

    private static void emitRect(BufferBuilder buf, int x0, int y0, int x1, int y1, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        buf.pos(x0, y1, 0).color(r, g, b, a).endVertex();
        buf.pos(x1, y1, 0).color(r, g, b, a).endVertex();
        buf.pos(x1, y0, 0).color(r, g, b, a).endVertex();
        buf.pos(x0, y0, 0).color(r, g, b, a).endVertex();
    }

    private static float clipW(float rx, float ry, float rz) {
        float ex = MODELVIEW.get(0) * rx + MODELVIEW.get(4) * ry + MODELVIEW.get(8) * rz + MODELVIEW.get(12);
        float ey = MODELVIEW.get(1) * rx + MODELVIEW.get(5) * ry + MODELVIEW.get(9) * rz + MODELVIEW.get(13);
        float ez = MODELVIEW.get(2) * rx + MODELVIEW.get(6) * ry + MODELVIEW.get(10) * rz + MODELVIEW.get(14);
        float ew = MODELVIEW.get(3) * rx + MODELVIEW.get(7) * ry + MODELVIEW.get(11) * rz + MODELVIEW.get(15);
        return PROJECTION.get(3) * ex + PROJECTION.get(7) * ey + PROJECTION.get(11) * ez + PROJECTION.get(15) * ew;
    }

    private ProjectedPin obtainPin(int index) {
        if (index == pinPool.size()) pinPool.add(new ProjectedPin());
        return pinPool.get(index);
    }

    private static String formatDistance(double blocks) {
        if (blocks >= 1000.0) {
            return String.format(Locale.ROOT, "%.1fkm", blocks / 1000.0);
        }
        return Math.round(blocks) + "m";
    }

    private static int pointColor(String name) {
        if (name.startsWith("Death ") || name.startsWith("\u6b7b\u4ea1\u70b9 ")) return COLOR_DEATH;
        return COLOR_WAYPOINT;
    }

    private static int coreColor(int rgb) {
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;
        return (r + (255 - r) / 4) << 16 | (g + (255 - g) / 4) << 8 | (b + (255 - b) / 4);
    }

    private static int edgeColor(int rgb) {
        return ((rgb >>> 16) & 0xFF) / 4 << 16 | ((rgb >>> 8) & 0xFF) / 4 << 8 | (rgb & 0xFF) / 4;
    }

    private static int clampAlpha(float alpha) {
        return Math.max(0, Math.min(255, Math.round(alpha * 255.0F)));
    }
}
