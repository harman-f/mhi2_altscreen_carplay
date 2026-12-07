package de.mibr.hmi;

import de.vw.mib.asl.api.carplay.ASLCarPlayFactory;
import de.vw.mib.asl.framework.api.framework.ASLFrameworkFactory;
import de.vw.mib.asl.internal.carplay.common.CarPlayGlobalProperies;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.Hashtable;
import java.util.Iterator;
import org.dsi.ifc.carplay.CallState;
import org.dsi.ifc.carplay.TelephonyState;

/**
 * CarPlay calls in the Skoda Virtual Cockpit phone tab. The iAP2 side (wireless daemon, later the wired
 * hook) writes /dev/shmem/mibr-call.state (format: see MibrCallRam). This class puts that data into the
 * STOCK ASL CarPlay properties (CarPlayGlobalProperies: call table, telephony state), exactly where
 * DSIHandler.handledsiUpdateCallState / handleUpdateTelephonyState put the DSICarplay data. The stock
 * ASLCarplayServicesImpl then notifies its listeners, CarPlayASLDataAdapter maps the calls and the
 * stock BAP CarPlay telephone binding (CallState, NetworkProvider, SignalQuality, ...) sends them to the
 * cluster; the HMI sees the same data.
 *
 * The properties are used directly (not DSIHandler): the DSIHandler would also run its OCU-call logic
 * (disconnect CarPlay / hang up the car's own call) on our synthetic data, which we must not trigger.
 * The effect on the properties is otherwise identical to the DSIHandler methods.
 *
 * We only feed while stock has no data of its own: a telephony state that is not ours but valid, or a call
 * id that is not ours, means DSICarplay works and we remove what we injected and stay out of the way.
 *
 * Accept / hang up: when one of our calls is concerned the command goes to the writer via
 * /dev/shmem/mibr-call.cmd (one line, written in one write) instead of the stock CarPlay HID telephone button, which our iAP2 writer
 * cannot see; see MibrRgiCockpit.ClusterCarPlay. Every ASL write runs on the ASL thread, every failure is
 * swallowed, no names or numbers are logged.
 */
public final class MibrCockpitCalls {
    static final String STATE = "/dev/shmem/mibr-call.state";
    static final String CMD = "/dev/shmem/mibr-call.cmd";
    static final String LOG = "/tmp/mibr-calls-hmi.log";
    private static final long LOG_MAX = 262144L;
    private static final int POLL_MS = 500, VERIFY_TICKS = 4;

    private static boolean started;
    private static volatile String status = "";
    /* worker only */
    private static long stamp = -1L, length = -1L, lastGen = -1L, lastSeq = -1L;
    private static MibrCallRam current;
    private static boolean fed;
    private static int tick;
    /* ASL thread only */
    private static final Hashtable ours = new Hashtable();   /* call id -> CallState we put into stock */
    private static TelephonyState ourTelephony;
    private static boolean stockOwns;
    private static Field propertiesField;
    /* read from the BAP / HMI thread: ids of our calls (snapshot) and which of them is ringing */
    private static volatile String[] ourIds = new String[0];
    private static volatile String ringingId = "";
    /* wired: the wired helper cannot send call commands yet (not in the accessory identification), so the
     * stock CarPlay button path stays in charge; only the wireless writer executes the command file */
    private static volatile boolean commandsViaFile;
    private static long cmdSeq = System.currentTimeMillis() / 1000L;

    private MibrCockpitCalls() {}

    public static synchronized void start() {
        if (started) return;
        started = true;
        Thread t = new Thread(new Runnable() { public void run() { loop(); } }, "MibrCockpitCalls");
        t.setDaemon(true);
        t.start();
    }

    static String statusLine() {
        String s = status;
        return MibrI18n.pick("CarPlay-Anrufe im Cockpit: ", "CarPlay calls in cockpit: ")
            + (s.length() == 0 ? MibrI18n.pick("startet", "starting") : s);
    }

    private static void loop() {
        log("started");
        try { Thread.sleep(6000L); } catch (InterruptedException e) { return; }
        while (true) {
            try { tick(); } catch (Throwable t) { log("tick failed: " + t); }
            try { Thread.sleep((long) POLL_MS); } catch (InterruptedException e) { return; }
        }
    }

