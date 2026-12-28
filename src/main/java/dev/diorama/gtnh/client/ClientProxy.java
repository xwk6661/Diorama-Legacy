package dev.diorama.gtnh.client;

import javax.annotation.Nullable;

import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.SoundEvent;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IWorldEventListener;
import net.minecraft.world.World;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.ChunkEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.InputEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import dev.diorama.gtnh.CommonProxy;
import dev.diorama.gtnh.capture.TerrainMetrics;

/** Client bindings, UI, 3D waypoint renderer, and native Forge 1.12.2 lifecycle/chunk/block-change event wiring. */
public final class ClientProxy extends CommonProxy implements IResourceManagerReloadListener {

    private static final String KEY_CATEGORY = "key.category.diorama.map";
    private static final KeyBinding OPEN_MAP = new KeyBinding("key.diorama.open_map", Keyboard.KEY_M, KEY_CATEGORY);
    private static final KeyBinding TOGGLE_MINIMAP = new KeyBinding("key.diorama.toggle_minimap", Keyboard.KEY_NONE, KEY_CATEGORY);
    private static final KeyBinding ZOOM_IN = new KeyBinding("key.diorama.zoom_in", Keyboard.KEY_EQUALS, KEY_CATEGORY);
    private static final KeyBinding ZOOM_OUT = new KeyBinding("key.diorama.zoom_out", Keyboard.KEY_MINUS, KEY_CATEGORY);
    private static final KeyBinding ENLARGE_MINIMAP = new KeyBinding("key.diorama.enlarge_minimap", Keyboard.KEY_NONE, KEY_CATEGORY);
    private static final KeyBinding TURN_MAP = new KeyBinding("key.diorama.turn_map", Keyboard.KEY_R, KEY_CATEGORY);
    private static final KeyBinding NEW_WAYPOINT = new KeyBinding("key.diorama.new_waypoint", Keyboard.KEY_B, KEY_CATEGORY);
    private static final KeyBinding WAYPOINT_LIST = new KeyBinding("key.diorama.waypoint_list", Keyboard.KEY_U, KEY_CATEGORY);
    private static final KeyBinding TOGGLE_WAYPOINTS_WORLD = new KeyBinding("key.diorama.toggle_waypoints_world", Keyboard.KEY_NONE, KEY_CATEGORY);

    private WorldClient inputWorld;
    private boolean openMap, toggleMinimap, zoomIn, zoomOut, enlargeMinimap, turnMap, turnReverse,
        newWaypoint, waypointList, toggleWaypointsWorld;

