package com.assetmanager.flip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import com.assetmanager.value.Patience;
import org.junit.Test;

public class GeGuiderTest
{
	@Test
	public void noNoteWhenTheOfferFillsInTime()
	{
		assertNull(GeGuider.slowNote(true, 100, 200, 1_000, Patience.HOUR));
		// Trade volumes not loaded: nothing to say
		assertNull(GeGuider.slowNote(false, 100, -1, 0, Patience.HOUR));
	}

	@Test
	public void warnsOverTheBuyLimit()
	{
		assertEquals("buy limit is 70 per 4 hours", GeGuider.slowNote(true, 100, 10_000, 70, Patience.HOUR));
		// Selling has no limit
		assertNull(GeGuider.slowNote(false, 100, 10_000, 70, Patience.HOUR));
	}

	@Test
	public void warnsWhenFewerTradeThanThePatienceAllows()
	{
		assertEquals("slow: ~40 trade in an hour", GeGuider.slowNote(false, 100, 40, 0, Patience.HOUR));
		assertEquals("slow: ~10 trade in 15 min", GeGuider.slowNote(true, 20, 40, 0, Patience.INSTANT));
		assertEquals("slow: ~48 trade in 12 hours", GeGuider.slowNote(true, 100, 4, 0, Patience.OVERNIGHT));
	}

	@Test
	public void buysWhatTheCoinsPayFor()
	{
		assertEquals(10, GeGuider.buyQuantity(10_500, 1_000, 0, -1));
		assertEquals(0, GeGuider.buyQuantity(500, 1_000, 0, -1));
		assertEquals(0, GeGuider.buyQuantity(10_000, 0, 0, -1));
	}

	@Test
	public void buysNoMoreThanTheLimitOrWhatTrades()
	{
		assertEquals(70, GeGuider.buyQuantity(1_000_000, 1_000, 70, -1));
		assertEquals(40, GeGuider.buyQuantity(1_000_000, 1_000, 70, 40));
	}
}
