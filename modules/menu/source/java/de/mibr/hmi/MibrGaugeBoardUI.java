/* SPDX-License-Identifier: MIT
 * Painter of the compact Fahrzeugwerte page: round gauges, G circle and tiles from GPU drawables.
 */
package de.mibr.hmi;

import de.vw.mib.graphics.Color4b;
import de.vw.mib.graphics.Graphics3D;
import de.vw.mib.graphics.Rectangle;
import de.vw.mib.graphics.drawable.Drawable;
import de.vw.mib.graphics.drawable.DrawableManager;
import de.vw.mib.graphics.drawable.shape.CircularSectorDrawable;
import de.vw.mib.graphics.drawable.shape.PolyLineDrawable;
import de.vw.mib.graphics.drawable.shape.RectangleDrawable;
import de.vw.mib.graphics.drawable.text.TextDrawable;
import de.vw.mib.graphics.font.Font;
import de.vw.mib.graphics.font.style.GlyphStyle;
import de.vw.mib.graphics.math.geometry.Point2f;
import de.vw.mib.widgets.internal.ServiceManager;
import de.vw.mib.widgets.models.AbstractTextModel;
import de.vw.mib.widgets.models.ViewModel;
import de.vw.mib.widgets.models.WidgetModel;
import de.vw.mib.widgets.ui.CommonImageUI;

/**
 * Thin painter: everything it shows was computed by MibrGaugeBoardModel (immutable Frame + Layout). The drawables
 * (sectors, poly lines, rectangles, text) are created once on the first paint and only get new parameters
 * afterwards; the paint path allocates nothing, does no I/O and takes no lock (text is re-set and re-measured only
 * when a string actually changed, i.e. at most at the 5 Hz of the data). A ring is a filled sector with a black disc
 * on top (thick poly lines are not used: the line width of the GPU is not guaranteed). Any failure disables the
 * painter (empty widget) instead of disturbing the HMI.
 */
public final class MibrGaugeBoardUI extends CommonImageUI {
    private static final Color4b ACCENT = new Color4b(0xb5, 0xe6, 0x1d);
    private static final Color4b TEXT = new Color4b(0xe8, 0xec, 0xef);
    private static final Color4b DIM = new Color4b(0x8b, 0x94, 0x9b);
    private static final Color4b MINMAX = new Color4b(0xaa, 0xb2, 0xb8);
    private static final Color4b NA = new Color4b(0x5c, 0x65, 0x69);
    private static final Color4b LINE = new Color4b(0x3a, 0x41, 0x46);
    private static final Color4b RING = new Color4b(0x2a, 0x2f, 0x33);
    private static final Color4b TRACK = new Color4b(0x26, 0x2b, 0x2e);
    private static final Color4b TICK = new Color4b(0x6d, 0x76, 0x7c);
    private static final Color4b WARN = new Color4b(0xe0, 0x45, 0x3a);
    private static final Color4b WHITE = new Color4b(0xff, 0xff, 0xff);
    /** Colour of the disc that makes the ring: the page background is black at the gauge position. */
    private static final Color4b HOLE = new Color4b(0, 0, 0);

    /** Source of the font (the stock title text of the page); null = the default font. */
    private static AbstractTextModel fontDonor;
    static void fontDonor(AbstractTextModel donor) { fontDonor = donor; }

    private static final int G = MibrGaugeBoardModel.GAUGES, T = MibrGaugeBoardModel.TILES, TK = MibrGaugeBoardModel.TICKS + 1;
    private static final int CIRCLE_POINTS = 64;

    private final MibrGaugeBoardModel model = MibrGaugeBoardModel.shared();
    private boolean created;
    private boolean failed;
    private int laidW = -1, laidH = -1;
    private MibrGaugeBoardModel.Layout layout;

