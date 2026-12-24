package com.pernixtransmog;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup(PernixTransmogConfig.GROUP)
public interface PernixTransmogConfig extends Config
{
	String GROUP = "pernixtransmog";

	enum CowlFace
	{
		MASK("Pernix mask"),
		OWN("My own face");

		private final String name;

		CowlFace(String name)
		{
			this.name = name;
		}

		@Override
		public String toString()
		{
			return name;
		}
	}

	@ConfigItem(
		keyName = "cowlFace",
		name = "Face under the cowl",
		description = "Show the Pernix mask, or your own character's face and beard, inside the hood."
			+ "<br>Your beard is learned the first time you are seen without a full helmet.",
		position = 1
	)
	default CowlFace cowlFace()
	{
		return CowlFace.MASK;
	}
}
