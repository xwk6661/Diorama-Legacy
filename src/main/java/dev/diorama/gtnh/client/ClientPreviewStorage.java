package dev.diorama.gtnh.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.server.integrated.IntegratedServer;

import org.jspecify.annotations.Nullable;

import dev.diorama.Facing;
import dev.diorama.MapStyle;
import dev.diorama.gtnh.capture.PreviewTileStore;

/**
 * Resolves singleplayer (session-locked save subdir) and multiplayer (server-keyed dir under
 * .minecraft/diorama/multiplayer/) tile and waypoint storage across all dimensions, facings, and styles.
 */
final class ClientPreviewStorage {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private ClientPreviewStorage() {}

    static @Nullable PreviewTileStore forWorld(Minecraft minecraft, WorldClient world) {
        return forWorld(minecraft, world, Facing.NORTH, MapStyle.DEFAULT);
    }

    static @Nullable PreviewTileStore forWorld(Minecraft minecraft, WorldClient world, Facing facing, MapStyle style) {
        ClientMapDimension dimension = ClientMapDimension.of(world);
        if (dimension == null) return null;
        String profile = profileSuffix(facing, style);
        Path save = integratedSavePath(minecraft, world);
        if (save != null) {
            try {
                return PreviewTileStore.forSave(save, dimension.suffix(), profile);
            } catch (IOException invalid) {
                return null;
            }
        }
        Path mp = multiplayerRoot(minecraft, world, dimension.suffix(), profile);
        return mp == null ? null : new PreviewTileStore(mp);
    }

    static @Nullable Path waypointFile(Minecraft minecraft, WorldClient world) {
        ClientMapDimension dimension = ClientMapDimension.of(world);
        if (dimension == null) return null;
        Path save = integratedSavePath(minecraft, world);
        if (save != null) {
            return save.resolve("diorama-waypoints-v1-" + dimension.suffix() + ".dat");
        }
        Path mp = multiplayerRoot(minecraft, world, dimension.suffix(), "");
        return mp == null ? null : mp.resolve("waypoints.dwp");
    }

    static String profileSuffix(Facing facing, MapStyle style) {
        if (facing == Facing.NORTH && style == MapStyle.DEFAULT) return "";
        return sanitize(facing.name().toLowerCase(Locale.ROOT)) + "_" + sanitize(style.name().toLowerCase(Locale.ROOT));
    }

    static @Nullable Path savePath(Minecraft minecraft, WorldClient world) {
        return ClientMapDimension.of(world) == null ? null : integratedSavePath(minecraft, world);
    }

    private static String normalizeServerIp(String rawIp) {
        String ip = rawIp.trim().toLowerCase(Locale.ROOT);
        if (ip.endsWith(":25565")) {
            ip = ip.substring(0, ip.length() - 6);
        }
        return ip;
    }

    private static @Nullable Path multiplayerRoot(Minecraft minecraft, WorldClient world, String dimensionSuffix,
        String profile) {
        if (minecraft.world != world || minecraft.isIntegratedServerRunning()) return null;
        if (minecraft.getConnection() == null) return null;
        ServerData data = minecraft.getCurrentServerData();
        String rawIp = data != null && data.serverIP != null ? normalizeServerIp(data.serverIP) : "";
        if (rawIp.isEmpty()) return null;
        String serverKey = sanitize(rawIp) + "-" + shortHash("server:" + rawIp);
        Path dir = minecraft.gameDir.toPath()
            .resolve("diorama")
            .resolve("multiplayer")
            .resolve(serverKey)
            .resolve(dimensionSuffix);
        return profile.isEmpty() ? dir : dir.resolve(profile);
    }

    private static String sanitize(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String out = sb.toString();
        if (out.isEmpty() || out.equals(".") || out.equals("..")) return "world";
        return out.length() > 48 ? out.substring(0, 48) : out;
    }

    private static String shortHash(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            char[] hex = new char[8];
            for (int i = 0; i < 4; i++) {
                int b = digest[i] & 0xFF;
                hex[i * 2] = HEX[b >>> 4];
                hex[i * 2 + 1] = HEX[b & 0x0F];
            }
            return new String(hex);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private static @Nullable Path integratedSavePath(Minecraft minecraft, WorldClient world) {
        if (minecraft.world != world || !minecraft.isIntegratedServerRunning()) return null;
        IntegratedServer server = minecraft.getIntegratedServer();
        if (server == null) return null;
        String folder = server.getFolderName();
        if (folder == null || folder.isEmpty()) return null;
        try {
            Path name = Paths.get(folder);
            if (name.getRoot() != null || name.getNameCount() != 1
                || !name.toString().equals(folder)
                || folder.equals(".")
                || folder.equals("..")
                || folder.indexOf('/') >= 0
                || folder.indexOf('\\') >= 0) return null;
            return minecraft.gameDir.toPath()
                .resolve("saves")
                .resolve(name);
        } catch (InvalidPathException invalid) {
            return null;
        }
    }
}
