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
 * - oil and coolant temperature: CarBCTemperature with its own unit field; Fahrenheit is converted to Celsius.
 * Source 1.2 style (J9): no generics, StringBuffer, no String.format.
 */
final class MibrVehicleValues {
    /** Page refresh period in ms (one tick of the menu refresh thread while the page is open). */
    static final long REFRESH_MS = 500L;
    /** No callback for this long: the status line says "no data". */
    static final long STALE_MS = 5000L;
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
        true, false, true, true, true, true, true, false, false, false, true, true, false };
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
    private int speedUnit;
    private long lastData;
    private boolean attached;
    private String failure;

    MibrVehicleValues() {
        for (int i = 0; i < CHANNELS; i++) option[i] = UNSET;
    }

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
        failure = null;
    }

    /** Min/Max start again from the value on screen (if it is valid), otherwise from the next sample. */
    synchronized void resetMinMax() {
        for (int i = 0; i < CHANNELS; i++) {
            seen[i] = false;
            if (TRACKED[i] && valid(i)) track(i, now[i]);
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

    private void put(int ch, boolean ok, double v, long at) {
        lastData = at;
        raw[ch] = ok && v == v && v >= LOW[ch] && v <= HIGH[ch];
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
        put(GEAR, ok, gear, at);
        put(MODE, ok, mode, at);
    }

    /** SemiStaticDataViewOptions (attribute 16). */
    synchronized void semiOptions(int maxPower) { setOption(RATED, maxPower); }

    /** SemiStaticVehicleData (attribute 17): the rated maximum power; 0 or less means "not known". */
    synchronized void semiStatic(int result, long at, int maxPower) {
        put(RATED, result == RESULT_VALID, maxPower, at);
    }

    /** BCViewOptions (DSICarKombi attribute 4): oilTemperatureValue and coolantTemperature. */
    synchronized void kombiOptions(int oil, int coolant) { setOption(OIL, oil); setOption(COOLANT, coolant); }

    /** DSICarKombi attributes 64 (oil) and 63 (coolant). unit: CarConstants.TEMPERATUREUNIT_C 0 / _F 1. */
    synchronized void temperature(int ch, int result, long at, int state, float value, int unit) {
        if (ch != OIL && ch != COOLANT) return;
        double c = value;
        if (unit == 1) c = (c - 32.0) * 5.0 / 9.0;
        put(ch, result == RESULT_VALID && state == STATE_VALID, c, at);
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

    private String line(String label, int ch, int decimals, String unit) {
        StringBuffer b = new StringBuffer(label).append(": ");
        if (valid(ch)) b.append(num(now[ch], decimals)).append(' ').append(unit); else b.append(DASH);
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

    /** Status line: source, refresh period, or the reason there is nothing to show. */
    synchronized String status(long at) {
        String head = MibrI18n.pick("Quelle: DSI", "Source: DSI") + "  ·  ";
        if (failure != null) return head + MibrI18n.pick("Fehler (", "error (") + failure + ")";
        if (!attached || lastData == 0L || at - lastData > STALE_MS) return head + MibrI18n.pick("keine Daten", "no data");
        return head + MibrI18n.pick("Aktualisierung ", "refresh ") + num(REFRESH_MS / 1000.0, 1) + " s";
    }

    static final int ROWS = 13;

    /** The 13 value/status rows, in display order (the action row is added by the menu). */
    synchronized String[] rows(long at) {
        String[] out = new String[ROWS];
        out[0] = line(MibrI18n.pick("Drehzahl", "Engine speed"), RPM, 0, "1/min");
        out[1] = MibrI18n.pick("Geschwindigkeit", "Speed") + ": " + (valid(SPEED)
            ? num(now[SPEED], 0) + (speedUnit == 1 ? " mph" : " km/h") : DASH);
        out[2] = MibrI18n.pick("Gang", "Gear") + ": " + gearText();
        out[3] = MibrI18n.pick("Gaspedal", "Accelerator") + ": " + (valid(PEDAL) ? num(now[PEDAL], 0) + " %" : DASH);
        out[4] = line(MibrI18n.pick("Ladedruck (absolut)", "Boost (absolute)"), BOOST, 2, "bar");
        out[5] = line(MibrI18n.pick("Leistung", "Power"), POWER, 0, "kW");
        out[6] = MibrI18n.pick("Motorleistung max. (Fahrzeugdaten)", "Engine power max. (vehicle data)") + ": "
            + (valid(RATED) ? num(now[RATED], 0) + " kW" : DASH);
        out[7] = line(MibrI18n.pick("Drehmoment", "Torque"), TORQUE, 0, "Nm");
        out[8] = line(MibrI18n.pick("Längsbeschleunigung", "Longitudinal acceleration"), LONG_G, 2, "g");
        out[9] = line(MibrI18n.pick("Querbeschleunigung", "Lateral acceleration"), LAT_G, 2, "g");
        out[10] = line(MibrI18n.pick("Öltemperatur", "Oil temperature"), OIL, 0, "°C");
        out[11] = line(MibrI18n.pick("Kühlmitteltemperatur", "Coolant temperature"), COOLANT, 0, "°C");
        out[12] = status(at);
        return out;
    }

    static String actionLabel() { return MibrI18n.pick("Min/Max zurücksetzen", "Reset min/max"); }
}
