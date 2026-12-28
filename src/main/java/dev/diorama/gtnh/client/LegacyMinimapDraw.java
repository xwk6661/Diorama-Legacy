package dev.diorama.gtnh.client;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;

import org.lwjgl.opengl.GL11;

import dev.diorama.Facing;
import dev.diorama.Projection;
import dev.diorama.bake.TileKey;
import dev.diorama.gtnh.client.LegacyWaypointBook.Point;

/** Draws the minimap in Forge's GUI projection with zoom, opacity, 4 corners, biome label, entity radar, and rotation. */
final class LegacyMinimapDraw {

    private LegacyMinimapDraw() {}

    static void draw(Minecraft mc, ScaledResolution res, MinimapViewport viewport, ToIntFunction<TileKey> textureId,
        ToIntFunction<TileKey> lightTextureId, List<Point> points, int size, MinimapOptions.Corner corner,
        int opacity, boolean lockNorth, Facing facing,
        float yaw, float partialTicks, String coords, String biome, BooleanSupplier valid) {
        int lines = (coords != null && !coords.isEmpty() ? 1 : 0) + (biome != null && !biome.isEmpty() ? 1 : 0);
        int textHeight = lines > 0 && mc.fontRenderer != null ? lines * (mc.fontRenderer.FONT_HEIGHT + 2) + 3 : 0;
        MinimapViewport.Bounds bounds = MinimapViewport.fit(
            res.getScaledWidth(),
            res.getScaledHeight(),
            size,
            corner,
            textHeight);
        if (bounds.size() == 0 || !valid.getAsBoolean()) return;
        drawContents(
            mc,
            res,
            bounds,
            viewport,
            textureId,
            lightTextureId,
            points,
            corner,
            opacity,
            lockNorth,
            facing,
            yaw,
            partialTicks,
            coords,
            biome,
            valid);
    }

