package dev.diorama.bake;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

import dev.diorama.gtnh.capture.GrassContext;

/**
 * Append-only, owner-thread preparation of cubes, shaped partial blocks, translucent glass/ice,
 * plants, leaves, grass contexts, water, and snow layers. Workers only consume published Looks arrays.
 */
public final class PreparedBlockLooks extends Looks {

    private static final int MAX_BOXES = 16;

    private final Object session;
    private final Thread owner = Thread.currentThread();
    private final Map<Long, Integer> ids = new HashMap<>();
    private int next = 1;
    private boolean active = true;

    public PreparedBlockLooks(Object session, int capacity) {
        super(checkedCapacity(capacity), capacity);
        this.session = Objects.requireNonNull(session, "session");
        Arrays.fill(this.constantTint, -1);
        this.publish(0, AIR);
    }

    private static int checkedCapacity(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Appearance capacity must include air");
        return capacity;
    }

    public Object session() {
        return this.session;
    }

    public int airId() {
        return 0;
    }

    private void requireOwner() {
        if (Thread.currentThread() != this.owner)
            throw new IllegalStateException("Appearance preparation requires its owner thread");
    }

    private static long key(int rawId, int metadata) {
        return key(rawId, metadata, 0);
    }

    private static long key(int rawId, int metadata, int context) {
        if (rawId < 0 || metadata < 0 || metadata > 65535 || context < 0 || context > 2)
            throw new IllegalArgumentException("Invalid raw block ID or 16-bit metadata");
        return ((long) rawId << 18) | ((long) metadata << 2) | context;
    }

    public int find(int rawId, int metadata) {
        return this.find(rawId, metadata, 0);
    }

    public int find(int rawId, int metadata, int context) {
        this.requireOwner();
        long key = key(rawId, metadata, context);
        return this.active ? this.ids.getOrDefault(key, -1) : -1;
    }

    public int cube(int rawId, int metadata, float[] top, float[] side, int emission) {
        this.requireOwner();
        long key = key(rawId, metadata);
        int existing = this.existingId(key);
        if (existing != 0) return existing;
        checkFace(top);
        checkFace(side);
        if (emission < 0 || emission > 15) throw new IllegalArgumentException("Invalid block light emission");
        FaceColor topFace = new FaceColor();
        FaceColor sideFace = new FaceColor();
        topFace.add(top, -1);
        sideFace.add(side, -1);
        return this.commit(key, topFace, sideFace, emission, -1, TINT_NONE);
    }

    /**
     * Publishes a general block look (SOLID, GLASS, PLANT, or LAVA) with optional partial
     * shape boxes, biome or constant tint, and emission.
     */
    public int block(
        int rawId,
        int metadata,
        byte kind,
        float[] top,
        float[] side,
        int topTintIndex,
        int sideTintIndex,
        byte tintKind,
        int constantTint,
        int emission,
        float @Nullable [] shapeBoxes
    ) {
        this.requireOwner();
        if (kind != SOLID && kind != GLASS && kind != PLANT && kind != LAVA && kind != WATER)
            throw new IllegalArgumentException("Unsupported general block kind: " + kind);
        if (tintKind < TINT_NONE || tintKind > TINT_OWN)
            throw new IllegalArgumentException("Invalid tint kind: " + tintKind);
        if (constantTint < -1 || constantTint > 0xFFFFFF)
            throw new IllegalArgumentException("Invalid constant tint: " + constantTint);
        if (emission < 0 || emission > 15)
            throw new IllegalArgumentException("Invalid block light emission: " + emission);
        long key = key(rawId, metadata);
        int existing = this.existingId(key);
        if (existing != 0) return existing;
        checkAverage(top);
        checkAverage(side);
        if (this.next == this.kind.length) return -1;

        int shapeIndex = (kind == SOLID || kind == GLASS) ? this.normalizeAndInternShape(shapeBoxes) : 0;
        FaceColor topFace = new FaceColor();
        FaceColor sideFace = new FaceColor();
        topFace.add(top, topTintIndex);
        sideFace.add(side, sideTintIndex);
        return this.commit(key, topFace, sideFace, emission, constantTint, tintKind, kind, shapeIndex);
    }

