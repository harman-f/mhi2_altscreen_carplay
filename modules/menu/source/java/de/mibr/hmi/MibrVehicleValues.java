package de.mibr.hmi;

/**
 * Snapshot, min/max and text rows of the menu page "Fahrzeugwerte" / "Vehicle values". Pure logic without any DSI
 * type: MibrVehicleSource extracts the plain numbers from the DSI structs and hands them over here, so the rules
 * below are testable on the host.
 *
 * Rules (owner requirement: only genuine measured values, never simulated, estimated or substitute values):
 * - a value is shown only when the callback delivered it with the DSI valid flag (result 1), the matching view
 *   option says NORMAL_OPERATION (state 2) and, where the struct carries one, its own value state is valid.
 *   View option state 0 (not existing), 1 (not accessible) or not received yet shows the dash. No fallback value.
 * - min/max are taken from valid samples only, since the page was opened or since the last reset.
 * - callbacks write into this small object only (synchronized, primitives, no allocation per sample); the page
 *   reads it on its own throttled refresh (REFRESH_MS).
 *
 * Unit assumptions (the DSI structs carry no unit text; taken from the way the stock sport page treats the
 * values, NOT measured on a vehicle yet):
 * - engineSpeed: 1/min. absChargingAirPressure: bar, absolute (the stock page multiplies by 100 for a two-decimal
 *   bar display, or by 14.50326 * 10 for psi). currentOutputPower and the rated maxOutputPower: kW.
 *   currentTorque: Nm. acceleratorPosition: percent. vehicleSpeed: own unit field (km/h or mph, shown as is).
 * - longitudinalAcceleration: m/s2, divided by 9.81 to g (as the stock G-meter does).
 *   lateralAcceleration: used directly as g (as the stock G-meter does); LAT_DIVISOR is the one place to change
 *   this if a vehicle comparison shows m/s2.
 * - oil and coolant temperature: NOT taken from DSI here (no own DSICarKombi registration, so the factory on-board
 *   computer listener cannot be disturbed). MibrVehicleSource reads, read-only, the integer/boolean values the
 *   factory on-board computer already publishes in the ASL datapool (value, valid flag, unit 0 = Celsius / 1 =
 *   Fahrenheit; Fahrenheit is converted to Celsius). The factory clamps to 50..150 Celsius (oil) / 50..130
 *   Celsius (coolant) and sets "valid" to false outside, which is the dash here, never a clamped number.
 * - freshness: when no DynamicVehicleInfoHighFrequent event arrived for HF_STALE_MS, the high frequent values
 *   (rpm, speed, boost, power, torque, accelerations, pedal) show the dash instead of the old number.
 * Source 1.2 style (J9): no generics, StringBuffer, no String.format.
 */
final class MibrVehicleValues {
    /** Page refresh period in ms (one tick of the menu refresh thread while the page is open). */
    static final long REFRESH_MS = 500L;
    /** No callback for this long: the status line says "no data". */
    static final long STALE_MS = 5000L;
    /** No HighFrequent event for this long: the high frequent values are stale and show the dash. */
    static final long HF_STALE_MS = 3000L;
    static final String DASH = "–";

    /** CarConstants.VIEWOPTIONSTATE_NORMAL_OPERATION. Everything else (0 not existing, 1 not accessible) is no value. */
    static final int VIEW_OK = 2;
    /** DSIListener.ATTRVALIDFLAG_VALID: the result argument of a callback. */
    static final int RESULT_VALID = 1;
    /** CarConstants.BCVALUESTATE_VALID. */
    static final int STATE_VALID = 1;
    static final double LONG_DIVISOR = 9.81;
    static final double LAT_DIVISOR = 1.0;