    private static void drawContents(Minecraft mc, ScaledResolution res, MinimapViewport.Bounds bounds,
        MinimapViewport viewport, ToIntFunction<TileKey> textureId, ToIntFunction<TileKey> lightTextureId,
        List<Point> points, MinimapOptions.Corner corner,
        int opacity, boolean lockNorth, Facing facing, float yaw, float partialTicks, String coords, String biome,
        BooleanSupplier valid) {
        FontRenderer font = mc.fontRenderer;
        int x = bounds.x(), y = bounds.y(), size = bounds.size(), right = x + size, bottom = y + size;
        float alpha = Math.max(0.2f, Math.min(1.0f, opacity / 100.0f));
        int bgAlpha = Math.round(alpha * 255.0f) << 24;
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();

        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GlStateManager.disableDepth();
        GlStateManager.disableLighting();
        GlStateManager.disableAlpha();
        GlStateManager.disableCull();
        GlStateManager.disableTexture2D();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(
            GlStateManager.SourceFactor.SRC_ALPHA,
            GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
            GlStateManager.SourceFactor.ONE,
            GlStateManager.DestFactor.ZERO);

        if (!valid.getAsBoolean()) return;
        rect(tess, buf, x - 1, y - 1, right + 1, bottom + 1, 0xFF627484);
        if (!valid.getAsBoolean()) return;
        rect(tess, buf, x, y, right, bottom, bgAlpha | 0x111820);

        boolean rotated = !lockNorth && Float.isFinite(yaw);
        float rotDeg = rotated ? MinimapViewport.mapRotationDegrees(yaw, facing) : 0f;
        int scale = Math.max(1, res.getScaleFactor());
        int scX = x * scale;
        int scY = mc.displayHeight - bottom * scale;
        int scW = Math.max(0, size * scale);
        int scH = Math.max(0, size * scale);

        // Upstream tile.fsh area-averaging shader requires GL_LINEAR on the bound texture so its
        // 3x3 exact box-area integration eliminates sub-pixel shadow shimmering at every zoom level.
        double zoom = ClientMinimap.options().pixelsPerBlock();
        double screenPixelsPerTexel = zoom * scale / Projection.PIXELS_PER_UNIT;
        boolean crisp = !rotated && (zoom >= Projection.PIXELS_PER_UNIT || screenPixelsPerTexel >= 1.5);
        int magFilter = crisp ? GL11.GL_NEAREST : GL11.GL_LINEAR;

        double drawScale = rotated ? 1.42 : 1.0;
        double drawSize = size * drawScale;
        double drawX = x + (size - drawSize) * 0.5;
        double drawY = y + (size - drawSize) * 0.5;
        boolean scissorEnabled = false;
        boolean matrixPushed = false;
        try {
            if (rotated && scW > 0 && scH > 0) {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
                GL11.glScissor(scX, scY, scW, scH);
                scissorEnabled = true;
            }
            if (rotated) {
                GlStateManager.pushMatrix();
                matrixPushed = true;
                GlStateManager.translate(x + size / 2.0, y + size / 2.0, 0);
                GlStateManager.rotate(rotDeg, 0, 0, 1);
                GlStateManager.translate(-(x + size / 2.0), -(y + size / 2.0), 0);
            }


            float night = ClientMinimap.nightAmount(mc, ClientMinimap.layer(mc));
            float tr = ClientMinimap.nightTintR(night);
            float tg = ClientMinimap.nightTintG(night);
            float tb = ClientMinimap.nightTintB(night);
            GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
            GlStateManager.enableTexture2D();
            GlStateManager.color(tr, tg, tb, alpha);
            int prevProgram = LegacyTileShader.begin(night, alpha, crisp);
            try {
                for (MinimapViewport.Tile tile : viewport.tiles()) {
                    if (!valid.getAsBoolean()) return;
                    int id = textureId.applyAsInt(tile.key());
                    if (!valid.getAsBoolean()) return;
                    if (id <= 0) continue;

                    if (prevProgram >= 0) {
                        LegacyTileShader.setLight(night > 0.001f ? lightTextureId.applyAsInt(tile.key()) : -1);
                    }
                    GlStateManager.bindTexture(id);
                    ClientMinimap.applyMagFilterIfChanged(tile.key(), crisp, magFilter);
                    if (!valid.getAsBoolean()) return;
                    clippedQuad(tess, buf, drawX, drawY, drawSize, tile);
                }
            } finally {
                LegacyTileShader.end(prevProgram);
            }

            if (matrixPushed) {
                GlStateManager.popMatrix();
                matrixPushed = false;
            }

            // Draw radar icons and waypoints upright (outside rotation matrix, still inside scissor)
            List<LegacyRadar.Blip> blips = size >= 8 && valid.getAsBoolean()
                ? LegacyRadar.collectMinimap(mc, viewport, drawX, drawY, drawSize, x, y, size, rotated, rotDeg, partialTicks)
                : List.of();
            if (!blips.isEmpty()) {
                LegacyRadar.drawBlips(mc, tess, buf, blips, Boolean.FALSE, scale);
            }
            if (size >= 8 && !points.isEmpty() && valid.getAsBoolean()) {
                GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
                GlStateManager.disableTexture2D();
                drawWaypoints(tess, buf, viewport, drawX, drawY, drawSize, x, y, size, rotated, rotDeg, points);
            }
            if (!blips.isEmpty() && valid.getAsBoolean()) {
                LegacyRadar.drawBlips(mc, tess, buf, blips, Boolean.TRUE, scale);
            }
            if (!blips.isEmpty() && font != null && mc.gameSettings != null
                && mc.gameSettings.keyBindPlayerList.isKeyDown() && valid.getAsBoolean()) {
                LegacyRadar.drawNameTags(tess, buf, font, blips, x + 1, y + 1, right - 1, bottom - 1, true);
            }
        } finally {
            if (matrixPushed) GlStateManager.popMatrix();
            if (scissorEnabled) GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }

        // Clamped directional edge badges for enabled waypoints outside minimap bounds
        if (size >= 8 && !points.isEmpty() && valid.getAsBoolean()) {
            GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
            GlStateManager.disableTexture2D();
            GlStateManager.enableBlend();
            drawEdgeWaypoints(tess, buf, viewport, drawX, drawY, drawSize, x, y, size, rotated, rotDeg, points);
        }

        if (!valid.getAsBoolean()) return;
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GlStateManager.disableTexture2D();
        GlStateManager.disableCull();
        GlStateManager.color(1, 1, 1, 1);
        if (size >= 8 && Float.isFinite(yaw)) {
            if (!valid.getAsBoolean()) return;
            if (rotated) {
                arrowDirected(tess, buf, x + size / 2.0, y + size / 2.0, 0, -1, Math.min(5, size * 0.25));
            } else {
                arrow(tess, buf, x + size / 2.0, y + size / 2.0, yaw, facing, Math.min(5, size * 0.25));
            }
        }
        if (font == null) return;
        String topLetter = MinimapViewport.facingLetter(facing);
        int letterWidth = font.getStringWidth(topLetter);
        if (size >= 24 && letterWidth + 4 <= size) {
            if (!valid.getAsBoolean()) return;
            int nx, ny;
            if (rotated) {
                double rad = Math.toRadians(rotDeg);
                double dirX = Math.sin(rad);
                double dirY = -Math.cos(rad);
                double half = size / 2.0 - 7.0;
                double maxComp = Math.max(Math.abs(dirX), Math.abs(dirY));
                double edgeScale = maxComp > 1e-4 ? half / maxComp : half;
                nx = (int) Math.round(x + size / 2.0 + dirX * edgeScale - letterWidth / 2.0);
                ny = (int) Math.round(y + size / 2.0 + dirY * edgeScale - font.FONT_HEIGHT / 2.0);
            } else {
                nx = x + (size - letterWidth) / 2;
                ny = y + 1;
            }
            rect(tess, buf, nx - 2, ny - 1, nx + letterWidth + 2, ny + font.FONT_HEIGHT, 0xA0101418);
            GlStateManager.enableTexture2D();
            if (!valid.getAsBoolean()) return;
            font.drawString(topLetter, nx, ny, 0xFFFF6B6B);
        }

        boolean alignLeft = corner == MinimapOptions.Corner.TOP_LEFT || corner == MinimapOptions.Corner.BOTTOM_LEFT;
        int textY = bottom + 4;
        if (coords != null && !coords.isEmpty() && textY + font.FONT_HEIGHT <= res.getScaledHeight() - 2) {
            int tx = alignLeft ? x : right - font.getStringWidth(coords);
            tx = Math.max(MinimapViewport.MARGIN, Math.min(tx, res.getScaledWidth() - font.getStringWidth(coords) - 2));
            GlStateManager.enableTexture2D();
            if (!valid.getAsBoolean()) return;
            font.drawStringWithShadow(coords, tx, textY, 0xFFFFFFFF);
            textY += font.FONT_HEIGHT + 2;
        }
        if (biome != null && !biome.isEmpty() && textY + font.FONT_HEIGHT <= res.getScaledHeight() - 2) {
            int tx = alignLeft ? x : right - font.getStringWidth(biome);
            tx = Math.max(MinimapViewport.MARGIN, Math.min(tx, res.getScaledWidth() - font.getStringWidth(biome) - 2));
            GlStateManager.enableTexture2D();
            if (!valid.getAsBoolean()) return;
            font.drawStringWithShadow(biome, tx, textY, 0xFFB8D4E8);
        }
    }

