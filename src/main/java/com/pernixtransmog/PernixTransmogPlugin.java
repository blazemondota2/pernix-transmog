package com.pernixtransmog;

import com.google.inject.Provides;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.util.Set;
import javax.inject.Inject;
import net.runelite.api.Actor;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Model;
import net.runelite.api.ModelData;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.Renderable;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldArea;
import net.runelite.api.events.BeforeRender;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.PlayerChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.kit.KitType;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.callback.RenderCallback;
import net.runelite.client.callback.RenderCallbackManager;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.ui.overlay.OverlayPosition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@PluginDescriptor(
	name = "Pernix Transmog",
	description = "Shows the Zarosian ranger's armour in place of your Masori armour",
	tags = {"transmog", "cosmetic", "masori", "pernix", "fashion"}
)
public class PernixTransmogPlugin extends Plugin
{
	private static final Logger log = LoggerFactory.getLogger(PernixTransmogPlugin.class);

	/** Armour pieces of the Zarosian spiritual ranger (NPC 11291): hood, torso, forearms + hands, legs. */
	static final int[] RANGER_MODELS = {43117, 43142, 43126, 43132};
	/** The forearm piece; its bare hands are hidden so the player's own gloves show. */
	private static final int FOREARMS_MODEL = 43126;
	/** Height below which the forearm piece is only the bare hand. */
	private static final float HAND_TOP = -103;
	/** The eyes lie behind this depth, their glow reaches in front of it. */
	private static final float EYES_FRONT = -18;

	private static final Set<Integer> MASORI_BODIES = Set.of(
		ItemID.MASORI_BODY, ItemID.MASORI_BODY_FORTIFIED, ItemID.BR_MASORI_BODY_FORTIFIED);
	private static final Set<Integer> MASORI_MASKS = Set.of(ItemID.MASORI_MASK, ItemID.MASORI_MASK_FORTIFIED);
	private static final Set<Integer> MASORI_CHAPS = Set.of(
		ItemID.MASORI_CHAPS, ItemID.MASORI_CHAPS_FORTIFIED, ItemID.BR_MASORI_CHAPS_FORTIFIED);

	/** Player parts replaced by the ranger armour (gloves and boots stay the player's own). */
	private static final int[] SLOTS = {
		KitType.HEAD.getIndex(), KitType.HAIR.getIndex(), KitType.JAW.getIndex(), KitType.TORSO.getIndex(),
		KitType.ARMS.getIndex(), KitType.LEGS.getIndex()};

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private ConfigManager configManager;

	@Inject
	private PernixTransmogConfig config;