    static final int RPM = 0, SPEED = 1, BOOST = 2, POWER = 3, TORQUE = 4, LONG_G = 5, LAT_G = 6, PEDAL = 7,
        GEAR = 8, MODE = 9, OIL = 10, COOLANT = 11, RATED = 12, CHANNELS = 13;
    private static final int UNSET = -1;
    /** Channels with a Min/Max column. */
    private static final boolean[] TRACKED = {
        true, true, true, true, true, true, true, false, false, false, true, true, false };
    private static final double[] LOW = {
        0, 0, 0, -1000, -10000, -20, -20, 0, 0, 0, -50, -50, 1 };
    private static final double[] HIGH = {
        20000, 700, 10, 3000, 10000, 20, 20, 100, 10, 20, 300, 300, 3000 };

    private static final MibrVehicleValues SHARED = new MibrVehicleValues();

    private final int[] option = new int[CHANNELS];
    private final boolean[] raw = new boolean[CHANNELS];
    private final double[] now = new double[CHANNELS];
    private final boolean[] seen = new boolean[CHANNELS];
    private final double[] min = new double[CHANNELS];
    private final double[] max = new double[CHANNELS];
    private final int[] dp = new int[2];
    private int speedUnit;
    private long lastData;
    private long lastHigh;
    private int countHigh, countMid, countSemi;
    private boolean attached;
    private String failure;

    MibrVehicleValues() {
        for (int i = 0; i < CHANNELS; i++) option[i] = UNSET;
        option[OIL] = VIEW_OK;      /* datapool channels: the factory's own valid flag decides, no view option here */
        option[COOLANT] = VIEW_OK;
        dp[0] = dp[1] = DP_NONE;
    }

    /** Datapool read state of oil / coolant: not read yet or no access, factory says not valid, valid. */
    static final int DP_NONE = 0, DP_INVALID = 1, DP_OK = 2;

    static MibrVehicleValues shared() { return SHARED; }

    /* ---- writers (callbacks, any thread) ---- */

    /** Fresh page opening: dynamic values and Min/Max start empty; view options and the rated power stay. */
    synchronized void open() {
        for (int i = 0; i < CHANNELS; i++) {
            if (i == RATED) continue;
            raw[i] = false;
            seen[i] = false;
        }
        lastData = 0L;
        lastHigh = 0L;
        countHigh = 0;
        countMid = 0;
        countSemi = 0;
        dp[0] = dp[1] = DP_NONE;
        failure = null;
    }

    /** Min/Max start again from the value on screen (if it is valid), otherwise from the next sample. */
    /* Entry counter: show() notes every entry into the page, the refresh thread consumes it. A leave and re-enter inside
     * one refresh tick is invisible to the thread (it never sees "not on the page"), so without the counter the session
     * (Min/Max, counters) of the previous visit would continue. */
    private int entries;
    private int entriesTaken;
    synchronized void noteEntry() { entries++; }
    /** true (and a fresh session via open()) when the page was entered since the last call; any number of entries count once. */
    synchronized boolean takeEntry() {
        if (entries == entriesTaken) return false;
        entriesTaken = entries;
        open();
        return true;
    }

    void resetMinMax() { resetMinMax(System.currentTimeMillis()); }

    synchronized void resetMinMax(long at) {
        for (int i = 0; i < CHANNELS; i++) {
            seen[i] = false;
            if (TRACKED[i] && valid(i, at)) track(i, now[i]);
        }
    }

    synchronized void attached(boolean on) {
        attached = on;
        if (!on) lastData = 0L;
    }

    /** The source could not attach or died: the status line shows the class name, never a value. */
    synchronized void failed(String what) { failure = what; attached = false; }

    private boolean valid(int ch) {
        return raw[ch] && option[ch] == VIEW_OK;
    }

    private static boolean highChannel(int ch) {
        return ch == RPM || ch == SPEED || ch == BOOST || ch == POWER || ch == TORQUE || ch == LONG_G
            || ch == LAT_G || ch == PEDAL;
    }

    /** valid(ch) and, for the high frequent channels, an event within HF_STALE_MS before at. */
    private boolean valid(int ch, long at) {
        if (!valid(ch)) return false;
        return !highChannel(ch) || (lastHigh != 0L && at - lastHigh <= HF_STALE_MS);
    }

