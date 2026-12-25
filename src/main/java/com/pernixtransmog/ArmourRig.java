package com.pernixtransmog;

/**
 * Moves the armour with the player's body. The default body is made of ten stiff parts (found by
 * comparing its shape across many animations); each armour point follows the part it is worn on,
 * and points at the joints follow a mix of the two parts so the armour bends without gaps.
 */
final class ArmourRig
{
	/** Body kit regions, as given for each body face. */
	static final int HEAD = 0, TORSO = 1, ARMS = 2, LEGS = 3;
	/** Armour pieces, as given for each armour vertex. */
	static final int HOOD = 0, CHEST = 1, FOREARMS = 2, ROBE = 3;

	private static final int B_HEAD = 0, B_TORSO = 1, B_UPPER_ARM = 2, B_FOREARM = 4, B_THIGH = 6, B_SHIN = 8, BONES = 10;

	private final float[] bodyX, bodyY, bodyZ;
	private final int[][] boneVerts = new int[BONES][];
	private final float[][] centre = new float[BONES][3];

	private final float[] restX, restY, restZ;
	private final float[] trueX, trueY, trueZ;
	private final int[] piece;
	/** Up to four parts per armour vertex, with their weights. */
	private final int[][] parts;
	private final float[][] weights;

	/** Current rotation (9) and translation (3) of each part. */
	private final float[][] move = new float[BONES][12];
	/** Current size of each part along its own axes; 1 is normal. */
	final float[][] size = new float[BONES][3];
	/** How much a part may differ in size and still count as normal. */
	private static final double SAME_SIZE = 0.2;

	private final boolean female;

	/** Takes the body and the armour at rest; for a female body the armour is given in its original, male shape. */
	ArmourRig(float[] bx, float[] by, float[] bz, int[] bodyRegion, float[] ax, float[] ay, float[] az, int[] piece, boolean female)
	{
		this.female = female;
		bodyX = bx.clone();
		bodyY = by.clone();
		bodyZ = bz.clone();
		int[] bone = new int[bodyRegion.length];
		int[] count = new int[BONES];
		for (int i = 0; i < bone.length; i++)
		{
			bone[i] = bodyBone(bodyRegion[i], bx[i], by[i]);
			if (bone[i] >= 0)
			{
				count[bone[i]]++;
			}
		}
		for (int b = 0; b < BONES; b++)
		{
			boneVerts[b] = new int[count[b]];
			int n = 0;
			for (int i = 0; i < bone.length; i++)
			{
				if (bone[i] == b)
				{
					boneVerts[b][n++] = i;
				}
			}
			mean(boneVerts[b], bodyX, bodyY, bodyZ, centre[b]);
		}

		int n = piece.length;
		restX = java.util.Arrays.copyOf(ax, n);
		restY = java.util.Arrays.copyOf(ay, n);
		restZ = java.util.Arrays.copyOf(az, n);
		trueX = new float[n];
		trueY = new float[n];
		trueZ = new float[n];
		this.piece = piece;
		parts = new int[n][];
		weights = new float[n][];
		for (int v = 0; v < n; v++)
		{
			float[] w = new float[BONES];
			assign(piece[v], restX[v], restY[v], w);
			int used = 0;
			for (float f : w)
			{
				used += f > 0.001f ? 1 : 0;
			}
			parts[v] = new int[used];
			weights[v] = new float[used];
			used = 0;
			for (int b = 0; b < BONES; b++)
			{
				if (w[b] > 0.001f)
				{
					parts[v][used] = b;
					weights[v][used++] = w[b];
				}
			}
			// which part a point follows is decided on the original shape
			float[] p = {restX[v], restY[v], restZ[v]};
			if (female)
			{
				FemaleFit.fit(piece[v], p);
			}
			setRest(v, p[0], p[1], p[2]);
		}
	}

	private static int bodyBone(int region, float x, float y)
	{
		int side = x < 0 ? 0 : 1;
		switch (region)
		{
			case HEAD:
				return B_HEAD;
			case TORSO:
				return B_TORSO;
			case ARMS:
				return (y < -126 ? B_UPPER_ARM : B_FOREARM) + side;
			case LEGS:
				return y < -108.5f ? B_TORSO : (y < -52 ? B_THIGH : B_SHIN) + side;
			default:
				return -1;
		}
	}

