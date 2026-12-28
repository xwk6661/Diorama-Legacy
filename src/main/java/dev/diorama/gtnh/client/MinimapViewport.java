package dev.diorama.gtnh.client;

import java.util.ArrayList;
import java.util.List;

import dev.diorama.Facing;
import dev.diorama.Projection;
import dev.diorama.bake.TileKey;

/** Projected tile viewport for the minimap with arbitrary zoom span, facing and corner placement. */
final class MinimapViewport {

    static final int MARGIN = 6;
    private static final double TILE_UNITS = Projection.TILE_UNITS;
    private final List<Tile> tiles;
    private final double centerU, centerV;
    private final double span;

    MinimapViewport(double u, double v, int layer, double span) {
        this.centerU = u;
        this.centerV = v;
        this.span = Math.max(8.0, span);
        List<Axis> columns = axis(u, this.span), rows = axis(v, this.span);
        List<Tile> visible = new ArrayList<>(columns.size() * rows.size());
        for (Axis row : rows) {
            for (Axis column : columns) {
                visible.add(
                    new Tile(
                        new TileKey(layer, column.index(), row.index()),
                        column.start(),
                        row.start(),
                        column.end(),
                        row.end(),
                        column.uvStart(),
                        row.uvStart(),
                        column.uvEnd(),
                        row.uvEnd()));
            }
        }
        tiles = List.copyOf(visible);
    }

    List<Tile> tiles() {
        return tiles;
    }

    double span() {
        return span;
    }

    double normalizedX(double u) {
        return .5 + (u - centerU) / span;
    }

    double normalizedY(double v) {
        return .5 + (v - centerV) / span;
    }

    static int caveLayer(int feetY, int previous) {
        int wanted = Math.floorDiv(feetY + 7, 4) * 4;
        return previous == TileKey.SURFACE || wanted < previous || previous <= feetY + 2 ? wanted : previous;
    }

    private static List<Axis> axis(double center, double span) {
        double half = span / 2.0;
        if (!Double.isFinite(center) || !Double.isFinite(half)) {
            throw new IllegalArgumentException("Minimap viewport outside projected tile grid");
        }
        double min = center - half;
        double max = center + half;
        int first = (int) Math.floor(min / TILE_UNITS);
        int last = (int) Math.floor((max - 1e-9) / TILE_UNITS);
        List<Axis> out = new ArrayList<>(Math.max(1, last - first + 1));
        for (int idx = first; idx <= last; idx++) {
            double tileStart = idx * TILE_UNITS;
            double tileEnd = tileStart + TILE_UNITS;
            double segStart = Math.max(min, tileStart);
            double segEnd = Math.min(max, tileEnd);
            if (segEnd <= segStart) continue;
            out.add(
                new Axis(
                    idx,
                    (segStart - min) / span,
                    (segEnd - min) / span,
                    (segStart - tileStart) / TILE_UNITS,
                    (segEnd - tileStart) / TILE_UNITS));
        }
        return out;
    }

    static Bounds fit(int width, int height, int preferredSize, MinimapOptions.Corner corner, int textHeight) {
        if (width <= 2 * MARGIN || height <= 2 * MARGIN + textHeight) return new Bounds(0, 0, 0);
        int size = Math.min(preferredSize, Math.min(width - 2 * MARGIN, height - 2 * MARGIN - textHeight));
        if (size <= 0) return new Bounds(0, 0, 0);
        int x = (corner == MinimapOptions.Corner.TOP_LEFT || corner == MinimapOptions.Corner.BOTTOM_LEFT)
            ? MARGIN
            : width - MARGIN - size;
        int y = (corner == MinimapOptions.Corner.TOP_LEFT || corner == MinimapOptions.Corner.TOP_RIGHT)
            ? MARGIN
            : height - MARGIN - size - textHeight;
        return new Bounds(x, y, size);
    }

    /** Player heading arrow in active facing's turned space. */
    static Heading heading(float yaw) {
        return heading(yaw, Projection.facing(), Projection.sin());
    }

    static Heading heading(float yaw, Facing facing, double sinPitch) {
        double radians = Math.toRadians(yaw - 90 * facing.turns);
        double dx = -Math.sin(radians);
        double dy = Math.cos(radians) * sinPitch;
        double length = Math.sqrt(dx * dx + dy * dy);
        if (length < 1e-6) return new Heading(0, -1);
        return new Heading(dx / length, dy / length);
    }

    /** Rotation angle in degrees so player heading points straight up when lockNorth is false. */
    static float mapRotationDegrees(float yaw, Facing facing) {
        Heading h = heading(yaw, facing, Projection.sin());
        // Screen up is (0, -1). Rotate (h.dx, h.dy) to (0, -1).
        double angleRad = Math.atan2(h.dx(), -h.dy());
        return (float) -Math.toDegrees(angleRad);
    }

    static String facingLetter(Facing facing) {
        return switch (facing) {
            case NORTH -> "N";
            case EAST -> "E";
            case SOUTH -> "S";
            case WEST -> "W";
        };
    }

    record Tile(TileKey key, double x0, double y0, double x1, double y1, double u0, double v0, double u1, double v1) {}

    record Bounds(int x, int y, int size) {}

    record Heading(double dx, double dy) {}

    private record Axis(int index, double start, double end, double uvStart, double uvEnd) {}
}
