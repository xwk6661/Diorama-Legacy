package dev.diorama.gtnh.client;

import java.util.Arrays;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

import net.minecraft.client.Minecraft;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

import dev.diorama.Facing;
import dev.diorama.MapStyle;
import dev.diorama.bake.ChunkSource;
import dev.diorama.bake.PreparedBlockLooks;
import dev.diorama.bake.TileKey;
import dev.diorama.data.ChunkSnapshot;
import dev.diorama.gtnh.capture.ChunkCapture;
import dev.diorama.gtnh.capture.TerrainPreview;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Time-budgeted client-side chunk snapshot store that captures loaded chunks across the player's
 * render distance (closest first) without stalling the main thread.
 */
final class TerrainWindow {

    private static final Logger LOG = LogManager.getLogger("Diorama");
    static final int CAPACITY = 4096;
    private static final int MAX_CHUNKS = 1800;
    private static final int DISCOVERY_INTERVAL = 20;
    private static final long CHANGE_DELAY = 250_000_000L;
    private static final long LOAD_DELAY = 500_000_000L;
    private static final long MAX_TICK_NANOS = 3_500_000L; // 3.5 ms hard cap per client tick

    private final ClientCaptureLifecycle.Session session;
    private final BooleanSupplier accepts;
    private final @Nullable BiConsumer<Integer, Integer> availabilityChanged;
    private final Long2ObjectOpenHashMap<ChunkSnapshot> snapshots = new Long2ObjectOpenHashMap<>();
    private final Long2LongOpenHashMap deadlines = new Long2LongOpenHashMap();
    private final Long2LongOpenHashMap versions = new Long2LongOpenHashMap();
    private int centerX, centerZ;
    private int scanRadius = 10;
    private int discoveryTicks = DISCOVERY_INTERVAL;
    private int minCx = Integer.MAX_VALUE, maxCx = Integer.MIN_VALUE;
    private int minCz = Integer.MAX_VALUE, maxCz = Integer.MIN_VALUE;
    private long revision;

    TerrainWindow(ClientCaptureLifecycle.Session session, int cx, int cz, BooleanSupplier accepts,
        @Nullable TerrainWindow from, @Nullable BiConsumer<Integer, Integer> availabilityChanged) {
        this.session = session;
        this.accepts = accepts;
        this.availabilityChanged = availabilityChanged;
        this.centerX = cx;
        this.centerZ = cz;
        this.deadlines.defaultReturnValue(Long.MIN_VALUE);
        this.versions.defaultReturnValue(0L);
        if (from != null && from.session == session) {
            this.snapshots.putAll(from.snapshots);
            this.deadlines.putAll(from.deadlines);
            this.versions.putAll(from.versions);
            this.revision = from.revision;
            recomputeBounds();
        }
        discoverLoaded(System.nanoTime());
    }

    private void recomputeBounds() {
        minCx = minCz = Integer.MAX_VALUE;
        maxCx = maxCz = Integer.MIN_VALUE;
        for (ChunkSnapshot s : snapshots.values()) {
            if (s.chunkX < minCx) minCx = s.chunkX;
            if (s.chunkX > maxCx) maxCx = s.chunkX;
            if (s.chunkZ < minCz) minCz = s.chunkZ;
            if (s.chunkZ > maxCz) maxCz = s.chunkZ;
        }
    }

    void recenter(int cx, int cz) {
        if (cx == centerX && cz == centerZ) return;
        centerX = cx;
        centerZ = cz;
        discoveryTicks = DISCOVERY_INTERVAL;
        evictFarthestIfNeeded();
    }

    boolean contains(int cx, int cz) {
        return Math.abs(cx - centerX) <= scanRadius && Math.abs(cz - centerZ) <= scanRadius;
    }

    boolean near(int cx, int cz) {
        return Math.abs(cx - centerX) <= scanRadius + 1 && Math.abs(cz - centerZ) <= scanRadius + 1;
    }

    int ready() {
        return snapshots.size();
    }

    boolean queued() {
        return !deadlines.isEmpty();
    }

    long revision() {
        return revision;
    }

    /** O(1) bounding-box intersection check in the active facing and pitch. */
    boolean intersectsTile(TileKey key) {
        if (snapshots.isEmpty() || minCx > maxCx) return false;
        TileKey surfaceKey = key.isCave() ? new TileKey(TileKey.SURFACE, key.tileU(), key.tileV()) : key;
        return !DirtyTerrainTiles
            .range(surfaceKey, minCx * 16, 0, minCz * 16, maxCx * 16 + 15, 255, maxCz * 16 + 15)
            .isEmpty();
    }

    TerrainPreview.@Nullable Work prepare(TileKey key, MapStyle style, Facing facing) {
        return prepare(key, style, facing, ChunkSource.NO_ROOF);
    }