    private static void drawWaypoints(Tessellator tess, BufferBuilder buf, MinimapViewport viewport,
        double drawX, double drawY, double drawSize, int boxX, int boxY, int boxSize,
        boolean rotated, float rotDeg, List<Point> points) {
        double centerX = boxX + boxSize / 2.0;
        double centerY = boxY + boxSize / 2.0;
        double rad = rotated ? Math.toRadians(rotDeg) : 0.0;
        double cos = rotated ? Math.cos(rad) : 1.0;
        double sin = rotated ? Math.sin(rad) : 0.0;
        boolean started = false;
        for (Point point : points) {
            if (!point.enabled()) continue;
            double sx = drawX + viewport.normalizedX(Projection.u(point.x() + .5, point.z() + .5)) * drawSize;
            double sy = drawY + viewport.normalizedY(Projection.v(point.x() + .5, point.y(), point.z() + .5)) * drawSize;
            if (rotated) {
                double dx = sx - centerX;
                double dy = sy - centerY;
                sx = centerX + dx * cos - dy * sin;
                sy = centerY + dx * sin + dy * cos;
            }
            if (sx < boxX + 3 || sx > boxX + boxSize - 3 || sy < boxY + 3 || sy > boxY + boxSize - 3) continue;
            if (!started) {
                buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
                started = true;
            }
            int px = (int) Math.round(sx), py = (int) Math.round(sy);
            int fill = point.displayColor();
            waypointDiamond(buf, px, py, 3.6, 0xFF14181D);
            waypointDiamond(buf, px, py, 2.3, fill);
        }
        if (started) tess.draw();
    }