	@Provides
	PernixTransmogConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(PernixTransmogConfig.class);
	}

	@Inject
	private RenderCallbackManager renderCallbackManager;

	/** Skips the game's own drawing of the player while we draw it (names and hitsplats still show). */
	private final RenderCallback skipPlayer = new RenderCallback()
	{
		@Override
		public boolean addEntity(Renderable renderable, boolean ui)
		{
			// the game asks the same question when it fills the right-click list; everyone belongs in there
			if (ui || !registered || !worldDrawing)
			{
				return true;
			}
			Player p = client.getLocalPlayer();
			if (renderable == p)
			{
				return false;
			}
			if (renderable instanceof Actor && underPlayer((Actor) renderable, p))
			{
				playerCopy.sharedAt = client.getGameCycle();
				return false;
			}
			return true;
		}
	};

	/**
	 * The game draws only one character per tile, you before anyone else. When it is told to skip you it
	 * takes the tile for empty and draws the next one, so apply its rule here: it counts for characters
	 * of one tile that stand exactly in the middle of it.
	 */
	private static boolean underPlayer(Actor other, Player p)
	{
		if (p == null)
		{
			return false;
		}
		LocalPoint a = other.getLocalLocation(), b = p.getLocalLocation();
		return a != null && a.equals(b) && (b.getX() & 127) == 64 && (b.getY() & 127) == 64 && oneTile(other) && oneTile(p);
	}

	/** Closer than this, in any direction, two characters can run through each other (a tile is 128). */
	private static final int APART = 100;
	/** Someone this much nearer to the camera than you belongs in front of you. */
	private static final int IN_FRONT = 45;

	/** About the depth of two characters together. */
	private static final int DEEP = 75;
	/** Never drawn further towards the camera than this; about the height of a character. */
	private static final int MOST_NEARER = 190;

	/** How far you must be drawn towards the camera to lie in front of those you stand partly inside; 0 if there are none. */
	private float nearer(Player p)
	{
		if (!p.getWorldView().isTopLevel())
		{
			return 0;
		}
		float most = 0;
		for (Actor a : p.getWorldView().players())
		{
			most = Math.max(most, nearer(a, p));
		}
		for (Actor a : p.getWorldView().npcs())
		{
			most = Math.max(most, nearer(a, p));
		}
		return most;
	}

	private float nearer(Actor other, Player p)
	{
		LocalPoint a = other == p ? null : other.getLocalLocation(), b = p.getLocalLocation();
		if (a == null || !oneTile(other) || Math.max(Math.abs(a.getX() - b.getX()), Math.abs(a.getY() - b.getY())) >= APART)
		{
			return 0;
		}
		double cx = client.getCameraX() - b.getX(), cy = client.getCameraY() - b.getY(), far = Math.hypot(cx, cy);
		double front = far < 1 ? 0 : ((a.getX() - b.getX()) * cx + (a.getY() - b.getY()) * cy) / far; // how much nearer to the camera they are
		if (front >= IN_FRONT)
		{
			return 0;
		}
		// seen from above, the way through two characters is longer than they are deep
		double up = Perspective.getTileHeight(client, b, p.getWorldView().getPlane()) - 100 - client.getCameraZ();
		double slant = Math.hypot(far, up) / Math.max(1, far);
		return (float) Math.min(MOST_NEARER, Math.max(0, front + DEEP) * slant);
	}

	private static boolean oneTile(Actor a)
	{
		WorldArea area = a.getWorldArea();
		return area != null && area.getWidth() == 1;
	}

	private TorsoController armour;
	private PlayerController playerCopy;
	private boolean registered;
	/** What the player really wears in the replaced slots, so it can be put back, and what we put there. */
	private int[] hidden, written;
	/** Whether the player's real outfit is in place now, as it is whenever the world is not being drawn. */
	private boolean released;
	/** Whether the game is drawing the world now. */
	private boolean worldDrawing;
	private EquipmentScreen equipmentScreen;
	@Inject
	private OverlayManager overlayManager;

	/**
	 * Runs right after the world is drawn, to put the real outfit back. The game copies the outfit for its
	 * screens, such as the equipment stats, and must not get the default body from under the armour.
	 */
	private final Overlay afterScene = new Overlay()
	{
		{
			setPosition(OverlayPosition.DYNAMIC);
			setLayer(OverlayLayer.ABOVE_SCENE);
		}

		@Override
		public Dimension render(Graphics2D g)
		{
			worldDrawing = false;
			if (armour != null)
			{
				armour.restoreColors();
			}
			putBack();
			return null;
		}
	};

	private void putBack()
	{
		Player p = client.getLocalPlayer();
		if (released || hidden == null || written == null || p == null || p.getPlayerComposition() == null)
		{
			return;
		}
		int[] eq = p.getPlayerComposition().getEquipmentIds();
		for (int i = 0; i < SLOTS.length; i++)
		{
			if (eq[SLOTS[i]] != written[i])
			{
				return; // a new appearance from the game
			}
		}
		released = true;
		if (java.util.Arrays.equals(hidden, written))
		{
			return; // no Masori worn, so nothing was replaced
		}
		for (int i = 0; i < SLOTS.length; i++)
		{
			eq[SLOTS[i]] = hidden[i];
		}
		// not telling the game: it would forget the model we show, and need milliseconds to make it again
		// next frame. Its screens copy the parts and work out the rest themselves.
	}

	/** The outfit we last told the game about, which it draws until told otherwise; null if it is the one it set itself. */
	private int[] told;
	/** Whether the game set the appearance since the last frame. */
	private boolean newLook;

	/**
	 * Tells the game to draw the outfit that is in place now. Only when needed: for some characters the game
	 * forgets the finished model every time it is told, even if nothing changed.
	 */
	private void tell(PlayerComposition comp, boolean ours)
	{
		if (comp == null || (told == null ? !ours : java.util.Arrays.equals(told, comp.getEquipmentIds())))
		{
			return;
		}
		TorsoController.tell(comp);
		told = ours ? comp.getEquipmentIds().clone() : null;
	}

	@Subscribe
	public void onPlayerChanged(PlayerChanged e)
	{
		if (e.getPlayer() == client.getLocalPlayer())
		{
			told = null; // the game set the outfit
			newLook = true;
		}
	}

	/** Which Masori pieces are worn, so shown as Pernix; otherwise the player's own item shows. */
	private boolean hood, body, legs;

	@Override
	protected void startUp()
	{
		renderCallbackManager.register(skipPlayer);
		equipmentScreen = new EquipmentScreen(client);
		overlayManager.add(equipmentScreen);
		overlayManager.add(afterScene);
	}

	@Override
	protected void shutDown()
	{
		renderCallbackManager.unregister(skipPlayer);
		overlayManager.remove(equipmentScreen);
		overlayManager.remove(afterScene);
		clientThread.invoke(() ->
		{
			equipmentScreen.restore();
			restoreParts();
			removeArmour();
			armour = null;
			buildFailed = false;
			nextTry = 0;
		});
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged e)
	{
		if (e.getGameState() != GameState.LOGGED_IN)
		{
			removeArmour();
			if (e.getGameState() == GameState.LOGIN_SCREEN || e.getGameState() == GameState.HOPPING)
			{
				hidden = null;
				told = null;
				released = false; // while the map loads we keep our appearance, so keep the real one too
			}
		}
	}

	@Subscribe
	public void onBeforeRender(BeforeRender e)
	{
		worldDrawing = true;
		Player p = client.getLocalPlayer();
		PlayerComposition comp = p == null ? null : p.getPlayerComposition();
		if (client.getGameState() != GameState.LOGGED_IN || comp == null || client.getItemContainer(InventoryID.WORN) == null)
		{
			removeArmour();
			tell(comp, false);
			return;
		}

		int[] eq = comp.getEquipmentIds();
		int[] now = new int[SLOTS.length];
		for (int i = 0; i < SLOTS.length; i++)
		{
			now[i] = eq[SLOTS[i]];
		}
		// between frames the real outfit is in place, see AfterScene
		boolean same = java.util.Arrays.equals(now, released ? hidden : written);
		boolean fromGame = released || newLook || !same;
		released = false;
		if (hidden == null || newLook || !same)
		{
			hidden = now; // new appearance from the game: remember it so it can be put back
		}
		newLook = false;
		// by the appearance alone: the worn items can arrive a few frames before or after it
		hood = wears(hidden, KitType.HEAD, MASORI_MASKS);
		body = wears(hidden, KitType.TORSO, MASORI_BODIES);
		legs = wears(hidden, KitType.LEGS, MASORI_CHAPS);
		learnJaw(comp.isFemale(), fromGame);
		boolean creature = comp.getTransformedNpcId() != -1; // as by a monkey greegree
		if ((hood || body || legs) && (creature || !armourReady(comp.isFemale())))
		{
			hood = body = legs = false; // leave everything to the game, also until all is downloaded
		}
		int[] want = wanted(comp.isFemale());
		if (!java.util.Arrays.equals(want, now))
		{
			for (int i = 0; i < SLOTS.length; i++)
			{
				eq[SLOTS[i]] = want[i];
			}
		}
		tell(comp, hood || body || legs);
		written = want;
		equipmentScreen.prepare(hood || body || legs);
		if (hood || body || legs)
		{
			showArmour(p);
		}
		else
		{
			removeArmour();
		}
	}

	private static boolean wears(int[] outfit, KitType slot, Set<Integer> items)
	{
		for (int i = 0; i < SLOTS.length; i++)
		{
			if (SLOTS[i] == slot.getIndex())
			{
				return items.contains(outfit[i] - PlayerComposition.ITEM_OFFSET);
			}
		}
		return false;
	}

	/** The player's own chin and beard kit, or -1 if not known; a full helmet hides it, so it is remembered. */
	private int jaw = -1;
	private String jawKey;
	private java.util.concurrent.ScheduledFuture<?> jawSave;
	@Inject
	private java.util.concurrent.ScheduledExecutorService executor;
	/** The chin and beard kit the armour was built with. */
	private int builtJaw;
	private boolean builtFemale;

	private void learnJaw(boolean female, boolean fromGame)
	{
		String key = configManager.getRSProfileKey() + (female ? " jawFemale" : " jawMale");
		if (!key.equals(jawKey))
		{
			jawKey = key;
			Integer saved = configManager.getRSProfileConfiguration(PernixTransmogConfig.GROUP, female ? "jawFemale" : "jawMale", Integer.class);
			jaw = saved == null ? -1 : saved;
		}
		for (int i = 0; i < SLOTS.length && fromGame; i++) // otherwise it may be the chin we put there
		{
			int kit = hidden[i] - PlayerComposition.KIT_OFFSET;
			if (SLOTS[i] == KitType.JAW.getIndex() && kit >= 0 && hidden[i] < PlayerComposition.ITEM_OFFSET && kit != jaw)
			{
				jaw = kit;
				configManager.setRSProfileConfiguration(PernixTransmogConfig.GROUP, female ? "jawFemale" : "jawMale", kit);
				if (jawSave != null)
				{
					jawSave.cancel(false);
				}
				// RuneLite writes settings when it closes; after a crash an old beard would come back
				jawSave = executor.schedule(configManager::sendConfig, 3, java.util.concurrent.TimeUnit.SECONDS);
			}
		}
	}

	private int[] bodyKits(boolean female)
	{
		int[] kits = (female ? KitLoader.FEMALE_BODY : KitLoader.MALE_BODY).clone();
		kits[1] = jaw >= 0 ? jaw : kits[1];
		return kits;
	}

	private boolean ownFace()
	{
		return config.cowlFace() == PernixTransmogConfig.CowlFace.OWN;
	}

	/** Values for the replaced slots: the default body under the armour, or the player's own where no Pernix is worn. */
	private int[] wanted(boolean female)
	{
		int[] w = hidden.clone();
		int[] kits = bodyKits(female);
		for (int i = 0; i < SLOTS.length; i++)
		{
			int s = SLOTS[i], kit;
			if (s == KitType.HEAD.getIndex() || s == KitType.HAIR.getIndex() || s == KitType.JAW.getIndex())
			{
				if (!hood)
				{
					continue;
				}
				kit = s == KitType.HAIR.getIndex() ? kits[0] : s == KitType.JAW.getIndex() ? kits[1] : -1; // the hood follows this head
			}
			else if (s == KitType.LEGS.getIndex())
			{
				if (!legs)
				{
					continue;
				}
				kit = kits[4];
			}
			else
			{
				if (!body)
				{
					continue;
				}
				kit = s == KitType.TORSO.getIndex() ? kits[2] : kits[3];
			}
			w[i] = kit < 0 ? 0 : PlayerComposition.KIT_OFFSET + kit;
		}
		return w;
	}

	/** Makes the armour if needed. False while the game is still downloading parts of it; then it is tried again. */
	private boolean armourReady(boolean female)
	{
		if (builtJaw != jaw || builtFemale != female)
		{
			removeArmour();
			armour = null; // the armour follows a body of this kind and with this chin, so make it again
			builtJaw = jaw;
			builtFemale = female;
			buildFailed = false;
			nextTry = 0;
		}
		if (armour == null && !buildFailed && client.getGameCycle() >= nextTry)
		{
			nextTry = client.getGameCycle() + RETRY;
			armour = buildArmour(female);
			if (armour != null)
			{
				armour.screen = equipmentScreen;
				playerCopy = new PlayerController(client, armour);
				playerCopy.setRadius(60);
			}
		}
		return armour != null;
	}

	private void showArmour(Player p)
	{
		armour.show(hood, body, legs, ownFace());
		armour.realOutfit(SLOTS, hidden);
		LocalPoint lp = p.getLocalLocation();
		int plane = p.getWorldView().getPlane();
		armour.setLocation(lp, plane);
		// like the game: on a slope a character stands on the highest ground under its feet
		// and some stances and actions are drawn a little higher
		armour.setZ(Perspective.getFootprintTileHeight(client, lp, plane, p.getFootprintSize()) - p.getAnimationHeightOffset());
		armour.setOrientation(p.getCurrentOrientation());
		playerCopy.setLocation(lp, plane);
		playerCopy.setZ(armour.getZ());
		playerCopy.setOrientation(armour.getOrientation());
		armour.nearer = nearer(p);
		if (!registered)
		{
			client.registerRuneLiteObject(armour);
			client.registerRuneLiteObject(playerCopy);
			registered = true;
		}
	}

	private TorsoController buildArmour(boolean female)
	{
		// the ranger armour, with its bare hands hidden so the player's own gloves show
		ModelData[] parts = new ModelData[RANGER_MODELS.length];
		int handStart = 0, handEnd = 0, faces = 0;
		int[] pieceEnd = new int[parts.length];
		for (int i = 0; i < parts.length; i++)
		{
			parts[i] = client.loadModelData(RANGER_MODELS[i]);
			if (parts[i] == null)
			{
				return null;
			}
			if (RANGER_MODELS[i] == FOREARMS_MODEL)
			{
				handStart = faces;
				handEnd = faces + parts[i].getFaceCount();
			}
			faces += parts[i].getFaceCount();
			pieceEnd[i] = faces;
		}
		ModelData merged = client.mergeModels(parts).cloneColors().cloneVertices();
		short[] colors = merged.getFaceColors();
		int[] m1 = merged.getFaceIndices1(), m2 = merged.getFaceIndices2(), m3 = merged.getFaceIndices3();
		float[] mx = merged.getVerticesX(), my = merged.getVerticesY(), mz = merged.getVerticesZ();
		boolean[] mask = new boolean[colors.length], glow = new boolean[colors.length], eyes = new boolean[colors.length], lining = new boolean[colors.length];
		for (int f = 0, i = 0; f < colors.length; f++)
		{
			while (i < pieceEnd.length - 1 && f >= pieceEnd[i])
			{
				i++;
			}
			int a = m1[f], b = m2[f], c = m3[f];
			if (i == ArmourRig.HOOD)
			{
				int color = colors[f] & 0xFFFF;
				mask[f] = PernixColors.mask(color, (my[a] + my[b] + my[c]) / 3);
				// the eyes lie flat on the mask; the glow is layers standing out in front of them
				eyes[f] = PernixColors.glows(color) && Math.min(mz[a], Math.min(mz[b], mz[c])) > EYES_FRONT;
				glow[f] = PernixColors.glows(color) && !eyes[f];
			}
			lining[f] = i == ArmourRig.HOOD && PernixColors.lining(colors[f] & 0xFFFF);
			colors[f] = (short) PernixColors.recolor(i, colors[f] & 0xFFFF,
				(mx[a] + mx[b] + mx[c]) / 3, (my[a] + my[b] + my[c]) / 3, (mz[a] + mz[b] + mz[c]) / 3);
		}
		merged = merged.cloneTransparencies(true);
		byte[] clear = merged.getFaceTransparencies();
		for (int f = 0; f < eyes.length && clear != null; f++)
		{
			clear[f] = eyes[f] ? 0 : clear[f];
		}
		Model armourModel = merged.light(64, 850, -30, -50, -30);
		Model fadingModel = merged.cloneTransparencies(true).light(64, 850, -30, -50, -30);
		ModelData linedData = merged.cloneColors();
		for (int f = 0; f < lining.length; f++)
		{
			if (lining[f])
			{
				linedData.getFaceColors()[f] = (short) PernixColors.LINING;
			}
		}
		Model linedModel = linedData.light(64, 850, -30, -50, -30);
		int[] c3 = armourModel.getFaceColors3();
		for (int f = 0; f < Math.min(eyes.length, c3.length); f++)
		{
			if (eyes[f])
			{
				armourModel.getFaceColors1()[f] = fadingModel.getFaceColors1()[f] = PernixColors.EYES;
				c3[f] = -1; // one flat colour, without light and shadow
			}
			else if (glow[f])
			{
				c3[f] = -2; // not drawn
			}
		}
		int[] a1 = armourModel.getFaceIndices1(), a2 = armourModel.getFaceIndices2(), a3 = armourModel.getFaceIndices3();
		float[] ay = armourModel.getVerticesY();
		int[] piece = new int[armourModel.getVerticesCount()];
		int[] facePiece = new int[armourModel.getFaceCount()];
		for (int i = parts.length - 1, f = Math.min(faces, armourModel.getFaceCount()) - 1; f >= 0; f--)
		{
			while (i > 0 && f < pieceEnd[i - 1])
			{
				i--;
			}
			facePiece[f] = i;
			piece[a1[f]] = piece[a2[f]] = piece[a3[f]] = i; // RANGER_MODELS order matches the ArmourRig pieces
			if (f >= handStart && f < handEnd && Math.min(ay[a1[f]], Math.min(ay[a2[f]], ay[a3[f]])) > HAND_TOP)
			{
				c3[f] = -2; // not drawn
			}
		}

		// an invisible default player body, rigged to the player skeleton, that the armour follows
		// kits are hair, jaw, torso, arms, legs; remember which body part each body face belongs to
		int[][] perKit = KitLoader.modelIdsPerKit(client, bodyKits(female));
		if (perKit == null)
		{
			return null;
		}
		int[] kitRegion = {ArmourRig.HEAD, ArmourRig.HEAD, ArmourRig.TORSO, ArmourRig.ARMS, ArmourRig.LEGS};
		java.util.List<ModelData> kit = new java.util.ArrayList<>();
		java.util.List<Integer> kitFaceRegion = new java.util.ArrayList<>();
		java.util.List<Integer> kitOfFace = new java.util.ArrayList<>();
		for (int k = 0; k < perKit.length; k++)
		{
			if (perKit[k] == null)
			{
				continue;
			}
			for (int id : perKit[k])
			{
				ModelData md = client.loadModelData(id);
				if (md == null)
				{
					return null;
				}
				kit.add(md);
				for (int f = 0; f < md.getFaceCount(); f++)
				{
					kitFaceRegion.add(kitRegion[k]);
					kitOfFace.add(k);
				}
			}
		}
		Model body = client.mergeModels(kit.toArray(new ModelData[0])).light();
		if (kitFaceRegion.size() != body.getFaceCount())
		{
			log.warn("unexpected body: {} faces, expected {}", body.getFaceCount(), kitFaceRegion.size());
			buildFailed = true;
			return null;
		}
		int[] faceRegion = kitFaceRegion.stream().mapToInt(Integer::intValue).toArray();

		TorsoController c = new TorsoController(client);
		c.setup(armourModel, fadingModel, linedModel, piece, facePiece, mask, lining, body, faceRegion, kitOfFace.stream().mapToInt(Integer::intValue).toArray(), female, bodyKits(female)[1]);
		c.setRadius(60);
		return c;
	}

	/** Trying again would not help. */
	private boolean buildFailed;
	/** Game cycles (of 20 ms) between two tries, and the cycle of the next one. */
	private static final int RETRY = 10;
	private int nextTry;

	private void removeArmour()
	{
		if (armour != null)
		{
			armour.restoreColors();
		}
		if (registered && armour != null)
		{
			client.removeRuneLiteObject(armour);
			client.removeRuneLiteObject(playerCopy);
		}
		registered = false;
	}

	private void restoreParts()
	{
		Player p = client.getLocalPlayer();
		if (hidden == null || p == null || p.getPlayerComposition() == null)
		{
			return;
		}
		int[] eq = p.getPlayerComposition().getEquipmentIds();
		boolean ours = written != null;
		for (int i = 0; i < SLOTS.length && ours; i++)
		{
			ours = eq[SLOTS[i]] == written[i];
		}
		if (ours)
		{
			for (int i = 0; i < SLOTS.length; i++)
			{
				eq[SLOTS[i]] = hidden[i];
			}
		}
		tell(p.getPlayerComposition(), false);
		hidden = null;
		released = false;
	}
}
