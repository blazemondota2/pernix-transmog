package com.pernixtransmog;

import net.runelite.api.Player;

/** A player whose Masori is shown as Pernix, and what is needed to do that. */
class Wearer
{
	final Player player;
	/** Whether this is you; the others are only shown if the settings say so. */
	final boolean me;

	TorsoController armour;
	PlayerController copy;
	/** The effects on the player that are drawn now. */
	final java.util.List<EffectController> effects = new java.util.ArrayList<>();
	/** The chin and beard kit, the body and the colours the armour was built with. */
	int builtJaw = -1;
	boolean builtFemale, builtRanger;
	/** Game cycle in which to try again if parts of the armour were still downloading. */
	int nextTry;
	/** Whether someone else stands on the same tile and is drawn instead. */
	boolean covered;
	/** Whether we draw this player now. */
	boolean registered;

	/** What the player really wears in the replaced slots, so it can be put back, and what we put there. */
	int[] hidden, written;
	/** Whether the player's real outfit is in place now, as it is whenever the world is not being drawn. */
	boolean released;
	/** The outfit we last told the game about, which it draws until told otherwise; null if it is the one it set itself. */
	int[] told;
	/** Whether the game set the appearance since the last frame. */
	boolean newLook;
	/** Which Masori pieces are worn, so shown as Pernix; otherwise the player's own item shows. */
	boolean hood, body, legs;

	Wearer(Player player, boolean me)
	{
		this.player = player;
		this.me = me;
	}

	/** The outfit drawn last, all of it and as it really was, what was really worn in the replaced slots then, and which Masori pieces were shown. */
	int[] last, lastReal, lastHidden;
	boolean lastHood, lastBody, lastLegs;
	/** The real new outfit while the one before it is still drawn, because the game is downloading parts; null otherwise. */
	int[] fresh;
	/** The game cycle since when that is so, or -1. */
	int heldSince = -1;
	/** Until which game cycle the real clothes are shown, as the armour could not be. */
	int restUntil = -1;

	boolean any()
	{
		return hood || body || legs;
	}
}
