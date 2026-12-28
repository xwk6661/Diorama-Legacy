package dev.diorama.gtnh.client;

import java.io.IOException;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GLContext;

import dev.diorama.Facing;
import dev.diorama.MapStyle;
import dev.diorama.Projection;
import dev.diorama.bake.ChunkSource;
import dev.diorama.bake.BlockLight;
import dev.diorama.bake.Mipmaps;
import dev.diorama.bake.TileImage;
import dev.diorama.bake.TileKey;
import dev.diorama.gtnh.capture.PreviewOverview;
import dev.diorama.gtnh.capture.PreviewTileStore;
import dev.diorama.gtnh.capture.TerrainMetrics;
import dev.diorama.gtnh.capture.TerrainPreview;
import dev.diorama.gtnh.diagnostic.ProbePixels;

/**
 * Shared terrain session for HUD minimap and fullscreen map with full render-distance capture,
 * upstream dirty-tile coalescing, in-place DynamicTexture reuse, Nether roof, and full persistence.
 */
public final class ClientMinimap {

    private static final Logger LOG = LogManager.getLogger("Diorama");
    private static final int CACHE_TILES = 64;
    private static final int MAP_TILES = 24;
    private static final int OVERVIEW_TILES = 16;
    private static final int PATCH_FALLBACK = 160;
    private static final int PATCH_SIDE = Projection.TILE_PIXELS / TileImage.BLOCK;
    private static final int CAPTURES_PER_TICK = 8;
    private static final long QUIET_MS = 350L;
    private static final long MAX_WAIT_MS = 1500L;
    private static @Nullable ClientMinimap installed;

    private final Map<TileKey, CachedTile> tiles = new LinkedHashMap<>(CACHE_TILES + 1, 0.75f, true);
    private final Map<TileKey, CachedTile> overviews = new LinkedHashMap<>(OVERVIEW_TILES + 1, 0.75f, true);
    private final MinimapOptions options;
    private final SharedTileIo io = new SharedTileIo();
    private final BlockPos.MutableBlockPos biomePos = new BlockPos.MutableBlockPos();
    private boolean persistent;
    private boolean enlarged;
    private @Nullable WorldClient layerWorld;
    private boolean manualCave;
    private int layer = TileKey.SURFACE;
    private @Nullable WorldClient world;
    private ClientCaptureLifecycle.@Nullable Session session;
    private @Nullable TerrainWindow window;
    private MapStyle activeStyle = MapStyle.DEFAULT;
    private Facing activeFacing = Facing.NORTH;
    private float[] sunTint = MapStyle.DEFAULT.sunTint().clone();
    private float[] shadowTint = MapStyle.DEFAULT.shadowTint().clone();
    private int centerX, centerZ;
    private long textureGeneration;
    private final Map<TileKey, InFlightBake> inFlight = new LinkedHashMap<>();

    private static final class InFlightBake {
        final TerrainPreviewJob job;
        final long revision;
        final @Nullable BitSet patches;

        InFlightBake(TerrainPreviewJob job, long revision, @Nullable BitSet patches) {
            this.job = job;
            this.revision = revision;
            this.patches = patches;
        }
    }
    private @Nullable ProbeGlState drawing;
    private boolean updating;
    private @Nullable WorldClient lastFrameWorld;
    private TerrainMetrics.@Nullable FrameView lastFrameView;
    private long lastFrameStart;
    private int retryTicks;

    ClientMinimap(Path optionsFile) {
        options = new MinimapOptions(optionsFile);
        try {
            options.load();
        } catch (IOException | IllegalArgumentException failure) {
            LOG.warn("Could not read Diorama minimap options; using defaults", failure);
        }
        MapStyle.set(options.style());
        Projection.setFacing(options.facing);
        activeStyle = options.style();
        activeFacing = options.facing;
        sunTint = activeStyle.sunTint().clone();
        shadowTint = activeStyle.shadowTint().clone();
        installed = this;
    }

    private static final float[] NIGHT_MOON = { 0.27f, 0.33f, 0.49f };
    private static final float NIGHT_EASE_SECONDS = 1.5f;
    private static float nightShown = -1f;
    private static long nightShownAt;
    private static @Nullable WorldClient nightWorld;

    /** Matches upstream NightLook.amount: 0 by day, 1 at full night, smoothly eased over 1.5s. */
    static float nightAmount(Minecraft mc, int drawnLayer) {
        if (drawnLayer != TileKey.SURFACE || mc.world == null) return 0f;
        WorldClient w = mc.world;
        ClientMapDimension dim = ClientMapDimension.of(w);
        if (dim == null || !dim.surfaceTerrain() || !w.provider.hasSkyLight()) return 0f;
        MinimapOptions.DayNight mode = options().dayNight;
        if (mode == MinimapOptions.DayNight.DAY) return 0f;
        if (mode == MinimapOptions.DayNight.NIGHT) return 1f;
        // WorldClient in 1.12.2 never updates skylightSubtracted on tick (stays 0 from world creation);
        // compute live darkness from getSunBrightness(1.0f) (1.0 day -> 0.2 full night), matching EntityRenderer.
        float target = Math.max(0f, Math.min(1f, (1.0f - w.getSunBrightness(1.0f)) / 0.8f));
        long now = System.nanoTime();
        if (nightWorld != w || nightShown < 0f) {
            nightShown = target;
        } else {
            float step = Math.min(1f, (now - nightShownAt) / 1e9f / NIGHT_EASE_SECONDS);
            nightShown += (target - nightShown) * step;
        }
        nightWorld = w;
        nightShownAt = now;
        return nightShown;
    }

    static float nightTintR(float night) {
        return 1f + (NIGHT_MOON[0] - 1f) * night;
    }

    static float nightTintG(float night) {
        return 1f + (NIGHT_MOON[1] - 1f) * night;
    }

    static float nightTintB(float night) {
        return 1f + (NIGHT_MOON[2] - 1f) * night;
    }

    static MinimapOptions options() {
        return java.util.Objects.requireNonNull(installed).options;
    }

    static boolean saveOptions() {
        try {
            options().save();
            return true;
        } catch (IOException failure) {
            LOG.warn("Could not save Diorama minimap options", failure);
            return false;
        }
    }

    static void toggle() {
        MinimapOptions settings = options();
        settings.visible = !settings.visible;
        saveOptions();
    }

    static void zoomIn() {
        if (options().zoomIn()) saveOptions();
    }

    static void zoomOut() {
        if (options().zoomOut()) saveOptions();
    }

    static void toggleEnlarged() {
        if (installed != null) installed.enlarged = !installed.enlarged;
    }

    static void toggleWaypointsInWorld() {
        MinimapOptions settings = options();
        settings.waypointsInWorld = !settings.waypointsInWorld;
        saveOptions();
    }

    static void rotateFacing(Minecraft mc, int steps) {
        if (installed == null) return;
        MinimapOptions opt = installed.options;
        opt.facing = opt.facing.next(steps);
        saveOptions();
        installed.applyProjectionChange(mc);
    }

    static void applyStyle(Minecraft mc) {
        if (installed == null) return;
        installed.applyProjectionChange(mc);
    }

