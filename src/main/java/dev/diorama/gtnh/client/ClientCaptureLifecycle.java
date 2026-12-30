package dev.diorama.gtnh.client;

import java.util.function.Supplier;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.chunk.IChunkProvider;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

import dev.diorama.bake.Looks;
import dev.diorama.bake.PreparedBlockLooks;
import dev.diorama.data.ChunkSnapshot;
import dev.diorama.gtnh.capture.ChunkCapture;
import dev.diorama.gtnh.capture.EpochFence;
import dev.diorama.gtnh.capture.GrassContext;
import dev.diorama.gtnh.capture.TintCapture;

/**
 * Resource lifecycle hooks and owner-thread capture/acceptance gate for Forge 1.12.2.
 * Uses native Forge TextureStitchEvent and IResourceManagerReloadListener without requiring Mixins.
 */
public final class ClientCaptureLifecycle {

    private static final EpochFence FENCE = new EpochFence();
    private static @Nullable WorldClient world;
    private static @Nullable WorldClient unloading;
    private static @Nullable WorldProvider provider;
    private static @Nullable IChunkProvider chunks;
    private static int dimension;
    private static boolean hasSky;
    private static @Nullable IResourceManager completedManager;
    private static @Nullable TextureMap completedAtlas;
    private static @Nullable Session active;
    private static boolean resourcesInitialized;
    private static boolean stitchingAtlas;

    private ClientCaptureLifecycle() {}

    private static Minecraft client() {
        Minecraft mc = Minecraft.getMinecraft();
        if (!mc.isCallingFromMinecraftThread())
            throw new IllegalStateException("Capture lifecycle requires the Minecraft main thread");
        return mc;
    }

    private static void revoke() {
        if (active != null) {
            active.appearance.looks().invalidate();
            active = null;
        }
    }

    private static void markResourcesReady(Minecraft mc) {
        IResourceManager mgr = mc.getResourceManager();
        TextureMap atlas = mc.getTextureMapBlocks();
        if (mgr == null || atlas == null || stitchingAtlas) return;
        FENCE.beginReload();
        FENCE.beginAtlas();
        FENCE.endAtlas();
        FENCE.endReload();
        completedManager = mgr;
        completedAtlas = atlas;
        resourcesInitialized = true;
    }

    /** Called during ClientProxy.init() once Minecraft has completed startup resource/atlas loading. */
    public static void markInitialResourcesReady() {
        Minecraft mc = client();
        if (!resourcesInitialized) markResourcesReady(mc);
    }

    public static void onTextureStitchPre(TextureMap atlas) {
        Minecraft mc = client();
        if (atlas != mc.getTextureMapBlocks()) return;
        revoke();
        if (!stitchingAtlas) {
            stitchingAtlas = true;
            FENCE.beginReload();
            FENCE.beginAtlas();
        }
        completedAtlas = null;
    }

    public static void onTextureStitchPost(TextureMap atlas) {
        Minecraft mc = client();
        if (atlas != mc.getTextureMapBlocks()) return;
        if (stitchingAtlas) {
            stitchingAtlas = false;
            FENCE.endAtlas();
            FENCE.endReload();
        } else {
            FENCE.beginReload();
            FENCE.beginAtlas();
            FENCE.endAtlas();
            FENCE.endReload();
        }
        completedAtlas = atlas;
        completedManager = mc.getResourceManager();
        resourcesInitialized = true;
    }

    public static void onResourceManagerReload(IResourceManager manager) {
        Minecraft mc = client();
        if (manager != mc.getResourceManager()) return;
        revoke();
        if (!stitchingAtlas) {
            markResourcesReady(mc);
        }
    }

    /** Unload fires while Minecraft still holds the old world. Do not rebind it in that callback. */
    public static void unloaded(WorldClient old) {
        Minecraft mc = client();
        if (old != world && old != mc.world) return;
        unloading = old;
        revoke();
        FENCE.worldChanged(false);
        world = null;
        provider = null;
        chunks = null;
    }

    /** Called at END client tick; observes identities, never loads chunks or prepares block looks. */
    public static void observeWorld() {
        Minecraft mc = client();
        if (!resourcesInitialized && !stitchingAtlas) markResourcesReady(mc);
        WorldClient next = mc.world;
        if (next == unloading) next = null;
        else unloading = null;
        WorldProvider nextProvider = next == null ? null : next.provider;
        IChunkProvider nextChunks = next == null ? null : next.getChunkProvider();
        int nextDimension = nextProvider == null ? 0 : nextProvider.getDimension();
        boolean nextHasSky = nextProvider != null && nextProvider.hasSkyLight();
        if (next != world || nextProvider != provider
            || nextChunks != chunks
            || nextDimension != dimension
            || nextHasSky != hasSky) {
            revoke();
            FENCE.worldChanged(next != null && nextProvider != null && nextChunks != null);
            world = next;
            provider = nextProvider;
            chunks = nextChunks;
            dimension = nextDimension;
            hasSky = nextHasSky;
        }
    }

    private static boolean current(@Nullable Object token) {
        Minecraft mc = client();
        if (!FENCE.current(token)) return false;
        if (world == null || mc.world != world
            || world == unloading
            || world.provider != provider
            || world.getChunkProvider() != chunks
            || provider == null
            || provider.getDimension() != dimension
            || provider.hasSkyLight() != hasSky) {
            revoke();
            FENCE.worldChanged(false);
            return false;
        }
        if (completedManager != mc.getResourceManager() || completedAtlas != mc.getTextureMapBlocks()) {
            revoke();
            return false;
        }
        return FENCE.current(token);
    }