    private CircularSectorDrawable[] track, fill, marker, hole;
    private PolyLineDrawable[] ticks;
    private Point2f[][] tickPoints;
    private PolyLineDrawable[] rings;
    private Point2f[][] ringPoints;
    private RectangleDrawable crossH, crossV, barTrack, barFill;
    private RectangleDrawable[] tileTop;
    private CircularSectorDrawable dot, trailDot;
    private Txt[] gValue, gUnit, gName, gMax, tName, tValue, tUnit, tMinMax;
    private Txt gTitle, gText, status;
    private Font font;
    private final Rectangle box = new Rectangle();

    /** One text drawable with its remembered string, size and measured width. */
    private static final class Txt {
        TextDrawable drawable;
        String text;
        int size;
        int width;
        GlyphStyle style;
        Color4b color;
    }

    public void deInit() {
        disposeAll();
        super.deInit();
    }

    public void paintImage(Graphics3D graphics, ViewModel view, WidgetModel widget,
            Rectangle source, Rectangle destination, Color4b tint, float alpha) {
        if (failed) return;
        int w = widget.get_width(), h = widget.get_height();
        if (w <= 0 || h <= 0) return;
        try {
            if (!created) create(graphics.getDrawableManager());
            if (w != laidW || h != laidH) relayout(w, h);
            Font current = currentFont();
            if (current != font) setFont(current);
            MibrGaugeBoardModel.Frame f = model.frame();
            MibrGaugeBoardModel.Layout l = layout;
            for (int g = 0; g < G; g++) paintGauge(f, l, g, alpha);
            paintG(f, l, alpha);
            for (int t = 0; t < T; t++) paintTile(f, l, t, alpha);
            if (f.status != null) text(status, f.status, l.statusSize, DIM, l.statusX, l.statusY, false, alpha);
        } catch (Throwable error) {
            failed = true;
            MibrGaugeBoardModel.markBroken();
            MibrOemSsmTemplate.diag("MIBR_GAUGE_BOARD_PAINT_FAILED " + error);
            disposeAll();
        }
    }

    /* ---- creation ---- */

    private static CircularSectorDrawable sector(DrawableManager dm, Color4b color, int slices) {
        CircularSectorDrawable d = dm.createCircularSectorDrawable();
        d.setColor(color);
        d.setSlices(slices);
        return d;
    }

    private static PolyLineDrawable line(DrawableManager dm, Color4b color, float width) {
        PolyLineDrawable d = dm.createPolyLineDrawable();
        d.setColor(color);
        d.setStrokeWidth(width);
        return d;
    }

    private static RectangleDrawable rect(DrawableManager dm, Color4b color) {
        RectangleDrawable d = dm.createRectangleDrawable();
        d.setColor(color);
        return d;
    }

    private static Txt[] txts(DrawableManager dm, int n) {
        Txt[] a = new Txt[n];
        for (int i = 0; i < n; i++) a[i] = txt(dm);
        return a;
    }

    private static Txt txt(DrawableManager dm) {
        Txt t = new Txt();
        t.drawable = dm.createTextDrawable();
        t.drawable.setStyle(0);
        return t;
    }

    private void create(DrawableManager dm) {
        track = new CircularSectorDrawable[G];
        fill = new CircularSectorDrawable[G];
        marker = new CircularSectorDrawable[G];
        hole = new CircularSectorDrawable[G];
        ticks = new PolyLineDrawable[G * TK];
        tickPoints = new Point2f[G * TK][];
        for (int g = 0; g < G; g++) {
            track[g] = sector(dm, TRACK, 45);
            fill[g] = sector(dm, ACCENT, 45);
            marker[g] = sector(dm, WHITE, 2);
            hole[g] = sector(dm, HOLE, 60);
            for (int i = 0; i < TK; i++) {
                int k = g * TK + i;
                ticks[k] = line(dm, i >= MibrGaugeBoardModel.WARN_FROM[g] ? WARN : TICK, i % 5 == 0 ? 3f : 2f);
                tickPoints[k] = new Point2f[] { new Point2f(), new Point2f() };
            }
        }
        rings = new PolyLineDrawable[3];
        ringPoints = new Point2f[3][];
        for (int i = 0; i < 3; i++) {
            rings[i] = line(dm, i == 0 ? LINE : RING, 2f);
            rings[i].setClosed(true);
            ringPoints[i] = new Point2f[CIRCLE_POINTS];
            for (int k = 0; k < CIRCLE_POINTS; k++) ringPoints[i][k] = new Point2f();
        }
        crossH = rect(dm, RING);
        crossV = rect(dm, RING);
        barTrack = rect(dm, TRACK);
        barFill = rect(dm, ACCENT);
        tileTop = new RectangleDrawable[T];
        for (int t = 0; t < T; t++) tileTop[t] = rect(dm, LINE);
        dot = sector(dm, ACCENT, 24);
        trailDot = sector(dm, ACCENT, 12);
        gValue = txts(dm, G); gUnit = txts(dm, G); gName = txts(dm, G); gMax = txts(dm, G);
        tName = txts(dm, T); tValue = txts(dm, T); tUnit = txts(dm, T); tMinMax = txts(dm, T);
        gTitle = txt(dm); gText = txt(dm); status = txt(dm);
        created = true;
        MibrOemSsmTemplate.diag("MIBR_GAUGE_BOARD_CREATED");
    }

