package dev.diorama.gtnh.capture;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import dev.diorama.bake.TintBlend;
import dev.diorama.data.ChunkSnapshot;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Client-thread biome capture with off-thread lazy tint blending.
 * Only detached numeric biome IDs and pre-resolved RGB triples cross into bake threads.
 */
public final class TintCapture {

    private TintCapture() {}

    public interface Source {

        boolean onThread();

        boolean current();

        Object session();

        /** Borrow already loaded biome columns; never load or request a neighbour. */
        int @Nullable [] biomes(int chunkX, int chunkZ);

        /** Borrow grass, foliage and water RGB (alpha ignored), or null while unavailable. */
        int @Nullable [] colors(int biomeId, int x, int y, int z);

        /**
         * Optional fast-path: ensures a biome ID's RGB triple is cached on the main thread
         * and returns a thread-safe lookup function for off-thread lazy blending.
         */
        default @Nullable IntFunction<int @Nullable []> threadSafePalette() {
            return null;
        }

        /** Called strictly on the main thread for each distinct biome ID seen in a captured halo. */
        default boolean ensureCached(int biomeId, int sampleX, int sampleY, int sampleZ) {
            return true;
        }

        /** True when this biome's grass/foliage colour varies spatially with (x, z). */
        default boolean isCoordinateDependent(int biomeId) {
            return false;
        }
    }

    public static int[] biomes(byte[] raw) {
        if (raw.length != 256) throw new IllegalArgumentException("Expected 256 biome columns");
        int[] out = new int[256];
        for (int i = 0; i < 256; i++) {
            int id = raw[i] & 255;
            out[i] = id == 255 ? -1 : id;
        }
        return out;
    }

    public static int[] biomes(short[] raw) {
        if (raw.length != 256) throw new IllegalArgumentException("Expected 256 biome columns");
        int[] out = new int[256];
        for (int i = 0; i < 256; i++) {
            int id = raw[i] & 65535;
            out[i] = id == 65535 ? -1 : id;
        }
        return out;
    }

    /**
     * Captures the biome halo on the main thread and returns a thread-safe lazy Supplier that runs
     * TintBlend on a bake thread. Zero World/Biome references escape into the returned supplier.
     * Coordinate-dependent biomes (Swamp, modded noise biomes) are sampled on a 4x4 grid on the main thread.
     */
    public static @Nullable Supplier<ChunkSnapshot.Tints> prepareLazy(Source source, Object token,
        int cx, int cz, int[] surface, int radius) {
        Objects.requireNonNull(source, "source");
        if (!source.onThread()) throw new IllegalStateException("Tint capture requires the source thread");
        Objects.requireNonNull(token, "token");
        if (!valid(source, token)) return null;
        IntFunction<int @Nullable []> palette = source.threadSafePalette();
        if (palette == null) {
            ChunkSnapshot.Tints eager = prepare(source, token, cx, cz, surface, radius);
            return eager == null ? null : () -> eager;
        }
        if (radius < 0 || radius > 7) throw new IllegalArgumentException("Tint radius outside 0..7");
        int ox = origin(cx, radius), oz = origin(cz, radius);
        int size = 16 + radius * 2;
        int[] grid = new int[size * size];
        Arrays.fill(grid, -1);

        int[] center = source.biomes(cx, cz);
        if (!valid(source, token) || center == null) return null;
        checkBiomes(center);
        for (int id : center) if (id < 0) return null;

        int repY = 64;
        for (int y : surface) {
            if (y >= 0 && y <= 255) {
                repY = y;
                break;
            }
        }

        // Populate halo biome grid and register each distinct biome ID strictly on the main thread.
        int firstId = center[0];
        boolean uniform = true;
        boolean hasCoordDependent = false;
        int lastSeenId = -2;
        for (int zc = (oz - radius) >> 4; zc <= (oz + 15 + radius) >> 4; zc++) {
            for (int xc = (ox - radius) >> 4; xc <= (ox + 15 + radius) >> 4; xc++) {
                int[] ids = (xc == cx && zc == cz) ? center : source.biomes(xc, zc);
                if (ids == null) {
                    uniform = false;
                    continue;
                }
                if (xc != cx || zc != cz) checkBiomes(ids);
                int gx0 = Math.max(0, (xc << 4) - (ox - radius));
                int gx1 = Math.min(size - 1, (xc << 4) + 15 - (ox - radius));
                int gz0 = Math.max(0, (zc << 4) - (oz - radius));
                int gz1 = Math.min(size - 1, (zc << 4) + 15 - (oz - radius));
                for (int gz = gz0; gz <= gz1; gz++) {
                    int wz = oz - radius + gz;
                    int lzOff = (wz & 15) << 4;
                    int rowOff = gz * size;
                    for (int gx = gx0; gx <= gx1; gx++) {
                        int wx = ox - radius + gx;
                        int id = ids[lzOff | (wx & 15)];
                        grid[rowOff + gx] = id;
                        if (id != firstId) uniform = false;
                        if (id >= 0 && id != lastSeenId) {
                            if (!source.ensureCached(id, wx, repY, wz)) return null;
                            if (source.isCoordinateDependent(id)) {
                                hasCoordDependent = true;
                                uniform = false;
                            }
                            lastSeenId = id;
                        }
                    }
                }
            }
        }
        if (!valid(source, token)) return null;

        if (!hasCoordDependent && uniform && firstId >= 0) {
            int[] rgb = palette.apply(firstId);
            if (rgb != null && rgb.length == 3) {
                final int grassRgb = rgb[0];
                final int foliageRgb = rgb[1];
                final int waterRgb = rgb[2];
                return () -> {
                    int[] grass = new int[256];
                    int[] foliage = new int[256];
                    int[] water = new int[256];
                    Arrays.fill(grass, grassRgb);
                    Arrays.fill(foliage, foliageRgb);
                    Arrays.fill(water, waterRgb);
                    return ChunkSnapshot.Tints.owned(grass, foliage, foliage, water);
                };
            }
        }

        Long2ObjectOpenHashMap<int[]> spatialSamples = null;
        if (hasCoordDependent) {
            spatialSamples = new Long2ObjectOpenHashMap<>(32);
            for (int gz = 0; gz < size; gz++) {
                int rowOff = gz * size;
                int wz = oz - radius + gz;
                for (int gx = 0; gx < size; gx++) {
                    int id = grid[rowOff + gx];
                    if (id < 0 || !source.isCoordinateDependent(id)) continue;
                    long skey = spatialKey(id, gx >> 2, gz >> 2);
                    if (spatialSamples.containsKey(skey)) continue;
                    if (!valid(source, token)) return null;
                    int wx = ox - radius + gx;
                    int[] rgb = source.colors(id, wx, repY, wz);
                    if (!valid(source, token) || rgb == null) return null;
                    spatialSamples.put(skey, rgb);
                }
            }
        }

        final Long2ObjectOpenHashMap<int[]> detachedSpatial = spatialSamples;
        return () -> blendFromGrid(cx, cz, ox, oz, radius, size, grid, palette, detachedSpatial);
    }

