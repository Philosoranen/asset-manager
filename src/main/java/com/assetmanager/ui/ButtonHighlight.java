package com.assetmanager.ui;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Stroke;
import net.runelite.api.widgets.Widget;
import net.runelite.api.widgets.WidgetType;

/** Lights a button up in place: a tint over it and a border just inside its edges, so it hugs the button. */
public final class ButtonHighlight
{
	private ButtonHighlight()
	{
	}

	/** Highlights a button widget, hugging the graphics it's drawn with (see {@link #bounds}). */
	public static void draw(Graphics2D g, Widget w, Color color)
	{
		draw(g, bounds(w), color);
	}

	/**
	 * Where a button is drawn. A button's clickable widget can be bigger than its picture, which is drawn by sprites
	 * and boxes inside it (its children or its siblings): their union, when they cover most of it, else its bounds.
	 */
	public static Rectangle bounds(Widget w)
	{
		Rectangle b = w.getBounds();
		Rectangle drawn = new Rectangle();
		Widget root = w.getParent() != null ? w.getParent() : w;
		union(root, w, b, drawn);
		if (drawn.isEmpty() || drawn.width < b.width * 0.6 || drawn.height < b.height * 0.6)
		{
			return b;
		}
		return drawn;
	}

	private static void union(Widget w, Widget button, Rectangle within, Rectangle out)
	{
		if (w == null || w.isHidden())
		{
			return;
		}
		if (w != button && (w.getType() == WidgetType.GRAPHIC && w.getSpriteId() >= 0 || w.getType() == WidgetType.RECTANGLE))
		{
			Rectangle r = w.getBounds();
			if (!r.isEmpty() && within.contains(r))
			{
				if (out.isEmpty())
				{
					out.setBounds(r);
				}
				else
				{
					out.add(r);
				}
			}
		}
		for (Widget[] children : new Widget[][]{w.getStaticChildren(), w.getDynamicChildren(), w.getNestedChildren()})
		{
			if (children != null)
			{
				for (Widget c : children)
				{
					union(c, button, within, out);
				}
			}
		}
	}

	public static void draw(Graphics2D g, Rectangle b, Color color)
	{
		if (b.width < 3 || b.height < 3)
		{
			return;
		}
		Composite oldComposite = g.getComposite();
		Stroke oldStroke = g.getStroke();
		g.setColor(color);
		g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.3f));
		g.fillRect(b.x + 1, b.y + 1, b.width - 2, b.height - 2);
		g.setComposite(oldComposite);
		g.setStroke(new BasicStroke(1));
		// Two 1px rings inside the bounds: a solid edge on the button's own border, with no overhang
		g.drawRect(b.x, b.y, b.width - 1, b.height - 1);
		g.drawRect(b.x + 1, b.y + 1, b.width - 3, b.height - 3);
		g.setStroke(oldStroke);
	}
}