    private final IWorldEventListener blockChangeListener = new IWorldEventListener() {
        @Override
        public void notifyBlockUpdate(World worldIn, BlockPos pos, IBlockState oldState, IBlockState newState, int flags) {
            if (worldIn instanceof WorldClient) {
                int oldLv = oldState != null ? oldState.getLightValue() : 0;
                int newLv = newState != null ? newState.getLightValue() : 0;
                int oldOp = oldState != null ? oldState.getLightOpacity() : 0;
                int newOp = newState != null ? newState.getLightOpacity() : 0;
                boolean lightChanged = (oldLv != newLv) || (oldOp != newOp);
                ClientMinimap.blockChanged(
                    worldIn,
                    pos.getX() >> 4,
                    pos.getZ() >> 4,
                    pos.getX() & 15,
                    pos.getY(),
                    pos.getZ() & 15,
                    lightChanged);
            }
        }

        @Override
        public void notifyLightSet(BlockPos pos) {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.world != null) {
                ClientMinimap.lightUpdated(
                    mc.world,
                    pos.getX() >> 4,
                    pos.getZ() >> 4,
                    pos.getX() & 15,
                    pos.getY(),
                    pos.getZ() & 15);
            }
        }
        @Override public void markBlockRangeForRenderUpdate(int x1, int y1, int z1, int x2, int y2, int z2) {}
        @Override public void playSoundToAllNearExcept(@Nullable EntityPlayer player, SoundEvent soundIn, SoundCategory category, double x, double y, double z, float volume, float pitch) {}
        @Override public void playRecord(SoundEvent soundIn, BlockPos pos) {}
        @Override public void spawnParticle(int particleID, boolean ignoreRange, double xCoord, double yCoord, double zCoord, double xSpeed, double ySpeed, double zSpeed, int... parameters) {}
        @Override public void spawnParticle(int id, boolean ignoreRange, boolean minimiseParticleLevel, double x, double y, double z, double xSpeed, double ySpeed, double zSpeed, int... parameters) {}
        @Override public void onEntityAdded(Entity entityIn) {}
        @Override public void onEntityRemoved(Entity entityIn) {}
        @Override public void broadcastSound(int soundID, BlockPos pos, int data) {}
        @Override public void playEvent(EntityPlayer player, int type, BlockPos blockPosIn, int data) {}
        @Override public void sendBlockBreakProgress(int breakerId, BlockPos pos, int progress) {}
    };

    @Override
    public void init() {
        ClientRegistry.registerKeyBinding(OPEN_MAP);
        ClientRegistry.registerKeyBinding(TOGGLE_MINIMAP);
        ClientRegistry.registerKeyBinding(ZOOM_IN);
        ClientRegistry.registerKeyBinding(ZOOM_OUT);
        ClientRegistry.registerKeyBinding(ENLARGE_MINIMAP);
        ClientRegistry.registerKeyBinding(TURN_MAP);
        ClientRegistry.registerKeyBinding(NEW_WAYPOINT);
        ClientRegistry.registerKeyBinding(WAYPOINT_LIST);
        ClientRegistry.registerKeyBinding(TOGGLE_WAYPOINTS_WORLD);
        MinecraftForge.EVENT_BUS.register(this);
        MinecraftForge.EVENT_BUS.register(
            new ClientMinimap(
                Minecraft.getMinecraft().gameDir.toPath()
                    .resolve("config")
                    .resolve("diorama-minimap.properties")));
        MinecraftForge.EVENT_BUS.register(new LegacyWaypointRenderer());
        ((IReloadableResourceManager) Minecraft.getMinecraft().getResourceManager()).registerReloadListener(this);
        ClientCaptureLifecycle.markInitialResourcesReady();
    }

    static boolean isMapKey(int eventCode) {
        return matches(OPEN_MAP, eventCode);
    }

    static boolean isTurnMapKey(int eventCode) {
        return matches(TURN_MAP, eventCode);
    }

    static boolean isMapMouseButton(int button) {
        return button >= 0 && isMapKey(mouseKeyCode(button));
    }

    private static int mouseKeyCode(int button) {
        return button - 100;
    }

    private static boolean matches(KeyBinding binding, int eventCode) {
        return eventCode != Keyboard.KEY_NONE && eventCode == binding.getKeyCode();
    }

    @SubscribeEvent
    public void onKeyInput(InputEvent.KeyInputEvent event) {
        if (Keyboard.getEventKeyState() && !Keyboard.isRepeatEvent()) recordPress(Keyboard.getEventKey());
    }

    @SubscribeEvent
    public void onMouseInput(InputEvent.MouseInputEvent event) {
        int button = Mouse.getEventButton();
        if (button >= 0 && Mouse.getEventButtonState()) recordPress(mouseKeyCode(button));
    }

    private void recordPress(int eventCode) {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (!acceptsInput(minecraft)) return;
        if (isMapKey(eventCode)) openMap = true;
        else if (matches(TOGGLE_MINIMAP, eventCode)) toggleMinimap = !toggleMinimap;
        else if (matches(ZOOM_IN, eventCode)) zoomIn = true;
        else if (matches(ZOOM_OUT, eventCode)) zoomOut = true;
        else if (matches(ENLARGE_MINIMAP, eventCode)) enlargeMinimap = true;
        else if (matches(TURN_MAP, eventCode)) {
            turnMap = true;
            turnReverse = Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);
        } else if (matches(NEW_WAYPOINT, eventCode)) newWaypoint = true;
        else if (matches(WAYPOINT_LIST, eventCode)) waypointList = true;
        else if (matches(TOGGLE_WAYPOINTS_WORLD, eventCode)) toggleWaypointsWorld = true;
    }

    private static boolean inGameplay(Minecraft minecraft) {
        return minecraft.currentScreen == null && minecraft.inGameHasFocus && minecraft.player != null;
    }

    private boolean acceptsInput(Minecraft minecraft) {
        return inputWorld != null && minecraft.world == inputWorld && inGameplay(minecraft);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void onGuiOpen(GuiOpenEvent event) {
        if (!event.isCanceled() && event.getGui() != null) inputWorld = null;
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.START && TerrainMetrics.ENABLED)
            ClientMinimap.frameStart(Minecraft.getMinecraft());
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (event.phase == TickEvent.Phase.START) {
            inputWorld = inGameplay(minecraft) ? minecraft.world : null;
            openMap = toggleMinimap = zoomIn = zoomOut = enlargeMinimap = turnMap = turnReverse
                = newWaypoint = waypointList = toggleWaypointsWorld = false;
            return;
        }
        ClientCaptureLifecycle.observeWorld();
        ClientWaypoints.tick(minecraft);
        finishBindingInput(minecraft);
        ClientMinimap.tick(minecraft);
    }

    private void finishBindingInput(Minecraft minecraft) {
        while (OPEN_MAP.isPressed()) {}
        while (TOGGLE_MINIMAP.isPressed()) {}
        while (ZOOM_IN.isPressed()) {}
        while (ZOOM_OUT.isPressed()) {}
        while (ENLARGE_MINIMAP.isPressed()) {}
        while (TURN_MAP.isPressed()) {}
        while (NEW_WAYPOINT.isPressed()) {}
        while (WAYPOINT_LIST.isPressed()) {}
        while (TOGGLE_WAYPOINTS_WORLD.isPressed()) {}
        boolean accepted = acceptsInput(minecraft);
        inputWorld = null;
        if (!accepted) return;
        if (toggleMinimap) ClientMinimap.toggle();
        if (zoomIn) ClientMinimap.zoomIn();
        if (zoomOut) ClientMinimap.zoomOut();
        if (enlargeMinimap) ClientMinimap.toggleEnlarged();
        if (turnMap) ClientMinimap.rotateFacing(minecraft, turnReverse ? -1 : 1);
        if (toggleWaypointsWorld) ClientMinimap.toggleWaypointsInWorld();
        if (openMap) minecraft.displayGuiScreen(new SharedTerrainMapScreen(minecraft.world));
        else if (newWaypoint || waypointList) {
            ClientWaypoints session = ClientWaypoints.active(minecraft);
            if (session == null) return;
            if (newWaypoint && session.writable()
                && session.points().size() < LegacyWaypointBook.MAX_POINTS)
                WaypointEditScreen.openNew(minecraft, session, null);
            else minecraft.displayGuiScreen(new WaypointListScreen(session, null));
        }
    }

    @SubscribeEvent
    public void onWorldLoad(WorldEvent.Load event) {
        if (event.getWorld() instanceof WorldClient worldClient) {
            worldClient.addEventListener(blockChangeListener);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onWorldUnload(WorldEvent.Unload event) {
        if (event.getWorld() == inputWorld) inputWorld = null;
        if (event.getWorld() instanceof WorldClient old) {
            old.removeEventListener(blockChangeListener);
            ClientCaptureLifecycle.unloaded(old);
        }
    }

    @SubscribeEvent
    public void onChunkLoad(ChunkEvent.Load event) {
        if (event.getWorld() instanceof WorldClient) {
            ClientMinimap.chunkFilled(event.getWorld(), event.getChunk().x, event.getChunk().z, true);
        }
    }

    @SubscribeEvent
    public void onChunkUnload(ChunkEvent.Unload event) {
        if (event.getWorld() instanceof WorldClient) {
            ClientMinimap.chunkUnloaded(event.getWorld(), event.getChunk().x, event.getChunk().z);
        }
    }

    @SubscribeEvent
    public void onTextureStitchPre(TextureStitchEvent.Pre event) {
        ClientCaptureLifecycle.onTextureStitchPre(event.getMap());
    }

    @SubscribeEvent
    public void onTextureStitchPost(TextureStitchEvent.Post event) {
        ClientCaptureLifecycle.onTextureStitchPost(event.getMap());
    }

    @Override
    public void onResourceManagerReload(IResourceManager manager) {
        ClientCaptureLifecycle.onResourceManagerReload(manager);
    }
}
