package dev.diorama.gtnh.client;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

import javax.imageio.ImageIO;

import net.minecraft.block.Block;
import net.minecraft.block.BlockAir;
import net.minecraft.block.BlockDynamicLiquid;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.BlockNewLeaf;
import net.minecraft.block.BlockOldLeaf;
import net.minecraft.block.BlockSnow;
import net.minecraft.block.BlockStaticLiquid;
import net.minecraft.block.BlockTallGrass;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.data.AnimationMetadataSection;
import net.minecraft.client.resources.data.IMetadataSection;
import net.minecraft.init.Blocks;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.ColorizerFoliage;

import org.jspecify.annotations.Nullable;

import dev.diorama.bake.FaceColor;
import dev.diorama.bake.Looks;
import dev.diorama.bake.PreparedBlockLooks;
import dev.diorama.bake.SpriteAverage;
import dev.diorama.gtnh.capture.GrassContext;
import dev.diorama.gtnh.capture.LegacyLeaves;
import dev.diorama.gtnh.capture.OpaquePng;
import dev.diorama.gtnh.capture.WaterPng;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.minecraft.world.World;

/**
 * Client-thread block appearance preparation for Minecraft 1.12.2 supporting partial block shapes,
 * translucent glass/ice (Looks.GLASS), multi-quad FaceColor accumulation, plants/redstone, and BlockColors probing.
 */
public final class ClientBlockAppearance {

    private final Minecraft minecraft;
    private final IResourceManager resources;
    private final TextureMap atlas;
    private final BooleanSupplier generationCurrent;
    private final PreparedBlockLooks looks;
    private final LegacyTintProbe tintProbe = new LegacyTintProbe();
    private final Int2IntOpenHashMap ownTintIndices = new Int2IntOpenHashMap();
    private final BlockPos.MutableBlockPos ownTintPos = new BlockPos.MutableBlockPos();
    private boolean active = true;

    public ClientBlockAppearance(Object session, int capacity, BooleanSupplier generationCurrent) {
        this.minecraft = Minecraft.getMinecraft();
        this.requireThread();
        this.generationCurrent = Objects.requireNonNull(generationCurrent, "generationCurrent");
        this.resources = this.minecraft.getResourceManager();
        this.atlas = this.minecraft.getTextureMapBlocks();
        this.looks = new PreparedBlockLooks(session, capacity);
        this.ownTintIndices.defaultReturnValue(-1);
        if (!this.current()) throw new IllegalStateException("Appearance resource epoch is not ready");
    }

    public PreparedBlockLooks looks() {
        return this.looks;
    }

    private void requireThread() {
        if (!this.minecraft.isCallingFromMinecraftThread())
            throw new IllegalStateException("Appearance preparation requires the Minecraft main thread");
    }

    private boolean current() {
        this.requireThread();
        if (!this.active) return false;
        if (!this.generationCurrent.getAsBoolean() || this.minecraft.getResourceManager() != this.resources
            || this.minecraft.getTextureMapBlocks() != this.atlas) {
            this.active = false;
            this.looks.invalidate();
            return false;
        }
        return true;
    }

    public int find(int rawId, int metadata) {
        return this.find(rawId, metadata, 0);
    }

    public int find(int rawId, int metadata, int context) {
        if (!this.current()) return -1;
        if (context < 0 || context > GrassContext.SNOWY) return -1;
        if (rawId < 0 || metadata < 0 || metadata > 15) return -1;
        Block block = Block.getBlockById(rawId);
        if (block == null || Block.getIdFromBlock(block) != rawId) return -1;
        int id = block == Blocks.AIR && block.getClass() == BlockAir.class && context == 0 ? this.looks.airId()
            : grass(block, metadata) && context != 0 ? this.looks.find(rawId, metadata, context)
                : context == 0 ? this.looks.find(rawId, metadata) : -1;
        return this.current() ? id : -1;
    }

    public int prepare(int rawId, int metadata) {
        return this.prepare(rawId, metadata, 0);
    }

