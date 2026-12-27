package com.pernixtransmog;

import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.RuneLiteObjectController;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;

/** Draws a player in place of the game's own drawing, without the default body under the armour. */
class PlayerController extends RuneLiteObjectController
{
	private final Client client;
	private final TorsoController armour;
	/** Whether this is you. */
	private final boolean me;
	/** Game cycle in which someone was last hidden under the player, see {@link #hover}. */
	int sharedAt = -10;

	PlayerController(Client client, TorsoController armour, boolean me)
	{
		this.client = client;
		this.armour = armour;
		this.me = me;
	}

	/** Puts one of our objects where the player stands and facing the same way. */
	static void follow(Client client, RuneLiteObjectController object, Player p)
	{
		LocalPoint at = p.getLocalLocation();
		int plane = p.getWorldView().getPlane();
		object.setLocation(at, plane);
		// like the game: on a slope a character stands on the highest ground under its feet
		// and some stances and actions are drawn a little higher
		object.setZ(Perspective.getFootprintTileHeight(client, at, plane, p.getFootprintSize()) - p.getAnimationHeightOffset());
		object.setOrientation(p.getCurrentOrientation());
	}

	/** Called right before the game reads where we are: with unlocked FPS it moves everyone after BeforeRender, in every frame. */
	@Override
	public void tick(int ticks)
	{
		if (armour.player() != null)
		{
			follow(client, this, armour.player());
		}
	}

	@Override
	public Model getModel()
	{
		Player p = armour.player();
		if (armour.removed)
		{
			return p == null ? null : p.getModel();
		}
		Model m = p == null || p.getPlayerComposition() == null ? null : armour.playerWithoutBody(p);
		if (armour.screen != null)
		{
			armour.screen.keep(m, null, armour);
		}
		// someone else must always be found under the mouse, you only for those who share your tile;
		// the model may be asked for more than once a frame, and before the other character is, so last frame counts too
		if (m != null && (!me || client.getGameCycle() - sharedAt <= 5))
		{
			hover(p, m);
		}
		m = armour.toCamera(m);
		armour.layersNearer(m);
		if (armour.below != null)
		{
			armour.below.keep(m, false, this);
		}
		return m;
	}

	/**
	 * Normally the game lists everyone on your tile when you right-click yourself. It can't do that for a
	 * player it doesn't draw, so tell it where the player is.
	 */
	private void hover(Player p, Model m)
	{
		WorldView wv = p.getWorldView();
		if (wv.isTopLevel())
		{
			long id = (p.getId() & 0xFFFFFFFFL) << 20 | (wv.getId() & 0xFFFL) << 52; // how the game numbers players
			client.checkClickbox(wv.getCanvasProjection(), m, getOrientation(), getX(), getZ(), getY(), id);
		}
	}
}
