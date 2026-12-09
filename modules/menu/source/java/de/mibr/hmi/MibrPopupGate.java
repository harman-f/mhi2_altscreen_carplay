package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * Popup filter of the stock Skoda MU1440 HMI ("beta10"). One switch file per popup, same format as every MIBR
 * durable switch (written by the broker, read here directly and read only): line 1 magic, line 2 revision=N, line 3 value=X,
 * below /mnt/app/root/mibr/config/features/. A missing, unreadable, oversized or damaged file, an unknown value and any
 * exception answer the default, which is the stock behaviour. Nothing here ever throws.
 *
 *   popup-internet.conf      MIBR_POPUP_INTERNET/1       ask (default) | allow | deny
 *   popup-sim-inserted.conf  MIBR_POPUP_SIM_INSERTED/1   show (default) | hide   "SIM: data only or phone too?"  (event 576)
 *   popup-sim-dataonly.conf  MIBR_POPUP_SIM_DATAONLY/1   show (default) | hide   "SIM only data" notice         (event -461171456)
 *   popup-sim-sap.conf       MIBR_POPUP_SIM_SAP/1        show (default) | hide   "SAP downgrade" notice         (event -427617024)
 *
 * internetMode() is called by the stock TargetASLNetworking.dsiDataConfigurationUpdateDataRequest (an OEM override):
 * allow/deny answer the data request exactly like the yes/no button of the "Internet access" popup, ask is the stock question.
 * dropEvent(id) is called by the stock SystemEventDispatcherImpl.onSystemEvent (an OEM override) for the three SIM/NAD popup
 * events only; true = the event is not queued, so the popup never opens.
 *
 * Cheap: each file is re-read at most every 30 s, or at once when its lastModified/length changed (that check is itself
 * throttled to once per second). Only state changes (and, rate limited, automatic answers) are logged to /tmp, 64 KB at most.
 */
public final class MibrPopupGate {
    static final int INTERNET = 0, SIM_INSERTED = 1, SIM_DATAONLY = 2, SIM_SAP = 3, COUNT = 4;

    /** Stock event ids sent with sendHMIEvent in the pinned MU1440 P4526 lsd.jar. */
    public static final int EV_SIM_INSERTED = 576;
    public static final int EV_SIM_DATAONLY = -461171456;
    public static final int EV_SIM_SAP = -427617024;

    static final String DIR = "/mnt/app/root/mibr/config/features/";
    static final String[] FILE = {"popup-internet.conf", "popup-sim-inserted.conf", "popup-sim-dataonly.conf", "popup-sim-sap.conf"};
    static final String[] MAGIC = {"MIBR_POPUP_INTERNET/1", "MIBR_POPUP_SIM_INSERTED/1", "MIBR_POPUP_SIM_DATAONLY/1", "MIBR_POPUP_SIM_SAP/1"};
    static final String[] NAME = {"internet", "sim_inserted", "sim_dataonly", "sim_sap"};
    /** index 0 is always the default (= stock). */
    static final String[][] VALUES = {{"ask", "allow", "deny"}, {"show", "hide"}, {"show", "hide"}, {"show", "hide"}};
    static final String LOG = "/tmp/mibr-popup-gate.log";
    static final long LOG_MAX = 65536L;
    static final long RECHECK_MS = 30000L;
    static final long STAT_MS = 1000L;
    static final long ANSWER_LOG_MS = 60000L;
    static final int FILE_MAX = 256;

    /* injectable for host tests */
    static String dir = DIR;
    static String logFile = LOG;
    static long fakeNow = 0L;

    private static final int[] cached = new int[COUNT];
    private static final boolean[] loaded = new boolean[COUNT];
    private static final long[] readAt = new long[COUNT];
    private static final long[] statAt = new long[COUNT];
    private static final long[] seenModified = new long[COUNT];
    private static final long[] seenLength = new long[COUNT];
    private static final int[] lastState = new int[COUNT];
    private static long answerLogAt;

    static {
        for (int i = 0; i < COUNT; i++) {
            seenModified[i] = -1L;
            seenLength[i] = -1L;
            lastState[i] = -1;
        }
    }

    private MibrPopupGate() { }

    /** Internet access popup: 0 = ask (stock), 1 = allow, 2 = deny. Never throws. */
    public static int internetMode() {
        int r = 0;
        try {
            r = current(INTERNET);
        } catch (Throwable t) {
            r = 0;
        }
        changed(INTERNET, r);
        if (r != 0) answered(r == 1 ? "internet request answered: allow" : "internet request answered: deny");
        return r;
    }

    /** True if the stock SIM/NAD popup event must be dropped. Ids other than the three popup events are never dropped. Never throws. */
    public static boolean dropEvent(int id) {
        int sw;
        if (id == EV_SIM_INSERTED) sw = SIM_INSERTED;
        else if (id == EV_SIM_DATAONLY) sw = SIM_DATAONLY;
        else if (id == EV_SIM_SAP) sw = SIM_SAP;
        else return false;
        int r = 0;
        try {
            r = current(sw);
        } catch (Throwable t) {
            r = 0;
        }
        changed(sw, r);
        if (r == 1) log("event " + id + " dropped (" + NAME[sw] + " hide)");
        return r == 1;
    }

    /** Pure parser of a switch file: index into VALUES[sw] for the exact magic and a value= line on line 3, else 0 (default). */
    static int parse(int sw, String text) {
        if (text == null) return 0;
        String[] lines = split(text);
        if (lines.length < 3 || !lines[0].equals(MAGIC[sw])) return 0;
        if (!lines[2].startsWith("value=")) return 0;
        String v = lines[2].substring(6);
        for (int i = 0; i < VALUES[sw].length; i++) {
            if (VALUES[sw][i].equals(v)) return i;
        }
        return 0;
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

    private static synchronized int current(int sw) {
        long t = now();
        if (loaded[sw]) {
            if (t - readAt[sw] >= 0L && t - readAt[sw] < RECHECK_MS) {
                /* inside the window: only a changed file (stat throttled to 1 s) forces an early re-read */
                if (t - statAt[sw] >= 0L && t - statAt[sw] < STAT_MS) return cached[sw];
                statAt[sw] = t;
                File f = new File(dir + FILE[sw]);
                if (f.lastModified() == seenModified[sw] && f.length() == seenLength[sw]) return cached[sw];
            }
        }
        File f = new File(dir + FILE[sw]);
        long m = f.lastModified();
        long n = f.length();
        int r = 0;
        if (n > 0L && n <= (long) FILE_MAX) r = parse(sw, read(f, (int) n));
        cached[sw] = r;
        loaded[sw] = true;
        readAt[sw] = t;
        statAt[sw] = t;
        seenModified[sw] = m;
        seenLength[sw] = n;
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

    /** Test hook: forget all caches. */
    static synchronized void reset() {
        for (int i = 0; i < COUNT; i++) {
            loaded[i] = false;
            cached[i] = 0;
            lastState[i] = -1;
            seenModified[i] = -1L;
            seenLength[i] = -1L;
        }
        answerLogAt = 0L;
    }

    private static synchronized void changed(int sw, int state) {
        if (state == lastState[sw]) return;
        lastState[sw] = state;
        log(NAME[sw] + " = " + VALUES[sw][state] + (state == 0 ? " (stock behaviour)" : ""));
    }

    private static synchronized void answered(String msg) {
        long t = now();
        if (answerLogAt != 0L && t - answerLogAt >= 0L && t - answerLogAt < ANSWER_LOG_MS) return;
        answerLogAt = t;
        log(msg);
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
