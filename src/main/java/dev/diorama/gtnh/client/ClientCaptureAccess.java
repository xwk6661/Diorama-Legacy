package dev.diorama.gtnh.client;

import java.util.Objects;
import java.util.function.BooleanSupplier;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.init.Blocks;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.jspecify.annotations.Nullable;

import dev.diorama.data.ChunkSnapshot;
import dev.diorama.gtnh.capture.ChunkCapture;
import dev.diorama.gtnh.capture.GrassContext;
import dev.diorama.gtnh.capture.TintCapture;

/**
 * Synchronous main-thread binding for the 1.12.2 client chunk provider and ExtendedBlockStorage.
 * Uses direct NibbleArray bulk copies (2048 B) instead of per-voxel light queries.
 */
public final class ClientCaptureAccess implements ChunkCapture.Access {

    private final Minecraft minecraft;
    private final WorldClient world;
    private final ChunkProviderClient chunkProvider;
    private final WorldProvider dimensionProvider;
    private final Object session;
    private final BooleanSupplier generationCurrent;
    private final int airBlockId;

    public ClientCaptureAccess(WorldClient expectedWorld, Object session, BooleanSupplier generationCurrent) {
        this.minecraft = Minecraft.getMinecraft();
        if (!this.onThread()) throw new IllegalStateException("Client capture requires the Minecraft main thread");
        this.world = Objects.requireNonNull(expectedWorld, "expectedWorld");
        this.session = Objects.requireNonNull(session, "session");
        this.generationCurrent = Objects.requireNonNull(generationCurrent, "generationCurrent");
        if (this.minecraft.world != this.world || !this.generationCurrent.getAsBoolean()) {
            throw new IllegalStateException("Client capture world or resource generation changed");
        }
        IChunkProvider provider = this.world.getChunkProvider();
        if (!(provider instanceof ChunkProviderClient)) {
            throw new UnsupportedOperationException("Unsupported client provider; refusing a possibly loading lookup");
        }
        this.chunkProvider = (ChunkProviderClient) provider;
        this.dimensionProvider = Objects.requireNonNull(this.world.provider, "dimensionProvider");
        if (this.world.getHeight() != 256) {
            throw new UnsupportedOperationException("Expected the complete client world section span 0..256");
        }
        this.airBlockId = Block.getIdFromBlock(Blocks.AIR);
        this.requireCurrent();
    }

    @Override
    public boolean onThread() {
        return this.minecraft.isCallingFromMinecraftThread();
    }

    @Override
    public boolean current() {
        return this.onThread() && this.minecraft.world == this.world
            && this.world.getChunkProvider() == this.chunkProvider
            && this.world.provider == this.dimensionProvider
            && this.generationCurrent.getAsBoolean();
    }

    @Override
    public Object session() {
        return this.session;
    }

    private void requireCurrent() {
        if (!this.onThread()) throw new IllegalStateException("Client capture requires the Minecraft main thread");
        if (!this.current())
            throw new IllegalStateException("Client capture world, provider or resource generation changed");
    }

    public boolean isLoaded(int chunkX, int chunkZ) {
        net.minecraft.world.chunk.Chunk chunk = this.chunkProvider.getLoadedChunk(chunkX, chunkZ);
        return chunk != null && !(chunk instanceof EmptyChunk) && chunk.isLoaded();
    }

    @Override
    public ChunkCapture.@Nullable Chunk loaded(int chunkX, int chunkZ) {
        net.minecraft.world.chunk.Chunk chunk = this.loadedChunk(chunkX, chunkZ);
        if (chunk == null) return null;
        return this.wrap(chunk);
    }

    int rawAirId() {
        this.requireCurrent();
        return this.airBlockId;
    }

    int snowContext(int rawId) {
        if (rawId < 0) return GrassContext.UNKNOWN;
        Block block = Block.getBlockById(rawId);
        if (block == null || Block.getIdFromBlock(block) != rawId) return GrassContext.UNKNOWN;
        Material material = block.getDefaultState().getMaterial();
        return material == Material.SNOW || material == Material.CRAFTED_SNOW ? GrassContext.SNOWY : GrassContext.NORMAL;
    }

