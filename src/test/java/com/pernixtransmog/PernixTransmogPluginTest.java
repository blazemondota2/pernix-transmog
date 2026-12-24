package com.pernixtransmog;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class PernixTransmogPluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(PernixTransmogPlugin.class);
		RuneLite.main(args);
	}
}
