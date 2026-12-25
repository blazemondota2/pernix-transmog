package com.pernixtransmog;

import java.awt.image.BufferedImage;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.runelite.api.Client;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.SpritePixels;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;

/**
 * Shows the Masori mask, body and chaps as Pernix items: their names, and their icons. The game keeps one
 * drawn copy of each icon and uses it everywhere, so the picture is painted into that copy; dragging,
 * fading, the white outline of a selected item and the drop shadow then work as for any other item.
 */
final class PernixItems
{
	private static final Map<String, String> NAMES = Map.of(
		"Masori mask", "Pernix cowl", "Masori mask (f)", "Pernix cowl",
		"Masori body", "Pernix body", "Masori body (f)", "Pernix body",
		"Masori chaps", "Pernix chaps", "Masori chaps (f)", "Pernix chaps");

	/** Item icons are always this size. */
	private static final int W = 36, H = 32;
	private static final int SHADOW = SpritePixels.DEFAULT_SHADOW_COLOR;
	/** Shadow colour of the side panels. */
	private static final int SIDE_SHADOW = 0x333333;
	/** The icon versions in use (border, shadow, amount mode): normal, selected with Use, RuneLite's own and its outlines. */
	private static final int[][] VERSIONS = {{1, SIDE_SHADOW, 2}, {1, SHADOW, 2}, {2, SIDE_SHADOW, 2}, {2, SHADOW, 2}, {2, 0, 2}, {1, SHADOW, 0}, {1, 0, 0}};
	/** Colour of the amount the game writes on an icon. */
	private static final int AMOUNT = 0xFFFF00;

	private final Client client;
	private final Map<Integer, BufferedImage> icons = new HashMap<>();
	/** The game's brightness setting the icons were drawn with. */
	private double bright;
	private boolean on;
	/** Where each icon goes: as far across as the icon it replaces, and in the middle from top to bottom. */
	private final Map<Integer, int[]> places = new HashMap<>();
	private final Set<int[]> painted = Collections.newSetFromMap(new WeakHashMap<>());

	PernixItems(Client client)
	{
		this.client = client;
	}

	/** Turns the Pernix icons and names on or off; off leaves everything to the game. */
	void show(boolean on)
	{
		if (on != this.on)
		{
			this.on = on;
			reload();
		}
	}

	/** Draws the icons from the game's own model of the armour; false while that is still being downloaded. */
	private boolean drawIcons()
	{
		double now = client.getTextureProvider().getBrightness();
		if (!icons.isEmpty() && now == bright)
		{
			return true;
		}
		BufferedImage cowl = IconMaker.cowl(client), body = IconMaker.body(client), chaps = IconMaker.chaps(client);
		if (cowl == null || body == null || chaps == null)
		{
			return false;
		}
		bright = now;
		icons.put(ItemID.MASORI_MASK, cowl);
		icons.put(ItemID.MASORI_MASK_FORTIFIED, cowl);
		icons.put(ItemID.MASORI_BODY, body);
		icons.put(ItemID.MASORI_BODY_FORTIFIED, body);
		icons.put(ItemID.BR_MASORI_BODY_FORTIFIED, body);
		icons.put(ItemID.MASORI_CHAPS, chaps);
		icons.put(ItemID.MASORI_CHAPS_FORTIFIED, chaps);
		icons.put(ItemID.BR_MASORI_CHAPS_FORTIFIED, chaps);
		return true;
	}

	/** Makes the game load names and icons afresh. */
	private void reload()
	{
		if (client.getGameState().getState() < net.runelite.api.GameState.LOGIN_SCREEN.getState())
		{
			return; // nothing loaded yet
		}
		painted.clear();
		places.clear();
		client.getItemCompositionCache().reset();
		client.getItemSpriteCache().reset();
	}

	void rename(ItemComposition item)
	{
		String name = on ? NAMES.get(item.getName()) : null;
		if (name != null)
		{
			item.setName(name);
		}
	}

	/** Paints the icons the game has (re)drawn since the last frame. */
	void paint()
	{
		if (!on || !drawIcons())
		{
			return;
		}
		ItemContainer bank = client.getItemContainer(InventoryID.BANK);
		for (Map.Entry<Integer, BufferedImage> e : icons.entrySet())
		{
			int id = e.getKey();
			int[] place = places.get(id);
			if (place == null)
			{
				SpritePixels plain = client.createItemSprite(id, 1, 1, 0, 0, false, 512);
				if (plain == null)
				{
					continue; // still downloading
				}
				place = place(plain.getPixels(), e.getValue());
				places.put(id, place);
			}
			for (int[] v : VERSIONS)
			{
				paint(id, 1, v, e.getValue(), place);
			}
			int amount = bank == null ? 0 : bank.count(id);
			if (amount > 1)
			{
				paint(id, amount, VERSIONS[0], e.getValue(), place);
			}
			int placeholder = client.getItemDefinition(id).getPlaceholderId();
			if (bank != null && placeholder > 0)
			{
				paint(placeholder, 0, VERSIONS[0], e.getValue(), place);
				paint(placeholder, 1, VERSIONS[0], e.getValue(), place);
			}
		}
	}

	private static int[] place(int[] px, BufferedImage icon)
	{
		int x0 = W, x1 = 0;
		for (int i = 0; i < px.length; i++)
		{
			if (px[i] != 0)
			{
				x0 = Math.min(x0, i % W);
				x1 = Math.max(x1, i % W);
			}
		}
		return new int[]{
			Math.max(0, Math.min(W - icon.getWidth(), (x0 + x1 + 1 - icon.getWidth()) / 2)),
			(H - 1 - icon.getHeight()) / 2};
	}

	private void paint(int id, int amount, int[] version, BufferedImage icon, int[] place)
	{
		SpritePixels sprite = client.createItemSprite(id, amount, version[0], version[1], version[2], false, 512);
		if (sprite == null || sprite.getPixels().length != W * H || !painted.add(sprite.getPixels()))
		{
			return;
		}
		int[] px = sprite.getPixels(), old = px.clone();
		draw(px, icon, place, version[0], version[1]);
		for (int i = 0; i < px.length; i++)
		{
			if (old[i] == AMOUNT)
			{
				px[i] = AMOUNT;
				if (i + W + 1 < px.length && old[i + W + 1] != AMOUNT)
				{
					px[i + W + 1] = 1;
				}
			}
		}
	}

	/** The icon as the game would draw it: 0 is see-through, black is 1. */
	static void draw(int[] px, BufferedImage icon, int[] place, int border, int shadow)
	{
		java.util.Arrays.fill(px, 0);
		for (int y = 0; y < icon.getHeight(); y++)
		{
			for (int x = 0; x < icon.getWidth(); x++)
			{
				int c = icon.getRGB(x, y);
				if (c >>> 24 > 127)
				{
					px[(y + place[1]) * W + x + place[0]] = Math.max(1, c & 0xFFFFFF);
				}
			}
		}
		if (border >= 2)
		{
			int[] item = px.clone();
			for (int i = 0; i < px.length; i++)
			{
				int x = i % W, y = i / W;
				if (item[i] == 0 && (x > 0 && item[i - 1] != 0 || x < W - 1 && item[i + 1] != 0
					|| y > 0 && item[i - W] != 0 || y < H - 1 && item[i + W] != 0))
				{
					px[i] = 0xFFFFFF;
				}
			}
		}
		for (int i = px.length - 1; i > W && shadow != 0; i--) // backwards, so a shadow casts none
		{
			if (px[i] == 0 && i % W > 0 && px[i - W - 1] != 0)
			{
				px[i] = shadow;
			}
		}
	}
}