    private static void drawEdgeWaypoints(Tessellator tess, BufferBuilder buf, MinimapViewport viewport,
        double drawX, double drawY, double drawSize, int boxX, int boxY, int boxSize,
        boolean rotated, float rotDeg, List<Point> points) {
        double centerX = boxX + boxSize / 2.0;
        double centerY = boxY + boxSize / 2.0;
        double half = boxSize / 2.0;
        double rad = rotated ? Math.toRadians(rotDeg) : 0.0;
        double cos = rotated ? Math.cos(rad) : 1.0;
        double sin = rotated ? Math.sin(rad) : 0.0;
        boolean started = false;
        for (Point point : points) {
            if (!point.enabled()) continue;
            double sx = drawX + viewport.normalizedX(Projection.u(point.x() + .5, point.z() + .5)) * drawSize;
            double sy = drawY + viewport.normalizedY(Projection.v(point.x() + .5, point.y(), point.z() + .5)) * drawSize;
            if (rotated) {
                double dx = sx - centerX;
                double dy = sy - centerY;
                sx = centerX + dx * cos - dy * sin;
                sy = centerY + dx * sin + dy * cos;
            }
            if (sx >= boxX + 3 && sx <= boxX + boxSize - 3 && sy >= boxY + 3 && sy <= boxY + boxSize - 3) continue;
            double vx = sx - centerX;
            double vy = sy - centerY;
            double maxAxis = Math.max(Math.abs(vx), Math.abs(vy));
            if (maxAxis < 1e-4) continue;
            double t = (half - 2.0) / maxAxis;
            double ex = centerX + vx * t;
            double ey = centerY + vy * t;
            double len = Math.hypot(vx, vy);
            double ux = vx / len;
            double uy = vy / len;
            if (!started) {
                buf.begin(GL11.GL_TRIANGLES, DefaultVertexFormats.POSITION_COLOR);
                started = true;
            }
            int fill = point.displayColor();
            emitEdgeArrow(buf, ex, ey, ux, uy, 4.4, 0xE614181D);
            emitEdgeArrow(buf, ex, ey, ux, uy, 3.0, fill);
        }
        if (started) tess.draw();
    }

    private static void emitEdgeArrow(BufferBuilder buf, double cx, double cy, double ux, double uy, double r, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int cr = (argb >>> 16) & 0xFF;
        int cg = (argb >>> 8) & 0xFF;
        int cb = argb & 0xFF;
        double tipX = cx + ux * (r * 1.15);
        double tipY = cy + uy * (r * 1.15);
        double baseX = cx - ux * (r * 0.75);
        double baseY = cy - uy * (r * 0.75);
        double px = -uy * (r * 0.78);
        double py = ux * (r * 0.78);
        buf.pos(tipX, tipY, 0).color(cr, cg, cb, a).endVertex();
        buf.pos(baseX + px, baseY + py, 0).color(cr, cg, cb, a).endVertex();
        buf.pos(baseX - px, baseY - py, 0).color(cr, cg, cb, a).endVertex();
    }

