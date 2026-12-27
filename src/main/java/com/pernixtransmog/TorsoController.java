package com.pernixtransmog;

import net.runelite.api.Animation;
import net.runelite.api.AnimationController;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.Player;
import net.runelite.api.RuneLiteObjectController;
import net.runelite.api.gameval.ItemID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Draws the armour on the local player.
 *
 * The ranger armour is rigged to an NPC skeleton, so player animations don't move it properly.
 * Instead, a copy of the default player body is animated with the player's current animation and
 * the armour follows its parts (see {@link ArmourRig}).
 */
class TorsoController extends RuneLiteObjectController
{
	private static final Logger log = LoggerFactory.getLogger(TorsoController.class);

	private final Client client;

	private Model armour;
	/** The same armour, but able to be see-through; only used while the player fades, as in some teleports. */
	private Model fading;
	/** How see-through the player is, 0 to 255. */
	private int fade;
	private float[] restX, restY, restZ;
	private Model body;
	/** Body part of each body face. */
	private int[] faceRegion;
	/** Which default kit each body face comes from. */
	private int[] faceKit;
	private ArmourRig rig;
	/** Armour piece of each armour face, and the original colours of hidden pieces. */
	private int[] facePiece;
	private int[] armourColors3;
	/** The armour's first two (or all three) corner colours, with the mask and with the own face. */
	private int[][][] colors;
	private boolean showHood = true, showBody = true, showLegs = true;
	/** Faces of the cape's straps that run under the armour; null until measured. */
	private int[] collar;
	/** Points of the worn cape in the player model, and how far each moves down and back to lie on the armour; null until measured. */
	private int[] capeVerts;
	private float[] capeMove;
	/** Points of the worn amulet in the player model, and how far each moves forward to lie on the armour. */
	private int[] amuletVerts;
	private float[] amuletMove;
	/** Above this height an amulet is only its straps. */
	private static final float STRAPS = -156;
	/** The most a loose part of an amulet measures from top to bottom if it is a gem. */
	private static final float GEM = 14;

	private AnimationController action;
	private AnimationController pose;
	private int actionId = -2;
	private int poseId = -2;

	/** Faces of the player model that belong to the default body, and the outfit they were found for. */
	private int[] bodyFaces;
	private int[] bodyFacesOutfit;
	private int bodyFacesCount;

	/** What all players shown in Pernix have in common. */
	static class Shared
	{
		private final Memory male = new Memory(), female = new Memory();
		/** The face colours of the player model we changed, and what they were. */
		private final int[][] changedColors = new int[3][], realColors = new int[3][];
		/** Room for how much nearer each point is drawn, see {@link #layersNearer}. */
		private float[] steps = {};
		private float[] far = {};
		/** The layer in which each point is used, or NO_LAYER, and the next point in the same place for another layer. */
		private byte[] usedIn = {};
		private int[] twin = {};
		/** The corners of the faces of the player model we changed, and what they were. */
		private final int[][] changedCorners = new int[3][], realCorners = {{}, {}, {}};

		/**
		 * Puts back the face colours of the player model. The game keeps the model of every outfit and uses it again,
		 * also for the same clothes without the armour or on someone else, so a face must not stay hidden afterwards.
		 */
		void restoreColors()
		{
			for (int i = 0; i < 3; i++)
			{
				if (changedCorners[i] != null)
				{
					System.arraycopy(realCorners[i], 0, changedCorners[i], 0, changedCorners[i].length);
					changedCorners[i] = null;
				}
				if (changedColors[i] != null)
				{
					System.arraycopy(realColors[i], 0, changedColors[i], 0, changedColors[i].length);
					changedColors[i] = null;
				}
			}
		}

		private void rememberCorners(int[][] now)
		{
			for (int i = 0; i < 3; i++)
			{
				realCorners[i] = keep(now[i], realCorners[i]);
				changedCorners[i] = now[i];
			}
		}

		private static int[] keep(int[] from, int[] to)
		{
			int[] out = to.length < from.length ? new int[from.length] : to;
			System.arraycopy(from, 0, out, 0, from.length);
			return out;
		}

		void rememberColors(Model real)
		{
			int[][] now = {real.getFaceColors1(), real.getFaceColors2(), real.getFaceColors3()};
			for (int i = 0; i < 3; i++)
			{
				if (realColors[i] == null || realColors[i].length < now[i].length)
				{
					realColors[i] = new int[now[i].length];
				}
				System.arraycopy(now[i], 0, realColors[i], 0, now[i].length);
				changedColors[i] = now[i];
			}
		}
	}

	private final Shared shared;
	private Player player;
	/** Whether the armour keeps the ranger's own colours, and whether the necklace and quiver are shown in purple. */
	boolean ranger, purple;
	private final PurpleItems purpleItems;

	TorsoController(Client client, Shared shared, boolean female)
	{
		this.client = client;
		purpleItems = new PurpleItems(client);
		this.shared = shared;
		Memory m = female ? shared.female : shared.male;
		knownRanges = m.ranges;
		knownPoses = m.poses;
		knownItems = m.items;
		knownCapes = m.capes;
		copies = m.copies;
		trusted = m.trusted;
		readAgain = m.readAgain;
		m.loader = m.loader == null ? new OutfitLoader(client, female) : m.loader;
		loader = m.loader;
	}

	/** Whether the game has downloaded all parts of these outfits. */
	static boolean downloaded(Client client, Shared shared, boolean female, int[]... outfits)
	{
		Memory m = female ? shared.female : shared.male;
		m.loader = m.loader == null ? new OutfitLoader(client, female) : m.loader;
		return downloaded(m.loader, outfits);
	}

	private static boolean downloaded(OutfitLoader loader, int[]... outfits)
	{
		for (int[] outfit : outfits)
		{
			int next;
			do
			{
				next = loader.next(outfit);
			}
			while (next == 0);
			if (next < 0)
			{
				return false;
			}
		}
		return true;
	}

	/** Longest time to prepare newcomers in one frame. */
	private static final long PREPARE = 1_000_000;

	/**
	 * Reads what someone wears, a little in each frame, before he is shown in Pernix; all at once would hold up the game.
	 * 1 if he can be shown, 0 if there is more to do, and -1 if the game is still downloading his clothes.
	 */
	static int prepare(Client client, Shared shared, net.runelite.api.PlayerComposition comp)
	{
		Memory m = comp.isFemale() ? shared.female : shared.male;
		m.loader = m.loader == null ? new OutfitLoader(client, comp.isFemale()) : m.loader;
		int[] outfit = comp.getEquipmentIds().clone();
		java.util.List<Integer> k = key(outfit);
		long start = System.nanoTime();
		while (!m.copies.containsKey(k))
		{
			int next = m.loader.next(outfit);
			if (next < 0)
			{
				return -1;
			}
			if (next > 0)
			{
				Model copy = m.loader.load(outfit);
				if (copy == null)
				{
					return -1;
				}
				m.copies.put(k, copy);
				return 0;
			}
			if (System.nanoTime() - start > PREPARE)
			{
				return 0;
			}
		}
		return 1;
	}

	/** Whether the body under the armour is not in the model the game shows, so the armour would be drawn over the real clothes. */
	boolean lost;
	private boolean headMissing;

	Player player()
	{
		return player;
	}

	/** Puts the armour on someone, who may be another one than before. */
	void wornBy(Player p)
	{
		if (p != player)
		{
			player = p;
			forget();
			bodyFaces = null; // look for the body again, and measure everything
			lost = held = false;
			ownKey = null;
		}
	}

	void setup(Model armour, Model fading, Model lined, int[] piece, int[] facePiece, boolean[] mask, boolean[] lining, Model body, int[] faceRegion, int[] faceKit, boolean female, int chin)
	{
		bodyColors3 = COLORS3.computeIfAbsent(female ? -2 - chin : chin, k ->
		{
			int[] unknown = new int[faceRegion.length];
			java.util.Arrays.fill(unknown, -2);
			return unknown;
		});
		this.mask = mask;
		this.lining = lining;
		this.faceKit = faceKit;
		this.facePiece = facePiece;
		ghostNeck = new boolean[facePiece.length];
		byte[] clear = armour.getFaceTransparencies();
		for (int f = 0; f < ghostNeck.length && clear != null; f++)
		{
			ghostNeck[f] = facePiece[f] == ArmourRig.HOOD && clear[f] != 0 && !mask[f];
		}
		armourColors3 = armour.getFaceColors3().clone();
		colors = new int[][][]{
			{armour.getFaceColors1().clone(), armour.getFaceColors2().clone()},
			{lined.getFaceColors1().clone(), lined.getFaceColors2().clone(), lined.getFaceColors3().clone()}};
		this.armour = armour;
		this.fading = fading;
		reserveBounds(fading, REACH);
		this.body = body;
		this.faceRegion = faceRegion;
		restX = armour.getVerticesX().clone();
		restY = armour.getVerticesY().clone();
		restZ = armour.getVerticesZ().clone();
		reserveBounds(armour, REACH);

		this.female = female;
		seatHead(female ? FEMALE_HEAD : MALE_HEAD); // on the hood in its original shape

		int[] region = new int[body.getVerticesCount()];
		java.util.Arrays.fill(region, -1);
		int[] f1 = body.getFaceIndices1(), f2 = body.getFaceIndices2(), f3 = body.getFaceIndices3();
		for (int f = 0; f < faceRegion.length; f++)
		{
			region[f1[f]] = region[f2[f]] = region[f3[f]] = faceRegion[f];
		}
		rig = new ArmourRig(body.getVerticesX(), body.getVerticesY(), body.getVerticesZ(), region, restX, restY, restZ, piece, female);
		float[][] rest = rig.rest();
		restX = rest[0];
		restY = rest[1];
		restZ = rest[2];
		linedNow = null;
		deepenHood(ownFace);
	}

	/** Which armour faces are the mask, and whether the player's own face shows instead of it. */
	private boolean[] mask;
	private boolean ownFace;
	private boolean female;
	/** The default body's own shading, by chin kit; kept while the client runs, like the game's models. */
	private static final java.util.Map<Integer, int[]> COLORS3 = new java.util.HashMap<>();
	private int[] bodyColors3;
	/** Which faces of the default head are seen in the hood's opening. */
	private boolean[] innerFace;
	/** The ranger's own see-through neck, part of the hood; it only looks right inside the Pernix body. */
	private boolean[] ghostNeck;
	/** Which faces of the default head are the neck. */
	private boolean[] neck;
	/** The part of it that no collar covers from behind; the game would paint the rest over the collar. Null: all. */
	private boolean[] bareNeck;
	/** Which faces of the default body are the shoulders right beside the neck. */
	private boolean[] shoulders;
	/** How far each point of the default head moves, at rest, to sit in the hood; null for other points. */
	private float[][] headMove;
	/** Where the head sits: a little inside the opening. The female head is smaller and further back. */
	private static final float[] MALE_HEAD = {0, 0, 2}, FEMALE_HEAD = {0, -3, -2.5f};

	/** Fits the default head and beard into the hood, so that nothing sticks through the cloth. */
	private void seatHead(float[] seat)
	{
		int n = body.getVerticesCount();
		float[] x = body.getVerticesX(), y = body.getVerticesY(), z = body.getVerticesZ();
		int[][] c = {body.getFaceIndices1(), body.getFaceIndices2(), body.getFaceIndices3()};
		boolean[] chin = new boolean[n];
		float[][] at = new float[n][];
		float lowest = -Float.MAX_VALUE;
		for (int f = 0; f < faceRegion.length; f++)
		{
			for (int k = 0; k < 3 && faceRegion[f] == ArmourRig.HEAD; k++)
			{
				int v = c[k][f];
				at[v] = new float[]{x[v] + seat[0], y[v] + seat[1], z[v] + seat[2]};
				if (faceKit[f] == 1)
				{
					chin[v] = true;
					lowest = Math.max(lowest, at[v][1]);
				}
			}
		}
		headMove = new float[n][];
		for (int v = 0; v < n; v++)
		{
			float[] p = at[v];
			if (p == null)
			{
				continue;
			}
			if (chin[v] && p[1] < -166)
			{
				p[0] = Math.max(-7.5f, Math.min(7.5f, p[0])); // no wider than the cheeks inside the opening
			}
			if (lowest > -158 && p[1] > -176 && p[1] <= -168.5f && Math.abs(p[0]) > 3.5f && p[2] < -5)
			{
				p[2] = Math.min(p[2], -13.5f); // a long beard comes out over the edge of the hood
			}
			if (chin[v] && p[1] > -168.5f)
			{
				float cloth = Float.MAX_VALUE;
				for (int dx = -2; dx <= 2; dx += 2)
				{
					for (int dy = -3; dy <= 3; dy += 3)
					{
						cloth = Math.min(cloth, clothFront(p[0] + dx, Math.min(p[1], -161) + dy));
					}
				}
				p[2] = Math.min(p[2], (cloth == Float.MAX_VALUE ? -15 : cloth) - 1.5f); // and lies on the cloth
			}
			headMove[v] = new float[]{p[0] - x[v], p[1] - y[v], p[2] - z[v]};
			if (!chin[v] && y[v] > -166)
			{
				headMove[v] = new float[3]; // the foot of the neck stays on the shoulders
			}
			else if (female)
			{
				headMove[v][1] += FemaleFit.HOOD_DOWN; // along with the hood
				headMove[v][2] += FemaleFit.HOOD_BACK;
			}
		}
		innerFace = new boolean[faceRegion.length];
		neck = new boolean[faceRegion.length];
		shoulders = new boolean[faceRegion.length];
		for (int f = 0; f < innerFace.length; f++)
		{
			shoulders[f] = faceRegion[f] == ArmourRig.TORSO;
			for (int k = 0; k < 3; k++)
			{
				shoulders[f] &= Math.abs(x[c[k][f]]) <= 16 && y[c[k][f]] < -138;
			}
			if (faceRegion[f] != ArmourRig.HEAD)
			{
				continue;
			}
			float wide = 0, top = 0, height = 0, depth = 0;
			for (int k = 0; k < 3; k++)
			{
				float[] p = at[c[k][f]];
				wide = Math.max(wide, Math.abs(p[0]));
				top = Math.min(top, p[1]);
				height += p[1] / 3;
				depth += p[2] / 3;
			}
			// the ears, neck and back of the head are inside the cloth
			innerFace[f] = faceKit[f] == 1 ? depth <= -4 : wide <= 9.5f && top >= -195 && depth <= -5 && height <= -168;
			neck[f] = faceKit[f] == 0 && !innerFace[f]
				&& Math.max(y[c[0][f]], Math.max(y[c[1][f]], y[c[2][f]])) > -170;
		}
	}

	/** Frontmost surface of the hood's cloth at a spot, at rest; MAX_VALUE if there is none. */
	private float clothFront(float x, float y)
	{
		int[] a = armour.getFaceIndices1(), b = armour.getFaceIndices2(), c = armour.getFaceIndices3();
		float best = Float.MAX_VALUE;
		for (int f = 0; f < facePiece.length; f++)
		{
			if (facePiece[f] == ArmourRig.HOOD && !mask[f] && !lining[f])
			{
				best = Math.min(best, hit(restX, restY, restZ, a[f], b[f], c[f], x, y));
			}
		}
		return best;
	}

