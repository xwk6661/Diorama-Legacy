package dev.diorama.gtnh.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

import dev.diorama.Facing;
import dev.diorama.MapStyle;

/** Client-wide display, waypoint, radar, and map preferences mirroring upstream Diorama settings. */
final class MinimapOptions {

    enum Corner {
        TOP_RIGHT,
        TOP_LEFT,
        BOTTOM_RIGHT,
        BOTTOM_LEFT;

        Corner next() {
            Corner[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }

        static Corner of(String name) {
            if (name != null) {
                for (Corner c : values()) {
                    if (c.name().equalsIgnoreCase(name)) return c;
                }
            }
            return TOP_RIGHT;
        }
    }

    enum RadarStyle {
        HEADS,
        FRAMED,
        DOTS;

        RadarStyle next() {
            RadarStyle[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }

        static RadarStyle of(String name) {
            if (name != null) {
                for (RadarStyle s : values()) {
                    if (s.name().equalsIgnoreCase(name)) return s;
                }
            }
            return HEADS;
        }
    }

    enum DayNight {
        FOLLOW,
        DAY,
        NIGHT;

        DayNight next() {
            DayNight[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }

        static DayNight of(String name) {
            if (name != null) {
                for (DayNight d : values()) {
                    if (d.name().equalsIgnoreCase(name)) return d;
                }
            }
            return FOLLOW;
        }
    }

    static final double[] ZOOMS = { 0.1875, 0.25, 0.375, 0.5, 0.75, 1.0, 1.5, 2.0, 3.0, 4.0 };
    static final int DEFAULT_ZOOM_INDEX = 7;
    static final int[] SIZES = { 64, 80, 96, 112, 128, 160, 192 };
    static final int DEFAULT_SIZE = 96;
    static final int[] OPACITIES = { 40, 60, 80, 100 };

    static final MapStyle[] STYLES = {
        MapStyle.DEFAULT,
        MapStyle.FLAT,
        MapStyle.DEFAULT.withName("Steeper camera").withPitch(MapStyle.BASELINE.pitchDegrees()),
        MapStyle.DEFAULT.withName("Soft light").withLight(MapStyle.BASELINE.ambient(), MapStyle.BASELINE.sunStrength()),
        MapStyle.DEFAULT.withName("No height shade").withHeightShade(0),
        MapStyle.DEFAULT.withName("Neutral colour").withGrade(
            MapStyle.BASELINE.saturation(),
            MapStyle.BASELINE.exposure(),
            MapStyle.BASELINE.sunTint(),
            MapStyle.BASELINE.shadowTint())
    };
    static final String[] STYLE_KEYS = { "default", "flat", "steeper", "soft_light", "no_height", "neutral" };

    private final Path file;
    boolean visible = true;
    boolean coordinates = true;
    boolean biome = true;
    boolean lockNorth = true;
    boolean waypointsInWorld = true;
    boolean waypointBeams = true;
    boolean deathWaypoints = true;
    boolean radar = true;
    RadarStyle radarStyle = RadarStyle.HEADS;
    DayNight dayNight = DayNight.FOLLOW;
    boolean autoCaves = true;
    boolean allowTeleport = true;
    Corner corner = Corner.TOP_RIGHT;
    Facing facing = Facing.NORTH;
    private int size = DEFAULT_SIZE;
    private int zoomIndex = DEFAULT_ZOOM_INDEX;
    private int opacity = 100;
    private int styleIndex = 0;

    MinimapOptions(Path file) {
        this.file = file.toAbsolutePath();
    }

    int size() {
        return size;
    }

    void cycleSize() {
        for (int i = 0; i < SIZES.length; i++) {
            if (SIZES[i] == size) {
                size = SIZES[(i + 1) % SIZES.length];
                return;
            }
        }
        size = DEFAULT_SIZE;
    }

    double pixelsPerBlock() {
        return ZOOMS[zoomIndex];
    }

    int zoomIndex() {
        return zoomIndex;
    }

    boolean zoomIn() {
        if (zoomIndex < ZOOMS.length - 1) {
            zoomIndex++;
            return true;
        }
        return false;
    }

    boolean zoomOut() {
        if (zoomIndex > 0) {
            zoomIndex--;
            return true;
        }
        return false;
    }

    void cycleZoom() {
        zoomIndex = (zoomIndex + 1) % ZOOMS.length;
    }

    String zoomLabel() {
        double z = pixelsPerBlock();
        if (z >= 1.0 && z == Math.floor(z)) return ((int) z) + "x";
        return String.format(java.util.Locale.ROOT, "%.2gx", z);
    }