    public int prepare(int rawId, int metadata, int context) {
        if (!this.current()) return -1;
        if (context < 0 || context > GrassContext.SNOWY) return -1;
        if (rawId < 0 || metadata < 0 || metadata > 15) return -1;
        int existing = this.find(rawId, metadata, context);
        if (existing >= 0) return existing;
        Block block = Block.getBlockById(rawId);
        if (block == null || Block.getIdFromBlock(block) != rawId) return -1;
        if (grass(block, metadata)) return context == 0 ? -1 : this.prepareGrass(rawId, metadata, context, block);
        if (context != 0) return -1;
        if (leaf(block, metadata)) return this.prepareLeaves(rawId, metadata, block);
        if (water(block, metadata)) return this.prepareWater(rawId, metadata, block);
        if (block == Blocks.TALLGRASS && block.getClass() == BlockTallGrass.class)
            return metadata == 1 || metadata == 2 ? this.prepareOverworld(rawId, metadata, block, false) : -1;
        if (block == Blocks.SNOW_LAYER && block.getClass() == BlockSnow.class)
            return metadata <= 7 ? this.prepareOverworld(rawId, metadata, block, true) : -1;
        IBlockState state = safeState(block, metadata);
        if (state == null) return -1;
        return this.prepareGeneralBlock(rawId, metadata, block, state);
    }

    private static @Nullable IBlockState safeState(Block block, int metadata) {
        try {
            @SuppressWarnings("deprecation")
            IBlockState state = block.getStateFromMeta(metadata);
            return state;
        } catch (RuntimeException ignored) {
            return block.getDefaultState();
        }
    }

    public int sampleOwnTint(int rawId, int metadata, int worldX, int worldY, int worldZ, int lookId, @Nullable World world) {
        if (!this.current() || world == null) return 0xFFFFFF;
        int tintIndex = this.ownTintIndices.get(lookId);
        if (tintIndex < 0) return 0xFFFFFF;
        Block block = Block.getBlockById(rawId);
        if (block == null) return 0xFFFFFF;
        IBlockState state = safeState(block, metadata);
        if (state == null) return 0xFFFFFF;
        try {
            this.ownTintPos.setPos(worldX, worldY, worldZ);
            int rgb = this.minecraft.getBlockColors().colorMultiplier(state, world, this.ownTintPos, tintIndex);
            return rgb == -1 ? 0xFFFFFF : (rgb & 0xFFFFFF);
        } catch (RuntimeException | Error ignored) {
            return 0xFFFFFF;
        }
    }

    public boolean isGrass(int rawId, int metadata) {
        if (!this.current() || rawId < 0) return false;
        Block block = Block.getBlockById(rawId);
        boolean grass = block != null && Block.getIdFromBlock(block) == rawId && grass(block, metadata);
        return this.current() && grass;
    }

    private static boolean grass(Block block, int metadata) {
        return block == Blocks.GRASS && block.getClass() == BlockGrass.class && metadata == 0;
    }

    private int prepareGrass(int rawId, int metadata, int context, Block block) {
        float[] top = null, side = null, overlay = null;
        try {
            top = this.average(this.atlas.getTextureExtry("minecraft:blocks/grass_top"));
            if (!this.current()) return -1;
            side = this.average(
                this.atlas.getTextureExtry(
                    context == GrassContext.SNOWY ? "minecraft:blocks/grass_side_snowed"
                        : "minecraft:blocks/grass_side"));
            if (!this.current()) return -1;
            if (context == GrassContext.NORMAL) {
                overlay = this.average(this.atlas.getTextureExtry("minecraft:blocks/grass_side_overlay"), true);
            }
        } catch (IOException | RuntimeException unsupported) {
            top = null;
        } finally {
            this.current();
        }
        if (!this.active || top == null || side == null || (context == GrassContext.NORMAL && overlay == null))
            return -1;
        return this.looks.grass(rawId, metadata, context, top, side, overlay);
    }