    private void disposeAll() {
        try {
            disposeEach(track); disposeEach(fill); disposeEach(marker); disposeEach(hole);
            disposeEach(ticks); disposeEach(rings); disposeEach(tileTop);
            disposeOne(crossH); disposeOne(crossV); disposeOne(barTrack); disposeOne(barFill);
            disposeOne(dot); disposeOne(trailDot);
            disposeTxts(gValue); disposeTxts(gUnit); disposeTxts(gName); disposeTxts(gMax);
            disposeTxts(tName); disposeTxts(tValue); disposeTxts(tUnit); disposeTxts(tMinMax);
            if (gTitle != null) disposeOne(gTitle.drawable);
            if (gText != null) disposeOne(gText.drawable);
            if (status != null) disposeOne(status.drawable);
        } catch (Throwable ignored) { }
        created = false;
        laidW = -1;
        track = fill = marker = hole = null;
        ticks = null; rings = null; tileTop = null;
        gValue = gUnit = gName = gMax = tName = tValue = tUnit = tMinMax = null;
        gTitle = gText = status = null;
        crossH = crossV = barTrack = barFill = null;
        dot = trailDot = null;
        font = null;
    }

    private static void disposeOne(Drawable d) { if (d != null) d.dispose(); }

    private static void disposeEach(Drawable[] a) {
        if (a != null) for (int i = 0; i < a.length; i++) disposeOne(a[i]);
    }

    private static void disposeTxts(Txt[] a) {
        if (a != null) for (int i = 0; i < a.length; i++) if (a[i] != null) disposeOne(a[i].drawable);
    }

    /* ---- layout dependent geometry (only when the widget size changes) ---- */

