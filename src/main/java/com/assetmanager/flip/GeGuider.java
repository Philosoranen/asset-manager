package com.assetmanager.flip;

import com.assetmanager.AssetManagerConfig;
import com.assetmanager.keep.KeepGuard;
import com.assetmanager.value.LivePrices;
import com.assetmanager.value.Patience;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Getter;
import lombok.Setter;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.FontID;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.ItemContainer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.events.ClientTick;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GrandExchangeOfferChanged;
import net.runelite.api.events.GrandExchangeSearched;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarClientID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.JavaScriptCallback;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetTextAlignment;
import net.runelite.api.widgets.WidgetType;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;
import net.runelite.client.input.KeyListener;
import net.runelite.client.util.QuantityFormatter;
import net.runelite.client.util.Text;

/**
 * Guides the player through buying a flip on the GE: keeps the chosen flip and how far its buying has got (see
 * {@link GeGuide}), shows its next item first in the GE's item search, and fills in an offer's price or quantity when
 * the player clicks the line it adds to the chatbox. One click fills in one box; the player still presses Enter and
 * confirms each offer. For any other offer, the same line suggests a price and quantity (see {@link #offerPrice}). The
 * fill-in hotkey does what clicking the line does.
 */
@Slf4j
@Singleton
public class GeGuider implements KeyListener
{
	private static final String KEY_GUIDE = "geGuide";
	/** GE_NEWOFFER_TYPE for a sell offer; a buy is 0. */
	private static final int GE_SELL = 1;
	/** The chatbox's input modes: a number (an offer's price or quantity), and the GE's item search. */
	private static final int INPUT_NUMBER = 7;
	private static final int INPUT_GE_SEARCH = 14;
	/** On login the GE sends every slot's offer again over a couple of ticks; those aren't changes. */
	private static final int LOGIN_BURST_TICKS = 2;
	/** The chatbox's own input colour, and brighter when hovered. */
	private static final int FILL_COLOR = 0x0000FF;
	private static final int FILL_HOVER = 0x4F4FFF;
	/** The GE's own orange text, and white when a button's hovered. */
	private static final int GE_TEXT = 0xFF981F;
	private static final int GE_HOVER = 0xFFFFFF;
	/**
	 * The prices beside Confirm: the narrowest and widest they go, their line height, their gap from Confirm, and
	 * from the window's edge.
	 */
	private static final int SETUP_MIN_WIDTH = 80;
	private static final int SETUP_MAX_WIDTH = 170;
	private static final int SETUP_LINE = 14;
	private static final int SETUP_GAP = 8;
	private static final int SETUP_MARGIN = 10;
	/** A price choice's warning: the chatbox's dark red. */
	private static final int NOTE_COLOR = 0x800000;

	/** What the chatbox is asking for, when it's something the guide can fill in. */
	public enum Ask
	{
		PRICE,
		QUANTITY,
		SEARCH
	}

	/**
	 * What can be filled in now: {@code value} for a price or quantity, or {@code item} to find in the search. A flip's
	 * fill has its {@code item}; a price suggested for any other offer has none, and has its {@code offer}'s choices
	 * ({@code value} is the one for the player's GE patience, which the hotkey fills in).
	 */
	@Value
	public static class Fill
	{
		Ask ask;
		GeGuide.Item item;
		long value;
		/** The prices to choose from, for a price suggested for any other offer; null otherwise. */
		OfferPrice offer;

		Fill(Ask ask, GeGuide.Item item, long value)
		{
			this(ask, item, value, null);
		}

		Fill(Ask ask, GeGuide.Item item, long value, OfferPrice offer)
		{
			this.ask = ask;
			this.item = item;
			this.value = value;
			this.offer = offer;
		}

		/** Whether it's for the flip being bought, rather than a suggested price for any offer. */
		public boolean isGuide()
		{
			return item != null;
		}
	}

	private final Client client;
	private final ClientThread clientThread;
	private final ConfigManager configManager;
	private final ItemManager itemManager;
	private final AssetManagerConfig config;
	private final LivePrices livePrices;
	private final KeepGuard keepGuard;
	private final Gson gson;

