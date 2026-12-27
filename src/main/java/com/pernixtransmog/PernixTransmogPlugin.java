package com.pernixtransmog;

import com.google.inject.Provides;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import net.runelite.api.Actor;
import net.runelite.api.ActorSpotAnim;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Model;
import net.runelite.api.ModelData;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.Renderable;
import net.runelite.api.WorldType;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldArea;
import net.runelite.api.events.BeforeRender;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.PlayerChanged;
import net.runelite.api.events.PostClientTick;
import net.runelite.api.events.PostItemComposition;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.kit.KitType;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.callback.RenderCallback;
import net.runelite.client.callback.RenderCallbackManager;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.party.PartyService;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.ui.overlay.OverlayPosition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@PluginDescriptor(
	name = "Pernixify",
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
	static final float HAND_TOP = -103;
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
			if (ui || !worldDrawing || !(renderable instanceof Actor))
			{
				return true;
			}
			if (renderable instanceof Player)
			{
				LocalPoint at = ((Player) renderable).getLocalLocation();
				if (centred(at))
				{
					asked.putIfAbsent(at, (Player) renderable);
				}
			}
			if (me != null && me.registered && drawn((Actor) renderable, me))
			{
				if (renderable != me.player)
				{
					me.copy.sharedAt = client.getGameCycle();
				}
				return false;
			}
			Wearer w = others.isEmpty() ? null : others.get(renderable);
			if (w != null)
			{
				return !w.covered && !w.registered;
			}
			// one that is drawn by us takes the tile, see underPlayer; there can be hundreds of characters, so look it up
			LocalPoint at = tiles.isEmpty() ? null : ((Actor) renderable).getLocalLocation();
			return at == null || !centred(at) || !tiles.contains(at) || !oneTile((Actor) renderable);
		}
	};

	/** The tiles in the middle of which someone else stands whom we draw. */
	private final Set<LocalPoint> tiles = new HashSet<>();
	/** On each tile the player the game wanted to draw first, so the one it shows there: in this frame and the last. */
	private Map<LocalPoint, Player> asked = new HashMap<>(), askedBefore = new HashMap<>();

	/** Whether our drawing of a player takes the place of this character. */
	private static boolean drawn(Actor actor, Wearer w)
	{
		return actor == w.player || underPlayer(actor, w.player);
	}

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
		return a != null && a.equals(b) && centred(b) && oneTile(other) && oneTile(p);
	}

	private static boolean centred(LocalPoint p)
	{
		return p != null && (p.getX() & 127) == 64 && (p.getY() & 127) == 64;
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

	private PernixItems items;
	/** For your necklace and quiver while you wear no Pernix; with it, the armour does this. */
	private PurpleItems purple;
	/** You, and the others shown in Pernix. */
	private Wearer me;
	private final Map<Player, Wearer> others = new HashMap<>();
	/** Armour of others who left, to use again: making it takes milliseconds. */
	private final List<Wearer> spare = new ArrayList<>();
	private TorsoController.Shared shared = new TorsoController.Shared();
	@Inject
	private PartyService party;
	/** Whether the game is drawing the world now. */
	private boolean worldDrawing;
	private EquipmentScreen equipmentScreen;
	private BelowPlayer belowPlayer;
	@Inject
	private PluginManager pluginManager;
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
			purple.restore();
			shared.restoreColors();
			if (me != null)
			{
				putBack(me);
			}
			others.values().forEach(PernixTransmogPlugin::putBack);
			return null;
		}
	};

	private static void putBack(Wearer w)
	{
		PlayerComposition comp = w.player.getPlayerComposition();
		if (w.released || w.hidden == null || w.written == null || comp == null)
		{
			return;
		}
		int[] eq = comp.getEquipmentIds();
		if (w.fresh != null)
		{
			letGo(w, eq);
			return;
		}
		for (int i = 0; i < SLOTS.length; i++)
		{
			if (eq[SLOTS[i]] != w.written[i])
			{
				return; // a new appearance from the game
			}
		}
		w.released = true;
		if (java.util.Arrays.equals(w.hidden, w.written))
		{
			return; // no Masori worn, so nothing was replaced
		}
		for (int i = 0; i < SLOTS.length; i++)
		{
			eq[SLOTS[i]] = w.hidden[i];
		}
		// not telling the game: it would forget the model we show, and need milliseconds to make it again
		// next frame. Its screens copy the parts and work out the rest themselves.
	}

	/**
	 * Tells the game to draw the outfit that is in place now. Only when needed: for some characters the game
	 * forgets the finished model every time it is told, even if nothing changed.
	 */
	private static void tell(Wearer w, PlayerComposition comp, boolean ours)
	{
		if (comp == null || (w.told == null ? !ours : java.util.Arrays.equals(w.told, comp.getEquipmentIds())))
		{
			return;
		}
		TorsoController.tell(comp);
		w.told = ours ? comp.getEquipmentIds().clone() : null;
	}

	@Subscribe
	public void onPlayerChanged(PlayerChanged e)
	{
		learnJaw(e.getPlayer());
		Wearer w = me != null && e.getPlayer() == me.player ? me : others.get(e.getPlayer());
		if (w != null)
		{
			w.told = null; // the game set the outfit
			w.fresh = null;
			w.newLook = true;
		}
	}

	@Override
	protected void startUp()
	{
		renderCallbackManager.register(skipPlayer);
		equipmentScreen = new EquipmentScreen(client);
		overlayManager.add(equipmentScreen);
		overlayManager.add(afterScene);
		belowPlayer = new BelowPlayer(client, pluginManager, configManager);
		overlayManager.add(belowPlayer);
		items = new PernixItems(client);
		purple = new PurpleItems(client);
		clientThread.invoke(() -> items.show(config.pernixItems()));
	}

	@Override
	protected void shutDown()
	{
		renderCallbackManager.unregister(skipPlayer);
		overlayManager.remove(equipmentScreen);
		overlayManager.remove(afterScene);
		overlayManager.remove(belowPlayer);
		clientThread.invoke(() ->
		{
			equipmentScreen.restore();
			purple.restore();
			shared.restoreColors();
			dropOthers();
			if (me != null)
			{
				restoreParts(me);
				removeArmour(me);
			}
			me = null;
			spare.clear();
			asked.clear();
			askedBefore.clear();
			shared = new TorsoController.Shared();
			buildFailed = false;
			items.show(false);
		});
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged e)
	{
		if (e.getGroup().equals(PernixTransmogConfig.GROUP) && e.getKey().equals("pernixItems"))
		{
			clientThread.invoke(() -> items.show(config.pernixItems()));
		}
	}

	@Subscribe
	public void onPostItemComposition(PostItemComposition e)
	{
		items.rename(e.getItemComposition());
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged e)
	{
		if (e.getGameState() != GameState.LOGGED_IN)
		{
			boolean left = e.getGameState() == GameState.LOGIN_SCREEN || e.getGameState() == GameState.HOPPING;
			if (left)
			{
				dropOthers();
			}
			others.values().forEach(this::removeArmour);
			if (me != null)
			{
				removeArmour(me);
			}
			if (left && me != null)
			{
				me.hidden = null;
				me.told = null;
				me.released = false; // while the map loads we keep our appearance, so keep the real one too
			}
		}
	}

	/** Animation smoothing goes by how long a frame has been shown, which only shows by looking every game cycle; also while it is off, to be right at once when it is turned on. */
	@Subscribe
	public void onPostClientTick(PostClientTick e)
	{
		if (me != null && me.registered)
		{
			me.armour.watchFrames();
		}
		for (Wearer w : others.values())
		{
			if (w.registered)
			{
				w.armour.watchFrames();
			}
		}
	}

	@Subscribe
	public void onBeforeRender(BeforeRender e)
	{
		worldDrawing = true;
		purple.restore();
		Map<LocalPoint, Player> old = askedBefore;
		askedBefore = asked;
		asked = old;
		asked.clear();
		if (client.getGameState() == GameState.LOGGED_IN)
		{
			items.paint();
		}
		Player p = client.getLocalPlayer();
		if (p != null && (me == null || me.player != p))
		{
			Wearer before = me;
			me = new Wearer(p, true);
			if (before != null)
			{
				removeArmour(before);
				take(me, before);
			}
		}
		PlayerComposition comp = p == null ? null : p.getPlayerComposition();
		if (client.getGameState() != GameState.LOGGED_IN || comp == null || client.getItemContainer(InventoryID.WORN) == null)
		{
			dropOthers();
			if (me != null)
			{
				removeArmour(me);
				tell(me, comp, false);
			}
			return;
		}
		dress(me);
		equipmentScreen.prepare(me.any());
		dressOthers(p);
		if (config.purpleItems() && !me.any())
		{
			purple.paint(p);
		}
	}

	/** For how many game cycles someone keeps the real clothes if the game does not show the body under the armour. */
	private static final int REST = 100;

	/** Puts the default body in place of a player's Masori and shows the armour over it. */
	private void dress(Wearer w)
	{
		PlayerComposition comp = w.player.getPlayerComposition();
		int[] eq = comp.getEquipmentIds();
		letGo(w, eq);
		int[] now = new int[SLOTS.length];
		for (int i = 0; i < SLOTS.length; i++)
		{
			now[i] = eq[SLOTS[i]];
		}
		// between frames the real outfit is in place, see AfterScene
		boolean same = java.util.Arrays.equals(now, w.released ? w.hidden : w.written);
		boolean fromGame = w.released || w.newLook || !same;
		w.released = false;
		if (w.hidden == null || w.newLook || !same)
		{
			w.hidden = now; // new appearance from the game: remember it so it can be put back
		}
		w.newLook = false;
		// by the appearance alone: the worn items can arrive a few frames before or after it
		w.hood = wears(w.hidden, KitType.HEAD, MASORI_MASKS);
		w.body = wears(w.hidden, KitType.TORSO, MASORI_BODIES);
		w.legs = wears(w.hidden, KitType.LEGS, MASORI_CHAPS);
		if (w.me)
		{
			learnJaw(comp.isFemale(), fromGame);
		}
		boolean creature = comp.getTransformedNpcId() != -1; // as by a monkey greegree
		if (w.armour != null && w.armour.lost)
		{
			w.armour.lost = false;
			w.restUntil = client.getGameCycle() + REST;
		}
		boolean resting = client.getGameCycle() < w.restUntil;
		if (w.any() && (creature || resting || !armourReady(w, comp.isFemale())))
		{
			w.hood = w.body = w.legs = false; // leave everything to the game, also until all is downloaded
		}
		int[] real = eq.clone();
		boolean late = !java.util.Arrays.equals(real, w.lastReal) && !downloaded(w, comp, creature);
		if (late && w.last == null)
		{
			w.hood = w.body = w.legs = false; // the game shows the outfit when it has it
		}
		int[] want = wanted(w, comp.isFemale());
		if (!java.util.Arrays.equals(want, now))
		{
			for (int i = 0; i < SLOTS.length; i++)
			{
				eq[SLOTS[i]] = want[i];
			}
		}
		int[] worn = w.hidden;
		if (late && w.last != null && w.armour != null)
		{
			// the game would draw the outfit before this one, and all that is read from it would be wrong
			w.fresh = real;
			System.arraycopy(w.last, 0, eq, 0, eq.length);
			worn = w.lastHidden;
			w.hood = w.lastHood;
			w.body = w.lastBody;
			w.legs = w.lastLegs;
		}
		else if (w.any())
		{
			w.last = eq.clone();
			w.lastReal = real;
			w.lastHidden = w.hidden;
			w.lastHood = w.hood;
			w.lastBody = w.body;
			w.lastLegs = w.legs;
		}
		else
		{
			w.last = w.lastReal = null;
		}
		tell(w, comp, w.any());
		w.written = want;
		if (w.any())
		{
			showArmour(w, worn);
		}
		else
		{
			removeArmour(w);
		}
	}

	/** The game cycle from which the next newcomer may be dressed. */
	private int nextNew;
	/** Newcomers whose clothes the game is still downloading, and since which game cycle; after a while they are shown anyway. */
	private final Map<Player, Integer> waiting = new java.util.HashMap<>();
	private static final int MOST_WAIT = 250;
	/** At most this many others are shown in Pernix, as each costs a little of the frame rate. */
	private static final int MOST_OTHERS = 60;
	/** With animation smoothing on, the armour of this many of the nearest others is as smooth as yours; of the rest a bit less. */
	private static final int MOST_SMOOTH = 30;

	private Set<Player> nearest(Player p, List<Player> found)
	{
		if (found.size() <= MOST_SMOOTH || client.getAnimationInterpolationFilter() == null)
		{
			return new HashSet<>(found);
		}
		LocalPoint at = p.getLocalLocation();
		List<Player> near = new ArrayList<>(found);
		near.sort(Comparator.comparingInt(o -> at.distanceTo(o.getLocalLocation())));
		return new HashSet<>(near.subList(0, MOST_SMOOTH));
	}

	private void dressOthers(Player p)
	{
		PernixTransmogConfig.Who who = config.who();
		if (who == PernixTransmogConfig.Who.ME || who == PernixTransmogConfig.Who.PARTY && !party.isInParty()
			|| who == PernixTransmogConfig.Who.EVERYONE && fighting())
		{
			dropOthers();
			return;
		}
		List<Player> found = new ArrayList<>();
		Set<LocalPoint> taken = new HashSet<>();
		taken.add(p.getLocalLocation());
		WorldView top = client.getTopLevelWorldView(), mine = p.getWorldView();
		find(top, p, who, taken, found);
		if (mine != top)
		{
			find(mine, p, who, taken, found);
		}
		if (found.size() > others.size() || found.size() > MOST_OTHERS)
		{
			LocalPoint at = p.getLocalLocation();
			// who is shown already stays, or people would change clothes all the time while walking through a crowd
			found.sort(Comparator.<Player>comparingInt(o -> others.containsKey(o) ? 0 : 1)
				.thenComparingInt(o -> at.distanceTo(o.getLocalLocation())));
			found = found.subList(0, Math.min(found.size(), MOST_OTHERS));
		}
		Set<Player> keep = new HashSet<>(found), near = nearest(p, found);
		for (Iterator<Wearer> i = others.values().iterator(); i.hasNext(); )
		{
			Wearer w = i.next();
			if (!keep.contains(w.player))
			{
				i.remove();
				drop(w);
			}
		}
		waiting.keySet().retainAll(keep);
		tiles.clear();
		boolean busy = false;
		for (Player o : found)
		{
			int now = client.getGameCycle();
			if (!others.containsKey(o))
			{
				if (now < nextNew || busy)
				{
					continue; // one after another: the game must make a new model for each
				}
				int ready = TorsoController.prepare(client, shared, o.getPlayerComposition());
				if (ready < 0 && now - waiting.computeIfAbsent(o, k -> now) < MOST_WAIT)
				{
					continue;
				}
				if (ready == 0)
				{
					busy = true;
					continue;
				}
				waiting.remove(o);
				nextNew = now + 1;
			}
			Wearer w = others.computeIfAbsent(o, k -> new Wearer(k, false));
			if (w.covered)
			{
				removeArmour(w); // often only for a moment, while walking past
			}
			else
			{
				dress(w);
				if (w.armour != null)
				{
					w.armour.every = near.contains(o) ? 1 : 2;
				}
				LocalPoint at = w.registered ? o.getLocalLocation() : null;
				if (at != null && centred(at) && oneTile(o))
				{
					tiles.add(at);
				}
			}
		}
	}

	/** Finds the others in Masori who may be shown in Pernix. On a shared tile the game draws only the first one. */
	private void find(WorldView wv, Player p, PernixTransmogConfig.Who who, Set<LocalPoint> taken, List<Player> found)
	{
		if (wv == null)
		{
			return;
		}
		for (Player o : wv.players())
		{
			PlayerComposition comp = o == null || o == p ? null : o.getPlayerComposition();
			LocalPoint at = comp == null ? null : o.getLocalLocation();
			if (at == null)
			{
				continue;
			}
			Wearer w = others.get(o);
			boolean covered = false;
			if (centred(at))
			{
				Player first = askedBefore.get(at);
				boolean stillThere = first != null && first != o && at.equals(first.getLocalLocation()) && first.getPlayerComposition() != null;
				covered = stillThere || !taken.add(at);
			}
			if (w != null)
			{
				w.covered = covered;
			}
			else if (covered)
			{
				continue;
			}
			int[] eq = comp.getEquipmentIds();
			boolean masori = w != null && !w.released && w.any() || worn(eq, KitType.HEAD, MASORI_MASKS)
				|| worn(eq, KitType.TORSO, MASORI_BODIES) || worn(eq, KitType.LEGS, MASORI_CHAPS);
			if (masori && (who == PernixTransmogConfig.Who.EVERYONE
				|| o.getName() != null && party.getMemberByDisplayName(o.getName()) != null))
			{
				found.add(o);
			}
		}
	}

	private static boolean worn(int[] eq, KitType slot, Set<Integer> items)
	{
		return items.contains(eq[slot.getIndex()] - PlayerComposition.ITEM_OFFSET);
	}

	/** Where players fight each other it matters what someone really wears, so strangers keep their own look there. */
	private boolean fighting()
	{
		return client.getVarbitValue(VarbitID.INSIDE_WILDERNESS) == 1 || client.getVarbitValue(VarbitID.PVP_AREA_CLIENT) == 1
			|| WorldType.isPvpWorld(client.getWorldType());
	}

	private void dropOthers()
	{
		tiles.clear();
		others.values().forEach(this::drop);
		others.clear();
		waiting.clear();
	}

	/** Gives someone their own look back, and keeps the armour for the next one. */
	private void drop(Wearer w)
	{
		restoreParts(w);
		removeArmour(w);
		if (w.armour != null && spare.size() < MOST_OTHERS)
		{
			spare.add(w);
		}
	}

	/** Uses the armour made for someone else. */
	private static void take(Wearer w, Wearer from)
	{
		w.armour = from.armour;
		w.copy = from.copy;
		w.builtJaw = from.builtJaw;
		w.builtFemale = from.builtFemale;
		w.builtRanger = from.builtRanger;
		if (w.armour != null)
		{
			w.armour.wornBy(w.player);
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
			int kit = me.hidden[i] - PlayerComposition.KIT_OFFSET;
			if (SLOTS[i] == KitType.JAW.getIndex() && kit >= 0 && me.hidden[i] < PlayerComposition.ITEM_OFFSET && kit != jaw)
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

	/** Chin and beard kits of others, by name, for as long as the game runs. */
	private final Map<String, Integer> jaws = new java.util.LinkedHashMap<String, Integer>(16, 0.75f, true)
	{
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest)
		{
			return size() > 2000;
		}
	};

	/** The game does not say what is under a full helmet, so remember every chin that is seen. */
	private void learnJaw(Player p)
	{
		PlayerComposition comp = p.getPlayerComposition();
		int part = comp == null || p.getName() == null ? 0 : comp.getEquipmentIds()[KitType.JAW.getIndex()];
		if (part >= PlayerComposition.KIT_OFFSET && part < PlayerComposition.ITEM_OFFSET)
		{
			jaws.put(p.getName() + comp.isFemale(), part - PlayerComposition.KIT_OFFSET);
		}
	}

	private int jaw(Wearer w, boolean female)
	{
		return w.me ? jaw : jaws.getOrDefault(w.player.getName() + female, -1);
	}

	private static int[] bodyKits(boolean female, int jaw)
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
	private int[] wanted(Wearer p, boolean female)
	{
		int[] w = p.hidden.clone();
		int[] kits = bodyKits(female, jaw(p, female));
		for (int i = 0; i < SLOTS.length; i++)
		{
			int s = SLOTS[i], kit;
			if (s == KitType.HEAD.getIndex() || s == KitType.HAIR.getIndex() || s == KitType.JAW.getIndex())
			{
				if (!p.hood)
				{
					continue;
				}
				kit = s == KitType.HAIR.getIndex() ? kits[0] : s == KitType.JAW.getIndex() ? kits[1] : -1; // the hood follows this head
			}
			else if (s == KitType.LEGS.getIndex())
			{
				if (!p.legs)
				{
					continue;
				}
				kit = kits[4];
			}
			else
			{
				if (!p.body)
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
	private boolean armourReady(Wearer w, boolean female)
	{
		int chin = jaw(w, female);
		boolean ranger = config.rangerColors();
		if (w.armour != null && !fits(w, chin, female, ranger))
		{
			removeArmour(w);
			w.armour = null; // the armour follows a body of this kind and with this chin, so make it again
			w.nextTry = 0;
			if (w.me)
			{
				buildFailed = false;
			}
		}
		for (int i = 0; i < spare.size() && w.armour == null; i++)
		{
			if (fits(spare.get(i), chin, female, ranger) && !w.me)
			{
				take(w, spare.remove(i));
			}
		}
		int now = client.getGameCycle();
		if (w.armour == null && !buildFailed && now >= w.nextTry && (w.me || now >= nextOther))
		{
			w.nextTry = now + RETRY;
			w.armour = buildArmour(female, chin, ranger, !w.me);
			w.builtJaw = chin;
			w.builtFemale = female;
			w.builtRanger = ranger;
			if (w.armour != null)
			{
				w.armour.wornBy(w.player);
				w.armour.screen = w.me ? equipmentScreen : null;
				w.armour.below = w.me ? belowPlayer : null;
				w.armour.quick = !w.me;
				w.copy = new PlayerController(client, w.armour, w.me);
				w.copy.setRadius(60);
				nextOther = now + 1;
			}
		}
		return w.armour != null;
	}

	private static boolean fits(Wearer made, int chin, boolean female, boolean ranger)
	{
		return made.builtJaw == chin && made.builtFemale == female && made.builtRanger == ranger;
	}

	/** Whether the outfit can be drawn: the game has all of it, or doesn't get it within some seconds. */
	private boolean downloaded(Wearer w, PlayerComposition comp, boolean creature)
	{
		if (creature || !w.any() && w.last == null || w.last != null && w.builtFemale != comp.isFemale())
		{
			w.last = null;
			w.heldSince = -1;
			return true;
		}
		int[] real = comp.getEquipmentIds(), shown = real.clone();
		int[] want = wanted(w, comp.isFemale());
		for (int i = 0; i < SLOTS.length; i++)
		{
			shown[SLOTS[i]] = want[i];
		}
		if (TorsoController.downloaded(client, shared, comp.isFemale(), real, shown))
		{
			w.heldSince = -1;
			return true;
		}
		int cycle = client.getGameCycle();
		w.heldSince = w.heldSince < 0 ? cycle : w.heldSince;
		return cycle - w.heldSince > MOST_WAIT;
	}

	/** Puts the real new outfit in place, if the one before it is still drawn. */
	private static void letGo(Wearer w, int[] eq)
	{
		if (w.fresh != null && java.util.Arrays.equals(eq, w.last))
		{
			System.arraycopy(w.fresh, 0, eq, 0, eq.length);
			w.released = true;
		}
		w.fresh = null;
	}

	private void showArmour(Wearer w, int[] worn)
	{
		Player p = w.player;
		TorsoController armour = w.armour;
		armour.show(w.hood, w.body, w.legs, ownFace());
		armour.realOutfit(SLOTS, worn);
		armour.purple = config.purpleItems();
		PlayerController.follow(client, armour, p);
		PlayerController.follow(client, w.copy, p);
		armour.nearer = w.me ? nearer(p) : 0;
		if (!w.registered)
		{
			client.registerRuneLiteObject(armour);
			client.registerRuneLiteObject(w.copy);
			w.registered = true;
			w.armour.removed = false;
		}
		showEffects(w);
	}

	/** Draws teleports, spells and other effects on the player, which the game leaves out along with the player. */
	private void showEffects(Wearer w)
	{
		for (EffectController e : w.effects)
		{
			e.present = false;
		}
		for (ActorSpotAnim a : w.player.getSpotAnims())
		{
			EffectController of = null;
			for (EffectController e : w.effects)
			{
				of = e.effect == a ? e : of;
			}
			if (of == null)
			{
				of = new EffectController(client, w.player, a);
				w.effects.add(of);
				client.registerRuneLiteObject(of);
			}
			of.present = true;
			PlayerController.follow(client, of, w.player);
		}
		hideEffects(w, false);
	}

	private void hideEffects(Wearer w, boolean all)
	{
		w.effects.removeIf(e ->
		{
			if (all || !e.present)
			{
				client.removeRuneLiteObject(e);
				return true;
			}
			return false;
		});
	}

	private TorsoController buildArmour(boolean female, int chin, boolean ranger, boolean others)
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
			colors[f] = ranger ? colors[f] : (short) PernixColors.recolor(i, colors[f] & 0xFFFF,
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
				linedData.getFaceColors()[f] = (short) (ranger ? PernixColors.RANGER_LINING : PernixColors.LINING);
			}
		}
		Model linedModel = linedData.light(64, 850, -30, -50, -30);
		int[] c3 = armourModel.getFaceColors3();
		for (int f = 0; f < Math.min(eyes.length, c3.length); f++)
		{
			if (eyes[f])
			{
				armourModel.getFaceColors1()[f] = fadingModel.getFaceColors1()[f] = ranger ? PernixColors.RANGER_EYES : PernixColors.EYES;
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
		int[][] perKit = KitLoader.modelIdsPerKit(client, bodyKits(female, chin));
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

		TorsoController c = new TorsoController(client, shared, female);
		c.setup(armourModel, fadingModel, linedModel, piece, facePiece, mask, lining, body, faceRegion, kitOfFace.stream().mapToInt(Integer::intValue).toArray(), female, bodyKits(female, chin)[1]);
		c.ranger = ranger;
		c.solid(others ? solidModel(kit, armourModel) : null);
		c.setRadius(60);
		return c;
	}

	/**
	 * A model without see-through faces that has room for the armour, or null. The renderer sorts all faces of a
	 * model with see-through ones by hand, which in a crowd costs most of the frame rate.
	 */
	private Model solidModel(List<ModelData> parts, Model armour)
	{
		List<ModelData> plain = new ArrayList<>(), room = new ArrayList<>();
		int faces = 0;
		for (ModelData part : parts)
		{
			if (part.getFaceTransparencies() == null && part.getFaceTextures() == null)
			{
				plain.add(part);
				faces += part.getFaceCount();
			}
		}
		for (int i = 0; i < MOST_COPIES && !plain.isEmpty(); i++)
		{
			for (ModelData part : plain)
			{
				// moved aside each time, or the points would be joined with those of the last time
				room.add(part.shallowCopy().cloneVertices().translate(0, 1000 * i, 0));
			}
			if ((i + 1) * faces >= armour.getFaceCount())
			{
				Model m = client.mergeModels(room.toArray(new ModelData[0])).light();
				if (m.getFaceTransparencies() != null || m.getFaceTextures() != null || m.getFaceBias() != null)
				{
					return null;
				}
				if (m.getFaceCount() >= armour.getFaceCount() && m.getVerticesCount() >= armour.getVerticesCount())
				{
					return m;
				}
			}
		}
		return null;
	}

	private static final int MOST_COPIES = 12;

	/** Trying again would not help. */
	private boolean buildFailed;
	/** Game cycles (of 20 ms) between two tries. */
	private static final int RETRY = 10;
	/** The cycle in which armour for another player may be made; one at a time, so a crowd does not stop the game. */
	private int nextOther;

	private void removeArmour(Wearer w)
	{
		shared.restoreColors();
		if (w.registered && w.armour != null)
		{
			client.removeRuneLiteObject(w.armour);
			client.removeRuneLiteObject(w.copy);
			hideEffects(w, true);
			w.armour.removed = true;
		}
		w.registered = false;
	}

	private static void restoreParts(Wearer w)
	{
		PlayerComposition comp = w.player.getPlayerComposition();
		if (w.hidden == null || comp == null)
		{
			return;
		}
		int[] eq = comp.getEquipmentIds();
		letGo(w, eq);
		boolean ours = w.written != null;
		for (int i = 0; i < SLOTS.length && ours; i++)
		{
			ours = eq[SLOTS[i]] == w.written[i];
		}
		if (ours)
		{
			for (int i = 0; i < SLOTS.length; i++)
			{
				eq[SLOTS[i]] = w.hidden[i];
			}
		}
		tell(w, comp, false);
		w.hidden = null;
		w.released = false;
	}
}
