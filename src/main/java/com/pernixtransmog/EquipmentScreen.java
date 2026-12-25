package com.pernixtransmog;

import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.OverlayLayer;

/**
 * Draws the player with the armour in the equipment stats screen. The game draws its own copy of the outfit
 * there and only knows real items, so its character is left out and this one is drawn in the same place.
 */
class EquipmentScreen extends Overlay
{
	/** Drawn at this many times the size and then made smaller, for smooth edges. */
	private static final int FINE = 2;
	/** The game's own size of things on screen. */
	private static final float ZOOM = 512;

	private final Client client;
	private Mesh armour = new Mesh(), player = new Mesh();
	private int cycle = -100;
	private Widget replaced;
	private int replacedType, replacedContent;
	/** Marks a character that the game sets up again each time it draws it, slowly turning from side to side. */
	private static final int SELF = 327, SELF_NEW = 328;
	/** A character may reach this far outside its own area. */
	private static final int ROOM = 160;
	private BufferedImage image;
	/** How much nearer arms, weapons and quivers are drawn from this side. */
	private float lead;
	/** How near we are in each dot. */
	private float[] depth;

	/** A copy of a model, because the game reuses its models. */
	private static final class Mesh
	{
		int faces;
		float[] x = {}, y = {}, z = {};
		int[][] corner = new int[3][], color = new int[3][];
		byte[] clear, layer;
		short[] texture;
		/** How much nearer each point of the armour or each face of the player is drawn, and which faces are on the head. */
		byte[] steps;
		boolean[] head;

		void copy(Model m)
		{
			faces = m == null ? 0 : m.getFaceCount();
			if (m == null)
			{
				return;
			}
			int n = m.getVerticesCount();
			x = java.util.Arrays.copyOf(m.getVerticesX(), n);
			y = java.util.Arrays.copyOf(m.getVerticesY(), n);
			z = java.util.Arrays.copyOf(m.getVerticesZ(), n);
			corner = new int[][]{part(m.getFaceIndices1()), part(m.getFaceIndices2()), part(m.getFaceIndices3())};
			color = new int[][]{part(m.getFaceColors1()), part(m.getFaceColors2()), part(m.getFaceColors3())};
			clear = m.getFaceTransparencies() == null ? null : m.getFaceTransparencies().clone();
			layer = m.getFaceRenderPriorities() == null ? null : m.getFaceRenderPriorities().clone();
			texture = m.getFaceTextures() == null ? null : m.getFaceTextures().clone();
		}

		int alpha(int f)
		{
			return clear == null ? 255 : 255 - (clear[f] & 0xFF);
		}

		private int[] part(int[] a)
		{
			return java.util.Arrays.copyOf(a, faces);
		}
	}

