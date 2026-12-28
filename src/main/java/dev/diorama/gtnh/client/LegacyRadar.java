package dev.diorama.gtnh.client;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.boss.EntityWither;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.monster.EntityBlaze;
import net.minecraft.entity.monster.EntityCaveSpider;
import net.minecraft.entity.monster.EntityCreeper;
import net.minecraft.entity.monster.EntityElderGuardian;
import net.minecraft.entity.monster.EntityEnderman;
import net.minecraft.entity.monster.EntityEndermite;
import net.minecraft.entity.monster.EntityEvoker;
import net.minecraft.entity.monster.EntityGhast;
import net.minecraft.entity.monster.EntityGolem;
import net.minecraft.entity.monster.EntityGuardian;
import net.minecraft.entity.monster.EntityHusk;
import net.minecraft.entity.monster.EntityIllusionIllager;
import net.minecraft.entity.monster.EntityIronGolem;
import net.minecraft.entity.monster.EntityMagmaCube;
import net.minecraft.entity.monster.EntityPigZombie;
import net.minecraft.entity.monster.EntityPolarBear;
import net.minecraft.entity.monster.EntityShulker;
import net.minecraft.entity.monster.EntitySilverfish;
import net.minecraft.entity.monster.EntitySkeleton;
import net.minecraft.entity.monster.EntitySlime;
import net.minecraft.entity.monster.EntitySnowman;
import net.minecraft.entity.monster.EntitySpider;
import net.minecraft.entity.monster.EntityStray;
import net.minecraft.entity.monster.EntityVex;
import net.minecraft.entity.monster.EntityVindicator;
import net.minecraft.entity.monster.EntityWitch;
import net.minecraft.entity.monster.EntityWitherSkeleton;
import net.minecraft.entity.monster.EntityZombie;
import net.minecraft.entity.monster.EntityZombieVillager;
import net.minecraft.entity.monster.IMob;
import net.minecraft.entity.passive.EntityAmbientCreature;
import net.minecraft.entity.passive.EntityAnimal;
import net.minecraft.entity.passive.EntityBat;
import net.minecraft.entity.passive.EntityChicken;
import net.minecraft.entity.passive.EntityCow;
import net.minecraft.entity.passive.EntityDonkey;
import net.minecraft.entity.passive.EntityHorse;
import net.minecraft.entity.passive.EntityLlama;
import net.minecraft.entity.passive.EntityMule;
import net.minecraft.entity.passive.EntitySkeletonHorse;
import net.minecraft.entity.passive.EntityZombieHorse;
import net.minecraft.entity.passive.EntityMooshroom;
import net.minecraft.entity.passive.EntityOcelot;
import net.minecraft.entity.passive.EntityPig;
import net.minecraft.entity.passive.EntityRabbit;
import net.minecraft.entity.passive.EntitySheep;
import net.minecraft.entity.passive.EntitySquid;
import net.minecraft.entity.passive.EntityVillager;
import net.minecraft.entity.passive.EntityWaterMob;
import net.minecraft.entity.passive.EntityWolf;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.scoreboard.Team;
import net.minecraft.util.ResourceLocation;

import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import dev.diorama.Projection;
import dev.diorama.gtnh.client.MinimapOptions.RadarStyle;

/**
 * Upstream-matching entity radar for 1.12.2 Forge (zero Mixins).
 * Supports upstream Diorama's three styles:
 * - HEADS (default): pixel-art player/mob faces cut from each entity's live texture with 1-texel
 *   black outline, dark backing, and drop shadow; beveled pixel dots for unlisted/modded mobs.
 * - FRAMED: player face on a smooth dark disc, mob faces in kind-colored framed dark boxes, and
 *   anti-aliased circular dots/carets for fallback entities.
 * - DOTS: compact beveled pixel dots with drop shadow, black outline, and top-left highlight.
 */
final class LegacyRadar {

    static final int MAX_ENTITIES = 200;
    static final double MINIMAP_HEIGHT_RANGE = 24.0;
    static final double FULLSCREEN_HEIGHT_RANGE = 48.0;
    private static final double CARET_HEIGHT = 3.0;
    private static final int ICON_TEX_SIZE = 32;
    private static final int TEXTURE_REFRESH_TICKS = 40;

    enum Kind {
        ITEM(0xFF55FFFF, 2.0f),
        PASSIVE(0xFF62D96B, 5.0f),
        NEUTRAL(0xFFF2C14E, 5.0f),
        HOSTILE(0xFFEF4B4B, 5.0f),
        PLAYER(0xFFFFFFFF, 8.0f);

        final int color;
        final float baseSize;

        Kind(int color, float baseSize) {
            this.color = color;
            this.baseSize = baseSize;
        }
    }

    record Blip(Entity entity, Kind kind, double sx, double sy, double dy, double distSq, int alpha, float size) {}

    private record Piece(int u, int v, int w, int h, int dx, int dy) {}

    private record Face(int texW, int texH, int w, int h, Piece[] pieces) {
        Face(int texW, int texH, int u, int v, int w, int h) {
            this(texW, texH, w, h, new Piece[] { new Piece(u, v, w, h, 0, 0) });
        }

        Face(int texW, int texH, int u, int v, int w, int h, @Nullable Piece feature, @Nullable Piece hat) {
            this(texW, texH, w, h, buildPieces(new Piece(u, v, w, h, 0, 0), feature, hat));
        }

        private static Piece[] buildPieces(Piece base, @Nullable Piece feature, @Nullable Piece hat) {
            int n = 1 + (feature != null ? 1 : 0) + (hat != null ? 1 : 0);
            Piece[] out = new Piece[n];
            int idx = 0;
            out[idx++] = base;
            if (feature != null) out[idx++] = feature;
            if (hat != null) out[idx] = hat;
            return out;
        }
    }

    private record CachedTex(@Nullable ResourceLocation loc, int age) {}

    private static final Piece HUMANOID_HAT = new Piece(40, 8, 8, 8, 0, 0);
    private static final Piece VILLAGER_NOSE = new Piece(26, 2, 2, 3, 3, 7);
    private static final Piece VILLAGER_HAT = new Piece(40, 8, 8, 10, 0, 0);

    private static final Map<Class<?>, Face> FACES = new HashMap<>();
    private static final Map<Class<?>, Method> TEXTURE_METHODS = new HashMap<>();
    private static final Method MISSING_METHOD;
    private static final Map<Entity, CachedTex> ENTITY_TEXTURES = new WeakHashMap<>();

    private static @Nullable DynamicTexture dotTexture;
    private static @Nullable DynamicTexture caretTexture;

