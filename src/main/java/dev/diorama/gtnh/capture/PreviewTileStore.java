package dev.diorama.gtnh.capture;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Objects;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import org.jspecify.annotations.Nullable;

import dev.diorama.Projection;
import dev.diorama.bake.TileKey;

/**
 * Detached, worker-only pixel storage supporting singleplayer (session-locked) and multiplayer
 * directories, across all vanilla dimensions, facings, and map styles.
 */
public final class PreviewTileStore {

    private static final int MAGIC = 0x4F4D5431;
    private static final int MAGIC_V2 = 0x4F4D5432;
    private static final int LIGHT_BYTES = dev.diorama.bake.BlockLight.EDGE * dev.diorama.bake.BlockLight.EDGE;

    public record StoredTile(int[] pixels, byte @Nullable [] blockLight) {}
    private static final int EDGE = Projection.TILE_PIXELS;
    private static final int PIXELS = EDGE * EDGE;
    private static final int BUFFER = 1 << 16;
    private static final long MAX_FILE_BYTES = (long) PIXELS * Integer.BYTES + BUFFER;

    private final Path root;
    private final @Nullable Path parentCacheDir;
    private final @Nullable Path sessionLock;
    private final long sessionId;

    /** Unbound directory for multiplayer servers or detached callers with their own lifetime guard. */
    public PreviewTileStore(Path identityRoot) {
        this(
            Objects.requireNonNull(identityRoot, "identityRoot")
                .toAbsolutePath()
                .normalize(),
            null,
            null,
            0);
    }

    private PreviewTileStore(Path root, @Nullable Path parentCacheDir, @Nullable Path sessionLock, long sessionId) {
        this.root = root;
        this.parentCacheDir = parentCacheDir;
        this.sessionLock = sessionLock;
        this.sessionId = sessionId;
    }

    public static PreviewTileStore forSave(Path directory) throws IOException {
        return forSave(directory, "overworld", "");
    }

    public static PreviewTileStore forSave(Path directory, String dimensionSuffix) throws IOException {
        return forSave(directory, dimensionSuffix, "");
    }

    /** Bind the dimension & profile cache to vanilla's session.lock at the integrated save root. */
    public static PreviewTileStore forSave(Path directory, String dimensionSuffix, String profileSuffix)
        throws IOException {
        if (!isValidDimensionSuffix(dimensionSuffix))
            throw new IllegalArgumentException("Expected a valid map dimension suffix: " + dimensionSuffix);
        Path save = directory.toAbsolutePath().normalize();
        Path lock = save.resolve("session.lock");
        Path base = save.resolve("diorama-terrain-preview-v1-" + dimensionSuffix);
        boolean hasProfile = profileSuffix != null && !profileSuffix.isEmpty();
        Path target = hasProfile ? base.resolve(profileSuffix) : base;
        return new PreviewTileStore(target, hasProfile ? base : null, lock, readSession(lock));
    }