	/** Which armour faces line the hood's opening. */
	private boolean[] lining;
	private Boolean linedNow;
	/** The mask reaches out of the hood, which shows from the side; so it sits this much deeper, and the lining behind it too. */
	private static final float MASK_BACK = 3;

	/** The lining is a flat wall just behind the mask; for a real head it goes back to make a hollow. */
	private void deepenHood(boolean deep)
	{
		if (linedNow != null && deep == linedNow)
		{
			return;
		}
		linedNow = deep;
		int[][] c = {armour.getFaceIndices1(), armour.getFaceIndices2(), armour.getFaceIndices3()};
		java.util.BitSet inside = new java.util.BitSet(), edge = new java.util.BitSet(), face = new java.util.BitSet();
		for (int f = 0; f < facePiece.length; f++)
		{
			for (int k = 0; k < 3; k++)
			{
				(mask[f] ? face : lining[f] ? inside : edge).set(c[k][f]);
			}
		}
		if (deep) // no mask then, and the cloth it is sewn to at the jaw stays
		{
			face.andNot(edge);
			face.andNot(inside);
		}
		for (int v = face.nextSetBit(0); v >= 0; v = face.nextSetBit(v + 1))
		{
			rig.setRest(v, restX[v], restY[v], restZ[v] + MASK_BACK); // all of it alike, to keep the ranger's face
		}
		inside.andNot(edge); // the outer corners are sewn to the hood
		for (int v = inside.nextSetBit(0); v >= 0; v = inside.nextSetBit(v + 1))
		{
			if (deep)
			{
				rig.setRest(v, restX[v] * 1.15f, restY[v] - (restY[v] < (female ? -185 + FemaleFit.HOOD_DOWN : -185) ? 1 : 0), restZ[v] + 14);
			}
			else
			{
				rig.setRest(v, restX[v], restY[v], restZ[v] + MASK_BACK);
			}
		}
	}

	/** The hood ends above the shoulders at the back, so show the neck there, as cloth. */
	private void coverNeck(Model real, boolean[] neck)
	{
		int[][] from = {body.getFaceColors1(), body.getFaceColors2(), body.getFaceColors3()};
		int[][] to = {real.getFaceColors1(), real.getFaceColors2(), real.getFaceColors3()};
		for (int f = 0; f < bodyFaces.length; f++)
		{
			for (int c = 0; c < 3 && neck[f] && bodyFaces[f] >= 0; c++)
			{
				int lit = from[c][f];
				to[c][bodyFaces[f]] = lit < 0 ? lit : PernixColors.skinCloth(lit, ranger);
			}
		}
	}

	/** The waist of the default legs is above this height. */
	private static final float WAIST = -95;

	/**
	 * Tops, the female ones most, end above the armour's belt. The game's own legs cover that, so show the
	 * waist of the default legs there as dark cloth, narrower further down so it goes inside the belt.
	 */
	private void fillWaist(Model real)
	{
		int[][] b = {body.getFaceIndices1(), body.getFaceIndices2(), body.getFaceIndices3()};
		int[][] r = {real.getFaceIndices1(), real.getFaceIndices2(), real.getFaceIndices3()};
		int[][] from = {body.getFaceColors1(), body.getFaceColors2(), body.getFaceColors3()};
		int[][] to = {real.getFaceColors1(), real.getFaceColors2(), real.getFaceColors3()};
		float[] x = body.getVerticesX(), y = body.getVerticesY(), z = body.getVerticesZ();
		java.util.BitSet done = new java.util.BitSet();
		for (int f = 0; f < bodyFaces.length; f++)
		{
			if (bodyFaces[f] < 0 || faceRegion[f] != ArmourRig.LEGS
				|| Math.max(y[b[0][f]], Math.max(y[b[1][f]], y[b[2][f]])) > WAIST)
			{
				continue;
			}
			for (int c = 0; c < 3; c++)
			{
				int lit = from[c][f];
				to[c][bodyFaces[f]] = lit < 0 ? lit : PernixColors.trouserCloth(lit, ranger);
				int v = b[c][f], rv = r[c][bodyFaces[f]];
				if (!done.get(rv))
				{
					done.set(rv);
					float in = -0.28f * Math.max(0, Math.min(1, (y[v] + 120) / 12));
					float[] d = rig.chestTurn(x[v] * in, 0, z[v] * in);
					real.getVerticesX()[rv] += d[0];
					real.getVerticesY()[rv] += d[1];
					real.getVerticesZ()[rv] += d[2];
				}
			}
		}
	}

	/** Moves the player's head to where it sits in the hood. */
	private void shiftHead(Model real)
	{
		int[][] b = {body.getFaceIndices1(), body.getFaceIndices2(), body.getFaceIndices3()};
		int[][] r = {real.getFaceIndices1(), real.getFaceIndices2(), real.getFaceIndices3()};
		java.util.BitSet done = new java.util.BitSet();
		for (int f = 0; f < bodyFaces.length; f++)
		{
			for (int c = 0; c < 3 && bodyFaces[f] >= 0 && faceRegion[f] == ArmourRig.HEAD; c++)
			{
				int v = r[c][bodyFaces[f]];
				if (!done.get(v))
				{
					done.set(v);
					float[] m = headMove[b[c][f]], d = rig.headTurn(m[0], m[1], m[2]);
					real.getVerticesX()[v] += d[0];
					real.getVerticesY()[v] += d[1];
					real.getVerticesZ()[v] += d[2];
				}
			}
		}
	}

	/** No armour point may be further than this from the player, on any axis. */
	private static final float REACH = 600;

	/**
	 * The game measures a model once and keeps that size, and drawing fails if a point is outside it.
	 * So measure again with two points at far corners, at least {@code reach} away and beyond every point.
	 */
	private static void reserveBounds(Model m, float reach)
	{
		float[] x = m.getVerticesX(), y = m.getVerticesY(), z = m.getVerticesZ();
		int n = m.getVerticesCount();
		if (n < 2)
		{
			return;
		}
		for (int i = 0; i < n; i++)
		{
			reach = Math.max(reach, Math.max(Math.abs(x[i]), Math.max(Math.abs(y[i]), Math.abs(z[i]))));
		}
		m.translate(0, 0, 0); // moves nothing, but makes the game forget the old size
		float[][] saved = {{x[0], y[0], z[0]}, {x[1], y[1], z[1]}};
		x[0] = z[0] = x[1] = z[1] = reach + 10;
		y[0] = -reach - 10;
		y[1] = reach + 10;
		m.calculateBoundsCylinder();
		for (int i = 0; i < 2; i++)
		{
			x[i] = saved[i][0];
			y[i] = saved[i][1];
			z[i] = saved[i][2];
		}
	}

	/** Whether every point is a real number inside the size on record. Drawing anything else stops the client. */
	static boolean safe(Model m)
	{
		float room = Math.min(m.getRadius(), m.getDiameter() - m.getRadius()) - 3; // the renderer rounds
		float[] x = m.getVerticesX(), y = m.getVerticesY(), z = m.getVerticesZ();
		for (int i = 0; i < m.getVerticesCount(); i++)
		{
			if (!(x[i] * x[i] + y[i] * y[i] + z[i] * z[i] < room * room)) // also catches NaN
			{
				return false;
			}
		}
		return true;
	}

	private static void clamp(float[] a)
	{
		for (int i = 0; i < a.length; i++)
		{
			a[i] = Math.max(-REACH, Math.min(REACH, a[i]));
		}
	}

	/** The default body in the player's current pose. */
	private Model poseBody(Player p)
	{
		action = sync(action, p.getAnimation(), actionId, p.getAnimationFrame());
		actionId = p.getAnimation();
		pose = sync(pose, p.getPoseAnimation(), poseId, p.getPoseAnimationFrame());
		poseId = p.getPoseAnimation();
		findHeld(p);
		return posed(body, p);
	}

	/** Whether the player's action waits: the game names one at once, but may hold it back until a hit arrives. It does not tell. */
	private boolean held;

	/** Sees by the body the game shows whether the action has started. It waits in its first frame, so only that one is looked at. */
	private void findHeld(Player p)
	{
		if (action == null || p.getAnimationFrame() != 0)
		{
			held = false;
			return;
		}
		boolean before = held;
		Model real = p.getModel();
		if (real != null && bodyFaces != null && bodyFacesCount == real.getFaceCount()
			&& java.util.Arrays.equals(p.getPlayerComposition().getEquipmentIds(), bodyFacesOutfit))
		{
			int[][] r = {real.getFaceIndices1(), real.getFaceIndices2(), real.getFaceIndices3()};
			int points = real.getVerticesCount();
			float[][] at = points(real).clone();
			for (int i = 0; i < 3; i++)
			{
				at[i] = java.util.Arrays.copyOf(at[i], points); // posing uses the same model again
			}
			float now = apart(posed(body, p), at, r);
			if (now > 0.1f)
			{
				held = !held;
				float then = Float.MAX_VALUE;
				int since = 0;
				// a start that looks like the stance is seen a moment late, so see how far it is
				for (int i = 0; i < (before && smoothed ? 8 : 1); i++)
				{
					if (before)
					{
						actionTime.at(i);
					}
					float off = apart(posed(body, p), at, r);
					if (off < then)
					{
						then = off;
						since = i;
					}
				}
				if (before)
				{
					actionTime.at(since);
				}
				if (then > now / 2)
				{
					held = before;
				}
			}
		}
		if (held)
		{
			actionTime.at(0);
		}
	}

	/** How far the body's points are from those the game shows, at most. */
	private float apart(Model posed, float[][] at, int[][] r)
	{
		int[][] b = {body.getFaceIndices1(), body.getFaceIndices2(), body.getFaceIndices3()};
		float[][] ours = points(posed);
		float most = 0;
		for (int f = 0; f < bodyFaces.length; f++)
		{
			for (int c = 0; c < 3 && bodyFaces[f] >= 0; c++)
			{
				for (int i = 0; i < 3; i++)
				{
					most = Math.max(most, Math.abs(ours[i][b[c][f]] - at[i][r[c][bodyFaces[f]]]));
				}
			}
		}
		return most;
	}

	/** A model in the player's current pose, see {@link #poseBody}. */
	private Model posed(Model m, Player p)
	{
		// like the game: the idle stance is not mixed into an action, only walking and running are
		Animation first = action == null || held ? null : action.getAnimation();
		Animation second = pose == null || first != null && poseId == p.getIdlePoseAnimation() ? null : pose.getAnimation();
		if (first == null && second == null)
		{
			return m;
		}
		return client.applyTransformations(m, first, first == null ? 0 : frame(first, action.getFrame(), passed(actionTime), SMOOTH),
			second, second == null ? 0 : frame(second, pose.getFrame(), passed(poseTime), SMOOTH | LOOP));
	}

	/** Set in the number of a frame, these ask the game for the pose between it and the next, as it does with animation smoothing. */
	private static final int SMOOTH = 0x80000000, LOOP = 0x40000000;

	private int passed(FrameTime t)
	{
		return smoothed ? t.passed - t.passed % every : 0;
	}

	private int frame(Animation a, int frame, int passed, int how)
	{
		return smoothed && !a.isMayaAnim() ? how | passed << 16 | frame : frame;
	}

	/** With animation smoothing, in every how many game cycles the pose changes; working it out takes time. */
	int every = 1;
	/** Whether the game smooths what the player does now. */
	private boolean smoothed;
	private final FrameTime actionTime = new FrameTime(false), poseTime = new FrameTime(true);

	/** For how many game cycles a frame of an animation has been shown; the game does not tell. */
	private static class FrameTime
	{
		/** Another pose goes on where the last one was; an action starts anew. */
		private final boolean goesOn;
		private int id = -2, frame, count, passed, looked = -10;
		/** Of the animation: how long each frame lasts (null if it has none), and how many frames it goes back at its end. */
		private int[] lengths;
		private int back;
		/** Whether the count is known: a frame was seen to start. */
		private boolean sure;

		FrameTime(boolean goesOn)
		{
			this.goesOn = goesOn;
		}

		void look(Client client, int nowId, int nowFrame)
		{
			int cycle = client.getGameCycle(), went = cycle - looked;
			looked = cycle;
			boolean same = nowId == id;
			if (went == 0 && same && nowFrame == frame)
			{
				return;
			}
			if (!same)
			{
				Animation a = nowId == -1 ? null : client.loadAnimation(nowId);
				lengths = a == null || a.isMayaAnim() ? null : a.getFrameLengths();
				back = a == null ? 0 : a.getFrameStep();
			}
			int was = frame;
			boolean known = went <= 1 && (same || goesOn && sure) && step(went) && frame == nowFrame;
			sure = known ? sure || was != nowFrame : same && nowFrame != was && went <= 1;
			if (!known && (!same || nowFrame != was))
			{
				count = 1;
			}
			id = nowId;
			frame = nowFrame;
			passed = lengths == null || frame < 0 || frame >= lengths.length ? 0 : Math.max(0, Math.min(count, lengths[frame]) - 1);
		}

		/** Its frame has been shown for so many game cycles; none if it has not started, and then it counts from the next one at the earliest. */
		void at(int cycles)
		{
			passed = cycles;
			count = cycles == 0 ? 0 : cycles + 1;
		}

		/** Goes on like the game does. */
		private boolean step(int cycles)
		{
			if (lengths == null || frame < 0)
			{
				return false;
			}
			if (frame >= lengths.length)
			{
				frame = count = 0; // the last pose had more frames
			}
			count += cycles;
			for (int i = 0; i < 1000 && count > lengths[frame]; i++)
			{
				count -= lengths[frame++];
				if (frame >= lengths.length)
				{
					frame -= back;
					if (back <= 0 || frame < 0)
					{
						frame = 0;
						count = goesOn ? 0 : count; // the start of a pose takes one cycle longer
					}
				}
			}
			return true;
		}
	}

	/** To be called at the end of every game cycle, to see when a frame starts. */
	void watchFrames()
	{
		Player p = player;
		if (p != null)
		{
			actionTime.look(client, p.getAnimation(), p.getAnimationFrame());
			poseTime.look(client, p.getPoseAnimation(), p.getPoseAnimationFrame());
		}
	}

	/** Finds out whether the game smooths the player's animation now, and how far it is into the frame. */
	private void readSmoothing(Player p)
	{
		java.util.function.IntPredicate filter = client.getAnimationInterpolationFilter();
		// like the game: during an action that one decides for both
		smoothed = filter != null && filter.test(p.getAnimation() != -1 ? p.getAnimation() : p.getPoseAnimation());
		if (smoothed)
		{
			watchFrames();
		}
	}

	/** Whether we know exactly which pose the game shows. */
	private boolean sureOfPose(Player p)
	{
		return !smoothed || (p.getAnimation() != -1 && !held ? actionTime.sure : poseTime.sure);
	}

	/** Body points in the player's current pose, as x, y and z arrays. */
	private float[][] pts;

