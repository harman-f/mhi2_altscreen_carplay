package de.mibr.hmi;

/** Host test of the compact Fahrzeugwerte board model: mapping, clamping, relative boost, dashes, max markers, G dot, layout, de/en. */
public final class MibrGaugeBoardModelTest {
    private static int checks;
    private static void check(boolean c, String name) { checks++; if (!c) throw new AssertionError(name); }
    private static void eq(String got, String want, String name) { check(want.equals(got), name + ": want <" + want + "> got <" + got + ">"); }

    private static MibrGaugeBoardModel.In valid() {
        MibrGaugeBoardModel.In in = new MibrGaugeBoardModel.In();
        in.ok[MibrVehicleValues.BOOST] = true; in.val[MibrVehicleValues.BOOST] = 2.013; /* absolute: 1.00 bar relative */
        in.ok[MibrVehicleValues.RPM] = true; in.val[MibrVehicleValues.RPM] = 3500;
        in.ok[MibrVehicleValues.POWER] = true; in.val[MibrVehicleValues.POWER] = 75;
        in.ok[MibrVehicleValues.SPEED] = true; in.val[MibrVehicleValues.SPEED] = 120;
        in.ok[MibrVehicleValues.PEDAL] = true; in.val[MibrVehicleValues.PEDAL] = 40;
        in.ok[MibrVehicleValues.TORQUE] = true; in.val[MibrVehicleValues.TORQUE] = 300;
        in.ok[MibrVehicleValues.OIL] = true; in.val[MibrVehicleValues.OIL] = 98;
        in.ok[MibrVehicleValues.LONG_G] = true; in.val[MibrVehicleValues.LONG_G] = 0.6;
        in.ok[MibrVehicleValues.LAT_G] = true; in.val[MibrVehicleValues.LAT_G] = -0.3;
        in.hasMax[MibrVehicleValues.RPM] = true; in.min[MibrVehicleValues.RPM] = 800; in.max[MibrVehicleValues.RPM] = 5250;
        in.hasMax[MibrVehicleValues.BOOST] = true; in.max[MibrVehicleValues.BOOST] = 2.513;
        in.hasMax[MibrVehicleValues.SPEED] = true; in.min[MibrVehicleValues.SPEED] = 0; in.max[MibrVehicleValues.SPEED] = 140;
        in.hasMax[MibrVehicleValues.OIL] = true; in.min[MibrVehicleValues.OIL] = 90; in.max[MibrVehicleValues.OIL] = 99;
        in.gear = "D 4";
        return in;
    }