    public int blockFaces(
        int rawId,
        int metadata,
        byte kind,
        FaceColor topFace,
        FaceColor sideFace,
        byte tintKind,
        int constantTint,
        int emission,
        float @Nullable [] shapeBoxes
    ) {
        this.requireOwner();
        if (kind != SOLID && kind != GLASS && kind != PLANT && kind != LAVA && kind != WATER)
            throw new IllegalArgumentException("Unsupported general block kind: " + kind);
        if (tintKind < TINT_NONE || tintKind > TINT_OWN)
            throw new IllegalArgumentException("Invalid tint kind: " + tintKind);
        if (constantTint < -1 || constantTint > 0xFFFFFF)
            throw new IllegalArgumentException("Invalid constant tint: " + constantTint);
        if (emission < 0 || emission > 15)
            throw new IllegalArgumentException("Invalid block light emission: " + emission);
        long key = key(rawId, metadata);
        int existing = this.existingId(key);
        if (existing != 0) return existing;
        if (this.next == this.kind.length) return -1;
        int shapeIndex = (kind == SOLID || kind == GLASS) ? this.normalizeAndInternShape(shapeBoxes) : 0;
        return this.commit(key, topFace, sideFace, emission, constantTint, tintKind, kind, shapeIndex);
    }

    /** Normalizes box coordinates to [0, 1], drops degenerates/full cubes, and deduplicates via internShape. */
    private int normalizeAndInternShape(float @Nullable [] rawBoxes) {
        if (rawBoxes == null || rawBoxes.length == 0 || (rawBoxes.length % 6) != 0) return 0;
        float[] source = rawBoxes;
        if (source.length > MAX_BOXES * 6) {
            float minX = 1.0F, minY = 1.0F, minZ = 1.0F;
            float maxX = 0.0F, maxY = 0.0F, maxZ = 0.0F;
            for (int i = 0; i < source.length; i += 6) {
                minX = Math.min(minX, clamp01(source[i]));
                minY = Math.min(minY, clamp01(source[i + 1]));
                minZ = Math.min(minZ, clamp01(source[i + 2]));
                maxX = Math.max(maxX, clamp01(source[i + 3]));
                maxY = Math.max(maxY, clamp01(source[i + 4]));
                maxZ = Math.max(maxZ, clamp01(source[i + 5]));
            }
            source = new float[] { minX, minY, minZ, maxX, maxY, maxZ };
        }
        float[] kept = new float[source.length];
        int out = 0;
        for (int i = 0; i < source.length; i += 6) {
            float x0 = clamp01(source[i]);
            float y0 = clamp01(source[i + 1]);
            float z0 = clamp01(source[i + 2]);
            float x1 = clamp01(source[i + 3]);
            float y1 = clamp01(source[i + 4]);
            float z1 = clamp01(source[i + 5]);
            if (x0 >= x1 || y0 >= y1 || z0 >= z1) continue;
            if (x0 == 0.0F && y0 == 0.0F && z0 == 0.0F && x1 == 1.0F && y1 == 1.0F && z1 == 1.0F) return 0;
            kept[out++] = x0;
            kept[out++] = y0;
            kept[out++] = z0;
            kept[out++] = x1;
            kept[out++] = y1;
            kept[out++] = z1;
        }
        if (out == 0) return 0;
        return this.internShape(out == kept.length ? kept : Arrays.copyOf(kept, out));
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v) || v <= 0.0F) return 0.0F;
        return v >= 1.0F ? 1.0F : v;
    }

    public int leaves(int rawId, int metadata, float[] average, int constantTint) {
        this.requireOwner();
        long key = key(rawId, metadata);
        int existing = this.existingId(key);
        if (existing != 0) return existing;
        checkAverage(average);
        if (constantTint < -1 || constantTint > 0xFFFFFF)
            throw new IllegalArgumentException("Invalid constant foliage tint");
        FaceColor face = new FaceColor();
        face.add(average, 0);
        return this.commit(key, face, face, 0, constantTint, constantTint == -1 ? TINT_FOLIAGE : TINT_NONE);
    }

    public int grass(int rawId, int metadata, int context, float[] top, float[] side, float @Nullable [] overlay) {
        this.requireOwner();
        if (context != GrassContext.NORMAL && context != GrassContext.SNOWY)
            throw new IllegalArgumentException("Grass requires an explicit normal or snowy context");
        long key = key(rawId, metadata, context);
        int existing = this.existingId(key);
        if (existing != 0) return existing;
        checkFace(top);
        checkFace(side);
        FaceColor topFace = new FaceColor();
        FaceColor sideFace = new FaceColor();
        topFace.add(top, 0);
        sideFace.add(side, -1);
        if (context == GrassContext.NORMAL) {
            Objects.requireNonNull(overlay, "overlay");
            if (overlay.length != 4 || !Float.isFinite(overlay[3]) || overlay[3] < 0 || overlay[3] > 1)
                throw new IllegalArgumentException("Invalid grass overlay coverage");
            for (int i = 0; i < 3; i++) if (!Float.isFinite(overlay[i]) || overlay[i] < 0 || overlay[i] > 1)
                throw new IllegalArgumentException("Invalid grass overlay colour");
            sideFace.add(overlay, 0);
        } else if (overlay != null) throw new IllegalArgumentException("Snowy sides cannot carry a tinted overlay");
        return this.commit(key, topFace, sideFace, 0, -1, TINT_GRASS);
    }

    public int water(int rawId, int metadata, float[] average) {
        this.requireOwner();
        if (metadata < 0 || metadata > 15) throw new IllegalArgumentException("Invalid vanilla water metadata");
        long key = key(rawId, metadata);
        int existing = this.existingId(key);
        if (existing != 0) return existing;
        checkAverage(average);
        FaceColor face = new FaceColor();
        face.add(average, 0);
        return this.commit(key, face, face, 0, -1, TINT_WATER, WATER);
    }

    public int grassPlant(int rawId, int metadata, float[] average) {
        this.requireOwner();
        if (metadata != 1 && metadata != 2) throw new IllegalArgumentException("Invalid grass or fern metadata");
        long key = key(rawId, metadata);
        int existing = this.existingId(key);
        if (existing != 0) return existing;
        checkAverage(average);
        FaceColor face = new FaceColor();
        face.add(average, 0);
        return this.commit(key, face, face, 0, -1, TINT_GRASS, PLANT);
    }

    public int snowLayer(int rawId, int metadata, float[] average) {
        this.requireOwner();
        if (metadata < 0 || metadata > 7) throw new IllegalArgumentException("Invalid snow layer metadata");
        long key = key(rawId, metadata);
        int existing = this.existingId(key);
        if (existing != 0) return existing;
        checkFace(average);
        if (this.next == this.kind.length) return -1;
        int shapeIndex = metadata == 7 ? 0 : this.internShape(new float[] { 0, 0, 0, 1, (metadata + 1) / 8F, 1 });
        FaceColor face = new FaceColor();
        face.add(average, -1);
        return this.commit(key, face, face, 0, -1, TINT_NONE, SOLID, shapeIndex);
    }

    private int existingId(long key) {
        if (!this.active) return -1;
        return this.ids.getOrDefault(key, 0);
    }

    private int commit(long key, FaceColor top, FaceColor side, int emission, int constantTint, byte tint) {
        return this.commit(key, top, side, emission, constantTint, tint, SOLID);
    }

    private int commit(long key, FaceColor top, FaceColor side, int emission, int constantTint, byte tint, byte kind) {
        return this.commit(key, top, side, emission, constantTint, tint, kind, 0);
    }

    private int commit(long key, FaceColor top, FaceColor side, int emission, int constantTint, byte tint, byte kind,
        int shapeIndex) {
        if (this.next == this.kind.length) return -1;
        int id = this.next;
        this.setColours(id, top, side);
        if (kind == WATER) {
            this.top[id] = this.topTinted[id];
            this.side[id] = this.sideTinted[id];
        }
        this.emission[id] = (byte) emission;
        this.constantTint[id] = constantTint;
        this.tint[id] = tint;
        this.shape[id] = shapeIndex;
        this.publish(id, kind);
        this.ids.put(key, id);
        this.next++;
        return id;
    }

    private static void checkFace(float[] average) {
        checkAverage(average);
        if (average[3] != 1.0F) throw new IllegalArgumentException("Only complete opaque faces are supported");
    }

    private static void checkAverage(float[] average) {
        Objects.requireNonNull(average, "average");
        if (average.length != 4 || !Float.isFinite(average[3]) || average[3] <= 0 || average[3] > 1)
            throw new IllegalArgumentException("Invalid cutout coverage");
        for (int i = 0; i < 3; i++) {
            if (!Float.isFinite(average[i]) || average[i] < 0 || average[i] > 1)
                throw new IllegalArgumentException("Invalid average colour");
        }
    }

    public void invalidate() {
        this.requireOwner();
        this.active = false;
        this.ids.clear();
    }

    @Override
    protected void make(int id) {
        throw new IllegalStateException("Appearance must be explicitly prepared before worker use");
    }
}