    private void applyProjectionChange(Minecraft mc) {
        MapStyle nextStyle = options.style();
        Facing nextFacing = options.facing;
        if (nextStyle == activeStyle && nextFacing == activeFacing) return;
        MapStyle.set(nextStyle);
        Projection.setFacing(nextFacing);
        activeStyle = nextStyle;
        activeFacing = nextFacing;
        sunTint = activeStyle.sunTint().clone();
        shadowTint = activeStyle.shadowTint().clone();
        clearTileCachesOnly();
        if (world != null && session != null) {
            ClientMapDimension dimension = ClientMapDimension.of(world);
            boolean canPersist = dimension != null && dimension.surfaceTerrain();
            PreviewTileStore store = canPersist
                ? ClientPreviewStorage.forWorld(mc, world, activeFacing, activeStyle) : null;
            io.reset(store);
            persistent = store != null;
        }
        if (mc.currentScreen instanceof SharedTerrainMapScreen map && map.belongsTo(mc.world)) {
            map.recenterToPlayer();
        }
    }

    static int layer(Minecraft mc) {
        ClientMinimap hud = installed;
        return hud != null && hud.layerWorld == mc.world ? hud.layer : TileKey.SURFACE;
    }

    static void toggleLayer(Minecraft mc) {
        ClientMinimap hud = installed;
        ClientMapDimension dimension = ClientMapDimension.of(mc.world);
        if (hud != null && dimension != null && dimension.surfaceTerrain()) {
            hud.observeLayer(mc);
            hud.manualCave = !hud.manualCave;
            hud.observeLayer(mc);
        }
    }

    private boolean autoCaveActive;
    private int autoCaveTicks;
    private final BlockPos.MutableBlockPos caveCheckPos = new BlockPos.MutableBlockPos();