    public int @Nullable [] biomes(int chunkX, int chunkZ) {
        net.minecraft.world.chunk.Chunk chunk = this.loadedChunk(chunkX, chunkZ);
        if (chunk == null) return null;
        int[] copied = TintCapture.biomes(chunk.getBiomeArray());
        this.requireCurrent();
        return copied;
    }

    private net.minecraft.world.chunk.@Nullable Chunk loadedChunk(int chunkX, int chunkZ) {
        this.requireCurrent();
        net.minecraft.world.chunk.Chunk chunk = this.chunkProvider.getLoadedChunk(chunkX, chunkZ);
        if (chunk == null || chunk instanceof EmptyChunk || !chunk.isLoaded()) return null;
        if (chunk.getWorld() != this.world || chunk.x != chunkX || chunk.z != chunkZ) {
            throw new IllegalStateException("Loaded client chunk belongs to another world or coordinate");
        }
        return chunk;
    }

    private ChunkCapture.Chunk wrap(net.minecraft.world.chunk.Chunk chunk) {
        ExtendedBlockStorage[] sections = chunk.getBlockStorageArray();
        if (sections == null || sections.length != 16) {
            throw new UnsupportedOperationException("Unsupported client chunk section span");
        }
        boolean hasSkyLight = this.dimensionProvider.hasSkyLight();
        for (int i = 0; i < sections.length; i++) {
            ExtendedBlockStorage section = sections[i];
            if (section == null || section.isEmpty()) continue;
            nibble(section.getBlockLight(), true);
            nibble(section.getSkyLight(), hasSkyLight);
        }
        return new LiveChunk(this, chunk, sections, hasSkyLight);
    }

    private static void nibble(@Nullable NibbleArray values, boolean required) {
        if (values == null) {
            if (required) throw new UnsupportedOperationException("Missing required vanilla nibble storage");
        } else if (values.getData() == null || values.getData().length != 2048) {
            throw new UnsupportedOperationException("Unsupported extended nibble storage");
        }
    }

    private static final class LiveChunk implements ChunkCapture.Chunk {

        private final ClientCaptureAccess access;
        private final net.minecraft.world.chunk.Chunk chunk;
        private final ExtendedBlockStorage[] sections;
        private final boolean hasSkyLight;

        private LiveChunk(ClientCaptureAccess access, net.minecraft.world.chunk.Chunk chunk,
            ExtendedBlockStorage[] sections, boolean hasSkyLight) {
            this.access = access;
            this.chunk = chunk;
            this.sections = sections;
            this.hasSkyLight = hasSkyLight;
        }

        @Override
        public int chunkX() {
            return this.chunk.x;
        }

        @Override
        public int chunkZ() {
            return this.chunk.z;
        }

        @Override
        public int minSectionY() {
            return 0;
        }

        @Override
        public int sectionCount() {
            return 16;
        }

        @Override
        public boolean hasSkyLight() {
            return this.hasSkyLight;
        }

        @Override
        public ChunkCapture.@Nullable Section section(int index) {
            this.check(index, 0);
            ExtendedBlockStorage storage = this.sections[index];
            return (storage == null || storage.isEmpty()) ? null : new LiveSection(storage);
        }

        private void check(int sectionIndex, int cell) {
            if (sectionIndex < 0 || sectionIndex >= 16 || cell < 0 || cell >= 4096) {
                throw new IndexOutOfBoundsException("Client section or voxel index");
            }
        }

        @Override
        public byte @Nullable [] blockLightPacked(int sectionIndex) {
            ExtendedBlockStorage storage = this.sections[sectionIndex];
            if (storage == null) return ChunkSnapshot.LIGHT_ZERO;
            NibbleArray arr = storage.getBlockLight();
            if (arr == null) return ChunkSnapshot.LIGHT_ZERO;
            byte[] src = arr.getData();
            if (src == null || src.length != 2048) return ChunkSnapshot.LIGHT_ZERO;
            byte first = src[0];
            if (first == 0 || first == (byte) 0xFF) {
                boolean uniform = true;
                for (int i = 1; i < 2048; i++) {
                    if (src[i] != first) {
                        uniform = false;
                        break;
                    }
                }
                if (uniform) return first == 0 ? ChunkSnapshot.LIGHT_ZERO : ChunkSnapshot.LIGHT_FULL;
            }
            byte[] copy = new byte[2048];
            System.arraycopy(src, 0, copy, 0, 2048);
            return copy;
        }

