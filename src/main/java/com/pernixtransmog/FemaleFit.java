package com.pernixtransmog;

/**
 * Reshapes the armour, which was made for a male body, for a female one. The amounts are how the game's own
 * female armour differs from the male version: shoulders and arms closer in and lower, a higher and slimmer
 * waist, and a skirt that is nearly the same.
 */
final class FemaleFit
{
	/** How far the hood sits lower and further back. */
	static final float HOOD_DOWN = 4, HOOD_BACK = 2.5f;
	/** How far the arms sit lower, and how far from the middle they are. */
	static final float ARM_DOWN = 5, ARM_X = 24, MALE_ARM_X = 29;
	/** How much narrower the arms are. */
	private static final float ARM_WIDTH = .87f;
	/** How much closer the back of the skirt is: capes hang closer to a female body. */
	private static final float SKIRT_BACK = .14f;

	private static final float[][] DOWN = {{-150, 5}, {-125, -4}, {-100, -4}, {-82, 0}};
	private static final float[][] WIDTH = {{-160, .95f}, {-146, .90f}, {-126, .82f}, {-112, .88f}, {-98, .97f}, {-60, .95f}};

	private FemaleFit()
	{
	}

	/** Moves one armour point, at rest, given as {x, y, z}. */
	static void fit(int piece, float[] p)
	{
		float x = p[0], y = p[1], z = p[2], ax = Math.abs(x), side = x < 0 ? -1 : 1;
		if (piece == ArmourRig.HOOD)
		{
			float shoulders = ArmourRig.ramp(y, -172, -162);
			p[1] = y + HOOD_DOWN + shoulders * (ARM_DOWN - HOOD_DOWN);
			p[2] = z + HOOD_BACK * (1 - shoulders);
		}
		else if (piece == ArmourRig.FOREARMS)
		{
			p[0] = side * (ARM_X + (ax - MALE_ARM_X) * ARM_WIDTH);
			p[1] = y + ARM_DOWN;
			p[2] = 1 + (z - .5f) * .9f;
		}
		else if (piece == ArmourRig.ROBE && y > -50)
		{
			p[0] = side * (12 + (ax - 13) * .9f); // lower legs
			p[2] = z * .92f;
		}
		else if (piece == ArmourRig.ROBE)
		{
			p[0] = x * at(WIDTH, y);
			p[1] = y + at(DOWN, y);
			p[2] = z * (y < -85 ? .95f : .97f) * (z > 0 ? 1 - SKIRT_BACK * ArmourRig.ramp(y, -95, -62) : 1);
		}
		else
		{
			// the same split between arms and body as in ArmourRig.assign
			float arm = y < -146 ? ArmourRig.ramp(ax, 13, 25) : (y < -121 && ax > 20.5f) || (y < -112 && ax > 22.5f) ? 1 : 0;
			p[0] = side * ((1 - arm) * ax * at(WIDTH, y) + arm * (ARM_X + (ax - MALE_ARM_X) * ARM_WIDTH));
			p[1] = y + (1 - arm) * at(DOWN, y) + arm * ARM_DOWN;
			p[2] = (1 - arm) * z * .95f + arm * (z * ARM_WIDTH + .5f);
		}
	}

	private static float at(float[][] line, float y)
	{
		if (y <= line[0][0])
		{
			return line[0][1];
		}
		for (int i = 1; i < line.length; i++)
		{
			if (y <= line[i][0])
			{
				float t = (y - line[i - 1][0]) / (line[i][0] - line[i - 1][0]);
				return line[i - 1][1] + t * (line[i][1] - line[i - 1][1]);
			}
		}
		return line[line.length - 1][1];
	}
}
