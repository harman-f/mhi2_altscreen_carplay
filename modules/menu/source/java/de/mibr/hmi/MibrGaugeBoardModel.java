/* SPDX-License-Identifier: MIT
 * Host-testable model of the compact "Fahrzeugwerte" page (round gauges and tiles).
 */
package de.mibr.hmi;

/**
 * Everything of the compact Fahrzeugwerte page that needs no OEM type: value to angle mapping, clamping, the
 * relative boost, number text, the max markers, the G dot with its short trail, the de/en texts and the layout
 * rectangles for any widget size. The painter (MibrGaugeBoardUI) only draws what this class computed; the refresh
 * thread calls update(), the render thread reads the immutable Frame (one volatile reference, no lock, no
 * allocation while painting).
 *
 * Rules (the same as the text list, owner requirement: only genuine measured values):
 * - a value that is not valid (or older than MibrVehicleValues.HF_STALE_MS) shows the dash and no needle/fill;
 *   nothing is substituted, interpolated or held. The Frame carries the dash text and the flag "na".
 * - the displayed fill is clamped to its range, the number is not: a value beyond the scale still shows its number.
 * - boost is shown relative: absolute pressure minus the standard atmosphere (ATMOSPHERE_BAR); the DSI value is
 *   absolute bar (see MibrVehicleValues). The scale runs from -1 to 2 bar.
 * - Min/Max run since the page was opened (MibrVehicleValues owns them); this class only formats them.
 * Source 1.2 style (J9): no generics, no StringBuilder, no String.format.
 */
final class MibrGaugeBoardModel {
    /** Repaint / update period of the page in ms (5 Hz, only while the page is visible). */
    static final long REFRESH_MS = 200L;
    /** Standard atmosphere in bar: relative boost = absolute boost - this. */
    static final double ATMOSPHERE_BAR = 1.013;
    /** Full scale of the G circle in g. */
    static final double G_FULL_SCALE = 1.2;

    static final int GAUGES = 3, G_BOOST = 0, G_RPM = 1, G_POWER = 2;
    static final int TILES = 6, T_SPEED = 0, T_GEAR = 1, T_PEDAL = 2, T_TORQUE = 3, T_OIL = 4, T_COOLANT = 5;
    /** Tick marks: 0..TICKS, TICKS+1 marks per gauge. */
    static final int TICKS = 10;
    /** Warning (red) ticks start at this tick index; TICKS+1 = none. */
    static final int[] WARN_FROM = { 8, 9, TICKS + 1 };
    static final double[] LO = { -1.0, 0.0, 0.0 };
    static final double[] HI = { 2.0, 7000.0, 150.0 };
    static final int[] DECIMALS = { 2, 0, 0 };

    /** 270 degree sweep, screen angle (clockwise from the right, y down): start at lower left, end at lower right. */
    static final int ARC_START = 135, ARC_SWEEP = 270;
    /** Angles are quantised to this step (degrees): the GPU mesh cache then hits for repeated values. */
    static final int ANGLE_STEP = 2;
    /** Number of trail points of the G dot (oldest first). */
    static final int TRAIL = 12;

    /** Design size of the area below the header the layout is made for (the mock-up page is 1280 x 640 with an 86 px header). */
    static final int DESIGN_W = 1280, DESIGN_H = 554;

    private static final MibrGaugeBoardModel SHARED = new MibrGaugeBoardModel();
    static MibrGaugeBoardModel shared() { return SHARED; }

    /* ---- compact switch (read on the event thread, never on the render thread) ---- */

    private static int forced = -1;
    private static long checkedAt;
    private static boolean checkedValue = true;

    /** Host tests: 1 = on, 0 = off, -1 = read the durable switch. */
    static void force(int state) { forced = state; }

    /** The durable switch vehicle_values_compact (default on); the file is looked at most once a second. */
    /** Set once any board path failed on this boot: the page falls back to the text list until the next start. */
    private static volatile boolean broken;
    static void markBroken() { broken = true; }
    static boolean broken() { return broken; }

    static synchronized boolean compactEnabled() {
        if (broken) return false;
        if (forced >= 0) return forced == 1;
        long now = System.currentTimeMillis();
        if (checkedAt == 0L || now - checkedAt > 1000L || now < checkedAt) {
            checkedAt = now;
            try { checkedValue = "on".equals(MibrDurableSwitch.VEHICLE_VALUES_COMPACT.persistedValue()); }
            catch (Throwable t) { checkedValue = true; }
        }
        return checkedValue;
    }

    /* ---- pure mapping ---- */

    /** Fraction 0..1 of v inside lo..hi, clamped; NaN gives 0. */
    static double fraction(double v, double lo, double hi) {
        if (v != v || hi <= lo) return 0.0;
        double f = (v - lo) / (hi - lo);
        return f < 0.0 ? 0.0 : f > 1.0 ? 1.0 : f;
    }