	EquipmentScreen(Client client)
	{
		this.client = client;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.MANUAL);
		drawAfterInterface(InterfaceID.EQUIPMENT);
	}

	private Widget character()
	{
		Widget w = client.getWidget(InterfaceID.Equipment.CONTENTS_MODEL2);
		return w == null || w.isHidden() ? null : w;
	}

	/** Before a frame: leaves out the game's character while ours is ready to take its place. */
	void prepare(boolean wearing)
	{
		Widget w = character();
		if (replaced != null && (replaced != w || !wearing || !ready()))
		{
			restore();
		}
		if (w == null || !wearing)
		{
			return;
		}
		if (w.getModelType() != 0 && ready())
		{
			replaced = w;
			replacedType = w.getModelType();
			if (w.getContentType() != 0)
			{
				replacedContent = w.getContentType();
				w.setContentType(0); // otherwise the game puts its character back while drawing
			}
			w.setModelType(0); // draws nothing
		}
	}

	void restore()
	{
		if (replaced != null && replaced.getModelType() == 0)
		{
			replaced.setModelType(replacedType);
		}
		if (replaced != null && replacedContent != 0)
		{
			replaced.setContentType(replacedContent);
		}
		replacedContent = 0;
		replaced = null;
	}

	private boolean ready()
	{
		return client.getGameCycle() - cycle < 50 && armour.faces > 0 && player.faces > 0;
	}

	/** Keeps what was just drawn in the world: the armour, with how much nearer its points are drawn, or the player wearing it. */
	void keep(Model m, byte[] steps, TorsoController wornBy)
	{
		if (m == null || character() == null)
		{
			return;
		}
		Mesh mesh = steps == null ? player : armour;
		mesh.copy(m);
		mesh.steps = wornBy == null ? steps : wornBy.faceSteps(m);
		mesh.head = wornBy == null ? null : wornBy.headFaces(m);
		cycle = client.getGameCycle();
	}

	@Override
	public Dimension render(Graphics2D g)
	{
		Widget w = character();
		if (w == null || w != replaced || w.getModelType() != 0)
		{
			return null;
		}
		Rectangle r = w.getBounds();
		if (r.width < 1 || r.height < 1 || r.width > 1000 || r.height > 1000)
		{
			return null;
		}
		r.grow(ROOM, ROOM);
		boolean self = replacedContent == SELF || replacedContent == SELF_NEW;
		draw(r.width * FINE, r.height * FINE, self ? 150 : w.getRotationX(),
			self ? (int) (Math.sin(client.getGameCycle() / 40.0) * 256) & 2047 : w.getRotationZ(), self ? 0 : w.getRotationY(), w.getModelZoom());
		Shape clip = g.getClip();
		Object smooth = g.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
		Widget parent = w.getParent();
		g.clip(parent == null ? r : parent.getBounds());
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.drawImage(image, r.x, r.y, r.width, r.height, null);
		if (smooth != null)
		{
			g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, smooth);
		}
		g.setClip(clip);
		return null;
	}

	/** Draws both models the way the game draws a character in a screen: turned, then seen from the given distance. */
	private void draw(int width, int height, int pitch, int yaw, int roll, int distance)
	{
		if (image == null || image.getWidth() != width || image.getHeight() != height)
		{
			image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE);
			depth = new float[width * height];
		}
		int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
		java.util.Arrays.fill(pixels, 0);
		java.util.Arrays.fill(depth, 0);
		double a = Math.PI / 1024;
		float sx = (float) Math.sin(pitch * a), cx = (float) Math.cos(pitch * a);
		float sy = (float) Math.sin(yaw * a), cy = (float) Math.cos(yaw * a);
		float sz = (float) Math.sin(roll * a), cz = (float) Math.cos(roll * a);
		float[][][] at = new float[2][][];
		Mesh[] both = {player, armour};
		for (int k = 0; k < 2; k++)
		{
			Mesh m = both[k];
			at[k] = new float[m.x.length][];
			for (int v = 0; v < m.x.length; v++)
			{
				float x = m.x[v], y = m.y[v], z = m.z[v], t;
				t = y * sz + x * cz;
				y = y * cz - x * sz;
				x = t;
				t = z * sy + x * cy;
				z = z * cy - x * sy;
				x = t;
				y += sx * distance; // the feet are in the middle, as in the game
				z += cx * distance;
				t = y * cx - z * sx;
				z = y * sx + z * cx;
				y = t;
				at[k][v] = z < 50 ? null : new float[]{width / 2f + x * ZOOM * FINE / z, height / 2f + y * ZOOM * FINE / z, z};
			}
		}
		lead = TorsoController.lead(-cy);
		float front = Float.MAX_VALUE;
		for (int f = 0; f < player.faces; f++)
		{
			for (int c = 0; c < 3 && player.head[f] && player.layer[f] > 5 && player.color[2][f] != -2; c++)
			{
				float[] p = at[0][player.corner[c][f]];
				front = p == null ? front : Math.min(front, p[2]);
			}
		}
		for (int pass = 0; pass < 2; pass++) // see-through faces last, over the solid ones
		{
			for (int k = 1; k >= 0; k--)
			{
				Mesh m = both[k];
				for (int f = 0; f < m.faces; f++)
				{
					int alpha = m.alpha(f);
					if (m.color[2][f] != -2 && (alpha < 255) == (pass == 1) && alpha > 1)
					{
						face(pixels, width, height, m, f, at[k], alpha, front);
					}
				}
			}
		}
	}

	/** How near a corner of a face is drawn, as in the world, see {@link TorsoController#layersNearer}. */
	private float near(Mesh m, int f, int v, float far, float front)
	{
		if (m == armour)
		{
			return 1 / (far - m.steps[v] * lead / TorsoController.ARMS);
		}
		int layer = m.layer == null ? 0 : m.layer[f];
		return 1 / (m.head[f] ? TorsoController.flat(far, front, layer) : far - m.steps[f] - (layer >= 10 ? lead : 0));
	}

	private void face(int[] pixels, int width, int height, Mesh m, int f, float[][] at, int alpha, float front)
	{
		float[] a = at[m.corner[0][f]], b = at[m.corner[1][f]], c = at[m.corner[2][f]];
		if (a == null || b == null || c == null)
		{
			return;
		}
		float area = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
		if (!facesUs(area))
		{
			return;
		}
		float n1 = near(m, f, m.corner[0][f], a[2], front), n2 = near(m, f, m.corner[1][f], b[2], front), n3 = near(m, f, m.corner[2][f], c[2], front);
		int c1 = m.color[0][f], c2 = m.color[1][f], c3 = m.color[2][f];
		if (c3 == -1)
		{
			c2 = c3 = c1; // one flat colour
		}
		int tex = m.texture == null ? -1 : m.texture[f];
		if (tex >= 0)
		{
			int base = client.getTextureProvider().getDefaultColor(tex); // its average colour, lit like the face
			c1 = lit(base, c1);
			c2 = lit(base, c2);
			c3 = lit(base, c3);
		}
		int x0 = Math.max(0, (int) Math.min(a[0], Math.min(b[0], c[0]))), x1 = Math.min(width - 1, (int) Math.max(a[0], Math.max(b[0], c[0])) + 1);
		int y0 = Math.max(0, (int) Math.min(a[1], Math.min(b[1], c[1]))), y1 = Math.min(height - 1, (int) Math.max(a[1], Math.max(b[1], c[1])) + 1);
		for (int py = y0; py <= y1; py++)
		{
			for (int px = x0; px <= x1; px++)
			{
				float x = px + .5f, y = py + .5f;
				float u = ((b[0] - x) * (c[1] - y) - (b[1] - y) * (c[0] - x)) / area;
				float v = ((c[0] - x) * (a[1] - y) - (c[1] - y) * (a[0] - x)) / area;
				float w = 1 - u - v;
				if (u < 0 || v < 0 || w < 0)
				{
					continue;
				}
				float near = u * n1 + v * n2 + w * n3;
				int i = py * width + px;
				if (near < depth[i])
				{
					continue;
				}
				// like the game: hue and strength come from the first corner, only the light changes over a face
				int light = Math.max(0, Math.min(127, Math.round(u * (c1 & 127) + v * (c2 & 127) + w * (c3 & 127))));
				int rgb = rgb(c1 & 0xFF80 | light);
				if (alpha == 255)
				{
					depth[i] = near;
					pixels[i] = 0xFF000000 | rgb;
				}
				else
				{
					pixels[i] = over(rgb, alpha, pixels[i]);
				}
			}
		}
	}

	/** Which way round the corners of a face go when it is seen from the front. */
	private static boolean facesUs(float area)
	{
		return area < -1e-3f;
	}

	private static int lit(int base, int light)
	{
		return base & 0xFF80 | Math.max(2, Math.min(126, (base & 127) * (light & 127) >> 7));
	}

	/** Puts a see-through colour over a pixel (colours already multiplied by how solid they are). */
	private static int over(int rgb, int alpha, int under)
	{
		int out = 0;
		for (int s = 0; s <= 24; s += 8)
		{
			int top = s == 24 ? 255 : rgb >> s & 255;
			out |= Math.min(255, (top * alpha + (under >>> s & 255) * (255 - alpha)) / 255) << s;
		}
		return out;
	}

	private int[] palette;
	private double paletteLight;

	/** The game's colour table. */
	private int rgb(int hsl)
	{
		double bright = client.getTextureProvider().getBrightness();
		if (palette == null || paletteLight != bright)
		{
			paletteLight = bright;
			palette = new int[65536];
			for (int i = 0; i < palette.length; i++)
			{
				palette[i] = rgb(i, bright);
			}
		}
		return palette[hsl & 0xFFFF];
	}

	/** The colour on screen of one of the game's colours, at the given brightness setting. */
	static int rgb(int hsl, double bright)
	{
		double h = (hsl >> 10 & 63) / 64.0 + 0.0078125, s = (hsl >> 7 & 7) / 8.0 + 0.0625, l = (hsl & 127) / 128.0;
		double q = l < 0.5 ? l * (1 + s) : l + s - l * s, p = 2 * l - q;
		return level(p, q, h + 1 / 3.0, bright) << 16 | level(p, q, h, bright) << 8 | level(p, q, h - 1 / 3.0, bright);
	}

	private static int level(double p, double q, double t, double bright)
	{
		t = t < 0 ? t + 1 : t > 1 ? t - 1 : t;
		double v = 6 * t < 1 ? p + (q - p) * 6 * t : 2 * t < 1 ? q : 3 * t < 2 ? p + (q - p) * (2 / 3.0 - t) * 6 : p;
		return (int) (Math.pow(v, bright) * 255);
	}
}
