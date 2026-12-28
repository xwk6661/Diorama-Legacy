package dev.diorama.gtnh.capture;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

import dev.diorama.Facing;
import dev.diorama.MapStyle;
import dev.diorama.Projection;
import dev.diorama.bake.ChunkSource;
import dev.diorama.bake.PreparedBlockLooks;
import dev.diorama.bake.TileBaker;
import dev.diorama.bake.TileImage;
import dev.diorama.bake.TileKey;
import dev.diorama.bake.TurnedSource;
import dev.diorama.bake.VoxelReader;
import dev.diorama.data.ChunkSnapshot;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/** Detached numeric tile bake work supporting arbitrary loaded chunks, MapStyle, 4-way Facing, and Nether roof. */
public final class TerrainPreview {

    private static final int WORLD_TOP = 256;
    private static final int MAX_CAVE_LAYER = WORLD_TOP + 4;

    private TerrainPreview() {}

    public static Work prepare(PreparedBlockLooks looks, Object token, TileKey key,
        Long2ObjectMap<ChunkSnapshot> snapshots, MapStyle style, Facing facing) {
        return prepare(looks, token, key, snapshots, style, facing, ChunkSource.NO_ROOF);
    }

    public static Work prepare(PreparedBlockLooks looks, Object token, TileKey key,
        Long2ObjectMap<ChunkSnapshot> snapshots, MapStyle style, Facing facing, int roof) {
        Long2ObjectOpenHashMap<ChunkSnapshot> copy = new Long2ObjectOpenHashMap<>(snapshots.size());
        int highest = Integer.MIN_VALUE;
        for (ChunkSnapshot snapshot : snapshots.values()) {
            if (snapshot == null) continue;
            if (snapshot.lookDomain() != looks || snapshot.airId() != looks.airId()) continue;
            copy.put(snapshot.key(), snapshot);
            if (snapshot.maxY > highest) highest = snapshot.maxY;
        }
        return new Work(looks, token, key, copy, highest, style, facing, roof);
    }

    /** Zero-copy entry point adopting an already-filtered detached map from TerrainWindow. */
    public static Work prepareOwned(PreparedBlockLooks looks, Object token, TileKey key,
        Long2ObjectOpenHashMap<ChunkSnapshot> ownedSnapshots, int highestY, MapStyle style, Facing facing, int roof) {
        return new Work(looks, token, key, ownedSnapshots, highestY, style, facing, roof);
    }

    public static boolean supported() {
        return !TileBaker.fast();
    }

    public static int caveCeiling(TileKey key) {
        if (key.layer() <= 0 || key.layer() > MAX_CAVE_LAYER)
            throw new IllegalArgumentException("Expected a cave cut in 1.." + MAX_CAVE_LAYER);
        return Math.min(key.layer(), WORLD_TOP);
    }

    private static void checkKey(TileKey key) {
        Objects.requireNonNull(key, "key");
        if (key.lod() != 0) throw new IllegalArgumentException("Preview requires LOD0");
        if (key.isCave()) caveCeiling(key);
        for (int tile : new int[] { key.tileU(), key.tileV() }) {
            long origin = (long) tile * Projection.TILE_PIXELS;
            if (origin < (long) Integer.MIN_VALUE + Projection.TILE_PIXELS
                || origin + 2L * Projection.TILE_PIXELS > Integer.MAX_VALUE)
                throw new IllegalArgumentException("Preview raster coordinate overflow");
        }
    }

    /** Only detached snapshots and append-only published numeric looks cross into bake(). */
    public static final class Work implements VoxelReader.Inputs {

        private final PreparedBlockLooks looks;
        private final Object token;
        private final TileKey key;
        private final Long2ObjectOpenHashMap<ChunkSnapshot> chunks;
        private final MapStyle style;
        private final Facing facing;
        private final int top;
        private final int roof;
        private final float[] sunTint;
        private final float[] shadowTint;
        private volatile boolean current = true;

        private Work(PreparedBlockLooks looks, Object token, TileKey key,
            Long2ObjectOpenHashMap<ChunkSnapshot> ownedChunks, int highest, MapStyle style, Facing facing, int roof) {
            this.looks = Objects.requireNonNull(looks, "looks");
            this.token = Objects.requireNonNull(token, "token");
            if (looks.session() != token) throw new IllegalArgumentException("Preview token does not own looks");
            checkKey(key);
            this.key = key;
            this.style = Objects.requireNonNull(style, "style");
            this.facing = Objects.requireNonNull(facing, "facing");
            this.roof = roof;
            this.sunTint = style.sunTint().clone();
            this.shadowTint = style.shadowTint().clone();
            this.chunks = Objects.requireNonNull(ownedChunks, "ownedChunks");
            if (this.chunks.isEmpty()) throw new IllegalArgumentException("Preview requires at least one ready snapshot");
            this.top = key.isCave() ? caveCeiling(key) : highest == Integer.MIN_VALUE ? 0 : highest + 1;
            if (!this.stillCurrent()) throw new IllegalStateException("Preview style changed during preparation");
        }

        public TileKey key() {
            return this.key;
        }

        public Object token() {
            return this.token;
        }

        public PreparedBlockLooks looks() {
            return this.looks;
        }

        public int snapshotCount() {
            return this.chunks.size();
        }

        public boolean stillCurrent() {
            if (!this.current) return false;
            if (!supported() || MapStyle.get() != this.style || Projection.facing() != this.facing
                || !Arrays.equals(this.sunTint, this.style.sunTint())
                || !Arrays.equals(this.shadowTint, this.style.shadowTint())) {
                this.current = false;
                return false;
            }
            return true;
        }

        public TileImage bake() {
            return this.bake(null);
        }

