package dev.diorama.gtnh.capture;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import dev.diorama.bake.Looks;
import dev.diorama.data.ChunkSnapshot;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * Copies a borrowed client-thread chunk into prepared CPU inputs in a single pass,
 * using 2048-byte nibble light copies and lazy off-thread biome tint blending.
 */
public final class ChunkCapture {

    private ChunkCapture() {}

    public interface Access {

        boolean onThread();

        boolean current();

        /** Opaque epoch identity, never the live world itself. */
        Object session();

        /** Borrows an already loaded chunk; this must never load, generate or request one. */
        @Nullable
        Chunk loaded(int chunkX, int chunkZ);
    }

    public interface Chunk {

        int chunkX();

        int chunkZ();

        int minSectionY();

        int sectionCount();

        boolean hasSkyLight();

        /** Null means known air; lighting still comes from the chunk-level accessors below. */
        @Nullable
        Section section(int index);

        int blockLight(int sectionIndex, int cell);

        int skyLight(int sectionIndex, int cell);

        /**
         * Optional fast-path: returns an owned 2048-byte nibble array, LIGHT_ZERO, LIGHT_FULL, or null.
         * Default implementation packs via blockLight(sectionIndex, cell).
         */
        default byte @Nullable [] blockLightPacked(int sectionIndex) {
            byte[] packed = new byte[2048];
            for (int cell = 0; cell < 4096; cell += 2) {
                int lo = light(blockLight(sectionIndex, cell));
                int hi = light(blockLight(sectionIndex, cell + 1));
                packed[cell >>> 1] = (byte) ((hi << 4) | lo);
            }
            return ChunkSnapshot.normalizeNibbleLight(packed);
        }

        /**
         * Optional fast-path: returns an owned 2048-byte nibble array, LIGHT_ZERO, LIGHT_FULL, or null.
         * Default implementation packs via skyLight(sectionIndex, cell).
         */
        default byte @Nullable [] skyLightPacked(int sectionIndex) {
            if (!hasSkyLight()) return null;
            byte[] packed = new byte[2048];
            for (int cell = 0; cell < 4096; cell += 2) {
                int lo = light(skyLight(sectionIndex, cell));
                int hi = light(skyLight(sectionIndex, cell + 1));
                packed[cell >>> 1] = (byte) ((hi << 4) | lo);
            }
            return ChunkSnapshot.normalizeNibbleLight(packed);
        }
    }

    public interface Section {

        /** Cell order is (localY << 8) | (localZ << 4) | localX. */
        int blockId(int cell);

        int metadata(int cell);
    }

    public interface Inputs {

        Object session();

        Looks looks();

        int airId();

        default int stateLimit() {
            return 65536;
        }

        default boolean prepareState(int blockId, int metadata) {
            return true;
        }

        default boolean allowUnknownLooks() {
            return false;
        }

        default int rawAirId() {
            return -1;
        }

        int lookId(int blockId, int metadata, int worldX, int worldY, int worldZ, int aboveRawId);

        ChunkSnapshot.@Nullable Tints tints(int chunkX, int chunkZ, int[] surface);

        /**
         * Optional lazy tint preparation: captures only biome IDs on the main thread and runs
         * TintBlend on a bake thread. Returning null signals pending/stale.
         */
        default @Nullable Supplier<ChunkSnapshot.Tints> lazyTints(int chunkX, int chunkZ, int[] surface) {
            ChunkSnapshot.Tints eager = tints(chunkX, chunkZ, surface);
            return eager == null ? null : () -> eager;
        }

        default int ownTint(int blockId, int metadata, int worldX, int worldY, int worldZ, int lookId) {
            return 0xFFFFFF;
        }

        int fogColor(int chunkX, int chunkZ);
    }

    public enum Status {
        READY,
        MISSING_CHUNK,
        PENDING_APPEARANCE,
        STALE_SESSION
    }

    public record Result(Status status, @Nullable ChunkSnapshot snapshot, @Nullable Object session) {

        public Result {
            Objects.requireNonNull(status, "status");
            if ((status == Status.READY) != (snapshot != null))
                throw new IllegalArgumentException("Only READY may carry a snapshot");
            if (snapshot != null && session == null)
                throw new IllegalArgumentException("A ready snapshot requires its capture session");
        }
    }

