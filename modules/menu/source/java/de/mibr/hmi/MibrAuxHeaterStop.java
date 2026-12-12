package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;
import org.dsi.ifc.carauxheatercooler.DSICarAuxHeaterCooler;

/**
 * Thin DSI part of the aux heater stop command: lets Home Assistant switch a RUNNING factory aux heater off, on the same
 * DSICarAuxHeaterCooler instance the listener (MibrAuxHeaterSource) uses. All decisions (parser, freshness, confirmation,
 * retry) live in MibrAuxHeaterStopLogic.
 *
 * Runs only while the listener runs (telemetry on) AND the durable switch auxheater_stop is on (fail closed: any read
 * problem = off). Reads /tmp/mibr-auxheater-stop.req every 5 s (written atomically by mibmqtt). The ONLY DSI call of this
 * class is setAuxHeaterCoolerOnOff(false), reachable only through Port.writeOff() which has no parameter: switching the
 * heater ON is structurally impossible here. Any exception ends the stop command for this boot (stop_status=failed);
 * the listener and the planner keep running.
 */
final class MibrAuxHeaterStop implements MibrAuxHeaterStopLogic.Port {
    private static final String SWITCH = "/mnt/app/root/mibr/config/features/auxheater-stop.conf";
    private static final String SWITCH_MAGIC = "MIBR_AUXHEATER_STOP/1\n";
    private static final String REQUEST = "/tmp/mibr-auxheater-stop.req";
    private static final long POLL_MS = 5000L;

    private final MibrAuxHeaterState state;
    private final MibrAuxHeaterStopLogic logic = new MibrAuxHeaterStopLogic();
    private DSICarAuxHeaterCooler heater;
    private long lastPoll = -1;
    private boolean dead;

    MibrAuxHeaterStop(MibrAuxHeaterState state) { this.state = state; }

    /** value=on in "MIBR_AUXHEATER_STOP/1\nrevision=N\nvalue=on\n"; anything else (also a read error) is off. */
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

    /** The listener is not running (telemetry off, or the service is not attached): the stop command rests. */
    void idle() { logic.reset(); lastPoll = -1; heater = null; }

    /** Called by the listener loop while it is attached to h. Never throws. */
    void poll(DSICarAuxHeaterCooler h, long now) {
        if (dead) return;
        try {
            if (lastPoll >= 0 && now - lastPoll < POLL_MS) return;
            lastPoll = now;
            boolean on = switchOn();
            heater = on ? h : null;
            String req = readFile(REQUEST, 1024);
            if (req != null && req.length() >= 1024) req = "too_large\n";
            long modified = req == null ? -1L : new File(REQUEST).lastModified();
            logic.poll(now, on, req, modified, this);
            if (logic.status() != null) state.stop(logic.seq(), logic.status(), logic.reason());
        } catch (Throwable t) {
            dead = true;
            heater = null;
            try { state.stop(logic.seq(), "failed", "exception"); } catch (Throwable ignored) { }
        }
    }

    /* ---- MibrAuxHeaterStopLogic.Port: the only write path, and it can only switch off ---- */
    public void writeOff() { heater.setAuxHeaterCoolerOnOff(false); }
    public int onOff() { return state.peekOnOff(); }
}
