package dev.diorama.gtnh.client;

import java.util.Objects;

import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldProviderHell;

import org.jspecify.annotations.Nullable;

import dev.diorama.bake.ChunkSource;

/** Immutable dimension identity supporting all vanilla and modded 256-height dimensions. */
final class ClientMapDimension {

    private static final int NETHER_ROOF = 128;

    static final ClientMapDimension OVERWORLD = new ClientMapDimension(0, "overworld", ChunkSource.NO_ROOF);
    static final ClientMapDimension NETHER = new ClientMapDimension(-1, "nether", NETHER_ROOF);
    static final ClientMapDimension END = new ClientMapDimension(1, "end", ChunkSource.NO_ROOF);

    private final int id;
    private final String suffix;
    private final int roof;

    private ClientMapDimension(int id, String suffix, int roof) {
        this.id = id;
        this.suffix = suffix;
        this.roof = roof;
    }

    int id() {
        return id;
    }

    String suffix() {
        return suffix;
    }

    boolean surfaceTerrain() {
        return true;
    }

    int roof() {
        return roof;
    }

    boolean isVanilla() {
        return id == 0 || id == -1 || id == 1;
    }

    static @Nullable ClientMapDimension of(@Nullable WorldClient world) {
        if (world == null || world.provider == null || world.getHeight() != 256) return null;
        WorldProvider provider = world.provider;
        int id = provider.getDimension();
        if (id == 0) return OVERWORLD;
        if (id == -1) return NETHER;
        if (id == 1) return END;
        int roof = (provider instanceof WorldProviderHell || provider.isNether())
            ? NETHER_ROOF : ChunkSource.NO_ROOF;
        return new ClientMapDimension(id, "dim_" + id, roof);
    }

    @Override
    public boolean equals(@Nullable Object other) {
        if (this == other) return true;
        if (!(other instanceof ClientMapDimension)) return false;
        ClientMapDimension that = (ClientMapDimension) other;
        return this.id == that.id && this.roof == that.roof && Objects.equals(this.suffix, that.suffix);
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.id, this.suffix, this.roof);
    }
}