	/**
	 * Reads the player's own model and takes the body's points straight from it, so the armour follows
	 * exactly what is drawn, whatever animates it. Points that are not in the player model (a part the
	 * player's own item replaces) come from posing a copy of the body instead.
	 */
	private Model readBody(Player p)
	{
		// posing the body reuses the game's scratch model, so do it before asking for the player's model
		Model posed = poseBody(p);
		int n = body.getVerticesCount();
		float[][] at = {java.util.Arrays.copyOf(posed.getVerticesX(), n), java.util.Arrays.copyOf(posed.getVerticesY(), n),
			java.util.Arrays.copyOf(posed.getVerticesZ(), n)};
		readRealPose(p);
		Model real = p.getModel();
		if (real == null)
		{
			pts = at;
			return null;
		}
		seeGlow(real);
		int[] outfit = p.getPlayerComposition().getEquipmentIds();
		if (bodyFaces == null || bodyFacesCount != real.getFaceCount() || !java.util.Arrays.equals(outfit, bodyFacesOutfit))
		{
			bodyFaces = findBodyFaces(real);
			if (bodyFaces == null || headMissing)
			{
				// the game keeps finished models by outfit. If it made this one while the real clothes were in place, between
				// frames, it goes on showing those; so let it make the model again
				tell(p.getPlayerComposition());
				readRealPose(p);
				Model again = p.getModel();
				if (again != null)
				{
					real = again;
					bodyFaces = findBodyFaces(real);
				}
			}
			lost = bodyFaces == null;
			forearmSkin = findForearmSkin(real, outfit[net.runelite.api.kit.KitType.HANDS.getIndex()]);
			bodyFacesOutfit = outfit.clone();
			bodyFacesCount = real.getFaceCount();
			fitted = false;
			amuletVerts = null;
			collar = null;
			capeVerts = null;
		}
		if (bodyFaces != null)
		{
			int[][] b = {body.getFaceIndices1(), body.getFaceIndices2(), body.getFaceIndices3()};
			int[][] r = {real.getFaceIndices1(), real.getFaceIndices2(), real.getFaceIndices3()};
			float[] x = real.getVerticesX(), y = real.getVerticesY(), z = real.getVerticesZ();
			boolean[] found = new boolean[n];
			float[] off = new float[3];
			int chest = 0;
			for (int f = 0; f < bodyFaces.length; f++)
			{
				for (int c = 0; c < 3 && bodyFaces[f] >= 0; c++)
				{
					int from = r[c][bodyFaces[f]], to = b[c][f];
					if (!found[to] && faceRegion[f] == ArmourRig.TORSO)
					{
						off[0] += x[from] - at[0][to];
						off[1] += y[from] - at[1][to];
						off[2] += z[from] - at[2][to];
						chest++;
					}
					found[to] = true;
					at[0][to] = x[from];
					at[1][to] = y[from];
					at[2][to] = z[from];
				}
			}
			// some teleports shrink the player towards the middle of all that is worn, which the copy doesn't have
			for (int v = 0; v < n && chest > 0; v++)
			{
				for (int i = 0; i < 3 && !found[v]; i++)
				{
					at[i][v] += off[i] / chest;
				}
			}
		}
		pts = at;
		fade = fadeOf(real);
		if (real.getFaceCount() == shownCount)
		{
			shiftLimbs(real);
		}
		return real;
	}

	/**
	 * Everything a pose follows from. An animation shows each pose for several frames, so while this stays the
	 * same the last result is used again; working it out for every player in a crowd would cost most of the frame rate.
	 */
	private int[] moment(Player p)
	{
		int[] eq = p.getPlayerComposition().getEquipmentIds();
		int parts = realParts == null ? 0 : realParts.length;
		int[] k = java.util.Arrays.copyOf(eq, eq.length + parts + 10);
		if (parts > 0)
		{
			System.arraycopy(realParts, 0, k, eq.length, parts);
		}
		int n = eq.length + parts;
		k[n] = p.getAnimation();
		k[n + 1] = p.getAnimationFrame();
		k[n + 2] = p.getPoseAnimation();
		k[n + 3] = p.getPoseAnimationFrame();
		k[n + 4] = p.getIdlePoseAnimation();
		k[n + 5] = purple ? 1 : 0;
		readSmoothing(p);
		k[n + 6] = smoothed ? 1 : 0;
		k[n + 7] = passed(actionTime);
		k[n + 8] = passed(poseTime);
		k[n + 9] = p.getAnimation() != -1 && p.getAnimationFrame() == 0 ? client.getGameCycle() : -1; // it may wait or start now
		return k;
	}

	/** After this many game cycles all is worked out again anyway, as parts may still have been downloading. */
	private static final int REFRESH = 50;
	/** The moment the body was last read in, and since which game cycle; null if it must be read again. */
	private int[] bodyMoment;
	private int bodySince;
	/** The same for the player's own model, and what it was before and after our changes. */
	private int[] ownMoment;
	private int ownSince, ownFaceCount, ownPoints;
	private float[][] before = {{}, {}, {}}, after = {{}, {}, {}};
	private int[][] afterColors = {{}, {}, {}};

	private boolean recent(int[] then, int since, int[] now)
	{
		return then != null && client.getGameCycle() - since < REFRESH && java.util.Arrays.equals(then, now);
	}

	/** Makes everything be worked out again in the next frame. */
	private void forget()
	{
		bodyMoment = ownMoment = null;
	}

	private static float[][] points(Model m)
	{
		return new float[][]{m.getVerticesX(), m.getVerticesY(), m.getVerticesZ()};
	}

	private static int[][] colors(Model m)
	{
		return new int[][]{m.getFaceColors1(), m.getFaceColors2(), m.getFaceColors3()};
	}

	private static float[] keep(float[] from, float[] to, int n)
	{
		float[] out = to.length < n ? new float[n] : to;
		System.arraycopy(from, 0, out, 0, n);
		return out;
	}

	/** Whether a model is the one we changed last, still as the game made it. */
	private boolean unchanged(Model real)
	{
		if (real.getFaceCount() != ownFaceCount || real.getVerticesCount() != ownPoints)
		{
			return false;
		}
		float[][] now = points(real);
		for (int i = 0; i < 3; i++)
		{
			if (!java.util.Arrays.equals(now[i], 0, ownPoints, before[i], 0, ownPoints))
			{
				return false;
			}
		}
		return true;
	}

	/**
	 * The player's own model without the default body under the armour. The body's points stay in the
	 * model, because the game places the gloves and weapon by them; only its faces are not drawn.
	 */
	Model playerWithoutBody(Player p)
	{
		shared.restoreColors(); // it may be asked for more than once a frame
		int[] moment = moment(p);
		boolean read = recent(bodyMoment, bodySince, moment);
		Model real = read ? p.getModel() : null;
		if (real != null)
		{
			seeGlow(real);
		}
		if (real != null && recent(ownMoment, ownSince, moment) && unchanged(real))
		{
			shared.rememberColors(real);
			float[][] to = points(real);
			int[][] paint = colors(real);
			for (int i = 0; i < 3; i++)
			{
				System.arraycopy(after[i], 0, to[i], 0, ownPoints);
				System.arraycopy(afterColors[i], 0, paint[i], 0, ownFaceCount);
			}
			reserveBounds(real, 0);
			return safe(real) ? real : null;
		}
		if (real == null || real.getFaceCount() != bodyFacesCount) // otherwise the armour has just read it
		{
			real = readBody(p);
			if (real == null)
			{
				return null;
			}
			rig.update(pts[0], pts[1], pts[2]);
		}
		ownMoment = null;
		boolean measured = false;
		boolean calm = p.getAnimation() == -1 && p.getPoseAnimation() == p.getIdlePoseAnimation();
		if (bodyFaces != null && (!fitted || (calm && !(amuletCalm && glovesCalm))))
		{
			fitted = measured = true;
			fitAmulet(p, calm);
			fitGloves(p, calm);
			real = p.getModel();
			if (real == null)
			{
				return null;
			}
		}
		if (collar == null && calm)
		{
			collar = findCollar(real);
		}
		ownFaceCount = real.getFaceCount();
		ownPoints = real.getVerticesCount();
		float[][] made = points(real);
		for (int i = 0; i < 3; i++)
		{
			before[i] = keep(made[i], before[i], ownPoints);
		}
		placeOwnItems(real);
		if (capeVerts == null && calm)
		{
			fitCape(real);
		}
		shared.rememberColors(real);
		if (purple)
		{
			if (shownFaces != null && real.getFaceCount() == shownCount)
			{
				purpleItems.paint(real, p.getPlayerComposition().getEquipmentIds(), shownFaces[0], shownFaces[1], female);
			}
		}
		if (collar != null)
		{
			for (int f : collar)
			{
				real.getFaceColors3()[f] = -2; // not drawn
			}
		}
		if (forearmSkin != null)
		{
			for (int f : forearmSkin)
			{
				real.getFaceColors3()[f] = -2; // not drawn
			}
		}
		if (bodyFaces != null)
		{
			int[] c3 = real.getFaceColors3();
			for (int i = 0; i < bodyFaces.length; i++)
			{
				if (bodyFaces[i] < 0)
				{
					continue;
				}
				if (c3[bodyFaces[i]] != -2)
				{
					bodyColors3[i] = c3[bodyFaces[i]];
				}
				c3[bodyFaces[i]] = ownFace && innerFace[i] ? bodyColors3[i] : -2; // -2: not drawn
			}
			if (showHood)
			{
				coverNeck(real, bareNeck == null ? neck : bareNeck);
			}
			else if (showBody)
			{
				coverNeck(real, shoulders); // or you could look down into the armour beside the neck
			}
			if (ownFace && showHood)
			{
				shiftHead(real);
			}
			if (showLegs && !showBody)
			{
				fillWaist(real);
			}
		}
		if (capeVerts != null)
		{
			float[] x = real.getVerticesX(), y = real.getVerticesY(), z = real.getVerticesZ();
			for (int i = 0; i < capeVerts.length; i++)
			{
				int v = capeVerts[i];
				float[] d = rig.chestTurn(0, capeMove[2 * i], capeMove[2 * i + 1]);
				x[v] += d[0];
				y[v] += d[1];
				z[v] += d[2];
			}
		}
		if (amuletVerts != null)
		{
			float[] back = rig.chestBack();
			float[] x = real.getVerticesX(), y = real.getVerticesY(), z = real.getVerticesZ();
			for (int i = 0; i < amuletVerts.length; i++)
			{
				int v = amuletVerts[i];
				if (v < 0)
				{
					continue;
				}
				x[v] += back[0] * amuletMove[i];
				y[v] += back[1] * amuletMove[i];
				z[v] += back[2] * amuletMove[i];
			}
		}
		moveTextures(real);
		int[][] paint = colors(real);
		for (int i = 0; i < 3; i++)
		{
			after[i] = keep(made[i], after[i], ownPoints);
			afterColors[i] = afterColors[i].length < ownFaceCount ? new int[ownFaceCount] : afterColors[i];
			System.arraycopy(paint[i], 0, afterColors[i], 0, ownFaceCount);
		}
		ownMoment = moment;
		ownSince = client.getGameCycle();
		if (measured)
		{
			forget(); // the gloves decide where the sleeves end
		}
		reserveBounds(real, 0);
		return safe(real) ? real : null; // never hand over a model that would not fit: drawing it stops the client
	}

	/**
	 * A texture lies on a face by three points, which need not be corners of any face. Those must move along
	 * with the faces, or the texture slides over them.
	 */
	private void moveTextures(Model m)
	{
		short[] textures = m.getFaceTextures();
		byte[] by = m.getTextureFaces();
		if (textures == null || by == null)
		{
			return;
		}
		int[][] ends = textureEnds(m), corner = corners(m);
		int[] c3 = m.getFaceColors3();
		float[][] at = points(m);
		float[][] moved = new float[ends[0].length][4];
		java.util.BitSet drawn = new java.util.BitSet();
		for (int f = 0; f < m.getFaceCount(); f++)
		{
			for (int c = 0; c < 3 && c3[f] != -2; c++)
			{
				int v = corner[c][f];
				drawn.set(v);
				if (textures[f] != -1 && by[f] != -1)
				{
					float[] sum = moved[by[f] & 0xFF];
					sum[3]++;
					for (int i = 0; i < 3; i++)
					{
						sum[i] += at[i][v] - before[i][v];
					}
				}
			}
		}
		for (int t = 0; t < moved.length; t++)
		{
			for (int e = 0; e < 3 && moved[t][3] > 0; e++)
			{
				int v = ends[e][t];
				for (int i = 0; i < 3 && !drawn.get(v); i++)
				{
					at[i][v] = before[i][v] + moved[t][i] / moved[t][3];
				}
			}
		}
	}

	private static int[][] textureEnds(Model m)
	{
		return new int[][]{m.getTexIndices1(), m.getTexIndices2(), m.getTexIndices3()};
	}

	/** How see-through the default body is now; the armour covers it, so it must fade the same. */
	private int fadeOf(Model real)
	{
		byte[] t = real.getFaceTransparencies();
		int sum = 0, n = 0;
		for (int i = 0; t != null && bodyFaces != null && i < bodyFaces.length; i++)
		{
			if (bodyFaces[i] >= 0)
			{
				sum += t[bodyFaces[i]] & 0xFF;
				n++;
			}
		}
		return n == 0 ? 0 : sum / n;
	}

	private static void copy(float[] from, float[] to)
	{
		System.arraycopy(from, 0, to, 0, Math.min(from.length, to.length));
	}

	/** The armour in its current pose, as see-through as the player. */
	private Model faded()
	{
		byte[] t = fading.getFaceTransparencies();
		if (t == null)
		{
			return armour;
		}
		copy(armour.getVerticesX(), fading.getVerticesX());
		copy(armour.getVerticesY(), fading.getVerticesY());
		copy(armour.getVerticesZ(), fading.getVerticesZ());
		System.arraycopy(armour.getFaceColors3(), 0, fading.getFaceColors3(), 0, armour.getFaceCount());
		java.util.Arrays.fill(t, (byte) fade);
		fading.setSceneId(0);
		return safe(fading) ? fading : null;
	}

	/** Which optional armour pieces are drawn; the others are the player's own items. */
	void show(boolean hood, boolean body, boolean legs, boolean ownFace)
	{
		if (hood == showHood && body == showBody && legs == showLegs && ownFace == this.ownFace)
		{
			return;
		}
		around = null;
		forget();
		showHood = hood;
		showBody = body;
		showLegs = legs;
		this.ownFace = ownFace;
		deepenHood(ownFace);
		amuletItem = -1; // the hood changes what the amulet lies on
		int[] c3 = armour.getFaceColors3();
		for (int f = 0; f < facePiece.length; f++)
		{
			boolean on = facePiece[f] == ArmourRig.HOOD ? hood : facePiece[f] == ArmourRig.ROBE ? legs : body;
			c3[f] = !on || armourColors3[f] == -2 || ownFace && mask[f] || !body && ghostNeck[f] ? -2 : ownFace ? colors[1][2][f] : armourColors3[f];
			armour.getFaceColors1()[f] = fading.getFaceColors1()[f] = colors[ownFace ? 1 : 0][0][f];
			armour.getFaceColors2()[f] = fading.getFaceColors2()[f] = colors[ownFace ? 1 : 0][1][f];
		}
		bodyFaces = null;
	}

