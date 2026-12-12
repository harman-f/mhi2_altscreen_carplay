package de.mibr.hmi;

import de.vw.mib.asl.framework.api.dsiproxy.DSIProxy;
import de.vw.mib.asl.framework.api.dsiproxy.DSIProxyFactory;
import de.vw.mib.asl.internal.system.SystemAccessor;
import de.vw.mib.genericevents.Target;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import org.dsi.ifc.base.DSIListener;
import org.dsi.ifc.carauxheatercooler.AuxHeaterCoolerErrorReason;
import org.dsi.ifc.carauxheatercooler.AuxHeaterCoolerTimer;
import org.dsi.ifc.carauxheatercooler.DSICarAuxHeaterCooler;

/**
 * HMI-side source of the factory auxiliary (parking) heater status (DSICarAuxHeaterCooler attributes STATE,
 * ONOFF, REMAININGTIME, RUNNINGTIME, ACTIVETIMER, TIMER1-3, DEFAULTSTARTMODE, ERRORREASON) for the telemetry service.
 * Attached only while the telemetry switch (/mnt/app/root/mibr/config/features/telemetry.conf, value=on) is on. It
 * subscribes with setNotification for these attributes ONLY; this class and its adapter never call a set* or request*
 * method (the optional departure-time writer is the separate class MibrAuxHeaterPlan, the optional switch-off command
 * the separate class MibrAuxHeaterStop). The latest
 * genuine values go to /tmp/mibr-vdata-auxheater.vss (MibrAuxHeaterState), counters to the status file next to it.
 * Fail closed: any exception clears the notification, ends the listener for this boot (state=failed) and never reaches
 * the HMI.
 *
 * Read paths (status file line path=): "listener" (our own DSIListener called back) or, while the listener stayed
 * silent, "datapool" (MibrDsiTap replays the newest values the stock DSI proxy holds for the service; read-only,
 * no second subscription is involved). dp= lists the attribute ids the datapool holds.
 *
 * Write path (MibrAuxHeaterPlan, opt-in plan switch): independent of the read path. It only needs the service proxy
 * (heater != null) and issues the Timer1 / ActiveTimer / RunningTime / DefaultStartMode setter requests.
 * The planner waits FEEDBACK_WAIT_MS for a first active-timer value and then writes anyway; the read-back that
 * confirms a write (timer1 equal, active timer 1) needs either read path to deliver.
 */
public final class MibrAuxHeaterSource {
    private static final String SWITCH = "/mnt/app/root/mibr/config/features/telemetry.conf";
    private static final String OUT = "/tmp/mibr-vdata-auxheater.vss";
    private static final String STATUS = "/tmp/mibr-auxheater-source.status";
    private static final int[] ATTRS = {
        DSICarAuxHeaterCooler.ATTR_AUXHEATERCOOLERSTATE, DSICarAuxHeaterCooler.ATTR_AUXHEATERCOOLERONOFF,
        DSICarAuxHeaterCooler.ATTR_AUXHEATERCOOLERREMAININGTIME, DSICarAuxHeaterCooler.ATTR_AUXHEATERCOOLERRUNNINGTIME,
        DSICarAuxHeaterCooler.ATTR_AUXHEATERCOOLERACTIVETIMER, DSICarAuxHeaterCooler.ATTR_AUXHEATERCOOLERTIMER1,
        DSICarAuxHeaterCooler.ATTR_AUXHEATERCOOLERTIMER2, DSICarAuxHeaterCooler.ATTR_AUXHEATERCOOLERTIMER3,
        DSICarAuxHeaterCooler.ATTR_AUXHEATERCOOLERDEFAULTSTARTMODE, DSICarAuxHeaterCooler.ATTR_AUXHEATERCOOLERERRORREASON };
    private static boolean started;

    private final MibrAuxHeaterState state = new MibrAuxHeaterState(OUT);
    private final MibrAuxHeaterPlan plan = new MibrAuxHeaterPlan(state);
    private final MibrAuxHeaterStop stop = new MibrAuxHeaterStop(state);
    private volatile String failure;
    private volatile long listenerEvents;
    private long tapFeeds;
    private final MibrDsiTap tap = new MibrDsiTap(DSICarAuxHeaterCooler.class);

    private MibrAuxHeaterSource() { }