    private boolean detectUnderground(WorldClient w, EntityPlayerSP player) {
        int px = MathHelper.floor(player.posX);
        int py = MathHelper.floor(player.getEntityBoundingBox().minY + 1.6);
        int pz = MathHelper.floor(player.posZ);
        if (py < 0 || py >= 254) return false;
        caveCheckPos.setPos(px, py, pz);
        if (w.canSeeSky(caveCheckPos)) return false;
        int sky = w.getLightFor(net.minecraft.world.EnumSkyBlock.SKY, caveCheckPos);
        if (autoCaveActive ? sky >= 10 : sky >= 5) return false;
        int covered = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int cx = px + dx;
                int cz = pz + dz;
                caveCheckPos.setPos(cx, py, cz);
                if (w.canSeeSky(caveCheckPos)) continue;
                int topY = Math.min(255, w.getHeight(cx, cz));
                int solidAbove = 0;
                for (int y = py + 1; y <= topY && solidAbove < 3; y++) {
                    caveCheckPos.setPos(cx, y, cz);
                    net.minecraft.block.state.IBlockState st = w.getBlockState(caveCheckPos);
                    net.minecraft.block.material.Material mat = st.getMaterial();
                    if (st.isOpaqueCube() && mat != net.minecraft.block.material.Material.LEAVES) {
                        solidAbove++;
                    }
                }
                if (solidAbove >= 3 || (sky == 0 && topY - py >= 4)) covered++;
            }
        }
        return autoCaveActive ? covered >= 3 : covered >= 7;
    }

    private void observeLayer(Minecraft mc) {
        if (layerWorld != mc.world) {
            layerWorld = mc.world;
            manualCave = false;
            autoCaveActive = false;
            autoCaveTicks = 0;
            layer = TileKey.SURFACE;
        }
        ClientMapDimension dimension = ClientMapDimension.of(mc.world);
        EntityPlayerSP player = mc.player;
        if (player != null && mc.world != null && dimension != null && dimension.surfaceTerrain()
            && options.autoCaves && !manualCave && mc.world.provider.hasSkyLight()) {
            boolean want = detectUnderground(mc.world, player);
            if (want != autoCaveActive) {
                if (++autoCaveTicks >= 4) {
                    autoCaveActive = want;
                    autoCaveTicks = 0;
                }
            } else {
                autoCaveTicks = 0;
            }
        } else {
            autoCaveActive = false;
            autoCaveTicks = 0;
        }
        int next = TileKey.SURFACE;
        if (player != null && dimension != null && (!dimension.surfaceTerrain() || manualCave || autoCaveActive)) {
            double feet = player.getEntityBoundingBox().minY;
            if (feet >= 0 && feet < 256) next = MinimapViewport.caveLayer(MathHelper.floor(feet), layer);
        }
        if (next != layer) {
            layer = next;
            discardJob();
        }
    }

    static void frameStart(Minecraft mc) {
        ClientMinimap hud = installed;
        if (!TerrainMetrics.ENABLED || hud == null) return;
        WorldClient world = mc.world;
        TerrainMetrics.FrameView view = null;
        if (world != null && mc.player != null && Display.isActive()) {
            if (mc.currentScreen instanceof SharedTerrainMapScreen map && map.belongsTo(world)) {
                view = TerrainMetrics.FrameView.MAP;
            } else if (mc.currentScreen == null && mc.inGameHasFocus
                && !mc.gameSettings.hideGUI
                && !mc.gameSettings.showDebugInfo) {
                    view = hud.options.visible ? TerrainMetrics.FrameView.HUD : TerrainMetrics.FrameView.HUD_HIDDEN;
                }
        }
        long now = view == null ? 0 : System.nanoTime();
        if (view != null && view == hud.lastFrameView && world == hud.lastFrameWorld)
            TerrainMetrics.recordFrame(view, now - hud.lastFrameStart);
        hud.lastFrameWorld = view == null ? null : world;
        hud.lastFrameView = view;
        hud.lastFrameStart = now;
    }

    static void tick(Minecraft mc) {
        if (installed != null) installed.update(mc);
        if (TerrainMetrics.ENABLED) {
            String report = TerrainMetrics.reportIfDue();
            if (report != null) LOG.info("Diorama terrain metrics {}", report);
        }
    }

    private static @Nullable TerrainWindow eventWindow(World source) {
        Minecraft mc = Minecraft.getMinecraft();
        ClientMinimap hud = installed;
        return hud != null && hud.world == source && mc.world == source && mc.isCallingFromMinecraftThread()
            ? hud.window : null;
    }

    private void invalidateRange(int x0, int y0, int z0, int x1, int y1, int z1) {
        int[] bounds = DirtyTerrainTiles.tileBounds(x0, y0, z0, x1, y1, z1);
        if (bounds == null) return;
        long nowMs = System.currentTimeMillis();
        for (int tu = bounds[0]; tu <= bounds[2]; tu++) {
            for (int tv = bounds[1]; tv <= bounds[3]; tv++) {
                TileKey key = new TileKey(TileKey.SURFACE, tu, tv);
                CachedTile tile = tiles.get(key);
                if (tile == null) continue;
                tile.invalidate(DirtyTerrainTiles.range(key, x0, y0, z0, x1, y1, z1), false, nowMs);
            }
        }
    }

    public static void blockChanged(World world, int cx, int cz, int x, int y, int z) {
        blockChanged(world, cx, cz, x, y, z, false);
    }

    public static void blockChanged(World world, int cx, int cz, int x, int y, int z, boolean lightChanged) {
        TerrainWindow input = eventWindow(world);
        if (input == null || !input.contains(cx, cz)) return;
        input.blockChanged(cx, cz, x, z);
        int wx = cx * 16 + x;
        int wz = cz * 16 + z;
        if (lightChanged) {
            for (int dcx = -1; dcx <= 1; dcx++) {
                for (int dcz = -1; dcz <= 1; dcz++) {
                    if ((dcx != 0 || dcz != 0) && input.contains(cx + dcx, cz + dcz)) {
                        input.blockChanged(cx + dcx, cz + dcz, 8, 8);
                    }
                }
            }
            installed.invalidateRange(
                wx - 14, Math.max(0, y - 14), wz - 14,
                wx + 14, Math.min(255, y + 14), wz + 14);
        } else {
            installed.invalidateRange(wx, y, wz, wx, y, wz);
        }
    }

    private static long lastLightChunkKey = Long.MIN_VALUE;
    private static long lastLightAtMs;

    public static void lightUpdated(World world, int cx, int cz, int x, int y, int z) {
        TerrainWindow input = eventWindow(world);
        if (input == null || !input.contains(cx, cz)) return;
        long now = System.currentTimeMillis();
        long key = (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
        if (key == lastLightChunkKey && (now - lastLightAtMs) < 120L) return;
        lastLightChunkKey = key;
        lastLightAtMs = now;
        input.blockChanged(cx, cz, x, z);
        int wx = cx * 16 + x;
        int wz = cz * 16 + z;
        installed.invalidateRange(wx - 2, Math.max(0, y - 2), wz - 2, wx + 2, Math.min(255, y + 2), wz + 2);
    }

    public static void chunkFilled(World world, int cx, int cz, boolean full) {
        TerrainWindow input = eventWindow(world);
        if (input == null) return;
        input.chunkFilled(cx, cz, full);
        if (input.near(cx, cz)) installed.dirtyHalo(cx, cz);
    }

    public static void chunkUnloaded(World world, int cx, int cz) {
        TerrainWindow input = eventWindow(world);
        if (input == null) return;
        input.chunkUnloaded(cx, cz);
    }

    private void dirtyHalo(int cx, int cz) {
        invalidateRange(cx * 16 - 16, 0, cz * 16 - 16, cx * 16 + 31, 255, cz * 16 + 31);
    }

    private void dirtyChunk(int cx, int cz) {
        invalidateRange(cx * 16, 0, cz * 16, cx * 16 + 15, 255, cz * 16 + 15);
    }

    private boolean canShow(Minecraft mc) {
        return options.visible && !mc.gameSettings.hideGUI
            && !mc.gameSettings.showDebugInfo
            && (mc.currentScreen == null || mc.currentScreen instanceof GuiChat);
    }

    private static boolean bounded(double x, double y, double z) {
        return x >= -29999984 && x < 29999984 && z >= -29999984 && z < 29999984 && y >= 0 && y < 256;
    }

    private boolean current(Minecraft mc) {
        ClientCaptureLifecycle.Session opened = session;
        return opened != null && world == mc.world
            && TerrainPreview.supported()
            && MapStyle.get() == activeStyle
            && Projection.facing() == activeFacing
            && Arrays.equals(sunTint, activeStyle.sunTint())
            && Arrays.equals(shadowTint, activeStyle.shadowTint())
            && ClientCaptureLifecycle.accepts(opened.token(), opened.looks())
            && session == opened
            && world == mc.world;
    }

    private int effectiveMinimapSize() {
        return enlarged ? Math.min(240, options.size() * 2) : options.size();
    }

    private double minimapSpan(int size) {
        double base = size / options.pixelsPerBlock();
        return options.lockNorth ? base : base * 1.42;
    }

    private void update(Minecraft mc) {
        if (updating) return;
        updating = true;
        try {
            if (world != null && !current(mc)) reset();
            observeLayer(mc);
            if (retryTicks > 0) {
                retryTicks--;
                return;
            }
            SharedTerrainMapScreen map = mc.currentScreen instanceof SharedTerrainMapScreen screen
                && screen.belongsTo(mc.world) ? screen : null;
            if (map == null && !canShow(mc)) {
                return;
            }
            WorldClient active = mc.world;
            EntityPlayerSP player = mc.player;
            ClientMapDimension dimension = ClientMapDimension.of(active);
            if (active == null || player == null
                || dimension == null
                || !bounded(player.posX, player.getEntityBoundingBox().minY, player.posZ)
                || !TerrainPreview.supported()) return;
            if (session == null) {
                ClientCaptureLifecycle.Session opened = ClientCaptureLifecycle.openSession(TerrainWindow.CAPACITY);
                if (opened == null || active != mc.world) return;
                world = active;
                session = opened;
                activeStyle = options.style();
                activeFacing = options.facing;
                MapStyle.set(activeStyle);
                Projection.setFacing(activeFacing);
                sunTint = activeStyle.sunTint().clone();
                shadowTint = activeStyle.shadowTint().clone();
                boolean canPersist = dimension.surfaceTerrain();
                PreviewTileStore store = canPersist
                    ? ClientPreviewStorage.forWorld(mc, active, activeFacing, activeStyle) : null;
                if (!current(mc)) return;
                io.reset(store);
                persistent = store != null;
            }
            if (!current(mc)) return;
            int cx = MathHelper.floor(player.posX) >> 4, cz = MathHelper.floor(player.posZ) >> 4;
            if (window == null) {
                centerX = cx;
                centerZ = cz;
                window = new TerrainWindow(session, cx, cz, () -> current(mc), null, this::dirtyChunk);
            } else if (cx != centerX || cz != centerZ) {
                centerX = cx;
                centerZ = cz;
                window.recenter(cx, cz);
            }
            window.tick(CAPTURES_PER_TICK);
            if (!current(mc)) return;
            finish(mc);
            if (!current(mc)) return;
            io.drain(this::restore);
            flushWrites();
            int size = effectiveMinimapSize();
            List<TileKey> visible = map == null
                ? view(player.posX, player.getEntityBoundingBox().minY, player.posZ, layer, minimapSpan(size)).tiles()
                    .stream()
                    .map(MinimapViewport.Tile::key)
                    .collect(java.util.stream.Collectors.toList())
                : mapWanted(map.viewport(), layer);
            List<TileKey> wanted = new ArrayList<>();
            for (TileKey key : visible) {
                if (key.lod() == 0) wanted.add(key);
                else for (int i = 0; i < 4; i++) wanted.add(PreviewOverview.childKey(key, i));
            }
            List<TileKey> live = new ArrayList<>();
            for (TileKey key : wanted) {
                boolean local = window.intersectsTile(key);
                if (local) live.add(key);
                boolean onDisk = persistent && !key.isCave();
                if (onDisk || local) {
                    CachedTile tile = detail(key);
                    if (onDisk && tile != null && !tile.readRequested) tile.readRequested = io.read(key);
                }
            }
            if (map != null && map.viewport().preferredLod() == 1) buildOverview(visible);
            if (retryTicks > 0 || window.ready() == 0) return;
            long nowMs = System.currentTimeMillis();
            Set<TileKey> skipped = null;
            while (inFlight.size() < TerrainPreviewJob.MAX_CONCURRENT) {
                TileKey selected = choose(live, nowMs, skipped);
                if (selected == null) break;
                CachedTile entry = detail(selected);
                if (entry == null || !current(mc)) break;
                long revision = entry.revision;
                TerrainPreview.Work work = window.prepare(selected, activeStyle, activeFacing, dimension.roof());
                if (!current(mc)) break;
                if (work == null) {
                    if (skipped == null) skipped = new HashSet<>();
                    skipped.add(selected);
                    continue;
                }
                BitSet patches = !selected.isCave() && entry.pixels != null
                    && !entry.needsFull
                    && !entry.dirty.isEmpty()
                    && entry.dirty.cardinality() <= PATCH_FALLBACK ? (BitSet) entry.dirty.clone() : null;
                TerrainPreviewJob startedJob = patches == null
                    ? TerrainPreviewJob.startDetail(work, entry.pixels, entry.blockLight)
                    : TerrainPreviewJob.startDetailPatches(work, entry.pixels, entry.blockLight, patches);
                inFlight.put(selected, new InFlightBake(startedJob, revision, patches));
            }
        } catch (Throwable failure) {
            backoff(failure);
        } finally {
            updating = false;
        }
    }

    private @Nullable TileKey choose(List<TileKey> wanted, long nowMs, @Nullable Set<TileKey> skipped) {
        TileKey stale = null;
        for (TileKey key : wanted) {
            if (inFlight.containsKey(key) || (skipped != null && skipped.contains(key))) continue;
            CachedTile entry = tiles.get(key);
            // Virgin/empty tiles bake immediately so first load never waits on coalescing.
            if (entry == null || entry.pixels == null) return key;
            if (stale == null && entry.readyToBake(nowMs)) stale = key;
        }
        return stale;
    }

    private void finish(Minecraft mc) {
        if (inFlight.isEmpty()) return;
        var it = inFlight.entrySet().iterator();
        while (it.hasNext()) {
            var pair = it.next();
            TileKey key = pair.getKey();
            InFlightBake bake = pair.getValue();
            if (!bake.job.done()) continue;
            it.remove();
            TerrainPreviewFrame frame = bake.job.takeFrame();
            String failure = bake.job.failure();
            if (!current(mc) || key.layer() != layer) continue;
            CachedTile entry = tiles.get(key);
            if (entry == null) continue;
            if (failure != null || frame == null) {
                retryTicks = 20;
                entry.needsFull = true;
                entry.clearDirtyTimestamps();
                LOG.warn("Diorama minimap tile bake failed: {}", failure == null ? "missing result" : failure);
                continue;
            }
            if (bake.revision == entry.revision) {
                entry.dirty.clear();
                entry.needsFull = false;
                entry.clearDirtyTimestamps();
            } else {
                entry.needsFull = false;
                if (bake.patches != null) entry.dirty.andNot(bake.patches);
                if (entry.dirty.isEmpty()) entry.clearDirtyTimestamps();
            }
            if (frame.detail() != null && frame.detail() != entry.pixels) {
                int[] merged = entry.pixels == null
                    ? frame.detail()
                    : PreviewTileStore.retain(entry.pixels, frame.detail());
                entry.pixels = merged;
                entry.mips = merged == frame.detail() ? frame.mips() : null;
                entry.savePending = persistent && !key.isCave();
                if (bake.patches == null) entry.pendingUpload = null;
                else if (entry.pendingUpload != null) entry.pendingUpload.or(bake.patches);
            }
            if (frame.blockLight() != null) {
                entry.blockLight = frame.blockLight();
            }
        }
    }

    private void discardJob() {
        for (InFlightBake bake : inFlight.values()) bake.job.close();
        inFlight.clear();
    }

    private @Nullable CachedTile detail(TileKey key) {
        CachedTile tile = tiles.get(key);
        if (tile != null) return tile;
        if (tiles.size() >= CACHE_TILES && !evict(tiles, true)) return null;
        tile = new CachedTile();
        tiles.put(key, tile);
        return tile;
    }

    private boolean evict(Map<TileKey, CachedTile> cache, boolean detail) {
        var entries = cache.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            CachedTile oldest = entry.getValue();
            if (detail && (inFlight.containsKey(entry.getKey()) || oldest.savePending)) continue;
            entries.remove();
            textureGeneration++;
            if (oldest.id > 0 || oldest.lightId > 0) try (ProbeGlState state = new ProbeGlState()) {
                oldest.release(state);
            }
            return true;
        }
        return false;
    }

    private void restore(SharedTileIo.Read result) {
        if (result.key().isCave()) return;
        CachedTile tile = tiles.get(result.key());
        if (tile == null) return;
        if (result.failure() != null) {
            LOG.warn("Diorama tile cache read failed: {}", result.key(), result.failure());
            return;
        }
        if (result.pixels() == null) return;
        int[] merged = PreviewTileStore.retain(result.pixels(), tile.pixels);
        if (merged != tile.pixels) {
            tile.revision++;
            tile.pixels = merged;
            tile.mips = null;
            tile.pendingUpload = null;
        }
        if (tile.blockLight == null && result.blockLight() != null) {
            tile.blockLight = result.blockLight();
        }
    }

    private void flushWrites() {
        if (!persistent) return;
        for (var entry : tiles.entrySet()) {
            CachedTile tile = entry.getValue();
            if (tile.savePending && io.write(entry.getKey(), tile.pixels, tile.blockLight)) tile.savePending = false;
        }
    }

    private void buildOverview(List<TileKey> visible) {
        int edge = Projection.TILE_PIXELS, half = edge / 2;
        for (TileKey key : visible) {
            CachedTile parent = overviews.get(key);
            int[][] children = new int[4][];
            byte[][] childLights = new byte[4][];
            boolean changed = false;
            for (int i = 0; i < 4; i++) {
                CachedTile child = tiles.get(PreviewOverview.childKey(key, i));
                children[i] = child == null ? null : child.pixels;
                childLights[i] = child == null ? null : child.blockLight;
                if (children[i] != null && (parent == null || parent.children[i] != children[i])) changed = true;
            }
            if (!changed) continue;
            int[] pixels = PreviewOverview.build(key, children);
            if (parent == null) {
                if (overviews.size() >= OVERVIEW_TILES) evict(overviews, false);
                parent = new CachedTile();
                overviews.put(key, parent);
            } else for (int i = 0; i < 4; i++) if (children[i] == null && parent.children[i] != null) {
                int start = (i / 2) * half * edge + (i % 2) * half;
                for (int y = 0; y < half; y++)
                    System.arraycopy(parent.pixels, start + y * edge, pixels, start + y * edge, half);
                children[i] = parent.children[i];
            }
            parent.children = children;
            parent.pixels = pixels;
            parent.mips = null;
            byte[] ovLight = BlockLight.overview(childLights, children);
            if (ovLight != null) parent.blockLight = ovLight;
            return;
        }
    }

    private void clearTileCachesOnly() {
        discardJob();
        List<CachedTile> released = new ArrayList<>(tiles.values());
        released.addAll(overviews.values());
        tiles.clear();
        overviews.clear();
        textureGeneration++;
        for (CachedTile entry : released) {
            if (entry.id <= 0 && entry.lightId <= 0) continue;
            if (drawing != null) entry.release(drawing);
            else try (ProbeGlState state = new ProbeGlState()) {
                entry.release(state);
            }
        }
    }

    private void reset() {
        flushWrites();
        io.reset(null);
        persistent = false;
        window = null;
        session = null;
        world = null;
        clearTileCachesOnly();
    }

    private void backoff(Throwable failure) {
        retryTicks = 100;
        LOG.warn("Diorama minimap temporarily unavailable", failure);
        reset();
    }

    private static MinimapViewport view(double x, double y, double z, int layer, double span) {
        return new MinimapViewport(Projection.u(x, z), Projection.v(x, y, z), layer, span);
    }

    private static double lerp(double old, double now, float fraction) {
        return old + (now - old) * fraction;
    }

    @SubscribeEvent
    public void draw(RenderGameOverlayEvent.Post event) {
        if (event.getType() != RenderGameOverlayEvent.ElementType.ALL || drawing != null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (!canShow(mc) || !current(mc)) return;
        EntityPlayerSP player = mc.player;
        if (player == null) return;
        float delta = event.getPartialTicks();
        double x = lerp(player.lastTickPosX, player.posX, delta),
            y = player.getEntityBoundingBox().minY + (player.lastTickPosY - player.posY) * (1 - delta),
            z = lerp(player.lastTickPosZ, player.posZ, delta);
        if (!bounded(x, y, z)) return;
        int drawnLayer = layer;
        int size = effectiveMinimapSize();
        MinimapViewport view = view(x, y, z, drawnLayer, minimapSpan(size));
        ClientCaptureLifecycle.Session shown = session;
        try (ProbeGlState state = ProbeGlState.hudFast()) {
            drawing = state;
            int uploadedThisFrame = 0;
            for (MinimapViewport.Tile part : view.tiles()) {
                CachedTile tile = tiles.get(part.key());
                if (tile != null && tile.pixels != null) {
                    if (tile.pixels != tile.uploaded || tile.anaglyph != mc.gameSettings.anaglyph) {
                        if (!uploadPatch(mc, part.key(), tile, state, false)) upload(mc, part.key(), tile, state, false);
                        if (++uploadedThisFrame >= 2) break;
                    }
                    if (tile.blockLight != tile.uploadedLight) {
                        uploadLightTexture(tile);
                    }
                }
            }
            float yaw = player.prevRotationYaw
                + MathHelper.wrapDegrees(player.rotationYaw - player.prevRotationYaw) * delta;
            long shownTextures = textureGeneration;
            String coords = options.coordinates
                ? MathHelper.floor(x) + ", " + MathHelper.floor(y) + ", " + MathHelper.floor(z)
                : "";
            String biomeName = "";
            if (options.biome && mc.world != null) {
                biomePos.setPos(MathHelper.floor(x), MathHelper.floor(y), MathHelper.floor(z));
                Biome b = mc.world.getBiome(biomePos);
                if (b != null) biomeName = b.getBiomeName();
            }
            LegacyMinimapDraw.draw(
                mc,
                event.getResolution(),
                view,
                key -> {
                    CachedTile tile = tiles.get(key);
                    return tile == null ? -1 : tile.id;
                },
                key -> {
                    CachedTile tile = tiles.get(key);
                    return tile == null ? -1 : tile.lightId;
                },
                ClientWaypoints.visibleBook(mc),
                size,
                options.corner,
                options.opacity(),
                options.lockNorth,
                activeFacing,
                yaw,
                delta,
                coords,
                biomeName,
                () -> current(mc) && canShow(mc)
                    && layer == drawnLayer
                    && session == shown
                    && textureGeneration == shownTextures);
        } catch (Throwable failure) {
            drawing = null;
            backoff(failure);
        } finally {
            drawing = null;
        }
    }

    private static List<TileKey> mapWanted(MapViewportController view, int layer) {
        int lod = view.preferredLod();
        return view.tiles(layer, lod)
            .stream()
            .map(MapViewportController.Tile::key)
            .sorted(
                Comparator.comparingDouble(
                    key -> Math.hypot(
                        key.minU() + key.units() * .5 - view.centerU(),
                        key.minV() + key.units() * .5 - view.centerV())))
            .limit(lod == 0 ? MAP_TILES : OVERVIEW_TILES)
            .collect(java.util.stream.Collectors.toList());
    }

    static void drawMap(Minecraft mc, SharedTerrainMapScreen screen) {
        ClientMinimap owner = installed;
        if (owner != null) owner.drawSharedMap(mc, screen);
    }

    private void drawSharedMap(Minecraft mc, SharedTerrainMapScreen screen) {
        if (drawing != null || !screen.belongsTo(mc.world) || !current(mc)) return;
        ClientCaptureLifecycle.Session shown = session;
        MapViewportController view = screen.viewport();
        int drawnLayer = layer;
        try (ProbeGlState state = ProbeGlState.hudFast()) {
            drawing = state;
            Map<TileKey, CachedTile> cache = view.preferredLod() == 0 ? tiles : overviews;
            int uploadedThisFrame = 0;
            for (TileKey key : mapWanted(view, drawnLayer)) {
                CachedTile tile = cache.get(key);
                if (tile != null && tile.pixels != null) {
                    if (tile.pixels != tile.uploaded || tile.anaglyph != mc.gameSettings.anaglyph) {
                        if (!uploadPatch(mc, key, tile, state, true)) upload(mc, key, tile, state, true);
                        if (++uploadedThisFrame >= 2) break;
                    }
                    if (tile.blockLight != tile.uploadedLight) {
                        uploadLightTexture(tile);
                    }
                }
            }
            var keys = List.copyOf(cache.keySet());
            long shownTextures = textureGeneration;
            GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
            GlStateManager.disableDepth();
            GlStateManager.disableLighting();
            GlStateManager.disableAlpha();
            GlStateManager.enableBlend();
            GlStateManager.enableTexture2D();
            GlStateManager.tryBlendFuncSeparate(
                GlStateManager.SourceFactor.SRC_ALPHA,
                GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ONE,
                GlStateManager.DestFactor.ZERO);
            GlStateManager.color(1, 1, 1, 1);
            int mapGuiScale = Math.max(1, mc.displayWidth / Math.max(1, screen.width));
            double mapZoom = view.pixelsPerUnit();
            boolean mapCrisp = mapZoom >= Projection.PIXELS_PER_UNIT
                || mapZoom * mapGuiScale / Projection.PIXELS_PER_UNIT >= 1.5;
            int mapMagFilter = mapCrisp ? GL11.GL_NEAREST : GL11.GL_LINEAR;
            Tessellator tess = Tessellator.getInstance();
            BufferBuilder buf = tess.getBuffer();
            float mapNight = nightAmount(mc, drawnLayer);
            float tr = nightTintR(mapNight), tg = nightTintG(mapNight), tb = nightTintB(mapNight);
            GlStateManager.color(tr, tg, tb, 1.0f);
            int prevMapProgram = LegacyTileShader.begin(mapNight, 1.0f, mapCrisp);
            try {
                for (TileKey key : keys) {
                    if (key.layer() != drawnLayer) continue;
                    MapViewportController.Tile part = view.clip(key);
                    if (part == null) continue;
                    CachedTile tile = cache.get(key);
                    if (tile == null || tile.id <= 0) continue;
                    if (!mapCurrent(mc, screen, shown, shownTextures, drawnLayer)) return;
                    if (prevMapProgram >= 0) {
                        LegacyTileShader.setLight(mapNight > 0.001f ? tile.lightId : -1);
                    }
                    GlStateManager.bindTexture(tile.id);
                    int wantCrisp = mapCrisp ? 1 : 0;
                    if (tile.lastMagCrisp != wantCrisp) {
                        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, mapMagFilter);
                        tile.lastMagCrisp = wantCrisp;
                    }
                    if (!mapCurrent(mc, screen, shown, shownTextures, drawnLayer)) return;
                    buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
                    buf.pos(part.x0(), part.y1(), 0).tex(part.u0(), part.v1()).endVertex();
                    buf.pos(part.x1(), part.y1(), 0).tex(part.u1(), part.v1()).endVertex();
                    buf.pos(part.x1(), part.y0(), 0).tex(part.u1(), part.v0()).endVertex();
                    buf.pos(part.x0(), part.y0(), 0).tex(part.u0(), part.v0()).endVertex();
                    if (!mapCurrent(mc, screen, shown, shownTextures, drawnLayer)) return;
                    tess.draw();
                }
            } finally {
                LegacyTileShader.end(prevMapProgram);
            }
            EntityPlayerSP player = mc.player;
            if (player != null && mapCurrent(mc, screen, shown, shownTextures, drawnLayer)) {
                double px = view.screenX(Projection.u(player.posX, player.posZ));
                double py = view.screenY(Projection.v(player.posX, player.getEntityBoundingBox().minY, player.posZ));
                if (px >= -10 && px <= screen.width + 10 && py >= -10 && py <= screen.height + 10) {
                    GlStateManager.disableTexture2D();
                    LegacyMinimapDraw.arrow(tess, buf, px, py, player.rotationYaw, activeFacing, 6.0);
                }
            }
        } catch (Throwable failure) {
            drawing = null;
            backoff(failure);
        } finally {
            drawing = null;
        }
    }

    private boolean mapCurrent(Minecraft mc, SharedTerrainMapScreen screen, ClientCaptureLifecycle.Session shown,
        long shownTextures, int drawnLayer) {
        return layer == drawnLayer && current(mc)
            && mc.currentScreen == screen
            && screen.belongsTo(mc.world)
            && session == shown
            && textureGeneration == shownTextures;
    }

    private @Nullable CachedTile tileFor(TileKey key) {
        return (key.lod() == 0 ? tiles : overviews).get(key);
    }

    static void applyMagFilterIfChanged(TileKey key, boolean crisp, int magFilter) {
        ClientMinimap owner = installed;
        if (owner == null) return;
        CachedTile tile = owner.tileFor(key);
        int want = crisp ? 1 : 0;
        if (tile == null || tile.lastMagCrisp != want) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, magFilter);
            if (tile != null) tile.lastMagCrisp = want;
        }
    }

    private boolean uploadPatch(Minecraft mc, TileKey key, CachedTile tile, ProbeGlState state, boolean map) {
        BitSet mask = tile.pendingUpload;
        if (tile.id <= 0 || mask == null || mask.isEmpty() || tile.anaglyph != mc.gameSettings.anaglyph)
            return false;
        int left = PATCH_SIDE, top = PATCH_SIDE, right = 0, bottom = 0;
        for (int bit = mask.nextSetBit(0); bit >= 0; bit = mask.nextSetBit(bit + 1)) {
            int x = bit % PATCH_SIDE, y = bit / PATCH_SIDE;
            left = Math.min(left, x);
            top = Math.min(top, y);
            right = Math.max(right, x + 1);
            bottom = Math.max(bottom, y + 1);
        }
        int width = (right - left) * TileImage.BLOCK, height = (bottom - top) * TileImage.BLOCK;
        if (width * height > Projection.TILE_PIXELS * Projection.TILE_PIXELS / 4) return false;
        int[] pixels = tile.pixels;
        int id = tile.id;
        long revision = tile.revision;
        boolean anaglyph = tile.anaglyph;
        long started = TerrainMetrics.ENABLED ? System.nanoTime() : 0;
        boolean ok = false;
        try {
            ok = HudTexturePatchUpload.upload(
                id,
                Projection.TILE_PIXELS,
                Projection.TILE_PIXELS,
                pixels,
                left * TileImage.BLOCK,
                top * TileImage.BLOCK,
                width,
                height,
                anaglyph,
                () -> current(mc) && mc.gameSettings.anaglyph == anaglyph
                    && tileFor(key) == tile
                    && tile.id == id
                    && tile.pixels == pixels
                    && tile.pendingUpload == mask
                    && tile.revision == revision);
            if (ok) {
                uploadMipLevels(id, pixels, tile.mips, Projection.TILE_PIXELS, anaglyph, false, true);
                tile.mips = null;
                tile.uploaded = pixels;
                tile.pendingUpload = new BitSet();
                textureGeneration++;
            }
        } catch (RuntimeException failure) {
            LOG.warn("Diorama HUD partial upload failed; reverting to full texture", failure);
        } finally {
            if (!ok && tile.id == id) {
                textureGeneration++;
                tile.release(state);
            }
            recordUpload(map, started, ok, !ok);
        }
        return true;
    }

    /**
     * Uploads directly to a raw GL texture ID (bypassing DynamicTexture so OptiFine never
     * allocates 3x 3 MB backing arrays per tile — saving ~240 MB of heap across cached tiles).
     */
    private void upload(Minecraft mc, TileKey key, CachedTile tile, ProbeGlState state, boolean map) {
        int[] scratch = tile.pixels;
        boolean anaglyph = mc.gameSettings.anaglyph;
        int edge = Projection.TILE_PIXELS;
        long started = TerrainMetrics.ENABLED ? System.nanoTime() : 0;
        boolean published = false, failed = true;
        try {
            if (!current(mc) || mc.gameSettings.anaglyph != anaglyph
                || tileFor(key) != tile || tile.pixels != scratch) {
                failed = false;
                return;
            }
            boolean fresh = tile.id <= 0;
            int glId = fresh ? GlStateManager.generateTexture() : tile.id;
            if (glId <= 0) {
                failed = false;
                return;
            }
            if (fresh) {
                initTileTextureParams(glId, edge);
            }
            uploadMipLevels(glId, scratch, tile.mips, edge, anaglyph, true, !fresh);
            tile.mips = null;
            tile.id = glId;
            if (fresh) tile.lastMagCrisp = 0;
            tile.uploaded = scratch;
            tile.anaglyph = anaglyph;
            tile.pendingUpload = new BitSet();
            textureGeneration++;
            published = true;
            failed = false;
        } finally {
            recordUpload(map, started, published, failed);
        }
    }

    private static @Nullable IntBuffer mipScratch;
    private static @Nullable ByteBuffer lightScratch;
    private static final int[] MIP_UNPACK_KEYS = { GL11.GL_UNPACK_ALIGNMENT, GL11.GL_UNPACK_ROW_LENGTH,
        GL11.GL_UNPACK_SKIP_ROWS, GL11.GL_UNPACK_SKIP_PIXELS, GL11.GL_UNPACK_SWAP_BYTES };
    private static final int[] MIP_TIGHT_UNPACK = { 4, 0, 0, 0, GL11.GL_FALSE };
    private static final int[] MIP_SAVED_UNPACK = new int[MIP_UNPACK_KEYS.length];

    private static IntBuffer mipBuffer(int count) {
        IntBuffer buf = mipScratch;
        if (buf == null || buf.capacity() < count) {
            buf = ByteBuffer.allocateDirect(count * Integer.BYTES)
                .order(ByteOrder.nativeOrder())
                .asIntBuffer();
            mipScratch = buf;
        }
        ((Buffer) buf).clear();
        return buf;
    }

    private static ByteBuffer lightBuffer(int count) {
        ByteBuffer buf = lightScratch;
        if (buf == null || buf.capacity() < count) {
            buf = ByteBuffer.allocateDirect(count);
            lightScratch = buf;
        }
        ((Buffer) buf).clear();
        return buf;
    }

    private static void initTileTextureParams(int glId, int size) {
        GlStateManager.bindTexture(glId);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        boolean canMip = size >= (1 << (Mipmaps.LEVELS - 1))
            && (size & (size - 1)) == 0
            && GLContext.getCapabilities().OpenGL12;
        if (canMip) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, Mipmaps.LEVELS - 1);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
        } else {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        }
        if (GLContext.getCapabilities().GL_EXT_texture_filter_anisotropic) {
            GL11.glTexParameterf(GL11.GL_TEXTURE_2D, org.lwjgl.opengl.EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT, 1.0f);
        }
    }

    /**
     * Uploads level 0 (optional) and CPU alpha-weighted mipmaps (levels 1..5) using glTexSubImage2D
     * whenever the texture storage is already allocated, avoiding driver storage reallocation.
     */
    private static void uploadMipLevels(int glId, int[] abgr, int @Nullable [][] prebuiltMips,
        int size, boolean anaglyph, boolean includeBase, boolean subImage) {
        if (glId <= 0) return;
        GlStateManager.bindTexture(glId);
        boolean canMip = size >= (1 << (Mipmaps.LEVELS - 1))
            && (size & (size - 1)) == 0
            && GLContext.getCapabilities().OpenGL12;
        int[][] chain;
        if (!canMip) {
            chain = new int[][] { abgr };
        } else if (prebuiltMips != null && prebuiltMips.length == Mipmaps.LEVELS && prebuiltMips[0] == abgr) {
            chain = prebuiltMips;
        } else {
            chain = Mipmaps.build(abgr, size);
        }
        int startLevel = includeBase ? 0 : 1;
        int endLevel = canMip ? Mipmaps.LEVELS : (includeBase ? 1 : 0);
        if (startLevel >= endLevel) return;

        int[] saved = MIP_SAVED_UNPACK;
        for (int i = 0; i < saved.length; i++) saved[i] = GL11.glGetInteger(MIP_UNPACK_KEYS[i]);
        try {
            for (int i = 0; i < saved.length; i++) {
                if (saved[i] != MIP_TIGHT_UNPACK[i]) GL11.glPixelStorei(MIP_UNPACK_KEYS[i], MIP_TIGHT_UNPACK[i]);
            }
            for (int level = startLevel; level < endLevel; level++) {
                int[] src = chain[level];
                int edge = size >> level;
                IntBuffer buf = mipBuffer(src.length);
                if (anaglyph) {
                    for (int i = 0; i < src.length; i++) buf.put(anaglyphArgb(ProbePixels.argb(src[i])));
                } else {
                    for (int i = 0; i < src.length; i++) buf.put(ProbePixels.argb(src[i]));
                }
                ((Buffer) buf).flip();
                if (subImage) {
                    GL11.glTexSubImage2D(
                        GL11.GL_TEXTURE_2D,
                        level,
                        0,
                        0,
                        edge,
                        edge,
                        GL12.GL_BGRA,
                        GL12.GL_UNSIGNED_INT_8_8_8_8_REV,
                        buf);
                } else {
                    GL11.glTexImage2D(
                        GL11.GL_TEXTURE_2D,
                        level,
                        GL11.GL_RGBA,
                        edge,
                        edge,
                        0,
                        GL12.GL_BGRA,
                        GL12.GL_UNSIGNED_INT_8_8_8_8_REV,
                        buf);
                }
            }
        } finally {
            for (int i = saved.length - 1; i >= 0; i--) {
                if (saved[i] != MIP_TIGHT_UNPACK[i]) GL11.glPixelStorei(MIP_UNPACK_KEYS[i], saved[i]);
            }
        }
    }

    private static int anaglyphArgb(int argb) {
        int a = argb & 0xFF000000;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        int nr = (r * 30 + g * 59 + b * 11) / 100;
        int ng = (r * 30 + g * 70) / 100;
        int nb = (r * 30 + b * 70) / 100;
        return a | (nr << 16) | (ng << 8) | nb;
    }

    /** Uploads the 128x128 6-level mipmapped block-light map for warm night lighting (Sampler1). */
    private static void uploadLightTexture(CachedTile tile) {
        byte[] light = tile.blockLight;
        tile.uploadedLight = light;
        if (!BlockLight.any(light)) {
            if (tile.lightId > 0) {
                GlStateManager.deleteTexture(tile.lightId);
                tile.lightId = -1;
            }
            return;
        }
        int edge = BlockLight.EDGE;
        if (light.length != edge * edge) return;
        boolean fresh = tile.lightId <= 0;
        int glId = fresh ? GlStateManager.generateTexture() : tile.lightId;
        if (glId <= 0) return;
        boolean canMip = GLContext.getCapabilities().OpenGL12;
        byte[][] chain = canMip ? BlockLight.mips(light, Mipmaps.LEVELS) : new byte[][] { light };
        GlStateManager.bindTexture(glId);
        if (fresh) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            if (canMip) {
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, Mipmaps.LEVELS - 1);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
            } else {
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            }
            if (GLContext.getCapabilities().GL_EXT_texture_filter_anisotropic) {
                GL11.glTexParameterf(GL11.GL_TEXTURE_2D, org.lwjgl.opengl.EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT, 1.0f);
            }
        }
        int[] saved = MIP_SAVED_UNPACK;
        for (int i = 0; i < saved.length; i++) saved[i] = GL11.glGetInteger(MIP_UNPACK_KEYS[i]);
        try {
            if (saved[0] != 1) GL11.glPixelStorei(MIP_UNPACK_KEYS[0], 1);
            for (int i = 1; i < saved.length; i++) {
                if (saved[i] != MIP_TIGHT_UNPACK[i]) GL11.glPixelStorei(MIP_UNPACK_KEYS[i], MIP_TIGHT_UNPACK[i]);
            }
            for (int level = 0; level < chain.length; level++) {
                byte[] srcData = chain[level];
                int lvlEdge = edge >> level;
                ByteBuffer buf = lightBuffer(srcData.length);
                buf.put(srcData);
                ((Buffer) buf).flip();
                if (fresh) {
                    GL11.glTexImage2D(GL11.GL_TEXTURE_2D, level, GL11.GL_LUMINANCE, lvlEdge, lvlEdge, 0,
                        GL11.GL_LUMINANCE, GL11.GL_UNSIGNED_BYTE, buf);
                } else {
                    GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, level, 0, 0, lvlEdge, lvlEdge,
                        GL11.GL_LUMINANCE, GL11.GL_UNSIGNED_BYTE, buf);
                }
            }
        } finally {
            if (saved[0] != 1) GL11.glPixelStorei(MIP_UNPACK_KEYS[0], saved[0]);
            for (int i = saved.length - 1; i >= 1; i--) {
                if (saved[i] != MIP_TIGHT_UNPACK[i]) GL11.glPixelStorei(MIP_UNPACK_KEYS[i], saved[i]);
            }
        }
        tile.lightId = glId;
    }

    /**
     * Oblique ray-march picking from projected (u, v) back to world (x, y, z) on the fullscreen map.
     * Skips non-solid plants/decorations and solid roof/ceiling rock in Nether and cave views.
     */
    static int @Nullable [] pickWorldPos(Minecraft mc, double u, double v, int drawnLayer) {
        if (mc == null || mc.world == null || mc.player == null) return null;
        if (!Double.isFinite(u) || !Double.isFinite(v)) return null;
        WorldClient w = mc.world;
        Facing facing = Projection.facing();
        double sin = Projection.sin();
        double cos = Projection.cos();
        if (sin <= 1e-6) return null;
        ClientMapDimension dim = ClientMapDimension.of(w);
        boolean cave = drawnLayer != TileKey.SURFACE;
        boolean underRoof = dim != null && dim.roof() != ChunkSource.NO_ROOF;
        int startY = cave
            ? Math.max(0, Math.min(255, drawnLayer - 1))
            : (underRoof ? Math.min(255, dim.roof() - 1) : 255);
        boolean skippingRock = cave || underRoof;
        int tx = MathHelper.floor(u);
        for (int y = startY; y >= 0; y--) {
            int tz = MathHelper.floor((v + (y + 0.5) * cos) / sin);
            int wx = facing.worldBlockX(tx, tz);
            int wz = facing.worldBlockZ(tx, tz);
            Chunk chunk = w.getChunkProvider().getLoadedChunk(wx >> 4, wz >> 4);
            if (chunk == null || chunk instanceof EmptyChunk) continue;
            IBlockState st = chunk.getBlockState(wx & 15, y, wz & 15);
            Material mat = st.getMaterial();
            boolean passThrough = mat == Material.AIR || mat == Material.PLANTS || mat == Material.VINE
                || mat == Material.SNOW || mat == Material.WEB || mat == Material.FIRE
                || mat == Material.CIRCUITS || mat == Material.BARRIER || mat == Material.STRUCTURE_VOID;
            if (skippingRock) {
                if (passThrough || mat == Material.WATER || mat == Material.LAVA) {
                    skippingRock = false;
                } else {
                    continue;
                }
            }
            if (!passThrough) {
                return new int[] { wx, Math.min(255, y + 1), wz };
            }
        }
        int py = Math.max(0, Math.min(255, MathHelper.floor(mc.player.getEntityBoundingBox().minY)));
        int tz = MathHelper.floor((v + py * cos) / sin);
        return new int[] { facing.worldBlockX(tx, tz), py, facing.worldBlockZ(tx, tz) };
    }

    private static void recordUpload(boolean map, long started, boolean published, boolean failed) {
        if (!TerrainMetrics.ENABLED) return;
        TerrainMetrics.record(
            map ? TerrainMetrics.Phase.MAP_UPLOAD : TerrainMetrics.Phase.HUD_UPLOAD,
            System.nanoTime() - started);
        TerrainMetrics.Counter outcome = failed
            ? (map ? TerrainMetrics.Counter.MAP_UPLOAD_FAILED : TerrainMetrics.Counter.HUD_UPLOAD_FAILED)
            : published
                ? (map ? TerrainMetrics.Counter.MAP_UPLOAD_PUBLISHED : TerrainMetrics.Counter.HUD_UPLOAD_PUBLISHED)
                : (map ? TerrainMetrics.Counter.MAP_UPLOAD_REJECTED : TerrainMetrics.Counter.HUD_UPLOAD_REJECTED);
        TerrainMetrics.add(outcome, 1);
    }

    private static final class CachedTile {

        private final BitSet dirty = new BitSet();
        private boolean needsFull = true;
        private long firstDirtyAtMs = -1L;
        private long lastDirtyAtMs = -1L;
        private long revision;
        private int @Nullable [] pixels;
        private int @Nullable [][] mips;
        private int @Nullable [] uploaded;
        private int[] @Nullable [] children = new int[4][];
        private @Nullable BitSet pendingUpload;
        private boolean anaglyph;
        private boolean readRequested;
        private boolean savePending;
        private byte @Nullable [] blockLight;
        private byte @Nullable [] uploadedLight;
        private int id = -1;
        private int lightId = -1;
        private int lastMagCrisp = -1;

        private void release(ProbeGlState state) {
            int oldId = id;
            int oldLightId = lightId;
            id = -1;
            lightId = -1;
            lastMagCrisp = -1;
            mips = null;
            uploaded = null;
            uploadedLight = null;
            pendingUpload = null;
            if (oldId > 0) {
                state.forgetDeletedTexture(oldId);
                GlStateManager.deleteTexture(oldId);
            }
            if (oldLightId > 0) {
                state.forgetDeletedTexture(oldLightId);
                GlStateManager.deleteTexture(oldLightId);
            }
        }

        private void invalidate(BitSet patches, boolean cave, long nowMs) {
            if (patches.isEmpty()) return;
            revision++;
            if (firstDirtyAtMs < 0L) firstDirtyAtMs = nowMs;
            lastDirtyAtMs = nowMs;
            if (cave) needsFull = true;
            else dirty.or(patches);
        }

        private boolean readyToBake(long nowMs) {
            if (!needsFull && dirty.isEmpty()) return false;
            if (firstDirtyAtMs < 0L) return true;
            return (nowMs - lastDirtyAtMs) >= QUIET_MS || (nowMs - firstDirtyAtMs) >= MAX_WAIT_MS;
        }

        private void clearDirtyTimestamps() {
            firstDirtyAtMs = -1L;
            lastDirtyAtMs = -1L;
        }
    }
}