    private static long spatialKey(int biomeId, int cellX4, int cellZ4) {
        return ((long) biomeId << 16) | ((long) (cellZ4 & 0xFF) << 8) | (cellX4 & 0xFF);
    }

    private static ChunkSnapshot.Tints blendFromGrid(int cx, int cz, int ox, int oz, int radius, int size,
        int[] grid, IntFunction<int @Nullable []> palette, @Nullable Long2ObjectOpenHashMap<int[]> spatialSamples) {
        int[][] rgb = TintBlend.blend(
            cx, cz, radius, 3,
            new GridPrepared(grid, palette, spatialSamples, ox, oz, radius, size));
        return ChunkSnapshot.Tints.owned(rgb[0], rgb[1], rgb[1], rgb[2]);
    }

    /** Eager fallback when a Source does not provide a thread-safe palette. */
    public static ChunkSnapshot.@Nullable Tints prepare(Source source, Object token, int cx, int cz, int[] surface,
        int radius) {
        Objects.requireNonNull(source, "source");
        if (!source.onThread()) throw new IllegalStateException("Tint capture requires the source thread");
        Objects.requireNonNull(token, "token");
        if (!valid(source, token)) return null;
        int[] heights = surface.clone();
        if (heights.length != 256) throw new IllegalArgumentException("Expected 256 surface columns");
        for (int i = 0; i < 256; i++) {
            int y = heights[i];
            if (y == Integer.MIN_VALUE) heights[i] = 0;
            else if (y < 0 || y > 255) throw new IllegalArgumentException("Surface outside 0..255");
        }
        if (radius < 0 || radius > 7) throw new IllegalArgumentException("Tint radius outside 0..7");
        int ox = origin(cx, radius), oz = origin(cz, radius);
        int size = 16 + radius * 2;
        int[] grid = new int[size * size];
        Arrays.fill(grid, -1);
        if (!valid(source, token)) return null;
        int[] borrowed = source.biomes(cx, cz);
        int[] center = borrowed == null ? null : borrowed.clone();
        if (!valid(source, token)) return null;
        if (center == null) return null;
        checkBiomes(center);
        for (int id : center) if (id < 0) return null;
        for (int zc = (oz - radius) >> 4; zc <= (oz + 15 + radius) >> 4; zc++) {
            for (int xc = (ox - radius) >> 4; xc <= (ox + 15 + radius) >> 4; xc++) {
                int[] ids = center;
                if (xc != cx || zc != cz) {
                    if (!valid(source, token)) return null;
                    borrowed = source.biomes(xc, zc);
                    ids = borrowed == null ? null : borrowed.clone();
                    if (!valid(source, token)) return null;
                    if (ids == null) continue;
                    checkBiomes(ids);
                }
                for (int gz = 0; gz < size; gz++) for (int gx = 0; gx < size; gx++) {
                    int x = ox - radius + gx, z = oz - radius + gz;
                    if ((x >> 4) == xc && (z >> 4) == zc) grid[gz * size + gx] = ids[((z & 15) << 4) | (x & 15)];
                }
            }
        }
        Map<Long, int[]> samples = new HashMap<>();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int y = heights[z * 16 + x];
            for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) {
                int cell = (z + dz + radius) * size + x + dx + radius;
                if (grid[cell] < 0) continue;
                long key = key(y, cell);
                if (samples.containsKey(key)) continue;
                if (!valid(source, token)) return null;
                borrowed = source.colors(grid[cell], ox + x + dx, y, oz + z + dz);
                int[] rgb = borrowed == null ? null : borrowed.clone();
                if (!valid(source, token)) return null;
                if (rgb == null) return null;
                if (rgb.length != 3) throw new IllegalArgumentException("Expected three tint channels");
                samples.put(key, rgb);
            }
        }
        int[][] rgb = TintBlend.blend(cx, cz, radius, 3, new Prepared(heights, samples, ox, oz, radius));
        if (!valid(source, token)) return null;
        return ChunkSnapshot.Tints.owned(rgb[0], rgb[1], rgb[1], rgb[2]);
    }

    private static boolean valid(Source source, Object token) {
        return source.current() && source.session() == token;
    }

    private static int origin(int chunk, int radius) {
        long origin = (long) chunk * 16;
        if (origin - radius < Integer.MIN_VALUE || origin + 15 + radius > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Tint halo outside integer coordinates");
        return (int) origin;
    }

    private static void checkBiomes(int[] ids) {
        if (ids.length != 256) throw new IllegalArgumentException("Expected 256 biome columns");
        for (int id : ids) if (id < -1 || id > 65534) throw new IllegalArgumentException("Biome outside -1..65534");
    }

    private static long key(int y, int cell) {
        return ((long) y << 32) | (cell & 0xffffffffL);
    }

    private static final class GridPrepared implements TintBlend.Source {

        private final int[] grid;
        private final IntFunction<int @Nullable []> palette;
        private final @Nullable Long2ObjectOpenHashMap<int[]> spatialSamples;
        private final int ox, oz, radius, size;

        private GridPrepared(int[] grid, IntFunction<int @Nullable []> palette,
            @Nullable Long2ObjectOpenHashMap<int[]> spatialSamples, int ox, int oz, int radius, int size) {
            this.grid = grid;
            this.palette = palette;
            this.spatialSamples = spatialSamples;
            this.ox = ox;
            this.oz = oz;
            this.radius = radius;
            this.size = size;
        }

        @Override
        public int surface(int x, int z) {
            return 64;
        }

        @Override
        public boolean sample(int x, int y, int z, int[][] out, int cell) {
            int gx = x - ox + radius;
            int gz = z - oz + radius;
            int biomeId = grid[gz * size + gx];
            if (biomeId < 0) return false;
            int[] rgb = palette.apply(biomeId);
            if (rgb == null && spatialSamples != null) {
                rgb = spatialSamples.get(spatialKey(biomeId, gx >> 2, gz >> 2));
            }
            if (rgb == null) return false;
            out[0][cell] = rgb[0];
            out[1][cell] = rgb[1];
            out[2][cell] = rgb[2];
            return true;
        }

        @Override
        public void fallback(int x, int y, int z, int[] out) {
            out[0] = 0x79C05A;
            out[1] = 0x59AE30;
            out[2] = 0xFFFFFF;
        }
    }

    private static final class Prepared implements TintBlend.Source {

        private final int[] surface;
        private final Map<Long, int[]> samples;
        private final int ox, oz, radius, size;

        private Prepared(int[] surface, Map<Long, int[]> samples, int ox, int oz, int radius) {
            this.surface = surface;
            this.samples = samples;
            this.ox = ox;
            this.oz = oz;
            this.radius = radius;
            this.size = 16 + radius * 2;
        }

        @Override
        public int surface(int x, int z) {
            return surface[z * 16 + x];
        }

        @Override
        public boolean sample(int x, int y, int z, int[][] out, int cell) {
            int[] rgb = samples.get(key(y, (z - oz + radius) * size + x - ox + radius));
            if (rgb == null) return false;
            for (int channel = 0; channel < 3; channel++) out[channel][cell] = rgb[channel];
            return true;
        }

        @Override
        public void fallback(int x, int y, int z, int[] out) {
            throw new IllegalStateException("Known centre must be sampled");
        }
    }
}
