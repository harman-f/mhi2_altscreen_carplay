package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

/**
 * iPhone battery level for the instrument cluster while the cockpit telephone uses the stock CarPlay BAP
 * telephone binding (which has no battery function). Pure logic; MibrCarPlayBatteryLevelStage sends the result.
 *
 * The level comes from the route guidance snapshot of the mibr-rgi helper (keys batt_level, batt_chg: iAP2
 * PowerUpdate, 0xAE01). It counts only while the snapshot is complete and fresh (heartbeat changed within 5 s)
 * and the "vehicle data to the iPhone" switch is on, the same switch as MibrFuelPopupGate. A route need not be
 * active. Every error or unknown state answers "not available" (254) / not critical. Works only while the
 * CarPlay route guidance receiver is on, because only then the helper writes a fresh snapshot.
 *
 * The five buckets (19/39/59/79/100, 254 = not available) are those of the stock MobileBatteryLevel stage.
 */
public final class MibrPhoneBattery {
    /** BAP value: level not available from the connected device. */
    public static final int NOT_AVAILABLE = 254;
    /** BAP value: no device connected. */
    public static final int NO_DEVICE = 255;
    /* iAP2 BatteryChargingState values meaning the phone is charging (1) or full on power (2) */
    static final int CHG_CHARGING = 1, CHG_CHARGED = 2;
    static final String LOG = "/tmp/mibr-phone-battery.log";
    static final long LOG_MAX = 16384L;

    /* injectable for host tests */
    static String guidanceFile = "/dev/shmem/mibr-rgi.guidance";
    static MibrDurableSwitch vdataSwitch = MibrDurableSwitch.VEHICLE_DATA;
    static String logFile = LOG;
    static long fakeNow = 0L;

    private static final MibrRgiSnapshot snapshot = new MibrRgiSnapshot();
    private static int lastLevel = -1;
    private static boolean lastCritical;

    private MibrPhoneBattery() { }

    /** Pure mapping of a percentage (clamped to 0..100) to the BAP bucket. */
    static int bucket(int percent) {
        int p = percent < 0 ? 0 : percent > 100 ? 100 : percent;
        return p < 20 ? 19 : p < 40 ? 39 : p < 60 ? 59 : p < 80 ? 79 : 100;
    }

    /** Pure decision: below 20 percent and not on the charger. Unknown level is never critical. */
    static boolean isCritical(int level, int chg) {
        return level >= 0 && level < 20 && chg != CHG_CHARGING && chg != CHG_CHARGED;
    }

    /** True if the battery function is offered at all (same switch as the fuel gate). Never throws. */
    public static boolean enabled() {
        try {
            return vdataSwitch.persistedOn();
        } catch (Throwable t) {
            return false;
        }
    }

    /** BAP charge level now: 254 when unknown, stale or the switch is off. Never throws. */
    public static int bapLevel() {
        int r = NOT_AVAILABLE;
        try {
            MibrRgiGuidance g = current();
            if (g != null && g.battLevel >= 0) r = bucket(g.battLevel);
        } catch (Throwable t) {
            r = NOT_AVAILABLE;
        }
        changed(r, lastCritical);
        return r;
    }

    /** True while the phone battery is known to be below 20 percent and not charging. Never throws. */
    public static boolean critical() {
        boolean r = false;
        try {
            MibrRgiGuidance g = current();
            r = g != null && isCritical(g.battLevel, g.battChg);
        } catch (Throwable t) {
            r = false;
        }
        changed(lastLevel, r);
        return r;
    }

    private static MibrRgiGuidance current() {
        return vdataSwitch.persistedOn() ? snapshot.fresh(guidanceFile, fakeNow) : null;
    }

    private static synchronized void changed(int level, boolean critical) {
        if (level == lastLevel && critical == lastCritical) return;
        lastLevel = level;
        lastCritical = critical;
        log("level=" + level + " critical=" + critical);
    }

    private static void log(String msg) {
        FileOutputStream out = null;
        try {
            File f = new File(logFile);
            if (f.length() > LOG_MAX) return;
            out = new FileOutputStream(logFile, true);
            out.write((System.currentTimeMillis() + " " + msg + "\n").getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }
}
