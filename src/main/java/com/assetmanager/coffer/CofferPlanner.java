package com.assetmanager.coffer;

import com.assetmanager.value.ItemValues;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Decides which banked items are better sacrificed to Death's coffer than sold or alched,
 * and builds a plan to reach a target coffer balance.
 */
public final class CofferPlanner
{
	/** The coffer may end up at most this fraction over the target: 5%. */
	private static final int OVERSHOOT_DIVISOR = 20;

	private CofferPlanner()
	{
	}

	/**
	 * @param bank           banked items (canonical id -> values) with quantities; coins must be excluded
	 * @param quantities     quantity per item id
	 * @param canUseGe       false for ironmen
	 * @param natureRuneCost cost of a nature rune, deducted from alch value
	 * @param minGainPercent only suggest items where the coffer beats the alternative by at least this much
	 */
	public static List<CofferCandidate> findCandidates(Map<Integer, ItemValues> bank, Map<Integer, Integer> quantities,
		boolean canUseGe, int natureRuneCost, int minGainPercent)
	{
		List<CofferCandidate> candidates = new ArrayList<>();
		for (Map.Entry<Integer, ItemValues> e : bank.entrySet())
		{
			ItemValues v = e.getValue();
			int qty = quantities.getOrDefault(e.getKey(), 0);
			long coffer = v.getCofferValue();
			if (qty <= 0 || coffer <= 0)
			{
				continue;
			}

			long alch = v.getHighAlchNet(natureRuneCost);
			long ge = canUseGe ? v.getGeNetSell() : 0;
			CofferCandidate c = ge >= alch
				? new CofferCandidate(v, qty, coffer, ge, "GE sell")
				: new CofferCandidate(v, qty, coffer, alch, "High alch");

			if (c.getGainRatio() * 100 >= minGainPercent)
			{
				candidates.add(c);
			}
		}
		candidates.sort(Comparator.comparingDouble(CofferCandidate::getGainRatio).reversed()
			.thenComparing(Comparator.comparingLong(CofferCandidate::getCofferTotal).reversed()));
		return candidates;
	}

	/** How far past the target a top-up may take the coffer: 5% of the target. */
	public static long overshootAllowed(long target)
	{
		return Math.max(0, target) / OVERSHOOT_DIVISOR;
	}

	/**
	 * How many of an item to sacrifice towards a shortfall: units are added until the target is reached, but never
	 * one that would take the coffer more than {@code overshoot} past it, so a 300m item never tops up a 290k gap.
	 */
	public static int unitsFor(long needed, long overshoot, long cofferUnit, int quantity)
	{
		if (needed <= 0 || cofferUnit <= 0 || quantity <= 0)
		{
			return 0;
		}
		long whole = needed / cofferUnit;
		if (whole >= quantity)
		{
			return quantity;
		}
		long rest = needed - whole * cofferUnit;
		return (int) (rest > 0 && cofferUnit - rest <= overshoot ? whole + 1 : whole);
	}

	/**
	 * Greedily picks the most efficient items until the target is met, then falls back to bank coins
	 * (deposited 1:1). Stops once the target is reached and skips items that would take the coffer more than 5% past it.
	 */
	public static CofferPlan plan(List<CofferCandidate> candidates, long balance, long target, long bankCoins)
	{
		long shortfall = Math.max(0, target - balance);
		long needed = shortfall;
		long overshoot = overshootAllowed(target);
		List<CofferPlan.Step> steps = new ArrayList<>();
		for (CofferCandidate c : candidates)
		{
			if (needed <= 0)
			{
				break;
			}
			int units = unitsFor(needed, overshoot, c.getCofferUnit(), c.getQuantity());
			if (units == 0)
			{
				continue;
			}
			steps.add(new CofferPlan.Step(c, units));
			needed -= units * c.getCofferUnit();
		}
		long coins = Math.min(Math.max(0, needed), bankCoins);
		needed -= coins;
		return new CofferPlan(candidates, steps, coins, Math.max(0, needed), target, shortfall);
	}
}
