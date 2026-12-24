package com.pernixtransmog;

import java.util.ArrayList;
import java.util.List;
import net.runelite.api.Client;
import net.runelite.api.IndexDataBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reads player identity kits (default body parts) from the game cache. */
final class KitLoader
{
	private static final Logger log = LoggerFactory.getLogger(KitLoader.class);

	/** Config archive holding identity kits. */
	private static final int KIT_ARCHIVE = 3;

	/** Default kits: hair (with head), jaw (clean-shaven), torso, arms, legs. */
	static final int[] MALE_BODY = {0, 14, 18, 26, 36};
	static final int[] FEMALE_BODY = {45, 296, 56, 61, 70};

	private KitLoader()
	{
	}

	/** Model ids of the given kits, or null if any kit can't be read. */
	static int[] modelIds(Client client, int[] kits)
	{
		IndexDataBase config = client.getIndexConfig();
		List<Integer> ids = new ArrayList<>();
		for (int kit : kits)
		{
			if (kit < 0)
			{
				continue;
			}
			byte[] data = config.loadData(KIT_ARCHIVE, kit);
			if (data == null)
			{
				log.warn("kit {} not available", kit);
				return null;
			}
			int[] models = parse(data);
			if (models == null)
			{
				StringBuilder hex = new StringBuilder();
				for (byte b : data)
				{
					hex.append(String.format("%02x ", b));
				}
				log.warn("kit {} could not be parsed: {}", kit, hex);
				return null;
			}
			for (int m : models)
			{
				ids.add(m);
			}
		}
		return ids.stream().mapToInt(Integer::intValue).toArray();
	}

	/** Model ids per kit (null for a kit of -1), or null if any kit can't be read. */
	static int[][] modelIdsPerKit(Client client, int[] kits)
	{
		int[][] out = new int[kits.length][];
		for (int i = 0; i < kits.length; i++)
		{
			if (kits[i] < 0)
			{
				continue;
			}
			out[i] = modelIds(client, new int[]{kits[i]});
			if (out[i] == null)
			{
				return null;
			}
		}
		return out;
	}

	private static int[] parse(byte[] d)
	{
		int pos = 0;
		int[] models = null;
		while (pos < d.length)
		{
			int op = d[pos++] & 0xFF;
			if (op == 0)
			{
				return models;
			}
			switch (op)
			{
				case 1: // body part
					pos++;
					break;
				case 2:
				{
					int n = d[pos++] & 0xFF;
					models = new int[n];
					for (int i = 0; i < n; i++)
					{
						models[i] = ((d[pos] & 0xFF) << 8) | (d[pos + 1] & 0xFF);
						pos += 2;
					}
					break;
				}
				case 3: // not selectable
					break;
				case 5: // models, 4-byte ids (newer caches)
				{
					int n = d[pos++] & 0xFF;
					models = new int[n];
					for (int i = 0; i < n; i++)
					{
						models[i] = ((d[pos] & 0xFF) << 24) | ((d[pos + 1] & 0xFF) << 16) | ((d[pos + 2] & 0xFF) << 8) | (d[pos + 3] & 0xFF);
						pos += 4;
					}
					break;
				}
				case 40:
				case 41:
				{
					int n = d[pos++] & 0xFF;
					pos += n * 4;
					break;
				}
				default:
					if (op >= 60 && op < 70)
					{
						pos += 2; // chat head model
						break;
					}
					if (op >= 70 && op < 80)
					{
						pos += 4; // chat head model, 4-byte id
						break;
					}
					return null;
			}
		}
		return models;
	}
}
