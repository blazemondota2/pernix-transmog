package com.pernixtransmog;

import java.awt.AlphaComposite;
import java.awt.Composite;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.util.Arrays;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.Perspective;
import net.runelite.api.RuneLiteObjectController;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/**
 * The plugin "Improved Tile Indicators" can draw overlays below you: it wipes them where your character is. It
 * only knows your real clothes, so right after it this wipes them where the armour is. Does nothing without it.
 */
class BelowPlayer extends Overlay
{
	/** A copy of a drawn model, because the game reuses its models, and where it stood. */
	private static final class Drawn
	{
		int points, faces, x, y, z, turn;
		float[][] at = new float[3][0];
		int[][] corner = new int[3][0];
	}

	private final Client client;
	private final PluginManager plugins;
	private final ConfigManager configs;
	private final Drawn player = new Drawn(), armour = new Drawn();
	private int[] sx = {}, sy = {};
	/** Which dots of the game's view you cover, all false in between, and the rows that have some. */
	private boolean[] mask = {};
	private int left, top, wide, high, first, last;
	private int cycle = -100, asked = -100;
	private boolean on;

	BelowPlayer(Client client, PluginManager plugins, ConfigManager configs)
	{
		this.client = client;
		this.plugins = plugins;
		this.configs = configs;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.ABOVE_SCENE);
		setPriority(0.601f); // theirs is 0.6; what is drawn later than that stays on top
	}

	/** Whether the other plugin runs and does this; looked up once a second. */
	private boolean on()
	{
		int now = client.getGameCycle();
		if (now - asked >= 50 || now < asked)
		{
			asked = now;
			on = false;
			for (Plugin p : plugins.getPlugins())
			{
				if (p.getClass().getSimpleName().equals("ImprovedTileIndicatorsPlugin"))
				{
					on = plugins.isPluginActive(p) && "true".equals(configs.getConfiguration("improvedtileindicators", "currentTileBelowPlayer"));
				}
			}
		}
		return on && client.isGpu();
	}

	/** Remembers what is drawn of you in this frame, null for nothing. */
	void keep(Model m, boolean isArmour, RuneLiteObjectController where)
	{
		if (!on())
		{
			return;
		}
		cycle = client.getGameCycle();
		Drawn d = isArmour ? armour : player;
		d.faces = 0;
		if (m == null)
		{
			return;
		}
		d.x = where.getX();
		d.y = where.getY();
		d.z = where.getZ();
		d.turn = where.getOrientation();
		d.points = m.getVerticesCount();
		float[][] at = {m.getVerticesX(), m.getVerticesY(), m.getVerticesZ()};
		int[][] corner = {m.getFaceIndices1(), m.getFaceIndices2(), m.getFaceIndices3()};
		int n = m.getFaceCount();
		for (int i = 0; i < 3; i++)
		{
			d.at[i] = d.at[i].length < d.points ? new float[d.points + 200] : d.at[i];
			d.corner[i] = d.corner[i].length < n ? new int[n + 200] : d.corner[i];
			System.arraycopy(at[i], 0, d.at[i], 0, d.points);
		}
		int[] c3 = m.getFaceColors3();
		byte[] clear = m.getFaceTransparencies();
		for (int f = 0; f < n; f++)
		{
			if (c3[f] != -2 && (clear == null || (clear[f] & 0xFF) < 254))
			{
				for (int i = 0; i < 3; i++)
				{
					d.corner[i][d.faces] = corner[i][f];
				}
				d.faces++;
			}
		}
	}

	@Override
	public Dimension render(Graphics2D g)
	{
		int age = client.getGameCycle() - cycle;
		if (age < 0 || age > 1 || !on())
		{
			return null;
		}
		left = client.getViewportXOffset();
		top = client.getViewportYOffset();
		wide = client.getViewportWidth();
		high = client.getViewportHeight();
		if (wide <= 0 || high <= 0)
		{
			return null;
		}
		mask = mask.length < wide * high ? new boolean[wide * high] : mask;
		first = high;
		last = -1;
		add(player);
		add(armour);
		Composite before = g.getComposite();
		g.setComposite(AlphaComposite.Clear);
		for (int y = first; y <= last; y++)
		{
			int row = y * wide;
			for (int x = 0; x < wide; x++)
			{
				if (!mask[row + x])
				{
					continue;
				}
				int from = x;
				while (x < wide && mask[row + x])
				{
					mask[row + x++] = false;
				}
				g.fillRect(left + from, top + y, x - from, 1);
			}
		}
		g.setComposite(before);
		return null;
	}

	private void add(Drawn d)
	{
		if (d.faces == 0)
		{
			return;
		}
		if (sx.length < d.points)
		{
			sx = new int[d.points + 200];
			sy = new int[d.points + 200];
		}
		Arrays.fill(sx, 0, d.points, Integer.MIN_VALUE);
		Perspective.modelToCanvas(client, d.points, d.x, d.y, d.z, d.turn, d.at[0], d.at[2], d.at[1], sx, sy);
		for (int f = 0; f < d.faces; f++)
		{
			int a = d.corner[0][f], b = d.corner[1][f], c = d.corner[2][f];
			if (sx[a] == Integer.MIN_VALUE || sx[b] == Integer.MIN_VALUE || sx[c] == Integer.MIN_VALUE)
			{
				continue; // behind the camera
			}
			if ((long) (sx[b] - sx[a]) * (sy[c] - sy[a]) - (long) (sy[b] - sy[a]) * (sx[c] - sx[a]) >= 0)
			{
				continue; // seen from behind
			}
			fill(sx[a] - left, sy[a] - top, sx[b] - left, sy[b] - top, sx[c] - left, sy[c] - top);
		}
	}

	/** Marks the dots inside this face, by the same rule as Java, so the same dots the other plugin would take. */
	private void fill(int ax, int ay, int bx, int by, int cx, int cy)
	{
		int from = Math.max(0, Math.min(ay, Math.min(by, cy))), to = Math.min(high, Math.max(ay, Math.max(by, cy)));
		for (int y = from; y < to; y++)
		{
			double middle = y, low = Double.MAX_VALUE, end = -Double.MAX_VALUE;
			for (int i = 0; i < 3; i++)
			{
				int x0 = i == 0 ? ax : i == 1 ? bx : cx, y0 = i == 0 ? ay : i == 1 ? by : cy, x1 = i == 0 ? bx : i == 1 ? cx : ax, y1 = i == 0 ? by : i == 1 ? cy : ay;
				if (y0 > middle != y1 > middle)
				{
					double x = x0 + (middle - y0) * (x1 - x0) / (y1 - y0);
					low = Math.min(low, x);
					end = Math.max(end, x);
				}
			}
			int x = Math.max(0, (int) Math.ceil(low)), stop = Math.min(wide, (int) Math.ceil(end));
			if (x < stop)
			{
				Arrays.fill(mask, y * wide + x, y * wide + stop, true);
				first = Math.min(first, y);
				last = Math.max(last, y);
			}
		}
	}
}