    /** Screen angle in degrees (ARC_START .. ARC_START+ARC_SWEEP) of a fraction, quantised to ANGLE_STEP. */
    static int angle(double fraction) {
        double f = fraction < 0.0 ? 0.0 : fraction > 1.0 ? 1.0 : fraction;
        int a = (int) Math.round(ARC_SWEEP * f / ANGLE_STEP) * ANGLE_STEP;
        return ARC_START + a;
    }

    /** Relative boost in bar from the absolute pressure. */
    static double relativeBoost(double absolute) { return absolute - ATMOSPHERE_BAR; }

    /** An absolute intake pressure below this is no measurement (engine off reports 0): shown as the dash. */
    static final double MIN_PLAUSIBLE_ABS_BAR = 0.3;

    static boolean plausibleBoost(double absolute) { return absolute >= MIN_PLAUSIBLE_ABS_BAR; }

    /** Sector drawables count angles from the +y axis towards +x; the screen angle runs from +x towards +y: a = 90 - screen. */
    static float sectorAngle(double screenDegrees) { return (float) (90.0 - screenDegrees); }

    /** Position of a gauge tick: screen angle of tick i of TICKS. */
    static double tickAngle(int i) { return ARC_START + (double) ARC_SWEEP * i / TICKS; }

    /** Normalised (-1..1) G circle coordinate of an acceleration in g, clamped to the circle. */
    static double gNormal(double g) {
        double n = g / G_FULL_SCALE;
        return n < -1.0 ? -1.0 : n > 1.0 ? 1.0 : n;
    }

    /* ---- input (filled by MibrVehicleValues.fillBoard) ---- */

    /** Plain numbers per MibrVehicleValues channel; reused by the refresh thread. */
    static final class In {
        final boolean[] ok = new boolean[MibrVehicleValues.CHANNELS];
        final double[] val = new double[MibrVehicleValues.CHANNELS];
        final boolean[] hasMax = new boolean[MibrVehicleValues.CHANNELS];
        final double[] min = new double[MibrVehicleValues.CHANNELS];
        final double[] max = new double[MibrVehicleValues.CHANNELS];
        /** Gear text of the list page (selector letter and gear) or the dash. */
        String gear = MibrVehicleValues.DASH;
        boolean mph;
        /** Status text when there is nothing to show (no data / error), else null. */
        String status;
    }

    /* ---- snapshot ---- */

    /** Immutable once published. -1 angle = no fill/marker. */
    static final class Frame {
        final int[] gAngle = new int[GAUGES];
        final int[] gMaxAngle = new int[GAUGES];
        final boolean[] gNa = new boolean[GAUGES];
        final String[] gValue = new String[GAUGES];
        final String[] gUnit = new String[GAUGES];
        final String[] gName = new String[GAUGES];
        final String[] gMax = new String[GAUGES];
        boolean gOk;
        /** Dot position, -1..1 (x right = lateral, y up = longitudinal). */
        double gx, gy;
        String gTitle = "";
        String gText = "";
        final double[] trailX = new double[TRAIL];
        final double[] trailY = new double[TRAIL];
        int trailN;
        final String[] tName = new String[TILES];
        final String[] tValue = new String[TILES];
        final String[] tUnit = new String[TILES];
        final String[] tMinMax = new String[TILES];
        final boolean[] tNa = new boolean[TILES];
        /** Bar fraction 0..1 of the pedal tile, -1 = no bar. */
        final double[] tBar = new double[TILES];
        String status;
    }

    private volatile Frame frame;
    private final In in = new In();
    private final double[] trailX = new double[TRAIL];
    private final double[] trailY = new double[TRAIL];
    private int trailN;

    MibrGaugeBoardModel() { frame = build(new In(), false); }

    /** The newest published snapshot (never null). */
    Frame frame() { return frame; }

    /** Pulls the numbers from the shared vehicle values and publishes a new Frame. Refresh thread only. */
    void update(MibrVehicleValues source, long at) {
        synchronized (in) {
            source.fillBoard(in, at);
            frame = build(in, true);
        }
    }

    /** Drops the trail and publishes the empty board (page entered). */
    void reset() {
        synchronized (in) {
            trailN = 0;
            frame = build(new In(), false);
        }
    }

    /** Test access: builds a Frame from explicit numbers (also advances the trail like update()). */
    Frame publish(In from) {
        synchronized (in) {
            frame = build(from, true);
            return frame;
        }
    }

    private static String num(double v, int decimals) { return MibrVehicleValues.fmt(v, decimals, MibrI18n.german()); }

    private static String unit(int ch, boolean mph) { return ch == MibrVehicleValues.SPEED ? (mph ? "mph" : "km/h") : ""; }

