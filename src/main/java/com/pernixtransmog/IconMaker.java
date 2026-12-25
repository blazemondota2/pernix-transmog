package com.pernixtransmog;

import java.awt.image.BufferedImage;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.ModelData;

/**
 * Draws a piece of the ranger armour, from the game's own model, as an item icon: seen from the front, small,
 * without smoothing and with a black outline.
 */
final class IconMaker
{
	/** Item icons are always this size. */
	static final int W = 36, H = 32;
	/** Widest an icon gets, without its outline. */
	private static final int WIDTH = 28;

	/** Places on the models: the lower chest and its sides, and the legs under the robe. */
	private static final float CHEST = -150, CHEST_SIDE = 18, WAIST = 25, LEG = 9, KNEE = -44, ANKLE = -22, FOOT = -18;

	private IconMaker()
	{
	}

	static BufferedImage cowl(Client client)
	{
		return draw(client, 0, 27, ArmourRig.HOOD);
	}

	static BufferedImage body(Client client)
	{
		return draw(client, 30, 23, ArmourRig.CHEST, ArmourRig.FOREARMS);
	}

	static BufferedImage chaps(Client client)
	{
		return draw(client, 0, 27, ArmourRig.ROBE);
	}

	/**
	 * The given pieces, as large as fits in the given height; if a width is given they fill that too. Null if they are still being downloaded.
	 *
	 * @param pieces places in {@link PernixTransmogPlugin#RANGER_MODELS}
	 */
	private static BufferedImage draw(Client client, int width, int height, int... pieces)
	{
		Model[] models = new Model[pieces.length];
		for (int i = 0; i < pieces.length; i++)
		{
			models[i] = lit(client, pieces[i]);
			if (models[i] == null)
			{
				return null;
			}
		}
		float[][][] at = new float[models.length][][];
		float x0 = Float.MAX_VALUE, x1 = -x0, y0 = x0, y1 = -x0;
		for (int i = 0; i < models.length; i++)
		{
			at[i] = new float[][]{models[i].getVerticesX(), models[i].getVerticesY(), models[i].getVerticesZ()};
			Model m = models[i];
			int[] c3 = m.getFaceColors3();
			for (int f = 0; f < m.getFaceCount(); f++)
			{
				for (int v : new int[]{m.getFaceIndices1()[f], m.getFaceIndices2()[f], m.getFaceIndices3()[f]})
				{
					if (c3[f] != -2)
					{
						x0 = Math.min(x0, at[i][0][v]);
						x1 = Math.max(x1, at[i][0][v]);
						y0 = Math.min(y0, at[i][1][v]);
						y1 = Math.max(y1, at[i][1][v]);
					}
				}
			}
		}
		if (width > 0)
		{
			float wider = (width - 2) / (x1 - x0) * (y1 - y0) / (height - 2);
			for (float[][] p : at)
			{
				for (int v = 0; v < p[0].length; v++)
				{
					p[0][v] *= wider;
				}
			}
			x0 *= wider;
			x1 *= wider;
		}
		float scale = Math.min(WIDTH / (x1 - x0), (height - 2) / (y1 - y0)); // the outline takes a pixel on each side
		float dx = W / 2f - scale * (x0 + x1) / 2, dy = H / 2f - scale * (y0 + y1) / 2;
		int[] px = new int[W * H];
		float[] depth = new float[W * H];
		java.util.Arrays.fill(depth, Float.MAX_VALUE);
		for (int i = 0; i < models.length; i++)
		{
			paint(models[i], at[i], scale, dx, dy, client.getTextureProvider().getBrightness(), px, depth);
		}
		BufferedImage out = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
		int left = W, right = 0, top = H, bottom = 0;
		for (int i = 0; i < px.length; i++)
		{
			int x = i % W, y = i / W;
			boolean edge = px[i] == 0 && (x > 0 && px[i - 1] != 0 || x < W - 1 && px[i + 1] != 0 || y > 0 && px[i - W] != 0 || y < H - 1 && px[i + W] != 0);
			out.setRGB(x, y, px[i] != 0 ? px[i] | 0xFF000000 : edge ? 0xFF000001 : 0);
			if (px[i] != 0 || edge)
			{
				left = Math.min(left, x);
				right = Math.max(right, x);
				top = Math.min(top, y);
				bottom = Math.max(bottom, y);
			}
		}
		return out.getSubimage(left, top, right - left + 1, bottom - top + 1);
	}

