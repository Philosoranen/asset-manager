package com.assetmanager.value;

import static org.junit.Assert.assertEquals;
import java.util.Map;
import org.junit.Test;

public class LivePricesTest
{
	private static final LivePrices.Volume HOUR = new LivePrices.Volume(30, 20, 0, 0);

	@Test
	public void unknownUntilLoaded()
	{
		assertEquals(-1, LivePrices.tradesPerHour(null, false, null, 1));
	}

	@Test
	public void lastHourUntilTheDayLoads()
	{
		assertEquals(50, LivePrices.tradesPerHour(HOUR, true, null, 1));
		// The wiki leaves out items nobody traded: none sold, not unknown
		assertEquals(0, LivePrices.tradesPerHour(null, true, null, 1));
	}

	@Test
	public void averagedOverTheDay()
	{
		assertEquals(10, LivePrices.tradesPerHour(HOUR, true, Map.of(1, 240L), 1));
		// Under one an hour rounds down to none
		assertEquals(0, LivePrices.tradesPerHour(HOUR, true, Map.of(1, 20L), 1));
		assertEquals(0, LivePrices.tradesPerHour(HOUR, true, Map.of(2, 240L), 1));
	}

	private static final LivePrices.Price LATEST = new LivePrices.Price(1_100, 1_000);
	private static final LivePrices.Volume TRADED = new LivePrices.Volume(30, 20, 1_090, 1_010);

	@Test
	public void patientOffersBuyLowAndSellHigh()
	{
		assertEquals(1_011, LivePrices.offerPrice(LATEST, TRADED, true, Patience.OVERNIGHT));
		assertEquals(1_089, LivePrices.offerPrice(LATEST, TRADED, false, Patience.OVERNIGHT));
	}

	@Test
	public void instantOffersMeetTheOtherSide()
	{
		// Buying checks the latest against the hour's average and takes the higher, selling the lower
		assertEquals(1_100, LivePrices.offerPrice(LATEST, TRADED, true, Patience.INSTANT));
		assertEquals(1_000, LivePrices.offerPrice(LATEST, TRADED, false, Patience.INSTANT));
	}

	@Test
	public void withinAnHourMeetsInTheMiddle()
	{
		assertEquals(1_055, LivePrices.offerPrice(LATEST, TRADED, true, Patience.HOUR));
		assertEquals(1_045, LivePrices.offerPrice(LATEST, TRADED, false, Patience.HOUR));
	}

	@Test
	public void noPriceWhenItCantBeReliedOn()
	{
		assertEquals(0, LivePrices.offerPrice(null, TRADED, true, Patience.HOUR));
		assertEquals(0, LivePrices.offerPrice(LATEST, new LivePrices.Volume(0, 0, 0, 0), false, Patience.HOUR));
		// Buyers paying over twice what sellers accept: barely trades
		assertEquals(0, LivePrices.offerPrice(new LivePrices.Price(5_000, 1_000), HOUR, false, Patience.HOUR));
	}
}
