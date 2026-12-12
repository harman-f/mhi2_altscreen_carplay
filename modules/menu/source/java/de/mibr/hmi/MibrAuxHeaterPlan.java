package de.mibr.hmi;

import java.io.FileInputStream;
import org.dsi.ifc.carauxheatercooler.AuxHeaterCoolerTimer;
import org.dsi.ifc.carauxheatercooler.DSICarAuxHeaterCooler;

/**
 * Thin DSI part of the aux heater planner: writes the departure time requested by Home Assistant into timer 1 of the
 * factory aux heater, on the same DSICarAuxHeaterCooler instance the listener (MibrAuxHeaterSource) uses. All decisions
 * (parser, idempotence, confirmation, retry) live in MibrAuxHeaterPlanLogic.
 *
 * Runs only while the listener runs (telemetry on) AND the durable switch auxheater_plan is on (fail closed: any read
 * problem = off). Reads /tmp/mibr-auxheater-plan.req every 5 s (written atomically by mibmqtt). The ONLY set calls of
 * this class are setAuxHeaterCoolerTimer1, setAuxHeaterCoolerActiveTimer, setAuxHeaterCoolerRunningTime and
 * setAuxHeaterCoolerDefaultStartMode. It never switches the heater on or off and never touches timers 2 / 3.
 * (Switching OFF on request of Home Assistant is the separate, separately switched class MibrAuxHeaterStop.)
 * Any exception ends the planner for this boot (plan_status=failed); the listener keeps running.
 */
final class MibrAuxHeaterPlan implements MibrAuxHeaterPlanLogic.Port {
    private static final String SWITCH = "/mnt/app/root/mibr/config/features/auxheater-plan.conf";
    private static final String SWITCH_MAGIC = "MIBR_AUXHEATER_PLAN/1\n";
    private static final String REQUEST = "/tmp/mibr-auxheater-plan.req";
    private static final long POLL_MS = 5000L;

    private final MibrAuxHeaterState state;
    private final MibrAuxHeaterPlanLogic logic = new MibrAuxHeaterPlanLogic();
    private DSICarAuxHeaterCooler heater;
    private long lastPoll = -1;
    private boolean dead;

    MibrAuxHeaterPlan(MibrAuxHeaterState state) { this.state = state; }

    /** value=on in "MIBR_AUXHEATER_PLAN/1\nrevision=N\nvalue=on\n"; anything else (also a read error) is off. */
    private static boolean switchOn() {
        String s = readFile(SWITCH, 96);
        return s != null && s.startsWith(SWITCH_MAGIC) && s.indexOf("\nvalue=on\n") > 0;
    }

    /** At most max bytes as US-ASCII, or null when the file is absent / unreadable. */
    private static String readFile(String path, int max) {
        FileInputStream in = null;
        try {
            byte[] b = new byte[max];
            in = new FileInputStream(path);
            int n = in.read(b);
            if (n <= 0) return null;
            return new String(b, 0, n, "US-ASCII");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    /** The listener is not running (telemetry off, or the service is not attached): the planner rests. */
    void idle() { logic.reset(); lastPoll = -1; heater = null; }

    /** Called by the listener loop while it is attached to h. Never throws. */
    void poll(DSICarAuxHeaterCooler h, long now) {
        if (dead) return;
        try {
            if (lastPoll >= 0 && now - lastPoll < POLL_MS) return;
            lastPoll = now;
            if (!switchOn()) {
                logic.reset();
                heater = null;
                state.plan(-1L, "off", "switch_off");
                return;
            }
            heater = h;
            String req = readFile(REQUEST, 1024);
            if (req != null && req.length() >= 1024) req = "too_large\n";
            logic.poll(now, req, this);
            if (logic.status() != null) state.plan(logic.seq(), logic.status(), logic.reason(), logic.phase());
        } catch (Throwable t) {
            dead = true;
            heater = null;
            try { state.plan(logic.seq(), "failed", "exception"); } catch (Throwable ignored) { }
        }
    }

    /* ---- MibrAuxHeaterPlanLogic.Port: the only write paths ---- */
    public void writeTimer1(int hour, int minute, int dateMode, int year, int month, int day) {
        heater.setAuxHeaterCoolerTimer1(new AuxHeaterCoolerTimer((short) hour, (short) minute, (short) 0,
            (short) year, (short) month, (short) day, (short) dateMode));
    }
    public void writeActiveTimer(int n) { heater.setAuxHeaterCoolerActiveTimer(n); }
    public void writeRunningTime(int minutes) { heater.setAuxHeaterCoolerRunningTime((short) minutes); }
    public void writeStartMode(int mode) { heater.setAuxHeaterCoolerDefaultStartMode(mode); }
    public int[] timer1() { return state.peekTimer(1); }
    public int activeTimer() { return state.peekActive(); }
    public int runningTime() { return state.peekRunning(); }
    public int startMode() { return state.peekStart(); }
}
