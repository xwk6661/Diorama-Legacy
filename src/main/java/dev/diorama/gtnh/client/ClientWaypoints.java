package dev.diorama.gtnh.client;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.GuiGameOver;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.resources.I18n;
import net.minecraft.util.math.MathHelper;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

import dev.diorama.gtnh.client.LegacyWaypointBook.Point;

/** Client-world waypoint session with singleplayer/multiplayer persistence and automatic death waypoints. */
final class ClientWaypoints {

    private static final Logger LOG = LogManager.getLogger("Diorama");
    private static final DateTimeFormatter DEATH_TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static @Nullable ClientWaypoints current;
    private static boolean wasDead;
    private static @Nullable WorldClient lastDeathWorld;

    private final WorldClient world;
    private final int dimensionId;
    private final @Nullable Path file;
    private final boolean sessionLocked;
    private long lock;
    private boolean unavailable;
    private LegacyWaypointBook book = new LegacyWaypointBook();

    private ClientWaypoints(Minecraft mc, WorldClient world, ClientMapDimension dimension) {
        this.world = world;
        this.dimensionId = dimension.id();
        Path save = ClientPreviewStorage.savePath(mc, world);
        this.file = ClientPreviewStorage.waypointFile(mc, world);
        this.sessionLocked = save != null;
        if (this.file == null) {
            this.unavailable = mc.isIntegratedServerRunning();
            return;
        }
        try {
            if (this.sessionLocked) {
                try (DataInputStream input = new DataInputStream(Files.newInputStream(save.resolve("session.lock")))) {
                    this.lock = input.readLong();
                    if (input.read() != -1) throw new IOException("Invalid save session lock");
                }
                this.book = LegacyWaypointBook.load(this.file, this.lock);
            } else {
                this.book = LegacyWaypointBook.loadUnchecked(this.file);
            }
        } catch (IOException failure) {
            this.unavailable = true;
            LOG.warn("Could not open Diorama waypoints; existing data will be left untouched", failure);
        }
    }

    static boolean supported(@Nullable WorldClient world) {
        return ClientMapDimension.of(world) != null;
    }

    static void observe(Minecraft mc) {
        if (current != null && !current.valid(mc)) current = null;
        ClientMapDimension dimension = ClientMapDimension.of(mc.world);
        if (current == null && dimension != null && mc.player != null) {
            if (mc.isIntegratedServerRunning() && mc.getIntegratedServer() == null) return;
            current = new ClientWaypoints(mc, mc.world, dimension);
        }
    }

    static void tick(Minecraft mc) {
        observe(mc);
        if (mc.world != lastDeathWorld) {
            lastDeathWorld = mc.world;
            wasDead = false;
        }
        EntityPlayerSP player = mc.player;
        if (player == null || mc.world == null) {
            wasDead = false;
            return;
        }
        boolean dead = player.isDead || player.getHealth() <= 0.0F || mc.currentScreen instanceof GuiGameOver;
        if (dead && !wasDead && ClientMinimap.options().deathWaypoints) {
            recordDeath(mc, player);
        }
        wasDead = dead;
    }

    private static void recordDeath(Minecraft mc, EntityPlayerSP player) {
        ClientWaypoints session = active(mc);
        if (session == null || !session.writable()) return;
        if (session.points().size() >= LegacyWaypointBook.MAX_POINTS) return;
        int x = MathHelper.floor(player.posX);
        int y = MathHelper.clamp(MathHelper.floor(player.getEntityBoundingBox().minY), 0, 255);
        int z = MathHelper.floor(player.posZ);
        String name = I18n.format("diorama.waypoint.death", LocalTime.now().format(DEATH_TIME));
        if (name.length() > LegacyWaypointBook.MAX_NAME) {
            int cut = LegacyWaypointBook.MAX_NAME;
            if (cut > 0 && Character.isHighSurrogate(name.charAt(cut - 1))) cut--;
            name = name.substring(0, cut);
        }
        Point death;
        try {
            death = new Point(name, x, y, z, true, 0xFFE5484D);
        } catch (IllegalArgumentException outOfBounds) {
            LOG.warn("Skipping death waypoint with invalid coordinates/name", outOfBounds);
            return;
        }
        session.change(mc, book -> {
            if (book.points().size() < LegacyWaypointBook.MAX_POINTS) book.add(death);
        });
    }

    static @Nullable ClientWaypoints active(Minecraft mc) {
        ClientWaypoints session = current;
        return session != null && session.valid(mc) ? session : null;
    }

    static List<Point> visibleBook(Minecraft mc) {
        ClientWaypoints session = active(mc);
        return session == null ? List.of() : session.points();
    }

    boolean valid(Minecraft mc) {
        if (current != this || mc.world != world) return false;
        ClientMapDimension dimension = ClientMapDimension.of(world);
        return dimension != null && dimension.id() == dimensionId;
    }

    List<Point> points() {
        return book.points();
    }

    boolean writable() {
        return !unavailable;
    }

    boolean sessionOnly() {
        return file == null && !unavailable;
    }

    boolean change(Minecraft mc, Consumer<LegacyWaypointBook> edit) {
        if (!valid(mc) || unavailable) return false;
        LegacyWaypointBook updated = new LegacyWaypointBook();
        for (Point point : points()) updated.add(point);
        edit.accept(updated);
        if (file != null) {
            try {
                if (sessionLocked) updated.save(file, lock);
                else updated.saveUnchecked(file);
            } catch (IOException failure) {
                LOG.warn("Could not save Diorama waypoints", failure);
                return false;
            }
        }
        book = updated;
        return true;
    }
}