    /**
     * Extracts only the chunks relevant to this tile (plus shadow/oblique halo) into a single
     * detached map adopted directly by TerrainPreview.Work (zero double-copy, no 1800-chunk fallback).
     */
    TerrainPreview.@Nullable Work prepare(TileKey key, MapStyle style, Facing facing, int roof) {
        requireCurrent();
        if (snapshots.isEmpty() || minCx > maxCx) return null;
        double sin = Math.sin(Math.toRadians(style.pitchDegrees()));
        double cos = Math.cos(Math.toRadians(style.pitchDegrees()));
        double maxHeight = roof != ChunkSource.NO_ROOF ? Math.min(roof, 260) : 260;
        int minTx = ((int) Math.floor(key.minU() - 48)) >> 4;
        int maxTx = ((int) Math.floor(key.minU() + key.units() + 48)) >> 4;
        int minTz = ((int) Math.floor((key.minV() - 48) / sin)) >> 4;
        int maxTz = ((int) Math.floor((key.minV() + key.units() + maxHeight * cos + 48) / sin)) >> 4;

        int wA = facing.worldBlockX(minTx, minTz), wB = facing.worldBlockX(maxTx, maxTz);
        int wC = facing.worldBlockX(minTx, maxTz), wD = facing.worldBlockX(maxTx, minTz);
        int wMinX = Math.max(minCx, Math.min(Math.min(wA, wB), Math.min(wC, wD)));
        int wMaxX = Math.min(maxCx, Math.max(Math.max(wA, wB), Math.max(wC, wD)));
        int zA = facing.worldBlockZ(minTx, minTz), zB = facing.worldBlockZ(maxTx, maxTz);
        int zC = facing.worldBlockZ(minTx, maxTz), zD = facing.worldBlockZ(maxTx, minTz);
        int wMinZ = Math.max(minCz, Math.min(Math.min(zA, zB), Math.min(zC, zD)));
        int wMaxZ = Math.min(maxCz, Math.max(Math.max(zA, zB), Math.max(zC, zD)));
        if (wMinX > wMaxX || wMinZ > wMaxZ) return null;

        PreparedBlockLooks looks = session.looks();
        int airId = looks.airId();
        int expected = Math.min(256, Math.max(16, (wMaxX - wMinX + 1) * (wMaxZ - wMinZ + 1)));
        Long2ObjectOpenHashMap<ChunkSnapshot> local = new Long2ObjectOpenHashMap<>(expected);
        int highest = Integer.MIN_VALUE;
        for (int cz = wMinZ; cz <= wMaxZ; cz++) {
            for (int cx = wMinX; cx <= wMaxX; cx++) {
                ChunkSnapshot s = snapshots.get(ChunkSnapshot.key(cx, cz));
                if (s != null && s.lookDomain() == looks && s.airId() == airId) {
                    local.put(s.key(), s);
                    if (s.maxY > highest) highest = s.maxY;
                }
            }
        }
        if (local.isEmpty()) return null;
        return TerrainPreview.prepareOwned(looks, session.token(), key, local, highest, style, facing, roof);
    }

    boolean tick(int maxChunks) {
        requireCurrent();
        long start = System.nanoTime();
        if (++discoveryTicks >= DISCOVERY_INTERVAL) {
            discoveryTicks = 0;
            discoverLoaded(start);
        }
        if (deadlines.isEmpty() || maxChunks <= 0) return false;
        long[] batch = selectClosestDueBatch(start, maxChunks);
        boolean changed = false;
        for (int i = 0; i < batch.length; i++) {
            if (i > 0 && System.nanoTime() - start >= MAX_TICK_NANOS) {
                // Re-queue remaining uncaptured keys with immediate deadline.
                for (int j = i; j < batch.length; j++) {
                    if (!deadlines.containsKey(batch[j])) deadlines.put(batch[j], start);
                }
                break;
            }
            changed |= captureChunk(batch[i]);
        }
        if (changed) evictFarthestIfNeeded();
        return changed;
    }

    private void discoverLoaded(long now) {
        Minecraft mc = Minecraft.getMinecraft();
        int rd = mc.gameSettings != null ? mc.gameSettings.renderDistanceChunks : 8;
        scanRadius = Math.max(6, Math.min(20, rd + 1));
        ClientCaptureAccess access = session.access();
        for (int dz = -scanRadius; dz <= scanRadius; dz++) {
            for (int dx = -scanRadius; dx <= scanRadius; dx++) {
                int cx = centerX + dx, cz = centerZ + dz;
                long key = ChunkSnapshot.key(cx, cz);
                if (snapshots.containsKey(key) || deadlines.containsKey(key)) continue;
                if (access.isLoaded(cx, cz)) request(key, now, 0);
            }
        }
    }

