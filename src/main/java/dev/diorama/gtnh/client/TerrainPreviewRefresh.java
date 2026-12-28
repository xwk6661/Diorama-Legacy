package dev.diorama.gtnh.client;

import java.util.Arrays;
import java.util.BitSet;

import dev.diorama.gtnh.capture.TerrainMetrics;

/** Owner-thread queue for an 11x11 (radius 5) live chunk window, using monotonic nanosecond deadlines. */
final class TerrainPreviewRefresh {

    static final int RADIUS = 5;
    static final int SIDE = RADIUS * 2 + 1;
    static final int SLOTS = SIDE * SIDE;
    static final long CHANGE = 250_000_000L;
    static final long LOAD = 750_000_000L;
    static final int CAPTURES_PER_TICK = 24;
    static final int DISCOVERY_TICKS = 40;

    private static final int[] ORDER = buildCenterFirstOrder();

    private final int centerX, centerZ;
    private final long[] deadlines = new long[SLOTS];
    private final long[] versions = new long[SLOTS];
    private final BitSet queued = new BitSet(SLOTS);
    private long revision;

    private static int[] buildCenterFirstOrder() {
        Integer[] idx = new Integer[SLOTS];
        for (int i = 0; i < SLOTS; i++) idx[i] = i;
        Arrays.sort(idx, (a, b) -> {
            int ax = a % SIDE - RADIUS, az = a / SIDE - RADIUS;
            int bx = b % SIDE - RADIUS, bz = b / SIDE - RADIUS;
            int cmp = Integer.compare(ax * ax + az * az, bx * bx + bz * bz);
            return cmp != 0 ? cmp : Integer.compare(a, b);
        });
        int[] out = new int[SLOTS];
        for (int i = 0; i < SLOTS; i++) out[i] = idx[i];
        return out;
    }

    TerrainPreviewRefresh(int centerX, int centerZ, long now) {
        this.centerX = centerX;
        this.centerZ = centerZ;
        Arrays.fill(deadlines, now);
        queued.set(0, SLOTS); // Explicit opening capture; not a load event.
    }

    int slot(int chunkX, int chunkZ) {
        long dx = (long) chunkX - centerX, dz = (long) chunkZ - centerZ;
        return dx < -RADIUS || dx > RADIUS || dz < -RADIUS || dz > RADIUS ? -1
            : (int) ((dz + RADIUS) * SIDE + dx + RADIUS);
    }

    int x(int slot) {
        return centerX + slot % SIDE - RADIUS;
    }

    int z(int slot) {
        return centerZ + slot / SIDE - RADIUS;
    }

    void request(int slot, long now, long delay) {
        if (slot < 0) return;
        long due = now + delay;
        boolean already = queued.get(slot);
        if (TerrainMetrics.ENABLED) TerrainMetrics
            .add(already ? TerrainMetrics.Counter.REFRESH_COALESCED : TerrainMetrics.Counter.REFRESH_ENQUEUED, 1);
        if (!already || due - deadlines[slot] < 0) deadlines[slot] = due;
        queued.set(slot);
        versions[slot]++;
        revision++;
    }

    void inherit(int slot, TerrainPreviewRefresh previous, int priorSlot) {
        if (previous.queued(priorSlot)) deadlines[slot] = previous.deadlines[priorSlot];
        else queued.clear(slot);
    }

    boolean queued(int slot) {
        return queued.get(slot);
    }

    boolean pending() {
        return !queued.isEmpty();
    }

    long revision() {
        return revision;
    }

    long version(int slot) {
        return versions[slot];
    }

    /** Detach the next due request closest to the player before any native read/callback can queue another one. */
    int takeDue(long now, BitSet attempted) {
        for (int slot : ORDER) {
            if (queued.get(slot) && !attempted.get(slot) && now - deadlines[slot] >= 0) {
                queued.clear(slot);
                if (TerrainMetrics.ENABLED) {
                    TerrainMetrics.record(TerrainMetrics.Phase.REFRESH_QUEUE_WAIT, now - deadlines[slot]);
                    TerrainMetrics.add(TerrainMetrics.Counter.REFRESH_DEQUEUED, 1);
                }
                return slot;
            }
        }
        return -1;
    }
}