	/**
	 * Points of the item worn in a slot, as {x, y, z, index}, in the player's current pose. The game joins
	 * the outfit's models in slot order, so leaving out the slots before it shows where the item starts.
	 */
	private float[][] itemPoints(Player p, int slot)
	{
		net.runelite.api.PlayerComposition comp = p.getPlayerComposition();
		int[] eq = comp.getEquipmentIds();
		int[] saved = eq.clone();
		if (saved[slot] < net.runelite.api.PlayerComposition.ITEM_OFFSET)
		{
			return null;
		}
		int all = faces(p), from, after;
		int[] known = knownItems.get(key(saved, slot, all));
		int[] sizes = known == null ? sizes(saved, all) : null;
		if (sizes != null)
		{
			from = all;
			for (int i = 0; i < slot; i++)
			{
				from -= sizes[i];
			}
			known = new int[]{from, from - sizes[slot]};
		}
		if (known == null)
		{
			try
			{
				java.util.Arrays.fill(eq, 0, slot, 0);
				comp.setHash();
				from = faces(p);
				eq[slot] = 0;
				comp.setHash();
				after = faces(p);
			}
			finally
			{
				System.arraycopy(saved, 0, eq, 0, eq.length);
				comp.setHash();
			}
			known = new int[]{from, after};
		}
		knownItems.put(key(saved, slot, all), known);
		from = known[0];
		after = known[1];
		Model m = p.getModel();
		if (m == null || from < 0 || after < 0 || after >= from || from > all || m.getFaceCount() != all)
		{
			return null;
		}
		// in the order of the item's own faces, which stays the same whatever else is worn
		java.util.Set<Integer> verts = new java.util.LinkedHashSet<>();
		int[] f1 = m.getFaceIndices1(), f2 = m.getFaceIndices2(), f3 = m.getFaceIndices3();
		for (int f = all - from; f < all - after; f++)
		{
			verts.add(f1[f]);
			verts.add(f2[f]);
			verts.add(f3[f]);
		}
		float[][] out = new float[verts.size()][];
		int i = 0;
		for (int v : verts)
		{
			out[i++] = new float[]{m.getVerticesX()[v], m.getVerticesY()[v], m.getVerticesZ()[v], v};
		}
		return out;
	}

	/** Slots holding the player's own items (or bare hands and feet), which stay visible. */
	private static final int[] OWN = {
		net.runelite.api.kit.KitType.CAPE.getIndex(), net.runelite.api.kit.KitType.AMULET.getIndex(),
		net.runelite.api.kit.KitType.WEAPON.getIndex(), net.runelite.api.kit.KitType.SHIELD.getIndex(),
		net.runelite.api.kit.KitType.HANDS.getIndex(), net.runelite.api.kit.KitType.BOOTS.getIndex()};
	private static final int OWN_HANDS = 4, OWN_BOOTS = 5;
	/** The replaced slots and what is really worn in them. */
	private int[] realSlots, realParts;
	/** First and last face of each own item, in the shown and in the real outfit, and what they were found for. */
	private int[][] shownFaces;
	private int[] ownKey;
	private int shownCount;
	/** For hands and boots: which side each corner is on. */
	private final int[][] ownSide = new int[OWN.length][];
	/** Positions of the own items' face corners in the real outfit's pose; null if unknown. */
	private float[][] ownAt = new float[OWN.length][];

	/** Where the own items are in the shown and in the real outfit's model. */
	private static class Ranges
	{
		int[][] shown, real;
		int realCount = -2;
	}

	/**
	 * What was read from the outfits, to not read it again. Changing the outfit makes the game forget the
	 * model it made for the one before, and making a model again takes milliseconds, so doing that every
	 * frame would cost most of the frame rate.
	 */
	private static class Memory
	{
		private final java.util.Map<java.util.List<Integer>, Ranges> ranges = recent(128);
		private final java.util.Map<java.util.List<Integer>, float[][]> poses = recent(800);
		private final java.util.Map<java.util.List<Integer>, int[]> items = recent(128);
		private final java.util.Map<java.util.List<Integer>, float[]> capes = recent(64);
		private final java.util.Map<java.util.List<Integer>, Model> copies = recent(100);
		private OutfitLoader loader;
		private final java.util.Map<java.util.List<Integer>, Integer> trusted = recent(2000), readAgain = recent(128);
	}

	private final java.util.Map<java.util.List<Integer>, Ranges> knownRanges;
	private final java.util.Map<java.util.List<Integer>, float[][]> knownPoses;
	private final java.util.Map<java.util.List<Integer>, int[]> knownItems;
	/** Our own copies of the real outfit, posed without the game. */
	private final java.util.Map<java.util.List<Integer>, Model> copies;
	/** Per animation, in how many poses our copy was the same as the game's model, or -1 if it once was not. */
	private final java.util.Map<java.util.List<Integer>, Integer> trusted;
	/** Per animation, how often the two differed while the game smoothed it, and how often that may be only the timing. */
	private final java.util.Map<java.util.List<Integer>, Integer> doubts = recent(200);
	private static final int MOST_DOUBTS = 4;
	/** In how many poses it must be the same before the game is no longer asked, and what counts as the same. */
	private static final int ENOUGH = 2;
	private static final float SAME = 0.05f;
	/**
	 * Per outfit, the game cycle in which everything is read once more, as parts of new clothes may still
	 * have been downloading; -1 if that is done or not needed.
	 */
	private final java.util.Map<java.util.List<Integer>, Integer> readAgain;
	private final OutfitLoader loader;

	private static <V> java.util.Map<java.util.List<Integer>, V> recent(int most)
	{
		return new java.util.LinkedHashMap<java.util.List<Integer>, V>(16, 0.75f, true)
		{
			@Override
			protected boolean removeEldestEntry(java.util.Map.Entry<java.util.List<Integer>, V> eldest)
			{
				return size() > most;
			}
		};
	}

	private static java.util.List<Integer> key(int[] outfit, int... more)
	{
		java.util.List<Integer> k = new java.util.ArrayList<>(outfit.length + more.length);
		for (int v : outfit)
		{
			k.add(v);
		}
		for (int v : more)
		{
			k.add(v);
		}
		return k;
	}

	/**
	 * For others: takes our own copy of an outfit as right, without comparing it with the game's. For that the
	 * game must make several models of each outfit, which stops it for a moment when a crowd comes into view.
	 */
	boolean quick;

	/** What the player really wears in the replaced slots. */
	void realOutfit(int[] slots, int[] parts)
	{
		realSlots = slots;
		realParts = parts;
	}

	private static boolean startsWith(java.util.List<Integer> all, java.util.List<Integer> first)
	{
		return all.size() >= first.size() && all.subList(0, first.size()).equals(first);
	}

	/**
	 * The game bends a pose around points worked out from everything worn, so with a plain body in place of
	 * the real armour the feet and hands end up slightly elsewhere. This reads where the player's own items
	 * are with the real outfit on, in the same frame.
	 */
	private void readRealPose(Player p)
	{
		ownAt = new float[OWN.length][];
		if (realSlots == null || realParts == null)
		{
			return;
		}
		net.runelite.api.PlayerComposition comp = p.getPlayerComposition();
		int[] eq = comp.getEquipmentIds(), shown = eq.clone();
		int[] outfit = java.util.Arrays.copyOf(shown, shown.length + realParts.length);
		System.arraycopy(realParts, 0, outfit, shown.length, realParts.length);
		boolean changed = !java.util.Arrays.equals(outfit, ownKey);
		ownKey = outfit;
		java.util.List<Integer> clothes = key(outfit);
		int again = readAgain.computeIfAbsent(clothes, k -> client.getGameCycle() + 100);
		if (again >= 0 && client.getGameCycle() >= again)
		{
			readAgain.put(clothes, -1);
			// only this outfit: to read those of everyone again at once would hold up the game
			knownRanges.keySet().removeIf(k -> startsWith(k, clothes));
			knownPoses.keySet().removeIf(k -> startsWith(k, clothes));
			if (!quick)
			{
				trusted.keySet().removeIf(k -> startsWith(k, clothes));
				java.util.List<Integer> worn = key(shown);
				knownItems.keySet().removeIf(k -> startsWith(k, worn));
				copies.remove(key(real(shown)));
			}
		}
		int count = faces(p);
		if (!quick && !knownRanges.containsKey(rangesKey(outfit, count)))
		{
			tell(comp); // something else may have made the game draw another outfit
			count = faces(p);
		}
		if (changed || count != shownCount)
		{
			java.util.Arrays.fill(ownSide, null);
		}
		shownCount = count;
		java.util.List<Integer> pose = key(outfit, shownCount, p.getAnimation(), p.getAnimationFrame(),
			p.getPoseAnimation(), p.getPoseAnimationFrame(), p.getIdlePoseAnimation(), smoothed ? 1 : 0, passed(actionTime), passed(poseTime), held ? 1 : 0);
		Ranges r = knownRanges.get(rangesKey(outfit, shownCount));
		float[][] known = r == null ? null : knownPoses.get(pose);
		if (known != null)
		{
			shownFaces = r.shown;
			ownAt = known;
			return;
		}
		int[] real = real(shown), inHands = shown.clone();
		hold(inHands);
		if (downloading(clothes, shown, real, inHands))
		{
			// taking parts off to see where each one is would hold up the game, and all changes again soon. While
			// it downloads what an action puts in the hands, the game draws the model before, which must not be read
			shownFaces = null;
			return;
		}
		if (r == null)
		{
			r = new Ranges();
			int[] sizes = sizes(shown, count), realSizes = sizes(real, -1);
			r.shown = sizes == null ? ownFaces(p) : ownFaces(shown, sizes);
			if (realSizes != null)
			{
				r.real = ownFaces(real, realSizes);
				r.realCount = java.util.Arrays.stream(realSizes).sum(); // compared with the game's model below
			}
			if (sizes != null && realSizes != null)
			{
				readAgain.put(clothes, -1); // everything is downloaded
			}
			knownRanges.put(rangesKey(outfit, shownCount), r);
		}
		shownFaces = r.shown;
		java.util.List<Integer> moves = key(outfit, shownCount, p.getAnimation(), p.getPoseAnimation(), p.getIdlePoseAnimation(), held ? 1 : 0);
		int trust = trusted.getOrDefault(moves, 0);
		float[][] copied = trust < 0 || r.real == null ? null : fromCopy(p, r);
		boolean sure = sureOfPose(p); // otherwise the two may differ only by a moment
		if (copied != null && (quick || trust >= ENOUGH || !sure))
		{
			ownAt = copied;
			return;
		}
		try
		{
			for (int i = 0; i < realSlots.length; i++)
			{
				eq[realSlots[i]] = realParts[i];
			}
			tell(comp);
			if (faces(p) != r.realCount && faces(p) == shownCount)
			{
				// in some attacks that put something else in the hands, the game goes on giving the model shown
				copied = r.real == null ? null : fromCopy(p, r);
				ownAt = copied == null ? ownAt : copied;
				trusted.put(moves, ENOUGH); // asking again each time would only make the game build models
				return;
			}
			if (faces(p) != r.realCount)
			{
				r.realCount = faces(p);
				r.real = ownFaces(p);
				copied = null; // made with the old places
			}
			Model m = p.getModel();
			for (int i = 0; m != null && i < OWN.length; i++)
			{
				int[] a = r.shown[i], b = r.real[i];
				if (a != null && b != null && a[1] - a[0] == b[1] - b[0])
				{
					ownAt[i] = corners(m, b);
				}
			}
			if (m != null)
			{
				boolean same = copied != null && same(copied, ownAt);
				// with smoothing the game can now and then be a moment further than we think
				boolean mistimed = copied != null && !same && smoothed && doubts.merge(moves, 1, Integer::sum) <= MOST_DOUBTS;
				if (same)
				{
					doubts.remove(moves); // only some in a row mean that the copy is wrong
				}
				if (sure && !mistimed)
				{
					knownPoses.put(pose, ownAt);
				}
				if (copied != null && !mistimed)
				{
					trusted.put(moves, same ? trust + 1 : -1);
					if (!same)
					{
						log.debug("own copy of the outfit differs in animation {}, pose {}", p.getAnimation(), p.getPoseAnimation());
					}
				}
			}
		}
		finally
		{
			System.arraycopy(shown, 0, eq, 0, eq.length);
			comp.setHash();
		}
	}

	/**
	 * Tells the game to draw the outfit that is in place now. It keeps the model of an outfit under a number,
	 * and if something else told it in between, it can have made the model of one outfit under the number of
	 * another. So first let it forget what it has under the number it uses now.
	 */
	static void tell(net.runelite.api.PlayerComposition comp)
	{
		int[] eq = comp.getEquipmentIds(), parts = eq.clone();
		java.util.Arrays.fill(eq, 0);
		comp.setHash();
		System.arraycopy(parts, 0, eq, 0, eq.length);
		comp.setHash();
	}

	/** Since when parts of an outfit were being downloaded; after a while they are taken as they are. */
	private java.util.List<Integer> pending;
	private int pendingSince;

	private boolean downloading(java.util.List<Integer> clothes, int[]... outfits)
	{
		if (downloaded(loader, outfits))
		{
			pending = null;
			return false;
		}
		if (!clothes.equals(pending))
		{
			pending = clothes;
			pendingSince = client.getGameCycle();
		}
		return client.getGameCycle() - pendingSince < 250;
	}

	/** The outfit with what is really worn in the replaced slots. */
	private int[] real(int[] outfit)
	{
		int[] real = outfit.clone();
		for (int i = 0; i < realSlots.length; i++)
		{
			real[realSlots[i]] = realParts[i];
		}
		return real;
	}

	/** Where the own items are in the real outfit's pose, read from our own copy of it; null if there is none. */
	private float[][] fromCopy(Player p, Ranges r)
	{
		int[] real = real(p.getPlayerComposition().getEquipmentIds());
		hold(real);
		java.util.List<Integer> k = key(real);
		Model copy = copies.get(k);
		if (copy == null)
		{
			copy = loader.load(real);
			if (copy == null)
			{
				return null;
			}
			copies.put(k, copy);
		}
		Model m = posed(copy, p);
		float[][] at = new float[OWN.length][];
		for (int i = 0; i < OWN.length; i++)
		{
			int[] a = r.shown[i], b = r.real[i];
			if (a != null && b != null && a[1] - a[0] == b[1] - b[0])
			{
				if (b[0] < 0 || b[1] > m.getFaceCount())
				{
					return null;
				}
				at[i] = corners(m, b);
			}
		}
		return at;
	}

	/**
	 * How many faces the part in each slot has in the player's model, read from the game's files, which is much
	 * quicker than taking parts off to see. Null if that is not possible, or if they are not count in all (-1: any).
	 */
	private int[] sizes(int[] outfit, int count)
	{
		int[] parts = outfit.clone();
		hold(parts);
		int[] sizes = loader.faces(parts);
		return sizes == null || count >= 0 && java.util.Arrays.stream(sizes).sum() != count ? null : sizes;
	}

	/** What the player has on and in the hands: what an action puts there can have as many faces as the player's own. */
	private java.util.List<Integer> rangesKey(int[] outfit, int count)
	{
		Animation a = action == null || held ? null : action.getAnimation();
		return key(outfit, count, a == null ? -1 : a.getLeftHandItem(), a == null ? -1 : a.getRightHandItem());
	}