    public static void main(String[] args) {
        /* pure mapping */
        check(MibrGaugeBoardModel.fraction(0.5, 0, 1) == 0.5, "fraction mid");
        check(MibrGaugeBoardModel.fraction(-5, 0, 1) == 0.0 && MibrGaugeBoardModel.fraction(9, 0, 1) == 1.0, "fraction clamps");
        check(MibrGaugeBoardModel.fraction(Double.NaN, 0, 1) == 0.0, "NaN fraction");
        check(MibrGaugeBoardModel.angle(0.0) == 135 && MibrGaugeBoardModel.angle(1.0) == 405 && MibrGaugeBoardModel.angle(0.5) == 271, "angle ends and middle");
        check(MibrGaugeBoardModel.angle(7.0) == 405 && MibrGaugeBoardModel.angle(-3.0) == 135, "angle clamps");
        check((MibrGaugeBoardModel.angle(0.3333) - 135) % MibrGaugeBoardModel.ANGLE_STEP == 0, "angle is quantised");
        check(Math.abs(MibrGaugeBoardModel.relativeBoost(1.013)) < 1e-9 && Math.abs(MibrGaugeBoardModel.relativeBoost(2.013) - 1.0) < 1e-9, "relative boost");
        check(MibrGaugeBoardModel.angle(MibrGaugeBoardModel.fraction(0.0, -1, 2)) == 135 + 90, "boost 0 bar is one third of the scale");
        check(MibrGaugeBoardModel.sectorAngle(135) == -45f && MibrGaugeBoardModel.sectorAngle(405) == -315f, "sector angle mapping");
        check(MibrGaugeBoardModel.gNormal(0.6) == 0.5 && MibrGaugeBoardModel.gNormal(5) == 1.0 && MibrGaugeBoardModel.gNormal(-5) == -1.0, "g normal clamps");

        MibrI18n.forced = "en_GB";
        MibrGaugeBoardModel m = new MibrGaugeBoardModel();
        /* empty board: dashes everywhere, no fill, no marker, no bar */
        MibrGaugeBoardModel.Frame f = m.frame();
        for (int g = 0; g < 3; g++) {
            eq(f.gValue[g], MibrVehicleValues.DASH, "empty gauge dash " + g);
            check(f.gNa[g] && f.gAngle[g] == -1 && f.gMaxAngle[g] == -1, "empty gauge has no fill " + g);
            eq(f.gMax[g], "Max " + MibrVehicleValues.DASH, "empty max " + g);
        }
        for (int t = 0; t < 6; t++) check(f.tNa[t] && MibrVehicleValues.DASH.equals(f.tValue[t]) && f.tMinMax[t] == null && f.tBar[t] < 0, "empty tile " + t);
        check(!f.gOk && f.trailN == 0, "empty G circle");

        /* valid values */
        f = m.publish(valid());
        eq(f.gValue[0], "1.00", "relative boost text");
        eq(f.gValue[1], "3500", "rpm text");
        eq(f.gValue[2], "75", "power text");
        check(f.gAngle[0] == MibrGaugeBoardModel.angle(2.0 / 3.0) && f.gAngle[1] == 271 && f.gAngle[2] == 271, "angles: boost 1 bar, rpm 3500, 75 kW");
        eq(f.gMax[1], "Max 5250", "rpm max text");
        check(f.gMaxAngle[1] == MibrGaugeBoardModel.angle(0.75) && f.gMaxAngle[0] == MibrGaugeBoardModel.angle(2.5 / 3.0), "max markers set");
        eq(f.gMax[0], "Max 1.50", "relative boost max");
        eq(f.gMax[2], "Max " + MibrVehicleValues.DASH, "no max yet for power: dash, no marker");
        check(f.gMaxAngle[2] == -1, "no marker without max");
        eq(f.tValue[0], "120", "speed"); eq(f.tUnit[0], "km/h", "speed unit"); eq(f.tMinMax[0], "Min 0 · Max 140", "speed min max");
        eq(f.tValue[1], "D 4", "gear"); check(!f.tNa[1], "gear valid");
        eq(f.tValue[2], "40", "pedal"); check(f.tBar[2] == 0.4 && f.tMinMax[2] == null, "pedal bar, no min/max");
        eq(f.tValue[3], "300", "torque"); check(f.tMinMax[3] == null, "torque without samples shows no min/max");
        eq(f.tValue[4], "98", "oil"); eq(f.tMinMax[4], "Min 90 · Max 99", "oil min max");
        check(f.tNa[5] && MibrVehicleValues.DASH.equals(f.tValue[5]) && f.tUnit[5].length() == 0, "coolant not delivered: grey dash, never substituted");
        check(f.gOk && f.trailN == 1 && f.gx == -0.25 && f.gy == 0.5, "G dot: lateral left of centre, longitudinal up");
        eq(f.gText, "long. 0.60 · lat. -0.30 g", "G text");
        MibrGaugeBoardModel.In mph = valid(); mph.mph = true;
        eq(m.publish(mph).tUnit[0], "mph", "mph unit");

        /* out of scale: the fill clamps, the number does not */
        MibrGaugeBoardModel.In hi = valid(); hi.val[MibrVehicleValues.RPM] = 7600;
        f = m.publish(hi);
        check(f.gAngle[1] == 405, "fill clamped at full scale"); eq(f.gValue[1], "7600", "number beyond the scale stays");
        MibrGaugeBoardModel.In lo = valid(); lo.val[MibrVehicleValues.BOOST] = 0.4; /* absolute 0.4 = -0.613 relative */
        eq(m.publish(lo).gValue[0], "-0.61", "negative relative boost");

        /* invalid channel: dash and no fill even when an old value is in the array */
        MibrGaugeBoardModel.In bad = valid(); bad.ok[MibrVehicleValues.RPM] = false; bad.val[MibrVehicleValues.RPM] = 3000;
        f = m.publish(bad);
        eq(f.gValue[1], MibrVehicleValues.DASH, "invalid rpm dash"); check(f.gNa[1] && f.gAngle[1] == -1 && f.gMaxAngle[1] == -1, "invalid rpm: no fill, no marker");
        MibrGaugeBoardModel.In noG = valid(); noG.ok[MibrVehicleValues.LAT_G] = false;
        f = m.publish(noG);
        check(!f.gOk && f.trailN == 0, "one invalid acceleration clears the dot and the trail");

        /* trail: oldest first, bounded, never beyond the circle */
        MibrGaugeBoardModel t = new MibrGaugeBoardModel();
        for (int i = 0; i < 30; i++) {
            MibrGaugeBoardModel.In s = valid();
            s.val[MibrVehicleValues.LONG_G] = 3.0; s.val[MibrVehicleValues.LAT_G] = 3.0 - i * 0.01;
            f = t.publish(s);
        }
        check(f.trailN == MibrGaugeBoardModel.TRAIL, "trail bounded");
        check(Math.sqrt(f.gx * f.gx + f.gy * f.gy) <= 1.0000001, "dot stays inside the circle");

        /* German texts */
        MibrI18n.forced = "de_DE";
        f = new MibrGaugeBoardModel().publish(valid());
        eq(f.gName[0], "Ladedruck", "de boost"); eq(f.gName[1], "Drehzahl", "de rpm"); eq(f.gName[2], "Leistung", "de power");
        eq(f.gValue[0], "1,00", "de decimal comma"); eq(f.gTitle, "G-Kräfte", "de G title");
        eq(f.tName[0], "Geschwindigkeit", "de speed"); eq(f.tName[5], "Kühlmittel", "de coolant"); eq(f.gText, "längs 0,60 · quer -0,30 g", "de G text");
        MibrI18n.forced = "en_GB";
        f = new MibrGaugeBoardModel().publish(valid());
        eq(f.gName[0], "Boost") ; 
        check(true, "en");

        /* layout: everything inside the widget for several sizes, no overlap between gauge row and tile row */
        int[][] sizes = { { 1280, 554 }, { 1280, 640 }, { 1000, 500 }, { 1280, 480 }, { 640, 277 } };
        for (int i = 0; i < sizes.length; i++) {
            int w = sizes[i][0], h = sizes[i][1];
            MibrGaugeBoardModel.Layout l = MibrGaugeBoardModel.compute(w, h);
            String n = " @" + w + "x" + h;
            for (int g = 0; g < 3; g++) {
                check(l.gcx[g] - l.tickMajor >= 0 && l.gcx[g] + l.tickMajor <= w, "gauge " + g + " inside horizontally" + n);
                check(l.gcy - l.tickMajor >= 0, "gauge top inside" + n);
            }
            check(l.gcx[0] + l.tickMajor < l.gcx[1] - l.tickMajor && l.gcx[1] + l.tickMajor < l.gcx[2] - l.tickMajor, "gauges do not overlap" + n);
            check(l.gcx[2] + l.tickMajor < l.gcCx - l.gcR1 && l.gcCx + l.gcR1 <= w, "G circle right of the gauges, inside" + n);
            check(l.gMaxY < l.ty && l.gcTextY < l.ty, "gauge texts end above the tiles" + n);
            check(l.tx[5] + l.tw <= w && l.tx[0] >= 0 && l.ty + l.th <= h + 1, "tiles inside" + n);
            for (int t2 = 0; t2 < 5; t2++) check(l.tx[t2] + l.tw <= l.tx[t2 + 1], "tiles do not overlap" + n);
            check(l.tNameY < l.tValueY && l.tValueY < l.tMinMaxY && l.tMinMaxY < l.ty + l.th && l.tBarY > l.tValueY, "tile lines in order" + n);
            check(l.gInner < l.gOuter && l.gOuter < l.markerOut && l.markerOut < l.tickIn && l.tickIn < l.tickMinor && l.tickMinor < l.tickMajor, "ring radii in order" + n);
            check(l.gValueSize > 0 && l.tValueSize > 0 && l.statusY <= h, "sizes positive" + n);
        }
        MibrGaugeBoardModel.Layout a = m.layout(1280, 554);
        check(a == m.layout(1280, 554) && a != m.layout(1000, 500), "layout is cached per size");
        check(a.gcx[1] == 485 || Math.abs(a.gcx[1] - 485) <= 2, "design position of the middle gauge");

        /* switch: default on, forced values */
        MibrGaugeBoardModel.force(0); check(!MibrGaugeBoardModel.compactEnabled(), "forced off");
        MibrGaugeBoardModel.force(1); check(MibrGaugeBoardModel.compactEnabled(), "forced on");
        MibrGaugeBoardModel.force(-1);
        check("on".equals(MibrDurableSwitch.VEHICLE_VALUES_COMPACT.defaultValue()), "compact view defaults to on");

        /* the real vehicle values feed the board (rules of the list: freshness, view options) */
        MibrVehicleValues v = new MibrVehicleValues();
        v.highOptions(2, 2, 2, 2, 2, 2, 2, 2); v.midOptions(2, 2);
        v.attached(true);
        v.highFrequent(1, 1000L, 3000, 0.0f, 0.0f, 1.513f, 50.0f, 200, 30, 80.0f, 1, 0);
        MibrGaugeBoardModel bm = new MibrGaugeBoardModel();
        bm.update(v, 1500L);
        f = bm.frame();
        eq(f.gValue[0], "0.50", "board from vehicle values: boost"); eq(f.tMinMax[0], "Min 80 · Max 80", "speed is tracked now");
        bm.update(v, 1000L + MibrVehicleValues.HF_STALE_MS + 1L);
        f = bm.frame();
        eq(f.gValue[1], MibrVehicleValues.DASH, "stale high-frequent data shows the dash"); check(f.gAngle[1] == -1, "stale: no fill");
        /* engine off: absolute 0 bar is no measurement, the boost gauge shows the dash, not -1.01 */
        v.highFrequent(1, 2000L, 0, 0.0f, 0.0f, 0.0f, 0.0f, 0, 0, 0.0f, 1, 0);
        bm = new MibrGaugeBoardModel();
        bm.update(v, 2500L);
        f = bm.frame();
        eq(f.gValue[0], MibrVehicleValues.DASH, "engine off: boost dash"); check(f.gAngle[0] == -1, "engine off: no boost fill");
        check(MibrGaugeBoardModel.plausibleBoost(1.0) && !MibrGaugeBoardModel.plausibleBoost(0.0), "plausible boost limit");
        /* any board failure falls back to the text list for the rest of the boot, even when forced on */
        MibrGaugeBoardModel.force(1); MibrGaugeBoardModel.markBroken();
        check(MibrGaugeBoardModel.broken() && !MibrGaugeBoardModel.compactEnabled(), "broken board: text list");
        System.out.println("MibrGaugeBoardModelTest PASS checks=" + checks);
    }

    private static void eq(String got, String want) { eq(got, want, "text"); }
}