    private static void tick() {
        /* Switch: durable carplay-calls-cockpit.conf, default on (like every MibrDurableSwitch); no RAM file = nothing to do. */
        boolean on = MibrDurableSwitch.CARPLAY_CALLS.persistedOn();
        File f = new File(STATE);
        boolean exists = on && f.exists();
        MibrCallRam desired = null;
        if (exists) {
            long st = f.lastModified(), len = f.length();
            if (st != stamp || len != length || current == null) {
                MibrCallRam r = parse(read(f));
                stamp = st; length = len;
                if (r != null && (r.gen != lastGen || r.seq != lastSeq)) {
                    lastGen = r.gen; lastSeq = r.seq;
                    current = r;
                    tick = VERIFY_TICKS; /* new data: apply now */
                } /* unreadable or same seq: keep the previous snapshot */
            }
            desired = current;
        } else {
            if (current != null) { current = null; stamp = length = lastGen = lastSeq = -1L; tick = VERIFY_TICKS; }
        }
        boolean active = desired != null && (desired.count > 0 || desired.hasNetwork());
        if (!active && !fed) { status = describe(on, exists, desired); return; }
        /* apply on a new snapshot, and every VERIFY_TICKS polls to repair a reset by stock (CarPlay disconnect) */
        if (++tick < VERIFY_TICKS) return;
        tick = 0;
        final MibrCallRam d = active ? desired : null;
        fed = active;
        publish(d);
        status = describe(on, exists, desired);
    }

    private static String describe(boolean on, boolean exists, MibrCallRam d) {
        if (!on) return MibrI18n.pick("aus", "off");
        if (!exists) return MibrI18n.pick("an · wartet auf iPhone-Daten", "on · waiting for phone data");
        if (stockOwns) return MibrI18n.pick("an · Fahrzeug liefert selbst Anrufdaten", "on · car supplies call data itself");
        if (d == null) return MibrI18n.pick("an · keine Daten", "on · no data");
        return MibrI18n.pick("an · Anrufe: ", "on · calls: ") + d.count;
    }

    private static MibrCallRam parse(String text) {
        MibrCallRam r = MibrCallRam.parse(text);
        if (r == null && text != null) log("state file rejected (v/format)");
        return r;
    }