    /**
     * Captures one complete vertical span in a single pass per section without staging long[4096]
     * arrays or allocating 4096-byte light layers for air sections.
     */
    public static Result capture(Access access, Inputs inputs, int chunkX, int chunkZ) {
        Objects.requireNonNull(access, "access");
        if (!access.onThread()) throw new IllegalStateException("Chunk capture requires the source thread");
        Objects.requireNonNull(inputs, "inputs");
        if (!access.current()) return result(Status.STALE_SESSION, null);
        Object session = Objects.requireNonNull(access.session(), "capture session");
        try {
            current(access, session);
            if (inputs.session() != session) return result(Status.STALE_SESSION, session);
            Chunk chunk = access.loaded(chunkX, chunkZ);
            current(access, session);
            if (chunk == null) {
                if (inputs.session() != session) throw new Stale();
                return result(Status.MISSING_CHUNK, session);
            }

            int actualX = chunk.chunkX();
            int actualZ = chunk.chunkZ();
            if (actualX != chunkX || actualZ != chunkZ)
                throw new IllegalArgumentException("Borrowed chunk coordinates do not match request");
            int minSectionY = chunk.minSectionY();
            int count = chunk.sectionCount();
            if (count <= 0 || (long) minSectionY * 16 < Integer.MIN_VALUE
                || ((long) minSectionY + count) * 16 - 1 > Integer.MAX_VALUE)
                throw new IllegalArgumentException("Invalid captured vertical span");
            int worldX0 = origin(chunkX);
            int worldZ0 = origin(chunkZ);
            boolean hasSkyLight = chunk.hasSkyLight();
            Looks looks = Objects.requireNonNull(inputs.looks(), "looks");
            int airId = inputs.airId();
            if (kind(looks, airId) != Looks.AIR)
                throw new IllegalArgumentException("Prepared air ID does not identify air");

            int rawAirId = inputs.rawAirId();
            int stateLimit = inputs.stateLimit();
            if (stateLimit <= 0) throw new IllegalArgumentException("Invalid capture state limit");
            boolean allowUnknownLooks = inputs.allowUnknownLooks();
            current(access, session);

            Section[] liveSections = new Section[count];
            for (int i = 0; i < count; i++) {
                liveSections[i] = chunk.section(i);
            }
            current(access, session);

            int[][] sections = new int[count][];
            byte[][] blockLight = new byte[count][];
            byte[][] skyLight = new byte[count][];
            int[] surface = new int[256];
            Arrays.fill(surface, Integer.MIN_VALUE);
            int maxY = Integer.MIN_VALUE;
            int readStates = 0, unknownLooks = 0;

            Int2IntOpenHashMap ownTints = null;
            LongOpenHashSet seenStates = new LongOpenHashSet(32);
            long lastPacked = -1L;

            long started = TerrainMetrics.ENABLED ? System.nanoTime() : 0;
            try {
                for (int sectionIndex = 0; sectionIndex < count; sectionIndex++) {
                    Section section = liveSections[sectionIndex];
                    if (section != null) {
                        Section nextSection = sectionIndex + 1 < count ? liveSections[sectionIndex + 1] : null;
                        int[] ids = new int[4096];
                        int first = -1;
                        boolean uniform = true;
                        int baseY = (minSectionY + sectionIndex) << 4;

                        for (int cell = 0; cell < 4096; cell++) {
                            int blockId = section.blockId(cell);
                            int metadata = section.metadata(cell);
                            readStates++;
                            if (blockId < 0 || metadata < 0 || metadata > 65535)
                                throw new IllegalArgumentException("Invalid captured block ID or metadata");
                            long packed = ((long) blockId << 16) | metadata;
                            if (packed != lastPacked) {
                                lastPacked = packed;
                                if (seenStates.add(packed)) {
                                    if (seenStates.size() > stateLimit) throw new Pending();
                                    boolean prepared = inputs.prepareState(blockId, metadata);
                                    if (inputs.session() != session) throw new Stale();
                                    if (!prepared && !allowUnknownLooks) throw new Pending();
                                }
                            }
                            int y = baseY + (cell >>> 8);
                            int above = cell < 3840
                                ? section.blockId(cell + 256)
                                : (nextSection == null ? rawAirId : nextSection.blockId(cell & 255));
                            int id = inputs.lookId(
                                blockId,
                                metadata,
                                worldX0 + (cell & 15),
                                y,
                                worldZ0 + ((cell >>> 4) & 15),
                                above);
                            if (id < 0 && !allowUnknownLooks) throw new Pending();
                            boolean unknown = id == ChunkSnapshot.UNKNOWN_LOOK;
                            if (unknown) unknownLooks++;
                            boolean nonAir = unknown || kind(looks, id) != Looks.AIR;
                            ids[cell] = id;
                            if (!unknown && looks.tint[id] == Looks.TINT_OWN) {
                                int rgb = inputs.ownTint(
                                    blockId,
                                    metadata,
                                    worldX0 + (cell & 15),
                                    y,
                                    worldZ0 + ((cell >>> 4) & 15),
                                    id);
                                if (rgb != 0xFFFFFF) {
                                    if (ownTints == null) {
                                        ownTints = new Int2IntOpenHashMap(16);
                                        ownTints.defaultReturnValue(0xFFFFFF);
                                    }
                                    ownTints.put(((y - (minSectionY << 4)) << 8) | (cell & 255), rgb & 0xFFFFFF);
                                }
                            }
                            if (cell == 0) first = id;
                            else if (id != first) uniform = false;
                            if (nonAir) {
                                int column = cell & 255;
                                if (y > surface[column]) surface[column] = y;
                                if (y > maxY) maxY = y;
                            }
                        }
                        if (uniform && first != ChunkSnapshot.UNKNOWN_LOOK) {
                            sections[sectionIndex] = (first == airId) ? null : new int[] { first };
                        } else {
                            sections[sectionIndex] = ids;
                        }
                    }

                    blockLight[sectionIndex] = chunk.blockLightPacked(sectionIndex);
                    if (hasSkyLight) {
                        skyLight[sectionIndex] = chunk.skyLightPacked(sectionIndex);
                    }
                    current(access, session);
                }
            } finally {
                if (TerrainMetrics.ENABLED) {
                    TerrainMetrics.record(TerrainMetrics.Phase.CAPTURE_RESOLVE, System.nanoTime() - started);
                    TerrainMetrics.add(TerrainMetrics.Counter.CAPTURE_STATE_CELLS, readStates);
                    TerrainMetrics.add(TerrainMetrics.Counter.CAPTURE_UNKNOWN_LOOK_CELLS, unknownLooks);
                }
            }

            started = TerrainMetrics.ENABLED ? System.nanoTime() : 0;
            Supplier<ChunkSnapshot.Tints> lazyTints;
            try {
                lazyTints = inputs.lazyTints(chunkX, chunkZ, surface);
            } finally {
                if (TerrainMetrics.ENABLED)
                    TerrainMetrics.record(TerrainMetrics.Phase.CAPTURE_TINT, System.nanoTime() - started);
            }
            current(access, session);
            if (lazyTints == null) {
                if (TerrainMetrics.ENABLED) TerrainMetrics.add(TerrainMetrics.Counter.CAPTURE_PENDING_TINT, 1);
                throw new Pending();
            }
            int fog = inputs.fogColor(chunkX, chunkZ);
            current(access, session);
            if (inputs.session() != session || inputs.looks() != looks || inputs.airId() != airId) throw new Stale();

            ChunkSnapshot snapshot = ChunkSnapshot.fromOwned(
                chunkX,
                chunkZ,
                minSectionY,
                airId,
                looks,
                sections,
                blockLight,
                skyLight,
                hasSkyLight,
                surface,
                maxY,
                fog,
                null,
                lazyTints,
                ownTints);
            current(access, session);
            return new Result(Status.READY, snapshot, session);
        } catch (Pending | Looks.StatesRenumbered pending) {
            if (!access.current() || access.session() != session || inputs.session() != session)
                return result(Status.STALE_SESSION, session);
            return result(Status.PENDING_APPEARANCE, session);
        } catch (Stale stale) {
            return result(Status.STALE_SESSION, session);
        }
    }

    private static int origin(int chunk) {
        long value = (long) chunk * 16;
        if (value < Integer.MIN_VALUE || value + 15 > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Captured chunk lies outside integer block coordinates");
        return (int) value;
    }

    private static byte kind(Looks looks, int id) {
        if (id < 0 || id >= looks.kind.length) throw new IllegalArgumentException("Prepared look ID out of bounds");
        if (!looks.isPrepared(id)) throw new Pending();
        byte kind = looks.kind[id];
        if (kind < Looks.AIR) throw new Pending();
        if (kind > Looks.PLANT) throw new IllegalArgumentException("Invalid prepared material kind");
        return kind;
    }

    private static byte light(int value) {
        if (value < 0 || value > 15) throw new IllegalArgumentException("Captured light outside 0..15");
        return (byte) value;
    }

    private static void current(Access access, Object session) {
        if (!access.current() || access.session() != session) throw new Stale();
    }

    private static Result result(Status status, @Nullable Object session) {
        return new Result(status, null, session);
    }

    private static final class Pending extends RuntimeException {
    }

    private static final class Stale extends RuntimeException {
    }
}