	/** The flip being bought; null when none. */
	@Getter
	private volatile GeGuide guide;
	/** Called on the client thread when the guide or its progress changes. */
	@Setter
	private Runnable onChange = () -> {};
	private int loginTick = -1;
	/**
	 * What's added to the chatbox to fill in a price or quantity: a line to click, and for a suggested price a line
	 * under the input for its note. Empty when not shown.
	 */
	private final List<Widget> fillWidgets = new ArrayList<>();
	/** Beside the offer's Confirm button: a label and a price for each of Now, Soon and Later. Empty when not shown. */
	private final List<Widget> setupWidgets = new ArrayList<>();
	/** Beside Confirm when an offer has no suggested prices because live prices are off or loading; null if none. */
	private Widget setupHint;
	/** The price choice under the mouse; -1 if none. */
	private int hoverOption = -1;
	/** The chatbox's last question, logged when it changes. */
	private String lastAsk;
	/** The GE's "last searched" item has been set to the guide's. */
	private boolean lastSearchedSet;
	/** What the fill-in hotkey fills in, as of the last client tick; null if nothing. */
	private volatile Fill hotkeyFill;
	/** The hotkey was pressed to fill in, so the character it types is swallowed. */
	private volatile boolean swallowTyped;

	@Inject
	GeGuider(Client client, ClientThread clientThread, ConfigManager configManager, ItemManager itemManager,
		AssetManagerConfig config, LivePrices livePrices, KeepGuard keepGuard, Gson gson)
	{
		this.keepGuard = keepGuard;
		this.livePrices = livePrices;
		this.client = client;
		this.clientThread = clientThread;
		this.configManager = configManager;
		this.itemManager = itemManager;
		this.config = config;
		this.gson = gson;
	}

	/**
	 * Starts guiding a GE-bought flip. What's already in buy offers counts, and so does {@code held}: how many of each
	 * item are spare in the inventory and bank. Client thread.
	 */
	public void start(FlipRun run, Map<Integer, Integer> held)
	{
		if (run.getSource() != Flip.Source.GE)
		{
			return;
		}
		GeGuide g = GeGuide.of(run, held);
		readSlots(g);
		guide = g;
		save();
		chat("Asset Manager: buying " + describe(g) + ". Open the GE and follow the highlights; in the price or quantity"
			+ " box, click the blue line to fill it in.");
		onChange.run();
	}

	/** Stops guiding. Client thread. */
	public void stop()
	{
		if (guide != null)
		{
			guide = null;
			save();
			onChange.run();
		}
	}

	/** Loads the profile's guide, if one was left going. Client thread. */
	public void load()
	{
		GeGuide g = null;
		String json = configManager.getRSProfileConfiguration(AssetManagerConfig.GROUP, KEY_GUIDE);
		if (json != null && !json.isEmpty())
		{
			try
			{
				g = GeGuide.load(gson.fromJson(json, GeGuide.Saved.class));
			}
			catch (JsonParseException e)
			{
				log.debug("Couldn't read the saved GE guide", e);
			}
		}
		if (g != null && client.getGameState() == GameState.LOGGED_IN)
		{
			readSlots(g);
		}
		guide = g;
	}

	private void save()
	{
		if (guide == null)
		{
			configManager.unsetRSProfileConfiguration(AssetManagerConfig.GROUP, KEY_GUIDE);
		}
		else
		{
			configManager.setRSProfileConfiguration(AssetManagerConfig.GROUP, KEY_GUIDE, gson.toJson(guide.save()));
		}
	}

	/** Notes the slots as they are, without counting them as changes. */
	private void readSlots(GeGuide g)
	{
		GrandExchangeOffer[] offers = client.getGrandExchangeOffers();
		if (offers == null)
		{
			return;
		}
		for (int n = 0; n < offers.length && n < GeGuide.SLOTS; n++)
		{
			g.setSlot(n, slot(offers[n]), false);
		}
	}

	private static GeGuide.Slot slot(GrandExchangeOffer o)
	{
		if (o == null || o.getState() == GrandExchangeOfferState.EMPTY || o.getItemId() <= 0)
		{
			return GeGuide.Slot.EMPTY;
		}
		GrandExchangeOfferState s = o.getState();
		boolean buy = s == GrandExchangeOfferState.BUYING || s == GrandExchangeOfferState.BOUGHT
			|| s == GrandExchangeOfferState.CANCELLED_BUY;
		return new GeGuide.Slot(o.getItemId(), buy, s == GrandExchangeOfferState.BUYING || s == GrandExchangeOfferState.SELLING,
			o.getQuantitySold(), o.getTotalQuantity(), o.getPrice());
	}