    static {
        try {
            MISSING_METHOD = Object.class.getMethod("toString");
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }

        Face zombie = new Face(64, 64, 8, 8, 8, 8, null, HUMANOID_HAT);
        FACES.put(EntityZombie.class, zombie);
        FACES.put(EntityHusk.class, zombie);
        FACES.put(EntityPigZombie.class, zombie);

        Face villager = new Face(64, 64, 8, 8, 8, 10, VILLAGER_NOSE, VILLAGER_HAT);
        FACES.put(EntityVillager.class, villager);
        FACES.put(EntityZombieVillager.class, villager);
        FACES.put(EntityVindicator.class, villager);
        FACES.put(EntityEvoker.class, villager);
        FACES.put(EntityIllusionIllager.class, villager);
        FACES.put(EntityWitch.class, new Face(64, 128, 8, 8, 8, 10, VILLAGER_NOSE, null));
        FACES.put(EntityIronGolem.class, new Face(128, 128, 8, 8, 8, 10, VILLAGER_NOSE, null));

        Face skeleton = new Face(64, 32, 8, 8, 8, 8, null, HUMANOID_HAT);
        FACES.put(EntitySkeleton.class, skeleton);
        FACES.put(EntityStray.class, skeleton);
        FACES.put(EntityWitherSkeleton.class, skeleton);
        FACES.put(EntityCreeper.class, new Face(64, 32, 8, 8, 8, 8));
        Face spider = new Face(64, 32, 40, 12, 8, 8);
        FACES.put(EntitySpider.class, spider);
        FACES.put(EntityCaveSpider.class, spider);
        FACES.put(EntityEnderman.class, new Face(64, 32, 8, 8, 8, 8));
        FACES.put(EntityBlaze.class, new Face(64, 32, 8, 8, 8, 8));
        FACES.put(EntitySnowman.class, new Face(64, 64, 8, 8, 8, 8));
        FACES.put(EntityVex.class, new Face(64, 64, 8, 8, 8, 8));
        FACES.put(EntityWither.class, new Face(64, 64, 8, 8, 8, 8));

        Face cow = new Face(64, 32, 6, 6, 8, 8);
        FACES.put(EntityCow.class, cow);
        FACES.put(EntityMooshroom.class, cow);
        FACES.put(EntityPig.class, new Face(64, 32, 8, 8, 8, 8, new Piece(17, 17, 4, 3, 2, 4), null));
        FACES.put(EntitySheep.class, new Face(64, 32, 8, 8, 6, 6));
        FACES.put(EntityChicken.class, new Face(64, 32, 3, 3, 4, 6, new Piece(16, 2, 4, 2, 0, 2), null));
        FACES.put(EntityWolf.class, new Face(64, 32, 4, 4, 6, 6));
        FACES.put(EntityOcelot.class, new Face(64, 32, 5, 5, 5, 4));
        FACES.put(EntityRabbit.class, new Face(64, 32, 37, 5, 5, 4));
        FACES.put(EntityPolarBear.class, new Face(128, 64, 7, 7, 7, 7));
        FACES.put(EntitySlime.class, new Face(64, 32, 8, 8, 8, 8));
        FACES.put(EntityMagmaCube.class, new Face(64, 32, 8, 8, 8, 8));
        FACES.put(EntityGhast.class, new Face(64, 32, 16, 16, 16, 16));
        FACES.put(EntitySquid.class, new Face(64, 32, 12, 12, 12, 16));
        Face guardian = new Face(64, 64, 16, 16, 16, 16);
        FACES.put(EntityGuardian.class, guardian);
        FACES.put(EntityElderGuardian.class, guardian);
        FACES.put(EntityBat.class, new Face(64, 64, 6, 6, 6, 6));
        FACES.put(EntityShulker.class, new Face(64, 64, 6, 58, 6, 6));
        FACES.put(EntitySilverfish.class, new Face(64, 32, 4, 4, 4, 3));
        FACES.put(EntityEndermite.class, new Face(64, 32, 3, 3, 4, 3));
        // 1.12.2 Llama (128x64: head 8x8 at 6,20 + snout 4x4 at 9,9) & Horse family (128x128: head front 5x5 at 7,7)
        FACES.put(EntityLlama.class, new Face(128, 64, 6, 20, 8, 8, new Piece(9, 9, 4, 4, 2, 4), null));
        Face horse = new Face(128, 128, 7, 7, 5, 5);
        FACES.put(EntityHorse.class, horse);
        FACES.put(EntityDonkey.class, horse);
        FACES.put(EntityMule.class, horse);
        FACES.put(EntitySkeletonHorse.class, horse);
        FACES.put(EntityZombieHorse.class, horse);
    }

    private LegacyRadar() {}

    static @Nullable Kind classify(Entity entity) {
        if (entity instanceof EntityPlayer) return Kind.PLAYER;
        if (entity instanceof EntityItem) return Kind.ITEM;
        if (entity instanceof EntityWolf
            || entity instanceof EntityEnderman
            || entity instanceof EntityPigZombie
            || entity instanceof EntityIronGolem
            || entity instanceof EntityPolarBear
            || entity instanceof EntityLlama
            || entity instanceof EntitySpider) {
            return Kind.NEUTRAL;
        }
        if (entity instanceof IMob) return Kind.HOSTILE;
        if (entity instanceof EntityAnimal
            || entity instanceof EntityAmbientCreature
            || entity instanceof EntityWaterMob
            || entity instanceof EntityVillager
            || entity instanceof EntityGolem
            || entity instanceof EntityLiving) {
            return Kind.PASSIVE;
        }
        return null;
    }

    private static boolean hidden(Entity entity, EntityPlayer self) {
        if (entity.isInvisible() && entity.isInvisibleToPlayer(self)) return true;
        if (!entity.isSneaking()) return false;
        Team team = entity.getTeam();
        return team == null || team != self.getTeam();
    }

    private static double lerp(double oldVal, double newVal, float partialTicks) {
        return oldVal + (newVal - oldVal) * partialTicks;
    }

    /** Matches upstream Radar.alphaFor: smooth fade beyond 8 blocks vertically, floor 0.45. */
    private static int alphaFor(double dy) {
        double fade = Math.max(0.0, Math.abs(dy) - 8.0) / 40.0;
        return (int) Math.round(255.0 * Math.max(0.45, 1.0 - fade));
    }

