package dev.diorama.gtnh.client;

import net.minecraft.block.Block;
import net.minecraft.block.BlockCarpet;
import net.minecraft.block.BlockFence;
import net.minecraft.block.BlockPane;
import net.minecraft.block.BlockSlab;
import net.minecraft.block.BlockSnow;
import net.minecraft.block.BlockStairs;
import net.minecraft.block.BlockWall;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;

import org.jspecify.annotations.Nullable;

/**
 * Safe 1.12.2 geometry extractor returning normalized 6-float AABB arrays (or null for full cubes)
 * without invoking addCollisionBoxToList(null, ...), which can NPE on vanilla/modded blocks.
 */
final class LegacyShapeExtractor {

    private static final float[] FENCE_POST = { 0.375F, 0.0F, 0.375F, 0.625F, 1.0F, 0.625F };
    private static final float[] WALL_POST = { 0.25F, 0.0F, 0.25F, 0.75F, 1.0F, 0.75F };
    private static final float[] PANE_POST = { 0.4375F, 0.0F, 0.4375F, 0.5625F, 1.0F, 0.5625F };
    private static final float[] CARPET_BOX = { 0.0F, 0.0F, 0.0F, 1.0F, 0.0625F, 1.0F };
    private static final float[] BOTTOM_SLAB = { 0.0F, 0.0F, 0.0F, 1.0F, 0.5F, 1.0F };
    private static final float[] TOP_SLAB = { 0.0F, 0.5F, 0.0F, 1.0F, 1.0F, 1.0F };

    private LegacyShapeExtractor() {}

    static float @Nullable [] extract(IBlockState state, Block block, int metadata, IBlockAccess emptyAccess) {
        try {
            if (block instanceof BlockStairs) {
                return extractStairs(state);
            }
            if (block instanceof BlockSlab slab) {
                if (slab.isDouble()) return null;
                BlockSlab.EnumBlockHalf half = state.getValue(BlockSlab.HALF);
                return half == BlockSlab.EnumBlockHalf.TOP ? TOP_SLAB : BOTTOM_SLAB;
            }
            if (block instanceof BlockFence) {
                return FENCE_POST;
            }
            if (block instanceof BlockWall) {
                return WALL_POST;
            }
            if (block instanceof BlockPane) {
                return PANE_POST;
            }
            if (block instanceof BlockCarpet) {
                return CARPET_BOX;
            }
            if (block instanceof BlockSnow) {
                int layers = Math.max(0, Math.min(7, metadata));
                return layers == 7 ? null : new float[] { 0.0F, 0.0F, 0.0F, 1.0F, (layers + 1) / 8.0F, 1.0F };
            }
            AxisAlignedBB box = state.getBoundingBox(emptyAccess, BlockPos.ORIGIN);
            if (box == null) return null;
            float x0 = (float) box.minX;
            float y0 = (float) box.minY;
            float z0 = (float) box.minZ;
            float x1 = (float) box.maxX;
            float y1 = (float) box.maxY;
            float z1 = (float) box.maxZ;
            if (x0 <= 0.0F && y0 <= 0.0F && z0 <= 0.0F && x1 >= 1.0F && y1 >= 1.0F && z1 >= 1.0F) {
                return null;
            }
            return new float[] { x0, y0, z0, x1, y1, z1 };
        } catch (RuntimeException | Error ignored) {
            return null;
        }
    }

    private static float[] extractStairs(IBlockState state) {
        boolean top = state.getValue(BlockStairs.HALF) == BlockStairs.EnumHalf.TOP;
        EnumFacing facing = state.getValue(BlockStairs.FACING);
        float baseY0 = top ? 0.5F : 0.0F;
        float baseY1 = top ? 1.0F : 0.5F;
        float stepY0 = top ? 0.0F : 0.5F;
        float stepY1 = top ? 0.5F : 1.0F;
        float sx0 = 0.0F, sz0 = 0.0F, sx1 = 1.0F, sz1 = 1.0F;
        if (facing == EnumFacing.NORTH) sz1 = 0.5F;
        else if (facing == EnumFacing.SOUTH) sz0 = 0.5F;
        else if (facing == EnumFacing.WEST) sx1 = 0.5F;
        else if (facing == EnumFacing.EAST) sx0 = 0.5F;
        return new float[] {
            0.0F, baseY0, 0.0F, 1.0F, baseY1, 1.0F,
            sx0, stepY0, sz0, sx1, stepY1, sz1
        };
    }
}