	/**
	 * While the GE is open, its "last searched" item is the flip's next one, so the item search shows it as soon as it
	 * opens: one click picks it. Only the client's copy is changed; the server's is put back when the GE closes or
	 * there's nothing left to buy.
	 */
	@Subscribe
	public void onClientTick(ClientTick tick)
	{
		Fill f = fill();
		updateFillLine(f);
		updateSetupPrices(f);
		hotkeyFill = f == null || f.getAsk() == Ask.SEARCH ? null : f;
		GeGuide g = guide;
		GeGuide.Item next = g == null ? null : g.next();
		Widget ge = client.getWidget(InterfaceID.GeOffers.UNIVERSE);
		boolean open = ge != null && !ge.isHidden();
		int want = next != null && open ? next.getItemId() : -1;
		if (want > 0)
		{
			if (client.getVarpValue(VarPlayerID.GE_LAST_SEARCHED) != want)
			{
				client.setVarpValue(VarPlayerID.GE_LAST_SEARCHED, want);
				client.queueChangedVarp(VarPlayerID.GE_LAST_SEARCHED);
			}
			lastSearchedSet = true;
		}
		else if (lastSearchedSet)
		{
			lastSearchedSet = false;
			restoreLastSearched();
		}
	}

	/** Puts the GE's "last searched" item back to the server's. */
	private void restoreLastSearched()
	{
		int server = client.getServerVarpValue(VarPlayerID.GE_LAST_SEARCHED);
		if (client.getVarpValue(VarPlayerID.GE_LAST_SEARCHED) != server)
		{
			client.setVarpValue(VarPlayerID.GE_LAST_SEARCHED, server);
			client.queueChangedVarp(VarPlayerID.GE_LAST_SEARCHED);
		}
	}

