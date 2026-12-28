package dev.diorama.gtnh.client;

import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.color.BlockColors;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.Biome;

import org.jspecify.annotations.Nullable;

import dev.diorama.bake.Looks;

/**
 * Mixin-free 1.12.2 port of upstream TintProbe. Uses two sentinel Biome instances through a
 * lightweight IBlockAccess stub to detect whether BlockColors queries grass, foliage, water,
 * or a constant RGB tint (e.g., redstone wire, lily pad, birch/spruce leaves, modded blocks).
 */
final class LegacyTintProbe implements IBlockAccess {

    static final Result NONE = new Result(Looks.TINT_NONE, -1);

    private static final int GRASS_BIT = 1;
    private static final int FOLIAGE_BIT = 2;
    private static final int WATER_BIT = 4;

    private static final int GRASS_A = 0x112233;
    private static final int FOLIAGE_A = 0x445566;
    private static final int WATER_A = 0x778899;

    private static final int GRASS_B = 0xDDEEFF;
    private static final int FOLIAGE_B = 0xAABBCC;
    private static final int WATER_B = 0x99AA77;

    private int askedMask;
    private final ProbeBiome biomeA = new ProbeBiome(GRASS_A, FOLIAGE_A, WATER_A);
    private final ProbeBiome biomeB = new ProbeBiome(GRASS_B, FOLIAGE_B, WATER_B);
    private Biome activeBiome = biomeA;

    static final class Result {
        final byte kind;
        final int constant;

        Result(byte kind, int constant) {
            this.kind = kind;
            this.constant = constant;
        }
    }

    Result probe(BlockColors colors, IBlockState state, int tintIndex) {
        if (colors == null || tintIndex < 0) return NONE;
        this.askedMask = 0;
        this.activeBiome = this.biomeA;
        int colorA;
        try {
            colorA = colors.colorMultiplier(state, this, BlockPos.ORIGIN, tintIndex);
        } catch (RuntimeException | Error e) {
            return NONE;
        }
        int maskA = this.askedMask;
        if (maskA == 0) {
            try {
                int colorPos2 = colors.colorMultiplier(state, this, new BlockPos(17, 73, 29), tintIndex);
                if (colorPos2 != colorA) {
                    return new Result(Looks.TINT_OWN, -1);
                }
            } catch (RuntimeException | Error ignored) {
                // Fall through to constant tint check
            }
            int rgb = colorA & 0xFFFFFF;
            if (colorA == -1 || rgb == 0xFFFFFF) return NONE;
            return new Result(Looks.TINT_NONE, rgb);
        }
        this.askedMask = 0;
        this.activeBiome = this.biomeB;
        int colorB;
        try {
            colorB = colors.colorMultiplier(state, this, BlockPos.ORIGIN, tintIndex);
        } catch (RuntimeException | Error e) {
            int rgb = colorA & 0xFFFFFF;
            return (colorA == -1 || rgb == 0xFFFFFF) ? NONE : new Result(Looks.TINT_NONE, rgb);
        }
        int rgbA = colorA & 0xFFFFFF;
        int rgbB = colorB & 0xFFFFFF;
        if (rgbA == GRASS_A && rgbB == GRASS_B) return new Result(Looks.TINT_GRASS, -1);
        if (rgbA == FOLIAGE_A && rgbB == FOLIAGE_B) return new Result(Looks.TINT_FOLIAGE, -1);
        if (rgbA == WATER_A && rgbB == WATER_B) return new Result(Looks.TINT_WATER, -1);
        if (rgbA != rgbB) {
            // Modded biome-dependent tint; infer primary channel if a single biome channel was queried.
            if (maskA == GRASS_BIT) return new Result(Looks.TINT_GRASS, -1);
            if (maskA == FOLIAGE_BIT) return new Result(Looks.TINT_FOLIAGE, -1);
            if (maskA == WATER_BIT) return new Result(Looks.TINT_WATER, -1);
            return new Result(Looks.TINT_OWN, -1);
        }
        if (colorA == -1 || rgbA == 0xFFFFFF) return NONE;
        return new Result(Looks.TINT_NONE, rgbA);
    }

    @Override
    public @Nullable TileEntity getTileEntity(BlockPos pos) {
        return null;
    }

    @Override
    public int getCombinedLight(BlockPos pos, int lightValue) {
        return 0x00F000F0;
    }

    @Override
    public IBlockState getBlockState(BlockPos pos) {
        return Blocks.AIR.getDefaultState();
    }

    @Override
    public boolean isAirBlock(BlockPos pos) {
        return true;
    }

    @Override
    public Biome getBiome(BlockPos pos) {
        return this.activeBiome;
    }

    @Override
    public int getStrongPower(BlockPos pos, EnumFacing direction) {
        return 0;
    }

    @Override
    public WorldType getWorldType() {
        return WorldType.DEFAULT;
    }

    @Override
    public boolean isSideSolid(BlockPos pos, EnumFacing side, boolean _default) {
        return false;
    }

    private final class ProbeBiome extends Biome {

        private final int grass;
        private final int foliage;
        private final int water;

        private ProbeBiome(int grass, int foliage, int water) {
            super(new Biome.BiomeProperties("diorama_probe"));
            this.grass = grass;
            this.foliage = foliage;
            this.water = water;
        }

        @Override
        public int getGrassColorAtPos(BlockPos pos) {
            LegacyTintProbe.this.askedMask |= GRASS_BIT;
            return this.grass;
        }

        @Override
        public int getFoliageColorAtPos(BlockPos pos) {
            LegacyTintProbe.this.askedMask |= FOLIAGE_BIT;
            return this.foliage;
        }

        @Override
        public int getWaterColorMultiplier() {
            LegacyTintProbe.this.askedMask |= WATER_BIT;
            return this.water;
        }
    }
}