	/** Some actions put something else in the hands. */
	private void hold(int[] outfit)
	{
		if (action != null && !held)
		{
			int weapon = net.runelite.api.kit.KitType.WEAPON.getIndex(), shield = net.runelite.api.kit.KitType.SHIELD.getIndex();
			outfit[shield] = held(action.getAnimation().getLeftHandItem(), outfit[shield]);
			outfit[weapon] = held(action.getAnimation().getRightHandItem(), outfit[weapon]);
		}
	}

	/** {@link #ownFaces(Player)} from the number of faces in each slot. */
	private int[][] ownFaces(int[] outfit, int[] sizes)
	{
		int[] held = new int[outfit.length];
		java.util.Arrays.fill(held, -1);
		hold(held); // what an action puts in a hand is not the player's own item, even if it looks the same
		int[][] out = new int[OWN.length][];
		for (int i = 0; i < OWN.length; i++)
		{
			int slot = OWN[i], from = 0;
			for (int s = 0; s < slot; s++)
			{
				from += sizes[s];
			}
			if (outfit[slot] >= net.runelite.api.PlayerComposition.KIT_OFFSET && held[slot] == -1 && sizes[slot] > 0)
			{
				out[i] = new int[]{from, from + sizes[slot]};
			}
		}
		return out;
	}

	/** What an action puts in a hand: -1 leaves it alone, below that empties it, else an item. */
	private static int held(int item, int worn)
	{
		return item == -1 ? worn : item < 0 ? 0 : net.runelite.api.PlayerComposition.ITEM_OFFSET + item;
	}

	private static boolean same(float[][] a, float[][] b)
	{
		for (int i = 0; i < a.length; i++)
		{
			if ((a[i] == null) != (b[i] == null) || a[i] != null && a[i].length != b[i].length)
			{
				return false;
			}
			for (int j = 0; a[i] != null && j < a[i].length; j++)
			{
				if (!(Math.abs(a[i][j] - b[i][j]) <= SAME))
				{
					return false;
				}
			}
		}
		return true;
	}

	/** First and last (exclusive) face of each own item in the current outfit; the game joins items in slot order. */
	private static int[][] ownFaces(Player p)
	{
		net.runelite.api.PlayerComposition comp = p.getPlayerComposition();
		int[] eq = comp.getEquipmentIds(), saved = eq.clone();
		int all = faces(p);
		int[][] out = new int[OWN.length][];
		int weapon = net.runelite.api.kit.KitType.WEAPON.getIndex(), shield = net.runelite.api.kit.KitType.SHIELD.getIndex();
		try
		{
			for (int i = 0; i < OWN.length; i++)
			{
				if (saved[OWN[i]] < net.runelite.api.PlayerComposition.KIT_OFFSET)
				{
					continue;
				}
				System.arraycopy(saved, 0, eq, 0, eq.length);
				java.util.Arrays.fill(eq, 0, OWN[i], 0);
				comp.setHash();
				int from = faces(p);
				eq[OWN[i]] = 0;
				comp.setHash();
				int after = Math.max(0, faces(p));
				// some actions put a weapon or shield in the hands whatever is in the slots; it comes before the later items
				int held = 0;
				if (OWN[i] > weapon)
				{
					java.util.Arrays.fill(eq, 0);
					if (OWN[i] < shield)
					{
						eq[shield] = saved[shield];
					}
					comp.setHash();
					held = Math.max(0, faces(p));
				}
				if (from > after && from <= all)
				{
					out[i] = new int[]{all - from + held, all - after + held};
				}
			}
		}
		finally
		{
			System.arraycopy(saved, 0, eq, 0, eq.length);
			comp.setHash();
		}
		return out;
	}

	private static float[] corners(Model m, int[] range)
	{
		int[][] f = {m.getFaceIndices1(), m.getFaceIndices2(), m.getFaceIndices3()};
		float[] x = m.getVerticesX(), y = m.getVerticesY(), z = m.getVerticesZ();
		float[] out = new float[(range[1] - range[0]) * 9];
		for (int i = range[0], n = 0; i < range[1]; i++)
		{
			for (int c = 0; c < 3; c++)
			{
				int v = f[c][i];
				out[n++] = x[v];
				out[n++] = y[v];
				out[n++] = z[v];
			}
		}
		return out;
	}

	/** Works out how far the real pose moves the feet and hands, and moves the armour's limbs with them. */
	private void shiftLimbs(Model shown)
	{
		float[][][] d = new float[2][2][3];
		rig.shiftLimbs(d[0], d[1]);
		rig.update(pts[0], pts[1], pts[2]);
		for (int k = 0; k < 2; k++)
		{
			int i = k == 0 ? OWN_BOOTS : OWN_HANDS;
			if (ownAt[i] == null)
			{
				continue;
			}
			float[] at = corners(shown, shownFaces[i]);
			if (ownSide[i] == null)
			{
				ownSide[i] = new int[at.length / 3];
				for (int c = 0; c < ownSide[i].length; c++)
				{
					ownSide[i][c] = rig.side(k == 0, at[c * 3], at[c * 3 + 1], at[c * 3 + 2]);
				}
			}
			int[] n = new int[2];
			for (int c = 0; c < ownSide[i].length; c++)
			{
				int s = ownSide[i][c];
				n[s]++;
				for (int a = 0; a < 3; a++)
				{
					d[k][s][a] += ownAt[i][c * 3 + a] - at[c * 3 + a];
				}
			}
			for (int s = 0; s < 2; s++)
			{
				for (int a = 0; a < 3; a++)
				{
					d[k][s][a] = n[s] == 0 ? 0 : Math.max(-15, Math.min(15, d[k][s][a] / n[s]));
				}
			}
		}
		rig.shiftLimbs(d[0], d[1]);
	}

	/** Puts the player's own items where they are with the real outfit on. */
	private void placeOwnItems(Model shown)
	{
		int[][] f = {shown.getFaceIndices1(), shown.getFaceIndices2(), shown.getFaceIndices3()};
		float[] x = shown.getVerticesX(), y = shown.getVerticesY(), z = shown.getVerticesZ();
		for (int i = 0; i < OWN.length; i++)
		{
			if (ownAt[i] == null || shown.getFaceCount() != shownCount)
			{
				continue;
			}
			for (int t = shownFaces[i][0], n = 0; t < shownFaces[i][1]; t++)
			{
				for (int c = 0; c < 3; c++)
				{
					int v = f[c][t];
					x[v] = ownAt[i][n++];
					y[v] = ownAt[i][n++];
					z[v] = ownAt[i][n++];
				}
			}
		}
	}

	/**
	 * A strap around the chest runs under the armour, so it must not come through; the game paints what hangs over
	 * it in a higher layer. The collar stays, but its ends in front are inside the hood.
	 */
	private int[] findCollar(Model shown)
	{
		int[] cape = shownFaces == null || shown.getFaceCount() != shownCount ? null : shownFaces[0];
		if (cape == null)
		{
			return new int[0];
		}
		float[] at = corners(shown, cape);
		int[] found = new int[cape[1] - cape[0]];
		byte[] layers = shown.getFaceRenderPriorities();
		boolean over = layers == null; // the inside of a cape is in layer 0 and goes with the rest
		for (int f = cape[0]; f < cape[1] && !over; f++)
		{
			over = layers[f] >= OVER;
		}
		int n = 0;
		for (int f = 0; f < found.length; f++)
		{
			float[] mid = new float[3];
			for (int c = 0; c < 9; c++)
			{
				mid[c % 3] += at[f * 9 + c] / 3;
			}
			float[] q = rig.chestToRest(mid[0], mid[1], mid[2]);
			boolean neck = q[1] < (female ? COLLAR_BOTTOM + FemaleFit.ARM_DOWN : COLLAR_BOTTOM);
			int layer = layers == null ? 0 : layers[cape[0] + f];
			boolean under = layer < OVER && (layer > 0 || !over);
			boolean tucked = showHood && neck && under && q[2] < (layer == 0 ? COLLAR_INSIDE : COLLAR_FRONT);
			boolean strap = showBody && !neck && under && q[1] < STRAP_BOTTOM && q[2] < -3 && q[2] > chestFront(q[0], q[1]) - STRAP_ROOM;
			if (strap || tucked)
			{
				found[n++] = cape[0] + f;
			}
		}
		return java.util.Arrays.copyOf(found, n);
	}

	/** Size of {@link #backs}: this far to each side, and from this height down to the feet. */
	private static final int BACK_WIDE = 50, BACK_HIGH = 210;
	/** How far a cape stays behind the armour, and more than this it is never moved: then it is not on the back. */
	private static final float CAPE_ROOM = 1.5f, CAPE_MOST = 14;
	/** The same behind the legs, where a skirt may stand out much further. */
	private static final float SKIRT_MOST = 32;

	private static float most(float y, boolean behind)
	{
		return behind && y > WAIST ? SKIRT_MOST : CAPE_MOST;
	}

	/**
	 * The game paints a cape over the body it hangs on, even where the body is further back. We are drawn with
	 * depth, so the armour, which is thicker, would come through. So move the cape's points outwards until its
	 * faces lie on the armour: straight back on the back, and around the shoulders up and to the front.
	 */
	private void fitCape(Model shown)
	{
		int[] cape = shownFaces == null || shown.getFaceCount() != shownCount ? null : shownFaces[0];
		if (cape == null)
		{
			capeVerts = new int[0];
			bareNeck = null;
			return;
		}
		int[][] c = {shown.getFaceIndices1(), shown.getFaceIndices2(), shown.getFaceIndices3()};
		float[] x = shown.getVerticesX(), y = shown.getVerticesY(), z = shown.getVerticesZ();
		java.util.Map<Integer, Integer> number = new java.util.LinkedHashMap<>();
		java.util.Map<java.util.List<Float>, Integer> spots = new java.util.HashMap<>();
		java.util.List<Integer> spot = new java.util.ArrayList<>(); // points in the same place must stay together
		for (int f = cape[0]; f < cape[1]; f++)
		{
			for (int k = 0; k < 3; k++)
			{
				int v = c[k][f];
				if (number.putIfAbsent(v, number.size()) == null)
				{
					spot.add(spots.computeIfAbsent(java.util.List.of(x[v], y[v], z[v]), q -> spots.size()));
				}
			}
		}
		int[] verts = number.keySet().stream().mapToInt(Integer::intValue).toArray();
		float[][] at = new float[spots.size()][];
		for (int i = 0; i < verts.length; i++)
		{
			at[spot.get(i)] = rig.chestToRest(x[verts[i]], y[verts[i]], z[verts[i]]);
		}
		// the same cape on the same armour needs the same again, whoever wears it
		java.util.List<Integer> cloth = key(new int[]{ownKey[net.runelite.api.kit.KitType.CAPE.getIndex()], poseId},
			cape[1] - cape[0], showHood ? 1 : 0, showBody ? 1 : 0, showLegs ? 1 : 0, ownFace ? 1 : 0,
			showBody ? 0 : ownKey[net.runelite.api.kit.KitType.TORSO.getIndex()], showLegs ? 0 : ownKey[net.runelite.api.kit.KitType.LEGS.getIndex()]);
		float[] known = knownCapes.get(cloth);
		capeVerts = verts;
		if (known != null && known.length == 2 * verts.length)
		{
			capeMove = known;
			findBareNeck(shown, cape, number, spot, at);
			return;
		}
		float[] down = new float[at.length], back = new float[at.length], w = new float[3], way = new float[3];
		float[][] legs = showLegs ? skirt() : null;
		float[] backs = reach(1, legs);
		if (!showBody || !showLegs)
		{
			reachOfOwn(shown, backs);
		}
		float[] fronts = reach(-1, legs);
		around = around == null ? around() : around;
		java.util.List<java.util.List<int[]>> touching = new java.util.ArrayList<>();
		for (int i = 0; i < at.length; i++)
		{
			touching.add(new java.util.ArrayList<>());
		}
		java.util.List<int[]> faces = new java.util.ArrayList<>();
		for (int f = cape[0]; f < cape[1]; f++)
		{
			int[] n = {spot.get(number.get(c[0][f])), spot.get(number.get(c[1][f])), spot.get(number.get(c[2][f]))};
			faces.add(n);
			for (int v : n)
			{
				touching.get(v).add(n);
			}
		}
		boolean moved = true;
		for (int round = 0; round < 6 && moved; round++)
		{
			moved = false;
			for (int[] n : faces)
			{
				for (int i = 0; i <= CAPE_STEPS; i++)
				{
					for (int j = 0; i + j <= CAPE_STEPS; j++)
					{
						weights(w, i, j);
						inside(at, down, back, n, w, way, backs, fronts);
						if (way[0] > 0)
						{
							moved |= way[0] > 0.1f;
							float square = w[0] * w[0] + w[1] * w[1] + w[2] * w[2];
							for (int k = 0; k < 3; k++)
							{
								down[n[k]] = limit(down[n[k]] + w[k] * way[0] * way[1] / square, CAPE_MOST);
								back[n[k]] = limit(back[n[k]] + w[k] * way[0] * way[2] / square, most(at[n[k]][1], at[n[k]][2] >= 0));
							}
						}
					}
				}
			}
		}
		// a face moves all its corners, some further than needed: let each go back as far as it can
		for (int round = 0; round < 2; round++)
		{
			for (int v = 0; v < at.length; v++)
			{
				float dy = down[v], dz = back[v];
				if (Math.abs(dy) + Math.abs(dz) < 0.3f)
				{
					continue;
				}
				float deep = deepest(at, down, back, touching.get(v), w, way, Float.MAX_VALUE, backs, fronts) + 0.05f;
				float ok = 1, no = 0;
				for (int i = 0; i < 4; i++)
				{
					float part = i == 0 ? 0 : (ok + no) / 2;
					down[v] = dy * part;
					back[v] = dz * part;
					if (deepest(at, down, back, touching.get(v), w, way, deep, backs, fronts) <= deep)
					{
						ok = part;
					}
					else
					{
						no = part;
					}
				}
				down[v] = dy * ok;
				back[v] = dz * ok;
			}
		}
		capeMove = new float[2 * verts.length];
		for (int i = 0; i < verts.length; i++)
		{
			capeMove[2 * i] = down[spot.get(i)];
			capeMove[2 * i + 1] = back[spot.get(i)];
		}
		knownCapes.put(cloth, capeMove);
		findBareNeck(shown, cape, number, spot, at);
	}

	private void findBareNeck(Model shown, int[] cape, java.util.Map<Integer, Integer> number, java.util.List<Integer> spot, float[][] at)
	{
		int n = capeVerts.length;
		float[] x = new float[n], y = new float[n], z = new float[n];
		for (int i = 0; i < n; i++)
		{
			float[] p = at[spot.get(i)];
			x[i] = p[0];
			y[i] = p[1] + capeMove[2 * i];
			z[i] = p[2] + capeMove[2 * i + 1];
		}
		int[][] c = {shown.getFaceIndices1(), shown.getFaceIndices2(), shown.getFaceIndices3()};
		int[][] b = {body.getFaceIndices1(), body.getFaceIndices2(), body.getFaceIndices3()};
		float[] bx = body.getVerticesX(), by = body.getVerticesY(), bz = body.getVerticesZ();
		bareNeck = neck.clone();
		for (int f = 0; f < neck.length; f++)
		{
			if (!neck[f])
			{
				continue;
			}
			int i = b[0][f], j = b[1][f], k = b[2][f];
			float mx = (bx[i] + bx[j] + bx[k]) / 3, my = (by[i] + by[j] + by[k]) / 3, mz = (bz[i] + bz[j] + bz[k]) / 3;
			for (int t = cape[0]; t < cape[1] && bareNeck[f]; t++)
			{
				float behind = hit(x, y, z, number.get(c[0][t]), number.get(c[1][t]), number.get(c[2][t]), mx, my);
				bareNeck[f] = behind == Float.MAX_VALUE || behind < mz;
			}
		}
	}

