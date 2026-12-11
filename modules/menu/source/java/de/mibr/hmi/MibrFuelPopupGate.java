package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * Decides whether the stock low-fuel "find a gas station" navigation offer is hidden while CarPlay navigates.
 * Only that offer is ever suppressed; the cluster reserve warning is not touched here.
 *
 * suppress() is true only if ALL hold: vehicle data to the iPhone is on, the route guidance snapshot of the
 * mibr-rgi helper (/dev/shmem/mibr-rgi.guidance) is complete and fresh (its heartbeat changed within 5 s, the
 * rule MibrRgiCockpit uses), the phone guides (route set, rerouting, on the way or arrived), and the iPhone
 * subscribed to the range warning (snapshot key vs_want, bit 0x04). Any exception or unknown state answers
 * false, so the stock popup shows.
 *
 * Works only while the CarPlay route guidance receiver (menu "CarPlay-Navigation") is on: otherwise the helper
 * writes no fresh snapshot and the stock popup always shows. This class has no CarPlay listener of its own.
 */
public final class MibrFuelPopupGate {
    static final int WANT_FUEL = 0x04;
    static final long STALE_MS = 5000L;
    static final String LOG = "/tmp/mibr-fuel-gate.log";
    static final long LOG_MAX = 65536L;

    /* injectable for host tests */
    /* same file as MibrRgiCockpit.GUIDANCE (not referenced: that class needs OEM classes) */
    static String guidanceFile = "/dev/shmem/mibr-rgi.guidance";
    static MibrDurableSwitch vdataSwitch = MibrDurableSwitch.VEHICLE_DATA;
    static String logFile = LOG;
    static long fakeNow = 0L;

    private static String lastHeartbeat = "";
    private static long heartbeatSeenAt;
    private static int lastState = -1;

    private MibrFuelPopupGate() { }

    /** Pure decision. */
    static boolean decide(boolean vdataOn, boolean fresh, boolean guiding, int want) {
        return vdataOn && fresh && guiding && (want & WANT_FUEL) != 0;
    }

    /** True if the stock navigation offer must be hidden now. Never throws. */
    public static boolean suppress() {
        boolean r = false;
        try {
            if (vdataSwitch.persistedOn()) {
                MibrRgiGuidance g = fresh(read());
                r = g != null && decide(true, true, g.guiding(), g.vehicleStatusWant);
            }
        } catch (Throwable t) {
            r = false;
        }
        changed(r ? 1 : 0);
        return r;
    }

    private static long now() { return fakeNow != 0L ? fakeNow : System.currentTimeMillis(); }

    /** A snapshot counts while its heartbeat changed within STALE_MS. */
    private static synchronized MibrRgiGuidance fresh(MibrRgiGuidance g) {
        if (g == null) return null;
        long t = now();
        if (!g.heartbeat.equals(lastHeartbeat)) { lastHeartbeat = g.heartbeat; heartbeatSeenAt = t; }
        return t - heartbeatSeenAt <= STALE_MS ? g : null;
    }

    private static MibrRgiGuidance read() {
        File f = new File(guidanceFile);
        long n = f.length();
        if (n <= 0L || n > 8192L) return null;
        FileInputStream in = null;
        try {
            byte[] b = new byte[(int) n];
            in = new FileInputStream(f);
            int got = 0, k;
            while (got < b.length && (k = in.read(b, got, b.length - got)) > 0) got += k;
            return MibrRgiGuidance.parse(new String(b, 0, got, "UTF-8"));
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private static synchronized void changed(int state) {
        if (state == lastState) return;
        lastState = state;
        log(state == 1 ? "popup hidden" : "popup shown");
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