    private Frame build(In d, boolean live) {
        Frame f = new Frame();
        String dash = MibrVehicleValues.DASH;
        /* gauges */
        int[] ch = { MibrVehicleValues.BOOST, MibrVehicleValues.RPM, MibrVehicleValues.POWER };
        String[] units = { "bar", "1/min", "kW" };
        String[] names = { MibrI18n.pick("Ladedruck", "Boost"), MibrI18n.pick("Drehzahl", "Engine speed"),
            MibrI18n.pick("Leistung", "Power") };
        String max = MibrI18n.pick("Max", "Max");
        for (int g = 0; g < GAUGES; g++) {
            boolean ok = live && d.ok[ch[g]];
            double v = d.val[ch[g]];
            if (g == G_BOOST && !plausibleBoost(v)) ok = false;
            if (g == G_BOOST) v = relativeBoost(v);
            f.gNa[g] = !ok;
            f.gName[g] = names[g];
            f.gUnit[g] = units[g];
            f.gAngle[g] = ok ? angle(fraction(v, LO[g], HI[g])) : -1;
            f.gValue[g] = ok ? num(v, DECIMALS[g]) : dash;
            double m = d.max[ch[g]];
            boolean hasMax = live && ok && d.hasMax[ch[g]] && (g != G_BOOST || plausibleBoost(m));
            if (g == G_BOOST) m = relativeBoost(m);
            f.gMaxAngle[g] = hasMax ? angle(fraction(m, LO[g], HI[g])) : -1;
            f.gMax[g] = max + " " + (hasMax ? num(m, DECIMALS[g]) : dash);
        }
        /* G circle: longitudinal is up, lateral is right */
        boolean gOk = live && d.ok[MibrVehicleValues.LONG_G] && d.ok[MibrVehicleValues.LAT_G];
        f.gOk = gOk;
        f.gTitle = MibrI18n.pick("G-Kräfte", "G-forces");
        if (gOk) {
            double lon = d.val[MibrVehicleValues.LONG_G], lat = d.val[MibrVehicleValues.LAT_G];
            double x = gNormal(lat), y = gNormal(lon);
            double len = Math.sqrt(x * x + y * y);
            if (len > 1.0) { x /= len; y /= len; }
            f.gx = x;
            f.gy = y;
            if (trailN == TRAIL) {
                System.arraycopy(trailX, 1, trailX, 0, TRAIL - 1);
                System.arraycopy(trailY, 1, trailY, 0, TRAIL - 1);
                trailN--;
            }
            trailX[trailN] = x;
            trailY[trailN] = y;
            trailN++;
            f.gText = MibrI18n.pick("längs ", "long. ") + num(lon, 2) + " · " + MibrI18n.pick("quer ", "lat. ") + num(lat, 2) + " g";
        } else {
            trailN = 0;
            f.gText = MibrI18n.pick("längs ", "long. ") + dash + " · " + MibrI18n.pick("quer ", "lat. ") + dash + " g";
        }
        System.arraycopy(trailX, 0, f.trailX, 0, trailN);
        System.arraycopy(trailY, 0, f.trailY, 0, trailN);
        f.trailN = trailN;
        /* tiles */
        String min = MibrI18n.pick("Min", "Min");
        int[] tch = { MibrVehicleValues.SPEED, -1, MibrVehicleValues.PEDAL, MibrVehicleValues.TORQUE,
            MibrVehicleValues.OIL, MibrVehicleValues.COOLANT };
        String[] tnames = { MibrI18n.pick("Geschwindigkeit", "Speed"), MibrI18n.pick("Gang", "Gear"),
            MibrI18n.pick("Gaspedal", "Accelerator"), MibrI18n.pick("Drehmoment", "Torque"),
            MibrI18n.pick("Öltemperatur", "Oil temp."), MibrI18n.pick("Kühlmittel", "Coolant") };
        String[] tunits = { unit(MibrVehicleValues.SPEED, d.mph), "", "%", "Nm", "°C", "°C" };
        for (int t = 0; t < TILES; t++) {
            f.tName[t] = tnames[t];
            f.tUnit[t] = tunits[t];
            f.tBar[t] = -1.0;
            f.tMinMax[t] = null;
            if (t == T_GEAR) {
                boolean ok = live && !dash.equals(d.gear);
                f.tNa[t] = !ok;
                f.tValue[t] = ok ? d.gear : dash;
                f.tUnit[t] = "";
                continue;
            }
            boolean ok = live && d.ok[tch[t]];
            f.tNa[t] = !ok;
            f.tValue[t] = ok ? num(d.val[tch[t]], 0) : dash;
            if (!ok) f.tUnit[t] = "";
            if (t == T_PEDAL) {
                if (ok) f.tBar[t] = fraction(d.val[tch[t]], 0.0, 100.0);
            } else if (live && d.hasMax[tch[t]]) {
                f.tMinMax[t] = min + " " + num(d.min[tch[t]], 0) + " · " + max + " " + num(d.max[tch[t]], 0);
            }
        }
        f.status = live ? d.status : null;
        return f;
    }

