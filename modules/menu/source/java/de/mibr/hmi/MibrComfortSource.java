package de.mibr.hmi;

import de.vw.mib.asl.framework.api.dsiproxy.DSIProxy;
import de.vw.mib.asl.framework.api.dsiproxy.DSIProxyFactory;
import de.vw.mib.asl.internal.system.SystemAccessor;
import de.vw.mib.genericevents.Target;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import org.dsi.ifc.base.DSIListener;
import org.dsi.ifc.carcomfort.DSICarComfort;

/**
 * READ-ONLY HMI-side source of the door-lock and window status (DSICarComfort attributes DOORLOCKINGLOCKSTATUS 7 and
 * DOORLOCKINGWINDOWSTATUS 8) for the telemetry service. Attached only while the telemetry switch
 * (/mnt/app/root/mibr/config/features/telemetry.conf, value=on) is on. It subscribes with setNotification for these two
 * attributes ONLY and never calls a set* or request* method. The latest genuine values go to
 * /tmp/mibr-vdata-comfort.vss (MibrComfortState), counters to the status file next to it.
 * Fail closed: any exception clears the notification, ends the listener for this boot (state=failed) and never reaches
 * the HMI.
 */
public final class MibrComfortSource {
    private static final String SWITCH = "/mnt/app/root/mibr/config/features/telemetry.conf";
    private static final String OUT = "/tmp/mibr-vdata-comfort.vss";
    private static final String STATUS = "/tmp/mibr-comfort-source.status";
    private static final int[] ATTRS = { DSICarComfort.ATTR_DOORLOCKINGLOCKSTATUS, DSICarComfort.ATTR_DOORLOCKINGWINDOWSTATUS };
    private static boolean started;

    private final MibrComfortState state = new MibrComfortState(OUT);
    private volatile String failure;

    private MibrComfortSource() { }

    public static synchronized void start() {
        if (started) return;
        started = true;
        final MibrComfortSource source = new MibrComfortSource();
        Thread worker = new Thread(new Runnable() { public void run() { source.loop(); } }, "MibrComfort");
        worker.setDaemon(true);
        worker.start();
    }

    /** value=on in the switch file "MIBR_TELEMETRY/1\nrevision=N\nvalue=on\n"; anything else is off. */
    private static boolean enabled() {
        FileInputStream in = null;
        try {
            byte[] b = new byte[96];
            in = new FileInputStream(SWITCH);
            int n = in.read(b);
            if (n < 10) return false;
            String s = new String(b, 0, n, "US-ASCII");
            return s.startsWith("MIBR_TELEMETRY/1\n") && s.indexOf("\nvalue=on\n") > 0;
        } catch (Throwable t) {
            return false;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    /* ---- callbacks from MibrComfortAdapter (any thread); tiny, never throw ---- */
    void lockStatus(int[] v, int result) { try { state.lockStatus(v, result); } catch (Throwable t) { fail(t); } }
    void windowStatus(int[] v, int result) { try { state.windowStatus(v, result); } catch (Throwable t) { fail(t); } }
    void fail(Throwable t) { failure = t.getClass().getName(); }

    private void status(String text, int attempts) {
        FileOutputStream out = null;
        try {
            String s = "state=" + text + "\nattempts=" + attempts + "\n" + state.counters();
            out = new FileOutputStream(STATUS);
            out.write(s.getBytes("US-ASCII"));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }

    private void loop() {
        MibrComfortAdapter listener = new MibrComfortAdapter(this);
        DSICarComfort comfort = null;
        int attempts = 0, tick = 0;
        String last = "";
        try {
            while (true) {
                String text;
                if (failure != null) throw new IllegalStateException(failure);
                if (!enabled()) {
                    if (comfort != null) {
                        comfort.clearNotification(ATTRS, (DSIListener) listener);
                        comfort = null;
                    }
                    text = "off";
                } else {
                    if (comfort == null) {
                        attempts++;
                        DSIProxy proxy = DSIProxyFactory.getDSIProxyAPI().getDSIProxy();
                        Target owner = SystemAccessor.getVehicleStatesTarget();
                        if (proxy != null && owner != null) {
                            DSICarComfort c = (DSICarComfort) proxy.getService(owner, DSICarComfort.class);
                            if (c != null) {
                                c.setNotification(ATTRS, (DSIListener) listener);
                                comfort = c;
                            }
                        }
                    }
                    state.publishIfDue(false, System.currentTimeMillis());
                    text = comfort != null ? "attached" : "waiting";
                }
                if (!text.equals(last) || ++tick >= 10) { status(text, attempts); last = text; tick = 0; }
                Thread.sleep(comfort != null ? 1000L : 3000L);
            }
        } catch (InterruptedException e) {
            return;
        } catch (Throwable t) {
            try { if (comfort != null) comfort.clearNotification(ATTRS, (DSIListener) listener); } catch (Throwable ignored) { }
            status("failed\nerror=" + t.getClass().getName(), attempts);
        }
    }
}
