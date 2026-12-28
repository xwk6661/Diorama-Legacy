package dev.diorama.data;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import dev.diorama.Facing;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;

/**
 * Prepared numeric CPU input, not a capture of a live Minecraft chunk.
 * Uses 4-bit nibble-packed light layers (2048 B or uniform sentinels), zero-copy turned views,
 * and lazy off-thread biome tint blending. No world objects are retained.
 */
public final class ChunkSnapshot {

    public static final int UNKNOWN_LOOK = -1;
    public static final int NETHER_WASTES_FOG = 0x330808;

    /** Zero-allocation sentinel representing a section where every voxel has light 0. */
    public static final byte[] LIGHT_ZERO = new byte[0];
    /** Zero-allocation sentinel representing a section where every voxel has light 15. */
    public static final byte[] LIGHT_FULL = new byte[0];

    public final int chunkX;
    public final int chunkZ;
    public final int minSectionY;
    public final int maxY;
    private final int airId;
    private final Object lookDomain;
    private final int[] @Nullable [] sections;
    private final @Nullable Object[] densePresence;
    private final @Nullable Object[] uniformPresence;
    private final byte[] @Nullable [] blockLight;
    private final byte[] @Nullable [] skyLight;
    private final boolean hasSkyLight;
    private final int[] surface;
    private final int fogRGB;
    private final Facing facing;
    private final @Nullable ChunkSnapshot base;
    private final @Nullable AtomicReferenceArray<ChunkSnapshot> turnedViews;
    private volatile @Nullable Tints tints;
    private @Nullable Supplier<Tints> lazyTints;
    private final @Nullable Int2IntOpenHashMap ownTints;

    private static final int[][] TURNED_COLUMNS = new int[4][];

