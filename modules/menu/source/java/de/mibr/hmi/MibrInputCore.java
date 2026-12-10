package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Enumeration;
import java.util.Hashtable;
import java.util.StringTokenizer;

/**
 * Pure logic of the input injector (MibrInputInjector): line parser, validation, deny list, CONFIRM window, rate limit,
 * display to panel coordinate conversion and the touch/key state machine. It never touches the OEM classes; everything
 * leaves through the Sink, so the host test (MibrInputInjectorTest) drives it with a fake sink and an explicit clock.
 * Instances are not thread safe on their own: the injector serialises all calls (one client at a time).
 *
 * Protocol (one ASCII line per command, one reply line per command, "OK[ detail]" or "ERR reason"):
 *   TOUCH x y press|move|release   x, y in display pixels 1280x640 (out of range values are clamped)
 *   KEY kbd key state              state 0 released, 1 pressed
 *   ENC kbd id delta               id 16, 17 or 44 only; delta -8..-1 or 1..8; a leading '+' is accepted
 *   CONFIRM                        arms the next press of key 88 for a few seconds
 *   PING                           OK PONG
 *   RELEASEALL                     release the touch and every pressed key
 *   HELLO, QUIT                    banner / end of the session
 */
final class MibrInputCore {
    /** Output side: the OEM dispatcher, or a log-only sink for the dry run. */
    interface Sink {
        String name();
        boolean ready();
        void gesture(int gesture, int panelX, int panelY, int param1, int time) throws Exception;
        void key(int kbd, int key, int state, int time) throws Exception;
        void encoder(int kbd, int id, int delta) throws Exception;
    }

    /** A sink failure whose message is safe to show to the client. */
    static final class SinkException extends Exception {
        SinkException(String m) { super(m); }
    }

    static final int DISPLAY_W = 1280;
    static final int DISPLAY_H = 640;
    static final int MAX_LINE = 64;

    /* org.dsi.ifc.keypanel.Constants */
    static final int KBD_TOUCHSCREEN_FRONT = 13;
    static final int GESTURE_TAP = 1;
    static final int GESTURE_RELEASE = 3;
    static final int GESTURE_PRESS = 4;
    static final int GESTURE_DRAG = 5;

    static final int KEY_POWER = 88;       /* sent by the VNC server as 13/88, needs CONFIRM */
    static final int KEY_EJECT = 32;       /* always denied */
    static final int KEY_EMERGENCY_1 = 69; /* always denied */
    static final int KEY_EMERGENCY_2 = 70; /* always denied */

    static final long CONFIRM_WINDOW_MS = 5000L;
    static final long TOUCH_HOLD_MAX_MS = 20000L;
    static final long KEY_HOLD_MAX_MS = 15000L;
    static final int MAX_PRESSED_KEYS = 4;
    static final int TAP_SLOP_PX = 12;
    static final int RATE_PER_SEC = 100;

    private static final long BUCKET_MAX = 100000L;   /* milli tokens: one second worth */
    private static final long TOKEN = 1000L;

    private Sink sink;
    private final float scaleX;
    private final float scaleY;
    private boolean touchDown;
    private boolean moved;
    private int pressX, pressY, lastX, lastY;
    private long touchSince;
    private final Hashtable pressed = new Hashtable();   /* Integer(kbd << 8 | key) -> Long(since) */
    private long confirmUntil;
    private long bucket = BUCKET_MAX;
    private long bucketStamp;
    private long events;
    private long rejected;

    MibrInputCore(Sink sink, float scaleX, float scaleY) {
        this.sink = sink;
        this.scaleX = scaleX > 0f ? scaleX : 1.0f;
        this.scaleY = scaleY > 0f ? scaleY : 1.0f;
    }

    Sink sink() { return sink; }
    void setSink(Sink s) { sink = s; }
    long events() { return events; }
    long rejected() { return rejected; }
    boolean touchDown() { return touchDown; }
    int pressedCount() { return pressed.size(); }

    /* ---- parsing helpers ---- */

    /** Strict decimal parser: optional sign, 1 to 6 digits, range checked. Unlike Integer.parseInt this accepts "+1" on every VM. */
    static int parseInt(String s, int lo, int hi) {
        if (s == null || s.length() == 0 || s.length() > 7) throw new NumberFormatException("number");
        int i = 0;
        boolean neg = false;
        char c0 = s.charAt(0);
        if (c0 == '+' || c0 == '-') { neg = c0 == '-'; i = 1; }
        if (i >= s.length()) throw new NumberFormatException("number");
        int v = 0;
        for (; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') throw new NumberFormatException("number");
            v = v * 10 + (c - '0');
        }
        if (neg) v = -v;
        if (v < lo || v > hi) throw new NumberFormatException("range");
        return v;
    }

