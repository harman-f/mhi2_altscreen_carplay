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
 *   popup-sim-dataonly.conf  MIBR_POPUP_SIM_DATAONLY/1   show (default) | hide   "SIM only data" notice         (event 1410020)
 *   popup-sim-sap.conf       MIBR_POPUP_SIM_SAP/1        show (default) | hide   "SAP downgrade" notice         (event 1410022)
 *   popup-carplay-media.conf     MIBR_POPUP_CARPLAY_MEDIA/1      show | hide  "connection via CarPlay, no longer a Media source" (event 2910004, beta10.1, hypothesis)
 *   popup-bt-audio-quality.conf  MIBR_POPUP_BT_AUDIO_QUALITY/1   show | hide  Bluetooth audio quality hint (A2DP enabled, event 485, beta10.1, hypothesis)
 *
 * internetMode() is called by the stock TargetASLNetworking.dsiDataConfigurationUpdateDataRequest (an OEM override):
 * allow/deny answer the data request exactly like the yes/no button of the "Internet access" popup, ask is the stock question.
 *   sim-mode-on-carplay.conf     MIBR_SIM_MODE_ON_CARPLAY/1      stock | keep  beta10.2, live test only: keep the SIM voice mode when CarPlay / Android Auto connects
 *
 * onEvent(id) is called by the stock SystemEventDispatcherImpl.onSystemEvent (an OEM override) for every system event: it
 * writes a diagnostic trace of the event ids (first 10 minutes after class load, log capped) and returns dropEvent(id), which is
 * true only for the five popup events with their switch on hide; true = the event is not queued, so the popup never opens.
 *
 * Cheap: each file is re-read at most every 30 s, or at once when its lastModified/length changed (that check is itself
 * throttled to once per second). Only state changes (and, rate limited, automatic answers) are logged to /tmp, 64 KB at most.
 */
public final class MibrPopupGate {
    static final int INTERNET = 0, SIM_INSERTED = 1, SIM_DATAONLY = 2, SIM_SAP = 3, CARPLAY_MEDIA = 4, BT_AUDIO = 5, SIM_MODE = 6, COUNT = 7;
    /** switches 1..EVENT_END-1 are event filters; the others (internet, sim mode) are read by their OEM call site. */
    static final int EVENT_END = 6;

    /** Stock event ids sent with sendHMIEvent, as in the exact OEM classes of the MU1440 P4526 lsd.jxe (a55d9cfb, LuKa jxe2jar); the earlier values were byte-swapped by the old converter. */
    public static final int EV_SIM_INSERTED = 576;
    public static final int EV_SIM_DATAONLY = 1410020;
    public static final int EV_SIM_SAP = 1410022;
    /** beta10.1, found in the decompile, NOT yet proven on the unit (see the diagnostic log): ASLHandler.updateConnectingPopUp... = SMARTPHONEINTEGRATION_CONNECTION_START. */
    public static final int EV_CARPLAY_START = 2910004;
    /** beta10.1: TargetASLPhoneBluetoothSetup.sendA2DPEnabled = ASLPhoneSystemEventConstants.A2DP_ENABLED (a small id, not scrambled). */
    public static final int EV_A2DP_ENABLED = 485;

    static final String DIR = "/mnt/app/root/mibr/config/features/";
    static final String[] FILE = {"popup-internet.conf", "popup-sim-inserted.conf", "popup-sim-dataonly.conf", "popup-sim-sap.conf",
        "popup-carplay-media.conf", "popup-bt-audio-quality.conf", "sim-mode-on-carplay.conf"};
    static final String[] MAGIC = {"MIBR_POPUP_INTERNET/1", "MIBR_POPUP_SIM_INSERTED/1", "MIBR_POPUP_SIM_DATAONLY/1", "MIBR_POPUP_SIM_SAP/1",
        "MIBR_POPUP_CARPLAY_MEDIA/1", "MIBR_POPUP_BT_AUDIO_QUALITY/1", "MIBR_SIM_MODE_ON_CARPLAY/1"};
    static final String[] NAME = {"internet", "sim_inserted", "sim_dataonly", "sim_sap", "carplay_media", "bt_audio_quality", "sim_mode_on_carplay"};
    /** event id per switch (index 0, the internet switch, has no event: it is read by the sender). */
    static final int[] EVENT = {0, EV_SIM_INSERTED, EV_SIM_DATAONLY, EV_SIM_SAP, EV_CARPLAY_START, EV_A2DP_ENABLED, 0};
    /** index 0 is always the default (= stock). */
    static final String[][] VALUES = {{"ask", "allow", "deny"}, {"show", "hide"}, {"show", "hide"}, {"show", "hide"}, {"show", "hide"}, {"show", "hide"}, {"stock", "keep"}};
    static final String LOG = "/tmp/mibr-popup-gate.log";
    static final long LOG_MAX = 65536L;
    static final long RECHECK_MS = 30000L;
    static final long STAT_MS = 1000L;
    static final long ANSWER_LOG_MS = 60000L;
    static final int FILE_MAX = 256;
    /** diagnostic trace of every system event id: only this long after the class was loaded, and only while the log is below LOG_MAX. */
    static final long DIAG_MS = 600000L;
    static final int DIAG_IDS = 96;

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
    private static long diagStart = System.currentTimeMillis();
    private static boolean diagOff;
    private static final int[] diagId = new int[DIAG_IDS];
    private static final int[] diagCount = new int[DIAG_IDS];
    private static final int[] diagNext = new int[DIAG_IDS];
    private static int diagUsed;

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

