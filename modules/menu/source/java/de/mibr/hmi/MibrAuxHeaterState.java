package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Pure state + file writer of the read-only auxiliary-heater source (MibrAuxHeaterSource): the latest genuine values
 * of the factory parking heater (DSICarAuxHeaterCooler) and the key=value snapshot /tmp/mibr-vdata-auxheater.vss for
 * the telemetry service. No DSI types here (host-testable). A value that was never received, or whose attribute was
 * not valid, or that is out of range, is left out of the file (never invented). Java 1.2 style: no generics.
 *
 * Keys: on, state (raw int), remaining_min, run_time_min, active_timer (0..3), timerN_hour / _minute / _date_mode
 * (3 = no date, 0 = with date) and, only with a date, timerN_year / _month / _day (N = 1..3), start_mode
 * (heat|vent|unknown; DSI default start mode 2 = heating, 1 = ventilation), plan_seq / plan_status / plan_reason
 * (receipt of MibrAuxHeaterPlan, only once it reported; status off|pending|applied|rejected|failed), plan_phase
 * (timer|activate|done, when known), plan_last_error (<requestId>:<code> of the last DSI asyncException, kept until the
 * next successful applied; OEM request ids: 1005 Timer1, 1004 ActiveTimer, 1001 RunningTime, 1009 DefaultStartMode), stop_seq / stop_status / stop_reason
 * (receipt of MibrAuxHeaterStop, only once it reported; status off|idle|sent|done|failed|rejected|expired),
 * stop_last_error (<requestId>:<code> of the last DSI asyncException of the OnOff request, id 1000; other ids are ignored; cleared
 * when a stop reaches done), error
 * (none|battery_low|fuel_low|battery_and_fuel_low|defect|max_time, same priority as the OEM ASL error-reason mapping).
 */
final class MibrAuxHeaterState {
    static final int ATTR_VALID = 1;
    static final int DATE_MODE_NONE = 3;
    static final int START_VENT = 1, START_HEAT = 2;
    static final long HEARTBEAT_MS = 30000L;
    static final int TIMERS = 3;
    /** Timer array order: hour, minute, dateMode, year, month, day. */
    static final int T_LEN = 6;

    private final String out;
    private boolean haveState, haveOn, haveRemaining, haveRunning, haveActive, haveStart;
    private int stateRaw, remaining, running, active, start;
    private boolean on;
    private final int[][] timer = new int[TIMERS][];
    private String error;
    private int seq, events, writeFailures;
    private long lastWrite;
    private boolean dirty, renameBroken;
    private boolean havePlan;
    private long planSeq = -1;
    private String planStatus, planReason, planPhase, planLastError;
    private boolean haveStop;
    private long stopSeq = -1;
    private String stopStatus, stopReason, stopLastError;

    MibrAuxHeaterState(String outPath) { out = outPath; }