    /** Single O(N) pass selecting up to maxCount closest due chunks, replacing K * O(N) scans. */
    private long[] selectClosestDueBatch(long now, int maxCount) {
        long[] bestKeys = new long[maxCount];
        long[] bestDists = new long[maxCount];
        Arrays.fill(bestDists, Long.MAX_VALUE);
        int found = 0;
        for (Long2LongMap.Entry entry : deadlines.long2LongEntrySet()) {
            if (now - entry.getLongValue() < 0) continue;
            long key = entry.getLongKey();
            int cx = (int) (key >> 32);
            int cz = (int) key;
            long dx = (long) cx - centerX, dz = (long) cz - centerZ;
            long dist = dx * dx + dz * dz;
            if (found < maxCount || dist < bestDists[maxCount - 1]) {
                int insert = Math.min(found, maxCount - 1);
                while (insert > 0 && dist < bestDists[insert - 1]) {
                    bestKeys[insert] = bestKeys[insert - 1];
                    bestDists[insert] = bestDists[insert - 1];
                    insert--;
                }
                bestKeys[insert] = key;
                bestDists[insert] = dist;
                if (found < maxCount) found++;
            }
        }
        if (found == 0) return new long[0];
        long[] result = found == maxCount ? bestKeys : Arrays.copyOf(bestKeys, found);
        for (long key : result) deadlines.remove(key);
        return result;
    }

    private void request(long key, long now, long delay) {
        long due = now + delay;
        long existing = deadlines.get(key);
        if (existing == Long.MIN_VALUE || due - existing < 0) deadlines.put(key, due);
        versions.put(key, versions.get(key) + 1);
        revision++;
    }

    private void requireCurrent() {
        if (!accepts.getAsBoolean()) throw new IllegalStateException("Terrain window no longer current");
    }

    void blockChanged(int cx, int cz, int localX, int localZ) {
        long now = System.nanoTime();
        request(ChunkSnapshot.key(cx, cz), now, CHANGE_DELAY);
        int dx = localX == 0 ? -1 : localX == 15 ? 1 : 0;
        int dz = localZ == 0 ? -1 : localZ == 15 ? 1 : 0;
        if (dx != 0) requestRecorded(cx + dx, cz, now, CHANGE_DELAY);
        if (dz != 0) requestRecorded(cx, cz + dz, now, CHANGE_DELAY);
        if (dx != 0 && dz != 0) requestRecorded(cx + dx, cz + dz, now, CHANGE_DELAY);
    }

    void chunkFilled(int cx, int cz, boolean full) {
        long now = System.nanoTime();
        long delay = full ? LOAD_DELAY : CHANGE_DELAY;
        request(ChunkSnapshot.key(cx, cz), now, delay);
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx != 0 || dz != 0) requestRecorded(cx + dx, cz + dz, now, delay);
            }
        }
    }

    void chunkUnloaded(int cx, int cz) {
        deadlines.remove(ChunkSnapshot.key(cx, cz));
    }

    private void requestRecorded(int cx, int cz, long now, long delay) {
        long key = ChunkSnapshot.key(cx, cz);
        if (snapshots.containsKey(key)) request(key, now, delay);
    }

    private boolean captureChunk(long key) {
        long version = versions.get(key);
        int cx = (int) (key >> 32);
        int cz = (int) key;
        ChunkSnapshot snapshot = null;
        ChunkCapture.Status outcome = ChunkCapture.Status.PENDING_APPEARANCE;
        try {
            ChunkCapture.Result result = session.capture(cx, cz);
            requireCurrent();
            outcome = result.status();
            if (outcome == ChunkCapture.Status.READY) {
                if (ClientCaptureLifecycle.accepts(result)) snapshot = result.snapshot();
                else outcome = ChunkCapture.Status.STALE_SESSION;
            }
        } catch (RuntimeException error) {
            requireCurrent();
            LOG.warn("Diorama terrain capture pending at ({}, {})", cx, cz, error);
        }
        requireCurrent();
        if (version != versions.get(key)) return false;
        if (snapshot != null) {
            snapshots.put(key, snapshot);
            if (cx < minCx) minCx = cx;
            if (cx > maxCx) maxCx = cx;
            if (cz < minCz) minCz = cz;
            if (cz > maxCz) maxCz = cz;
            if (availabilityChanged != null) availabilityChanged.accept(cx, cz);
            return true;
        }
        return false;
    }

    private void evictFarthestIfNeeded() {
        int excess = snapshots.size() - MAX_CHUNKS;
        if (excess <= 0) return;
        long[] dropKeys = new long[excess];
        long[] dropDists = new long[excess];
        Arrays.fill(dropDists, -1L);
        int found = 0;
        for (long key : snapshots.keySet()) {
            int cx = (int) (key >> 32);
            int cz = (int) key;
            long dx = (long) cx - centerX, dz = (long) cz - centerZ;
            long dist = dx * dx + dz * dz;
            if (found < excess || dist > dropDists[excess - 1]) {
                int insert = Math.min(found, excess - 1);
                while (insert > 0 && dist > dropDists[insert - 1]) {
                    dropKeys[insert] = dropKeys[insert - 1];
                    dropDists[insert] = dropDists[insert - 1];
                    insert--;
                }
                dropKeys[insert] = key;
                dropDists[insert] = dist;
                if (found < excess) found++;
            }
        }
        for (int i = 0; i < found; i++) snapshots.remove(dropKeys[i]);
        if (found > 0) recomputeBounds();
    }
}