        @Override
        public byte @Nullable [] skyLightPacked(int sectionIndex) {
            if (!this.hasSkyLight) return null;
            ExtendedBlockStorage storage = this.sections[sectionIndex];
            if (storage == null) {
                int yBase = sectionIndex << 4;
                int yTop = yBase + 15;
                boolean allFull = true;
                boolean allZero = true;
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int h = this.chunk.getHeightValue(x, z);
                        if (yBase < h) allFull = false;
                        if (yTop >= h) allZero = false;
                    }
                }
                if (allFull) return ChunkSnapshot.LIGHT_FULL;
                if (allZero) return ChunkSnapshot.LIGHT_ZERO;
                byte[] packed = new byte[2048];
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x += 2) {
                        int h0 = this.chunk.getHeightValue(x, z);
                        int h1 = this.chunk.getHeightValue(x + 1, z);
                        for (int ly = 0; ly < 16; ly++) {
                            int y = yBase + ly;
                            int lo = y >= h0 ? 15 : 0;
                            int hi = y >= h1 ? 15 : 0;
                            if (lo != 0 || hi != 0) {
                                packed[((ly << 8) | (z << 4) | x) >>> 1] = (byte) ((hi << 4) | lo);
                            }
                        }
                    }
                }
                return packed;
            }
            NibbleArray arr = storage.getSkyLight();
            if (arr == null) return ChunkSnapshot.LIGHT_FULL;
            byte[] src = arr.getData();
            if (src == null || src.length != 2048) return ChunkSnapshot.LIGHT_FULL;
            byte first = src[0];
            if (first == 0 || first == (byte) 0xFF) {
                boolean uniform = true;
                for (int i = 1; i < 2048; i++) {
                    if (src[i] != first) {
                        uniform = false;
                        break;
                    }
                }
                if (uniform) return first == 0 ? ChunkSnapshot.LIGHT_ZERO : ChunkSnapshot.LIGHT_FULL;
            }
            byte[] copy = new byte[2048];
            System.arraycopy(src, 0, copy, 0, 2048);
            return copy;
        }

        @Override
        public int blockLight(int sectionIndex, int cell) {
            ExtendedBlockStorage storage = this.sections[sectionIndex];
            if (storage == null) return 0;
            NibbleArray arr = storage.getBlockLight();
            if (arr == null) return 0;
            int idx = cell >> 1;
            int val = arr.getData()[idx] & 0xFF;
            return (cell & 1) == 0 ? (val & 15) : (val >> 4);
        }

        @Override
        public int skyLight(int sectionIndex, int cell) {
            if (!this.hasSkyLight) return 0;
            ExtendedBlockStorage storage = this.sections[sectionIndex];
            if (storage == null) {
                int y = (sectionIndex << 4) | (cell >> 8);
                int h = this.chunk.getHeightValue(cell & 15, (cell >> 4) & 15);
                return y >= h ? 15 : 0;
            }
            NibbleArray arr = storage.getSkyLight();
            if (arr == null) return 15;
            int idx = cell >> 1;
            int val = arr.getData()[idx] & 0xFF;
            return (cell & 1) == 0 ? (val & 15) : (val >> 4);
        }
    }

    private static final class LiveSection implements ChunkCapture.Section {

        private final ExtendedBlockStorage section;
        private int lastIdx0 = -1;
        private @Nullable IBlockState lastState0;
        private int lastIdx1 = -1;
        private @Nullable IBlockState lastState1;

        private LiveSection(ExtendedBlockStorage section) {
            this.section = section;
        }

        private IBlockState stateAt(int index) {
            if (index == this.lastIdx0 && this.lastState0 != null) return this.lastState0;
            if (index == this.lastIdx1 && this.lastState1 != null) return this.lastState1;
            IBlockState state = this.section.get(index & 15, index >> 8, (index >> 4) & 15);
            this.lastIdx1 = this.lastIdx0;
            this.lastState1 = this.lastState0;
            this.lastIdx0 = index;
            this.lastState0 = state;
            return state;
        }

        @Override
        public int blockId(int index) {
            IBlockState state = this.stateAt(index);
            return Block.getIdFromBlock(state.getBlock());
        }

        @Override
        public int metadata(int index) {
            IBlockState state = this.stateAt(index);
            return state.getBlock().getMetaFromState(state) & 15;
        }
    }
}
