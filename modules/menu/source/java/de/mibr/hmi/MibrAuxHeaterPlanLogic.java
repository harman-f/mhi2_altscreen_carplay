package de.mibr.hmi;

/**
 * OEM-free decision logic of the aux heater planner (MibrAuxHeaterPlan): parser of the request file
 * /tmp/mibr-auxheater-plan.req and the state machine (idempotence, confirmation, retry, rate limit). It never touches
 * DSI; every effect goes through the Port interface, so it is host-testable. Java 1.2 style: no generics.
 *
 * Request file: line 1 "MIBR_AUXHEATER_PLAN/1", then key=value lines: seq, enabled (1|0), hour (0..23), minute (0..59,
 * multiple of 10), date_mode (3 = no date, 0 = with date), year (2000..2099) / month / day for date_mode 0, optional
 * run_time_min (10..60), optional start_mode (heat|vent). Unknown keys are ignored. With enabled=0 only seq and
 * enabled are required (a cancel must never fail on a missing time).
 *
 * One attempt has two phases. Phase 1 writes run time / start mode (if requested) and then timer 1 (last). Phase 2
 * (setActiveTimer(1)) follows once the timer 1 feedback equals the request (earliest ECHO_MIN_MS, latest ECHO_MAX_MS
 * after phase 1). When timer 1 already matches and only active timer != 1, an attempt is phase 2 alone. If active_timer
 * is not 1 CONFIRM_MS after phase 2 the attempt ends with reason activate_ignored (then retry / failed as before).
 */
final class MibrAuxHeaterPlanLogic {
    static final String MAGIC = "MIBR_AUXHEATER_PLAN/1";
    static final long CONFIRM_MS = 20000L;
    static final long MIN_GAP_MS = 10000L;
    /** Phase 2 (activate timer 1) earliest this long after phase 1 and only with a matching timer 1 echo ... */
    static final long ECHO_MIN_MS = 2000L;
    /** ... and at the latest this long after phase 1 even without one (reason timer1_echo_timeout). */
    static final long ECHO_MAX_MS = 10000L;
    static final long FEEDBACK_WAIT_MS = 30000L;
    static final int MAX_WRITES = 3;
    static final int DATE_NONE = 3, DATE_SET = 0;
    static final int START_VENT = 1, START_HEAT = 2;

    /** Effects and feedback of the heater. The write methods are the only way the logic acts on the outside. */
    interface Port {
        void writeTimer1(int hour, int minute, int dateMode, int year, int month, int day);
        void writeActiveTimer(int n);
        void writeRunningTime(int minutes);
        void writeStartMode(int mode);
        /** {hour, minute, dateMode, year, month, day} of the last valid feedback, or null. */
        int[] timer1();
        /** Last valid active timer 0..3, or -1 when unknown. */
        int activeTimer();
        /** Last valid run time in minutes, or -1. */
        int runningTime();
        /** Last valid default start mode, or -1. */
        int startMode();
    }

    static final class Request {
        long seq = -1;
        boolean enabled;
        int hour, minute, dateMode, year, month, day;
        int runTime = -1;
        int startMode = -1;
        /** Short ASCII token when the request is rejected, else null. */
        String error;
    }