    private static void waypointDiamond(BufferBuilder buf, double cx, double cy, double r, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int cr = (argb >>> 16) & 0xFF;
        int cg = (argb >>> 8) & 0xFF;
        int cb = argb & 0xFF;
        buf.pos(cx, cy - r, 0).color(cr, cg, cb, a).endVertex();
        buf.pos(cx - r, cy, 0).color(cr, cg, cb, a).endVertex();
        buf.pos(cx, cy + r, 0).color(cr, cg, cb, a).endVertex();
        buf.pos(cx + r, cy, 0).color(cr, cg, cb, a).endVertex();
    }

    private static void waypointQuad(BufferBuilder buf, int x, int y, int radius, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        buf.pos(x - radius, y + radius, 0).color(r, g, b, a).endVertex();
        buf.pos(x + radius, y + radius, 0).color(r, g, b, a).endVertex();
        buf.pos(x + radius, y - radius, 0).color(r, g, b, a).endVertex();
        buf.pos(x - radius, y - radius, 0).color(r, g, b, a).endVertex();
    }

    private static void clippedQuad(Tessellator tess, BufferBuilder buf, double drawX, double drawY, double drawSize,
        MinimapViewport.Tile tile) {
        double x0 = drawX + tile.x0() * drawSize, x1 = drawX + tile.x1() * drawSize;
        double y0 = drawY + tile.y0() * drawSize, y1 = drawY + tile.y1() * drawSize;
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buf.pos(x0, y1, 0).tex(tile.u0(), tile.v1()).endVertex();
        buf.pos(x1, y1, 0).tex(tile.u1(), tile.v1()).endVertex();
        buf.pos(x1, y0, 0).tex(tile.u1(), tile.v0()).endVertex();
        buf.pos(x0, y0, 0).tex(tile.u0(), tile.v0()).endVertex();
        tess.draw();
    }

    private static void rect(Tessellator tess, BufferBuilder buf, int x0, int y0, int x1, int y1, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        buf.pos(x0, y1, 0).color(r, g, b, a).endVertex();
        buf.pos(x1, y1, 0).color(r, g, b, a).endVertex();
        buf.pos(x1, y0, 0).color(r, g, b, a).endVertex();
        buf.pos(x0, y0, 0).color(r, g, b, a).endVertex();
        tess.draw();
    }

    static void arrow(Tessellator tess, BufferBuilder buf, double x, double y, float yaw, Facing facing, double size) {
        MinimapViewport.Heading heading = MinimapViewport.heading(yaw, facing, Projection.sin());
        arrowDirected(tess, buf, x, y, heading.dx(), heading.dy(), size);
    }

    static void arrowDirected(Tessellator tess, BufferBuilder buf, double x, double y, double dx, double dy,
        double size) {
        buf.begin(GL11.GL_TRIANGLES, DefaultVertexFormats.POSITION_COLOR);
        arrowLayer(buf, x, y, dx, dy, size + 1.6, 0xE0101418);
        arrowLayer(buf, x, y, dx, dy, size, 0xFFFFFFFF);
        arrowLayer(buf, x, y, dx, dy, size * 0.55, 0xFF3FA9F5);
        tess.draw();
    }

    private static void arrowLayer(BufferBuilder buf, double x, double y, double dx, double dy, double size, int argb) {
        double tipX = x + dx * size, tipY = y + dy * size;
        double tailX = x - dx * size * 0.75, tailY = y - dy * size * 0.75;
        double wingX = -dy * size * 0.7, wingY = dx * size * 0.7;
        double notchX = x - dx * size * 0.35, notchY = y - dy * size * 0.35;
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        buf.pos(tipX, tipY, 0).color(r, g, b, a).endVertex();
        buf.pos(tailX - wingX, tailY - wingY, 0).color(r, g, b, a).endVertex();
        buf.pos(notchX, notchY, 0).color(r, g, b, a).endVertex();
        buf.pos(tipX, tipY, 0).color(r, g, b, a).endVertex();
        buf.pos(notchX, notchY, 0).color(r, g, b, a).endVertex();
        buf.pos(tailX + wingX, tailY + wingY, 0).color(r, g, b, a).endVertex();
    }
}
