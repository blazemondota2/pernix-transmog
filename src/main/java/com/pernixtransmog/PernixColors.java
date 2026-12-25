package com.pernixtransmog;

/**
 * Pernix colours for the ranger armour: charcoal cloth, grey stone plates with light edges, purple trim
 * and red straps. Only colours change, never shapes; each shade keeps its place from dark to light.
 */
final class PernixColors
{
	/** The hood's front edge is above this height; the same colour below it is the face. */
	private static final float HOOD_EDGE = -190;
	/** Red below this height is the belt, above it the chest straps. */
	private static final float BELT = -125;
	/** Torso cloth further out than this is a sleeve. */
	private static final float SLEEVE = 20;
	/** Plates on the leg piece below this height are the shins. */
	private static final float SHIN = -60;

	/** The main purple and the light trim of the game's own Virtus robes. */
	private static final int PURPLE = 49575, LIGHT_TRIM = 10310;

	/** The eyes: a bright purple that is the same from every side. */
	static final int EYES = pack(49, 7, 72);
	/** The ranger's own eyes, and a lining to go with its own cloth. */
	static final int RANGER_EYES = pack(49, 7, 68), RANGER_LINING = pack(46, 2, 26);

	/** Whether this is one of the hood's faces that light up: the eyes, or the glow around them. */
	static boolean glows(int color)
	{
		return color >> 7 == (49 << 3 | 7);
	}

	/** The hood's lining behind the player's own face; it is black behind the mask, where dark skin would vanish. */
	static final int LINING = pack(56, 0, 30);

	static boolean lining(int color)
	{
		return color >> 7 == 0 && color < 16;
	}

	/** Whether a face of the hood piece is part of the mask inside it, and not the hood. */
	static boolean mask(int color, float y)
	{
		int hue = color >> 10 & 63, light = color & 127;
		return glows(color) || hue == 46 && light >= 80
			|| hue == 42 && light != 64 && light != 72 && light != 82 && !(light == 92 && y < HOOD_EDGE);
	}

	private PernixColors()
	{
	}

	/** New colour (hue 6 bits, saturation 3, lightness 7) for an armour face, given its piece and middle point. */
	static int recolor(int piece, int color, float x, float y, float z)
	{
		int hue = color >> 10 & 63, sat = color >> 7 & 7, light = color & 127;
		if (hue == 46 && light < 80)
		{
			// cloth, between the greys of the game's Virtus and Torva; the darkest one is the inside of the robe
			if (sat == 3)
			{
				return pack(56, 0, 8);
			}
			if (piece == ArmourRig.HOOD)
			{
				return pack(56, 0, ramp(light, 22, 55, 11, 27));
			}
			boolean sleeve = piece == ArmourRig.FOREARMS || piece == ArmourRig.CHEST && Math.abs(x) > SLEEVE;
			return pack(56, 0, sleeve ? ramp(light, 22, 55, 11, 24) : ramp(light, 22, 55, 14, 31));
		}
		if (hue == 6)
		{
			if (piece == ArmourRig.ROBE && y > SHIN)
			{
				return light > 50 ? pack(8, 0, 60) : pack(56, 0, ramp(light, 26, 49, 12, 32)); // shins, with a light rim
			}
			if (piece == ArmourRig.CHEST && z < 0 && Math.abs(x) < 17 && y > -157 && y < BELT && light < 60)
			{
				// behind the crossed straps: dark cloth, with light tips where the straps end
				return light == 57 ? LIGHT_TRIM : pack(56, 0, ramp(light, 26, 55, 13, 23));
			}
			// plates: grey in the middle, light along the edges, dark in the folds
			if (light > 60)
			{
				return LIGHT_TRIM;
			}
			return light < 30 ? pack(8, 0, 16) : pack(8, 0, ramp(light, 35, 57, 21, 40));
		}
		if (hue == 0 && sat == 2)
		{
			return y > BELT ? pack(0, 6, ramp(light, 18, 33, 7, 15)) : pack(0, 6, ramp(light, 18, 33, 12, 24)); // belt, chest straps
		}
		if (hue == 42 && (piece != ArmourRig.HOOD || light == 64 || light == 72 || light == 82 || light == 92 && y < HOOD_EDGE))
		{
			return PURPLE; // trim
		}
		if (piece == ArmourRig.HOOD && hue == 46)
		{
			return pack(42, 1, 66); // eye sockets, a darker grey of the mask, so nothing around the eyes looks lit
		}
		return color; // face, eyes and insides
	}