    private void put(int ch, boolean ok, double v, long at) {
        lastData = at;
        store(ch, ok, v);
    }

    private void store(int ch, boolean ok, double v) {        raw[ch] = ok && v == v && v >= LOW[ch] && v <= HIGH[ch];
        if (!raw[ch]) return;
        now[ch] = v;
        if (TRACKED[ch] && option[ch] == VIEW_OK) track(ch, v);
    }

    private void track(int ch, double v) {
        if (!seen[ch]) { seen[ch] = true; min[ch] = v; max[ch] = v; return; }
        if (v < min[ch]) min[ch] = v;
        if (v > max[ch]) max[ch] = v;
    }

    /** View option states of DynamicVehicleInfoHighFrequentViewOptions (-1 = not delivered). */
    synchronized void highOptions(int rpm, int speed, int boost, int power, int torque, int lng, int lat, int pedal) {
        setOption(RPM, rpm); setOption(SPEED, speed); setOption(BOOST, boost); setOption(POWER, power);
        setOption(TORQUE, torque); setOption(LONG_G, lng); setOption(LAT_G, lat); setOption(PEDAL, pedal);
    }

    private void setOption(int ch, int state) {
        boolean was = option[ch] == VIEW_OK;
        option[ch] = state;
        if (!was && state == VIEW_OK && raw[ch] && TRACKED[ch]) track(ch, now[ch]);
    }

    /** DynamicVehicleInfoHighFrequent (attribute 14). speedState is CarBCSpeed.speedValueState. */
    synchronized void highFrequent(int result, long at, int rpm, float lng, float lat, float absBoost, float power,
                                   int torque, int pedal, float speed, int speedState, int unit) {
        boolean ok = result == RESULT_VALID;
        countHigh++;
        lastHigh = at;
        put(RPM, ok, rpm, at);
        put(LONG_G, ok, lng / LONG_DIVISOR, at);
        put(LAT_G, ok, lat / LAT_DIVISOR, at);
        put(BOOST, ok, absBoost, at);
        put(POWER, ok, power, at);
        put(TORQUE, ok, torque, at);
        put(PEDAL, ok, pedal, at);
        put(SPEED, ok && speedState == STATE_VALID, speed, at);
        speedUnit = unit;
    }

    /** DynamicVehicleInfoMidFrequentViewOptions (attribute 13). */
    synchronized void midOptions(int gear, int mode) { setOption(GEAR, gear); setOption(MODE, mode); }

    /** DynamicVehicleInfoMidFrequent (attribute 15): currentGear and automaticGearShiftTransMode. */
    synchronized void midFrequent(int result, long at, int gear, int mode) {
        boolean ok = result == RESULT_VALID;
        countMid++;
        put(GEAR, ok, gear, at);
        put(MODE, ok, mode, at);
    }

    /** SemiStaticDataViewOptions (attribute 16). */
    synchronized void semiOptions(int maxPower) { setOption(RATED, maxPower); }

    /** SemiStaticVehicleData (attribute 17): the rated maximum power; 0 or less means "not known". */
    synchronized void semiStatic(int result, long at, int maxPower) {
        countSemi++;
        put(RATED, result == RESULT_VALID, maxPower, at);
    }

    /**
     * Oil (ch OIL) or coolant (ch COOLANT) as published by the factory on-board computer in the ASL datapool,
     * read by MibrVehicleSource. status: DP_NONE (datapool not readable), DP_INVALID (factory valid flag false) or
     * DP_OK (valid; value as the factory stores it, unit 0 = Celsius, 1 = Fahrenheit). Does not count as a DSI
     * callback for the status line.
     */
    synchronized void datapool(int ch, int status, int value, int unit) {
        if (ch != OIL && ch != COOLANT) return;
        dp[ch - OIL] = status;
        double c = value;
        if (unit == 1) c = (c - 32.0) * 5.0 / 9.0;
        store(ch, status == DP_OK, c);
    }

