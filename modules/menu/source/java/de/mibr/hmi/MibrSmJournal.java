package de.mibr.hmi;

import de.vw.mib.asl.framework.api.framework.ASLFrameworkFactory;
import de.vw.mib.datapool.ASLDatapool;
import de.vw.mib.datapool.ModelDatapool;
import de.vw.mib.sm.internal.ServiceManagerStatemachine;
import de.vw.mib.sm.journal.SmJournalExEmpty;
import de.vw.mib.sm.journal.SmJournals;
import java.io.File;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

/**
 * Optional, read-only recorder of HMI state-machine events (research tool, default OFF).
 *
 * Active only if the file /fs/sda0/mibr-debug/sm-journal.on exists when start() runs (checked once, no menu switch).
 * Hooks into the official journal API SmJournals.registerSmJournalEx; the callbacks run on the HMI thread and
 * only copy numbers into a RAM ring. A daemon thread writes the ring to the SD card every 2 s
 * (/fs/sda0/mibr-debug/sm-journal.log, rotated at 2 MB to .1) and unregisters the journal after 15 minutes.
 * Every exception is caught; nothing is written to flash and nothing is changed in the HMI.
 */
public final class MibrSmJournal extends SmJournalExEmpty implements Runnable {
    static final String BASE = "/fs/sda0/mibr-debug/";
    static final String ON_FILE = BASE + "sm-journal.on";
    static final String LOG_FILE = BASE + "sm-journal.log";
    static final long MAX_RUN_MS = 15L * 60L * 1000L;
    static final long FLUSH_MS = 2000L;
    static final long MAX_FILE_BYTES = 2L * 1024L * 1024L;
    static final int RING_ENTRIES = 4096;
    static final int WATCH_TOP_SM = 553;
    static final int DP_TAB = 69888;
    static final int DP_SUBVIEW = 14780;
    private static final int RETRY_AFTER = 500; /* entries to skip after a failed read */

    private static MibrSmJournal instance;
    private static boolean started;

    private final MibrSmJournalLog log = new MibrSmJournalLog(RING_ENTRIES);
    private final MibrSmJournalSink sink = new MibrSmJournalSink(LOG_FILE, MAX_FILE_BYTES);
    private final long startMs = System.currentTimeMillis();
    private volatile boolean active;
    private volatile boolean stopRequested;
    private volatile ModelDatapool model;
    private volatile ASLDatapool asl;
    private int skipState, skipTab, skipSub; /* only touched on the HMI thread */

    private MibrSmJournal() { }

    /** Called once from MibrHomeCio.activate. Without the ON file this does nothing at all. */
    public static synchronized void start() {
        if (started) return;
        started = true;
        try {
            if (!new File(ON_FILE).exists()) return;
            instance = new MibrSmJournal();
            Thread t = new Thread(instance, "mibr-smj");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
            instance = null;
        }
    }

    /** Called from MibrHomeCio.deactivate. */
    public static synchronized void stop() {
        try { if (instance != null) instance.stopRequested = true; } catch (Throwable ignored) { }
    }