	private static void assign(int piece, float x, float y, float[] w)
	{
		int side = x < 0 ? 0 : 1;
		float ax = Math.abs(x);
		if (piece == HOOD)
		{
			float t = ramp(y, -172, -160);
			w[B_TORSO] = t;
			w[B_HEAD] = 1 - t;
		}
		else if (piece == FOREARMS)
		{
			w[B_FOREARM + side] = ramp(y, -130, -120);
			w[B_UPPER_ARM + side] = 1 - w[B_FOREARM + side];
		}
		else if (piece == CHEST && (y < -121 || (y < -112 && ax > 22.5f)))
		{
			// shoulders blend into the chest; below the armpit the sleeve is separate from the body
			float arm = y < -146 ? ramp(ax, 13, 25) : (ax > 20.5f ? 1 : 0);
			float fore = ramp(y, -130, -120);
			w[B_TORSO] = 1 - arm;
			w[B_UPPER_ARM + side] = arm * (1 - fore);
			w[B_FOREARM + side] = arm * fore;
		}
		else if (y > -50)
		{
			w[B_SHIN + side] = 1;
		}
		else
		{
			// belt to hem: hangs from the waist, carried by both legs
			float leg = ramp(y, -110, -85);
			float right = ramp(x, -14, 14);
			w[B_TORSO] = 1 - leg;
			w[B_THIGH] = leg * (1 - right);
			w[B_THIGH + 1] = leg * right;
		}
	}

	static float ramp(float v, float from, float to)
	{
		float t = Math.max(0, Math.min(1, (v - from) / (to - from)));
		return t * t * (3 - 2 * t);
	}

	/** Extra movement of each part on top of the posed body, see {@link #shiftLimbs}. */
	private final float[][] shift = new float[BONES][3];

	/** Moves the lower legs and forearms by these amounts (left, right), and the parts above them halfway. */
	void shiftLimbs(float[][] feet, float[][] hands)
	{
		for (int side = 0; side < 2; side++)
		{
			for (int c = 0; c < 3; c++)
			{
				shift[B_SHIN + side][c] = feet[side][c];
				shift[B_THIGH + side][c] = feet[side][c] / 2;
				shift[B_FOREARM + side][c] = hands[side][c];
				shift[B_UPPER_ARM + side][c] = hands[side][c] / 2;
			}
		}
	}

	/** Which foot (or hand) a posed point belongs to: 0 or 1. */
	int side(boolean foot, float x, float y, float z)
	{
		int b = foot ? B_SHIN : B_FOREARM;
		float left = Math.abs(toRest(move[b], x, y, z)[0] - centre[b][0]);
		float right = Math.abs(toRest(move[b + 1], x, y, z)[0] - centre[b + 1][0]);
		return left <= right ? 0 : 1;
	}

	/** Works out where each body part is for a posed body. */
	void update(float[] px, float[] py, float[] pz)
	{
		for (int b = 0; b < BONES; b++)
		{
			float[] m = new float[12];
			fit(b, px, py, pz, m);
			boolean ok = true;
			for (int c = 0; c < 3; c++)
			{
				m[9 + c] += shift[b][c];
			}
			for (float v : m)
			{
				ok &= Float.isFinite(v);
			}
			if (ok)
			{
				move[b] = m; // otherwise keep the last good place
			}
		}
	}

	/** Places the armour for a posed body, writing the result into ox, oy, oz. */
	void pose(float[] px, float[] py, float[] pz, float[] ox, float[] oy, float[] oz)
	{
		update(px, py, pz);
		for (int v = 0; v < restX.length; v++)
		{
			float x = 0, y = 0, z = 0;
			for (int k = 0; k < parts[v].length; k++)
			{
				float[] m = move[parts[v][k]];
				float w = weights[v][k];
				x += w * (m[0] * restX[v] + m[1] * restY[v] + m[2] * restZ[v] + m[9]);
				y += w * (m[3] * restX[v] + m[4] * restY[v] + m[5] * restZ[v] + m[10]);
				z += w * (m[6] * restX[v] + m[7] * restY[v] + m[8] * restZ[v] + m[11]);
			}
			ox[v] = x;
			oy[v] = y;
			oz[v] = z;
		}
	}

	/** A posed point as it would be at rest if it is attached to the chest. */
	float[] chestToRest(float x, float y, float z)
	{
		return toRest(move[B_TORSO], x, y, z);
	}

	/** A posed point as it would be at rest if it is attached to a forearm; null if it is not near one. */
	float[] forearmToRest(float x, float y, float z)
	{
		float[] best = null;
		float bestD = 30 * 30;
		for (int side = 0; side < 2; side++)
		{
			float[] q = toRest(move[B_FOREARM + side], x, y, z);
			float dx = q[0] - (side == 0 ? -armX() : armX()), dy = q[1] + 105 - armDown(), dz = q[2];
			float d = dx * dx + dy * dy + dz * dz;
			if (d < bestD)
			{
				bestD = d;
				best = q;
			}
		}
		return best;
	}