    /**
     * Attach / detach the DSI source (MibrVehicleSource.setActive), looked up by name: this class and the menu
     * stay free of any DSI type, so the host tests compile and run without the DSI classes. Never throws; where
     * the source cannot be loaded the page shows "error (class)" instead of values.
     */
    static void source(boolean on) {
        try {
            Class c = Class.forName("de.mibr.hmi.MibrVehicleSource");
            c.getDeclaredMethod("setActive", new Class[] { Boolean.TYPE })
                .invoke(null, new Object[] { on ? Boolean.TRUE : Boolean.FALSE });
        } catch (Throwable t) {
            if (on) shared().failed(t.getClass().getName());
        }
    }

    /* ---- text ---- */

    /** Decimal text without String.format; the dash for anything that is no finite number. */
    static String fmt(double v, int decimals, boolean comma) {
        if (v != v || v > 1e15 || v < -1e15) return DASH;
        long scale = 1L;
        for (int i = 0; i < decimals; i++) scale *= 10L;
        boolean neg = v < 0;
        long r = Math.round((neg ? -v : v) * scale);
        if (r == 0L) neg = false;
        StringBuffer b = new StringBuffer();
        if (neg) b.append('-');
        b.append(r / scale);
        if (decimals > 0) {
            b.append(comma ? ',' : '.');
            String f = Long.toString(r % scale);
            for (int i = f.length(); i < decimals; i++) b.append('0');
            b.append(f);
        }
        return b.toString();
    }

    private static String num(double v, int decimals) { return fmt(v, decimals, MibrI18n.german()); }

    private String line(String label, int ch, int decimals, String unit, long at) {
        StringBuffer b = new StringBuffer(label).append(": ");
        if (valid(ch, at)) b.append(num(now[ch], decimals)).append(' ').append(unit); else b.append(DASH);
        if (TRACKED[ch] && seen[ch])
            b.append("  ·  Min ").append(num(min[ch], decimals)).append("  ·  Max ").append(num(max[ch], decimals));
        return b.toString();
    }

    /** Selector letter of automaticGearShiftTransMode (DSICarVehicleStates.GEARTRANSMISSIONMODE_*), or null. */
    static String modeLetter(int mode) {
        switch (mode) {
            case 1: return "P";
            case 2: return "R";
            case 3: return "N";
            case 4: return "D";
            case 5: return "S";
            case 6: case 7: return "M";
            case 8: return "E";
            case 9: return "B";
            default: return null;
        }
    }

    private String gearText() {
        String letter = valid(MODE) ? modeLetter((int) now[MODE]) : null;
        String gear = valid(GEAR) && now[GEAR] >= 1 && now[GEAR] <= 10 ? Integer.toString((int) now[GEAR]) : null;
        if (letter == null && gear == null) return DASH;
        return (letter == null ? "" : letter) + (gear == null ? "" : letter == null ? gear : " " + gear);
    }

    /**
     * Numbers for the compact board (MibrGaugeBoardModel): validity (with the high-frequent freshness rule),
     * value, Min/Max since the page was opened, gear text and a status text when there is nothing to show.
     * Same rules as rows(); nothing is substituted.
     */
    synchronized void fillBoard(MibrGaugeBoardModel.In in, long at) {
        for (int i = 0; i < CHANNELS; i++) {
            in.ok[i] = valid(i, at);
            in.val[i] = now[i];
            in.hasMax[i] = TRACKED[i] && seen[i];
            in.min[i] = min[i];
            in.max[i] = max[i];
        }
        in.gear = gearText();
        in.mph = speedUnit == 1;
        boolean quiet = failure != null || !attached || lastData == 0L || at - lastData > STALE_MS;
        in.status = quiet ? status(at) : null;
    }

