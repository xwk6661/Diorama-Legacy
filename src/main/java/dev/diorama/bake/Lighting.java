package dev.diorama.bake;

import dev.diorama.MapStyle;

/**
 * How a surface is lit in a map style: out in the open by the sun, the sky, the shade where
 * blocks meet, the block's own glow, a little brightness with height, and darker sides; in a cave
 * slice by the game's own light.
 */
final class Lighting {
	private static final float CAVE_KNEE = 0.5F;
	static final float[] CAVE_FOG = {0.008F, 0.010F, 0.015F};
	static final float[] CAVE_CUT = {0.022F, 0.023F, 0.027F};
	static final float[] CAVE_CUT_DARK = {0.0065F, 0.0068F, 0.0085F};
	private static final float CAVE_CEILING = 0.8F;

	private static final float[] BLOCK_POW15 = new float[16];
	private static final float[] SKY_POW15 = new float[16];
	private static final float[] CAVE_WATER_LUT = new float[256];

	static {
		for (int i = 0; i < 16; i++) {
			BLOCK_POW15[i] = (float) Math.pow(i / 15.0F, 1.5);
			SKY_POW15[i] = (float) Math.pow(i / 15.0F * 0.8F, 1.5);
		}
		for (int b = 0; b < 16; b++) {
			for (int s = 0; s < 16; s++) {
				CAVE_WATER_LUT[(b << 4) | s] = 0.42F + (float) Math.pow(Math.max(b, s * 0.8F) / 15.0F, 1.5) * 0.8F;
			}
		}
	}

	private final float cornerOcclusion;
	private final float sunStrength;
	private final float ambient;
	private final float skyOcclusion;
	private final float[] shadowTint;
	private final float[] sunTint;
	private final float heightShade;
	final double sunX;
	final double sunY;
	final double sunZ;

	Lighting(MapStyle style) {
		this.cornerOcclusion = style.cornerOcclusion();
		this.sunStrength = style.sunStrength();
		this.ambient = style.ambient();
		this.skyOcclusion = style.skyOcclusion();
		this.shadowTint = style.shadowTint();
		this.sunTint = style.sunTint();
		this.heightShade = style.heightShade();
		double[] sun = SunDirection.sun(style);
		this.sunX = sun[0];
		this.sunY = sun[1];
		this.sunZ = sun[2];
	}

	void surface(double lambert, boolean shadowed, float ao, float sky, float emission, float facing, double y, float[] out) {
		float aoSun = Math.max(0, 1 - this.cornerOcclusion * (1 - ao));
		float aoSky = Math.min(ao, aoSun);
		float direct = lambert > 0 && !shadowed ? (float) (this.sunStrength * lambert) * aoSun : 0;
		float amb = this.ambient * aoSky;
		if (this.skyOcclusion > 0) {
			amb *= 1 - this.skyOcclusion * (1 - (0.15F + 0.85F * sky));
		}
		float[] skyTint = this.shadowTint;
		float[] sunTint = this.sunTint;
		float r = amb * skyTint[0] + direct * sunTint[0];
		float g = amb * skyTint[1] + direct * sunTint[1];
		float b = amb * skyTint[2] + direct * sunTint[2];
		if (this.heightShade != 0) {
			float above = (float) Math.max(-1, Math.min(1, (y - 64) / 64));
			float f = 1 + this.heightShade * above;
			r *= f;
			g *= f;
			b *= f;
		}
		boolean wantSun = out.length > 3;
		float lit = wantSun ? luminance(r, g, b) : 0;
		float sun = wantSun ? luminance(direct * sunTint[0], direct * sunTint[1], direct * sunTint[2]) / Math.max(1e-6F, luminance(amb * skyTint[0] + direct * sunTint[0], amb * skyTint[1] + direct * sunTint[1], amb * skyTint[2] + direct * sunTint[2])) : 0;
		if (emission > 0) {
			float glow = 0.35F + emission * 0.85F;
			r = Math.max(r, glow);
			g = Math.max(g, glow);
			b = Math.max(b, glow);
		}
		if (wantSun) {
			out[3] = emission > 0 ? sun * Math.min(1, lit / Math.max(1e-6F, luminance(r, g, b))) : sun;
		}
		out[0] = r * facing;
		out[1] = g * facing;
		out[2] = b * facing;
	}

	static float caveWater(int blockLight, int skyLight) {
		int b = Math.max(0, Math.min(15, blockLight));
		int s = Math.max(0, Math.min(15, skyLight));
		return CAVE_WATER_LUT[(b << 4) | s];
	}

	static float caveWater(float blockLight, int skyLight) {
		return 0.42F + (float) Math.pow(Math.max(blockLight, skyLight * 0.8F) / 15.0F, 1.5) * 0.8F;
	}

	static void cave(int blockLight, int skyLight, float ao, float fade, float emission, float facing, float[] out) {
		float warm = BLOCK_POW15[Math.max(0, Math.min(15, blockLight))];
		float cool = SKY_POW15[Math.max(0, Math.min(15, skyLight))];
		applyCave(warm, cool, ao, fade, emission, facing, out);
	}

	static void cave(float blockLight, int skyLight, float ao, float fade, float emission, float facing, float[] out) {
		float warm = (float) Math.pow(blockLight / 15.0F, 1.5);
		float cool = SKY_POW15[Math.max(0, Math.min(15, skyLight))];
		applyCave(warm, cool, ao, fade, emission, facing, out);
	}

	private static void applyCave(float warm, float cool, float ao, float fade, float emission, float facing, float[] out) {
		float base = 0.42F;
		float r = (base * 0.92F + warm * 0.9F + cool * 0.6F) * ao * fade;
		float g = (base * 0.96F + warm * 0.75F + cool * 0.65F) * ao * fade;
		float b = (base * 1.08F + warm * 0.5F + cool * 0.75F) * ao * fade;
		float peak = Math.max(r, Math.max(g, b));
		if (peak > CAVE_KNEE) {
			float eased = CAVE_KNEE + (CAVE_CEILING - CAVE_KNEE) * (float) (1 - Math.exp(-(peak - CAVE_KNEE) / (CAVE_CEILING - CAVE_KNEE)));
			r *= eased / peak;
			g *= eased / peak;
			b *= eased / peak;
		}
		if (emission > 0) {
			float glow = 0.35F + emission * 0.85F;
			r = Math.max(r, glow);
			g = Math.max(g, glow);
			b = Math.max(b, glow);
		}
		out[0] = r * facing;
		out[1] = g * facing;
		out[2] = b * facing;
	}

	static float luminance(float r, float g, float b) {
		return 0.2126F * r + 0.7152F * g + 0.0722F * b;
	}
}
