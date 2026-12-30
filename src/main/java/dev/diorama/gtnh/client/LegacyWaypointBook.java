package dev.diorama.gtnh.client;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Bounded waypoints per dimension; supports both session-locked singleplayer and multiplayer files. */
final class LegacyWaypointBook {

    static final int MAX_POINTS = 128;
    static final int MAX_NAME = 48;
    private static final int MAX_NAME_BYTES = MAX_NAME * 3;
    private static final int COORD_LIMIT = 29_999_984;
    private static final int MAGIC_V1 = 0x44575031; // DWP1
    private static final int MAGIC_V2 = 0x44575032; // DWP2 (adds ARGB color int)
    private static final int MAX_FILE_BYTES = 6 + MAX_POINTS * (19 + MAX_NAME_BYTES);

    /** Upstream-aligned 16-color waypoint palette (0xFFRRGGBB). */
    static final int[] PALETTE = {
        0xFFFFC53D, // Gold
        0xFFE5484D, // Crimson
        0xFFFF7A59, // Coral
        0xFFF5A623, // Amber
        0xFFA3E635, // Lime
        0xFF34D399, // Emerald
        0xFF2DD4BF, // Teal
        0xFF38BDF8, // Cyan
        0xFF60A5FA, // Sky
        0xFF4F7CFF, // Cobalt
        0xFF818CF8, // Indigo
        0xFFA78BFA, // Violet
        0xFFE879F9, // Magenta
        0xFFF472B6, // Rose
        0xFFCBD5E1, // Silver
        0xFFFFFFFF  // White
    };

    static final String[] PALETTE_KEYS = {
        "gold", "crimson", "coral", "amber", "lime", "emerald", "teal", "cyan",
        "sky", "cobalt", "indigo", "violet", "magenta", "rose", "silver", "white"
    };

    static int paletteIndex(int color) {
        int rgb = color & 0xFFFFFF;
        for (int i = 0; i < PALETTE.length; i++) {
            if ((PALETTE[i] & 0xFFFFFF) == rgb) return i;
        }
        return 0;
    }

    static boolean isDeathName(String name) {
        return name != null && (name.startsWith("Death") || name.startsWith("死亡"));
    }
    private List<Point> points = List.of();

    LegacyWaypointBook() {}

    List<Point> points() {
        return points;
    }

    void add(Point point) {
        if (points.size() >= MAX_POINTS) throw new IllegalStateException("Waypoint capacity reached");
        List<Point> next = new ArrayList<>(points);
        next.add(Objects.requireNonNull(point));
        points = List.copyOf(next);
    }

    void replace(int index, Point point) {
        List<Point> next = new ArrayList<>(points);
        next.set(index, Objects.requireNonNull(point));
        points = List.copyOf(next);
    }

    void remove(int index) {
        List<Point> next = new ArrayList<>(points);
        next.remove(index);
        points = List.copyOf(next);
    }

    record Point(String name, int x, int y, int z, boolean enabled, int color) {

        Point(String name, int x, int y, int z, boolean enabled) {
            this(name, x, y, z, enabled, 0);
        }

        /** Resolved 0xFFRRGGBB display color (custom color if set, else crimson for death points or gold). */
        int displayColor() {
            if ((color & 0xFFFFFF) != 0) return 0xFF000000 | (color & 0xFFFFFF);
            return isDeathName(name) ? 0xFFE5484D : 0xFFFFC53D;
        }

