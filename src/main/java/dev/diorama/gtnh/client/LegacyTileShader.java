package dev.diorama.gtnh.client;

import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

/**
 * 1.12.2 Compatibility Profile port of upstream Diorama's {@code tile.fsh} + {@code tile_night.fsh}.
 * Integrates the exact box area of each screen pixel across a finer mip level so high-contrast
 * 1-texel shadows and outlines never shimmer, and blends moonlit night darkening with warm
 * block-light glow (torches, lanterns, lava) via Sampler1 bound to GL_TEXTURE2 (leaving MC's
 * GL_TEXTURE1 lightmap untouched).
 */
final class LegacyTileShader {

    private static final Logger LOG = LogManager.getLogger("Diorama");
    static final int LIGHT_TEX_UNIT = GL13.GL_TEXTURE2;
    private static final int LIGHT_SAMPLER_INDEX = 2;

    private static final String VERTEX_SRC = """
        #version 130
        out vec2 vUv;
        void main() {
            vUv = gl_MultiTexCoord0.xy;
            gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
        }
        """;

    private static final String FRAGMENT_SRC = """
        #version 130
        uniform sampler2D Sampler0;
        uniform sampler2D Sampler1;
        uniform float uAlpha;
        uniform float uNight;
        uniform float uHasLight;
        uniform float uCrisp;
        in vec2 vUv;

        const float LAST_LEVEL = 5.0;
        const vec3 MOON = vec3(0.27, 0.33, 0.49);
        const vec3 WARM = vec3(1.15, 0.82, 0.50);

        vec3 reads(float at, float width, out vec3 weights) {
            float w = clamp(width, 1e-4, 4.0);
            float lo = at - w * 0.5;
            float hi = at + w * 0.5;
            float first = floor(lo);
            float t0 = max(min(first + 1.0, hi) - max(first, lo), 0.0);
            float t1 = max(min(first + 2.0, hi) - max(first + 1.0, lo), 0.0);
            float t2 = max(min(first + 3.0, hi) - max(first + 2.0, lo), 0.0);
            float t3 = max(min(first + 4.0, hi) - max(first + 3.0, lo), 0.0);
            float t4 = max(min(first + 5.0, hi) - max(first + 4.0, lo), 0.0);
            weights = vec3(t0 + t1, t2 + t3, t4) / w;
            return vec3(
                first + 0.5 + t1 / max(t0 + t1, 1e-6),
                first + 2.5 + t3 / max(t2 + t3, 1e-6),
                first + 4.5
            );
        }

        void main() {
            vec4 color;
            if (uCrisp > 0.5) {
                color = textureLod(Sampler0, vUv, 0.0);
            } else {
                vec2 size = vec2(textureSize(Sampler0, 0));
                vec2 place = vUv * size;
                vec2 span = max(vec2(
                    length(vec2(dFdx(place.x), dFdy(place.x))),
                    length(vec2(dFdx(place.y), dFdy(place.y)))
                ), vec2(1e-4));
                float level = clamp(floor(log2(max(max(span.x, span.y), 1.0))) - 1.0, 0.0, LAST_LEVEL);
                float scale = pow(2.0, level);
                vec2 texels = size / scale;
                vec3 weightsX;
                vec3 weightsY;
                vec3 x = reads(place.x / scale, span.x / scale, weightsX);
                vec3 y = reads(place.y / scale, span.y / scale, weightsY);
                color = vec4(0.0);
                for (int j = 0; j < 3; j++) {
                    for (int i = 0; i < 3; i++) {
                        float weight = weightsX[i] * weightsY[j];
                        if (weight > 0.0) {
                            color += textureLod(Sampler0, vec2(x[i], y[j]) / texels, level) * weight;
                        }
                    }
                }
            }
            if (uNight > 0.001) {
                vec3 lit = mix(vec3(1.0), MOON, uNight);
                if (uHasLight > 0.5) {
                    float light = texture2D(Sampler1, vUv).r;
                    if (light > 0.0) {
                        lit += WARM * (pow(light, 0.9) * 1.35 * uNight);
                    }
                }
                color.rgb = min(color.rgb * lit, vec3(1.0));
            }
            color.a *= uAlpha;
            if (color.a <= 0.001) {
                discard;
            }
            gl_FragColor = color;
        }
        """;