	private static void weights(float[] w, int i, int j)
	{
		w[0] = i / (float) CAPE_STEPS;
		w[1] = j / (float) CAPE_STEPS;
		w[2] = 1 - w[0] - w[1];
	}

	/** How deep the worst spot of these faces is in the armour, or some spot deeper than enough. */
	private float deepest(float[][] at, float[] down, float[] back, java.util.List<int[]> faces, float[] w, float[] way, float enough, float[] backs, float[] fronts)
	{
		float worst = 0;
		for (int[] n : faces)
		{
			for (int i = 0; i <= CAPE_STEPS; i++)
			{
				for (int j = 0; i + j <= CAPE_STEPS; j++)
				{
					weights(w, i, j);
					inside(at, down, back, n, w, way, backs, fronts);
					worst = Math.max(worst, way[0]);
					if (worst > enough)
					{
						return worst;
					}
				}
			}
		}
		return worst;
	}

	/** For a spot on a cape's face: how deep it is in the armour, and which way is out, down and back. */
	private void inside(float[][] at, float[] down, float[] back, int[] n, float[] w, float[] out, float[] backs, float[] fronts)
	{
		out[0] = 0;
		float px = 0, py = 0, pz = 0, my = 0, mz = 0, middle = shoulder();
		for (int k = 0; k < 3; k++)
		{
			px += w[k] * at[n[k]][0];
			py += w[k] * at[n[k]][1];
			pz += w[k] * at[n[k]][2];
			my += w[k] * down[n[k]];
			mz += w[k] * back[n[k]];
		}
		int cx = (int) Math.floor(px + 0.5f) + BACK_WIDE, cy = (int) Math.floor(py + 0.5f) + BACK_HIGH;
		if (cx < 0 || cx > 2 * BACK_WIDE)
		{
			return;
		}
		float to, now, was;
		if (py >= middle)
		{
			if (cy < 0 || cy > BACK_HIGH)
			{
				return;
			}
			int way = pz < 0 ? -1 : 1;
			to = (way < 0 ? fronts : backs)[cy * (2 * BACK_WIDE + 1) + cx] + CAPE_ROOM;
			now = way * (pz + mz);
			was = way * pz;
			out[1] = 0;
			out[2] = way;
		}
		else
		{
			float ny = py + my - middle, nz = pz + mz;
			now = (float) Math.sqrt(ny * ny + nz * nz);
			if (now < 1 || ny > 0)
			{
				return;
			}
			to = around[turn(ny, nz) * (2 * BACK_WIDE + 1) + cx] + CAPE_ROOM;
			was = (float) Math.sqrt((py - middle) * (py - middle) + pz * pz);
			out[1] = ny / now;
			out[2] = nz / now;
		}
		out[0] = to - was < most(py, pz >= 0) ? Math.max(0, to - now) : 0;
	}

	private static float limit(float move, float most)
	{
		return Math.max(-most, Math.min(most, move));
	}

	/** The height inside the shoulders that a collar goes around. */
	private float shoulder()
	{
		return female ? SHOULDER + FemaleFit.ARM_DOWN : SHOULDER;
	}
	private static final float SHOULDER = -146;
	/** The hood's lower edge is up to this far above that. */
	private static final float HOOD_EDGE = 20;
	/** Into how many directions the half circle from the front over the top to the back is divided. */
	private static final int TURNS = 48;
	/** How far the chest armour reaches from the middle of the shoulders, by direction and place across; null if it changed since. */
	private float[] around;

	private static int turn(float y, float z)
	{
		return Math.max(0, Math.min(TURNS, (int) Math.round(Math.atan2(-y, -z) / Math.PI * TURNS)));
	}

	private float[] around()
	{
		int wide = 2 * BACK_WIDE + 1;
		float middle = shoulder();
		float[] exact = new float[wide * (TURNS + 1)];
		java.util.Arrays.fill(exact, -1000);
		int[][] c = {armour.getFaceIndices1(), armour.getFaceIndices2(), armour.getFaceIndices3()};
		for (int f = 0; f < facePiece.length; f++)
		{
			boolean hood = facePiece[f] == ArmourRig.HOOD;
			if (!hood && facePiece[f] != ArmourRig.CHEST || armour.getFaceColors3()[f] == -2)
			{
				continue;
			}
			int i = c[0][f], j = c[1][f], k = c[2][f];
			float size = 0;
			for (int e = 0; e < 3; e++)
			{
				int p = c[e][f], q = c[(e + 1) % 3][f];
				size = Math.max(size, Math.abs(restX[p] - restX[q]) + Math.abs(restY[p] - restY[q]) + Math.abs(restZ[p] - restZ[q]));
			}
			int steps = (int) Math.ceil(size * 1.5f);
			for (int s = 0; s <= steps; s++)
			{
				for (int t = 0; s + t <= steps; t++)
				{
					float u = s / (float) steps, v = t / (float) steps, w = 1 - u - v;
					float y = u * restY[i] + v * restY[j] + w * restY[k] - middle, z = u * restZ[i] + v * restZ[j] + w * restZ[k];
					int x = Math.round(u * restX[i] + v * restX[j] + w * restX[k]) + BACK_WIDE;
					if (y <= 0 && x >= 0 && x < wide && (!hood || z > 0 && y > -HOOD_EDGE)) // the collar lies over the hood's edge at the back
					{
						int at = turn(y, z) * wide + x;
						exact[at] = Math.max(exact[at], (float) Math.hypot(y, z));
					}
				}
			}
		}
		float[] out = exact.clone(); // as in reach()
		for (int t = 0; t <= TURNS; t++)
		{
			for (int x = 1; x < wide - 1; x++)
			{
				int at = t * wide + x;
				out[at] = Math.max(out[at], Math.max(exact[at - 1], exact[at + 1]));
				out[at] = Math.max(out[at], Math.max(t == 0 ? -1000 : exact[at - wide], t == TURNS ? -1000 : exact[at + wide]));
			}
		}
		return out;
	}
	private final java.util.Map<java.util.List<Integer>, float[]> knownCapes;
	/** Along each edge of a cape's face, how many steps are looked at. */
	private static final int CAPE_STEPS = 5;

	/** How far back (1) or to the front (-1) the armour reaches at rest, for each spot seen from there; very low where there is none. */
	private float[] reach(int way, float[][] skirt)
	{
		int wide = 2 * BACK_WIDE + 1;
		float[] exact = new float[wide * (BACK_HIGH + 1)];
		java.util.Arrays.fill(exact, -1000);
		int[] a = armour.getFaceIndices1(), b = armour.getFaceIndices2(), c = armour.getFaceIndices3();
		int[] c3 = armour.getFaceColors3();
		for (int f = 0; f < facePiece.length; f++)
		{
			if (c3[f] == -2 || facePiece[f] == ArmourRig.FOREARMS)
			{
				continue;
			}
			int i = a[f], j = b[f], k = c[f];
			boolean robe = skirt != null && facePiece[f] == ArmourRig.ROBE;
			reach(exact, way, robe ? skirt[0] : restX, robe ? skirt[1] : restY, robe ? skirt[2] : restZ, i, j, k);
		}
		return widened(exact);
	}

	/** Adds one face to that. */
	private static void reach(float[] exact, int way, float[] x, float[] y, float[] z, int i, int j, int k)
	{
		int x0 = (int) Math.floor(Math.min(x[i], Math.min(x[j], x[k]))), x1 = (int) Math.ceil(Math.max(x[i], Math.max(x[j], x[k])));
		int y0 = (int) Math.floor(Math.min(y[i], Math.min(y[j], y[k]))), y1 = (int) Math.ceil(Math.max(y[i], Math.max(y[j], y[k])));
		for (int row = Math.max(y0, -BACK_HIGH); row <= Math.min(y1, 0); row++)
		{
			for (int col = Math.max(x0, -BACK_WIDE); col <= Math.min(x1, BACK_WIDE); col++)
			{
				float deep = hit(x, y, z, i, j, k, col, row);
				int spot = (row + BACK_HIGH) * (2 * BACK_WIDE + 1) + col + BACK_WIDE;
				exact[spot] = deep == Float.MAX_VALUE ? exact[spot] : Math.max(exact[spot], way * deep);
			}
		}
	}

	/** The armour as the player stands, seen from the chest: the legs are not where they are at rest, and the skirt goes with them. */
	private float[][] skirt()
	{
		float[][] at = new float[3][armour.getVerticesCount()];
		rig.pose(pts[0], pts[1], pts[2], at[0], at[1], at[2]);
		chestToRest(at, at[0].length);
		return at;
	}

	private void chestToRest(float[][] at, int points)
	{
		for (int v = 0; v < points; v++)
		{
			float[] p = rig.chestToRest(at[0][v], at[1][v], at[2][v]);
			for (int i = 0; i < 3; i++)
			{
				at[i][v] = p[i];
			}
		}
	}

	/** Adds the player's own top or legs, if those are shown, but not what the game paints over a cape. */
	private void reachOfOwn(Model shown, float[] backs)
	{
		float[] exact = new float[backs.length];
		java.util.Arrays.fill(exact, -1000);
		java.util.BitSet hidden = new java.util.BitSet();
		for (int f : bodyFaces == null ? new int[0] : bodyFaces)
		{
			if (f >= 0)
			{
				hidden.set(f);
			}
		}
		int[][] c = corners(shown);
		byte[] layers = shown.getFaceRenderPriorities();
		float[][] at = {shown.getVerticesX().clone(), shown.getVerticesY().clone(), shown.getVerticesZ().clone()};
		chestToRest(at, shown.getVerticesCount());
		for (int f = 0; f < shown.getFaceCount(); f++)
		{
			if (hidden.get(f) || ofItem(f) || layers != null && layers[f] >= SKIN)
			{
				continue;
			}
			reach(exact, 1, at[0], at[1], at[2], c[0][f], c[1][f], c[2][f]);
		}
		exact = widened(exact);
		for (int i = 0; i < backs.length; i++)
		{
			backs[i] = Math.max(backs[i], exact[i]);
		}
	}

	private static float[] widened(float[] exact)
	{
		int wide = 2 * BACK_WIDE + 1;
		float[] around = exact.clone(); // a cape between two spots must clear both
		for (int y = 1; y < BACK_HIGH; y++)
		{
			for (int x = 1; x < wide - 1; x++)
			{
				for (int d : new int[]{-wide, -1, 1, wide})
				{
					around[y * wide + x] = Math.max(around[y * wide + x], exact[y * wide + x + d]);
				}
			}
		}
		return around;
	}

	/** The collar at rest is above this height, and its ends are in front of this depth (up and front are negative). */
	private static final float COLLAR_BOTTOM = -153, COLLAR_FRONT = -5, COLLAR_INSIDE = 6;
	/** From this layer on the game paints things over the armour. */
	private static final int OVER = 6;
	/** Part of a cape or quiver in front of the chest counts as under the armour up to this far outside it. */
	private static final float STRAP_ROOM = 4, STRAP_BOTTOM = -105;

	/** Frontmost surface of the chest armour at a spot, at rest; MAX_VALUE if there is none. */
	private float chestFront(float x, float y)
	{
		int[] a = armour.getFaceIndices1(), b = armour.getFaceIndices2(), c = armour.getFaceIndices3();
		float best = Float.MAX_VALUE;
		for (int f = 0; f < facePiece.length; f++)
		{
			if (facePiece[f] == ArmourRig.CHEST)
			{
				best = Math.min(best, hit(restX, restY, restZ, a[f], b[f], c[f], x, y));
			}
		}
		return best;
	}

	private static int faces(Player p)
	{
		Model m = p.getModel();
		return m == null ? -1 : m.getFaceCount();
	}

	/** Works out how far each amulet point must move forward to lie on top of the armour instead of under it. */
	private void fitAmulet(Player p, boolean calm)
	{
		placeAmulet(p, calm);
		int[] own = shownFaces == null ? null : shownFaces[1];
		Model m = amuletVerts == null || own == null ? null : p.getModel();
		if (m == null || m.getFaceCount() != shownCount)
		{
			return;
		}
		keepGems(m, own);
		// where the chain ends on the neck they share points; moving those would pull the neck out of the collar
		int[][] c = {m.getFaceIndices1(), m.getFaceIndices2(), m.getFaceIndices3()};
		java.util.BitSet body = new java.util.BitSet(), shared = new java.util.BitSet();
		for (int f = 0; f < bodyFaces.length; f++)
		{
			if (bodyFaces[f] >= 0 && !(showHood && neck[f])) // the neck is drawn, as cloth
			{
				body.set(bodyFaces[f]);
			}
		}
		for (int f = 0; f < shownCount; f++)
		{
			for (int k = 0; k < 3 && (f < own[0] || f >= own[1]) && !body.get(f); k++)
			{
				shared.set(c[k][f]);
			}
		}
		for (int i = 0; i < amuletVerts.length; i++)
		{
			amuletVerts[i] = shared.get(amuletVerts[i]) ? -1 : amuletVerts[i];
		}
	}

	/** Moves each gem as one piece, so it keeps its shape where the armour behind it is uneven; only straps bend. */
	private void keepGems(Model m, int[] own)
	{
		java.util.Map<Integer, Integer> at = new java.util.HashMap<>();
		for (int i = 0; i < amuletVerts.length; i++)
		{
			at.put(amuletVerts[i], i);
		}
		int[] part = new int[amuletVerts.length];
		java.util.Arrays.setAll(part, i -> i);
		int[][] c = {m.getFaceIndices1(), m.getFaceIndices2(), m.getFaceIndices3()};
		boolean more = true;
		while (more)
		{
			more = false;
			for (int f = own[0]; f < own[1]; f++)
			{
				Integer i = at.get(c[0][f]), j = at.get(c[1][f]), k = at.get(c[2][f]);
				boolean gem = (m.getFaceColors1()[f] >> 7 & 7) >= 4; // the grey chain holds them together
				if (gem && i != null && j != null && k != null && (part[i] != part[j] || part[j] != part[k]))
				{
					part[i] = part[j] = part[k] = Math.min(part[i], Math.min(part[j], part[k]));
					more = true;
				}
			}
		}
		float[] y = m.getVerticesY(), top = new float[part.length], bottom = new float[part.length], move = new float[part.length];
		java.util.Arrays.fill(top, Float.MAX_VALUE);
		java.util.Arrays.fill(bottom, -Float.MAX_VALUE);
		for (int i = 0; i < part.length; i++)
		{
			top[part[i]] = Math.min(top[part[i]], y[amuletVerts[i]]);
			bottom[part[i]] = Math.max(bottom[part[i]], y[amuletVerts[i]]);
			move[part[i]] = Math.min(move[part[i]], amuletMove[i]);
		}
		for (int i = 0; i < part.length; i++)
		{
			if (bottom[part[i]] - top[part[i]] <= GEM)
			{
				amuletMove[i] = move[part[i]];
			}
		}
	}