    private static boolean isValidDimensionSuffix(@Nullable String suffix) {
        if ("overworld".equals(suffix) || "nether".equals(suffix) || "end".equals(suffix)) return true;
        if (suffix == null || !suffix.startsWith("dim_") || suffix.length() <= 4 || suffix.length() > 15) return false;
        String num = suffix.substring(4);
        try {
            return num.equals(Integer.toString(Integer.parseInt(num)));
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static long readSession(Path lock) throws IOException {
        try (DataInputStream in = new DataInputStream(Files.newInputStream(lock))) {
            long id = in.readLong();
            if (in.read() != -1) throw new IOException("Invalid save session lock");
            return id;
        }
    }

    private void checkSession() throws IOException {
        if (this.sessionLock != null && readSession(this.sessionLock) != this.sessionId)
            throw new IOException("Save session changed");
    }

    /** Missing is null; corruption, a stale save, or unsupported contents are errors. */
    public int @Nullable [] read(TileKey key) throws IOException {
        StoredTile tile = this.readWithLight(key);
        return tile == null ? null : tile.pixels();
    }

    public @Nullable StoredTile readWithLight(TileKey key) throws IOException {
        this.checkSession();
        StoredTile tile = readStored(this.file(key));
        this.checkSession();
        return tile;
    }

    /** Writes an accepted, already merged tile atomically. */
    public void write(TileKey key, int @Nullable [] pixels) throws IOException {
        this.writeWithLight(key, pixels, null);
    }

    public void writeWithLight(TileKey key, int @Nullable [] pixels, byte @Nullable [] blockLight) throws IOException {
        Path file = this.file(key);
        checkLength(pixels);
        if (!known(pixels)) return;
        byte[] saveLight = (blockLight != null && blockLight.length == LIGHT_BYTES && dev.diorama.bake.BlockLight.any(blockLight))
            ? blockLight : null;
        StoredTile previous = this.readWithLight(key);
        if (previous != null && Arrays.equals(previous.pixels(), pixels)
            && Arrays.equals(previous.blockLight(), saveLight)) return;

        if (this.sessionLock == null) {
            Files.createDirectories(file.getParent());
        } else {
            // Never create the save directory (or any of its ancestors) from a pending write.
            if (this.parentCacheDir != null) makeCacheDirectory(this.parentCacheDir);
            makeCacheDirectory(this.root);
            if (key.lod() == 1) makeCacheDirectory(file.getParent());
            this.checkSession();
        }
        Path temp = Files.createTempFile(file.getParent(), "preview-", ".tmp");
        try {
            try (DataOutputStream data = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                data.writeInt(saveLight != null ? MAGIC_V2 : MAGIC);
                data.writeInt(EDGE);
                try (DeflaterOutputStream zipped = new DeflaterOutputStream(data)) {
                    ByteBuffer buffer = buffer();
                    int stride = BUFFER / Integer.BYTES;
                    for (int offset = 0; offset < PIXELS; offset += stride) {
                        int count = Math.min(stride, PIXELS - offset);
                        buffer.asIntBuffer().put(pixels, offset, count);
                        zipped.write(buffer.array(), 0, count * Integer.BYTES);
                    }
                    if (saveLight != null) {
                        zipped.write(saveLight, 0, LIGHT_BYTES);
                    }
                }
            }
            this.checkSession();
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException | RuntimeException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    public static int @Nullable [] retain(int @Nullable [] history, int @Nullable [] fresh) {
        checkLength(history);
        checkLength(fresh);
        if (!known(fresh)) return known(history) ? history : null;
        if (history == null) return fresh;
        int[] merged = fresh;
        for (int i = 0; i < PIXELS; i++) {
            if ((fresh[i] >>> 24) == 0 && (history[i] >>> 24) != 0) {
                if (merged == fresh) merged = fresh.clone();
                merged[i] = history[i];
            }
        }
        return merged;
    }

    private static void makeCacheDirectory(Path dir) throws IOException {
        try {
            Files.createDirectory(dir);
        } catch (FileAlreadyExistsException exists) {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) throw exists;
        }
    }

    private Path file(TileKey key) {
        if (key.layer() != TileKey.SURFACE || (key.lod() != 0 && key.lod() != 1))
            throw new IllegalArgumentException("Expected surface LOD0 or LOD1 tile");
        Path folder = key.lod() == 0 ? this.root : this.root.resolve("lod1");
        return folder.resolve(key.tileU() + "_" + key.tileV() + ".omt");
    }

    private static @Nullable StoredTile readStored(Path file) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException absent) {
            return null;
        }
        if (!attributes.isRegularFile() || attributes.size() > MAX_FILE_BYTES)
            throw new IOException("Invalid preview tile file: " + file);
        try (DataInputStream data = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            int magic = data.readInt();
            if ((magic != MAGIC && magic != MAGIC_V2) || data.readInt() != EDGE)
                throw new IOException("Unsupported OMT preview header: " + file);
            try (PixelStream zipped = new PixelStream(data); DataInputStream raster = new DataInputStream(zipped)) {
                ByteBuffer buffer = buffer();
                int[] pixels = new int[PIXELS];
                int stride = BUFFER / Integer.BYTES;
                for (int offset = 0; offset < PIXELS; offset += stride) {
                    int count = Math.min(stride, PIXELS - offset);
                    raster.readFully(buffer.array(), 0, count * Integer.BYTES);
                    buffer.asIntBuffer().get(pixels, offset, count);
                }
                byte[] light = null;
                if (magic == MAGIC_V2) {
                    light = new byte[LIGHT_BYTES];
                    raster.readFully(light, 0, LIGHT_BYTES);
                }
                if (!zipped.exactEnd()) throw new IOException("Unsupported or damaged preview tile tail: " + file);
                return new StoredTile(pixels, light);
            }
        }
    }

    private static ByteBuffer buffer() {
        return ByteBuffer.allocate(BUFFER).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void checkLength(int @Nullable [] pixels) {
        if (pixels != null && pixels.length != PIXELS)
            throw new IllegalArgumentException("Invalid preview raster length");
    }

    private static boolean known(int @Nullable [] pixels) {
        if (pixels != null) for (int pixel : pixels) if ((pixel >>> 24) != 0) return true;
        return false;
    }

    private static final class PixelStream extends InflaterInputStream {

        private PixelStream(InputStream in) {
            super(in);
        }

        private boolean exactEnd() throws IOException {
            return this.read() == -1 && this.inf.finished() && this.inf.getRemaining() == 0 && this.in.read() == -1;
        }
    }
}