    private static int withAlpha(int argb, int alpha) {
        int a = ((argb >>> 24) & 0xFF) * alpha / 255;
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    static List<Blip> collectMinimap(Minecraft mc, MinimapViewport viewport,
        double drawX, double drawY, double drawSize,
        int boxX, int boxY, int boxSize, boolean rotated, float rotDeg, float partialTicks) {
        if (!ClientMinimap.options().radar) return List.of();
        WorldClient world = mc.world;
        EntityPlayer self = mc.player;
        Entity viewer = mc.getRenderViewEntity();
        if (world == null || self == null || viewer == null || boxSize < 8) return List.of();

        double selfX = lerp(viewer.lastTickPosX, viewer.posX, partialTicks);
        double selfY = lerp(viewer.lastTickPosY, viewer.posY, partialTicks);
        double selfZ = lerp(viewer.lastTickPosZ, viewer.posZ, partialTicks);
        double centerX = boxX + boxSize / 2.0;
        double centerY = boxY + boxSize / 2.0;
        double rad = rotated ? Math.toRadians(rotDeg) : 0.0;
        double cos = rotated ? Math.cos(rad) : 1.0;
        double sin = rotated ? Math.sin(rad) : 0.0;
        double margin = 10.0;

        return collect(world, self, viewer, selfX, selfY, selfZ, partialTicks,
            MINIMAP_HEIGHT_RANGE, 1.0,
            (ex, ey, ez) -> {
                double sx = drawX + viewport.normalizedX(Projection.u(ex, ez)) * drawSize;
                if (!rotated) return sx;
                double sy = drawY + viewport.normalizedY(Projection.v(ex, ey, ez)) * drawSize;
                return centerX + (sx - centerX) * cos - (sy - centerY) * sin;
            },
            (ex, ey, ez) -> {
                double sy = drawY + viewport.normalizedY(Projection.v(ex, ey, ez)) * drawSize;
                if (!rotated) return sy;
                double sx = drawX + viewport.normalizedX(Projection.u(ex, ez)) * drawSize;
                return centerY + (sx - centerX) * sin + (sy - centerY) * cos;
            },
            boxX - margin, boxY - margin, boxX + boxSize + margin, boxY + boxSize + margin);
    }

    static List<Blip> collectFullscreen(Minecraft mc, MapViewportController view,
        int width, int height, float partialTicks) {
        if (!ClientMinimap.options().radar) return List.of();
        WorldClient world = mc.world;
        EntityPlayer self = mc.player;
        Entity viewer = mc.getRenderViewEntity();
        if (world == null || self == null || viewer == null) return List.of();

        double selfX = lerp(viewer.lastTickPosX, viewer.posX, partialTicks);
        double selfY = lerp(viewer.lastTickPosY, viewer.posY, partialTicks);
        double selfZ = lerp(viewer.lastTickPosZ, viewer.posZ, partialTicks);
        double scaleBoost = Math.max(1.0, Math.min(1.5, view.pixelsPerUnit() * 0.45));
        double margin = 14.0;
        return collect(world, self, viewer, selfX, selfY, selfZ, partialTicks,
            FULLSCREEN_HEIGHT_RANGE, scaleBoost,
            (ex, ey, ez) -> view.screenX(Projection.u(ex, ez)),
            (ex, ey, ez) -> view.screenY(Projection.v(ex, ey, ez)),
            -margin, -margin, width + margin, height + margin);
    }

    @FunctionalInterface
    private interface CoordProjector {
        double project(double x, double y, double z);
    }

    private static List<Blip> collect(WorldClient world, EntityPlayer self, Entity viewer,
        double selfX, double selfY, double selfZ, float partialTicks,
        double maxHeightDiff, double scaleBoost,
        CoordProjector projX, CoordProjector projY,
        double minX, double minY, double maxX, double maxY) {

        List<Blip> found = new ArrayList<>();
        for (Entity entity : world.loadedEntityList) {
            if (entity == null || entity == self || entity == viewer || entity.isDead || !entity.isEntityAlive()) {
                continue;
            }
            Kind kind = classify(entity);
            if (kind == null) continue;
            double ey = lerp(entity.lastTickPosY, entity.posY, partialTicks);
            double dy = ey - selfY;
            if (kind != Kind.PLAYER && Math.abs(dy) > maxHeightDiff) continue;
            if (hidden(entity, self)) continue;

            double ex = lerp(entity.lastTickPosX, entity.posX, partialTicks);
            double ez = lerp(entity.lastTickPosZ, entity.posZ, partialTicks);
            double sx = projX.project(ex, ey, ez);
            double sy = projY.project(ex, ey, ez);
            if (sx < minX || sx > maxX || sy < minY || sy > maxY) continue;

            double dx = ex - selfX;
            double dz = ez - selfZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            float size = (float) (kind.baseSize * (kind == Kind.ITEM ? Math.min(1.25, scaleBoost) : scaleBoost));
            found.add(new Blip(entity, kind, sx, sy, dy, distSq, alphaFor(dy), size));
        }

        if (found.size() > MAX_ENTITIES) {
            found.sort(Comparator
                .comparing((Blip b) -> b.kind() == Kind.PLAYER ? 0 : 1)
                .thenComparingDouble(Blip::distSq));
            found = new ArrayList<>(found.subList(0, MAX_ENTITIES));
        }
        found.sort(Comparator.comparingInt(b -> b.kind().ordinal()));
        return found;
    }

    private record TexQuad(double x0, double y0, double x1, double y1,
        double u0, double v0, double u1, double v1, int argb) {}

    private record SmoothIcon(double x, double y, double size, int argb, boolean flipY) {}

    static void drawBlips(Minecraft mc, Tessellator tess, BufferBuilder buf, List<Blip> blips,
        @Nullable Boolean onlyPlayers, int guiScale) {
        if (blips.isEmpty()) return;
        RadarStyle style = ClientMinimap.options().radarStyle;
        double scale = Math.max(1, guiScale);

        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GlStateManager.disableLighting();
        GlStateManager.disableDepth();
        GlStateManager.disableAlpha();
        GlStateManager.disableCull();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(
            GlStateManager.SourceFactor.SRC_ALPHA,
            GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
            GlStateManager.SourceFactor.ONE,
            GlStateManager.DestFactor.ZERO);

        List<SmoothIcon> smoothDots = null;
        List<SmoothIcon> smoothCarets = null;
        Map<ResourceLocation, List<TexQuad>> texGroups = null;
        boolean untexturedOpen = false;

        // Pass 1: All untextured quads (item dots, beveled dots, pixel frames, framed mob boxes) in ONE batch
        if (onlyPlayers == null || !onlyPlayers.booleanValue()) {
            boolean hasItems = blips.get(0).kind() == Kind.ITEM;
            if (hasItems) {
                GlStateManager.disableTexture2D();
                buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
                untexturedOpen = true;
                for (int pass = 0; pass < 2; pass++) {
                    for (Blip blip : blips) {
                        if (blip.kind() != Kind.ITEM) break;
                        int d = Math.max(1, Math.round(blip.size()));
                        double x0 = blip.sx() - d * 0.5;
                        double y0 = blip.sy() - d * 0.5;
                        if (pass == 0) {
                            quad(buf, x0 - 1.0, y0 - 1.0, x0 + d + 1.0, y0 + d + 1.0, withAlpha(0xFF000000, blip.alpha()));
                        } else {
                            quad(buf, x0, y0, x0 + d, y0 + d, withAlpha(Kind.ITEM.color, blip.alpha()));
                        }
                    }
                }
            }
        }

        for (Blip blip : blips) {
            if (blip.kind() == Kind.ITEM) continue;
            boolean isPlayer = blip.kind() == Kind.PLAYER;
            if (onlyPlayers != null && isPlayer != onlyPlayers.booleanValue()) continue;

            int alpha = blip.alpha();
            float s = blip.size();
            boolean handledFace = false;

            if (style != RadarStyle.DOTS) {
                if (isPlayer && blip.entity() instanceof AbstractClientPlayer player) {
                    ResourceLocation skin = player.getLocationSkin();
                    if (skin != null) {
                        handledFace = true;
                        int white = withAlpha(0xFFFFFFFF, alpha);
                        if (style == RadarStyle.FRAMED) {
                            if (smoothDots == null) smoothDots = new ArrayList<>();
                            float disc = s * 1.55f;
                            smoothDots.add(new SmoothIcon(blip.sx() - disc * 0.5, blip.sy() - disc * 0.5, disc, withAlpha(0xFF101418, alpha), false));
                            double x0 = blip.sx() - s * 0.5;
                            double y0 = blip.sy() - s * 0.5;
                            if (texGroups == null) texGroups = new LinkedHashMap<>();
                            List<TexQuad> list = texGroups.computeIfAbsent(skin, k -> new ArrayList<>());
                            list.add(new TexQuad(x0, y0, x0 + s, y0 + s, 8.0 / 64.0, 8.0 / 64.0, 16.0 / 64.0, 16.0 / 64.0, white));
                            list.add(new TexQuad(x0, y0, x0 + s, y0 + s, 40.0 / 64.0, 8.0 / 64.0, 48.0 / 64.0, 16.0 / 64.0, white));
                        } else {
                            if (!untexturedOpen) {
                                GlStateManager.disableTexture2D();
                                buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
                                untexturedOpen = true;
                            }
                            double texel = texelSize(s, 8, scale);
                            double x0 = blip.sx() - 4.0 * texel;
                            double y0 = blip.sy() - 4.0 * texel;
                            appendPixelFrame(buf, x0, y0, 8, 8, texel, withAlpha(0xFF000000, alpha), alpha);
                            if (texGroups == null) texGroups = new LinkedHashMap<>();
                            List<TexQuad> list = texGroups.computeIfAbsent(skin, k -> new ArrayList<>());
                            list.add(new TexQuad(x0, y0, x0 + 8 * texel, y0 + 8 * texel, 8.0 / 64.0, 8.0 / 64.0, 16.0 / 64.0, 16.0 / 64.0, white));
                            list.add(new TexQuad(x0, y0, x0 + 8 * texel, y0 + 8 * texel, 40.0 / 64.0, 8.0 / 64.0, 48.0 / 64.0, 16.0 / 64.0, white));
                        }
                    }
                } else {
                    Face face = faceFor(blip.entity());
                    if (face != null) {
                        ResourceLocation loc = entityTexture(mc, blip.entity());
                        if (loc != null) {
                            handledFace = true;
                            if (!untexturedOpen) {
                                GlStateManager.disableTexture2D();
                                buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
                                untexturedOpen = true;
                            }
                            double fx0, fy0, sx, sy;
                            if (style == RadarStyle.FRAMED) {
                                int box = Math.round(s * 1.6f);
                                double x0 = blip.sx() - box * 0.5;
                                double y0 = blip.sy() - box * 0.5;
                                quad(buf, x0 - 1.0, y0 - 1.0, x0 + box + 1.0, y0 + box + 1.0, withAlpha(blip.kind().color, alpha));
                                quad(buf, x0, y0, x0 + box, y0 + box, withAlpha(0xFF101418, alpha));
                                double inner = Math.max(2.0, box - 2.0);
                                double fScale = inner / Math.max(face.w(), face.h());
                                fx0 = blip.sx() - face.w() * fScale * 0.5;
                                fy0 = blip.sy() - face.h() * fScale * 0.5;
                                sx = fScale;
                                sy = fScale;
                            } else {
                                int span = Math.max(face.w(), face.h());
                                double texel = texelSize(s * 1.6f, span, scale);
                                fx0 = blip.sx() - face.w() * texel * 0.5;
                                fy0 = blip.sy() - face.h() * texel * 0.5;
                                appendPixelFrame(buf, fx0, fy0, face.w(), face.h(), texel, withAlpha(0xFF000000, alpha), alpha);
                                sx = texel;
                                sy = texel;
                            }
                            if (texGroups == null) texGroups = new LinkedHashMap<>();
                            List<TexQuad> list = texGroups.computeIfAbsent(loc, k -> new ArrayList<>());
                            int white = withAlpha(0xFFFFFFFF, alpha);
                            for (Piece p : face.pieces()) {
                                double px0 = fx0 + p.dx() * sx;
                                double py0 = fy0 + p.dy() * sy;
                                list.add(new TexQuad(
                                    px0, py0, px0 + p.w() * sx, py0 + p.h() * sy,
                                    (double) p.u() / face.texW(), (double) p.v() / face.texH(),
                                    (double) (p.u() + p.w()) / face.texW(), (double) (p.v() + p.h()) / face.texH(),
                                    white));
                            }
                        }
                    }
                }
            }

            if (!handledFace) {
                if (style == RadarStyle.FRAMED) {
                    if (smoothDots == null) smoothDots = new ArrayList<>();
                    float outer = s + 2.0f;
                    smoothDots.add(new SmoothIcon(blip.sx() - outer * 0.5, blip.sy() - outer * 0.5, outer, withAlpha(0xE0101418, alpha), false));
                    smoothDots.add(new SmoothIcon(blip.sx() - s * 0.5, blip.sy() - s * 0.5, s, withAlpha(blip.kind().color, alpha), false));
                } else {
                    if (!untexturedOpen) {
                        GlStateManager.disableTexture2D();
                        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
                        untexturedOpen = true;
                    }
                    appendBeveledDot(buf, blip);
                }
            }

            if (Math.abs(blip.dy()) > CARET_HEIGHT && style == RadarStyle.FRAMED) {
                if (smoothCarets == null) smoothCarets = new ArrayList<>();
                boolean down = blip.dy() < 0;
                float caretSize = Math.max(4.0f, s * 0.7f);
                double cx = blip.sx() + s * 0.55 + caretSize * 0.3;
                double cy = blip.sy() - s * 0.45;
                float outer = caretSize + 2.0f;
                smoothCarets.add(new SmoothIcon(cx - outer * 0.5, cy - outer * 0.5, outer, withAlpha(0xE0101418, alpha), down));
                smoothCarets.add(new SmoothIcon(cx - caretSize * 0.5, cy - caretSize * 0.5, caretSize, withAlpha(0xFFFFFFFF, alpha), down));
            }
        }
        if (untexturedOpen) {
            tess.draw();
        }

        // Pass 2: Smooth discs (FRAMED player backing & fallback dots) in ONE batch
        if (smoothDots != null && !smoothDots.isEmpty()) {
            drawSmoothBatch(tess, buf, dotTexture().getGlTextureId(), smoothDots);
        }

        // Pass 3: Entity/player faces grouped by texture (1 bindTexture + 1 tess.draw() per unique texture)
        if (texGroups != null && !texGroups.isEmpty()) {
            GlStateManager.enableTexture2D();
            GlStateManager.color(1f, 1f, 1f, 1f);
            for (Map.Entry<ResourceLocation, List<TexQuad>> entry : texGroups.entrySet()) {
                mc.getTextureManager().bindTexture(entry.getKey());
                buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX_COLOR);
                for (TexQuad q : entry.getValue()) {
                    int a = (q.argb() >>> 24) & 0xFF;
                    int r = (q.argb() >>> 16) & 0xFF;
                    int g = (q.argb() >>> 8) & 0xFF;
                    int b = q.argb() & 0xFF;
                    buf.pos(q.x0(), q.y1(), 0).tex(q.u0(), q.v1()).color(r, g, b, a).endVertex();
                    buf.pos(q.x1(), q.y1(), 0).tex(q.u1(), q.v1()).color(r, g, b, a).endVertex();
                    buf.pos(q.x1(), q.y0(), 0).tex(q.u1(), q.v0()).color(r, g, b, a).endVertex();
                    buf.pos(q.x0(), q.y0(), 0).tex(q.u0(), q.v0()).color(r, g, b, a).endVertex();
                }
                tess.draw();
            }
        }

        // Pass 4: Height carets in ONE batch
        if (style == RadarStyle.FRAMED) {
            if (smoothCarets != null && !smoothCarets.isEmpty()) {
                drawSmoothBatch(tess, buf, caretTexture().getGlTextureId(), smoothCarets);
            }
        } else {
            boolean caretOpen = false;
            for (Blip blip : blips) {
                if (blip.kind() == Kind.ITEM) continue;
                boolean isPlayer = blip.kind() == Kind.PLAYER;
                if (onlyPlayers != null && isPlayer != onlyPlayers.booleanValue()) continue;
                if (Math.abs(blip.dy()) <= CARET_HEIGHT) continue;
                if (!caretOpen) {
                    GlStateManager.disableTexture2D();
                    buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
                    caretOpen = true;
                }
                float s = blip.size();
                appendPixelCaret(buf, blip.sx() + s * 0.7 + 1.0, blip.sy() - s * 0.5, blip.dy() < 0, blip.alpha());
            }
            if (caretOpen) {
                tess.draw();
            }
        }
        GlStateManager.color(1f, 1f, 1f, 1f);
    }

