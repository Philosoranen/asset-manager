package com.assetmanager.value;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * How soon the player wants Grand Exchange offers to go through, for flips and their own offers alike. The sooner,
 * the worse the prices: Now pays what sellers are asking, Later waits at what sellers have been accepting. More
 * patience also lets more trade, up to the buy limit.
 */
@Getter
@RequiredArgsConstructor
public enum Patience
{
	NOW("Now", 0.25, GePrice.INSTANT),
	SOON("Soon", 1, GePrice.MIDPOINT),
	// The buy limit's own window
	LATER("Later", 4, GePrice.MARKET);

	private final String displayName;
	/** Hours of GE trading the player waits for. */
	private final double hours;
	/**
	 * Where in the spread offers go: INSTANT buys at what buyers have been paying and sells at what sellers accept;
	 * MARKET the other way round, waiting for the better price.
	 */
	private final GePrice price;

	/** How many of an item trade on the GE in this time, from how many trade an hour; -1 if unknown. */
	public long tradesIn(long perHour)
	{
		return perHour < 0 ? -1 : (long) Math.floor(perHour * hours);
	}

	/**
	 * A patience saved by an older version, which had four: Instantly, Within an hour, A few hours and Overnight.
	 * Null if it isn't one.
	 */
	public static Patience fromOld(String name)
	{
		if (name == null)
		{
			return null;
		}
		switch (name)
		{
			case "INSTANT":
				return NOW;
			case "HOUR":
				return SOON;
			case "FEW_HOURS":
			case "OVERNIGHT":
			// Briefly called that before Later
			case "EVENTUALLY":
				return LATER;
			default:
				return null;
		}
	}

	@Override
	public String toString()
	{
		return displayName;
	}
}