    public void run() {
        try {
            sink.append("# sm-journal start epoch=" + startMs + " top=" + WATCH_TOP_SM + "\n");
            lookupDatapools();
            boolean registered = false;
            int tries = 0;
            while (!stopRequested && !registered && tries < 30
                   && !MibrSmJournalLog.expired(System.currentTimeMillis(), startMs, MAX_RUN_MS)) {
                try {
                    SmJournals.registerSmJournalEx(this);
                    registered = true;
                    active = true;
                } catch (Throwable t) {
                    tries++;
                    sleep(FLUSH_MS);
                }
            }
            sink.append(registered ? "# registered\n" : "# register failed\n");
            while (registered && !stopRequested
                   && !MibrSmJournalLog.expired(System.currentTimeMillis(), startMs, MAX_RUN_MS)) {
                sleep(FLUSH_MS);
                flush();
            }
            active = false;
            if (registered) {
                try { SmJournals.unregisterSmJournalEx(this); } catch (Throwable ignored) { }
            }
            flush();
            sink.append("# sm-journal end\n");
        } catch (Throwable ignored) {
            active = false;
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (Throwable ignored) { }
    }

    private void flush() {
        try {
            StringBuffer sb = new StringBuffer();
            while (log.drain(sb, 512) > 0) {
                if (!sink.append(sb.toString())) return;
                sb.setLength(0);
            }
            if (sb.length() > 0) sink.append(sb.toString());
        } catch (Throwable ignored) { }
    }

    private void lookupDatapools() {
        try {
            BundleContext ctx = ASLFrameworkFactory.getASLFrameworkAPI().getServices().getBundleContext();
            if (ctx == null) return;
            ServiceReference r = ctx.getServiceReference("de.vw.mib.datapool.ModelDatapool");
            Object s = r == null ? null : ctx.getService(r);
            if (s instanceof ModelDatapool) model = (ModelDatapool) s;
            r = ctx.getServiceReference("de.vw.mib.datapool.ASLDatapool");
            s = r == null ? null : ctx.getService(r);
            if (s instanceof ASLDatapool) asl = (ASLDatapool) s;
        } catch (Throwable ignored) { }
    }

    /* ---- HMI-thread side: read-only snapshot, then copy numbers into the ring ---- */

    private int readState() {
        if (skipState > 0) { skipState--; return MibrSmJournalLog.UNREADABLE; }
        try {
            return ServiceManagerStatemachine.statemachineManager.getCurrentStateIdForTopSmId(WATCH_TOP_SM);
        } catch (Throwable t) {
            skipState = RETRY_AFTER;
            return MibrSmJournalLog.UNREADABLE;
        }
    }

    private int readDatapool(int id, boolean tab) {
        int skip = tab ? skipTab : skipSub;
        if (skip > 0) {
            if (tab) skipTab--; else skipSub--;
            return MibrSmJournalLog.UNREADABLE;
        }
        try {
            ModelDatapool m = model;
            if (m != null) return m.getInteger(id);
        } catch (Throwable ignored) { }
        try {
            ASLDatapool a = asl;
            if (a != null) return a.getInteger(id);
        } catch (Throwable ignored) { }
        if (tab) skipTab = RETRY_AFTER; else skipSub = RETRY_AFTER;
        return MibrSmJournalLog.UNREADABLE;
    }

    private void rec(int kind, int top, int sub, int state, int trans, int event) {
        try {
            if (!active) return;
            long t = System.currentTimeMillis() - startMs;
            log.add(t, kind, top, sub, state, trans, event, readState(), readDatapool(DP_TAB, true),
                    readDatapool(DP_SUBVIEW, false));
        } catch (Throwable ignored) { }
    }

    private static final int NA = MibrSmJournalLog.NA;

    public void eventProcessing(int event, short source) {
        rec(MibrSmJournalLog.K_EVENT, NA, NA, NA, NA, event);
    }

    public void eventForwardingToStatemachine(int topSm, int event) {
        rec(MibrSmJournalLog.K_FORWARD, topSm, NA, NA, NA, event);
    }

    public void internalTransitionPerforming(int top, int sub, short state, short trans) {
        rec(MibrSmJournalLog.K_TRANS_INT, top, sub, state, trans, NA);
    }

    public void triggeredTransitionPerforming(int top, int sub, short state, short trans) {
        rec(MibrSmJournalLog.K_TRANS_TRG, top, sub, state, trans, NA);
    }

    public void untriggeredTransitionPerforming(int top, int sub, short state, short trans) {
        rec(MibrSmJournalLog.K_TRANS_UNT, top, sub, state, trans, NA);
    }

    public void stateEntryActing(int top, int sub, short state, boolean flag) {
        rec(MibrSmJournalLog.K_ENTER, top, sub, state, NA, NA);
    }

    public void stateExitActing(int top, int sub, short state) {
        rec(MibrSmJournalLog.K_EXIT, top, sub, state, NA, NA);
    }
}