	/** The dark cloth, keeping the light and shadow of an already lit colour of the default trousers (2 to 22). */
	static int trouserCloth(int lit, boolean ranger)
	{
		if (ranger)
		{
			return pack(46, 2, Math.min(40, 20 + (lit & 127) * 7 / 10));
		}
		return pack(56, 0, Math.min(30, 14 + (lit & 127) * 7 / 10));
	}

	/** The same for the default skin, which is much lighter. */
	static int skinCloth(int lit, boolean ranger)
	{
		if (ranger)
		{
			return pack(46, 2, Math.min(38, 16 + (lit & 127) / 5));
		}
		return pack(56, 0, Math.min(28, 10 + (lit & 127) / 5));
	}

	/** What a face of the quiver is made of. Wood, brown leather and steel stay as they are, so they are {@link #OTHER}. */
	static final byte OTHER = 0, LEATHER = 1, SUN = 2, GOLD = 3, FEATHER = 4;

	/** The material of a face of the quiver, or of the max cape with it, from the colour it has before it is lit. */
	static byte quiverMaterial(int color, boolean emblem)
	{
		int hue = color >> 10 & 63, sat = color >> 7 & 7, light = color & 127;
		switch (hue << 3 | sat)
		{
			case 62 << 3 | 4:
				return LEATHER;
			case 4:
				return light >= 68 ? SUN : OTHER; // darker is the red of the cape
			case 6 << 3 | 7:
				return emblem && light < 80 ? OTHER : GOLD; // the emblem of the cape has the same gold, the middle of the sun a lighter one
			case 6 << 3 | 6:
				return light == 57 || light == 59 || light == 74 ? FEATHER : GOLD;
			case 6 << 3 | 5:
				return light == 72 ? FEATHER : light == 49 ? GOLD : OTHER;
			default:
				return OTHER;
		}
	}

	/** A quiver to go with the armour: leather in its purple, sun and feathers in a lighter purple, gold as light trim. */
	static int quiver(byte material, int lit)
	{
		int light = lit & 127;
		switch (material)
		{
			case LEATHER:
				return pack(48, 3, Math.min(34, 4 + light));
			case SUN:
				return pack(49, 4, Math.min(50, 10 + light));
			case FEATHER:
				return pack(49, 4, Math.min(46, 6 + light * 3 / 4));
			case GOLD:
				return pack(10, 0, 6 + light * 7 / 10);
			default:
				return lit;
		}
	}

	/** The gems of the necklace in the same purple, a shade brighter; gold and leather as the armour's silver; silver stays. */
	static int necklace(int lit)
	{
		int sat = lit >> 7 & 7, light = lit & 127;
		if (sat >= 4)
		{
			return pack(49, 4, Math.min(63, 12 + light));
		}
		boolean warm = sat >= 2 && (lit >> 10 & 63) <= 12;
		return warm ? pack(46, 1, Math.min(110, light + 8)) : lit;
	}

	private static int ramp(int v, int from, int to, int a, int b)
	{
		return Math.max(2, Math.min(125, a + Math.round((v - from) * (b - a) / (float) (to - from))));
	}

	private static int pack(int hue, int sat, int light)
	{
		return hue << 10 | sat << 7 | light;
	}

	/** The colour of the see-through face in the cowl with the dark inside of the cowl behind it. */
	static int solid(int color, int clear)
	{
		// colours are mixed after the screen's brightness is applied, which is not in proportion to the light
		double seen = (Math.pow((color & 127) / 128.0, SCREEN) * (255 - clear) + Math.pow(INSIDE / 128.0, SCREEN) * clear) / 255;
		return color & ~127 | Math.max(2, (int) Math.round(Math.pow(seen, 1 / SCREEN) * 128));
	}

	private static final double SCREEN = 0.7;
	private static final double INSIDE = 2;
}