	private void placeAmulet(Player p, boolean calm)
	{
		int item = p.getPlayerComposition().getEquipmentIds()[net.runelite.api.kit.KitType.AMULET.getIndex()];
		float[][] pts = itemPoints(p, net.runelite.api.kit.KitType.AMULET.getIndex());
		if (pts == null)
		{
			amuletVerts = null;
			amuletItem = -1;
			amuletCalm = calm;
			return;
		}
		amuletVerts = new int[pts.length];
		if (item == amuletItem && amuletCalm && amuletMove.length == pts.length)
		{
			for (int i = 0; i < pts.length; i++)
			{
				amuletVerts[i] = (int) pts[i][3];
			}
			return; // same amulet: keep the good measurement
		}
		amuletItem = item;
		amuletCalm = calm;
		amuletMove = new float[pts.length];
		// on the female body it hangs well in front of the skin, so its own back tells how deep each point is
		float behind = -Float.MAX_VALUE;
		for (float[] pt : pts)
		{
			float[] q = rig.chestToRest(pt[0], pt[1], pt[2]);
			behind = female && q[1] > STRAPS ? Math.max(behind, q[2]) : behind;
		}
		for (int i = 0; i < pts.length; i++)
		{
			amuletVerts[i] = (int) pts[i][3];
			float[] q = rig.chestToRest(pts[i][0], pts[i][1], pts[i][2]);
			float cover = Float.MAX_VALUE;
			for (int dx = -2; dx <= 2; dx += 2)
			{
				for (int dy = -2; dy <= 2; dy += 2)
				{
					cover = Math.min(cover, armourFront(q[0] + dx, q[1] + dy));
				}
			}
			float skin = bodyFront(q[0], q[1]);
			float relief = skin == Float.MAX_VALUE ? 1 : Math.max(0.5f, Math.min(5, skin - q[2]));
			if (behind != -Float.MAX_VALUE)
			{
				relief = Math.max(0.5f, Math.min(5, behind - q[2] + 0.5f)); // the straps lie flat on the collar
			}
			float front = Math.max(0, Math.min(1, (2 - q[2]) / 4)); // the chain behind the neck stays put
			amuletMove[i] = cover == Float.MAX_VALUE ? 0 : front * Math.min(0, cover - relief - 1 - q[2]);
		}
	}

	/** Ends the armour's forearms where the worn gloves begin, so the whole glove shows. */
	private void fitGloves(Player p, boolean calm)
	{
		int item = p.getPlayerComposition().getEquipmentIds()[net.runelite.api.kit.KitType.HANDS.getIndex()];
		if (item == gloveItem && glovesCalm)
		{
			return; // same gloves: keep the good measurement
		}
		gloveItem = item;
		glovesCalm = calm;
		float[] top = {Float.NaN, Float.NaN};
		float[][] pts = itemPoints(p, net.runelite.api.kit.KitType.HANDS.getIndex());
		if (pts != null)
		{
			for (float[] pt : pts)
			{
				float[] q = rig.forearmToRest(pt[0], pt[1], pt[2]);
				if (q != null)
				{
					int side = q[0] < 0 ? 0 : 1;
					top[side] = Float.isNaN(top[side]) ? q[1] : Math.min(top[side], q[1]);
				}
			}
		}
		rig.endSleevesAt(Float.isNaN(top[0]) ? top[1] : top[0], Float.isNaN(top[1]) ? top[0] : top[1]);
	}

	/** Frontmost (lowest z) armour surface at a spot on the chest, at rest; MAX_VALUE if there is none. */
	private float armourFront(float x, float y)
	{
		int[] a = armour.getFaceIndices1(), b = armour.getFaceIndices2(), c = armour.getFaceIndices3();
		float best = Float.MAX_VALUE;
		for (int f = 0; f < facePiece.length; f++)
		{
			if ((facePiece[f] == ArmourRig.CHEST && showBody) || (facePiece[f] == ArmourRig.HOOD && showHood))
			{
				best = Math.min(best, hit(restX, restY, restZ, a[f], b[f], c[f], x, y));
			}
		}
		return best;
	}

	private float bodyFront(float x, float y)
	{
		int[] a = body.getFaceIndices1(), b = body.getFaceIndices2(), c = body.getFaceIndices3();
		float best = Float.MAX_VALUE;
		for (int f = 0; f < faceRegion.length; f++)
		{
			if (faceRegion[f] == ArmourRig.TORSO)
			{
				best = Math.min(best, hit(body.getVerticesX(), body.getVerticesY(), body.getVerticesZ(), a[f], b[f], c[f], x, y));
			}
		}
		return best;
	}

	/** z of a triangle at (x, y), or MAX_VALUE outside it. */
	private static float hit(float[] vx, float[] vy, float[] vz, int a, int b, int c, float x, float y)
	{
		float d = (vy[b] - vy[c]) * (vx[a] - vx[c]) + (vx[c] - vx[b]) * (vy[a] - vy[c]);
		if (Math.abs(d) < 1e-3f)
		{
			return Float.MAX_VALUE;
		}
		float u = ((vy[b] - vy[c]) * (x - vx[c]) + (vx[c] - vx[b]) * (y - vy[c])) / d;
		float v = ((vy[c] - vy[a]) * (x - vx[c]) + (vx[a] - vx[c]) * (y - vy[c])) / d;
		return u < 0 || v < 0 || u + v > 1 ? Float.MAX_VALUE : u * vz[a] + v * vz[b] + (1 - u - v) * vz[c];
	}

	/** Whether the amulet and gloves were measured for the current outfit. */
	private boolean fitted;
	/** What was measured last, and whether the player stood still for it; attacks bend the arms too much. */
	private int amuletItem = -1, gloveItem = -1;
	private boolean amuletCalm, glovesCalm;

	/**
	 * Finds the default body in the player model by how its triangles are connected, which works in any pose.
	 * Each body part is one unbroken run of faces. Null if a part can't be found.
	 */
	private int[] findBodyFaces(Model real)
	{
		headMissing = false;
		int[][] b = {body.getFaceIndices1(), body.getFaceIndices2(), body.getFaceIndices3()};
		int[][] r = {real.getFaceIndices1(), real.getFaceIndices2(), real.getFaceIndices3()};
		int[] match = new int[faceRegion.length];
		java.util.Arrays.fill(match, -1);
		int[] toReal = new int[body.getVerticesCount()], toBody = new int[real.getVerticesCount()];
		for (int from = 0, to; from < faceRegion.length; from = to)
		{
			for (to = from; to < faceRegion.length && faceKit[to] == faceKit[from]; )
			{
				to++;
			}
			if ((faceRegion[from] == ArmourRig.HEAD && !showHood) || (faceRegion[from] == ArmourRig.LEGS && !showLegs)
				|| ((faceRegion[from] == ArmourRig.TORSO || faceRegion[from] == ArmourRig.ARMS) && !showBody))
			{
				continue;
			}
			int start = find(b, from, to, toReal, r, real.getFaceCount(), toBody);
			if (start < 0)
			{
				log.debug("default body: part {} not found by shape", faceRegion[from]);
				if (faceRegion[from] == ArmourRig.HEAD)
				{
					headMissing = true;
					continue;
				}
				return null;
			}
			for (int f = from; f < to; f++)
			{
				match[f] = start + f - from;
			}
		}
		return match;
	}

	/** First face of a run of faces with the same connections as faces from to to (exclusive) of b, or -1. */
	private static int find(int[][] b, int from, int to, int[] toReal, int[][] r, int realFaces, int[] toBody)
	{
		for (int s = 0; s + to - from <= realFaces; s++)
		{
			java.util.Arrays.fill(toReal, -1);
			java.util.Arrays.fill(toBody, -1);
			boolean same = true;
			for (int f = from; f < to && same; f++)
			{
				for (int c = 0; c < 3 && same; c++)
				{
					int bv = b[c][f], rv = r[c][s + f - from];
					if (toReal[bv] < 0 && toBody[rv] < 0)
					{
						toReal[bv] = rv;
						toBody[rv] = bv;
					}
					same = toReal[bv] == rv && toBody[rv] == bv;
				}
			}
			if (same)
			{
				return s;
			}
		}
		return -1;
	}

	/** Bare hands reach up the forearm; everything above this height (at rest) is forearm. */
	private static final float WRIST = -102.5f, FEMALE_WRIST = -97.5f;
	/** Faces of the player's bare forearms, which are a little thicker than the armour's and would show through; null if none. */
	private int[] forearmSkin;

	private int[] findForearmSkin(Model real, int hands)
	{
		int kit = hands - net.runelite.api.PlayerComposition.KIT_OFFSET;
		if (!showBody || kit < 0 || hands >= net.runelite.api.PlayerComposition.ITEM_OFFSET)
		{
			return null;
		}
		int[] ids = KitLoader.modelIds(client, new int[]{kit});
		if (ids == null || ids.length != 1)
		{
			return null;
		}
		net.runelite.api.ModelData data = client.loadModelData(ids[0]);
		if (data == null)
		{
			return null;
		}
		Model hand = client.mergeModels(new net.runelite.api.ModelData[]{data}).light(); // joined like the player model is
		int[][] h = {hand.getFaceIndices1(), hand.getFaceIndices2(), hand.getFaceIndices3()};
		int[][] r = {real.getFaceIndices1(), real.getFaceIndices2(), real.getFaceIndices3()};
		int start = find(h, 0, hand.getFaceCount(), new int[hand.getVerticesCount()], r, real.getFaceCount(), new int[real.getVerticesCount()]);
		if (start < 0)
		{
			return null;
		}
		float[] y = hand.getVerticesY();
		float wrist = female ? FEMALE_WRIST : WRIST;
		return java.util.stream.IntStream.range(0, hand.getFaceCount())
			.filter(f -> Math.max(y[h[0][f]], Math.max(y[h[1][f]], y[h[2][f]])) < wrist)
			.map(f -> start + f).toArray();
	}

	/** Where the drawn models are also shown; null if nowhere. */
	EquipmentScreen screen;
	/** Keeps overlays off the armour if you asked another plugin for that; null for others. */
	BelowPlayer below;

	/** The colour the game gives the whole player now, such as red when Nex marks you: hue, saturation, lightness, how much. */
	private final byte[] glow = new byte[4];
	/** The model that has that colour now, its colours before and with it. */
	private Model glowing;
	private final int[][] plain = new int[3][], coloured = new int[3][];

	/** The game colours its own model of the player, also your own items, but it doesn't know the armour. */
	private void seeGlow(Model real)
	{
		glow[0] = real.getOverrideHue();
		glow[1] = real.getOverrideSaturation();
		glow[2] = real.getOverrideLuminance();
		glow[3] = real.getOverrideAmount();
	}

	private Model glow(Model m)
	{
		if (m == null || glow[3] <= 0)
		{
			return m;
		}
		int[][] c = colors(m);
		short[] textures = m.getFaceTextures();
		for (int i = 0; i < 3; i++)
		{
			plain[i] = c[i].clone();
			for (int f = 0; f < m.getFaceCount(); f++)
			{
				if (c[i][f] >= 0 && (textures == null || textures[f] == -1)) // below 0 it is no colour
				{
					c[i][f] = glow(c[i][f]);
				}
			}
			coloured[i] = c[i].clone();
		}
		glowing = m;
		return m;
	}

	/** As the game does it. */
	private int glow(int color)
	{
		int hue = color >> 10 & 63, sat = color >> 7 & 7, light = color & 127, much = glow[3] & 0xFF;
		hue += glow[0] == -1 ? 0 : much * (glow[0] - hue) >> 7;
		sat += glow[1] == -1 ? 0 : much * (glow[1] - sat) >> 7;
		light += glow[2] == -1 ? 0 : much * (glow[2] - light) >> 7;
		return (hue << 10 | sat << 7 | light) & 0xFFFF;
	}

	/** Gives the armour its own colours back, except where they were changed since. */
	private void unglow()
	{
		if (glowing == null)
		{
			return;
		}
		int[][] c = colors(glowing);
		glowing = null;
		for (int i = 0; i < 3; i++)
		{
			for (int f = 0; f < Math.min(c[i].length, plain[i].length); f++)
			{
				c[i][f] = c[i][f] == coloured[i][f] ? plain[i][f] : c[i][f];
			}
		}
	}

	/** See {@link PlayerController#tick}. */
	@Override
	public void tick(int ticks)
	{
		if (player != null)
		{
			PlayerController.follow(client, this, player);
		}
	}

	/** Removed: the game may still draw us once, when the player has the real clothes back. */
	boolean removed;

	@Override
	public Model getModel()
	{
		unglow(); // it may be asked for more than once a frame
		if (removed)
		{
			return null;
		}
		Model m = currentModel();
		if (screen != null)
		{
			screen.keep(m, armSteps(), null);
		}
		m = toCamera(m);
		sleevesNearer(m);
		m = m == armour && m != null && solid != null && quick ? solidNow() : m;
		if (below != null)
		{
			below.keep(m, true, this);
		}
		return glow(m);
	}

	/** The armour without see-through faces, for the others: it is drawn much faster. Null if there is none. */
	private Model solid;
	/** The colours it was last made from. */
	private int[][] solidFrom;

	void solid(Model m)
	{
		solid = m;
		if (m == null)
		{
			return;
		}
		int[][] from = corners(armour), to = corners(m);
		for (int i = 0; i < 3; i++)
		{
			java.util.Arrays.fill(to[i], 0);
			System.arraycopy(from[i], 0, to[i], 0, armour.getFaceCount());
		}
		java.util.Arrays.fill(m.getFaceColors3(), -2); // what is left over is not drawn
		solidFrom = new int[3][armour.getFaceColors1().length];
	}

	private Model solidNow()
	{
		float[][] from = points(armour), to = points(solid);
		for (int i = 0; i < 3; i++)
		{
			System.arraycopy(from[i], 0, to[i], 0, armour.getVerticesCount());
			java.util.Arrays.fill(to[i], armour.getVerticesCount(), solid.getVerticesCount(), from[i][0]);
		}
		int[][] color = colors(armour), out = colors(solid);
		byte[] clear = armour.getFaceTransparencies();
		for (int i = 0; i < 3; i++)
		{
			int[] c = color[i], known = solidFrom[i];
			if (java.util.Arrays.equals(c, known))
			{
				continue;
			}
			for (int f = 0; f < known.length; f++)
			{
				known[f] = c[f];
				out[i][f] = c[f] < 0 || clear == null || clear[f] == 0 ? c[f] : PernixColors.solid(c[f], clear[f] & 0xFF);
			}
		}
		if (!safe(solid))
		{
			reserveBounds(solid, REACH);
		}
		solid.setSceneId(0);
		return safe(solid) ? solid : armour;
	}

	/** How far towards the camera we are drawn, to lie in front of someone we stand partly inside, see {@link #toCamera}. */
	float nearer;

