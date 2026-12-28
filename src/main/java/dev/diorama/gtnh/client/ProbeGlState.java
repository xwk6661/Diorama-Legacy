package dev.diorama.gtnh.client;

import java.nio.Buffer;
import java.nio.FloatBuffer;

import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;

/** Saves and restores GL state through GlStateManager so Minecraft 1.12.2's state cache stays in sync. */
final class ProbeGlState implements AutoCloseable {

    private static final FloatBuffer COLOUR = BufferUtils.createFloatBuffer(16);

    private final boolean fastHud;
    private final int activeTexture;
    private final int sourceRgb;
    private final int destinationRgb;
    private final int sourceAlpha;
    private final int destinationAlpha;
    private final boolean blend;
    private final boolean alpha;
    private final boolean depth;
    private final boolean depthMask;
    private final boolean cull;
    private final boolean lighting;
    private final float red;
    private final float green;
    private final float blue;
    private final float alphaColour;
    private final boolean texture;
    private int binding;

    /** Zero-query HUD/GUI guard that avoids 15 synchronous glGet* stalls per frame. */
    static ProbeGlState hudFast() {
        return new ProbeGlState(true);
    }

    ProbeGlState() {
        this(false);
    }

    private ProbeGlState(boolean fastHud) {
        this.fastHud = fastHud;
        if (fastHud) {
            this.activeTexture = OpenGlHelper.defaultTexUnit;
            this.sourceRgb = GL11.GL_SRC_ALPHA;
            this.destinationRgb = GL11.GL_ONE_MINUS_SRC_ALPHA;
            this.sourceAlpha = GL11.GL_ONE;
            this.destinationAlpha = GL11.GL_ZERO;
            this.blend = true;
            this.alpha = true;
            this.depth = true;
            this.depthMask = true;
            this.cull = true;
            this.lighting = false;
            this.red = 1.0F;
            this.green = 1.0F;
            this.blue = 1.0F;
            this.alphaColour = 1.0F;
            this.texture = true;
            this.binding = 0;
        } else {
            this.activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            this.sourceRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
            this.destinationRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
            this.sourceAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
            this.destinationAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
            this.blend = GL11.glIsEnabled(GL11.GL_BLEND);
            this.alpha = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
            this.depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
            this.depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
            this.cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
            this.lighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
            ((Buffer) COLOUR).clear();
            GL11.glGetFloat(GL11.GL_CURRENT_COLOR, COLOUR);
            this.red = COLOUR.get(0);
            this.green = COLOUR.get(1);
            this.blue = COLOUR.get(2);
            this.alphaColour = COLOUR.get(3);
            GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
            this.binding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            this.texture = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        }
    }

    void forgetDeletedTexture(int id) {
        if (binding == id) binding = 0;
    }

    @Override
    public void close() {
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        if (!fastHud) {
            GlStateManager.bindTexture(binding);
        }
        if (texture) GlStateManager.enableTexture2D();
        else GlStateManager.disableTexture2D();
        GlStateManager.tryBlendFuncSeparate(sourceRgb, destinationRgb, sourceAlpha, destinationAlpha);
        if (blend) GlStateManager.enableBlend();
        else GlStateManager.disableBlend();
        if (alpha) GlStateManager.enableAlpha();
        else GlStateManager.disableAlpha();
        if (depth) GlStateManager.enableDepth();
        else GlStateManager.disableDepth();
        if (lighting) GlStateManager.enableLighting();
        else GlStateManager.disableLighting();
        GlStateManager.depthMask(depthMask);
        if (cull) GlStateManager.enableCull();
        else GlStateManager.disableCull();
        GlStateManager.color(red, green, blue, alphaColour);
        GlStateManager.setActiveTexture(activeTexture);
    }
}
