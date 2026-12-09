package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * Decides whether the stock StateWLANMain may keep the WLAN role "client" (or "combined") while a SIM is inserted;
 * the stock code forces the hotspot (AP) role back in that case (dsiWLANUpdateRole).
 *
 * allowClientWithSim() is true only if the option file of the MIBR wireless module (option "wlansim",
 * /mnt/app/root/mibr/config/features/wireless-wlansim.conf, same switch format as wireless-lteopen.conf: line 1 magic
 * MIBR_WIRELESS_WLANSIM/1, line 2 revision=N, line 3 value=on) says on. A missing, unreadable or damaged file, the
 * default and any exception answer false, so the stock behaviour stays.
 *
 * Cheap: the file is re-read at most every 30 s, or at once when its lastModified/length changed (that check is
 * itself throttled to once per second). Only state changes are logged.
 */
public final class MibrWlanSimGate {
    static final String MAGIC = "MIBR_WIRELESS_WLANSIM/1";
    static final String FILE = "/mnt/app/root/mibr/config/features/wireless-wlansim.conf";
    static final String LOG = "/tmp/mibr-wlansim-gate.log";
    static final long LOG_MAX = 65536L;
    static final long RECHECK_MS = 30000L;
    static final long STAT_MS = 1000L;

    /* injectable for host tests */
    static String switchFile = FILE;
    static String logFile = LOG;
    static long fakeNow = 0L;

    private static boolean cached;
    private static boolean loaded;
    private static long readAt;
    private static long statAt;
    private static long seenModified = -1L;
    private static long seenLength = -1L;
    private static int lastState = -1;

    private MibrWlanSimGate() { }

    /** Applied by the ASM patch to the result of the stock isSimOrSurfstickInserted() in StateWLANMain.dsiWLANUpdateRole: the hotspot role is forced only if the stock check holds and the switch does not allow a client with SIM. Never throws. */
    public static boolean filterSimAp(boolean stockSimInserted) {
        return stockSimInserted && !allowClientWithSim();
    }

    /** True if the stock "SIM inserted: force hotspot role" step must be skipped. Never throws. */
    public static boolean allowClientWithSim() {
        boolean r = false;
        try {
            r = current();
        } catch (Throwable t) {
            r = false;
        }
        changed(r ? 1 : 0);
        return r;
    }

    /** Pure parser of the switch file content: true only for the exact magic, a value= line and value "on". */
    static boolean parse(String text) {
        if (text == null) return false;
        String[] lines = split(text);
        if (lines.length < 3 || !lines[0].equals(MAGIC)) return false;
        String v = null;
        if (lines[2].startsWith("value=")) v = lines[2].substring(6);
        return v != null && v.equals("on");
    }

    private static String[] split(String text) {
        java.util.Vector v = new java.util.Vector();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                v.addElement(chomp(text.substring(start, i)));
                start = i + 1;
            }
        }
        if (start < text.length()) v.addElement(chomp(text.substring(start)));
        String[] a = new String[v.size()];
        v.copyInto(a);
        return a;
    }

    private static String chomp(String s) {
        int n = s.length();
        if (n > 0 && s.charAt(n - 1) == '\r') return s.substring(0, n - 1);
        return s;
    }

    private static long now() { return fakeNow != 0L ? fakeNow : System.currentTimeMillis(); }

    private static synchronized boolean current() {
        long t = now();
        if (loaded) {
            if (t - readAt >= 0L && t - readAt < RECHECK_MS) {
                /* inside the window: only a changed file (stat throttled to 1 s) forces an early re-read */
                if (t - statAt >= 0L && t - statAt < STAT_MS) return cached;
                statAt = t;
                File f = new File(switchFile);
                if (f.lastModified() == seenModified && f.length() == seenLength) return cached;
            }
        }
        File f = new File(switchFile);
        long m = f.lastModified();
        long n = f.length();
        boolean r = false;
        if (n > 0L && n <= 256L) r = parse(read(f, (int) n));
        cached = r;
        loaded = true;
        readAt = t;
        statAt = t;
        seenModified = m;
        seenLength = n;
        return r;
    }

    private static String read(File f, int n) {
        FileInputStream in = null;
        try {
            byte[] b = new byte[n];
            in = new FileInputStream(f);
            int got = 0, k;
            while (got < b.length && (k = in.read(b, got, b.length - got)) > 0) got += k;
            return new String(b, 0, got, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    /** Test hook: forget the cache. */
    static synchronized void reset() {
        loaded = false;
        cached = false;
        lastState = -1;
        seenModified = -1L;
        seenLength = -1L;
    }

    private static synchronized void changed(int state) {
        if (state == lastState) return;
        lastState = state;
        log(state == 1 ? "client role with SIM allowed (wlansim on)" : "stock role handling (wlansim off)");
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
