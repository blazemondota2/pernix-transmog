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

	enum Who
	{
		ME("Only me"),
		PARTY("My party"),
		EVERYONE("Everyone");

		private final String name;

		Who(String name)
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
		keyName = "who",
		name = "Show Pernix on",
		description = "",
		position = 0
	)
	default Who who()
	{
		return Who.ME;
	}

	@ConfigItem(
		keyName = "pernixItems",
		name = "Pernix icons and names",
		description = "",
		position = 2
	)
	default boolean pernixItems()
	{
		return true;
	}

	@ConfigItem(
		keyName = "rangerColors",
		name = "Original ranger colours",
		description = "Show the armour in the colours of the Zarosian spiritual ranger instead of those of Pernix.",
		position = 3
	)
	default boolean rangerColors()
	{
		return false;
	}

	@ConfigItem(
		keyName = "purpleItems",
		name = "Purple necklace and quiver",
		description = "Show your necklace of anguish or rupture and Dizana's quiver in purple.",
		position = 4
	)
	default boolean purpleItems()
	{
		return false;
	}

	@ConfigItem(
		keyName = "cowlFace",
		name = "Head",
		description = "",
		position = 1
	)
	default CowlFace cowlFace()
	{
		return CowlFace.MASK;
	}
}