    private static void appendBeveledDot(BufferBuilder buf, Blip blip) {
        int alpha = blip.alpha();
        int d = Math.max(2, Math.round(blip.size() * (blip.kind() == Kind.PLAYER ? 0.6f : 0.8f)));
        double x0 = blip.sx() - d * 0.5;
        double y0 = blip.sy() - d * 0.5;
        quad(buf, x0, y0, x0 + d + 2.0, y0 + d + 2.0, withAlpha(0x60000000, alpha));
        quad(buf, x0 - 1.0, y0 - 1.0, x0 + d + 1.0, y0 + d + 1.0, withAlpha(0xFF000000, alpha));
        quad(buf, x0, y0, x0 + d, y0 + d, withAlpha(blip.kind().color, alpha));
        if (d >= 3) {
            int light = withAlpha(0x50FFFFFF, alpha);
            quad(buf, x0, y0, x0 + d - 1.0, y0 + 1.0, light);
            quad(buf, x0, y0 + 1.0, x0 + 1.0, y0 + d - 1.0, light);
        }
    }

    private static void appendPixelFrame(BufferBuilder buf,
        double x0, double y0, int w, int h, double texel, int outline, int alpha) {
        quad(buf, x0, y0, x0 + (w + 2) * texel, y0 + (h + 2) * texel, withAlpha(0x60000000, alpha));
        quad(buf, x0 - texel, y0 - texel, x0 + (w + 1) * texel, y0 + (h + 1) * texel, outline);
        quad(buf, x0, y0, x0 + w * texel, y0 + h * texel, withAlpha(0xFF101418, alpha));
    }