	private static float[] toRest(float[] m, float x, float y, float z)
	{
		x -= m[9];
		y -= m[10];
		z -= m[11];
		float[] out = new float[3];
		for (int k = 0; k < 3; k++)
		{
			float len = m[k] * m[k] + m[3 + k] * m[3 + k] + m[6 + k] * m[6 + k]; // squared size of the part
			out[k] = len < 1e-4f ? 0 : (m[k] * x + m[3 + k] * y + m[6 + k] * z) / len;
		}
		return out;
	}

	/** The chest's current backward direction; moving against it goes out through the front. */
	float[] chestBack()
	{
		float[] m = move[B_TORSO];
		return new float[]{m[2], m[5], m[8]};
	}

	/** Changes where an armour point is at rest. */
	void setRest(int v, float x, float y, float z)
	{
		restX[v] = trueX[v] = x;
		restY[v] = trueY[v] = y;
		restZ[v] = trueZ[v] = z;
	}

	/** A direction on the head at rest, as it is now. */
	float[] headTurn(float x, float y, float z)
	{
		return turn(move[B_HEAD], x, y, z);
	}

	/** A direction on the chest and waist at rest, as it is now. */
	float[] chestTurn(float x, float y, float z)
	{
		return turn(move[B_TORSO], x, y, z);
	}

	private static float[] turn(float[] m, float x, float y, float z)
	{
		return new float[]{m[0] * x + m[1] * y + m[2] * z, m[3] * x + m[4] * y + m[5] * z, m[6] * x + m[7] * y + m[8] * z};
	}

	private float armX()
	{
		return female ? FemaleFit.ARM_X : FemaleFit.MALE_ARM_X;
	}

	private float armDown()
	{
		return female ? FemaleFit.ARM_DOWN : 0;
	}

	/** Where the shoulder begins, sideways, where it is all arm, and its lower end. */
	private static final float SHOULDER = 16, ARM = 30, ARMPIT = -125;

	/** How much each armour point counts as arm, from 0 to 1: more and more over the shoulder, so that there is no edge. */
	float[] onArms()
	{
		float[] out = new float[parts.length];
		for (int v = 0; v < out.length; v++)
		{
			float arm = 0;
			for (int k = 0; k < parts[v].length; k++)
			{
				arm += parts[v][k] >= B_UPPER_ARM && parts[v][k] < B_THIGH ? weights[v][k] : 0;
			}
			// the plates move with the chest, but the game counts the whole shoulder as arm
			boolean on = arm > 0.5f || piece[v] == CHEST && trueY[v] < ARMPIT;
			out[v] = on ? Math.max(0, Math.min(1, (Math.abs(trueX[v]) - SHOULDER) / (ARM - SHOULDER))) : 0;
		}
		return out;
	}

	/** Armour points at rest, in the shape for this body. */
	float[][] rest()
	{
		return new float[][]{trueX.clone(), trueY.clone(), trueZ.clone()};
	}

	/** Ends each forearm piece where the glove begins (y at rest), a bit narrower so it goes inside. NaN: full length. */
	void endSleevesAt(float leftTop, float rightTop)
	{
		for (int v = 0; v < piece.length; v++)
		{
			restX[v] = trueX[v];
			restY[v] = trueY[v];
			restZ[v] = trueZ[v];
			float top = trueX[v] < 0 ? leftTop : rightTop;
			if (piece[v] != FOREARMS || Float.isNaN(top))
			{
				continue;
			}
			float end = Math.max(top + 3, -119 + armDown());
			if (trueY[v] > end - 3)
			{
				float cx = trueX[v] < 0 ? -armX() : armX();
				restX[v] = cx + (trueX[v] - cx) * 0.7f;
				restZ[v] = 0.5f + (trueZ[v] - 0.5f) * 0.7f;
				restY[v] = Math.min(trueY[v], end);
			}
		}
	}

	private static void mean(int[] verts, float[] x, float[] y, float[] z, float[] out)
	{
		float sx = 0, sy = 0, sz = 0;
		for (int i : verts)
		{
			sx += x[i];
			sy += y[i];
			sz += z[i];
		}
		int n = Math.max(1, verts.length);
		out[0] = sx / n;
		out[1] = sy / n;
		out[2] = sz / n;
	}

