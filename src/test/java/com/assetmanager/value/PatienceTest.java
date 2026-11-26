package com.assetmanager.value;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import org.junit.Test;

public class PatienceTest
{
	@Test
	public void oldPatiencesCarryOver()
	{
		assertEquals(Patience.NOW, Patience.fromOld("INSTANT"));
		assertEquals(Patience.SOON, Patience.fromOld("HOUR"));
		assertEquals(Patience.LATER, Patience.fromOld("FEW_HOURS"));
		assertEquals(Patience.LATER, Patience.fromOld("OVERNIGHT"));
		assertNull(Patience.fromOld("LATER"));
		assertEquals(Patience.LATER, Patience.fromOld("EVENTUALLY"));
		assertNull(Patience.fromOld("SOON"));
		assertNull(Patience.fromOld(null));
	}
}