	/** Puts back anything changed in the client, when the plugin stops. Client thread. */
	public void shutDown()
	{
		clearFill();
		clearSetupPrices();
		clearSetupHint();
		if (lastSearchedSet)
		{
			lastSearchedSet = false;
			restoreLastSearched();
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		if (event.getGameState() == GameState.LOGGED_IN)
		{
			loginTick = client.getTickCount();
		}
	}

	@Subscribe
	public void onGrandExchangeOfferChanged(GrandExchangeOfferChanged event)
	{
		GeGuide g = guide;
		if (g == null)
		{
			return;
		}
		// Turned on while logged in, there's no login burst to wait out
		boolean count = client.getGameState() == GameState.LOGGED_IN
			&& (loginTick < 0 || client.getTickCount() > loginTick + LOGIN_BURST_TICKS);
		boolean wasBought = g.isAllBought();
		g.setSlot(event.getSlot(), slot(event.getOffer()), count);
		if (count)
		{
			save();
			if (!wasBought && g.isAllBought())
			{
				chat("Asset Manager: everything for " + describe(g) + " is bought. " + cashOut(g));
			}
		}
		onChange.run();
	}

	/** Before the GE plugin's own search, so its fuzzy search doesn't take over. */
	@Subscribe(priority = 1)
	public void onGrandExchangeSearched(GrandExchangeSearched event)
	{
		GeGuide g = guide;
		if (g == null || event.isConsumed())
		{
			return;
		}
		String input = client.getVarcStrValue(VarClientID.MESLAYERINPUT);
		boolean asked = input == null || input.isEmpty();
		GeGuide.Item next = g.next();
		if (!asked || next == null)
		{
			return;
		}
		event.consume();
		client.setGeSearchResultIndex(0);
		client.setGeSearchResultCount(1);
		client.setGeSearchResultIds(new short[]{(short) next.getItemId()});
	}

	/** What can be filled in now; null if nothing. */
	public Fill fill()
	{
		GeGuide g = guide;
		int mode = client.getVarcIntValue(VarClientID.MESLAYERMODE);
		if (mode == INPUT_GE_SEARCH)
		{
			GeGuide.Item next = g == null ? null : g.next();
			return next == null ? null : new Fill(Ask.SEARCH, next, 0);
		}
		// The price box may not use the same input mode as the quantity box, so it's told apart by its question
		if (mode == 0)
		{
			return null;
		}
		Widget title = client.getWidget(InterfaceID.Chatbox.MES_TEXT);
		if (title == null || title.isHidden() || title.getText() == null)
		{
			return null;
		}
		String ask = Text.removeTags(title.getText()).toLowerCase();
		if (!ask.equals(lastAsk))
		{
			lastAsk = ask;
			log.debug("GE guide: chatbox asks \"{}\" in input mode {}", ask, mode);
		}
		boolean price = ask.contains("price");
		GeGuide.Item item = g == null ? null : setupItem(g);
		if (item != null)
		{
			if (price)
			{
				return new Fill(Ask.PRICE, item, item.getPrice());
			}
			int qty = g.toOrder(item.getItemId());
			if ((ask.contains("how many") || ask.contains("quantity")) && qty > 0)
			{
				return new Fill(Ask.QUANTITY, item, qty);
			}
			return null;
		}
		if (price)
		{
			OfferPrice o = offerPrice();
			return o == null ? null : new Fill(Ask.PRICE, null, o.getPrice(), o);
		}
		if (ask.contains("how many") || ask.contains("quantity"))
		{
			int qty = offerQuantity();
			return qty <= 0 ? null : new Fill(Ask.QUANTITY, null, qty);
		}
		return null;
	}

	/**
	 * The quantity to suggest for the offer being set up, when it isn't for the flip being bought; 0 if none. Selling:
	 * as many as are in the inventory (noted or not), less any being kept. Buying: no more than the buy limit, what
	 * usually trades on the GE in the player's GE patience, or what the coins in the inventory pay for at the
	 * suggested price.
	 */
	int offerQuantity()
	{
		if (!config.geOfferQuantity())
		{
			return 0;
		}
		Widget setup = client.getWidget(InterfaceID.GeOffers.SETUP);
		GeGuide g = guide;
		int itemId = client.getVarpValue(VarPlayerID.TRADINGPOST_SEARCH);
		if (setup == null || setup.isHidden() || itemId <= 0 || g != null && setupItem(g) != null)
		{
			return 0;
		}
		ItemContainer inv = client.getItemContainer(InventoryID.INV);
		if (client.getVarbitValue(VarbitID.GE_NEWOFFER_TYPE) == GE_SELL)
		{
			int noted = itemManager.getItemComposition(itemId).getLinkedNoteId();
			long held = inv == null ? 0 : (long) inv.count(itemId) + (noted > 0 ? inv.count(noted) : 0);
			KeepGuard.GeSale sale = keepGuard.geSale();
			return (int) Math.min(held, sale == null ? Integer.MAX_VALUE : sale.getCanSell());
		}
		Patience patience = config.gePatience();
		int price = livePrices.offerPrice(itemId, true, patience);
		LivePrices.Info info = livePrices.info(itemId);
		return buyQuantity(inv == null ? 0 : inv.count(ItemID.COINS), price, info == null ? 0 : info.getLimit(),
			patience.tradesIn(livePrices.tradesPerHour(itemId)));
	}

	/**
	 * How many to buy: what the coins pay for, but no more than the buy limit or what trades in the player's patience.
	 *
	 * @param limit  the buy limit per 4 hours, or 0 if unknown
	 * @param trades how many trade in the player's patience, or -1 if unknown
	 * @return 0 if no price is known
	 */
	static int buyQuantity(long coins, long price, int limit, long trades)
	{
		if (price <= 0)
		{
			return 0;
		}
		long qty = coins / price;
		if (limit > 0)
		{
			qty = Math.min(qty, limit);
		}
		if (trades >= 0)
		{
			qty = Math.min(qty, trades);
		}
		return (int) Math.min(qty, Integer.MAX_VALUE);
	}

	/** One price to choose from: Now, Soon or Later. */
	@Value
	public static class PriceOption
	{
		String label;
		Patience patience;
		long price;
		/** A warning, e.g. that the offer will be slow at this price; null if none. */
		String note;
	}

	/** The prices suggested for an offer that isn't for the flip being bought: Now, Soon and Later. */
	@Value
	public static class OfferPrice
	{
		boolean buy;
		List<PriceOption> options;
		/** The option for the player's GE patience. */
		int chosen;

		/** The price for the player's GE patience. */
		public long getPrice()
		{
			return options.get(chosen).getPrice();
		}

		/** Whether {@code price} is one of the options. */
		public boolean matches(long price)
		{
			return options.stream().anyMatch(o -> o.getPrice() == price);
		}
	}

	/**
	 * The prices to suggest for the buy or sell offer being set up, from live prices: Now, Soon and Later, with
	 * the player's GE patience picking the one the hotkey fills in. Null if the offer is for the flip being bought
	 * (it has its own price), that side is turned off, or there's no price to rely on.
	 */
	public OfferPrice offerPrice()
	{
		int itemId = suggestedItem();
		if (itemId <= 0)
		{
			return null;
		}
		boolean buy = client.getVarbitValue(VarbitID.GE_NEWOFFER_TYPE) != GE_SELL;
		Patience patience = config.gePatience();
		LivePrices.Info info = livePrices.info(itemId);
		int quantity = client.getVarbitValue(VarbitID.GE_NEWOFFER_QUANTITY);
		long perHour = livePrices.tradesPerHour(itemId);
		List<PriceOption> options = new ArrayList<>();
		for (Patience p : Patience.values())
		{
			int price = livePrices.offerPrice(itemId, buy, p);
			if (price <= 0)
			{
				return null;
			}
			String note = config.geOfferWaitWarning()
				? slowNote(buy, quantity, perHour, info == null ? 0 : info.getLimit(), p) : null;
			options.add(new PriceOption(p.getDisplayName(), p, price, note));
		}
		return new OfferPrice(buy, options, patience.ordinal());
	}

	/**
	 * The item of the buy or sell offer being set up, if it should get suggested prices: not the flip being bought
	 * (it has its own price), and that side isn't turned off. -1 if none.
	 */
	private int suggestedItem()
	{
		Widget setup = client.getWidget(InterfaceID.GeOffers.SETUP);
		if (setup == null || setup.isHidden())
		{
			return -1;
		}
		GeGuide g = guide;
		if (g != null && setupItem(g) != null)
		{
			return -1;
		}
		boolean buy = client.getVarbitValue(VarbitID.GE_NEWOFFER_TYPE) != GE_SELL;
		if (buy ? !config.geOfferBuyPrice() : !config.geOfferSellPrice())
		{
			return -1;
		}
		int itemId = client.getVarpValue(VarPlayerID.TRADINGPOST_SEARCH);
		return itemId <= 0 ? -1 : itemId;
	}

	/**
	 * Why an offer being set up has no suggested prices, when it's because live prices are off or still loading;
	 * null otherwise (there are prices, or the item's can't be relied on).
	 */
	private String noPricesHint()
	{
		if (livePrices.isAvailable() || suggestedItem() <= 0)
		{
			return null;
		}
		return config.livePrices() ? "Loading live GE prices..."
			: "Turn on Live GE prices in Asset Manager's settings for suggested prices";
	}

	/**
	 * Why an offer for {@code quantity} won't fill in the player's patience, or null if it should: more than the buy
	 * limit allows in 4 hours, or more than usually trade on the GE in that time.
	 *
	 * @param perHour about how many trade an hour, or -1 if unknown
	 * @param limit   the buy limit per 4 hours, or 0 if unknown
	 */
	static String slowNote(boolean buy, int quantity, long perHour, int limit, Patience patience)
	{
		if (quantity <= 0)
		{
			return null;
		}
		if (buy && limit > 0 && quantity > limit)
		{
			return "buy limit is " + QuantityFormatter.formatNumber(limit) + " per 4 hours";
		}
		long trades = patience.tradesIn(perHour);
		if (trades >= 0 && quantity > trades)
		{
			double hours = patience.getHours();
			String time = hours < 1 ? Math.round(hours * 60) + " min" : hours == 1 ? "an hour" : Math.round(hours) + " hours";
			return "slow: ~" + QuantityFormatter.formatNumber(trades) + " trade in " + time;
		}
		return null;
	}

	/** The flip's item a buy offer is being set up for; null if none or another item. */
	public GeGuide.Item setupItem(GeGuide g)
	{
		Widget setup = client.getWidget(InterfaceID.GeOffers.SETUP);
		if (setup == null || setup.isHidden() || client.getVarbitValue(VarbitID.GE_NEWOFFER_TYPE) == GE_SELL)
		{
			return null;
		}
		return g.item(client.getVarpValue(VarPlayerID.TRADINGPOST_SEARCH));
	}

	@Override
	public void keyTyped(KeyEvent e)
	{
		if (swallowTyped)
		{
			swallowTyped = false;
			e.consume();
		}
	}

	/** The fill-in hotkey fills in the price or quantity box, as clicking the line does; the key isn't typed. */
	@Override
	public void keyPressed(KeyEvent e)
	{
		if (hotkeyFill != null && config.geFillHotkey().matches(e))
		{
			e.consume();
			swallowTyped = true;
			clientThread.invoke(() -> applyFill(-1));
		}
	}

	@Override
	public void keyReleased(KeyEvent e)
	{
	}

	/**
	 * Fills in the price or quantity box with the flip's, or the suggested one: price choice {@code option}, or with
	 * -1 the one for the player's patience. Client thread.
	 */
	private void applyFill(int option)
	{
		Fill f = fill();
		if (f == null || f.getAsk() == Ask.SEARCH)
		{
			return;
		}
		long amount = option >= 0 && f.getOffer() != null && option < f.getOffer().getOptions().size()
			? f.getOffer().getOptions().get(option).getPrice() : f.getValue();
		String value = String.valueOf(amount);
		Widget input = client.getWidget(InterfaceID.Chatbox.MES_TEXT2);
		if (input != null)
		{
			input.setText(value + "*");
		}
		client.setVarcStrValue(VarClientID.MESLAYERINPUT, value);
	}

	/**
	 * While the price or quantity box is open, a line above its question to click to fill it in. For a price suggested
	 * for any other offer it's the player's patience's; any warning, for the price under the mouse beside Confirm or
	 * else that one, goes below the input. Kept up to date each frame; the game clears them with the box.
	 */
	private void updateFillLine(Fill f)
	{
		// Suggested prices for other offers have their own settings, checked when they're worked out
		boolean show = f != null && f.getAsk() != Ask.SEARCH && (!f.isGuide() || config.geGuideClick());
		Widget layer = client.getWidget(InterfaceID.Chatbox.MES_LAYER);
		Widget title = client.getWidget(InterfaceID.Chatbox.MES_TEXT);
		if (!show || layer == null || title == null)
		{
			clearFill();
			return;
		}
		OfferPrice offer = f.getOffer();
		List<String> texts = new ArrayList<>();
		texts.add(fillText(f));
		if (offer != null)
		{
			texts.add(noteText(offer));
		}
		boolean current = fillWidgets.size() == texts.size() && fillWidgets.stream().allMatch(w -> isChild(layer, w));
		if (!current)
		{
			clearFill();
			int y = Math.max(2, title.getRelativeY() - 20);
			fillWidgets.add(fillWidget(layer, 0, y, layer.getWidth()));
			if (offer != null)
			{
				Widget input = client.getWidget(InterfaceID.Chatbox.MES_TEXT2);
				int noteY = input != null ? input.getRelativeY() + input.getHeight() + 2 : title.getRelativeY() + 40;
				Widget note = text(layer, 0, noteY, layer.getWidth(), 16, WidgetTextAlignment.CENTER);
				note.setTextColor(NOTE_COLOR);
				fillWidgets.add(note);
			}
		}
		for (int i = 0; i < texts.size(); i++)
		{
			Widget w = fillWidgets.get(i);
			if (!texts.get(i).equals(w.getText()))
			{
				w.setText(texts.get(i));
			}
		}
	}

	/** The line to click to fill in the box with the suggested amount. */
	private Widget fillWidget(Widget layer, int x, int y, int width)
	{
		Widget w = text(layer, x, y, width, 16, WidgetTextAlignment.CENTER);
		w.setTextColor(FILL_COLOR);
		w.setAction(0, "Fill in");
		w.setHasListener(true);
		w.setOnOpListener((JavaScriptCallback) ev -> applyFill(-1));
		w.setOnMouseOverListener((JavaScriptCallback) ev -> w.setTextColor(FILL_HOVER));
		w.setOnMouseLeaveListener((JavaScriptCallback) ev -> w.setTextColor(FILL_COLOR));
		return w;
	}

	private static Widget text(Widget layer, int x, int y, int width, int height, int align)
	{
		Widget w = layer.createChild(-1, WidgetType.TEXT);
		w.setFontId(FontID.PLAIN_12);
		w.setTextShadowed(false);
		w.setXTextAlignment(align);
		w.setYTextAlignment(WidgetTextAlignment.CENTER);
		w.setOriginalX(x);
		w.setOriginalY(y);
		w.setOriginalWidth(width);
		w.setOriginalHeight(height);
		w.setText("");
		w.revalidate();
		return w;
	}

	private void clearFill()
	{
		for (Widget w : fillWidgets)
		{
			w.setHidden(true);
		}
		fillWidgets.clear();
	}

	/**
	 * While an offer with suggested prices is being set up, Now, Soon and Later beside its Confirm button in the
	 * GE's own orange text: labels on the left, prices on the right. While the price box is open, clicking one fills
	 * it in. Kept up to date each frame; the game clears them with the offer screen.
	 */
	private void updateSetupPrices(Fill f)
	{
		OfferPrice offer = offerPrice();
		Widget confirm = client.getWidget(InterfaceID.GeOffers.SETUP_CONFIRM);
		Widget layer = confirm == null ? null : confirm.getParent();
		if (offer == null || confirm.isHidden() || layer == null || layer.getType() != WidgetType.LAYER)
		{
			clearSetupPrices();
			boolean shown = confirm != null && !confirm.isHidden() && layer != null && layer.getType() == WidgetType.LAYER;
			updateSetupHint(confirm, layer, offer == null && shown ? noPricesHint() : null);
			return;
		}
		clearSetupHint();
		List<PriceOption> options = offer.getOptions();
		boolean current = setupWidgets.size() == options.size() * 2
			&& setupWidgets.stream().allMatch(w -> isChild(layer, w));
		if (!current)
		{
			clearSetupPrices();
			// Right of Confirm and centred on it, as wide as there's room for so long prices clear the labels
			int x = confirm.getRelativeX() + confirm.getWidth() + SETUP_GAP;
			int width = Math.min(SETUP_MAX_WIDTH, layer.getWidth() - x - SETUP_MARGIN);
			if (width < SETUP_MIN_WIDTH)
			{
				return;
			}
			int y = confirm.getRelativeY() + (confirm.getHeight() - options.size() * SETUP_LINE) / 2;
			for (int i = 0; i < options.size(); i++)
			{
				Widget label = text(layer, x, y + i * SETUP_LINE, width, SETUP_LINE, WidgetTextAlignment.LEFT);
				Widget price = text(layer, x, y + i * SETUP_LINE, width, SETUP_LINE, WidgetTextAlignment.RIGHT);
				for (Widget w : new Widget[]{label, price})
				{
					w.setTextColor(GE_TEXT);
					w.setTextShadowed(true);
				}
				int option = i;
				label.setHasListener(true);
				label.setOnOpListener((JavaScriptCallback) ev -> applyFill(option));
				label.setOnMouseOverListener((JavaScriptCallback) ev ->
				{
					hoverOption = option;
					if (label.getActions() != null && label.getActions().length > 0 && label.getActions()[0] != null)
					{
						label.setTextColor(GE_HOVER);
						price.setTextColor(GE_HOVER);
					}
				});
				label.setOnMouseLeaveListener((JavaScriptCallback) ev ->
				{
					label.setTextColor(GE_TEXT);
					price.setTextColor(GE_TEXT);
					if (hoverOption == option)
					{
						hoverOption = -1;
					}
				});
				setupWidgets.add(label);
				setupWidgets.add(price);
			}
		}
		// Clickable only while the price box is open to fill in
		boolean fillable = f != null && f.getOffer() != null;
		for (int i = 0; i < options.size(); i++)
		{
			Widget label = setupWidgets.get(i * 2);
			Widget price = setupWidgets.get(i * 2 + 1);
			setText(label, options.get(i).getLabel() + ":");
			setText(price, QuantityFormatter.formatNumber(options.get(i).getPrice()));
			boolean hasAction = label.getActions() != null && label.getActions().length > 0 && label.getActions()[0] != null;
			if (fillable != hasAction)
			{
				if (fillable)
				{
					label.setAction(0, "Fill in");
					label.setName("<col=ff9040>" + options.get(i).getLabel() + "</col>");
				}
				else
				{
					label.clearActions();
					label.setTextColor(GE_TEXT);
					price.setTextColor(GE_TEXT);
				}
			}
		}
	}

	private static void setText(Widget w, String text)
	{
		if (!text.equals(w.getText()))
		{
			w.setText(text);
		}
	}

	/** Where the prices would be beside Confirm, why there aren't any; hidden if {@code hint} is null. */
	private void updateSetupHint(Widget confirm, Widget layer, String hint)
	{
		if (hint == null)
		{
			clearSetupHint();
			return;
		}
		if (setupHint == null || !isChild(layer, setupHint))
		{
			clearSetupHint();
			int x = confirm.getRelativeX() + confirm.getWidth() + SETUP_GAP;
			int width = Math.min(SETUP_MAX_WIDTH, layer.getWidth() - x - SETUP_MARGIN);
			if (width < SETUP_MIN_WIDTH)
			{
				return;
			}
			int height = SETUP_LINE * 3;
			setupHint = text(layer, x, confirm.getRelativeY() + (confirm.getHeight() - height) / 2, width, height,
				WidgetTextAlignment.LEFT);
			setupHint.setLineHeight(SETUP_LINE);
			setupHint.setTextColor(GE_TEXT);
			setupHint.setTextShadowed(true);
		}
		setText(setupHint, hint);
	}

	private void clearSetupHint()
	{
		if (setupHint != null)
		{
			setupHint.setHidden(true);
			setupHint = null;
		}
	}

	private void clearSetupPrices()
	{
		for (Widget w : setupWidgets)
		{
			w.setHidden(true);
		}
		setupWidgets.clear();
		hoverOption = -1;
	}

	/** The warning for the price under the mouse beside Confirm, or the player's patience's; empty if none. */
	private String noteText(OfferPrice offer)
	{
		List<PriceOption> options = offer.getOptions();
		PriceOption o = options.get(hoverOption >= 0 && hoverOption < options.size() ? hoverOption : offer.getChosen());
		return o.getNote() == null ? "" : o.getLabel() + ": " + o.getNote();
	}

	/** "Click here to enter 3,500 gp". */
	private static String fillText(Fill f)
	{
		return "Click here to enter " + QuantityFormatter.formatNumber(f.getValue()) + (f.getAsk() == Ask.PRICE ? " gp" : "");
	}

	private static boolean isChild(Widget parent, Widget child)
	{
		Widget[] children = parent.getDynamicChildren();
		if (children != null)
		{
			for (Widget c : children)
			{
				if (c == child)
				{
					return !child.isHidden();
				}
			}
		}
		return false;
	}

	/** Whether the chatbox shows its own line to click, so the overlay needn't say it. */
	public boolean isFillLineShown()
	{
		return !fillWidgets.isEmpty();
	}

	/** One item's progress, for the side panel. */
	@Value
	public static class ItemView
	{
		int itemId;
		String name;
		int quantity;
		int bought;
		int ordered;
		long price;
	}

	/** The guide as the side panel shows it. */
	@Value
	public static class View
	{
		String description;
		String cashOut;
		/** The shop to sell to; null if none. */
		String shop;
		List<ItemView> items;
		boolean allBought;
	}

	/** The guide for the side panel; null if there's none. */
	public static View view(GeGuide g)
	{
		if (g == null)
		{
			return null;
		}
		List<ItemView> items = new ArrayList<>();
		for (GeGuide.Item i : g.getItems())
		{
			items.add(new ItemView(i.getItemId(), i.getName(), i.getQuantity(), g.bought(i.getItemId()), g.ordered(i.getItemId()),
				i.getPrice()));
		}
		return new View(describe(g), cashOut(g), g.getShop(), items, g.isAllBought());
	}

	/** "3 items for Bob's Brilliant Axes", "50 x rune bar for the coffer". */
	public static String describe(GeGuide g)
	{
		if (g.getItems().size() == 1)
		{
			GeGuide.Item i = g.getItems().get(0);
			return QuantityFormatter.formatNumber(i.getQuantity()) + " x " + i.getName() + destination(g);
		}
		return g.getItems().size() + " items" + destination(g);
	}

	private static String destination(GeGuide g)
	{
		switch (g.getDest())
		{
			case SHOP:
				return g.getShop() == null ? " to sell to a shop" : " for " + g.getShop();
			case COFFER:
				return " for Death's coffer";
			case ALCH:
				return " to alch";
			default:
				return "";
		}
	}

	/** What to do once it's all bought. */
	public static String cashOut(GeGuide g)
	{
		switch (g.getDest())
		{
			case SHOP:
				return "Sell them at " + (g.getShop() == null ? "the shop" : g.getShop()) + ".";
			case COFFER:
				return "Put them in Death's coffer.";
			case ALCH:
				return "Alch them.";
			default:
				return "";
		}
	}

	private void chat(String message)
	{
		client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", message, null);
	}
}