    /* ---- layout ---- */

    /** All rectangles and text sizes for one widget size, in widget pixels. */
    static final class Layout {
        int width, height;
        /** Gauge centres, ring radii, tick radii and text lines (baselines). */
        final int[] gcx = new int[GAUGES];
        int gcy, gOuter, gInner, tickIn, tickMinor, tickMajor, markerOut;
        int gValueY, gUnitY, gNameY, gMaxY;
        int gValueSize, gUnitSize, gNameSize, gMaxSize;
        /** G circle: centre, ring radii, dot and trail dot radius, text baselines. */
        int gcCx, gcCy, gcR1, gcR2, gcR3, gcDot, gcTrail, gcNameY, gcTextY, gcNameSize, gcTextSize;
        /** Tiles. */
        final int[] tx = new int[TILES];
        int ty, tw, th, tNameY, tValueY, tMinMaxY, tBarY, tBarH, tPad;
        int tNameSize, tValueSize, tUnitSize, tMinMaxSize;
        /** Status line at the bottom left. */
        int statusX, statusY, statusSize;
    }

    private Layout layout;

    /** The layout for a widget size; recomputed only when the size changes. */
    synchronized Layout layout(int w, int h) {
        Layout l = layout;
        if (l != null && l.width == w && l.height == h) return l;
        l = compute(w, h);
        layout = l;
        return l;
    }

    /** Pure layout computation (design numbers of the approved mock-up, scaled to fit and centred). */
    static Layout compute(int w, int h) {
        Layout l = new Layout();
        l.width = w;
        l.height = h;
        double s = Math.min((double) w / DESIGN_W, (double) h / DESIGN_H);
        if (s <= 0.0) s = 1.0;
        int ox = (int) ((w - DESIGN_W * s) / 2.0);
        int oy = (int) ((h - DESIGN_H * s) / 2.0);
        double cellW = (1240.0 - 300.0 - 30.0) / 3.0 + 10.0;      /* three flexible gauge cells and the 300 px G cell, gap 10 */
        for (int i = 0; i < GAUGES; i++) l.gcx[i] = ox + r(s * (20.0 + 1.67 + 150.0 + i * cellW));
        l.gcy = oy + r(s * 160.0);
        l.gOuter = r(s * 126.0);
        l.gInner = r(s * 110.0);
        l.tickIn = r(s * 132.0);
        l.tickMinor = r(s * 138.0);
        l.tickMajor = r(s * 144.0);
        l.markerOut = r(s * 129.0);
        l.gValueY = oy + r(s * 175.0);
        l.gUnitY = oy + r(s * 204.0);
        l.gNameY = oy + r(s * 263.0);
        l.gMaxY = oy + r(s * 290.0);
        l.gValueSize = r(s * 50.0);
        l.gUnitSize = r(s * 20.0);
        l.gNameSize = r(s * 21.0);
        l.gMaxSize = r(s * 17.0);
        l.gcCx = ox + r(s * (20.0 + 3 * cellW + 150.0));
        l.gcCy = oy + r(s * 150.0);
        l.gcR1 = r(s * 110.0);
        l.gcR2 = r(s * 73.0);
        l.gcR3 = r(s * 37.0);
        l.gcDot = Math.max(3, r(s * 10.0));
        l.gcTrail = Math.max(2, r(s * 4.0));
        l.gcNameY = l.gNameY;
        l.gcTextY = l.gMaxY;
        l.gcNameSize = l.gNameSize;
        l.gcTextSize = l.gMaxSize;
        double tileW = (1240.0 - 5 * 10.0) / 6.0;
        for (int i = 0; i < TILES; i++) l.tx[i] = ox + r(s * (20.0 + i * (tileW + 10.0)));
        l.ty = oy + r(s * 354.0);
        l.tw = r(s * tileW);
        l.th = r(s * 186.0);
        l.tPad = r(s * 10.0);
        l.tNameY = oy + r(s * 383.0);
        l.tValueY = oy + r(s * 432.0);
        l.tMinMaxY = oy + r(s * 469.0);
        l.tBarY = oy + r(s * 464.0);
        l.tBarH = Math.max(3, r(s * 8.0));
        l.tNameSize = r(s * 19.0);
        l.tValueSize = r(s * 44.0);
        l.tUnitSize = r(s * 19.0);
        l.tMinMaxSize = r(s * 16.0);
        l.statusX = ox + r(s * 20.0);
        l.statusY = oy + r(s * 548.0);
        l.statusSize = r(s * 14.0);
        return l;
    }

    private static int r(double v) { return (int) Math.round(v); }
}