    /** Like parseInt but clamps into [lo, hi] instead of rejecting (display coordinates). */
    static int parseClamped(String s, int lo, int hi) {
        int v = parseInt(s, -999999, 999999);
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** Splits a command line into tokens (space/tab separated). */
    static String[] tokens(String line) {
        StringTokenizer st = new StringTokenizer(line, " \t");
        String[] t = new String[st.countTokens()];
        for (int i = 0; i < t.length; i++) t[i] = st.nextToken();
        return t;
    }

    /** Display pixel to DSI panel unit; the stock touch handler multiplies by the same scale again (2.0 on the MU1440). */
    static int toPanel(int displayValue, int displayMax, float scale) {
        int v = displayValue < 0 ? 0 : (displayValue > displayMax - 1 ? displayMax - 1 : displayValue);
        return (int) ((float) v / scale);
    }

    static boolean denied(int key) {
        return key == KEY_EMERGENCY_1 || key == KEY_EMERGENCY_2 || key == KEY_EJECT;
    }

    static boolean encoderAllowed(int id) {
        return id == 16 || id == 17 || id == 44;
    }

    static int dsiTime(long now) { return (int) (now & 0x7fffffffL); }

    /* ---- rate limit: token bucket, 100 commands per second, one second of burst ---- */

    private boolean allow(long now) {
        if (bucketStamp == 0L) bucketStamp = now;
        long dt = now - bucketStamp;
        if (dt < 0L) dt = 0L;
        bucket += dt * RATE_PER_SEC;             /* 100 tokens/s = 100 milli tokens per ms */
        if (bucket > BUCKET_MAX) bucket = BUCKET_MAX;
        bucketStamp = now;
        if (bucket < TOKEN) return false;
        bucket -= TOKEN;
        return true;
    }

    /* ---- commands ---- */

    /** Executes one command line; returns the reply line, or null for QUIT (the caller closes the session). */
    String execute(String line, long now) {
        String[] a = tokens(line == null ? "" : line);
        if (a.length == 0) return "ERR empty";
        String verb = a[0].toUpperCase();
        if ("RELEASEALL".equals(verb)) { releaseAll(now); return "OK"; }
        if (!allow(now)) { rejected++; return "ERR rate"; }
        try {
            if ("PING".equals(verb)) return "OK PONG";
            if ("QUIT".equals(verb)) return null;
            if ("HELLO".equals(verb)) return "OK MIBR-INPUT 1 " + DISPLAY_W + "x" + DISPLAY_H + " " + sink.name();
            if ("CONFIRM".equals(verb)) { confirmUntil = now + CONFIRM_WINDOW_MS; return "OK"; }
            if ("TOUCH".equals(verb)) return touch(a, now);
            if ("KEY".equals(verb)) return key(a, now);
            if ("ENC".equals(verb)) return encoder(a);
            rejected++;
            return "ERR unknown_command";
        } catch (NumberFormatException e) {
            rejected++;
            return "range".equals(e.getMessage()) ? "ERR range" : "ERR number";
        } catch (SinkException e) {
            rejected++;
            return "ERR " + e.getMessage();
        } catch (Throwable t) {
            rejected++;
            String n = t.getClass().getName();
            return "ERR inject_" + n.substring(n.lastIndexOf('.') + 1);
        }
    }

    private String touch(String[] a, long now) throws Exception {
        if (a.length != 4) return "ERR usage";
        int x = parseClamped(a[1], 0, DISPLAY_W - 1);
        int y = parseClamped(a[2], 0, DISPLAY_H - 1);
        String phase = a[3].toLowerCase();
        boolean isPress = "press".equals(phase);
        boolean isMove = "move".equals(phase);
        boolean isRelease = "release".equals(phase);
        if (!isPress && !isMove && !isRelease) return "ERR phase";
        if (!sink.ready()) return "ERR no_dispatcher";
        int px = toPanel(x, DISPLAY_W, scaleX), py = toPanel(y, DISPLAY_H, scaleY);
        if (isPress) {
            if (touchDown) sendRelease(now);                  /* close an orphaned touch first */
            sink.gesture(GESTURE_PRESS, px, py, 1, dsiTime(now));
            touchDown = true; moved = false;
            pressX = lastX = x; pressY = lastY = y; touchSince = now;
            events++;
            return "OK";
        }
        if (!touchDown) return "ERR not_pressed";
        if (Math.abs(x - pressX) > TAP_SLOP_PX || Math.abs(y - pressY) > TAP_SLOP_PX) moved = true;
        lastX = x; lastY = y;
        if (isMove) {
            touchSince = now;
            sink.gesture(GESTURE_DRAG, px, py, 1, dsiTime(now));
            events++;
            return "OK";
        }
        sendRelease(now);
        return "OK";
    }

    /** End of a touch: TAP (click count 1) first when the finger hardly moved, then RELEASE (press, tap, release is what the emulated RCC proved). */
    private void sendRelease(long now) throws Exception {
        int px = toPanel(lastX, DISPLAY_W, scaleX), py = toPanel(lastY, DISPLAY_H, scaleY);
        touchDown = false;                                    /* never stay "down" if the sink fails */
        if (!moved) sink.gesture(GESTURE_TAP, px, py, 1, dsiTime(now));
        sink.gesture(GESTURE_RELEASE, px, py, 1, dsiTime(now));
        events++;
    }

    private String key(String[] a, long now) throws Exception {
        if (a.length != 4) return "ERR usage";
        int kbd = parseInt(a[1], 1, 17), k = parseInt(a[2], 1, 118), st = parseInt(a[3], 0, 1);
        if (denied(k)) return "ERR denied";
        Integer id = new Integer((kbd << 8) | k);
        if (st == 1) {
            if (k == KEY_POWER) {
                boolean armed = now <= confirmUntil && confirmUntil != 0L;
                confirmUntil = 0L;                            /* one shot, also on failure */
                if (!armed) return "ERR confirm_required";
            } else {
                confirmUntil = 0L;                            /* CONFIRM only counts for the very next key press */
            }
            if (pressed.containsKey(id)) return "OK repeat_ignored";
            if (pressed.size() >= MAX_PRESSED_KEYS) return "ERR too_many_keys";
            if (!sink.ready()) return "ERR no_dispatcher";
            sink.key(kbd, k, 1, dsiTime(now));
            pressed.put(id, new Long(now));
            events++;
            return "OK";
        }
        if (pressed.remove(id) == null) return "OK not_pressed";
        if (!sink.ready()) return "ERR no_dispatcher";
        sink.key(kbd, k, 0, dsiTime(now));
        events++;
        return "OK";
    }

    private String encoder(String[] a) throws Exception {
        if (a.length != 4) return "ERR usage";
        int kbd = parseInt(a[1], 1, 17), id = parseInt(a[2], 1, 127), d = parseInt(a[3], -8, 8);
        if (!encoderAllowed(id)) return "ERR encoder_id";
        if (d == 0) return "ERR delta";
        if (!sink.ready()) return "ERR no_dispatcher";
        sink.encoder(kbd, id, d);
        events++;
        return "OK";
    }

    /* ---- watchdog and release ---- */

    /** Called about every 250 ms: releases a touch or key that has been held without activity for too long. */
    void tick(long now) {
        try {
            if (touchDown && now - touchSince > TOUCH_HOLD_MAX_MS) sendRelease(now);
        } catch (Throwable t) { touchDown = false; }
        for (Enumeration e = pressed.keys(); e.hasMoreElements();) {
            Integer id = (Integer) e.nextElement();
            Long since = (Long) pressed.get(id);
            if (since != null && now - since.longValue() > KEY_HOLD_MAX_MS) {
                pressed.remove(id);
                try { sink.key(id.intValue() >> 8, id.intValue() & 0xff, 0, dsiTime(now)); } catch (Throwable ignored) { }
            }
        }
    }

    /** Releases the touch and all pressed keys and disarms CONFIRM. Never throws. */
    void releaseAll(long now) {
        try { if (touchDown) sendRelease(now); } catch (Throwable t) { touchDown = false; }
        for (Enumeration e = pressed.keys(); e.hasMoreElements();) {
            Integer id = (Integer) e.nextElement();
            try { sink.key(id.intValue() >> 8, id.intValue() & 0xff, 0, dsiTime(now)); } catch (Throwable ignored) { }
        }
        pressed.clear();
        confirmUntil = 0L;
    }

    /* ---- line assembly ---- */

    /** Collects bytes into lines of at most MAX_LINE characters; an over-long line is reported once as OVERLONG and skipped. */
    static final class Lines {
        static final String OVERLONG = "\u0000overlong";
        private final byte[] buf = new byte[MAX_LINE];
        private int n;
        private boolean overflow;

        /** Feeds one byte; returns a finished line, OVERLONG, or null while the line is incomplete. */
        String feed(int b) {
            if (b == '\n') {
                String r = overflow ? OVERLONG : ascii(buf, n);
                n = 0; overflow = false;
                return r;
            }
            if (b == '\r') return null;
            if (n < MAX_LINE) buf[n++] = (byte) b; else overflow = true;
            return null;
        }

        private static String ascii(byte[] b, int len) {
            char[] c = new char[len];
            for (int i = 0; i < len; i++) c[i] = (char) (b[i] & 0x7f);
            return new String(c);
        }
    }

    /* ---- bounded flat-file log (/tmp has no directories, so one file; truncated when it grows past the limit) ---- */

    static final class Log {
        private final String path;
        private final int max;
        private long size = -1L;

        Log(String path, int max) { this.path = path; this.max = max; }

        synchronized void line(String s) {
            FileOutputStream out = null;
            try {
                byte[] b = (s + "\n").getBytes("US-ASCII");
                if (size < 0L) size = new File(path).length();
                boolean fresh = size + b.length > max;
                out = new FileOutputStream(path, !fresh);
                if (fresh) {
                    byte[] note = "# log restarted\n".getBytes("US-ASCII");
                    out.write(note);
                    size = note.length;
                }
                out.write(b);
                size += b.length;
            } catch (Throwable ignored) {
            } finally {
                if (out != null) { try { out.close(); } catch (IOException ignored) { } }
            }
        }
    }
}