	/** One piece in Pernix colours, with the light the game uses for item icons. */
	private static Model lit(Client client, int piece)
	{
		ModelData data = client.loadModelData(PernixTransmogPlugin.RANGER_MODELS[piece]);
		if (data == null)
		{
			return null;
		}
		data = data.cloneColors().cloneVertices();
		short[] colors = data.getFaceColors();
		int[] a = data.getFaceIndices1(), b = data.getFaceIndices2(), c = data.getFaceIndices3();
		float[] x = data.getVerticesX(), y = data.getVerticesY(), z = data.getVerticesZ();
		boolean[] hidden = new boolean[colors.length];
		shape(piece, x, y);
		for (int f = 0; f < colors.length; f++)
		{
			int color = colors[f] & 0xFFFF;
			// the bare hands
			hidden[f] |= piece == ArmourRig.FOREARMS && Math.min(y[a[f]], Math.min(y[b[f]], y[c[f]])) > PernixTransmogPlugin.HAND_TOP;
			// an empty hood, as nobody is wearing it
			hidden[f] |= piece == ArmourRig.HOOD && PernixColors.mask(color, (y[a[f]] + y[b[f]] + y[c[f]]) / 3);
			colors[f] = (short) PernixColors.recolor(piece, color, (x[a[f]] + x[b[f]] + x[c[f]]) / 3, (y[a[f]] + y[b[f]] + y[c[f]]) / 3, (z[a[f]] + z[b[f]] + z[c[f]]) / 3);
		}
		Model m = data.light(64, 768, -50, -10, -50);
		byte[] clear = m.getFaceTransparencies();
		for (int f = 0; f < colors.length; f++)
		{
			if (hidden[f] || clear != null && (clear[f] & 255) > 127)
			{
				m.getFaceColors3()[f] = -2; // not drawn
			}
		}
		return m;
	}

	/** The game's icons show a chest down to the hands and full legs; worn, the robe and boots cover those parts. */
	private static void shape(int piece, float[] x, float[] y)
	{
		for (int v = 0; v < y.length; v++)
		{
			if (piece == ArmourRig.CHEST && y[v] > CHEST && Math.abs(x[v]) < CHEST_SIDE)
			{
				// straight down to the belt; the model is narrow there, where the robe goes over it
				x[v] *= 1 + 0.2f * Math.min(1, (y[v] - CHEST) / WAIST);
				y[v] += (y[v] - CHEST) * 0.3f;
			}
			else if (piece == ArmourRig.ROBE && y[v] > KNEE)
			{
				float middle = Math.signum(x[v]) * LEG, out = x[v] - middle;
				if (Math.abs(out) > 2)
				{
					x[v] = middle + Math.signum(out) * Math.max(6f, Math.abs(out));
				}
				y[v] = y[v] > ANKLE ? FOOT : y[v];
			}
		}
	}

	private static void paint(Model m, float[][] at, float scale, float dx, float dy, double bright, int[] px, float[] depth)
	{
		int[][] f = {m.getFaceIndices1(), m.getFaceIndices2(), m.getFaceIndices3()};
		int[] c1 = m.getFaceColors1(), c2 = m.getFaceColors2(), c3 = m.getFaceColors3();
		for (int i = 0; i < m.getFaceCount(); i++)
		{
			if (c3[i] == -2)
			{
				continue;
			}
			float ax = at[0][f[0][i]] * scale + dx, ay = at[1][f[0][i]] * scale + dy, bx = at[0][f[1][i]] * scale + dx,
				by = at[1][f[1][i]] * scale + dy, cx = at[0][f[2][i]] * scale + dx, cy = at[1][f[2][i]] * scale + dy;
			float area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
			if (area == 0)
			{
				continue;
			}
			for (int y = Math.max(0, (int) Math.min(ay, Math.min(by, cy))); y <= Math.min(H - 1, Math.max(ay, Math.max(by, cy))); y++)
			{
				for (int x = Math.max(0, (int) Math.min(ax, Math.min(bx, cx))); x <= Math.min(W - 1, Math.max(ax, Math.max(bx, cx))); x++)
				{
					float qx = x + 0.5f, qy = y + 0.5f;
					float wb = ((qx - ax) * (cy - ay) - (qy - ay) * (cx - ax)) / area, wc = ((bx - ax) * (qy - ay) - (by - ay) * (qx - ax)) / area, wa = 1 - wb - wc;
					float d = wa * at[2][f[0][i]] + wb * at[2][f[1][i]] + wc * at[2][f[2][i]];
					if (wa < 0 || wb < 0 || wc < 0 || d >= depth[y * W + x])
					{
						continue;
					}
					depth[y * W + x] = d;
					int hsl = c3[i] == -1 ? c1[i] : (c1[i] & 0xFF80) | Math.round(wa * (c1[i] & 127) + wb * (c2[i] & 127) + wc * (c3[i] & 127));
					px[y * W + x] = Math.max(1, EquipmentScreen.rgb(hsl, bright));
				}
			}
		}
	}
}
