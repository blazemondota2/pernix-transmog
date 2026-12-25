package com.pernixtransmog;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.ModelData;
import net.runelite.api.PlayerComposition;

/** Makes the model of an outfit from the game cache, joined the way the game joins it. Only for its shape: the colours are not set. */
final class OutfitLoader
{
	/** Config archive holding items. */
	private static final int ITEM_ARCHIVE = 10;

	private final Client client;
	private final boolean female;
	/** Parts read before: clothes are changed back and forth. */
	private final Map<Integer, List<ModelData>> known = new LinkedHashMap<Integer, List<ModelData>>(16, 0.75f, true)
	{
		@Override
		protected boolean removeEldestEntry(Map.Entry<Integer, List<ModelData>> eldest)
		{
			return size() > 400;
		}
	};

	OutfitLoader(Client client, boolean female)
	{
		this.client = client;
		this.female = female;
	}

	/** The outfit standing with arms out, or null if a part can't be read or is still being downloaded. */
	Model load(int[] outfit)
	{
		List<ModelData> parts = new ArrayList<>();
		for (int v : outfit)
		{
			List<ModelData> part = part(v);
			if (part == null)
			{
				return null;
			}
			parts.addAll(part);
		}
		return parts.isEmpty() ? null : client.mergeModels(parts.toArray(new ModelData[0])).light();
	}

	/**
	 * Reads the next part that is not known yet: 1 if all of them are, 0 if there may be more to do, and -1 if one can't
	 * be read or is still being downloaded.
	 */
	int next(int[] outfit)
	{
		for (int v : outfit)
		{
			if (!known.containsKey(v))
			{
				return part(v) == null ? -1 : 0;
			}
		}
		return 1;
	}

	/** How many faces the part in each slot has, or null if one can't be read or is still being downloaded. */
	int[] faces(int[] outfit)
	{
		int[] out = new int[outfit.length];
		for (int i = 0; i < outfit.length; i++)
		{
			List<ModelData> part = part(outfit[i]);
			if (part == null)
			{
				return null;
			}
			for (ModelData m : part)
			{
				out[i] += m.getFaceCount();
			}
		}
		return out;
	}

	/** The models of what is in one slot, or null if it can't be read or is still being downloaded. */
	private List<ModelData> part(int v)
	{
		List<ModelData> out = known.get(v);
		if (out != null)
		{
			return out;
		}
		out = new ArrayList<>();
		int[] ids = {};
		int lower = 0;
		if (v >= PlayerComposition.ITEM_OFFSET)
		{
			byte[] data = client.getIndexConfig().loadData(ITEM_ARCHIVE, v - PlayerComposition.ITEM_OFFSET);
			int[] worn = data == null ? null : worn(data, female);
			if (worn == null)
			{
				return null;
			}
			ids = new int[]{worn[0], worn[1], worn[2]};
			lower = worn[3];
		}
		else if (v >= PlayerComposition.KIT_OFFSET)
		{
			ids = KitLoader.modelIds(client, new int[]{v - PlayerComposition.KIT_OFFSET});
			if (ids == null)
			{
				return null;
			}
		}
		for (int id : ids)
		{
			if (id < 0)
			{
				continue;
			}
			ModelData model = client.loadModelData(id);
			if (model == null)
			{
				return null;
			}
			if (lower != 0)
			{
				model = model.shallowCopy().cloneVertices();
				model.translate(0, lower, 0);
			}
			out.add(model);
		}
		known.put(v, out);
		return out;
	}

	/** The three models an item has when worn (-1 for none) and how much lower they are; null if it can't be read. */
	private static int[] worn(byte[] data, boolean female)
	{
		int[] out = {-1, -1, -1, 0};
		int g = female ? 1 : 0;
		ByteBuffer b = ByteBuffer.wrap(data);
		try
		{
			while (b.hasRemaining())
			{
				int op = b.get() & 255;
				if (op == 0 || op == 249) // the end, or parameters; nothing needed comes after those
				{
					return out;
				}
				if (op >= 23 && op <= 26)
				{
					int id = b.getShort() & 0xFFFF, first = (op - 23) % 2, lower = first == 0 ? b.get() & 255 : 0;
					if ((op - 23) / 2 == g)
					{
						out[first] = id;
						out[3] = first == 0 ? lower : out[3];
					}
				}
				else if (op == 78 || op == 79)
				{
					int id = b.getShort() & 0xFFFF;
					out[2] = op - 78 == g ? id : out[2];
				}
				else if (op >= 45 && op <= 50) // the same with 4-byte ids
				{
					int id = b.getInt(), i = (op - 45) % 3, lower = i == 0 ? b.get() & 255 : 0;
					if ((op < 48 ? 0 : 1) == g)
					{
						out[i] = id;
						out[3] = i == 0 ? lower : out[3];
					}
				}
				else if (op == 40 || op == 41) // colours, textures
				{
					int n = b.get() & 255;
					b.position(b.position() + 4 * n);
				}
				else if (op == 2 || op == 3 || op == 9 || op >= 30 && op < 40)
				{
					text(b);
				}
				else if (op == 43)
				{
					b.get();
					while ((b.get() & 255) != 0)
					{
						text(b);
					}
				}
				else if (op == 13 || op == 14 || op == 27 || op == 42 || op == 113 || op == 114 || op == 115)
				{
					b.get();
				}
				else if (op == 12 || op == 44 || op >= 51 && op <= 54 || op >= 100 && op < 110)
				{
					b.getInt();
				}
				else if (op == 161)
				{
					b.position(b.position() + 2 + 2 * (b.getShort(b.position()) & 0xFFFF));
				}
				else if (op >= 200 && op <= 202)
				{
					return null;
				}
				else if (op != 11 && op != 15 && op != 16 && op != 65 && op != 160 && op != 251)
				{
					b.getShort();
				}
			}
			return out;
		}
		catch (java.nio.BufferUnderflowException | IllegalArgumentException e)
		{
			return null; // the format changed
		}
	}

	private static void text(ByteBuffer b)
	{
		while (b.get() != 0)
		{
			// skip
		}
	}
}