    static {
        for (Facing facing : Facing.values()) {
            int[] cols = new int[256];
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int wx = facing.worldBlockX(x, z) & 15;
                    int wz = facing.worldBlockZ(x, z) & 15;
                    cols[(z << 4) | x] = (wz << 4) | wx;
                }
            }
            TURNED_COLUMNS[facing.turns] = cols;
        }
    }

    /** Defensive public constructor accepting either unpacked 4096-byte or nibble-packed 2048-byte light layers. */
    public ChunkSnapshot(int chunkX, int chunkZ, int minSectionY, int airId, Object lookDomain,
        int[] @Nullable [] sectionIds, byte[] @Nullable [] blockLight, byte[] @Nullable [] skyLight,
        boolean hasSkyLight, int[] surface, int maxY, int fogRGB, Tints tints) {
        if (airId < 0) throw new IllegalArgumentException("Negative air ID");
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        this.minSectionY = minSectionY;
        this.airId = airId;
        this.lookDomain = Objects.requireNonNull(lookDomain, "lookDomain");
        this.maxY = maxY;
        this.hasSkyLight = hasSkyLight;
        this.surface = copyColumns(surface);
        this.fogRGB = fogRGB & 0xFFFFFF;
        this.tints = new Tints(tints.grass(), tints.foliage(), tints.dryFoliage(), tints.water());
        this.lazyTints = null;
        this.sections = new int[sectionIds.length][];
        this.densePresence = new Object[sectionIds.length];
        this.uniformPresence = new Object[sectionIds.length];
        for (int i = 0; i < sectionIds.length; i++) {
            int[] ids = sectionIds[i];
            if (ids == null) continue;
            if (ids.length != 1 && ids.length != 4096)
                throw new IllegalArgumentException("Section must be uniform or 4096 IDs");
            int[] copy = ids.clone();
            for (int id : copy) if (id < UNKNOWN_LOOK || (copy.length == 1 && id == UNKNOWN_LOOK))
                throw new IllegalArgumentException("Invalid snapshot ID or uniform unknown section");
            this.sections[i] = copy;
            if (copy.length == 1) this.uniformPresence[i] = copy;
            else this.densePresence[i] = copy;
        }
        this.blockLight = packLightCopy(blockLight, sectionIds.length);
        this.skyLight = packLightCopy(skyLight, sectionIds.length);
        this.facing = Facing.NORTH;
        this.base = null;
        this.turnedViews = new AtomicReferenceArray<>(4);
        this.ownTints = null;
    }

    /** Zero-copy internal constructor taking already-owned arrays and optional lazy tint supplier. */
    private ChunkSnapshot(int chunkX, int chunkZ, int minSectionY, int airId, Object lookDomain,
        int[] @Nullable [] sectionIds, byte[] @Nullable [] blockLight, byte[] @Nullable [] skyLight,
        boolean hasSkyLight, int[] surface, int maxY, int fogRGB,
        @Nullable Tints eagerTints, @Nullable Supplier<Tints> lazyTints,
        @Nullable Int2IntOpenHashMap ownTints) {
        if (airId < 0) throw new IllegalArgumentException("Negative air ID");
        if (eagerTints == null && lazyTints == null) throw new IllegalArgumentException("Missing tints");
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        this.minSectionY = minSectionY;
        this.airId = airId;
        this.lookDomain = Objects.requireNonNull(lookDomain, "lookDomain");
        this.maxY = maxY;
        this.hasSkyLight = hasSkyLight;
        this.surface = surface;
        this.fogRGB = fogRGB & 0xFFFFFF;
        this.tints = eagerTints;
        this.lazyTints = lazyTints;
        this.sections = sectionIds;
        this.densePresence = new Object[sectionIds.length];
        this.uniformPresence = new Object[sectionIds.length];
        for (int i = 0; i < sectionIds.length; i++) {
            int[] ids = sectionIds[i];
            if (ids == null) continue;
            if (ids.length == 1) this.uniformPresence[i] = ids;
            else this.densePresence[i] = ids;
        }
        this.blockLight = blockLight;
        this.skyLight = skyLight;
        this.facing = Facing.NORTH;
        this.base = null;
        this.turnedViews = new AtomicReferenceArray<>(4);
        this.ownTints = ownTints;
    }

    /**
     * Constructs a snapshot adopting newly allocated arrays without defensive cloning.
     * Light layers must be null, LIGHT_ZERO, LIGHT_FULL, or 2048-byte nibble arrays.
     */
    public static ChunkSnapshot fromOwned(int chunkX, int chunkZ, int minSectionY, int airId, Object lookDomain,
        int[] @Nullable [] sectionIds, byte[] @Nullable [] blockLight, byte[] @Nullable [] skyLight,
        boolean hasSkyLight, int[] surface, int maxY, int fogRGB,
        @Nullable Tints eagerTints, @Nullable Supplier<Tints> lazyTints) {
        return fromOwned(
            chunkX, chunkZ, minSectionY, airId, lookDomain,
            sectionIds, blockLight, skyLight, hasSkyLight, surface, maxY, fogRGB,
            eagerTints, lazyTints, null);
    }

    public static ChunkSnapshot fromOwned(int chunkX, int chunkZ, int minSectionY, int airId, Object lookDomain,
        int[] @Nullable [] sectionIds, byte[] @Nullable [] blockLight, byte[] @Nullable [] skyLight,
        boolean hasSkyLight, int[] surface, int maxY, int fogRGB,
        @Nullable Tints eagerTints, @Nullable Supplier<Tints> lazyTints,
        @Nullable Int2IntOpenHashMap ownTints) {
        return new ChunkSnapshot(
            chunkX, chunkZ, minSectionY, airId, lookDomain,
            sectionIds, blockLight, skyLight, hasSkyLight, surface, maxY, fogRGB,
            eagerTints, lazyTints, ownTints);
    }

    /** Zero-copy rotated view sharing all section, light, and height arrays with the base snapshot. */
    private ChunkSnapshot(ChunkSnapshot base, Facing facing) {
        this.chunkX = facing.blockX(base.chunkX, base.chunkZ);
        this.chunkZ = facing.blockZ(base.chunkX, base.chunkZ);
        this.minSectionY = base.minSectionY;
        this.airId = base.airId;
        this.lookDomain = base.lookDomain;
        this.maxY = base.maxY;
        this.hasSkyLight = base.hasSkyLight;
        this.fogRGB = base.fogRGB;
        this.surface = base.surface;
        this.sections = base.sections;
        this.densePresence = base.densePresence;
        this.uniformPresence = base.uniformPresence;
        this.blockLight = base.blockLight;
        this.skyLight = base.skyLight;
        this.facing = facing;
        this.base = base;
        this.turnedViews = null;
        this.tints = null;
        this.lazyTints = null;
        this.ownTints = base.ownTints;
    }

    /** Returns this chunk in turned space (zero-copy view, cached lazily per facing). Thread-safe. */
    public ChunkSnapshot turned(Facing facing) {
        if (facing == Facing.NORTH) return this.base == null ? this : this.base;
        if (this.base != null) return this.base.turned(facing);
        if (this.turnedViews == null) return this;
        ChunkSnapshot view = this.turnedViews.get(facing.turns);
        if (view != null) return view;
        ChunkSnapshot created = new ChunkSnapshot(this, facing);
        if (this.turnedViews.compareAndSet(facing.turns, null, created)) return created;
        ChunkSnapshot existing = this.turnedViews.get(facing.turns);
        return existing != null ? existing : created;
    }

    /** Collapses an owned 2048-byte nibble array into LIGHT_ZERO or LIGHT_FULL if completely uniform. */
    public static byte @Nullable [] normalizeNibbleLight(byte @Nullable [] data) {
        if (data == null || data == LIGHT_ZERO || data == LIGHT_FULL) return data;
        if (data.length != 2048) throw new IllegalArgumentException("Expected 2048-byte nibble light layer");
        byte first = data[0];
        if (first != 0 && first != (byte) 0xFF) return data;
        for (int i = 1; i < 2048; i++) {
            if (data[i] != first) return data;
        }
        return first == 0 ? LIGHT_ZERO : LIGHT_FULL;
    }

    private static byte[] @Nullable [] packLightCopy(byte[] @Nullable [] from, int sections) {
        if (from.length != sections) throw new IllegalArgumentException("Light section count mismatch");
        byte[][] out = new byte[sections][];
        for (int i = 0; i < sections; i++) {
            byte[] layer = from[i];
            if (layer == null || layer == LIGHT_ZERO || layer == LIGHT_FULL) {
                out[i] = layer;
            } else if (layer.length == 2048) {
                out[i] = normalizeNibbleLight(layer.clone());
            } else if (layer.length == 4096) {
                byte[] packed = new byte[2048];
                for (int cell = 0; cell < 4096; cell += 2) {
                    int lo = layer[cell];
                    int hi = layer[cell + 1];
                    if (lo < 0 || lo > 15 || hi < 0 || hi > 15)
                        throw new IllegalArgumentException("Light outside 0..15");
                    packed[cell >>> 1] = (byte) ((hi << 4) | lo);
                }
                out[i] = normalizeNibbleLight(packed);
            } else {
                throw new IllegalArgumentException("Light layer must have 2048 or 4096 bytes");
            }
        }
        return out;
    }

    private static int unpackNibble(byte[] layer, int cell) {
        return (layer[cell >>> 1] >> ((cell & 1) << 2)) & 0xF;
    }

    private static int[] rotateColumns(int[] src, int[] cols) {
        int[] out = new int[256];
        for (int i = 0; i < 256; i++) out[i] = src[cols[i]];
        return out;
    }

    private static int[] copyColumns(int[] columns) {
        if (columns.length != 256) throw new IllegalArgumentException("Expected 256 columns");
        return columns.clone();
    }

    public int airId() {
        return this.airId;
    }

    public Object lookDomain() {
        return this.lookDomain;
    }

    public int sectionCount() {
        return this.sections.length;
    }

    /** A private copy of the prepared descriptor in this view's orientation, or null for known air. */
    public int @Nullable [] sectionIds(int index) {
        int[] ids = this.sections[index];
        if (ids == null) return null;
        if (ids.length == 1 || this.facing == Facing.NORTH) return ids.clone();
        return rotateSection(ids, TURNED_COLUMNS[this.facing.turns]);
    }

    /**
     * Read-only section IDs for baking. Zero-copy for NORTH and uniform sections;
     * permutes on-demand only for touched dense sections in rotated views without retaining heap.
     */
    public int @Nullable [] sectionIdsForBake(int index) {
        int[] ids = this.sections[index];
        if (ids == null || ids.length == 1 || this.facing == Facing.NORTH) return ids;
        return rotateSection(ids, TURNED_COLUMNS[this.facing.turns]);
    }

    private static int[] rotateSection(int[] src, int[] cols) {
        int[] rot = new int[4096];
        for (int y = 0; y < 16; y++) {
            int baseOff = y << 8;
            for (int c = 0; c < 256; c++) rot[baseOff | c] = src[baseOff | cols[c]];
        }
        return rot;
    }

    public int blockLight(int sectionIndex, int x, int y, int z) {
        byte[] layer = this.blockLight[sectionIndex];
        if (layer == null || layer == LIGHT_ZERO) return 0;
        if (layer == LIGHT_FULL) return 15;
        int lx = this.facing == Facing.NORTH ? x : (this.facing.worldBlockX(x, z) & 15);
        int lz = this.facing == Facing.NORTH ? z : (this.facing.worldBlockZ(x, z) & 15);
        return unpackNibble(layer, (y << 8) | (lz << 4) | lx);
    }

    public int skyLight(int sectionIndex, int x, int y, int z) {
        if (!this.hasSkyLight) return 0;
        int lx = this.facing == Facing.NORTH ? x : (this.facing.worldBlockX(x, z) & 15);
        int lz = this.facing == Facing.NORTH ? z : (this.facing.worldBlockZ(x, z) & 15);
        byte[] layer = this.skyLight[sectionIndex];
        if (layer != null) {
            if (layer == LIGHT_ZERO) return 0;
            if (layer == LIGHT_FULL) return 15;
            return unpackNibble(layer, (y << 8) | (lz << 4) | lx);
        }
        for (int i = sectionIndex + 1; i < this.skyLight.length; i++) {
            byte[] above = this.skyLight[i];
            if (above != null) {
                if (above == LIGHT_ZERO) return 0;
                if (above == LIGHT_FULL) return 15;
                return unpackNibble(above, (lz << 4) | lx);
            }
        }
        return 15;
    }

    public int topBelow(int ceiling) {
        return SnapshotHeights.topBelow(this.maxY, this.surface, ceiling);
    }

    public int firstSectionFrom(int y) {
        return SnapshotHeights.firstSectionFrom(this.minSectionY, this.densePresence, this.uniformPresence, y);
    }

    public int lastSectionTopBelow(int y) {
        return SnapshotHeights.lastSectionTopBelow(this.minSectionY, this.densePresence, this.uniformPresence, y);
    }

    public int surface(int x, int z) {
        int lx = this.facing == Facing.NORTH ? (x & 15) : (this.facing.worldBlockX(x & 15, z & 15) & 15);
        int lz = this.facing == Facing.NORTH ? (z & 15) : (this.facing.worldBlockZ(x & 15, z & 15) & 15);
        return this.surface[(lz << 4) | lx];
    }

    /** One prepared chunk fog RGB; no biome lookup or synthetic palette is supplied here. */
    public int fogColor(int quartX, int quartY, int quartZ) {
        return this.fogRGB;
    }

    /** Custom per-block IBlockColor tint (0xRRGGBB) for TINT_OWN blocks, or 0xFFFFFF if absent. */
    public int ownTint(int x, int y, int z) {
        if (this.ownTints == null) return 0xFFFFFF;
        int lx = this.facing == Facing.NORTH ? (x & 15) : (this.facing.worldBlockX(x & 15, z & 15) & 15);
        int lz = this.facing == Facing.NORTH ? (z & 15) : (this.facing.worldBlockZ(x & 15, z & 15) & 15);
        int ly = y - (this.minSectionY << 4);
        if (ly < 0) return 0xFFFFFF;
        return this.ownTints.get((ly << 8) | (lz << 4) | lx);
    }

    public Tints tints() {
        return this.bakeTints();
    }

    public Tints bakeTints() {
        Tints ready = this.tints;
        if (ready != null) return ready;
        synchronized (this) {
            ready = this.tints;
            if (ready != null) return ready;
            if (this.base != null) {
                Tints baseTints = this.base.bakeTints();
                int[] cols = TURNED_COLUMNS[this.facing.turns];
                int[] grass = rotateColumns(baseTints.grass(), cols);
                int[] foliage = rotateColumns(baseTints.foliage(), cols);
                int[] dryFoliage = baseTints.dryFoliage() == baseTints.foliage()
                    ? foliage : rotateColumns(baseTints.dryFoliage(), cols);
                int[] water = rotateColumns(baseTints.water(), cols);
                ready = Tints.owned(grass, foliage, dryFoliage, water);
            } else {
                Supplier<Tints> supplier = this.lazyTints;
                if (supplier == null) throw new IllegalStateException("Missing lazy tint supplier");
                ready = Objects.requireNonNull(supplier.get(), "lazy tints");
                this.lazyTints = null;
            }
            this.tints = ready;
            return ready;
        }
    }

    /** Prepared blended RGB inputs. Array accessors are read-only by contract, as on modern targets. */
    public static final class Tints {

        private final int[] grass;
        private final int[] foliage;
        private final int[] dryFoliage;
        private final int[] water;

        public Tints(int[] grass, int[] foliage, int[] dryFoliage, int[] water) {
            this.grass = copyColumns(grass);
            this.foliage = copyColumns(foliage);
            this.dryFoliage = copyColumns(dryFoliage);
            this.water = copyColumns(water);
        }

        private Tints(int[] grass, int[] foliage, int[] dryFoliage, int[] water, boolean owned) {
            this.grass = grass;
            this.foliage = foliage;
            this.dryFoliage = dryFoliage;
            this.water = water;
        }

        public static Tints owned(int[] grass, int[] foliage, int[] dryFoliage, int[] water) {
            return new Tints(grass, foliage, dryFoliage, water, true);
        }

        public int[] grass() {
            return this.grass;
        }

        public int[] foliage() {
            return this.foliage;
        }

        public int[] dryFoliage() {
            return this.dryFoliage;
        }

        public int[] water() {
            return this.water;
        }
    }

    public long key() {
        return key(this.chunkX, this.chunkZ);
    }

    public static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }
}