    private void relayout(int w, int h) {
        MibrGaugeBoardModel.Layout l = model.layout(w, h);
        layout = l;
        laidW = w;
        laidH = h;
        for (int g = 0; g < G; g++) {
            track[g].setRadius(l.gOuter);
            track[g].setStartAngle(MibrGaugeBoardModel.sectorAngle(MibrGaugeBoardModel.ARC_START + MibrGaugeBoardModel.ARC_SWEEP));
            track[g].setEndAngle(MibrGaugeBoardModel.sectorAngle(MibrGaugeBoardModel.ARC_START));
            hole[g].setRadius(l.gInner);
            hole[g].setStartAngle(0f);
            hole[g].setEndAngle(360f);
            fill[g].setRadius(l.gOuter);
            marker[g].setRadius(l.markerOut);
            for (int i = 0; i < TK; i++) {
                int k = g * TK + i;
                double a = Math.toRadians(MibrGaugeBoardModel.tickAngle(i));
                int outer = i % 5 == 0 ? l.tickMajor : l.tickMinor;
                tickPoints[k][0].set((float) (l.gcx[g] + l.tickIn * Math.cos(a)), (float) (l.gcy + l.tickIn * Math.sin(a)));
                tickPoints[k][1].set((float) (l.gcx[g] + outer * Math.cos(a)), (float) (l.gcy + outer * Math.sin(a)));
                ticks[k].setCoordinates2D(tickPoints[k]);
            }
        }
        int[] radii = { l.gcR1, l.gcR2, l.gcR3 };
        for (int i = 0; i < 3; i++) {
            for (int k = 0; k < CIRCLE_POINTS; k++) {
                double a = 2.0 * Math.PI * k / CIRCLE_POINTS;
                ringPoints[i][k].set((float) (l.gcCx + radii[i] * Math.cos(a)), (float) (l.gcCy + radii[i] * Math.sin(a)));
            }
            rings[i].setCoordinates2D(ringPoints[i]);
        }
        crossH.set(l.gcCx - l.gcR1, l.gcCy, 2 * l.gcR1, 1);
        crossV.set(l.gcCx, l.gcCy - l.gcR1, 1, 2 * l.gcR1);
        dot.setRadius(l.gcDot);
        dot.setStartAngle(0f);
        dot.setEndAngle(360f);
        trailDot.setRadius(l.gcTrail);
        trailDot.setStartAngle(0f);
        trailDot.setEndAngle(360f);
        for (int t = 0; t < T; t++) tileTop[t].set(l.tx[t], l.ty, l.tw, 1);
        MibrOemSsmTemplate.diag("MIBR_GAUGE_BOARD_LAYOUT " + w + "x" + h + " gauge0=" + l.gcx[0] + "," + l.gcy
            + " tiles@" + l.ty + " valueSize=" + l.gValueSize);
    }

    /* ---- font and text ---- */

    private Font currentFont() {
        Font f = null;
        try { if (fontDonor != null) f = fontDonor.getFont(); } catch (Throwable ignored) { }
        if (f == null) {
            if (font != null) return font;
            try { f = ServiceManager.fontManager.getDefaultFont(); } catch (Throwable ignored) { }
        }
        return f;
    }

    private void setFont(Font f) {
        font = f;
        Txt[][] all = { gValue, gUnit, gName, gMax, tName, tValue, tUnit, tMinMax,
            { gTitle }, { gText }, { status } };
        for (int i = 0; i < all.length; i++)
            for (int k = 0; k < all[i].length; k++) {
                Txt t = all[i][k];
                if (f != null) t.drawable.setFont(f);
                t.text = null;
                t.style = null;
                t.size = 0;
            }
        MibrOemSsmTemplate.diag("MIBR_GAUGE_BOARD_FONT " + (f == null ? "none" : f.getName()));
    }

    /** Draws s with its baseline at y; x is the left edge, or the centre when centred. Returns the width. */
    private int text(Txt t, String s, int size, Color4b color, int x, int y, boolean center, float alpha) {
        if (s == null || s.length() == 0 || font == null || size <= 0) return 0;
        if (t.style == null || t.size != size) {
            t.size = size;
            t.drawable.setSize(size);
            t.style = ServiceManager.textLayoutManager.createGlyphStyle(font.getFontId(), size, 0);
            t.text = null;
        }
        if (!s.equals(t.text)) {
            t.text = s;
            t.drawable.setText(s);
            try {
                font.getBoundingBox(s, t.style, box);
                t.width = box.width >> 6;
            } catch (Throwable measureFailed) {
                t.width = s.length() * size / 2;
            }
        }
        if (t.color != color) { t.color = color; t.drawable.setColor(color); }
        t.drawable.setAlpha(alpha);
        t.drawable.draw(center ? x - t.width / 2 : x, y);
        return t.width;
    }

    /* ---- parts ---- */