    private static final Logger LOG = LogManager.getLogger("Diorama");
    private static String lastDiag = "";
    private static void diag(String msg) {
        if (!msg.equals(lastDiag)) {
            lastDiag = msg;
            LOG.debug(msg);
        }
    }

    public static @Nullable Session openSession(int appearanceCapacity) {
        Minecraft mc = client();
        Object token = FENCE.session();
        if (token == null) {
            diag("openSession blocked: FENCE.session() is null (world=" + (world != null)
                + ", resInit=" + resourcesInitialized + ", stitching=" + stitchingAtlas
                + ", mgrMatch=" + (completedManager == mc.getResourceManager())
                + ", atlasMatch=" + (completedAtlas == mc.getTextureMapBlocks()) + ")");
            return null;
        }
        if (!current(token)) {
            diag("openSession blocked: current(token) is false (worldMatch=" + (world == mc.world)
                + ", mgrMatch=" + (completedManager == mc.getResourceManager())
                + ", atlasMatch=" + (completedAtlas == mc.getTextureMapBlocks()) + ")");
            return null;
        }
        if (active != null) return active;
        if (world == null) return null;
        ClientBlockAppearance appearance = new ClientBlockAppearance(token, appearanceCapacity, () -> current(token));
        ClientCaptureAccess access = new ClientCaptureAccess(world, token, () -> current(token));
        if (!current(token)) {
            appearance.looks().invalidate();
            diag("openSession blocked: invalidated during init");
            return null;
        }
        active = new Session(token, appearance, access);
        diag("Session opened for dim=" + dimension + " hasSky=" + hasSky);
        return active;
    }

    public static boolean accepts(@Nullable Object token, Looks domain) {
        client();
        return current(token) && active != null && active.token == token && active.appearance.looks() == domain;
    }

    public static boolean accepts(ChunkCapture.Result result) {
        client();
        return result.status() == ChunkCapture.Status.READY && result.snapshot() != null
            && result.snapshot().lookDomain() instanceof Looks domain
            && accepts(result.session(), domain);
    }

    /** Native owner-thread handle: never send it, its access, or its appearance callbacks to workers. */
    public static final class Session implements ChunkCapture.Inputs {

        private final Object token;
        private final ClientBlockAppearance appearance;
        private final ClientCaptureAccess access;
        private final ClientBiomeColors biomes;

        private Session(Object token, ClientBlockAppearance appearance, ClientCaptureAccess access) {
            this.token = token;
            this.appearance = appearance;
            this.access = access;
            this.biomes = new ClientBiomeColors(access);
        }

        public Object token() {
            return this.token;
        }

        public PreparedBlockLooks looks() {
            return this.appearance.looks();
        }

        @Override
        public int stateLimit() {
            return this.appearance.looks().kind.length;
        }

        @Override
        public boolean allowUnknownLooks() {
            return true;
        }

        @Override
        public boolean prepareState(int rawId, int metadata) {
            if (rawId > 0xFFFFFF) return false;
            if (this.appearance.isGrass(rawId, metadata)) {
                boolean normal = this.appearance.prepare(rawId, metadata, GrassContext.NORMAL) >= 0;
                boolean snowy = this.appearance.prepare(rawId, metadata, GrassContext.SNOWY) >= 0;
                return normal && snowy;
            }
            return this.appearance.prepare(rawId, metadata) >= 0;
        }

        @Override
        public int rawAirId() {
            return this.access.rawAirId();
        }

        public ClientCaptureAccess access() {
            return this.access;
        }

        public ChunkCapture.Result capture(int chunkX, int chunkZ) {
            return ChunkCapture.capture(this.access, this, chunkX, chunkZ);
        }

        @Override
        public Object session() {
            return this.token;
        }

        @Override
        public int airId() {
            return this.appearance.looks().airId();
        }

        @Override
        public int lookId(int rawId, int metadata, int x, int y, int z, int aboveRawId) {
            int id;
            if (this.appearance.isGrass(rawId, metadata)) {
                int context = y == 255 ? GrassContext.NORMAL : this.access.snowContext(aboveRawId);
                id = context == GrassContext.UNKNOWN ? -1 : this.appearance.find(rawId, metadata, context);
            } else {
                id = this.appearance.find(rawId, metadata);
            }
            return id >= 0 ? id : this.airId();
        }

        @Override
        public ChunkSnapshot.@Nullable Tints tints(int chunkX, int chunkZ, int[] surface) {
            return TintCapture.prepare(this.biomes, this.token, chunkX, chunkZ, surface, 1);
        }

        @Override
        public @Nullable Supplier<ChunkSnapshot.Tints> lazyTints(int chunkX, int chunkZ, int[] surface) {
            return TintCapture.prepareLazy(this.biomes, this.token, chunkX, chunkZ, surface, 1);
        }

        @Override
        public int ownTint(int rawId, int metadata, int worldX, int worldY, int worldZ, int lookId) {
            return this.appearance.sampleOwnTint(rawId, metadata, worldX, worldY, worldZ, lookId, world);
        }

        @Override
        public int fogColor(int chunkX, int chunkZ) {
            return ChunkSnapshot.NETHER_WASTES_FOG;
        }
    }
}
