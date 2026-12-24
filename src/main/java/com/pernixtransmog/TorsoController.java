package com.pernixtransmog;

import net.runelite.api.Animation;
import net.runelite.api.AnimationController;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.Player;
import net.runelite.api.RuneLiteObjectController;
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
	/** Faces of the cape's collar that would stick out between the hood and the shoulders; null until measured. */
	private int[] collar;
	/** Points of the worn amulet in the player model, and how far each moves forward to lie on the armour. */
	private int[] amuletVerts;
	private float[] amuletMove;

	private AnimationController action;
	private AnimationController pose;
	private int actionId = -2;
	private int poseId = -2;

	/** Faces of the player model that belong to the default body, and the outfit they were found for. */
	private int[] bodyFaces;
	private int[] bodyFacesOutfit;
	private int bodyFacesCount;

	TorsoController(Client client)
	{
		this.client = client;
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
		linedNow = false;
		float[][] rest = rig.rest();
		restX = rest[0];
		restY = rest[1];
		restZ = rest[2];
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
		for (int f = 0; f < innerFace.length; f++)
		{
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
	private boolean linedNow;

	/** The lining is a flat wall just behind the mask; for a real head it goes back to make a hollow. */
	private void deepenHood(boolean deep)
	{
		if (deep == linedNow)
		{
			return;
		}
		linedNow = deep;
		int[][] c = {armour.getFaceIndices1(), armour.getFaceIndices2(), armour.getFaceIndices3()};
		java.util.BitSet inside = new java.util.BitSet(), edge = new java.util.BitSet();
		for (int f = 0; f < facePiece.length; f++)
		{
			for (int k = 0; k < 3 && !mask[f]; k++)
			{
				(lining[f] ? inside : edge).set(c[k][f]);
			}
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
				rig.setRest(v, restX[v], restY[v], restZ[v]);
			}
		}
	}

	/** The hood ends above the shoulders at the back, so show the neck there, as cloth. */
	private void coverNeck(Model real)
	{
		int[][] from = {body.getFaceColors1(), body.getFaceColors2(), body.getFaceColors3()};
		int[][] to = {real.getFaceColors1(), real.getFaceColors2(), real.getFaceColors3()};
		for (int f = 0; f < bodyFaces.length; f++)
		{
			for (int c = 0; c < 3 && neck[f] && bodyFaces[f] >= 0; c++)
			{
				int lit = from[c][f];
				to[c][bodyFaces[f]] = lit < 0 ? lit : PernixColors.skinCloth(lit);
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
				to[c][bodyFaces[f]] = lit < 0 ? lit : PernixColors.trouserCloth(lit);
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
		return posed(body, p);
	}

	/** A model in the player's current pose, see {@link #poseBody}. */
	private Model posed(Model m, Player p)
	{
		if (action != null)
		{
			// like the game: the idle stance is not mixed into an action, only walking and running are
			return poseId == p.getIdlePoseAnimation() || pose == null ? action.animate(m) : action.animate(m, pose);
		}
		return pose != null ? pose.animate(m) : m;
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
		int[] outfit = p.getPlayerComposition().getEquipmentIds();
		if (bodyFaces == null || bodyFacesCount != real.getFaceCount() || !java.util.Arrays.equals(outfit, bodyFacesOutfit))
		{
			bodyFaces = findBodyFaces(real);
			forearmSkin = findForearmSkin(real, outfit[net.runelite.api.kit.KitType.HANDS.getIndex()]);
			bodyFacesOutfit = outfit.clone();
			bodyFacesCount = real.getFaceCount();
			fitted = false;
			amuletVerts = null;
			collar = null;
		}
		if (bodyFaces != null)
		{
			int[][] b = {body.getFaceIndices1(), body.getFaceIndices2(), body.getFaceIndices3()};
			int[][] r = {real.getFaceIndices1(), real.getFaceIndices2(), real.getFaceIndices3()};
			float[] x = real.getVerticesX(), y = real.getVerticesY(), z = real.getVerticesZ();
			for (int f = 0; f < bodyFaces.length; f++)
			{
				for (int c = 0; c < 3 && bodyFaces[f] >= 0; c++)
				{
					int from = r[c][bodyFaces[f]], to = b[c][f];
					at[0][to] = x[from];
					at[1][to] = y[from];
					at[2][to] = z[from];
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

	/** The face colours of the player model we changed, and what they were. */
	private final int[][] changedColors = new int[3][], realColors = new int[3][];

	/**
	 * Puts back the face colours of the player model. The game keeps the model of every outfit and uses it again,
	 * also for the same clothes without the armour, so a face must not stay hidden after the frame.
	 */
	void restoreColors()
	{
		for (int i = 0; i < 3; i++)
		{
			if (changedColors[i] != null)
			{
				System.arraycopy(realColors[i], 0, changedColors[i], 0, changedColors[i].length);
				changedColors[i] = null;
			}
		}
	}

	private void rememberColors(Model real)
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

	/**
	 * The player's own model without the default body under the armour. The body's points stay in the
	 * model, because the game places the gloves and weapon by them; only its faces are not drawn.
	 */
	Model playerWithoutBody(Player p)
	{
		restoreColors(); // it may be asked for more than once a frame
		Model real = readBody(p);
		if (real == null)
		{
			return null;
		}
		rig.update(pts[0], pts[1], pts[2]);
		boolean calm = p.getAnimation() == -1 && p.getPoseAnimation() == p.getIdlePoseAnimation();
		if (bodyFaces != null && (!fitted || (calm && !(amuletCalm && glovesCalm))))
		{
			fitted = true;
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
		placeOwnItems(real);
		rememberColors(real);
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
				coverNeck(real);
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
		if (amuletVerts != null)
		{
			float[] back = rig.chestBack();
			float[] x = real.getVerticesX(), y = real.getVerticesY(), z = real.getVerticesZ();
			for (int i = 0; i < amuletVerts.length; i++)
			{
				int v = amuletVerts[i];
				x[v] += back[0] * amuletMove[i];
				y[v] += back[1] * amuletMove[i];
				z[v] += back[2] * amuletMove[i];
			}
		}
		reserveBounds(real, 0);
		return safe(real) ? real : null; // never hand over a model that would not fit: drawing it stops the client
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
		java.util.TreeSet<Integer> verts = new java.util.TreeSet<>();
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
	private final java.util.Map<java.util.List<Integer>, Ranges> knownRanges = recent(64);
	private final java.util.Map<java.util.List<Integer>, float[][]> knownPoses = recent(400);
	private final java.util.Map<java.util.List<Integer>, int[]> knownItems = recent(64);
	/** Our own copies of the real outfit, posed without the game. */
	private final java.util.Map<java.util.List<Integer>, Model> copies = recent(32);
	/** Per animation, in how many poses our copy was the same as the game's model, or -1 if it once was not. */
	private final java.util.Map<java.util.List<Integer>, Integer> trusted = recent(2000);
	/** In how many poses it must be the same before the game is no longer asked, and what counts as the same. */
	private static final int ENOUGH = 2;
	private static final float SAME = 0.05f;
	/**
	 * Per outfit, the game cycle in which everything is read once more, as parts of new clothes may still
	 * have been downloading; -1 if that is done or not needed.
	 */
	private final java.util.Map<java.util.List<Integer>, Integer> readAgain = recent(64);
	private OutfitLoader loader;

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

	/** What the player really wears in the replaced slots. */
	void realOutfit(int[] slots, int[] parts)
	{
		realSlots = slots;
		realParts = parts;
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
			knownRanges.clear();
			knownPoses.clear();
			knownItems.clear();
			copies.clear();
			trusted.clear();
		}
		int count = faces(p);
		if (!knownRanges.containsKey(key(outfit, count)))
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
			p.getPoseAnimation(), p.getPoseAnimationFrame(), p.getIdlePoseAnimation());
		Ranges r = knownRanges.get(key(outfit, shownCount));
		float[][] known = r == null ? null : knownPoses.get(pose);
		if (known != null)
		{
			shownFaces = r.shown;
			ownAt = known;
			return;
		}
		if (r == null)
		{
			r = new Ranges();
			int[] real = shown.clone();
			for (int i = 0; i < realSlots.length; i++)
			{
				real[realSlots[i]] = realParts[i];
			}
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
			knownRanges.put(key(outfit, shownCount), r);
		}
		shownFaces = r.shown;
		java.util.List<Integer> moves = key(outfit, shownCount, p.getAnimation(), p.getPoseAnimation(), p.getIdlePoseAnimation());
		int trust = trusted.getOrDefault(moves, 0);
		float[][] copied = trust < 0 || r.real == null ? null : fromCopy(p, r);
		if (copied != null && trust >= ENOUGH)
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
				knownPoses.put(pose, ownAt);
				if (copied != null)
				{
					boolean same = same(copied, ownAt);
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

	/** Where the own items are in the real outfit's pose, read from our own copy of it; null if there is none. */
	private float[][] fromCopy(Player p, Ranges r)
	{
		int[] real = p.getPlayerComposition().getEquipmentIds().clone();
		for (int i = 0; i < realSlots.length; i++)
		{
			real[realSlots[i]] = realParts[i];
		}
		hold(real);
		java.util.List<Integer> k = key(real);
		Model copy = copies.get(k);
		if (copy == null)
		{
			copy = loader().load(real);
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
		int[] sizes = loader().faces(parts);
		return sizes == null || count >= 0 && java.util.Arrays.stream(sizes).sum() != count ? null : sizes;
	}

	private OutfitLoader loader()
	{
		if (loader == null)
		{
			loader = new OutfitLoader(client, female);
		}
		return loader;
	}

	/** Some actions put something else in the hands. */
	private void hold(int[] outfit)
	{
		if (action != null)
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
	 * A cape's collar runs around the neck to the front, inside the hood, and sticks out between the hood and
	 * the shoulders. Finds that front part; the rest of the cape stays.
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
		int n = 0;
		for (int f = 0; f < found.length; f++)
		{
			float[] mid = new float[3];
			for (int c = 0; c < 9; c++)
			{
				mid[c % 3] += at[f * 9 + c] / 3;
			}
			float[] q = rig.chestToRest(mid[0], mid[1], mid[2]);
			boolean neck = showHood && q[1] < (female ? COLLAR_BOTTOM + FemaleFit.ARM_DOWN : COLLAR_BOTTOM) && q[2] < COLLAR_BACK;
			// a strap around the chest runs under the armour, so it must not come through
			boolean strap = showBody && q[1] < STRAP_BOTTOM && q[2] < -3 && q[2] > chestFront(q[0], q[1]) - STRAP_ROOM;
			if (neck || strap)
			{
				found[n++] = cape[0] + f;
			}
		}
		return java.util.Arrays.copyOf(found, n);
	}
	/** The front of the collar at rest: above this height and in front of this depth (up and front are negative). */
	private static final float COLLAR_BOTTOM = -153, COLLAR_BACK = 4;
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

	@Override
	public Model getModel()
	{
		Model m = currentModel();
		if (screen != null)
		{
			screen.keep(m, true);
		}
		return toCamera(m);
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

	private Model currentModel()
	{
		Player p = client.getLocalPlayer();
		if (armour == null || p == null)
		{
			return armour;
		}
		readBody(p);
		rig.pose(pts[0], pts[1], pts[2], armour.getVerticesX(), armour.getVerticesY(), armour.getVerticesZ());
		clamp(armour.getVerticesX());
		clamp(armour.getVerticesY());
		clamp(armour.getVerticesZ());
		if (!safe(armour))
		{
			reserveBounds(armour, REACH);
			if (!safe(armour))
			{
				return null; // skip this frame: drawing it stops the client
			}
		}
		// the shape changed: make the renderer upload it again instead of reusing last frame's copy
		armour.setSceneId(0);

		if (fade > 250)
		{
			return null; // gone
		}
		return fade < 4 ? armour : faded();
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