        public record DetailOutput(int @Nullable [] pixels, byte @Nullable [] blockLight) {}

        public DetailOutput bakeDetailWithLight(int @Nullable [] history, byte @Nullable [] historyLight) {
            if (history != null) checkRaster(history);
            TileImage image = this.bake();
            int[] fresh = Objects.requireNonNull(image.mips(), "full tile")[0];
            byte[] light = mergeFullLight(historyLight, image.blockLight());
            if (history == null || this.top != this.minY()) {
                return new DetailOutput(PreviewTileStore.retain(history, fresh), light);
            }
            int[] merged = history.clone();
            this.mergeDetail(merged, fresh, 0, 0, Projection.TILE_PIXELS);
            return new DetailOutput(merged, light);
        }

        public DetailOutput bakeDetailPatchesWithLight(int[] history, byte @Nullable [] historyLight, BitSet patches) {
            if (this.key.isCave()) throw new IllegalArgumentException("Cave previews require a full tile refresh");
            checkRaster(history);
            int perRow = Projection.TILE_PIXELS / TileImage.BLOCK;
            if (patches.isEmpty() || patches.length() > perRow * perRow)
                throw new IllegalArgumentException("Expected nonempty preview patch mask within the tile");
            TileImage image = this.bake(patches);
            int[] merged = history.clone();
            byte[] light = historyLight != null ? historyLight.clone() : null;
            int lightEdge = dev.diorama.bake.BlockLight.EDGE;
            int patchLightEdge = TileImage.BLOCK / dev.diorama.bake.BlockLight.SCALE;
            for (TileImage.Patch patch : image.patches()) {
                this.mergeDetail(
                    merged,
                    patch.mips()[0],
                    patch.blockX() * TileImage.BLOCK,
                    patch.blockY() * TileImage.BLOCK,
                    TileImage.BLOCK);
                byte[] pl = patch.blockLight();
                if (pl != null && pl.length == patchLightEdge * patchLightEdge) {
                    if (light == null) light = new byte[lightEdge * lightEdge];
                    int lx0 = patch.blockX() * patchLightEdge;
                    int ly0 = patch.blockY() * patchLightEdge;
                    for (int ly = 0; ly < patchLightEdge; ly++) {
                        System.arraycopy(pl, ly * patchLightEdge, light, (ly0 + ly) * lightEdge + lx0, patchLightEdge);
                    }
                }
            }
            return new DetailOutput(merged, light);
        }

        private static byte @Nullable [] mergeFullLight(byte @Nullable [] saved, byte @Nullable [] fresh) {
            if (fresh == null) return saved;
            if (saved == null) return fresh;
            return fresh;
        }

        public int @Nullable [] bakeDetail(int @Nullable [] history) {
            return bakeDetailWithLight(history, null).pixels();
        }

        public int[] bakeDetailPatches(int[] history, BitSet patches) {
            return Objects.requireNonNull(bakeDetailPatchesWithLight(history, null, patches).pixels());
        }

        private TileImage bake(@Nullable BitSet patches) {
            if (!this.stillCurrent()) throw new IllegalStateException("Stale preview projection/style");
            VoxelReader.Inputs source = this.facing == Facing.NORTH ? this : new TurnedSource(this, this.facing);
            TileImage image = TileBaker.bake(this.key, source, this.looks, patches, false);
            if (!this.stillCurrent()) throw new IllegalStateException("Preview projection/style changed while baking");
            return image;
        }

        private static void checkRaster(int[] history) {
            if (history.length != Projection.TILE_PIXELS * Projection.TILE_PIXELS)
                throw new IllegalArgumentException("Expected full preview history raster");
        }

        private void mergeDetail(int[] merged, int[] fresh, int x0, int y0, int edge) {
            for (int y = 0; y < edge; y++) {
                int dst = (y0 + y) * Projection.TILE_PIXELS + x0;
                for (int x = 0; x < edge; x++) {
                    int pixel = fresh[y * edge + x];
                    if ((pixel >>> 24) != 0 || ((merged[dst + x] >>> 24) != 0 && this.knownEmpty(x0 + x, y0 + y)))
                        merged[dst + x] = pixel;
                }
            }
        }

        private boolean knownEmpty(int x, int y) {
            if (this.top != this.minY()) return false;
            double step = 1.0 / Projection.PIXELS_PER_UNIT;
            int cx = (int) Math.floor(this.key.minU() + x * step) >> 4;
            double v = this.key.minV() + y * step;
            double invSin = 1.0 / Math.sin(Math.toRadians(this.style.pitchDegrees()));
            int north = (int) Math.floor(v * invSin) >> 4;
            int south = (int) Math.floor((v + step) * invSin) >> 4;
            int wcxN = this.facing.worldBlockX(cx, north), wczN = this.facing.worldBlockZ(cx, north);
            int wcxS = this.facing.worldBlockX(cx, south), wczS = this.facing.worldBlockZ(cx, south);
            return this.chunk(wcxN, wczN) != null && (north == south || this.chunk(wcxS, wczS) != null);
        }

        @Override
        public int airId() {
            return this.looks.airId();
        }

        @Override
        public Object lookDomain() {
            return this.looks;
        }

        @Override
        public @Nullable ChunkSnapshot chunk(int chunkX, int chunkZ) {
            return this.chunks.get(ChunkSnapshot.key(chunkX, chunkZ));
        }

        @Override
        public int minY() {
            return 0;
        }

        @Override
        public int maxY() {
            return WORLD_TOP;
        }

        @Override
        public int topY() {
            return this.top;
        }

        @Override
        public int roof() {
            return this.roof;
        }

        @Override
        public boolean isSeen(int x, int y, int z) {
            return true;
        }
    }
}