    int opacity() {
        return opacity;
    }

    void cycleOpacity() {
        for (int i = 0; i < OPACITIES.length; i++) {
            if (OPACITIES[i] == opacity) {
                opacity = OPACITIES[(i + 1) % OPACITIES.length];
                return;
            }
        }
        opacity = 100;
    }

    MapStyle style() {
        return STYLES[styleIndex];
    }

    String styleKey() {
        return STYLE_KEYS[styleIndex];
    }

    void cycleStyle() {
        styleIndex = (styleIndex + 1) % STYLES.length;
    }

    void load() throws IOException {
        Properties props = new Properties();
        try (InputStream input = Files.newInputStream(file)) {
            props.load(input);
        } catch (NoSuchFileException missing) {
            return;
        }
        visible = !"false".equalsIgnoreCase(props.getProperty("visible"));
        coordinates = !"false".equalsIgnoreCase(props.getProperty("coordinates"));
        biome = !"false".equalsIgnoreCase(props.getProperty("biome"));
        lockNorth = !"false".equalsIgnoreCase(props.getProperty("lockNorth"));
        waypointsInWorld = !"false".equalsIgnoreCase(props.getProperty("waypointsInWorld"));
        waypointBeams = !"false".equalsIgnoreCase(props.getProperty("waypointBeams"));
        deathWaypoints = !"false".equalsIgnoreCase(props.getProperty("deathWaypoints"));
        radar = !"false".equalsIgnoreCase(props.getProperty("radar"));
        radarStyle = RadarStyle.of(props.getProperty("radarStyle"));
        dayNight = DayNight.of(props.getProperty("dayNight"));
        autoCaves = !"false".equalsIgnoreCase(props.getProperty("autoCaves"));
        allowTeleport = !"false".equalsIgnoreCase(props.getProperty("allowTeleport"));
        corner = Corner.of(props.getProperty("corner"));
        facing = Facing.of(props.getProperty("facing", "north"));
        size = parseClosest(props.getProperty("size"), SIZES, DEFAULT_SIZE);
        opacity = parseClosest(props.getProperty("opacity"), OPACITIES, 100);
        try {
            int zi = Integer.parseInt(props.getProperty("zoomIndex", Integer.toString(DEFAULT_ZOOM_INDEX)));
            zoomIndex = Math.max(0, Math.min(ZOOMS.length - 1, zi));
        } catch (NumberFormatException ignored) {
            zoomIndex = DEFAULT_ZOOM_INDEX;
        }
        String sk = props.getProperty("style", "default");
        styleIndex = 0;
        for (int i = 0; i < STYLE_KEYS.length; i++) {
            if (STYLE_KEYS[i].equalsIgnoreCase(sk)) {
                styleIndex = i;
                break;
            }
        }
    }

    private static int parseClosest(String raw, int[] allowed, int fallback) {
        if (raw == null) return fallback;
        try {
            int v = Integer.parseInt(raw.trim());
            for (int a : allowed) if (a == v) return a;
        } catch (NumberFormatException ignored) {}
        return fallback;
    }

    void save() throws IOException {
        Properties props = new Properties();
        props.setProperty("visible", Boolean.toString(visible));
        props.setProperty("coordinates", Boolean.toString(coordinates));
        props.setProperty("biome", Boolean.toString(biome));
        props.setProperty("lockNorth", Boolean.toString(lockNorth));
        props.setProperty("waypointsInWorld", Boolean.toString(waypointsInWorld));
        props.setProperty("waypointBeams", Boolean.toString(waypointBeams));
        props.setProperty("deathWaypoints", Boolean.toString(deathWaypoints));
        props.setProperty("radar", Boolean.toString(radar));
        props.setProperty("radarStyle", radarStyle.name());
        props.setProperty("dayNight", dayNight.name());
        props.setProperty("autoCaves", Boolean.toString(autoCaves));
        props.setProperty("allowTeleport", Boolean.toString(allowTeleport));
        props.setProperty("corner", corner.name());
        props.setProperty("facing", facing.id());
        props.setProperty("size", Integer.toString(size));
        props.setProperty("zoomIndex", Integer.toString(zoomIndex));
        props.setProperty("opacity", Integer.toString(opacity));
        props.setProperty("style", styleKey());
        Path parent = Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(parent, "diorama-minimap-", ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temp)) {
                props.store(output, "Diorama minimap display preferences");
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