	/**
	 * The game paints characters who stand in each other one over the other. We are drawn with depth, so the
	 * two would show through each other. Drawn nearer to the camera, and as much smaller, we look exactly the
	 * same but lie in front.
	 */
	Model toCamera(Model m)
	{
		if (nearer <= 0 || m == null)
		{
			return m;
		}
		// the way to the camera, turned like the model; heights are negative upwards
		float dx = client.getCameraFpX() - getX(), dy = client.getCameraFpZ() - getZ(), dz = client.getCameraFpY() - getY();
		float far = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (!(far > 2 * nearer))
		{
			return m;
		}
		double turn = getOrientation() * Math.PI / 1024;
		float sin = (float) Math.sin(turn), cos = (float) Math.cos(turn);
		float part = nearer / far, mx = part * (dx * cos - dz * sin), my = part * dy, mz = part * (dz * cos + dx * sin);
		float[] x = m.getVerticesX(), y = m.getVerticesY(), z = m.getVerticesZ();
		for (int i = 0; i < m.getVerticesCount(); i++)
		{
			x[i] = x[i] * (1 - part) + mx;
			y[i] = y[i] * (1 - part) + my;
			z[i] = z[i] * (1 - part) + mz;
		}
		reserveBounds(m, 0);
		return safe(m) ? m : null;
	}

	/** The game paints arms, hands, weapons and quivers over a cape, however much it bulges. This much is enough for that. */
	static final int ARMS = 18;
	/**
	 * How much nearer to the camera the faces in each layer are drawn. The game paints a player layer by layer, so
	 * that eyes lie on a face and an emblem on a cape, though they are in the same place. With depth, a little nearer
	 * does the same, and arms and quivers no longer jump in front of or behind a cape when the camera turns.
	 */
	private static final byte[] NEARER = {0, 1, 0, 0, 1, 2, 3, 4, 5, 6, 1, 2};
	private byte[] arms;
	/** The armour as it was before its sleeves were drawn nearer, and whether they are now. */
	private final float[][] still = new float[3][0];
	private boolean pulled;

	private void sleevesNearer(Model m)
	{
		if (m == null || m != armour || !showBody)
		{
			return;
		}
		float[][] at = points(m);
		for (int i = 0; i < 3; i++)
		{
			still[i] = keep(at[i], still[i], m.getVerticesCount());
		}
		pulled = true;
		float part = lead() / ARMS;
		byte[] arm = armSteps();
		float[] steps = shared.steps = shared.steps.length < arm.length ? new float[arm.length + 200] : shared.steps;
		for (int v = 0; v < arm.length; v++)
		{
			steps[v] = arm[v] * part;
		}
		pull(m, steps);
	}

	private void sleevesBack()
	{
		if (pulled)
		{
			pulled = false;
			float[][] at = points(armour);
			for (int i = 0; i < 3; i++)
			{
				System.arraycopy(still[i], 0, at[i], 0, armour.getVerticesCount());
			}
		}
	}

	/**
	 * The part of {@link #ARMS} to use: all of it from behind and the side, and less and less towards the front.
	 * There the cape is behind us, and a quiver would come through it. Back is how far behind us the camera is, from -1 to 1.
	 */
	static float lead(float back)
	{
		return ARMS * Math.max(0, Math.min(1, (back + 0.9f) / 0.5f));
	}

	private float lead()
	{
		float[] at = camera();
		// from high above the cape is not behind us either
		return lead(at[2] / Math.max(1, Math.max((float) Math.hypot(at[0], at[2]), Math.abs(at[1]) * 0.6f)));
	}

	/** How much nearer a face of the player is drawn, without {@link #lead}. */
	private int step(int layer, int f)
	{
		// inside the cowl the head must stay behind its edge
		return showHood && layer >= SKIN && layer < HEAD_END && !ofItem(f) ? layer - SKIN : NEARER[layer];
	}

	/** Draws what the game paints last a little nearer to the camera, so that it stays in the same place on the screen. */
	void layersNearer(Model m)
	{
		byte[] layers = m == null ? null : m.getFaceRenderPriorities();
		if (layers == null)
		{
			return;
		}
		int n = m.getVerticesCount();
		float[] steps = shared.steps = shared.steps.length < n ? new float[n + 200] : shared.steps;
		java.util.Arrays.fill(steps, 0, n, 0);
		float lead = lead();
		int[] a = m.getFaceIndices1(), b = m.getFaceIndices2(), c = m.getFaceIndices3(), c3 = m.getFaceColors3();
		short[] textures = m.getFaceTextures();
		byte[] by = m.getTextureFaces();
		int[][] ends = textures == null || by == null ? null : textureEnds(m);
		for (int f = 0; f < m.getFaceCount(); f++)
		{
			float step = c3[f] == -2 ? 0 : step(layers[f], f) + (layers[f] >= HEAD_END ? lead : 0);
			if (step > 0)
			{
				steps[a[f]] = Math.max(steps[a[f]], step);
				steps[b[f]] = Math.max(steps[b[f]], step);
				steps[c[f]] = Math.max(steps[c[f]], step);
				for (int i = 0; i < 3 && ends != null && textures[f] != -1 && by[f] != -1; i++)
				{
					int v = ends[i][by[f] & 0xFF];
					steps[v] = Math.max(steps[v], step);
				}
			}
		}
		if (!showHood)
		{
			flattenHead(m, layers, steps);
		}
		pull(m, steps);
	}

	/** Layers of the head: hair and skin in 6, with the inside of a hat below that and the hat above; 5 may also be a shirt. */
	private static final int HEAD = 5, SKIN = 6, HEAD_END = 10;
	/** How deep the head is left, and how much nearer each of its layers is; more than the deepest hat is deep then. */
	private static final float FLAT = 0.05f;
	private static final int HEAD_STEP = 4;
	private static final byte NO_LAYER = -1, OTHER = 100;

	/** Whether a face is on the player's own head, or on a hat. */
	private boolean onHead(int layer, int f)
	{
		return !showHood && layer >= (showBody ? HEAD : HEAD + 1) && layer < HEAD_END && !ofItem(f);
	}

	/**
	 * How far from the camera a point of the head is drawn, if it is this far away and the nearest one at front. The
	 * inside of a hat, and a neck, stay where they are: a neck is inside the collar of a cape.
	 */
	static float flat(float far, float front, int layer)
	{
		return layer < SKIN ? Math.max(far, front + 1) : front + (far - front) * FLAT - (layer - SKIN) * HEAD_STEP;
	}

	/** Which faces are on the head, for the equipment screen. */
	boolean[] headFaces(Model m)
	{
		byte[] layers = m.getFaceRenderPriorities();
		boolean[] on = new boolean[m.getFaceCount()];
		for (int f = 0; f < on.length && layers != null; f++)
		{
			on[f] = onHead(layers[f], f);
		}
		return on;
	}

	/** How much nearer each face is drawn, for the equipment screen. */
	byte[] faceSteps(Model m)
	{
		byte[] layers = m.getFaceRenderPriorities(), out = new byte[m.getFaceCount()];
		for (int f = 0; f < out.length && layers != null; f++)
		{
			out[f] = (byte) step(layers[f], f);
		}
		return out;
	}

	/** How much nearer each point of the armour is drawn, seen from behind. */
	byte[] armSteps()
	{
		if (arms == null)
		{
			float[] on = rig.onArms();
			arms = new byte[on.length];
			for (int v = 0; v < on.length; v++)
			{
				arms[v] = (byte) Math.round(ARMS * on[v]);
			}
		}
		return showBody ? arms : new byte[arms.length];
	}

	/**
	 * Hair is often thicker than the hat over it, as the game paints the hat last. So the head is pressed flat, as
	 * seen from the camera, at its nearest point, and each layer lies in front of the one before. The inside and
	 * outside of a hat share points, though they are in other layers; one of them then gets points of its own, from
	 * those of the body under the armour, which is not drawn.
	 */
	private void flattenHead(Model m, byte[] layers, float[] steps)
	{
		int n = m.getVerticesCount(), faces = m.getFaceCount();
		float[] far = shared.far = shared.far.length < n ? new float[n + 200] : shared.far;
		byte[] used = shared.usedIn = shared.usedIn.length < n ? new byte[n + 200] : shared.usedIn;
		int[] twin = shared.twin = shared.twin.length < n ? new int[n + 200] : shared.twin;
		java.util.Arrays.fill(used, 0, n, NO_LAYER);
		java.util.Arrays.fill(twin, 0, n, -1);
		int[][] corner = corners(m);
		int[] c3 = m.getFaceColors3();
		short[] textures = m.getFaceTextures();
		byte[] by = m.getTextureFaces();
		int[][] ends = textures == null || by == null ? null : textureEnds(m);
		boolean any = false;
		for (int f = 0; f < faces; f++)
		{
			for (int i = 0; i < 3 && ends != null && c3[f] != -2 && textures[f] != -1 && by[f] != -1; i++)
			{
				used[ends[i][by[f] & 0xFF]] = OTHER; // no face has this point, but a texture lies by it
			}
			boolean head = c3[f] != -2 && onHead(layers[f], f);
			any |= head;
			for (int i = 0; i < 3 && c3[f] != -2 && !head; i++)
			{
				used[corner[i][f]] = OTHER;
			}
		}
		// a point must be known to be free before it is given away
		for (int f = 0; f < faces && any; f++)
		{
			for (int i = 0; i < 3 && c3[f] != -2 && onHead(layers[f], f); i++)
			{
				int v = corner[i][f];
				used[v] = used[v] == NO_LAYER ? layers[f] : used[v];
			}
		}
		if (!any)
		{
			return;
		}
		shared.rememberCorners(corner);
		float[] at = camera();
		float[] x = m.getVerticesX(), y = m.getVerticesY(), z = m.getVerticesZ();
		float front = Float.MAX_VALUE;
		java.util.Arrays.fill(far, 0, n, 0);
		int free = 0;
		for (int f = 0; f < faces; f++)
		{
			if (c3[f] == -2 || !onHead(layers[f], f))
			{
				continue;
			}
			for (int[] c : corner)
			{
				int v = c[f];
				while (used[v] != layers[f] && twin[v] >= 0)
				{
					v = twin[v];
				}
				if (used[v] != layers[f])
				{
					while (free < n && used[free] != NO_LAYER)
					{
						free++;
					}
					if (free == n)
					{
						continue; // no more to give away: it stays with the other layer
					}
					x[free] = x[v];
					y[free] = y[v];
					z[free] = z[v];
					used[free] = layers[f];
					twin[v] = free;
					v = free;
				}
				c[f] = v;
				if (far[v] == 0)
				{
					float dx = at[0] - x[v], dy = at[1] - y[v], dz = at[2] - z[v];
					far[v] = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
					front = layers[f] < SKIN ? front : Math.min(front, far[v]);
				}
			}
		}
		if (front < 100 || front == Float.MAX_VALUE)
		{
			return; // the camera is in the head
		}
		for (int v = 0; v < n; v++)
		{
			if (far[v] > 0)
			{
				float part = 1 - flat(far[v], front, used[v]) / far[v];
				x[v] += part * (at[0] - x[v]);
				y[v] += part * (at[1] - y[v]);
				z[v] += part * (at[2] - z[v]);
				steps[v] = 0;
			}
		}
	}

	/** Whether a face is of a cape, weapon or other item that is not on the head. */
	private boolean ofItem(int f)
	{
		for (int[] range : shownFaces == null ? new int[0][] : shownFaces)
		{
			if (range != null && f >= range[0] && f < range[1])
			{
				return true;
			}
		}
		return false;
	}

	/** Moves the points this far towards the camera, so that they stay in the same place on the screen. */
	private void pull(Model m, float[] steps)
	{
		float[] at = camera();
		float[] x = m.getVerticesX(), y = m.getVerticesY(), z = m.getVerticesZ();
		for (int v = 0; v < m.getVerticesCount(); v++)
		{
			if (steps[v] > 0)
			{
				float dx = at[0] - x[v], dy = at[1] - y[v], dz = at[2] - z[v];
				float part = steps[v] / Math.max(50, (float) Math.sqrt(dx * dx + dy * dy + dz * dz));
				x[v] += part * dx;
				y[v] += part * dy;
				z[v] += part * dz;
			}
		}
	}

	private static int[][] corners(Model m)
	{
		return new int[][]{m.getFaceIndices1(), m.getFaceIndices2(), m.getFaceIndices3()};
	}

	/** The way from the camera to where we stand, and how far we are turned. */
	private float[] fromCamera()
	{
		double turn = getOrientation() * Math.PI / 1024;
		// on a boat we are in the boat's own world, which lies turned in the main one
		net.runelite.api.WorldView wv = player == null ? null : player.getWorldView();
		net.runelite.api.Projection boat = wv == null || wv.isTopLevel() ? null : wv.getMainWorldProjection();
		float atX = getX(), atY = getZ(), atZ = getY();
		if (boat != null)
		{
			float[] at = boat.project(atX, atY, atZ).clone(), ahead = boat.project(atX, atY, atZ + 1024);
			turn += Math.atan2(ahead[0] - at[0], ahead[2] - at[2]);
			atX = at[0];
			atY = at[1];
			atZ = at[2];
		}
		return new float[]{atX - client.getCameraFpX(), atY - client.getCameraFpZ(), atZ - client.getCameraFpY(), (float) turn};
	}

	/** Where the camera is, as seen by the model. */
	private float[] camera()
	{
		float[] way = fromCamera();
		float sin = (float) Math.sin(way[3]), cos = (float) Math.cos(way[3]);
		return new float[]{way[2] * sin - way[0] * cos, -way[1], -way[2] * cos - way[0] * sin};
	}

	private Model currentModel()
	{
		sleevesBack();
		Player p = player;
		if (armour == null || p == null)
		{
			return armour;
		}
		int[] moment = moment(p);
		if (nearer > 0 || !recent(bodyMoment, bodySince, moment)) // drawn nearer, the points were moved afterwards
		{
			bodyMoment = null;
			boolean found = readBody(p) != null;
			if (!pose())
			{
				return null; // skip this frame: drawing it stops the client
			}
			if (found && nearer <= 0)
			{
				bodyMoment = moment;
				bodySince = client.getGameCycle();
			}
		}
		// the shape changed, or someone else was drawn: make the renderer upload it again
		armour.setSceneId(0);

		if (fade > 250)
		{
			return null; // gone
		}
		return fade < 4 ? armour : faded();
	}

	/** Puts the armour in the pose of the body. False if it can't be drawn. */
	private boolean pose()
	{
		rig.pose(pts[0], pts[1], pts[2], armour.getVerticesX(), armour.getVerticesY(), armour.getVerticesZ());
		clamp(armour.getVerticesX());
		clamp(armour.getVerticesY());
		clamp(armour.getVerticesZ());
		if (!safe(armour))
		{
			reserveBounds(armour, REACH);
			return safe(armour);
		}
		return true;
	}

	private AnimationController sync(AnimationController c, int id, int lastId, int frame)
	{
		if (id == -1)
		{
			return null;
		}
		if (c == null || id != lastId)
		{
			Animation a = client.loadAnimation(id);
			if (a == null)
			{
				return null;
			}
			c = new AnimationController(client, a);
		}
		c.setFrame(frame);
		return c;
	}
}