    private static String read(File f) {
        long n = f.length();
        if (n <= 0L || n > 8192L) return null;
        FileInputStream in = null;
        try {
            byte[] b = new byte[(int) n];
            in = new FileInputStream(f);
            int got = 0, k;
            while (got < b.length && (k = in.read(b, got, b.length - got)) > 0) got += k;
            return new String(b, 0, got, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static void publish(final MibrCallRam d) {
        try {
            ASLFrameworkFactory.getASLFrameworkAPI().getServices().getASLThreadSwitch().enqueue(new Runnable() {
                public void run() {
                    try { apply(d); } catch (Throwable t) { log("inject failed: " + t); }
                }
            });
        } catch (Throwable t) {
            log("ASL thread not available: " + t);
        }
    }

    /** ASL thread. d == null: clear what we injected. */
    private static void apply(MibrCallRam d) throws Exception {
        Object services = ASLCarPlayFactory.getCarPlayApi().getServices();
        if (services == null || !"ASLCarplayServicesImpl".equals(simpleName(services))) { log("stock CarPlay services not reachable"); return; }
        if (propertiesField == null) {
            propertiesField = services.getClass().getDeclaredField("properties");
            propertiesField.setAccessible(true);
        }
        CarPlayGlobalProperies props = (CarPlayGlobalProperies) propertiesField.get(services);
        if (props == null) return; /* CarPlay target not initialised yet: next verify */
        java.lang.reflect.Method notifyCalls = services.getClass().getMethod("sendCallStatesUpdate", new Class[0]);

        Hashtable table = props.getCurrentCallStates(); /* a copy */
        boolean foreignCall = false;
        for (Iterator it = table.keySet().iterator(); it.hasNext();) if (!ours.containsKey(it.next())) foreignCall = true;
        TelephonyState cur = props.getCurrentTelephonyState();
        /* A stock state only counts when it carries something: the car showed "Unknown network", i.e. a
         * possibly valid stock state with an empty operator. That must not block our data. */
        boolean foreignTelephony = props.isTelephonyStateValid() && cur != null && cur != ourTelephony
            && cur.mobileOperator != null && cur.mobileOperator.length() > 0;
        boolean stock = foreignCall || foreignTelephony;
        if (stock != stockOwns) { stockOwns = stock; log(stock ? "stock supplies call data: not feeding" : "stock data gone: feeding"); }
        if (stock) d = null; /* never override a working stock path; clear our own bits below */

        /* calls */
        Hashtable want = new Hashtable();
        String ringing = "";
        if (d != null) {
            for (int i = 0; i < d.count; i++) {
                if (d.status[i] == 0) continue; /* ended: the stock handler removes these, too */
                want.put(d.id[i], new CallState(d.number[i], d.name[i], d.status[i], d.dir[i], d.id[i]));
                if (d.status[i] == 3 && d.dir[i] == 0 && ringing.length() == 0) ringing = d.id[i];
            }
        }
        boolean changed = false;
        for (Iterator it = ours.keySet().iterator(); it.hasNext();) {
            Object k = it.next();
            if (!want.containsKey(k)) { table.remove(k); it.remove(); changed = true; }
        }
        for (Iterator it = want.keySet().iterator(); it.hasNext();) {
            Object k = it.next();
            CallState n = (CallState) want.get(k), o = (CallState) ours.get(k);
            if (o == null || !same(o, n) || !table.containsKey(k)) { table.put(k, n); ours.put(k, n); changed = true; }
        }
        ourIds = (String[]) ours.keySet().toArray(new String[0]);
        commandsViaFile = d != null && "wireless".equals(d.src);
        ringingId = ringing;
        if (d != null && ours.size() > 0) MibrRgiCockpit.ClusterCarPlay.installOnAsl(); /* accept / hang up go to the writer */
        if (changed) {
            props.setCurrentCallStates(table);
            notifyCalls.invoke(services, new Object[0]);
        }

        /* network */
        if (d != null && d.hasNetwork()) {
            TelephonyState t = ourTelephony;
            if (t == null || cur != t || !props.isTelephonyStateValid() || t.signalStrength != (d.signal < 0 ? 0 : d.signal)
                || t.registrationStatus != d.reg || t.airplaneMode != d.airplane || !t.mobileOperator.equals(d.operator)) {
                ourTelephony = new TelephonyState(d.signal < 0 ? 0 : d.signal, d.reg, d.airplane, d.operator);
                props.setCurrentTelephonyState(ourTelephony);
                props.setTelephonyStateValid(true);
            }
        } else if (ourTelephony != null) {
            if (props.getCurrentTelephonyState() == ourTelephony) {
                props.setTelephonyStateValid(false);
                props.setCurrentTelephonyState(null);
            }
            ourTelephony = null;
        }
    }

    private static String simpleName(Object o) {
        String n = o.getClass().getName();
        return n.substring(n.lastIndexOf('.') + 1);
    }

    private static boolean same(CallState a, CallState b) {
        return a.status == b.status && a.direction == b.direction && a.phoneNumber.equals(b.phoneNumber)
            && a.callerName.equals(b.callerName) && a.uniqueCallID.equals(b.uniqueCallID);
    }

    /* ---- commands: true = handled by us (the caller must not use the stock HID path) ---- */

    /** Accept the ringing call of ours. */
    static boolean accept() {
        if (!commandsViaFile) return false;
        String id = ringingId;
        if (ourIds.length == 0) return false;
        return command("accept", id);
    }

    /** End a call; uniqueId from CarPlayCall.getUniqueCarPlayCallID(). */
    static boolean end(String uniqueId) {
        if (!commandsViaFile) return false;
        String[] ids = ourIds;
        if (ids.length == 0) return false;
        if (uniqueId != null && uniqueId.length() > 0) {
            boolean mine = false;
            for (int i = 0; i < ids.length; i++) if (ids[i].equals(uniqueId)) mine = true;
            if (!mine) return false;
        }
        return command("end", uniqueId == null ? "" : uniqueId);
    }

    static synchronized boolean command(String cmd, String id) {
        FileOutputStream out = null;
        try {
            cmdSeq++;
            String line = "seq=" + cmdSeq + " cmd=" + cmd + " id=" + (id == null ? "" : id) + "\n";
            /* File.renameTo fails on this QNX/J9: write the small final file directly in one write. */
            out = new FileOutputStream(CMD);
            out.write(line.getBytes("UTF-8"));
            out.close();
            out = null;
            log("command " + cmd + " seq=" + cmdSeq);
            return true;
        } catch (Throwable t) {
            log("command failed: " + t);
            return false;
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
    }

    static void log(String msg) {
        FileOutputStream out = null;
        try {
            File f = new File(LOG);
            if (f.length() > LOG_MAX) return;
            out = new FileOutputStream(LOG, true);
            out.write((System.currentTimeMillis() + " " + msg + "\n").getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
    }
}
