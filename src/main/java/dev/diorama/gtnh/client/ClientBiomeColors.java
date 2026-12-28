package dev.diorama.gtnh.client;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntFunction;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.biome.Biome;

import org.jspecify.annotations.Nullable;

import dev.diorama.gtnh.capture.TintCapture;

/**
 * Main-thread biome colour resolver with a session-scoped thread-safe RGB cache so bake threads
 * can blend tints lazily without ever touching World or Biome objects off-thread.
 */
final class ClientBiomeColors implements TintCapture.Source {

    private final ClientCaptureAccess access;
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private final ConcurrentHashMap<Integer, int[]> cache = new ConcurrentHashMap<>();
    private final IntFunction<int @Nullable []> palette = this.cache::get;

    ClientBiomeColors(ClientCaptureAccess access) {
        this.access = access;
    }

    @Override
    public boolean onThread() {
        return this.access.onThread();
    }

    @Override
    public boolean current() {
        return this.access.current();
    }

    @Override
    public Object session() {
        return this.access.session();
    }

    @Override
    public int @Nullable [] biomes(int chunkX, int chunkZ) {
        return this.access.biomes(chunkX, chunkZ);
    }

    @Override
    public IntFunction<int @Nullable []> threadSafePalette() {
        return this.palette;
    }

    @Override
    public boolean ensureCached(int id, int x, int y, int z) {
        if (this.cache.containsKey(id)) return true;
        int[] rgb = this.colors(id, x, y, z);
        if (rgb == null) return false;
        this.cache.putIfAbsent(id, rgb);
        return true;
    }

    @Override
    public int @Nullable [] colors(int id, int x, int y, int z) {
        if (!this.onThread()) throw new IllegalStateException("Biome colours require the Minecraft main thread");
        if (!this.current()) return null;
        Biome biome = Biome.getBiomeForId(id);
        if (biome == null || Biome.getIdForBiome(biome) != id) return null;
        this.pos.setPos(x, y, z);
        int grass = biome.getGrassColorAtPos(this.pos);
        if (!this.same(id, biome)) return null;
        int foliage = biome.getFoliageColorAtPos(this.pos);
        if (!this.same(id, biome)) return null;
        int water = biome.getWaterColorMultiplier();
        if (!this.same(id, biome)) return null;
        return new int[] { grass, foliage, water };
    }

    private boolean same(int id, Biome biome) {
        return this.current() && Biome.getBiomeForId(id) == biome;
    }
}