    private static boolean initialized;
    private static int program;
    private static int sampler0Loc = -1;
    private static int sampler1Loc = -1;
    private static int alphaLoc = -1;
    private static int nightLoc = -1;
    private static int hasLightLoc = -1;
    private static int crispLoc = -1;
    private static boolean boundLightUnit;

    private LegacyTileShader() {}

    /**
     * Activates the area-averaging + night-light shader if supported and returns the previously
     * bound GL program (or -1 if unavailable and fixed-function rendering should be used).
     */
    static int begin(float night, float alpha, boolean crisp) {
        if (!initialized) init();
        if (program <= 0) return -1;
        int prev = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        GL20.glUseProgram(program);
        if (sampler0Loc >= 0) GL20.glUniform1i(sampler0Loc, 0);
        if (sampler1Loc >= 0) GL20.glUniform1i(sampler1Loc, LIGHT_SAMPLER_INDEX);
        if (alphaLoc >= 0) GL20.glUniform1f(alphaLoc, alpha);
        if (nightLoc >= 0) GL20.glUniform1f(nightLoc, night);
        if (crispLoc >= 0) GL20.glUniform1f(crispLoc, crisp ? 1.0f : 0.0f);
        if (hasLightLoc >= 0) GL20.glUniform1f(hasLightLoc, 0.0f);
        boundLightUnit = false;
        return prev;
    }

    static void setLight(int lightGlId) {
        if (program <= 0) return;
        if (lightGlId > 0) {
            GlStateManager.setActiveTexture(LIGHT_TEX_UNIT);
            GlStateManager.bindTexture(lightGlId);
            GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
            boundLightUnit = true;
            if (hasLightLoc >= 0) GL20.glUniform1f(hasLightLoc, 1.0f);
        } else if (hasLightLoc >= 0) {
            GL20.glUniform1f(hasLightLoc, 0.0f);
        }
    }

    static void end(int prevProgram) {
        if (boundLightUnit) {
            GlStateManager.setActiveTexture(LIGHT_TEX_UNIT);
            GlStateManager.bindTexture(0);
            GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
            boundLightUnit = false;
        }
        if (prevProgram >= 0) {
            GL20.glUseProgram(prevProgram);
        }
    }

    private static void init() {
        initialized = true;
        try {
            if (!GLContext.getCapabilities().OpenGL30) {
                LOG.info("Diorama tile area shader skipped (OpenGL 3.0 unavailable); using GL_LINEAR mipmaps.");
                return;
            }
            int vert = compile(GL20.GL_VERTEX_SHADER, VERTEX_SRC);
            if (vert <= 0) return;
            int frag = compile(GL20.GL_FRAGMENT_SHADER, FRAGMENT_SRC);
            if (frag <= 0) {
                GL20.glDeleteShader(vert);
                return;
            }
            int prog = GL20.glCreateProgram();
            GL20.glAttachShader(prog, vert);
            GL20.glAttachShader(prog, frag);
            GL20.glLinkProgram(prog);
            GL20.glDeleteShader(vert);
            GL20.glDeleteShader(frag);
            if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                LOG.warn("Diorama tile area shader link failed: {}", GL20.glGetProgramInfoLog(prog, 1024));
                GL20.glDeleteProgram(prog);
                return;
            }
            program = prog;
            sampler0Loc = GL20.glGetUniformLocation(prog, "Sampler0");
            sampler1Loc = GL20.glGetUniformLocation(prog, "Sampler1");
            alphaLoc = GL20.glGetUniformLocation(prog, "uAlpha");
            nightLoc = GL20.glGetUniformLocation(prog, "uNight");
            hasLightLoc = GL20.glGetUniformLocation(prog, "uHasLight");
            crispLoc = GL20.glGetUniformLocation(prog, "uCrisp");
            LOG.info("Diorama tile area-averaging + night-light shader enabled (anti-shimmer + warm blocklight active).");
        } catch (Throwable failure) {
            LOG.warn("Diorama tile area shader initialization failed; falling back to fixed-function", failure);
            program = 0;
        }
    }

    private static int compile(int type, String src) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, src);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            LOG.warn("Diorama tile area shader compile failed: {}", GL20.glGetShaderInfoLog(shader, 1024));
            GL20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }
}