    /**
     * Called by the stock SystemEventDispatcherImpl.onSystemEvent (an OEM override) for EVERY system event: writes the diagnostic
     * trace while it is active, then answers dropEvent(id). Never throws.
     */
    public static boolean onEvent(int id) {
        if (!diagOff) {
            try {
                diag(id);
            } catch (Throwable t) {
                diagOff = true;
            }
        }
        return dropEvent(id);
    }

    /**
     * beta10.2, LIVE TEST ONLY: true = keep the SIM mode when CarPlay / Android Auto connects, i.e. the stock FF74 block of
     * TargetASLPhoneSetter.setCarPlayConnected / setAndroidAutoConnected neither writes the "SIM data only" persistence flag nor sends the
     * "SIM data only" popup event. Default (file missing, damaged, unknown value, any Throwable) = false = stock. Never throws.
     */
    public static boolean keepSimMode() {
        int r = 0;
        try {
            r = current(SIM_MODE);
        } catch (Throwable t) {
            r = 0;
        }
        changed(SIM_MODE, r);
        if (r == 1) answered("CarPlay connect: SIM mode kept (sim_mode_on_carplay = keep), rate limited");
        return r == 1;
    }

    /** True if the stock popup event must be dropped. Ids other than the five popup events are never dropped. Never throws. */
    public static boolean dropEvent(int id) {
        int sw = -1;
        for (int i = 1; i < EVENT_END; i++) {
            if (id == EVENT[i]) {
                sw = i;
                break;
            }
        }
        if (sw < 0) return false;
        int r = 0;
        try {
            r = current(sw);
        } catch (Throwable t) {
            r = 0;
        }
        changed(sw, r);
        if (r == 1) answered("event " + id + " dropped (" + NAME[sw] + " hide), rate limited");
        return r == 1;
    }

    /**
     * Diagnostic trace: one line per distinct event id when it is first seen, then again at its 2nd, 5th, 10th, 20th, 50th, 100th ... occurrence
     * (counted instead of one line per event). The caller class is deliberately NOT logged: Java 1.2 has only printStackTrace (a Throwable
     * per event, text to parse) and the sender of an id is known from the decompile (see the README); the order of first sightings is in the log.
     */
    private static synchronized void diag(int id) {
        long t = now() - diagStart;
        if (t > DIAG_MS || t < 0L) {
            diagOff = true;
            return;
        }
        int k = -1;
        for (int i = 0; i < diagUsed; i++) {
            if (diagId[i] == id) {
                k = i;
                break;
            }
        }
        if (k < 0) {
            if (diagUsed >= DIAG_IDS) return;
            k = diagUsed++;
            diagId[k] = id;
            diagNext[k] = 1;
        }
        diagCount[k]++;
        if (diagCount[k] < diagNext[k]) return;
        int c = diagCount[k];
        diagNext[k] = c < 2 ? 2 : c < 5 ? 5 : c < 10 ? 10 : c < 20 ? 20 : c < 50 ? 50 : c < 100 ? 100 : c * 2;
        String tag = "";
        for (int i = 1; i < EVENT_END; i++) {
            if (id == EVENT[i]) tag = " [" + NAME[i] + "]";
        }
        if (!log("ev +" + t + "ms id=" + id + tag + " n=" + c)) diagOff = true;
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
        diagStart = now();
        diagOff = false;
        diagUsed = 0;
        for (int i = 0; i < DIAG_IDS; i++) {
            diagId[i] = 0;
            diagCount[i] = 0;
            diagNext[i] = 0;
        }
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

    /** Appends one line unless the log is above LOG_MAX; false = not written (capped or not writable). */
    private static boolean log(String msg) {
        FileOutputStream out = null;
        try {
            File f = new File(logFile);
            if (f.length() > LOG_MAX) return false;
            out = new FileOutputStream(logFile, true);
            out.write((System.currentTimeMillis() + " " + msg + "\n").getBytes("UTF-8"));
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }
}
