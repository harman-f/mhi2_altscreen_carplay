package de.mibr.hmi;

/**
 * Vehicle values page, host part: dash for missing/invalid values, view option state 0/1/unknown, valid flag of the
 * callback, rounding and decimal separator, Min/Max since opening and after reset, gear text, datapool
 * temperatures (unit, valid flag), HighFrequent staleness, diagnostic lines, status line. No DSI types involved
 * (MibrVehicleSource only forwards plain numbers).
 */
public final class MibrVehicleValuesTest {
    private static int checks;
    private static void check(boolean c, String name) { checks++; if (!c) throw new AssertionError(name); }
    private static void eq(String got, String want, String name) { check(want.equals(got), name + ": want <" + want + "> got <" + got + ">"); }

    private static final int OK = MibrVehicleValues.VIEW_OK;

    private static void allOptions(MibrVehicleValues v, int state) {
        v.highOptions(state, state, state, state, state, state, state, state);
        v.midOptions(state, state);
        v.semiOptions(state);
    }

    public static void main(String[] args) {
        MibrI18n.forced = "en_GB";

        /* formatting: rounding, padding, sign, separator, non-finite */
        eq(MibrVehicleValues.fmt(2.346, 2, false), "2.35", "round up");
        eq(MibrVehicleValues.fmt(2.344, 2, false), "2.34", "round down");
        eq(MibrVehicleValues.fmt(1.42f, 2, false), "1.42", "float 1.42");
        eq(MibrVehicleValues.fmt(0.05, 2, false), "0.05", "zero padded fraction");
        eq(MibrVehicleValues.fmt(-0.004, 2, false), "0.00", "no negative zero");
        eq(MibrVehicleValues.fmt(-0.456, 2, true), "-0,46", "negative, comma");
        eq(MibrVehicleValues.fmt(2449.6, 0, false), "2450", "integer rounding");
        eq(MibrVehicleValues.fmt(Double.NaN, 2, false), MibrVehicleValues.DASH, "NaN is the dash");
        eq(MibrVehicleValues.fmt(Double.POSITIVE_INFINITY, 0, false), MibrVehicleValues.DASH, "infinity is the dash");

        /* nothing received: every value row is the dash, no Min/Max, status says no data */
        MibrVehicleValues v = new MibrVehicleValues();
        String[] r = v.rows(1000L);
        check(r.length == MibrVehicleValues.ROWS, "row count");
        for (int i = 0; i < 12; i++) check(r[i].endsWith(": " + MibrVehicleValues.DASH), "row " + i + " dash: " + r[i]);
        eq(r[12], "Source: DSI  ·  no data", "status without data");

        /* data before the view options: still no value (view option unknown) */
        v.attached(true);
        v.highFrequent(1, 1000L, 2450, 3.0f, 0.5f, 1.42f, 85f, 200, 40, 87f, 1, 0);
        r = v.rows(1100L);
        check(r[0].equals("Engine speed: " + MibrVehicleValues.DASH), "option unknown -> dash: " + r[0]);

        /* view option state 2 -> value, with units and decimals */
        v.highOptions(OK, OK, OK, OK, OK, OK, OK, OK);
        v.highFrequent(1, 1200L, 2450, 3.0f, 0.5f, 1.42f, 85f, 200, 40, 87f, 1, 0);
        r = v.rows(1300L);
        eq(r[0], "Engine speed: 2450 1/min  ·  Min 2450  ·  Max 2450", "rpm line");
        eq(r[1], "Speed: 87 km/h", "speed km/h");
        eq(r[3], "Accelerator: 40 %", "pedal");
        eq(r[4], "Boost (absolute): 1.42 bar  ·  Min 1.42  ·  Max 1.42", "boost bar 2 decimals");
        eq(r[5], "Power: 85 kW  ·  Min 85  ·  Max 85", "power kW");
        eq(r[7], "Torque: 200 Nm  ·  Min 200  ·  Max 200", "torque Nm");
        eq(r[8], "Longitudinal acceleration: 0.31 g  ·  Min 0.31  ·  Max 0.31", "long g = m/s2 / 9.81");
        eq(r[9], "Lateral acceleration: 0.50 g  ·  Min 0.50  ·  Max 0.50", "lateral g used directly");
        eq(r[12], "Source: DSI  ·  refresh 0.5 s", "status receiving");

        /* mph */
        v.highFrequent(1, 1250L, 2450, 3.0f, 0.5f, 1.42f, 85f, 200, 40, 55f, 1, 1);
        eq(v.rows(1300L)[1], "Speed: 55 mph", "speed mph");

        /* Min/Max follow the samples */
        v.highFrequent(1, 1300L, 780, -9.81f, -0.8f, 0.95f, -12f, -30, 0, 0f, 1, 0);
        v.highFrequent(1, 1400L, 3120, 9.81f, 0.2f, 1.9f, 140f, 380, 100, 150f, 1, 0);
        v.highFrequent(1, 1500L, 2000, 0f, 0f, 1.1f, 20f, 50, 5, 30f, 1, 0);
        r = v.rows(1600L);
        eq(r[0], "Engine speed: 2000 1/min  ·  Min 780  ·  Max 3120", "rpm min/max");
        eq(r[4], "Boost (absolute): 1.10 bar  ·  Min 0.95  ·  Max 1.90", "boost min/max");
        eq(r[5], "Power: 20 kW  ·  Min -12  ·  Max 140", "power min/max incl. negative");
        eq(r[8], "Longitudinal acceleration: 0.00 g  ·  Min -1.00  ·  Max 1.00", "long g min/max");
        eq(r[9], "Lateral acceleration: 0.00 g  ·  Min -0.80  ·  Max 0.50", "lat g min/max");

        /* reset: Min/Max start again from the value on screen */
        v.resetMinMax(1600L);
        r = v.rows(1600L);
        eq(r[0], "Engine speed: 2000 1/min  ·  Min 2000  ·  Max 2000", "reset reseeds from the shown value");
        v.highFrequent(1, 1700L, 2500, 0f, 0f, 1.1f, 20f, 50, 5, 30f, 1, 0);
        eq(v.rows(1700L)[0], "Engine speed: 2500 1/min  ·  Min 2000  ·  Max 2500", "min/max after reset");

        /* callback valid flag (result): not 1 -> dash, Min/Max untouched */
        v.highFrequent(2, 1800L, 9000, 0f, 0f, 1.1f, 20f, 50, 5, 30f, 1, 0);
        r = v.rows(1800L);
        check(r[0].startsWith("Engine speed: " + MibrVehicleValues.DASH + "  ·  Min 2000  ·  Max 2500"), "invalid result: " + r[0]);
        v.highFrequent(0, 1850L, 9000, 0f, 0f, 1.1f, 20f, 50, 5, 30f, 1, 0);
        check(v.rows(1850L)[0].startsWith("Engine speed: " + MibrVehicleValues.DASH), "unknown result (0) is no value");

        /* speed value state not valid -> dash, the rest stays */
        v.highFrequent(1, 1900L, 2000, 0f, 0f, 1.1f, 20f, 50, 5, 30f, 0, 0);
        r = v.rows(1900L);
        eq(r[1], "Speed: " + MibrVehicleValues.DASH, "speed state invalid");
        check(r[0].startsWith("Engine speed: 2000 1/min"), "other values unaffected");

        /* view option state 0 (not existing) and 1 (not accessible) -> dash, no new Min/Max */
        v.highOptions(0, OK, 1, OK, OK, OK, OK, 0);
        v.highFrequent(1, 2000L, 6000, 0f, 0f, 2.5f, 20f, 50, 70, 30f, 1, 0);
        r = v.rows(2000L);
        check(r[0].startsWith("Engine speed: " + MibrVehicleValues.DASH + "  ·  Min 2000  ·  Max 2500"), "state 0 rpm: " + r[0]);
        check(r[4].startsWith("Boost (absolute): " + MibrVehicleValues.DASH), "state 1 boost: " + r[4]);
        eq(r[3], "Accelerator: " + MibrVehicleValues.DASH, "state 0 pedal");
        v.highOptions(OK, OK, OK, OK, OK, OK, OK, OK);
        check(v.rows(2000L)[0].startsWith("Engine speed: 6000 1/min"), "option back to 2: the value shows");

        /* implausible values are no values (garbage never reaches the screen) */
        v.highFrequent(1, 2100L, 99999, 0f, 0f, 55f, 20f, 50, 120, 30f, 1, 0);
        r = v.rows(2100L);
        check(r[0].startsWith("Engine speed: " + MibrVehicleValues.DASH), "rpm out of range");
        check(r[4].startsWith("Boost (absolute): " + MibrVehicleValues.DASH), "boost out of range");
        eq(r[3], "Accelerator: " + MibrVehicleValues.DASH, "pedal 120 percent");
        v.highFrequent(1, 2150L, 2000, Float.NaN, 0f, 1.1f, 20f, 50, 5, 30f, 1, 0);
        check(v.rows(2150L)[8].startsWith("Longitudinal acceleration: " + MibrVehicleValues.DASH), "NaN acceleration");

        /* gear: number, selector letter, both, none */
        v.midOptions(OK, OK);
        v.midFrequent(1, 2200L, 3, 0);
        eq(v.rows(2200L)[2], "Gear: 3", "manual gear");
        v.midFrequent(1, 2210L, 4, 4);
        eq(v.rows(2210L)[2], "Gear: D 4", "automatic D 4");
        v.midFrequent(1, 2220L, 0, 3);
        eq(v.rows(2220L)[2], "Gear: N", "N, no gear");
        v.midFrequent(1, 2230L, 0, 0);
        eq(v.rows(2230L)[2], "Gear: " + MibrVehicleValues.DASH, "no gear no selector");
        v.midOptions(0, 0);
        v.midFrequent(1, 2240L, 5, 4);
        eq(v.rows(2240L)[2], "Gear: " + MibrVehicleValues.DASH, "gear option state 0");

        /* rated power (semi-static) */
        v.semiStatic(1, 2300L, 140);
        eq(v.rows(2300L)[6], "Engine power max. (vehicle data): " + MibrVehicleValues.DASH, "rated: option unknown");
        v.semiOptions(OK);
        eq(v.rows(2300L)[6], "Engine power max. (vehicle data): 140 kW", "rated shown once the option is 2");
        v.semiStatic(1, 2310L, 0);
        eq(v.rows(2310L)[6], "Engine power max. (vehicle data): " + MibrVehicleValues.DASH, "rated 0 is unknown");

        /* oil / coolant from the factory datapool: valid flag decides, Fahrenheit -> Celsius, no DSI option involved */
        eq(v.rows(2400L)[10], "Oil temperature: " + MibrVehicleValues.DASH, "oil: nothing read yet");
        v.datapool(MibrVehicleValues.OIL, MibrVehicleValues.DP_OK, 95, 0);
        eq(v.rows(2410L)[10], "Oil temperature: 95 °C  ·  Min 95  ·  Max 95", "oil Celsius");
        v.datapool(MibrVehicleValues.OIL, MibrVehicleValues.DP_OK, 212, 1);
        eq(v.rows(2420L)[10], "Oil temperature: 100 °C  ·  Min 95  ·  Max 100", "oil Fahrenheit converted");
        v.datapool(MibrVehicleValues.OIL, MibrVehicleValues.DP_INVALID, 150, 0);
        eq(v.rows(2430L)[10], "Oil temperature: " + MibrVehicleValues.DASH + "  ·  Min 95  ·  Max 100", "factory valid=false: dash, the clamped value is never shown");
        v.datapool(MibrVehicleValues.OIL, MibrVehicleValues.DP_NONE, 0, 0);
        check(v.rows(2440L)[10].startsWith("Oil temperature: " + MibrVehicleValues.DASH), "datapool not readable: dash");
        v.datapool(MibrVehicleValues.COOLANT, MibrVehicleValues.DP_OK, 90, 0);
        eq(v.rows(2460L)[11], "Coolant temperature: 90 °C  ·  Min 90  ·  Max 90", "coolant");
        check(v.rows(2460L)[10].startsWith("Oil temperature: " + MibrVehicleValues.DASH), "coolant never fills the oil row");
        v.datapool(MibrVehicleValues.OIL, MibrVehicleValues.DP_OK, 400, 0);
        check(v.rows(2470L)[10].startsWith("Oil temperature: " + MibrVehicleValues.DASH), "400 C is implausible");
        v.datapool(7, MibrVehicleValues.DP_OK, 50, 0);
        check(v.rows(2470L)[0].startsWith("Engine speed:"), "unknown channel ignored");

        /* status: stale data, failure, detach, reopen clears Min/Max and dynamic values but keeps the rated power */
        v.datapool(MibrVehicleValues.OIL, MibrVehicleValues.DP_OK, 90, 0);
        check(v.rows(2470L + MibrVehicleValues.STALE_MS + 1L)[12].endsWith("no data"), "stale -> no data (a datapool read is no DSI data)");
        v.failed("java.lang.IllegalStateException");
        eq(v.rows(2500L)[12], "Source: DSI  ·  error (java.lang.IllegalStateException)", "failure line");
        v.open();
        v.attached(true);
        r = v.rows(2600L);
        check(r[0].equals("Engine speed: " + MibrVehicleValues.DASH), "reopen: no old value or Min/Max: " + r[0]);
        eq(r[12], "Source: DSI  ·  no data", "reopen clears the failure, waits for data");
        eq(r[6], "Engine power max. (vehicle data): " + MibrVehicleValues.DASH, "rated 0 stays unknown (not invented)");

        /* the rated power is static data: a reopened page keeps it */
        MibrVehicleValues k = new MibrVehicleValues();
        k.semiOptions(OK);
        k.semiStatic(1, 1L, 140);
        k.open();
        eq(k.rows(2L)[6], "Engine power max. (vehicle data): 140 kW", "reopen keeps the rated power");

        /* gegenprobe time window: no HighFrequent event for > HF_STALE_MS -> dash instead of the old number */
        MibrVehicleValues w = new MibrVehicleValues();
        w.attached(true);
        allOptions(w, OK);
        w.highFrequent(1, 10000L, 2450, 3.0f, 0.5f, 1.42f, 85f, 200, 40, 87f, 1, 0);
        w.midFrequent(1, 10000L, 4, 4);
        w.datapool(MibrVehicleValues.OIL, MibrVehicleValues.DP_OK, 95, 0);
        r = w.rows(10000L + MibrVehicleValues.HF_STALE_MS);
        eq(r[0], "Engine speed: 2450 1/min  ·  Min 2450  ·  Max 2450", "exactly at the window edge: still shown");
        r = w.rows(10000L + MibrVehicleValues.HF_STALE_MS + 1L);
        eq(r[0], "Engine speed: " + MibrVehicleValues.DASH + "  ·  Min 2450  ·  Max 2450", "stale rpm: dash, Min/Max kept");
        for (int i : new int[] { 1, 3, 4, 5, 7, 8, 9 })
            check(r[i].indexOf(": " + MibrVehicleValues.DASH) > 0, "stale high frequent row " + i + ": " + r[i]);
        eq(r[2], "Gear: D 4", "mid frequent gear is not subject to the HighFrequent window");
        eq(r[10], "Oil temperature: 95 °C  ·  Min 95  ·  Max 95", "datapool oil is not subject to the HighFrequent window");
        w.highFrequent(1, 20000L, 3000, 0f, 0f, 1.1f, 20f, 50, 5, 30f, 1, 0);
        check(w.rows(20100L)[0].startsWith("Engine speed: 3000 1/min"), "a new event makes the value current again");
        w.resetMinMax(20100L + MibrVehicleValues.HF_STALE_MS + 5L);
        check(w.rows(30000L)[0].equals("Engine speed: " + MibrVehicleValues.DASH), "reset does not reseed from a stale value");
        MibrVehicleValues none = new MibrVehicleValues();
        none.highOptions(OK, OK, OK, OK, OK, OK, OK, OK);
        eq(none.rows(5L)[0], "Engine speed: " + MibrVehicleValues.DASH, "no HighFrequent event ever: dash");

        /* diagnostic lines: event counters since opening, view option states, datapool read state */
        MibrVehicleValues d = new MibrVehicleValues();
        String[] dr = d.rows(1L);
        eq(dr[13], "DSI HF 0 · MF 0 · SS 0 · Gear-1 · Oil dp:n/a Clt dp:n/a", "diag: nothing received");
        eq(dr[14], "VO rpm-1 v-1 bst-1 kW-1 Nm-1 lg-1 qg-1 ped-1", "diag: options not received are -1");
        d.highOptions(2, 2, 1, 2, 0, 2, 2, 2);
        d.midOptions(2, 2);
        d.highFrequent(1, 100L, 1000, 0f, 0f, 1f, 1f, 1, 1, 1f, 1, 0);
        d.highFrequent(1, 110L, 1000, 0f, 0f, 1f, 1f, 1, 1, 1f, 1, 0);
        d.highFrequent(2, 120L, 1000, 0f, 0f, 1f, 1f, 1, 1, 1f, 1, 0);
        d.midFrequent(1, 120L, 1, 4);
        d.semiStatic(1, 120L, 100);
        d.datapool(MibrVehicleValues.OIL, MibrVehicleValues.DP_OK, 90, 0);
        d.datapool(MibrVehicleValues.COOLANT, MibrVehicleValues.DP_INVALID, 0, 0);
        dr = d.rows(130L);
        eq(dr[13], "DSI HF 3 · MF 1 · SS 1 · Gear2 · Oil dp:ok Clt dp:" + MibrVehicleValues.DASH, "diag: counters and datapool state");
        eq(dr[14], "VO rpm2 v2 bst1 kW2 Nm0 lg2 qg2 ped2", "diag: view option states");
        check(dr[13].length() <= 60 && dr[14].length() <= 60, "diag lines stay short");
        d.open();
        eq(d.rows(140L)[13], "DSI HF 0 · MF 0 · SS 0 · Gear2 · Oil dp:n/a Clt dp:n/a", "diag counters restart when the page opens");

        /* entry counter: a leave and re-enter inside one refresh tick (subscription stays) still starts a fresh session */
        MibrVehicleValues e = new MibrVehicleValues();
        e.attached(true);
        e.highOptions(OK, OK, OK, OK, OK, OK, OK, OK);
        check(!e.takeEntry(), "no entry noted: nothing to consume");
        e.noteEntry();
        check(e.takeEntry() && !e.takeEntry(), "an entry is consumed once");
        e.highFrequent(1, 10L, 2000, 0f, 0f, 1f, 1f, 1, 1, 50f, 1, 0);
        e.highFrequent(1, 20L, 4000, 0f, 0f, 1f, 1f, 1, 1, 90f, 1, 0);
        String[] er = e.rows(30L);
        eq(er[0], "Engine speed: 4000 1/min  ·  Min 2000  ·  Max 4000", "first visit collects Min/Max");
        e.noteEntry(); e.noteEntry();                         /* left and re-entered (twice) before the thread ticked */
        check(e.takeEntry() && !e.takeEntry(), "several entries count as one new session");
        er = e.rows(40L);
        eq(er[0], "Engine speed: " + MibrVehicleValues.DASH, "re-entry: Min/Max and values of the previous visit are gone");
        check(er[13].indexOf("HF 0") > 0, "re-entry: counters restart: " + er[13]);
        e.highFrequent(1, 50L, 3000, 0f, 0f, 1f, 1f, 1, 1, 70f, 1, 0);
        eq(e.rows(60L)[0], "Engine speed: 3000 1/min  ·  Min 3000  ·  Max 3000", "re-entry: Min/Max start with the new visit");

        /* German: decimal comma, German labels */
        MibrI18n.forced = "de_DE";
        MibrVehicleValues g = new MibrVehicleValues();
        g.attached(true);
        g.highOptions(OK, OK, OK, OK, OK, OK, OK, OK);
        g.highFrequent(1, 10L, 1000, 0f, 0f, 1.5f, 0f, 0, 0, 0f, 1, 0);
        r = g.rows(20L);
        eq(r[4], "Ladedruck (absolut): 1,50 bar  ·  Min 1,50  ·  Max 1,50", "German decimal comma");
        eq(r[12], "Quelle: DSI  ·  Aktualisierung 0,5 s", "German status");
        check(g.rows(20L)[13].indexOf("Gang-1") > 0 && g.rows(20L)[13].indexOf("Öl dp:") > 0, "German diag labels");
        eq(MibrVehicleValues.actionLabel(), "Min/Max zurücksetzen", "German action");
        MibrI18n.forced = "en_GB";
        eq(MibrVehicleValues.actionLabel(), "Reset min/max", "English action");

        MibrI18n.forced = null;
        System.out.println("MibrVehicleValuesTest PASS checks=" + checks);
    }
}