        Point {
            if (name == null || name.isEmpty() || name.length() > MAX_NAME)
                throw new IllegalArgumentException("Invalid waypoint name length");
            boolean nonBlank = false;
            for (int i = 0; i < name.length();) {
                int cp = name.codePointAt(i);
                if (Character.isISOControl(cp) || cp == 0x00A7 || (cp >= 0xD800 && cp <= 0xDFFF))
                    throw new IllegalArgumentException("Invalid waypoint name character");
                if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) nonBlank = true;
                i += Character.charCount(cp);
            }
            if (!nonBlank) throw new IllegalArgumentException("Blank waypoint name");
            if (x < -COORD_LIMIT || x >= COORD_LIMIT || z < -COORD_LIMIT || z >= COORD_LIMIT || y < 0 || y > 255)
                throw new IllegalArgumentException("Waypoint outside supported coordinates");
        }
    }

    static LegacyWaypointBook load(Path file, long lock) throws IOException {
        Path target = target(file);
        return readCurrent(target, lock);
    }

    static LegacyWaypointBook loadUnchecked(Path file) throws IOException {
        return read(target(file));
    }

    void save(Path file, long lock) throws IOException {
        Path target = target(file);
        if (readCurrent(target, lock).points.equals(points)) return;
        Path temp = Files.createTempFile(target.getParent(), "diorama-waypoints-", ".tmp");
        try {
            writePoints(temp, points);
            checkSession(target, lock);
            moveReplacing(temp, target);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException | RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    void saveUnchecked(Path file) throws IOException {
        Path target = target(file);
        if (read(target).points.equals(points)) return;
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), "diorama-waypoints-", ".tmp");
        try {
            writePoints(temp, points);
            moveReplacing(temp, target);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException | RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void writePoints(Path temp, List<Point> points) throws IOException {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
            out.writeInt(MAGIC_V2);
            out.writeShort(points.size());
            for (Point point : points) {
                byte[] name = point.name.getBytes(StandardCharsets.UTF_8);
                out.writeShort(name.length);
                out.write(name);
                out.writeInt(point.x);
                out.writeInt(point.y);
                out.writeInt(point.z);
                out.writeBoolean(point.enabled);
                out.writeInt(point.color);
            }
        }
    }

    private static Path target(Path file) throws IOException {
        Path target = file.toAbsolutePath().normalize();
        if (target.getParent() == null || target.getFileName().toString().equalsIgnoreCase("session.lock"))
            throw new IOException("Expected a waypoint book path");
        return target;
    }

    private static void checkSession(Path file, long lock) throws IOException {
        Path sessionLock = file.resolveSibling("session.lock");
        BasicFileAttributes attributes = Files
            .readAttributes(sessionLock, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() != Long.BYTES)
            throw new IOException("Invalid save session lock");
        try (DataInputStream input = new DataInputStream(Files.newInputStream(sessionLock, LinkOption.NOFOLLOW_LINKS))) {
            if (input.readLong() != lock || input.read() != -1) throw new IOException("Save session changed");
        }
    }

    private static LegacyWaypointBook readCurrent(Path file, long lock) throws IOException {
        checkSession(file, lock);
        LegacyWaypointBook result = read(file);
        checkSession(file, lock);
        return result;
    }

    private static LegacyWaypointBook read(Path file) throws IOException {
        LegacyWaypointBook book = new LegacyWaypointBook();
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return book;
        }
        if (!attributes.isRegularFile() || attributes.size() > MAX_FILE_BYTES)
            throw new IOException("Invalid waypoint book: " + file);
        try (DataInputStream in = new DataInputStream(
            new BufferedInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)))) {
            int magic = in.readInt();
            if (magic != MAGIC_V1 && magic != MAGIC_V2) throw new IOException("Unsupported waypoint book: " + file);
            int count = in.readUnsignedShort();
            if (count > MAX_POINTS) throw new IOException("Too many entries in waypoint book: " + file);
            List<Point> points = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int length = in.readUnsignedShort();
                if (length == 0 || length > MAX_NAME_BYTES) throw new IOException("Invalid waypoint name length");
                byte[] encoded = new byte[length];
                in.readFully(encoded);
                String name = StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(encoded))
                    .toString();
                int x = in.readInt(), y = in.readInt(), z = in.readInt(), enabled = in.readUnsignedByte();
                if (enabled > 1) throw new IOException("Invalid waypoint enabled flag");
                int color = (magic == MAGIC_V2) ? in.readInt() : 0;
                points.add(new Point(name, x, y, z, enabled != 0, color));
            }
            if (in.read() != -1) throw new IOException("Unexpected waypoint book tail: " + file);
            book.points = List.copyOf(points);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid waypoint book: " + file, invalid);
        }
        return book;
    }
}
