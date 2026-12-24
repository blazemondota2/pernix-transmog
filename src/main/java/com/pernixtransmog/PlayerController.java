package com.pernixtransmog;

import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.Player;
import net.runelite.api.RuneLiteObjectController;
import net.runelite.api.WorldView;

/** Draws the local player in place of the game's own drawing, without the default body under the armour. */
class PlayerController extends RuneLiteObjectController
{
	private final Client client;
	private final TorsoController armour;
	/** Game cycle in which someone was last hidden under the player, see {@link #hover}. */
	int sharedAt = -10;

	PlayerController(Client client, TorsoController armour)
	{
		this.client = client;
		this.armour = armour;
	}

	@Override
	public Model getModel()
	{
		Player p = client.getLocalPlayer();
		Model m = p == null || p.getPlayerComposition() == null ? null : armour.playerWithoutBody(p);
		if (armour.screen != null)
		{
			armour.screen.keep(m, false);
		}
		// the model may be asked for more than once a frame, and before the other character is, so last frame counts too
		if (m != null && client.getGameCycle() - sharedAt <= 5)
		{
			hover(p, m);
		}
		return armour.toCamera(m);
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