    private static void appendPixelCaret(BufferBuilder buf, double cx, double cy, boolean down, int alpha) {
        int black = withAlpha(0xFF000000, alpha);
        int white = withAlpha(0xFFFFFFFF, alpha);
        for (int pass = 0; pass < 2; pass++) {
            int grow = pass == 0 ? 1 : 0;
            int col = pass == 0 ? black : white;
            for (int row = 0; row < 3; row++) {
                double y = down ? cy + 1.0 - row : cy - 1.0 + row;
                quad(buf, cx - row - grow, y - grow, cx + row + 1.0 + grow, y + 1.0 + grow, col);
            }
        }
    }

    private static void drawSmoothBatch(Tessellator tess, BufferBuilder buf, int glId, List<SmoothIcon> icons) {
        GlStateManager.enableTexture2D();
        GlStateManager.bindTexture(glId);
        GlStateManager.color(1f, 1f, 1f, 1f);
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX_COLOR);
        for (SmoothIcon icon : icons) {
            int a = (icon.argb() >>> 24) & 0xFF;
            int r = (icon.argb() >>> 16) & 0xFF;
            int g = (icon.argb() >>> 8) & 0xFF;
            int b = icon.argb() & 0xFF;
            double vTop = icon.flipY() ? 1.0 : 0.0;
            double vBot = icon.flipY() ? 0.0 : 1.0;
            double x = icon.x(), y = icon.y(), sz = icon.size();
            buf.pos(x, y + sz, 0).tex(0.0, vBot).color(r, g, b, a).endVertex();
            buf.pos(x + sz, y + sz, 0).tex(1.0, vBot).color(r, g, b, a).endVertex();
            buf.pos(x + sz, y, 0).tex(1.0, vTop).color(r, g, b, a).endVertex();
            buf.pos(x, y, 0).tex(0.0, vTop).color(r, g, b, a).endVertex();
        }
        tess.draw();
    }

    private static void drawItemDots(Tessellator tess, BufferBuilder buf, List<Blip> blips) {
        boolean hasItems = false;
        for (Blip b : blips) {
            if (b.kind() == Kind.ITEM) {
                hasItems = true;
                break;
            }
            break; // Sorted by Kind.ordinal(), ITEM is 0
        }
        if (!hasItems) return;

        GlStateManager.disableTexture2D();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        for (int pass = 0; pass < 2; pass++) {
            for (Blip blip : blips) {
                if (blip.kind() != Kind.ITEM) break;
                int d = Math.max(1, Math.round(blip.size()));
                double x0 = blip.sx() - d * 0.5;
                double y0 = blip.sy() - d * 0.5;
                if (pass == 0) {
                    quad(buf, x0 - 1.0, y0 - 1.0, x0 + d + 1.0, y0 + d + 1.0, withAlpha(0xFF000000, blip.alpha()));
                } else {
                    quad(buf, x0, y0, x0 + d, y0 + d, withAlpha(Kind.ITEM.color, blip.alpha()));
                }
            }
        }
        tess.draw();
    }

    /** Upstream Radar.pixelHead: pixel-aligned head with 1-texel black outline and drop shadow. */
    private static void drawPixelHead(Minecraft mc, Tessellator tess, BufferBuilder buf, Blip blip, double guiScale) {
        int alpha = blip.alpha();
        float s = blip.size();

        if (blip.kind() == Kind.PLAYER && blip.entity() instanceof AbstractClientPlayer player) {
            ResourceLocation skin = player.getLocationSkin();
            if (skin != null) {
                double texel = texelSize(s, 8, guiScale);
                double x0 = blip.sx() - 4.0 * texel;
                double y0 = blip.sy() - 4.0 * texel;
                drawPixelFrame(tess, buf, x0, y0, 8, 8, texel, withAlpha(0xFF000000, alpha), alpha);
                drawTexturedPiece(mc, tess, buf, skin, x0, y0, 8 * texel, 8 * texel, 8, 8, 8, 8, 64, 64, alpha);
                drawTexturedPiece(mc, tess, buf, skin, x0, y0, 8 * texel, 8 * texel, 40, 8, 8, 8, 64, 64, alpha);
                return;
            }
        }

        Face face = faceFor(blip.entity());
        if (face != null) {
            ResourceLocation loc = entityTexture(mc, blip.entity());
            if (loc != null) {
                int span = Math.max(face.w(), face.h());
                double texel = texelSize(s * 1.6f, span, guiScale);
                double x0 = blip.sx() - face.w() * texel * 0.5;
                double y0 = blip.sy() - face.h() * texel * 0.5;
                drawPixelFrame(tess, buf, x0, y0, face.w(), face.h(), texel, withAlpha(0xFF000000, alpha), alpha);
                drawFacePieces(mc, tess, buf, loc, face, x0, y0, texel, texel, alpha);
                return;
            }
        }

        drawBeveledDot(tess, buf, blip);
    }

    /** Upstream Radar.framed: player face on dark disc, mob face in kind-colored framed dark box. */
    private static void drawFramed(Minecraft mc, Tessellator tess, BufferBuilder buf, Blip blip) {
        int alpha = blip.alpha();
        float s = blip.size();

        if (blip.kind() == Kind.PLAYER && blip.entity() instanceof AbstractClientPlayer player) {
            ResourceLocation skin = player.getLocationSkin();
            if (skin != null) {
                drawSmoothDot(tess, buf, blip.sx(), blip.sy(), s * 1.55f, withAlpha(0xFF101418, alpha));
                double x0 = blip.sx() - s * 0.5;
                double y0 = blip.sy() - s * 0.5;
                drawTexturedPiece(mc, tess, buf, skin, x0, y0, s, s, 8, 8, 8, 8, 64, 64, alpha);
                drawTexturedPiece(mc, tess, buf, skin, x0, y0, s, s, 40, 8, 8, 8, 64, 64, alpha);
                return;
            }
        }

        Face face = faceFor(blip.entity());
        if (face != null) {
            ResourceLocation loc = entityTexture(mc, blip.entity());
            if (loc != null) {
                int box = Math.round(s * 1.6f);
                double x0 = blip.sx() - box * 0.5;
                double y0 = blip.sy() - box * 0.5;
                GlStateManager.disableTexture2D();
                buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
                quad(buf, x0 - 1.0, y0 - 1.0, x0 + box + 1.0, y0 + box + 1.0, withAlpha(blip.kind().color, alpha));
                quad(buf, x0, y0, x0 + box, y0 + box, withAlpha(0xFF101418, alpha));
                tess.draw();

                double inner = Math.max(2.0, box - 2.0);
                double scale = inner / Math.max(face.w(), face.h());
                double fx0 = blip.sx() - face.w() * scale * 0.5;
                double fy0 = blip.sy() - face.h() * scale * 0.5;
                drawFacePieces(mc, tess, buf, loc, face, fx0, fy0, scale, scale, alpha);
                return;
            }
        }

        drawSmoothDot(tess, buf, blip.sx(), blip.sy(), s + 2.0f, withAlpha(0xE0101418, alpha));
        drawSmoothDot(tess, buf, blip.sx(), blip.sy(), s, withAlpha(blip.kind().color, alpha));
    }

    /** Upstream Radar.dot: compact square dot with drop shadow, black outline, and top-left highlight. */
    private static void drawBeveledDot(Tessellator tess, BufferBuilder buf, Blip blip) {
        int alpha = blip.alpha();
        int d = Math.max(2, Math.round(blip.size() * (blip.kind() == Kind.PLAYER ? 0.6f : 0.8f)));
        double x0 = blip.sx() - d * 0.5;
        double y0 = blip.sy() - d * 0.5;
        GlStateManager.disableTexture2D();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        quad(buf, x0, y0, x0 + d + 2.0, y0 + d + 2.0, withAlpha(0x60000000, alpha));
        quad(buf, x0 - 1.0, y0 - 1.0, x0 + d + 1.0, y0 + d + 1.0, withAlpha(0xFF000000, alpha));
        quad(buf, x0, y0, x0 + d, y0 + d, withAlpha(blip.kind().color, alpha));
        if (d >= 3) {
            int light = withAlpha(0x50FFFFFF, alpha);
            quad(buf, x0, y0, x0 + d - 1.0, y0 + 1.0, light);
            quad(buf, x0, y0 + 1.0, x0 + 1.0, y0 + d - 1.0, light);
        }
        tess.draw();
    }

    private static double texelSize(float target, int texels, double guiScale) {
        long pixels = Math.max(1L, Math.round(target * guiScale / texels));
        return pixels / guiScale;
    }

    private static void drawPixelFrame(Tessellator tess, BufferBuilder buf,
        double x0, double y0, int w, int h, double texel, int outline, int alpha) {
        GlStateManager.disableTexture2D();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        // Drop shadow (+1,+1 texel), 1-texel outline, and dark #101418 backing
        quad(buf, x0, y0, x0 + (w + 2) * texel, y0 + (h + 2) * texel, withAlpha(0x60000000, alpha));
        quad(buf, x0 - texel, y0 - texel, x0 + (w + 1) * texel, y0 + (h + 1) * texel, outline);
        quad(buf, x0, y0, x0 + w * texel, y0 + h * texel, withAlpha(0xFF101418, alpha));
        tess.draw();
    }

    private static void drawFacePieces(Minecraft mc, Tessellator tess, BufferBuilder buf, ResourceLocation loc,
        Face face, double x0, double y0, double sx, double sy, int alpha) {
        GlStateManager.enableTexture2D();
        mc.getTextureManager().bindTexture(loc);
        GlStateManager.color(1f, 1f, 1f, alpha / 255.0f);
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        for (Piece p : face.pieces()) {
            double px0 = x0 + p.dx() * sx;
            double py0 = y0 + p.dy() * sy;
            double px1 = px0 + p.w() * sx;
            double py1 = py0 + p.h() * sy;
            double u0 = (double) p.u() / face.texW();
            double v0 = (double) p.v() / face.texH();
            double u1 = (double) (p.u() + p.w()) / face.texW();
            double v1 = (double) (p.v() + p.h()) / face.texH();
            buf.pos(px0, py1, 0).tex(u0, v1).endVertex();
            buf.pos(px1, py1, 0).tex(u1, v1).endVertex();
            buf.pos(px1, py0, 0).tex(u1, v0).endVertex();
            buf.pos(px0, py0, 0).tex(u0, v0).endVertex();
        }
        tess.draw();
        GlStateManager.color(1f, 1f, 1f, 1f);
    }

    private static void drawTexturedPiece(Minecraft mc, Tessellator tess, BufferBuilder buf, ResourceLocation loc,
        double x0, double y0, double w, double h, int u, int v, int uw, int vh, int texW, int texH, int alpha) {
        GlStateManager.enableTexture2D();
        mc.getTextureManager().bindTexture(loc);
        GlStateManager.color(1f, 1f, 1f, alpha / 255.0f);
        double u0 = (double) u / texW;
        double v0 = (double) v / texH;
        double u1 = (double) (u + uw) / texW;
        double v1 = (double) (v + vh) / texH;
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buf.pos(x0, y0 + h, 0).tex(u0, v1).endVertex();
        buf.pos(x0 + w, y0 + h, 0).tex(u1, v1).endVertex();
        buf.pos(x0 + w, y0, 0).tex(u1, v0).endVertex();
        buf.pos(x0, y0, 0).tex(u0, v0).endVertex();
        tess.draw();
        GlStateManager.color(1f, 1f, 1f, 1f);
    }

    /** Upstream Radar.pixelCaret: 3 rows (1, 3, 5 px wide), white with 1px black outline. */
    private static void drawPixelCaret(Tessellator tess, BufferBuilder buf, double cx, double cy, boolean down, int alpha) {
        int black = withAlpha(0xFF000000, alpha);
        int white = withAlpha(0xFFFFFFFF, alpha);
        GlStateManager.disableTexture2D();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        for (int pass = 0; pass < 2; pass++) {
            int grow = pass == 0 ? 1 : 0;
            int col = pass == 0 ? black : white;
            for (int row = 0; row < 3; row++) {
                double y = down ? cy + 1.0 - row : cy - 1.0 + row;
                quad(buf, cx - row - grow, y - grow, cx + row + 1.0 + grow, y + 1.0 + grow, col);
            }
        }
        tess.draw();
    }

    private static void drawSmoothDot(Tessellator tess, BufferBuilder buf, double cx, double cy, float size, int argb) {
        DynamicTexture tex = dotTexture();
        drawIconQuad(tess, buf, tex.getGlTextureId(), cx - size * 0.5, cy - size * 0.5, size, argb, false);
    }

    private static void drawSmoothCaret(Tessellator tess, BufferBuilder buf, double cx, double cy, float size, int argb, boolean down) {
        DynamicTexture tex = caretTexture();
        drawIconQuad(tess, buf, tex.getGlTextureId(), cx - size * 0.5, cy - size * 0.5, size, argb, down);
    }

    private static void drawIconQuad(Tessellator tess, BufferBuilder buf, int glId,
        double x, double y, double size, int argb, boolean flipY) {
        float a = ((argb >>> 24) & 0xFF) / 255.0f;
        float r = ((argb >>> 16) & 0xFF) / 255.0f;
        float g = ((argb >>> 8) & 0xFF) / 255.0f;
        float b = (argb & 0xFF) / 255.0f;
        GlStateManager.enableTexture2D();
        GlStateManager.bindTexture(glId);
        GlStateManager.color(r, g, b, a);
        double vTop = flipY ? 1.0 : 0.0;
        double vBot = flipY ? 0.0 : 1.0;
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buf.pos(x, y + size, 0).tex(0.0, vBot).endVertex();
        buf.pos(x + size, y + size, 0).tex(1.0, vBot).endVertex();
        buf.pos(x + size, y, 0).tex(1.0, vTop).endVertex();
        buf.pos(x, y, 0).tex(0.0, vTop).endVertex();
        tess.draw();
        GlStateManager.color(1f, 1f, 1f, 1f);
    }

    private static DynamicTexture dotTexture() {
        if (dotTexture == null) {
            dotTexture = buildIconTexture((px, py) -> {
                float d = (float) Math.sqrt(px * px + py * py);
                return Math.max(0f, Math.min(1f, (0.94f - d) * ICON_TEX_SIZE * 0.5f));
            });
        }
        return dotTexture;
    }

    private static DynamicTexture caretTexture() {
        if (caretTexture == null) {
            caretTexture = buildIconTexture((px, py) -> {
                float halfWidth = (py + 0.8f) * 0.62f;
                if (py < -0.8f || py > 0.75f) return 0f;
                return Math.max(0f, Math.min(1f, (halfWidth - Math.abs(px)) * ICON_TEX_SIZE * 0.5f));
            });
        }
        return caretTexture;
    }

    @FunctionalInterface
    private interface CoverageShape {
        float coverage(float px, float py);
    }

    private static DynamicTexture buildIconTexture(CoverageShape shape) {
        DynamicTexture tex = new DynamicTexture(ICON_TEX_SIZE, ICON_TEX_SIZE);
        int[] data = tex.getTextureData();
        for (int y = 0; y < ICON_TEX_SIZE; y++) {
            for (int x = 0; x < ICON_TEX_SIZE; x++) {
                float px = (x + 0.5f) / ICON_TEX_SIZE * 2.0f - 1.0f;
                float py = (y + 0.5f) / ICON_TEX_SIZE * 2.0f - 1.0f;
                int a = Math.round(shape.coverage(px, py) * 255.0f);
                data[y * ICON_TEX_SIZE + x] = (a << 24) | 0x00FFFFFF;
            }
        }
        tex.updateDynamicTexture();
        GlStateManager.bindTexture(tex.getGlTextureId());
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        return tex;
    }

    private static @Nullable Face faceFor(Entity entity) {
        Class<?> cls = entity.getClass();
        Face exact = FACES.get(cls);
        if (exact != null) return exact;
        for (Class<?> cur = cls.getSuperclass(); cur != null && cur != Entity.class; cur = cur.getSuperclass()) {
            Face inherited = FACES.get(cur);
            if (inherited != null) return inherited;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static @Nullable ResourceLocation entityTexture(Minecraft mc, Entity entity) {
        CachedTex cached = ENTITY_TEXTURES.get(entity);
        if (cached != null && Math.abs(entity.ticksExisted - cached.age()) < TEXTURE_REFRESH_TICKS) {
            return cached.loc();
        }
        ResourceLocation loc = null;
        try {
            Render<Entity> render = mc.getRenderManager().getEntityRenderObject(entity);
            if (render != null) {
                Method m = findTextureMethod(render.getClass());
                if (m != MISSING_METHOD) {
                    Object res = m.invoke(render, entity);
                    if (res instanceof ResourceLocation rl) {
                        loc = rl;
                    }
                }
            }
        } catch (Throwable ignored) {
            loc = null;
        }
        ENTITY_TEXTURES.put(entity, new CachedTex(loc, entity.ticksExisted));
        return loc;
    }

    private static Method findTextureMethod(Class<?> renderClass) {
        Method cached = TEXTURE_METHODS.get(renderClass);
        if (cached != null) return cached;
        for (Class<?> c = renderClass; c != null && Render.class.isAssignableFrom(c); c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getParameterCount() != 1 || m.getReturnType() != ResourceLocation.class) continue;
                String name = m.getName();
                if ("getEntityTexture".equals(name) || "func_110775_a".equals(name)) {
                    try {
                        m.setAccessible(true);
                        TEXTURE_METHODS.put(renderClass, m);
                        return m;
                    } catch (Throwable ignored) {
                        break;
                    }
                }
            }
        }
        TEXTURE_METHODS.put(renderClass, MISSING_METHOD);
        return MISSING_METHOD;
    }

    private static void quad(BufferBuilder buf, double x0, double y0, double x1, double y1, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        buf.pos(x0, y1, 0).color(r, g, b, a).endVertex();
        buf.pos(x1, y1, 0).color(r, g, b, a).endVertex();
        buf.pos(x1, y0, 0).color(r, g, b, a).endVertex();
        buf.pos(x0, y0, 0).color(r, g, b, a).endVertex();
    }

    private static double nameOffset(Blip blip) {
        return blip.size() * (blip.kind() == Kind.PLAYER ? 0.75 : 0.8) + 3.0;
    }

    static void drawNameTags(Tessellator tess, BufferBuilder buf, FontRenderer font, List<Blip> blips,
        int minX, int minY, int maxX, int maxY, boolean showNonPlayers) {
        if (font == null || blips.isEmpty()) return;
        for (Blip blip : blips) {
            if (blip.kind() == Kind.ITEM) continue;
            if (blip.kind() != Kind.PLAYER && !showNonPlayers) continue;
            String name = blip.entity().getDisplayName().getUnformattedText();
            if (name == null || name.isEmpty()) continue;

            int tw = font.getStringWidth(name);
            int tx = (int) Math.round(blip.sx() - tw * 0.5);
            int ty = (int) Math.round(blip.sy() + nameOffset(blip));
            if (tx - 1 < minX || tx + tw + 1 > maxX || ty - 1 < minY || ty + font.FONT_HEIGHT > maxY) continue;

            GlStateManager.disableTexture2D();
            buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
            quad(buf, tx - 1, ty - 1, tx + tw + 1, ty + font.FONT_HEIGHT, withAlpha(0x40000000, blip.alpha()));
            tess.draw();
            GlStateManager.enableTexture2D();
            font.drawString(name, tx, ty, withAlpha(0xFFFFFFFF, blip.alpha()));
        }
    }

    static @Nullable Blip underCursor(List<Blip> blips, int mouseX, int mouseY) {
        Blip best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Blip blip : blips) {
            double dx = blip.sx() - mouseX;
            double dy = blip.sy() - mouseY;
            double reach = (blip.kind() == Kind.PLAYER || blip.kind() == Kind.ITEM ? blip.size() * 0.5 : blip.size() * 0.8) + 3.0;
            if (Math.max(Math.abs(dx), Math.abs(dy)) > reach) continue;
            double dSq = dx * dx + dy * dy;
            if (best == null
                || blip.kind().ordinal() > best.kind().ordinal()
                || (blip.kind() == best.kind() && dSq < bestDistSq)) {
                best = blip;
                bestDistSq = dSq;
            }
        }
        return best;
    }

    static String describe(Blip blip, Entity viewer) {
        int dist = (int) Math.round(blip.entity().getDistance(viewer));
        int dy = (int) Math.round(blip.dy());
        String height = dy > 0 ? " \u00B7 +" + dy + "m" : dy < 0 ? " \u00B7 " + dy + "m" : "";
        return blip.entity().getDisplayName().getUnformattedText() + " \u00B7 " + dist + "m" + height;
    }
}