	/** Best-fit rotation and translation of a stiff part from rest to its current pose (Horn's quaternion method). */
	/**
	 * Some teleports squash the body down to nothing, so the armour has to shrink with it. Measures the size
	 * of a body part along its own axes; small differences are only joints bending and are ignored.
	 */
	private void followSize(int b, float[] px, float[] py, float[] pz, float[] c0, float[] c1, float[] m)
	{
		double[] with = new double[3], own = new double[3];
		for (int i : boneVerts[b])
		{
			double[] a = {bodyX[i] - c0[0], bodyY[i] - c0[1], bodyZ[i] - c0[2]};
			double qx = px[i] - c1[0], qy = py[i] - c1[1], qz = pz[i] - c1[2];
			for (int k = 0; k < 3; k++)
			{
				with[k] += a[k] * (m[k] * qx + m[3 + k] * qy + m[6 + k] * qz);
				own[k] += a[k] * a[k];
			}
		}
		for (int k = 0; k < 3; k++)
		{
			double s = own[k] < 1 ? 1 : Math.max(0, Math.min(3, with[k] / own[k]));
			double t = Math.max(0, Math.min(1, (Math.abs(s - 1) - SAME_SIZE) / 0.1));
			size[b][k] = (float) (1 + t * (s - 1));
			for (int r = 0; r < 3; r++)
			{
				m[r * 3 + k] *= size[b][k];
			}
		}
	}

	private void fit(int b, float[] px, float[] py, float[] pz, float[] m)
	{
		float[] c0 = centre[b], c1 = new float[3];
		mean(boneVerts[b], px, py, pz, c1);
		double xx = 0, xy = 0, xz = 0, yx = 0, yy = 0, yz = 0, zx = 0, zy = 0, zz = 0;
		for (int i : boneVerts[b])
		{
			double ax = bodyX[i] - c0[0], ay = bodyY[i] - c0[1], az = bodyZ[i] - c0[2];
			double qx = px[i] - c1[0], qy = py[i] - c1[1], qz = pz[i] - c1[2];
			xx += ax * qx; xy += ax * qy; xz += ax * qz;
			yx += ay * qx; yy += ay * qy; yz += ay * qz;
			zx += az * qx; zy += az * qy; zz += az * qz;
		}
		double[][] k = {
			{xx + yy + zz, yz - zy, zx - xz, xy - yx},
			{yz - zy, xx - yy - zz, xy + yx, zx + xz},
			{zx - xz, xy + yx, yy - xx - zz, yz + zy},
			{xy - yx, zx + xz, yz + zy, zz - xx - yy}};
		double[] q = largestEigenvector(k);
		double w = q[0], x = q[1], y = q[2], z = q[3];
		m[0] = (float) (w * w + x * x - y * y - z * z);
		m[1] = (float) (2 * (x * y - w * z));
		m[2] = (float) (2 * (x * z + w * y));
		m[3] = (float) (2 * (x * y + w * z));
		m[4] = (float) (w * w - x * x + y * y - z * z);
		m[5] = (float) (2 * (y * z - w * x));
		m[6] = (float) (2 * (x * z - w * y));
		m[7] = (float) (2 * (y * z + w * x));
		m[8] = (float) (w * w - x * x - y * y + z * z);
		followSize(b, px, py, pz, c0, c1, m);
		for (int r = 0; r < 3; r++)
		{
			m[9 + r] = c1[r] - (m[r * 3] * c0[0] + m[r * 3 + 1] * c0[1] + m[r * 3 + 2] * c0[2]);
		}
	}

	/** Unit eigenvector of the largest eigenvalue of a symmetric 4x4 matrix (Jacobi rotations; changes a). */
	private static double[] largestEigenvector(double[][] a)
	{
		double[][] v = {{1, 0, 0, 0}, {0, 1, 0, 0}, {0, 0, 1, 0}, {0, 0, 0, 1}};
		for (int sweep = 0; sweep < 12; sweep++)
		{
			for (int p = 0; p < 3; p++)
			{
				for (int q = p + 1; q < 4; q++)
				{
					if (Math.abs(a[p][q]) < 1e-9)
					{
						continue;
					}
					double th = (a[q][q] - a[p][p]) / (2 * a[p][q]);
					double t = (th >= 0 ? 1 : -1) / (Math.abs(th) + Math.sqrt(th * th + 1));
					double c = 1 / Math.sqrt(t * t + 1), s = t * c;
					for (int i = 0; i < 4; i++)
					{
						double ip = a[i][p], iq = a[i][q];
						a[i][p] = c * ip - s * iq;
						a[i][q] = s * ip + c * iq;
					}
					for (int i = 0; i < 4; i++)
					{
						double pi = a[p][i], qi = a[q][i];
						a[p][i] = c * pi - s * qi;
						a[q][i] = s * pi + c * qi;
						double vp = v[i][p], vq = v[i][q];
						v[i][p] = c * vp - s * vq;
						v[i][q] = s * vp + c * vq;
					}
				}
			}
		}
		int best = 0;
		for (int i = 1; i < 4; i++)
		{
			best = a[i][i] > a[best][best] ? i : best;
		}
		return new double[]{v[0][best], v[1][best], v[2][best], v[3][best]};
	}
}