    private void paintGauge(MibrGaugeBoardModel.Frame f, MibrGaugeBoardModel.Layout l, int g, float alpha) {
        int cx = l.gcx[g], cy = l.gcy;
        track[g].setAlpha(alpha);
        track[g].draw(cx, cy);
        int a = f.gAngle[g];
        if (a > MibrGaugeBoardModel.ARC_START) {
            fill[g].setStartAngle(MibrGaugeBoardModel.sectorAngle(a));
            fill[g].setEndAngle(MibrGaugeBoardModel.sectorAngle(MibrGaugeBoardModel.ARC_START));
            fill[g].setSlices(Math.max(2, (a - MibrGaugeBoardModel.ARC_START) / 6 + 1));
            fill[g].setAlpha(alpha);
            fill[g].draw(cx, cy);
        }
        int m = f.gMaxAngle[g];
        if (m >= 0) {
            marker[g].setStartAngle(MibrGaugeBoardModel.sectorAngle(m + 2));
            marker[g].setEndAngle(MibrGaugeBoardModel.sectorAngle(m - 2));
            marker[g].setAlpha(alpha);
            marker[g].draw(cx, cy);
        }
        hole[g].setAlpha(alpha);
        hole[g].draw(cx, cy);
        for (int i = 0; i < TK; i++) {
            PolyLineDrawable tick = ticks[g * TK + i];
            tick.setAlpha(alpha);
            tick.draw();
        }
        text(gValue[g], f.gValue[g], l.gValueSize, f.gNa[g] ? NA : TEXT, cx, l.gValueY, true, alpha);
        if (!f.gNa[g]) text(gUnit[g], f.gUnit[g], l.gUnitSize, DIM, cx, l.gUnitY, true, alpha);
        text(gName[g], f.gName[g], l.gNameSize, TEXT, cx, l.gNameY, true, alpha);
        text(gMax[g], f.gMax[g], l.gMaxSize, DIM, cx, l.gMaxY, true, alpha);
    }

    private void paintG(MibrGaugeBoardModel.Frame f, MibrGaugeBoardModel.Layout l, float alpha) {
        for (int i = 0; i < 3; i++) { rings[i].setAlpha(alpha); rings[i].draw(); }
        crossH.setAlpha(alpha); crossH.draw();
        crossV.setAlpha(alpha); crossV.draw();
        if (f.gOk) {
            for (int k = 0; k < f.trailN - 1; k++) {
                trailDot.setAlpha(alpha * 0.45f * (k + 1) / f.trailN);
                trailDot.draw((float) (l.gcCx + f.trailX[k] * l.gcR1), (float) (l.gcCy - f.trailY[k] * l.gcR1));
            }
            dot.setAlpha(alpha);
            dot.draw((float) (l.gcCx + f.gx * l.gcR1), (float) (l.gcCy - f.gy * l.gcR1));
        }
        text(gTitle, f.gTitle, l.gcNameSize, TEXT, l.gcCx, l.gcNameY, true, alpha);
        text(gText, f.gText, l.gcTextSize, DIM, l.gcCx, l.gcTextY, true, alpha);
    }

    private void paintTile(MibrGaugeBoardModel.Frame f, MibrGaugeBoardModel.Layout l, int t, float alpha) {
        tileTop[t].setAlpha(alpha);
        tileTop[t].draw();
        int x = l.tx[t] + l.tPad;
        text(tName[t], f.tName[t], l.tNameSize, DIM, x, l.tNameY, false, alpha);
        int w = text(tValue[t], f.tValue[t], l.tValueSize, f.tNa[t] ? NA : TEXT, x, l.tValueY, false, alpha);
        if (f.tUnit[t].length() > 0) text(tUnit[t], f.tUnit[t], l.tUnitSize, DIM, x + w + l.tPad / 2, l.tValueY, false, alpha);
        if (f.tBar[t] >= 0.0) {
            int bw = l.tw - 2 * l.tPad;
            barTrack.set(x, l.tBarY, bw, l.tBarH);
            barTrack.setAlpha(alpha);
            barTrack.draw();
            int fw = (int) (bw * f.tBar[t]);
            if (fw > 0) {
                barFill.set(x, l.tBarY, fw, l.tBarH);
                barFill.setAlpha(alpha);
                barFill.draw();
            }
        } else if (f.tMinMax[t] != null) {
            text(tMinMax[t], f.tMinMax[t], l.tMinMaxSize, MINMAX, x, l.tMinMaxY, false, alpha);
        }
    }
}
