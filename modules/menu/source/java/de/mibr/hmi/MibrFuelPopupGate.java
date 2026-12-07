package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * Decides whether the stock low-fuel "find a gas station" navigation offer is hidden while CarPlay navigates.
 * Only that offer is ever suppressed; the cluster reserve warning is not touched here.
 *
 * suppress() is true only if ALL hold: vehicle data to the iPhone is on, a CarPlay session is active, the
 * device (iPhone) owns navigation, the subscription file is fresh, and the iPhone asked for the fuel warning
 * (want bit 0x04). Any exception or unknown state answers false, so the stock popup shows.
 *
 * Subscription file /dev/shmem/mibr-vstatus.sub (RAM): one line "want=&lt;hex&gt; conn=&lt;n&gt; mono_ms=&lt;t&gt;".
 * The native writer rewrites it on every 0xA100/0xA102 request and on disconnect. A file older than the current
 * CarPlay session (Java records the start time in session(true)) is left over from an earlier session and is
 * not trusted.
 *
 * STATE: not wired yet. Nothing calls start(), session() or navOwner(); the call site in the stock code and the
 * DSICarplay listener (see start()) follow separately.
 */
public final class MibrFuelPopupGate {
    static final int WANT_FUEL = 0x04;
    /** File mtimes are coarse (1 s on some file systems): accept a file written this much before the session start. */
    static final long FRESH_TOLERANCE_MS = 2000L;
    static final String LOG = "/tmp/mibr-fuel-gate.log";
    static final long LOG_MAX = 65536L;

    /* injectable for host tests */
    static String subFile = "/dev/shmem/mibr-vstatus.sub";
    static MibrDurableSwitch vdataSwitch = MibrDurableSwitch.VEHICLE_DATA;
    static String logFile = LOG;

    private static boolean sessionActive, navDevice, started;
    private static long sessionStartMs;
    private static int lastState = -1;

    private MibrFuelPopupGate() { }

    /** Pure decision; the five inputs of suppress(). */
    static boolean decide(boolean vdataOn, boolean session, boolean navDevice, boolean fresh, int want) {
        return vdataOn && session && navDevice && fresh && (want & WANT_FUEL) != 0;
    }

    /** True if the stock navigation offer must be hidden now. Never throws. */
    public static boolean suppress() {
        boolean r = false;
        try {
            boolean session, nav;
            long start;
            synchronized (MibrFuelPopupGate.class) { session = sessionActive; nav = navDevice; start = sessionStartMs; }
            if (session && nav) {
                boolean vdata = vdataSwitch.persistedOn();
                File f = new File(subFile);
                int want = parseWant(readSmall(f));
                boolean fresh = want >= 0 && isFresh(f.lastModified(), start);
                r = decide(vdata, session, nav, fresh, want < 0 ? 0 : want);
            }
        } catch (Throwable t) {
            r = false;
        }
        changed(r ? 1 : 0);
        return r;
    }

    /** CarPlay session started or ended; either way the navigation owner is unknown again. */
    static synchronized void session(boolean active) {
        sessionActive = active;
        navDevice = false;
        sessionStartMs = active ? System.currentTimeMillis() : 0L;
        log("session " + (active ? "active" : "inactive"));
    }

    /** True if the iPhone (not the car) owns the navigation application. */
    static synchronized void navOwner(boolean device) {
        if (navDevice != device) log("nav owner " + (device ? "device" : "other"));
        navDevice = device;
    }

    /** Pure freshness rule: written no earlier than the session start (minus tolerance). */
    static boolean isFresh(long mtime, long sessionStart) {
        return sessionStart > 0L && mtime > 0L && mtime >= sessionStart - FRESH_TOLERANCE_MS;
    }

    /** Parses "want=&lt;hex&gt; conn=&lt;n&gt; mono_ms=&lt;t&gt;"; the want mask, or -1 if missing or garbled. */
    static int parseWant(String text) {
        if (text == null) return -1;
        String line = text.trim();
        if (line.length() == 0 || line.indexOf('\n') >= 0) return -1;
        String[] p = split(line);
        if (p.length != 3 || !p[0].startsWith("want=") || !p[1].startsWith("conn=") || !p[2].startsWith("mono_ms=")) return -1;
        String hex = p[0].substring(5);
        if (hex.length() == 0 || hex.length() > 8 || !digits(p[1].substring(5), 10) || !digits(p[2].substring(8), 10)) return -1;
        if (!digits(hex, 16)) return -1;
        try { return (int) Long.parseLong(hex, 16); } catch (Throwable t) { return -1; }
    }

    private static String[] split(String s) {
        java.util.Vector v = new java.util.Vector();
        int i = 0, n = s.length();
        while (i < n) {
            while (i < n && s.charAt(i) == ' ') i++;
            int j = i;
            while (j < n && s.charAt(j) != ' ') j++;
            if (j > i) v.addElement(s.substring(i, j));
            i = j;
        }
        String[] r = new String[v.size()];
        v.copyInto(r);
        return r;
    }

    private static boolean digits(String s, int radix) {
        if (s.length() == 0 || s.length() > 20) return false;
        for (int i = 0; i < s.length(); i++) if (Character.digit(s.charAt(i), radix) < 0) return false;
        return true;
    }

    private static String readSmall(File f) {
        FileInputStream in = null;
        try {
            long len = f.length();
            if (len <= 0L || len > 128L) return null;
            byte[] b = new byte[(int) len];
            in = new FileInputStream(f);
            int n = 0, k;
            while (n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k;
            return n == b.length ? new String(b, 0, n, "US-ASCII") : null;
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

    /**
     * Registers the DSICarplay listener once. TODO: the OEM listener interface and callback names are not in
     * this repository (only DSICarplay.requestNightMode and getService are used in MibrRgiCockpit). The intended
     * wiring, to be filled in from the local OEM sources without guessing signatures:
     * updateMode(Resource[], AppState[], int validity): an AppState with getAppStateID()==APPLICATIONID_NAVIGATION
     * and getOwner()==APPLICATIONOWNER_DEVICE calls navOwner(true); an invalid validity calls navOwner(false);
     * a session/connection callback calls session(boolean).
     */
    static synchronized void start() {
        if (started) return;
        started = true;
        try {
            log("start: DSICarplay listener not wired yet");
        } catch (Throwable ignored) { }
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