    /** Status line: source, refresh period, or the reason there is nothing to show. */
    synchronized String status(long at) {
        String head = MibrI18n.pick("Quelle: DSI", "Source: DSI") + "  ·  ";
        if (failure != null) return head + MibrI18n.pick("Fehler (", "error (") + failure + ")";
        if (!attached || lastData == 0L || at - lastData > STALE_MS) return head + MibrI18n.pick("keine Daten", "no data");
        return head + MibrI18n.pick("Aktualisierung ", "refresh ") + num(REFRESH_MS / 1000.0, 1) + " s";
    }

    /** 12 value rows, the status line and the two diagnostic lines. */
    static final int ROWS = 15;

    private String dpText(int ch) {
        int d = dp[ch - OIL];
        return d == DP_OK ? "ok" : d == DP_INVALID ? DASH : "n/a";
    }

    /**
     * Two raw-state lines for the vehicle test: event counters since the page was opened (HF high, MF mid, SS
     * semi-static), the gear view option state, the datapool read state of oil / coolant (ok, dash = factory says
     * not valid, n/a = datapool not readable) and the high frequent view option states (-1 = not received yet).
     */
    private String[] diag() {
        String[] d = new String[2];
        d[0] = "DSI HF " + countHigh + " · MF " + countMid + " · SS " + countSemi + " · "
            + MibrI18n.pick("Gang", "Gear") + option[GEAR] + " · " + MibrI18n.pick("Öl", "Oil") + " dp:" + dpText(OIL)
            + " " + MibrI18n.pick("Kü", "Clt") + " dp:" + dpText(COOLANT);
        d[1] = "VO rpm" + option[RPM] + " v" + option[SPEED] + " bst" + option[BOOST] + " kW" + option[POWER]
            + " Nm" + option[TORQUE] + " lg" + option[LONG_G] + " qg" + option[LAT_G] + " ped" + option[PEDAL];
        return d;
    }

    /** The 15 value/status/diagnostic rows, in display order (the action row is added by the menu). */
    synchronized String[] rows(long at) {
        String[] out = new String[ROWS];
        out[0] = line(MibrI18n.pick("Drehzahl", "Engine speed"), RPM, 0, "1/min", at);
        out[1] = MibrI18n.pick("Geschwindigkeit", "Speed") + ": " + (valid(SPEED, at)
            ? num(now[SPEED], 0) + (speedUnit == 1 ? " mph" : " km/h") : DASH);
        out[2] = MibrI18n.pick("Gang", "Gear") + ": " + gearText();
        out[3] = MibrI18n.pick("Gaspedal", "Accelerator") + ": " + (valid(PEDAL, at) ? num(now[PEDAL], 0) + " %" : DASH);
        out[4] = line(MibrI18n.pick("Ladedruck (absolut)", "Boost (absolute)"), BOOST, 2, "bar", at);
        out[5] = line(MibrI18n.pick("Leistung", "Power"), POWER, 0, "kW", at);
        out[6] = MibrI18n.pick("Motorleistung max. (Fahrzeugdaten)", "Engine power max. (vehicle data)") + ": "
            + (valid(RATED) ? num(now[RATED], 0) + " kW" : DASH);
        out[7] = line(MibrI18n.pick("Drehmoment", "Torque"), TORQUE, 0, "Nm", at);
        out[8] = line(MibrI18n.pick("Längsbeschleunigung", "Longitudinal acceleration"), LONG_G, 2, "g", at);
        out[9] = line(MibrI18n.pick("Querbeschleunigung", "Lateral acceleration"), LAT_G, 2, "g", at);
        out[10] = line(MibrI18n.pick("Öltemperatur", "Oil temperature"), OIL, 0, "°C", at);
        out[11] = line(MibrI18n.pick("Kühlmitteltemperatur", "Coolant temperature"), COOLANT, 0, "°C", at);
        out[12] = status(at);
        String[] d = diag();
        out[13] = d[0];
        out[14] = d[1];
        return out;
    }

    static String actionLabel() { return MibrI18n.pick("Min/Max zurücksetzen", "Reset min/max"); }
}