    private static Long parseNumber(String v, int maxDigits) {
        if (v == null || v.length() == 0 || v.length() > maxDigits) return null;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < '0' || c > '9') return null;
        }
        return new Long(Long.parseLong(v));
    }

    private static String value(String text, String key) {
        String found = null;
        int pos = text.indexOf('\n');
        while (pos >= 0 && pos < text.length()) {
            int end = text.indexOf('\n', pos + 1);
            String line = end < 0 ? text.substring(pos + 1) : text.substring(pos + 1, end);
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            if (line.startsWith(key + "=")) found = line.substring(key.length() + 1);
            if (end < 0) break;
            pos = end;
        }
        return found;
    }

    private static Request reject(Request r, String why) { r.error = why; return r; }

    /** Never throws; a bad file gives a Request with error set (seq = -1 when even the seq is unusable). */
    static Request parse(String text) {
        Request r = new Request();
        if (text == null) return reject(r, "empty");
        String first = text.indexOf('\n') < 0 ? text : text.substring(0, text.indexOf('\n'));
        if (first.endsWith("\r")) first = first.substring(0, first.length() - 1);
        if (!MAGIC.equals(first)) return reject(r, "bad_magic");
        Long seq = parseNumber(value(text, "seq"), 15);
        if (seq == null) return reject(r, "bad_seq");
        r.seq = seq.longValue();
        String en = value(text, "enabled");
        if ("1".equals(en)) r.enabled = true;
        else if ("0".equals(en)) r.enabled = false;
        else return reject(r, "bad_enabled");
        if (!r.enabled) return r;
        Long h = parseNumber(value(text, "hour"), 2);
        if (h == null || h.longValue() > 23) return reject(r, "bad_hour");
        Long m = parseNumber(value(text, "minute"), 2);
        if (m == null || m.longValue() > 59) return reject(r, "bad_minute");
        if (m.longValue() % 10 != 0) return reject(r, "minute_not_10_step");
        Long dm = parseNumber(value(text, "date_mode"), 1);
        if (dm == null || (dm.longValue() != DATE_NONE && dm.longValue() != DATE_SET)) return reject(r, "bad_date_mode");
        r.hour = (int) h.longValue();
        r.minute = (int) m.longValue();
        r.dateMode = (int) dm.longValue();
        if (r.dateMode == DATE_NONE) {
            /* same as the OEM ASL (initParkHeater / parkHeaterTimer) */
            r.year = 2255; r.month = 255; r.day = 255;
        } else {
            Long y = parseNumber(value(text, "year"), 4);
            if (y == null || y.longValue() < 2000 || y.longValue() > 2099) return reject(r, "bad_year");
            Long mo = parseNumber(value(text, "month"), 2);
            if (mo == null || mo.longValue() < 1 || mo.longValue() > 12) return reject(r, "bad_month");
            Long d = parseNumber(value(text, "day"), 2);
            if (d == null || d.longValue() < 1 || d.longValue() > 31) return reject(r, "bad_day");
            r.year = (int) y.longValue(); r.month = (int) mo.longValue(); r.day = (int) d.longValue();
        }
        String rt = value(text, "run_time_min");
        if (rt != null) {
            Long n = parseNumber(rt, 2);
            if (n == null || n.longValue() < 10 || n.longValue() > 60) return reject(r, "bad_run_time");
            r.runTime = (int) n.longValue();
        }
        String sm = value(text, "start_mode");
        if (sm != null) {
            if ("heat".equals(sm)) r.startMode = START_HEAT;
            else if ("vent".equals(sm)) r.startMode = START_VENT;
            else return reject(r, "bad_start_mode");
        }
        return r;
    }

    /* ---- state machine ---- */
    private String lastText;
    private Request cur;
    private boolean done;
    private boolean haveSeq;
    private long seq = -1;
    private String status, reason;
    private int writes;
    /** 0 = no attempt running, 1 = timer 1 written (waiting for the echo), 2 = activate sent. */
    private int phase;
    private long phase1At;
    private String lastFail;
    private long started, lastWriteAt;
    /** Survives reset(): the 10 s minimum between two write sequences is global. */
    private long lastGlobalWrite = -1;
    private int writeSequences;

    long seq() { return seq; }
    boolean haveSeq() { return haveSeq; }
    /** null until the first request was seen. */
    String status() { return status; }
    String reason() { return reason; }
    /** timer | activate | done, or null without a request. */
    String phase() {
        if (cur == null) return null;
        if (done) return "done";
        return phase == 2 || (phase == 0 && !cur.enabled && writes > 0) ? "activate" : "timer";
    }
    int writeSequences() { return writeSequences; }

    /** Switch off / telemetry off: forget the request so a retained one is checked again when switched on. */
    void reset() {
        lastText = null; cur = null; done = false; haveSeq = false; seq = -1; status = null; reason = null; writes = 0; phase = 0; lastFail = null;
    }

    private void set(String s, String r) { status = s; reason = r; }

    /** Timer 1 feedback equals the requested time (the echo of phase 1). */
    private static boolean timerMatches(Request q, Port p) {
        int[] t = p.timer1();
        if (t == null || t.length != 6) return false;
        if (t[0] != q.hour || t[1] != q.minute || t[2] != q.dateMode) return false;
        if (q.dateMode == DATE_SET && (t[3] != q.year || t[4] != q.month || t[5] != q.day)) return false;
        return true;
    }

    private static boolean optionsMatch(Request q, Port p) {
        if (q.runTime >= 0 && p.runningTime() >= 0 && p.runningTime() != q.runTime) return false;
        if (q.startMode >= 0 && p.startMode() >= 0 && p.startMode() != q.startMode) return false;
        return true;
    }

    private static boolean matches(Request q, Port p) {
        return p.activeTimer() == 1 && timerMatches(q, p) && optionsMatch(q, p);
    }

    /** One poll (every 5 s). text = content of the request file or null when absent. May throw what the Port throws. */
    void poll(long now, String text, Port port) {
        if (text != null && !text.equals(lastText)) {
            lastText = text;
            Request r = parse(text);
            if (r.error != null) {
                if (r.seq < 0 || !haveSeq || r.seq != seq) {
                    seq = r.seq; haveSeq = r.seq >= 0; cur = null; done = true; set("rejected", r.error);
                }
            } else if (!haveSeq || r.seq != seq) {
                seq = r.seq; haveSeq = true; cur = r; done = false;
                writes = 0; phase = 0; lastFail = null; started = now; lastWriteAt = -1;
                set("pending", "queued");
            }
        }
        if (cur == null || done) return;
        if (writes == 0 && port.activeTimer() < 0 && now - started < FEEDBACK_WAIT_MS) {
            set("pending", "waiting_feedback");
            return;
        }
        if (cur.enabled) {
            if (matches(cur, port)) { finish(writes == 0 ? "already_set" : "confirmed"); return; }
        } else {
            int a = port.activeTimer();
            if (writes == 0) {
                if (a != 1) { finish("timer1_not_active"); return; }
            } else {
                if (a == 0) { finish("confirmed"); return; }
                if (a > 1) { finish("timer1_not_active"); return; }
            }
        }
        if (cur.enabled && phase == 1) {
            boolean echo = timerMatches(cur, port);
            if (echo && now - phase1At >= ECHO_MIN_MS) { activate(now, port, "written_" + writes); return; }
            if (now - phase1At >= ECHO_MAX_MS) { activate(now, port, "timer1_echo_timeout"); return; }
            set("pending", "waiting_timer1_echo");
            return;
        }
        if (writes > 0 && now - lastWriteAt < CONFIRM_MS) { set("pending", "confirming"); return; }
        if (writes > 0 && cur.enabled) {
            lastFail = port.activeTimer() != 1 ? "activate_ignored" : "no_confirmation";
            phase = 0;
        }
        if (writes >= MAX_WRITES) {
            done = true; set("failed", lastFail != null ? lastFail : "no_confirmation"); return;
        }
        if (lastGlobalWrite >= 0 && now - lastGlobalWrite < MIN_GAP_MS) {
            set("pending", "rate_limit"); return;
        }
        if (cur.enabled) {
            if (timerMatches(cur, port) && optionsMatch(cur, port)) {
                /* timer 1 is already right, only the activation is missing: phase 2 alone */
                port.writeActiveTimer(1);
                phase = 2;
            } else {
                if (cur.runTime >= 0) port.writeRunningTime(cur.runTime);
                if (cur.startMode >= 0) port.writeStartMode(cur.startMode);
                port.writeTimer1(cur.hour, cur.minute, cur.dateMode, cur.year, cur.month, cur.day);
                phase = 1; phase1At = now;
            }
        } else {
            port.writeActiveTimer(0);
        }
        writes++; writeSequences++;
        lastWriteAt = now; lastGlobalWrite = now;
        set("pending", "written_" + writes);
    }

    /** Phase 2 of an attempt. lastWriteAt (= start of the 20 s activation confirmation) moves to now. */
    private void activate(long now, Port port, String why) {
        port.writeActiveTimer(1);
        phase = 2;
        lastWriteAt = now; lastGlobalWrite = now;
        set("pending", why);
    }

    private void finish(String why) { done = true; set("applied", why); }
}