    public static synchronized void start() {
        if (started) return;
        started = true;
        final MibrAuxHeaterSource source = new MibrAuxHeaterSource();
        Thread worker = new Thread(new Runnable() { public void run() { source.loop(); } }, "MibrAuxHeater");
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

    /* ---- callbacks from MibrAuxHeaterAdapter (any thread); tiny, never throw ---- */
    void state(int v, int r) { listenerEvents++; try { state.state(v, r); } catch (Throwable t) { fail(t); } }
    void onOff(boolean v, int r) { listenerEvents++; try { state.onOff(v, r); } catch (Throwable t) { fail(t); } }
    void remainingTime(int v, int r) { listenerEvents++; try { state.remainingTime(v, r); } catch (Throwable t) { fail(t); } }
    void runningTime(int v, int r) { listenerEvents++; try { state.runningTime(v, r); } catch (Throwable t) { fail(t); } }
    void activeTimer(int v, int r) { listenerEvents++; try { state.activeTimer(v, r); } catch (Throwable t) { fail(t); } }
    void startMode(int v, int r) { listenerEvents++; try { state.startMode(v, r); } catch (Throwable t) { fail(t); } }
    void timer(int n, int[] v, int r) { listenerEvents++; try { state.timer(n, v, r); } catch (Throwable t) { fail(t); } }
    void errorReason(int[] v, int r) { listenerEvents++; try { state.errorReason(v, r); } catch (Throwable t) { fail(t); } }
    void asyncError(int code, int requestId) { listenerEvents++; try { state.asyncError(code, requestId); } catch (Throwable t) { fail(t); } }
    void fail(Throwable t) { failure = t.getClass().getName(); }

    private void status(String text, int attempts, boolean attached) {
        FileOutputStream out = null;
        try {
            String s = "state=" + text + "\nattempts=" + attempts + "\n" + state.counters() + "path=" + MibrDsiTap.path(attached, listenerEvents, tapFeeds)
                + "\nlistener_events=" + listenerEvents + "\ntap_feeds=" + tapFeeds + "\ndp=" + tap.present()
                + (tap.error() != null ? "\ntap_error=" + tap.error() : "") + "\n";
            out = new FileOutputStream(STATUS);
            out.write(s.getBytes("US-ASCII"));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }

    /** Only while the own listener never called back: replay what the stock proxy holds, in ATTRS order. */
    private void feedFromDatapool(MibrAuxHeaterAdapter l) {
        if (listenerEvents > 0) return;
        for (int i = 0; i < ATTRS.length; i++) {
            Object[] a = tap.readNew(ATTRS[i]);
            if (a == null || a.length == 0) continue;
            tapFeeds++;
            int r = MibrDsiTap.validity(a);
            Object v = a[0];
            switch (i) {
                case 0: l.updateAuxHeaterCoolerState(MibrDsiTap.asInt(v, -1), r); break;
                case 1: l.updateAuxHeaterCoolerOnOff(MibrDsiTap.asBool(v), r); break;
                case 2: l.updateAuxHeaterCoolerRemainingTime((short) MibrDsiTap.asInt(v, 0), r); break;
                case 3: l.updateAuxHeaterCoolerRunningTime((short) MibrDsiTap.asInt(v, 0), r); break;
                case 4: l.updateAuxHeaterCoolerActiveTimer(MibrDsiTap.asInt(v, -1), r); break;
                case 5: l.updateAuxHeaterCoolerTimer1(v instanceof AuxHeaterCoolerTimer ? (AuxHeaterCoolerTimer) v : null, r); break;
                case 6: l.updateAuxHeaterCoolerTimer2(v instanceof AuxHeaterCoolerTimer ? (AuxHeaterCoolerTimer) v : null, r); break;
                case 7: l.updateAuxHeaterCoolerTimer3(v instanceof AuxHeaterCoolerTimer ? (AuxHeaterCoolerTimer) v : null, r); break;
                case 8: l.updateAuxHeaterCoolerDefaultStartMode(MibrDsiTap.asInt(v, -1), r); break;
                default: l.updateAuxHeaterCoolerErrorReason(v instanceof AuxHeaterCoolerErrorReason ? (AuxHeaterCoolerErrorReason) v : null, r); break;
            }
        }
    }

    private void loop() {
        MibrAuxHeaterAdapter listener = new MibrAuxHeaterAdapter(this);
        DSICarAuxHeaterCooler heater = null;
        int attempts = 0, tick = 0;
        String last = "";
        try {
            while (true) {
                String text;
                if (failure != null) throw new IllegalStateException(failure);
                if (!enabled()) {
                    if (heater != null) {
                        heater.clearNotification(ATTRS, (DSIListener) listener);
                        heater = null;
                    }
                    plan.idle();
                    stop.idle();
                    text = "off";
                } else {
                    if (heater == null) {
                        attempts++;
                        DSIProxy proxy = DSIProxyFactory.getDSIProxyAPI().getDSIProxy();
                        Target owner = SystemAccessor.getVehicleStatesTarget();
                        if (proxy != null && owner != null) {
                            DSICarAuxHeaterCooler c = (DSICarAuxHeaterCooler) proxy.getService(owner, DSICarAuxHeaterCooler.class);
                            if (c != null) {
                                c.setNotification(ATTRS, (DSIListener) listener);
                                heater = c;
                            }
                        }
                    }
                    if (heater != null) feedFromDatapool(listener);
                    if (heater != null) plan.poll(heater, System.currentTimeMillis());
                    else plan.idle();
                    if (heater != null) stop.poll(heater, System.currentTimeMillis());
                    else stop.idle();
                    state.publishIfDue(false, System.currentTimeMillis());
                    text = heater != null ? "attached" : "waiting";
                }
                if (!text.equals(last) || ++tick >= 10) { status(text, attempts, heater != null); last = text; tick = 0; }
                Thread.sleep(heater != null ? 1000L : 3000L);
            }
        } catch (InterruptedException e) {
            return;
        } catch (Throwable t) {
            try { if (heater != null) heater.clearNotification(ATTRS, (DSIListener) listener); } catch (Throwable ignored) { }
            status("failed\nerror=" + t.getClass().getName(), attempts, false);
        }
    }
}
