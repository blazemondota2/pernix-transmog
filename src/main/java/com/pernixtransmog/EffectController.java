package com.pernixtransmog;

import net.runelite.api.ActorSpotAnim;
import net.runelite.api.Client;
import net.runelite.api.Model;
import net.runelite.api.Player;
import net.runelite.api.RuneLiteObjectController;

/**
 * Draws one effect on a player, such as a teleport or a spell. The game leaves out the effects of a player it
 * doesn't draw itself.
 */
class EffectController extends RuneLiteObjectController
{
	final ActorSpotAnim effect;
	/** Whether the player still has the effect, see {@link Wearer}. */
	boolean present;

	private final Client client;
	private final Player player;

	EffectController(Client client, Player player, ActorSpotAnim effect)
	{
		this.client = client;
		this.player = player;
		this.effect = effect;
		setRadius(60);
		setRenderMode(effect.getRenderMode());
	}

	@Override
	public void tick(int ticks)
	{
		PlayerController.follow(client, this, player);
	}

	@Override
	public Model getModel()
	{
		Model m = effect.getModel(); // at its own height above the player; null before it starts and after it ends
		if (m != null)
		{
			m.calculateBoundsCylinder();
		}
		return m;
	}
}