    private static boolean same(int[] a, int[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (a[i] != b[i]) return false;
        return true;
    }
    private static boolean inRange(int v, int lo, int hi) { return v >= lo && v <= hi; }

    /** error-reason flags {batteryLow, fuelLow, defect, maxOperationTime} as 0/1; priority as ASL. */
    static String errorName(int[] f) {
        if (f[0] != 0 && f[1] != 0) return "battery_and_fuel_low";
        if (f[0] != 0) return "battery_low";
        if (f[1] != 0) return "fuel_low";
        if (f[2] != 0) return "defect";
        if (f[3] != 0) return "max_time";
        return "none";
    }

    synchronized void state(int v, int result) {
        events++;
        boolean ok = result == ATTR_VALID && inRange(v, 0, 255);
        if (ok != haveState || (ok && v != stateRaw)) dirty = true;
        haveState = ok; if (ok) stateRaw = v;
    }
    synchronized void onOff(boolean v, int result) {
        events++;
        boolean ok = result == ATTR_VALID;
        if (ok != haveOn || (ok && v != on)) dirty = true;
        haveOn = ok; if (ok) on = v;
    }
    synchronized void remainingTime(int v, int result) {
        events++;
        boolean ok = result == ATTR_VALID && inRange(v, 0, 1440);
        if (ok != haveRemaining || (ok && v != remaining)) dirty = true;
        haveRemaining = ok; if (ok) remaining = v;
    }
    synchronized void runningTime(int v, int result) {
        events++;
        boolean ok = result == ATTR_VALID && inRange(v, 0, 1440);
        if (ok != haveRunning || (ok && v != running)) dirty = true;
        haveRunning = ok; if (ok) running = v;
    }
    synchronized void activeTimer(int v, int result) {
        events++;
        boolean ok = result == ATTR_VALID && inRange(v, 0, TIMERS);
        if (ok != haveActive || (ok && v != active)) dirty = true;
        haveActive = ok; if (ok) active = v;
    }
    synchronized void startMode(int v, int result) {
        events++;
        boolean ok = result == ATTR_VALID && inRange(v, 0, 255);
        if (ok != haveStart || (ok && v != start)) dirty = true;
        haveStart = ok; if (ok) start = v;
    }
    /** n = 1..3; v = {hour, minute, dateMode, year, month, day} or null. */
    synchronized void timer(int n, int[] v, int result) {
        events++;
        if (n < 1 || n > TIMERS) return;
        int[] next = result == ATTR_VALID && saneTimer(v) ? (int[]) v.clone() : null;
        if (!same(timer[n - 1], next)) { timer[n - 1] = next; dirty = true; }
    }
    private static boolean saneTimer(int[] v) {
        if (v == null || v.length != T_LEN) return false;
        if (!inRange(v[0], 0, 23) || !inRange(v[1], 0, 59) || !inRange(v[2], 0, DATE_MODE_NONE)) return false;
        if (v[2] == DATE_MODE_NONE) return true;
        return inRange(v[3], 0, 9999) && inRange(v[4], 1, 12) && inRange(v[5], 1, 31);
    }
    /** v = {batteryLow, fuelLow, heaterDefect, maxOperationTime} as 0/1, or null. */
    synchronized void errorReason(int[] v, int result) {
        events++;
        String next = null;
        if (result == ATTR_VALID && v != null && v.length == 4) next = errorName(v);
        if (next == null ? error != null : !next.equals(error)) { error = next; dirty = true; }
    }

    /* ---- read access for the planner (MibrAuxHeaterPlan): last genuine values, -1 / null when unknown ---- */
    synchronized int[] peekTimer(int n) { return n < 1 || n > TIMERS || timer[n - 1] == null ? null : (int[]) timer[n - 1].clone(); }
    synchronized int peekActive() { return haveActive ? active : -1; }
    synchronized int peekRunning() { return haveRunning ? running : -1; }
    synchronized int peekStart() { return haveStart ? start : -1; }
    /** Last genuine OnOff feedback: 1 on, 0 off, -1 unknown. */
    synchronized int peekOnOff() { return haveOn ? (on ? 1 : 0) : -1; }

    /** Receipt of the stop command: stop_seq (omitted when seq < 0), stop_status, stop_reason. */
    synchronized void stop(long seq, String status, String reason) {
        if (status == null) return;
        if (!haveStop || seq != stopSeq || !status.equals(stopStatus) || !reason.equals(stopReason)) dirty = true;
        if ("done".equals(status) && stopLastError != null) { stopLastError = null; dirty = true; }
        haveStop = true; stopSeq = seq; stopStatus = status; stopReason = reason;
    }

    /** Receipt of the planner: plan_seq (omitted when seq < 0), plan_status, plan_reason. Marks dirty on change only. */
    synchronized void plan(long seq, String status, String reason) { plan(seq, status, reason, null); }

    synchronized void plan(long seq, String status, String reason, String phase) {
        if (status == null) return;
        boolean enteredApplied = "applied".equals(status) && (!havePlan || !"applied".equals(planStatus) || seq != planSeq);
        if (!havePlan || seq != planSeq || !status.equals(planStatus) || !reason.equals(planReason)
            || (phase == null ? planPhase != null : !phase.equals(planPhase))) dirty = true;
        if (enteredApplied && planLastError != null) { planLastError = null; dirty = true; }
        havePlan = true; planSeq = seq; planStatus = status; planReason = reason; planPhase = phase;
    }

    /** Request ids of the planner's setters: 1005 Timer1, 1004 ActiveTimer, 1001 RunningTime, 1009 DefaultStartMode. */
    /** RT_SETAUXHEATERCOOLERONOFF: first request id of DSICarAuxHeaterCooler (RunningTime 1001 ... Timer1 1005). */
    static final int RT_ONOFF = 1000;

    private static boolean isPlanRequest(int id) { return id == 1005 || id == 1004 || id == 1001 || id == 1009; }

    /** DSI asyncException of a set request: plan_last_error=<requestId>:<code>. */
    synchronized void asyncError(int code, int requestId) {
        events++;
        String next = requestId + ":" + code;
        if (isPlanRequest(requestId)) {
            if (!next.equals(planLastError)) { planLastError = next; dirty = true; }
        } else if (requestId == RT_ONOFF) {
            if (!next.equals(stopLastError)) { stopLastError = next; dirty = true; }
        }
    }

    synchronized int events() { return events; }
    synchronized int writeFailures() { return writeFailures; }
    synchronized String counters() { return "events=" + events + "\nwrite_failures=" + writeFailures + "\n"; }

    /** The file text for the current values, or null when nothing was received yet. */
    synchronized String render(long nowMs) {
        StringBuffer b = new StringBuffer();
        if (haveOn) b.append("on=").append(on ? 1 : 0).append('\n');
        if (haveState) b.append("state=").append(stateRaw).append('\n');
        if (haveRemaining) b.append("remaining_min=").append(remaining).append('\n');
        if (haveRunning) b.append("run_time_min=").append(running).append('\n');
        if (haveActive) b.append("active_timer=").append(active).append('\n');
        for (int i = 0; i < TIMERS; i++) {
            int[] t = timer[i];
            if (t == null) continue;
            String p = "timer" + (i + 1) + "_";
            b.append(p).append("hour=").append(t[0]).append('\n');
            b.append(p).append("minute=").append(t[1]).append('\n');
            b.append(p).append("date_mode=").append(t[2]).append('\n');
            if (t[2] != DATE_MODE_NONE) {
                b.append(p).append("year=").append(t[3]).append('\n');
                b.append(p).append("month=").append(t[4]).append('\n');
                b.append(p).append("day=").append(t[5]).append('\n');
            }
        }
        if (haveStart) b.append("start_mode=").append(start == START_HEAT ? "heat" : start == START_VENT ? "vent" : "unknown").append('\n');
        if (error != null) b.append("error=").append(error).append('\n');
        if (havePlan) {
            if (planSeq >= 0) b.append("plan_seq=").append(planSeq).append('\n');
            b.append("plan_status=").append(planStatus).append('\n');
            b.append("plan_reason=").append(planReason).append('\n');
            if (planPhase != null) b.append("plan_phase=").append(planPhase).append('\n');
        }
        if (planLastError != null) b.append("plan_last_error=").append(planLastError).append('\n');
        if (haveStop) {
            if (stopSeq >= 0) b.append("stop_seq=").append(stopSeq).append('\n');
            b.append("stop_status=").append(stopStatus).append('\n');
            b.append("stop_reason=").append(stopReason).append('\n');
        }
        if (stopLastError != null) b.append("stop_last_error=").append(stopLastError).append('\n');
        if (b.length() == 0) return null;
        b.append("seq=").append(seq + 1).append('\n');
        b.append("updated_ms=").append(nowMs).append('\n');
        return b.toString();
    }

    /** Writes the file when a value changed (or force / heartbeat). Returns true when a write was attempted. */
    synchronized boolean publishIfDue(boolean force, long now) {
        if (!(dirty || force || now - lastWrite >= HEARTBEAT_MS)) return false;
        String text = render(now);
        if (text == null) { dirty = false; return false; }
        if (write(text)) { seq++; dirty = false; lastWrite = now; }
        else { writeFailures++; lastWrite = now; }
        return true;
    }

    /** Temp file + rename; File.renameTo fails on this QNX/J9 (see MibrVstatusSource), then one direct write. */
    private boolean write(String text) {
        byte[] data;
        try { data = text.getBytes("US-ASCII"); } catch (Throwable t) { return false; }
        if (!renameBroken) {
            File tmp = new File(out + ".tmp");
            FileOutputStream o = null;
            try {
                o = new FileOutputStream(tmp);
                o.write(data);
                o.close(); o = null;
                if (tmp.renameTo(new File(out))) return true;
                renameBroken = true;
                tmp.delete();
            } catch (Throwable t) {
                if (o != null) try { o.close(); } catch (Throwable ignored) { }
                try { tmp.delete(); } catch (Throwable ignored) { }
                return false;
            }
        }
        FileOutputStream o = null;
        try {
            o = new FileOutputStream(out);
            o.write(data);
            o.close(); o = null;
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (o != null) try { o.close(); } catch (Throwable ignored) { }
        }
    }
}
