package dev.diorama.gtnh.client;

import java.util.BitSet;

import org.jspecify.annotations.Nullable;

import dev.diorama.Facing;
import dev.diorama.Projection;
import dev.diorama.bake.TileBaker;
import dev.diorama.bake.TileImage;
import dev.diorama.bake.TileKey;

/** Projects world changes onto the canonical 32px patches of a surface tile in the active facing and pitch. */
final class DirtyTerrainTiles {

    private static final int LAST_Y = 255;
    private static final int LIGHT_REACH = 15;
    private static final int AROUND = Math.max(LIGHT_REACH, TileBaker.SKY_REACH);
    private static final int EAST = Math.max(AROUND, TileBaker.SHADOW_REACH_X);
    private static final int NORTH = Math.max(AROUND, TileBaker.SHADOW_REACH_Z);
    private static final int DOWN = Math.max(AROUND, TileBaker.SHADOW_REACH_Y);
    private static final double OUTLINE_HALO = 1.0 / Projection.PIXELS_PER_UNIT;
    private static final double PATCH_UNITS = (double) TileImage.BLOCK / Projection.PIXELS_PER_UNIT;
    private static final int PATCHES_PER_ROW = Projection.TILE_PIXELS / TileImage.BLOCK;

    private DirtyTerrainTiles() {}

    static BitSet block(TileKey tile, int x, int y, int z) {
        return project(tile, x, y, z, x, y, z);
    }

    static BitSet section(TileKey tile, int chunkX, int sectionY, int chunkZ) {
        long x = (long) chunkX * 16, y = (long) sectionY * 16, z = (long) chunkZ * 16;
        return project(tile, x, y, z, x + 15, y + 15, z + 15);
    }

    static BitSet chunk(TileKey tile, int chunkX, int chunkZ) {
        long x = (long) chunkX * 16, z = (long) chunkZ * 16;
        return project(tile, x, 0, z, x + 15, LAST_Y, z + 15);
    }

    /** Inclusive world block box; transformed into active turned space. */
    static BitSet range(TileKey tile, int x0, int y0, int z0, int x1, int y1, int z1) {
        return project(tile, x0, y0, z0, x1, y1, z1);
    }

    /** Inclusive surface tile bounds {tu0, tv0, tu1, tv1} affected by a world block box, or null if none. */
    static int @Nullable [] tileBounds(int wx0, int y0, int wz0, int wx1, int y1, int wz1) {
        if (wx0 > wx1 || y0 > y1 || wz0 > wz1 || y1 < 0 || y0 > LAST_Y) return null;

        Facing facing = Projection.facing();
        int txA = facing.blockX(wx0, wz0), tzA = facing.blockZ(wx0, wz0);
        int txB = facing.blockX(wx1, wz1), tzB = facing.blockZ(wx1, wz1);
        long x0 = Math.min(txA, txB), x1 = Math.max(txA, txB);
        long z0 = Math.min(tzA, tzB), z1 = Math.max(tzA, tzB);

        double sin = Projection.sin();
        double cos = Projection.cos();
        double top = Math.min(y1, LAST_Y) + 2 + LIGHT_REACH;
        double bottom = Math.max(y0, 0) - 1 - DOWN;
        double u0 = x0 - 1 - AROUND - OUTLINE_HALO;
        double u1 = x1 + 2 + EAST + OUTLINE_HALO;
        double v0 = (z0 - 1 - NORTH) * sin - top * cos - OUTLINE_HALO;
        double v1 = (z1 + 2 + AROUND) * sin - bottom * cos + OUTLINE_HALO;

        double units = Projection.TILE_UNITS;
        int tu0 = (int) Math.floor(u0 / units);
        int tu1 = (int) Math.floor(u1 / units);
        int tv0 = (int) Math.floor(v0 / units);
        int tv1 = (int) Math.floor(v1 / units);
        return tu0 <= tu1 && tv0 <= tv1 ? new int[] { tu0, tv0, tu1, tv1 } : null;
    }

    private static BitSet project(TileKey tile, long wx0, long y0, long wz0, long wx1, long y1, long wz1) {
        BitSet mask = new BitSet();
        if (tile.isCave() || tile.lod() != 0 || wx0 > wx1 || y0 > y1 || wz0 > wz1 || y1 < 0 || y0 > LAST_Y) return mask;

        Facing facing = Projection.facing();
        int txA = facing.blockX((int) wx0, (int) wz0), tzA = facing.blockZ((int) wx0, (int) wz0);
        int txB = facing.blockX((int) wx1, (int) wz1), tzB = facing.blockZ((int) wx1, (int) wz1);
        long x0 = Math.min(txA, txB), x1 = Math.max(txA, txB);
        long z0 = Math.min(tzA, tzB), z1 = Math.max(tzA, tzB);

        double sin = Projection.sin();
        double cos = Projection.cos();
        double top = Math.min(y1, LAST_Y) + 2 + LIGHT_REACH;
        double bottom = Math.max(y0, 0) - 1 - DOWN;
        double u0 = x0 - 1 - AROUND - OUTLINE_HALO;
        double u1 = x1 + 2 + EAST + OUTLINE_HALO;
        double v0 = (z0 - 1 - NORTH) * sin - top * cos - OUTLINE_HALO;
        double v1 = (z1 + 2 + AROUND) * sin - bottom * cos + OUTLINE_HALO;

        int col0 = firstPatch(u0, tile.minU()), col1 = lastPatch(u1, tile.minU());
        int row0 = firstPatch(v0, tile.minV()), row1 = lastPatch(v1, tile.minV());
        if (col0 > col1 || row0 > row1) return mask;
        for (int row = row0; row <= row1; row++) {
            mask.set(row * PATCHES_PER_ROW + col0, row * PATCHES_PER_ROW + col1 + 1);
        }
        return mask;
    }

    private static int firstPatch(double min, double origin) {
        return Math.max(0, (int) Math.floor((min - origin) / PATCH_UNITS));
    }

    private static int lastPatch(double max, double origin) {
        return Math.min(PATCHES_PER_ROW - 1, (int) Math.floor((max - origin) / PATCH_UNITS));
    }
}
