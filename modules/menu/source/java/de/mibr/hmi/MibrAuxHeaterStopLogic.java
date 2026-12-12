package de.mibr.hmi;

/**
 * OEM-free decision logic of the aux heater stop command (MibrAuxHeaterStop): parser of the request file
 * /tmp/mibr-auxheater-stop.req and the state machine (freshness, confirmation, retry). It never touches DSI; the only
 * effect goes through Port.writeOff(), which has no parameter: this class cannot switch the heater on. Java 1.2 style:
 * no generics.
 *
 * Request file: line 1 "MIBR_AUXHEATER_STOP/1", then "seq=<n>" (decimal, increasing). Unknown keys are ignored.
 *
 * Rules: a request acts only when the file was modified at most FRESH_MS before now (both on the unit clock). The first
 * file seen after start (or after the switch was off) is a baseline: stale = consumed without action. With the switch
 * off the current seq is consumed, so an old request never fires when the switch is turned on later. A fresh seq with
 * feedback OnOff == 0 is done (not_running, no write); otherwise (on or unknown) writeOff() is called. Confirmed when
 * OnOff == 0 within CONFIRM_MS (done/stopped); else retry (CONFIRM_MS = 20 s apart, so never closer than 10 s) up to MAX_WRITES writes, then
 * failed/not_confirmed. A newer seq restarts the attempt.
 */
final class MibrAuxHeaterStopLogic {
    static final String MAGIC = "MIBR_AUXHEATER_STOP/1";
    static final long FRESH_MS = 60000L;
    static final long CONFIRM_MS = 20000L;
    static final int MAX_WRITES = 3;

    /** Effect and feedback. The only write is "off"; there is deliberately no way to pass a value. */
    interface Port {
        void writeOff();
        /** 1 = heater on, 0 = off, -1 = unknown (no valid feedback). */
        int onOff();
    }

    static final class Request {
        long seq = -1;
        /** Short ASCII token when the request is rejected, else null. */
        String error;
    }

    private static Request reject(Request r, String why) { r.error = why; return r; }

    /** Never throws; a bad file gives a Request with error set (seq = -1 when the seq is unusable). */
    static Request parse(String text) {
        Request r = new Request();
        if (text == null) return reject(r, "empty");
        if (text.length() >= 1024) return reject(r, "too_large");
        int nl = text.indexOf('\n');
        String first = nl < 0 ? text : text.substring(0, nl);
        if (first.endsWith("\r")) first = first.substring(0, first.length() - 1);
        if (!MAGIC.equals(first)) return reject(r, "bad_magic");
        String v = null;
        int pos = nl;
        while (pos >= 0 && pos < text.length()) {
            int end = text.indexOf('\n', pos + 1);
            String line = end < 0 ? text.substring(pos + 1) : text.substring(pos + 1, end);
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            if (line.startsWith("seq=")) v = line.substring(4);
            if (end < 0) break;
            pos = end;
        }
        if (v == null || v.length() == 0 || v.length() > 15) return reject(r, "bad_seq");
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < '0' || c > '9') return reject(r, "bad_seq");
        }
        r.seq = Long.parseLong(v);
        return r;
    }

    /* ---- state machine ---- */
    private String lastText;
    private long lastMod = -1;
    private boolean haveBase;
    private long consumed = -1;
    private boolean active;
    private long seq = -1;
    private String status, reason;
    private int writes;
    private long lastWriteAt;
    private int writeCount;

    long seq() { return seq; }
    /** null until something was decided. off|idle|sent|done|failed|rejected|expired */
    String status() { return status; }
    String reason() { return reason; }
    int writeCount() { return writeCount; }

    /** Telemetry off / listener gone: forget everything, the next file is a baseline again. */
    void reset() {
        lastText = null; lastMod = -1; haveBase = false; consumed = -1; active = false; seq = -1;
        status = null; reason = null; writes = 0;
    }

    private void set(String s, String r) { status = s; reason = r; }

    /**
     * One poll (every 5 s). switchOn = durable switch; text = request file content or null; modified = its
     * lastModified (ms, unit clock) or -1; now = System.currentTimeMillis(). May throw what the Port throws.
     */
    void poll(long now, boolean switchOn, String text, long modified, Port port) {
        Request r = text == null ? null : parse(text);
        boolean changed = text != null && (!text.equals(lastText) || modified != lastMod);
        if (changed) { lastText = text; lastMod = modified; }
        if (!switchOn) {
            active = false; writes = 0;
            if (r != null && r.error == null) consumed = r.seq;
            haveBase = true;
            set("off", "switch_off");
            return;
        }
        boolean baseline = !haveBase;
        haveBase = true;
        if (changed) {
            if (r.error != null) {
                active = false; seq = r.seq;
                if (r.seq >= 0) consumed = r.seq;
                set("rejected", r.error);
            } else if (r.seq != consumed) {
                consumed = r.seq; seq = r.seq;
                long age = now - modified;
                if (modified < 0 || age > FRESH_MS || age < -FRESH_MS) {
                    active = false;
                    if (baseline) set("idle", "stale"); else set("expired", "expired");
                } else {
                    active = true; writes = 0; lastWriteAt = -1;
                    set("sent", "queued");
                }
            }
        }
        if (status == null || "off".equals(status)) set("idle", "no_request");
        if (!active) return;
        int on = port.onOff();
        if (writes == 0) {
            if (on == 0) { active = false; set("done", "not_running"); return; }
        } else if (on == 0) {
            active = false; set("done", "stopped"); return;
        }
        if (writes > 0 && now - lastWriteAt < CONFIRM_MS) { set("sent", "confirming"); return; }
        if (writes >= MAX_WRITES) { active = false; set("failed", "not_confirmed"); return; }
        port.writeOff();
        writes++; writeCount++;
        lastWriteAt = now;
        set("sent", "written_" + writes);
    }
}