    @SuppressWarnings("deprecation")
    private int prepareGeneralBlock(int rawId, int metadata, Block block, IBlockState state) {
        Material mat = state.getMaterial();
        if (block == Blocks.AIR || mat == Material.AIR || mat == Material.BARRIER || mat == Material.STRUCTURE_VOID) {
            return this.looks.airId();
        }
        boolean isLava = mat == Material.LAVA;
        if (!isLava && state.getRenderType() == EnumBlockRenderType.INVISIBLE) {
            return this.looks.airId();
        }

        byte kind;
        if (isLava) {
            kind = Looks.LAVA;
        } else if (mat == Material.PLANTS || mat == Material.VINE || mat == Material.WEB
            || mat == Material.CIRCUITS || mat == Material.FIRE) {
            kind = Looks.PLANT;
        } else if (isNonColliding(state, block)) {
            kind = Looks.PLANT;
        } else {
            kind = Looks.SOLID;
        }

        FaceColor topFace = new FaceColor();
        FaceColor sideFace = new FaceColor();
        Map<TextureAtlasSprite, float[]> localAvg = new IdentityHashMap<>(4);

        try {
            IBakedModel model = this.minecraft.getBlockRendererDispatcher()
                .getBlockModelShapes()
                .getModelForState(state);
            if (model != null) {
                accumulateQuads(model.getQuads(state, EnumFacing.UP, 42L), topFace, localAvg);
                accumulateQuads(model.getQuads(state, EnumFacing.SOUTH, 42L), sideFace, localAvg);
                if (sideFace.isEmpty()) {
                    accumulateQuads(model.getQuads(state, EnumFacing.NORTH, 42L), sideFace, localAvg);
                }
                List<BakedQuad> loose = model.getQuads(state, null, 42L);
                if (loose != null) {
                    for (BakedQuad q : loose) {
                        TextureAtlasSprite sp = validSprite(q.getSprite());
                        if (sp == null) continue;
                        float[] avg = cachedTrueAlpha(sp, localAvg);
                        if (!this.current()) return -1;
                        if (avg == null || avg[3] <= 0.0F) continue;
                        EnumFacing face = q.getFace();
                        if (face == EnumFacing.UP || face == EnumFacing.DOWN) {
                            topFace.add(avg, q.getTintIndex());
                        } else {
                            sideFace.add(avg, q.getTintIndex());
                        }
                    }
                }
                if (topFace.isEmpty() && sideFace.isEmpty()) {
                    TextureAtlasSprite particle = validSprite(model.getParticleTexture());
                    if (particle != null) {
                        float[] avg = cachedTrueAlpha(particle, localAvg);
                        if (!this.current()) return -1;
                        if (avg != null && avg[3] > 0.0F) {
                            topFace.add(avg, -1);
                            sideFace.add(avg, -1);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException | Error ignored) {
            this.current();
        }
        if (!this.active || (topFace.isEmpty() && sideFace.isEmpty())) return this.looks.airId();
        if (topFace.isEmpty()) topFace = sideFace;
        if (sideFace.isEmpty()) sideFace = topFace;

        float[] boxes = (kind == Looks.SOLID || kind == Looks.GLASS)
            ? LegacyShapeExtractor.extract(state, block, metadata, this.tintProbe)
            : null;

        if (mat == Material.WATER) {
            kind = Looks.WATER;
            boxes = null;
        } else if (kind == Looks.SOLID && mat != Material.LEAVES) {
            boolean translucentLayer = false;
            try {
                translucentLayer = block.canRenderInLayer(state, BlockRenderLayer.TRANSLUCENT);
            } catch (RuntimeException | Error ignored) {
                translucentLayer = false;
            }
            if (translucentLayer || mat == Material.GLASS || mat == Material.ICE
                || (boxes == null && topFace.coverage() < 0.55F)) {
                kind = Looks.GLASS;
            }
        }

        int probeIndex = topFace.tintIndex() >= 0 ? topFace.tintIndex() : sideFace.tintIndex();
        LegacyTintProbe.Result tint = probeIndex >= 0
            ? this.tintProbe.probe(this.minecraft.getBlockColors(), state, probeIndex)
            : LegacyTintProbe.NONE;

        int emission = 0;
        try {
            emission = Math.max(0, Math.min(15, state.getLightValue()));
        } catch (RuntimeException | Error ignored) {
            emission = 0;
        }

        int id = this.looks.blockFaces(
            rawId,
            metadata,
            kind,
            topFace,
            sideFace,
            tint.kind,
            tint.constant,
            emission,
            boxes);
        if (id >= 0 && tint.kind == Looks.TINT_OWN && probeIndex >= 0) {
            this.ownTintIndices.put(id, probeIndex);
        }
        return id;
    }

    private void accumulateQuads(@Nullable List<BakedQuad> quads, FaceColor target,
        Map<TextureAtlasSprite, float[]> cache) throws IOException {
        if (quads == null || quads.isEmpty()) return;
        for (BakedQuad q : quads) {
            TextureAtlasSprite sp = validSprite(q.getSprite());
            if (sp == null) continue;
            float[] avg = cachedTrueAlpha(sp, cache);
            if (!this.current()) return;
            if (avg != null && avg[3] > 0.0F) {
                target.add(avg, q.getTintIndex());
            }
        }
    }

    private float @Nullable [] cachedTrueAlpha(TextureAtlasSprite sprite,
        Map<TextureAtlasSprite, float[]> cache) throws IOException {
        if (cache.containsKey(sprite)) return cache.get(sprite);
        float[] avg = this.averageTrueAlpha(sprite);
        cache.put(sprite, avg);
        return avg;
    }

    private boolean isNonColliding(IBlockState state, Block block) {
        if (block instanceof BlockSnow) return false;
        try {
            return state.getCollisionBoundingBox(this.tintProbe, BlockPos.ORIGIN) == Block.NULL_AABB;
        } catch (RuntimeException | Error ignored) {
            return !state.getMaterial().blocksMovement();
        }
    }

    private static @Nullable TextureAtlasSprite validSprite(@Nullable TextureAtlasSprite sprite) {
        if (sprite == null) return null;
        String name = sprite.getIconName();
        return (name == null || name.equals("missingno")) ? null : sprite;
    }

    private static boolean leaf(Block block, int metadata) {
        boolean old = block == Blocks.LEAVES && block.getClass() == BlockOldLeaf.class;
        boolean newer = block == Blocks.LEAVES2 && block.getClass() == BlockNewLeaf.class;
        return (old || newer) && LegacyLeaves.sprite(newer, metadata) != null;
    }

    private int prepareLeaves(int rawId, int metadata, Block block) {
        float[] average = null;
        int fixed = -1;
        try {
            boolean newer = block == Blocks.LEAVES2;
            String sprite = LegacyLeaves.sprite(newer, metadata);
            average = this.average(this.atlas.getTextureExtry("minecraft:blocks/" + sprite), true);
            if (LegacyLeaves.fixedTint(newer, metadata)) {
                int variant = metadata & 3;
                if (!newer && variant == 1) fixed = ColorizerFoliage.getFoliageColorPine();
                else if (!newer && variant == 2) fixed = ColorizerFoliage.getFoliageColorBirch();
                else fixed = ColorizerFoliage.getFoliageColorBasic();
            }
        } catch (IOException | RuntimeException unsupported) {
            average = null;
        } finally {
            this.current();
        }
        if (!this.active || average == null || average[3] <= 0) return -1;
        return this.looks.leaves(rawId, metadata, average, fixed);
    }

    private static boolean water(Block block, int metadata) {
        return metadata >= 0 && metadata <= 15
            && ((block == Blocks.WATER && block.getClass() == BlockStaticLiquid.class)
                || (block == Blocks.FLOWING_WATER && block.getClass() == BlockDynamicLiquid.class));
    }

    private int prepareWater(int rawId, int metadata, Block block) {
        float[] average = null;
        try {
            if (block.getDefaultState().getMaterial() != Material.WATER) return -1;
            average = this.averageWater(this.atlas.getTextureExtry("minecraft:blocks/water_still"));
        } catch (IOException | RuntimeException unsupported) {
            average = null;
        } finally {
            this.current();
        }
        if (!this.active || average == null || average[3] <= 0) return -1;
        return this.looks.water(rawId, metadata, average);
    }

    private int prepareOverworld(int rawId, int metadata, Block block, boolean snow) {
        float[] average = null;
        try {
            IBlockState state = safeState(block, metadata);
            if (state == null) return -1;
            TextureAtlasSprite sprite = snow ? this.atlas.getTextureExtry("minecraft:blocks/snow")
                : this.spriteForFace(state, 1);
            average = this.average(sprite, !snow);
        } catch (IOException | RuntimeException unsupported) {
            average = null;
        } finally {
            this.current();
        }
        if (!this.active || average == null || average[3] <= 0) return -1;
        return snow ? this.looks.snowLayer(rawId, metadata, average) : this.looks.grassPlant(rawId, metadata, average);
    }

    private @Nullable TextureAtlasSprite spriteForFace(IBlockState state, int side) {
        EnumFacing facing = EnumFacing.byIndex(side);
        IBakedModel model = this.minecraft.getBlockRendererDispatcher()
            .getBlockModelShapes()
            .getModelForState(state);
        if (model == null) return null;
        List<BakedQuad> quads = model.getQuads(state, facing, 0L);
        if (quads != null && !quads.isEmpty()) return quads.get(0).getSprite();
        List<BakedQuad> general = model.getQuads(state, null, 0L);
        if (general != null && !general.isEmpty()) return general.get(0).getSprite();
        return model.getParticleTexture();
    }

    private float @Nullable [] averageWater(@Nullable TextureAtlasSprite sprite) throws IOException {
        if (sprite == null) return null;
        String name = sprite.getIconName();
        if (name == null || name.equals("missingno")) return null;
        IResource resource = this.resources
            .getResource(new ResourceLocation("minecraft", "textures/blocks/water_still.png"));
        try (InputStream stream = resource.getInputStream()) {
            IMetadataSection animation = resource.getMetadata("animation");
            if ((animation != null && animation.getClass() != AnimationMetadataSection.class)
                || !this.current()) return null;
            return WaterPng.averageFirstFrame(stream, sprite.getIconWidth(), sprite.getIconHeight(), animation != null);
        }
    }

    private float @Nullable [] averageTrueAlpha(@Nullable TextureAtlasSprite sprite) throws IOException {
        if (sprite == null) return null;
        String name = sprite.getIconName();
        if (name == null || name.equals("missingno")) return null;
        ResourceLocation logical = new ResourceLocation(name);
        ResourceLocation location = new ResourceLocation(
            logical.getNamespace(),
            "textures/" + logical.getPath() + ".png");
        try {
            IResource resource = this.resources.getResource(location);
            try (InputStream stream = resource.getInputStream()) {
                if (resource.getMetadata("animation") != null) return averageFromFrameData(sprite);
                BufferedImage img = ImageIO.read(stream);
                if (img == null) return averageFromFrameData(sprite);
                int w = img.getWidth();
                int h = img.getHeight();
                if (w <= 0 || h <= 0) return null;
                int sampleH = (h > w && (h % w) == 0) ? w : h;
                SpriteAverage avg = new SpriteAverage();
                for (int y = 0; y < sampleH; y++) {
                    for (int x = 0; x < w; x++) {
                        avg.add(img.getRGB(x, y));
                    }
                }
                return avg.finish(w * sampleH);
            }
        } catch (IOException missingResource) {
            return averageFromFrameData(sprite);
        }
    }

    private float @Nullable [] average(@Nullable TextureAtlasSprite sprite) throws IOException {
        return this.average(sprite, false);
    }

    private float @Nullable [] average(@Nullable TextureAtlasSprite sprite, boolean cutout) throws IOException {
        if (sprite == null) return null;
        String name = sprite.getIconName();
        if (name == null || name.equals("missingno")) return null;
        ResourceLocation logical = new ResourceLocation(name);
        ResourceLocation location = new ResourceLocation(
            logical.getNamespace(),
            "textures/" + logical.getPath() + ".png");
        try {
            IResource resource = this.resources.getResource(location);
            try (InputStream stream = resource.getInputStream()) {
                if (resource.getMetadata("animation") != null) return averageFromFrameData(sprite);
                return cutout ? OpaquePng.averageCutout(stream, sprite.getIconWidth(), sprite.getIconHeight())
                    : OpaquePng.average(stream, sprite.getIconWidth(), sprite.getIconHeight());
            }
        } catch (IOException missingResource) {
            return averageFromFrameData(sprite);
        }
    }

    private static float @Nullable [] averageFromFrameData(TextureAtlasSprite sprite) {
        if (sprite.getFrameCount() <= 0) return null;
        int[][] frame = sprite.getFrameTextureData(0);
        if (frame == null || frame.length == 0 || frame[0] == null) return null;
        int w = sprite.getIconWidth();
        int h = sprite.getIconHeight();
        int[] argb = frame[0];
        if (w <= 0 || h <= 0 || argb.length < w * h) return null;
        SpriteAverage avg = new SpriteAverage();
        for (int i = 0; i < w * h; i++) avg.add(argb[i]);
        return avg.finish(w * h);
    }
}
