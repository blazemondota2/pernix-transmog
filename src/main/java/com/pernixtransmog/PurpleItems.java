package com.pernixtransmog;

import java.util.Arrays;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.ModelData;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.kit.KitType;

/** Shows a necklace of anguish or rupture and a Dizana's quiver in the purple of the armour. */
class PurpleItems
{
	private static final int CAPE = KitType.CAPE.getIndex(), AMULET = KitType.AMULET.getIndex();
	private static final Set<Integer> NECKLACES = Set.of(
		ItemID.ZENYTE_NECKLACE_ENCHANTED, ItemID.ZENYTE_NECKLACE_ORNAMENT, ItemID.BR_ANGUISH_NECKLACE,
		ItemID.NECKLACE_OF_RUPTURE);
	private static final Set<Integer> QUIVERS = Set.of(
		ItemID.DIZANAS_QUIVER_UNCHARGED, ItemID.DIZANAS_QUIVER_UNCHARGED_TROUVER,
		ItemID.DIZANAS_QUIVER_CHARGED, ItemID.DIZANAS_QUIVER_CHARGED_TROUVER,
		ItemID.DIZANAS_QUIVER_INFINITE, ItemID.DIZANAS_QUIVER_INFINITE_TROUVER,
		ItemID.SKILLCAPE_MAX_DIZANAS, ItemID.SKILLCAPE_MAX_DIZANAS_TROUVER);

	/** The models of the quiver and of the max cape with it, male and female, and above which height the cape's emblem is. */
	private static final int[][] MODELS = {{50822, 53120}, {51022, 53121}};
	private static final float[] EMBLEM = {-133, -129};

	private final Client client;
	private byte[] materials;
	private boolean materialsFemale;

	PurpleItems(Client client)
	{
		this.client = client;
	}

	/** Paints the faces from capeAt[0] up to capeAt[1], and the same for the amulet; null for what is not worn. */
	void paint(Model real, int[] outfit, int[] capeAt, int[] amuletAt, boolean female)
	{
		int[][] c = {real.getFaceColors1(), real.getFaceColors2(), real.getFaceColors3()};
		int cape = outfit[CAPE] - PlayerComposition.ITEM_OFFSET;
		if (capeAt != null && QUIVERS.contains(cape))
		{
			byte[] made = materials(capeAt[1] - capeAt[0], female);
			for (int f = capeAt[0]; made != null && f < capeAt[1]; f++)
			{
				for (int k = 0; k < 3; k++)
				{
					c[k][f] = c[k][f] < 0 ? c[k][f] : PernixColors.quiver(made[f - capeAt[0]], c[k][f]);
				}
			}
		}
		if (amuletAt != null && NECKLACES.contains(outfit[AMULET] - PlayerComposition.ITEM_OFFSET))
		{
			for (int f = amuletAt[0]; f < amuletAt[1]; f++)
			{
				for (int k = 0; k < 3; k++)
				{
					c[k][f] = c[k][f] < 0 ? c[k][f] : PernixColors.necklace(c[k][f]);
				}
			}
		}
	}

	/** What each face of the quiver is made of, or null while its model is not there or is another one. */
	private byte[] materials(int faces, boolean female)
	{
		if (materials != null && materials.length == faces && materialsFemale == female)
		{
			return materials;
		}
		for (int id : MODELS[female ? 1 : 0])
		{
			ModelData model = client.loadModelData(id);
			if (model == null || model.getFaceCount() != faces)
			{
				continue;
			}
			float[] y = model.getVerticesY();
			int[] a = model.getFaceIndices1(), b = model.getFaceIndices2(), c = model.getFaceIndices3();
			byte[] out = new byte[faces];
			for (int f = 0; f < faces; f++)
			{
				boolean emblem = id == MODELS[female ? 1 : 0][1] && (y[a[f]] + y[b[f]] + y[c[f]]) / 3 < EMBLEM[female ? 1 : 0];
				out[f] = PernixColors.quiverMaterial(model.getFaceColors()[f], emblem);
			}
			materialsFemale = female;
			return materials = out;
		}
		return null;
	}

	private OutfitLoader loader;
	private boolean loaderFemale;
	/** The outfit the parts were found for, and where they are; the colours to put back. */
	private int[] known, capeAt, amuletAt;
	private final TorsoController.Shared colors = new TorsoController.Shared();

	/** Paints the model the game itself draws of a player without Pernix. Call {@link #restore} after it is drawn. */
	void paint(Player p)
	{
		restore();
		PlayerComposition comp = p.getPlayerComposition();
		int[] eq = comp.getEquipmentIds();
		if (comp.getTransformedNpcId() != -1 || !QUIVERS.contains(eq[CAPE] - PlayerComposition.ITEM_OFFSET)
			&& !NECKLACES.contains(eq[AMULET] - PlayerComposition.ITEM_OFFSET))
		{
			return;
		}
		Model real = p.getModel();
		if (real == null || !Arrays.equals(known, eq) && !find(eq, comp.isFemale(), p.getAnimation() == -1 ? real.getFaceCount() : -1)
			|| real.getFaceCount() < amuletAt[1])
		{
			return;
		}
		colors.rememberColors(real);
		paint(real, eq, capeAt, amuletAt, comp.isFemale());
	}

	void restore()
	{
		colors.restoreColors();
	}

	/** The game joins the parts slot by slot. An action can put something else in the hands, so then the count says nothing. */
	private boolean find(int[] outfit, boolean female, int count)
	{
		if (loader == null || loaderFemale != female)
		{
			loader = new OutfitLoader(client, female);
			loaderFemale = female;
		}
		int[] sizes = loader.faces(outfit);
		if (sizes == null || count >= 0 && Arrays.stream(sizes).sum() != count)
		{
			return false; // still downloading
		}
		int cape = Arrays.stream(sizes, 0, CAPE).sum(), amulet = Arrays.stream(sizes, 0, AMULET).sum();
		capeAt = new int[]{cape, cape + sizes[CAPE]};
		amuletAt = new int[]{amulet, amulet + sizes[AMULET]};
		known = outfit.clone();
		return true;
	}
}
