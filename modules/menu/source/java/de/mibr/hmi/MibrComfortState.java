package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Pure state + file writer of the read-only comfort source (MibrComfortSource): the latest genuine door-lock and
 * window status of DSICarComfort and the key=value snapshot /tmp/mibr-vdata-comfort.vss for the telemetry service.
 * No DSI types here (host-testable). A value group that was never received, or whose attribute was not valid, is
 * left out of the file (never invented). Java 1.2 style: no generics.
 *
 * Lock array order: lockState, safe, driver, codriver, rearLeft, rearRight, bootlid, hood, flap (0 locked, 1 unlocked).
 * Window array order: driver, codriver, rearLeft, rearRight, sunRoof (0 closed, 1 open, 2 unknown).
 */
final class MibrComfortState {
    static final int ATTR_VALID = 1;
    static final String[] LOCK_KEYS = { "lock_state", "safe", "lock_driver", "lock_codriver", "lock_rear_left",
        "lock_rear_right", "lock_bootlid", "lock_hood", "lock_flap" };
    static final String[] WIN_KEYS = { "win_driver", "win_codriver", "win_rear_left", "win_rear_right", "sunroof" };
    static final long HEARTBEAT_MS = 30000L;

    private final String out;
    private int[] lock, win;
    private int seq, events, lockEvents, winEvents, writeFailures;
    private long lastWrite;
    private boolean dirty, renameBroken;

    MibrComfortState(String outPath) { out = outPath; }

    private static boolean same(int[] a, int[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (a[i] != b[i]) return false;
        return true;
    }
    private static boolean sane(int[] v, int n, int max) {
        if (v == null || v.length != n) return false;
        for (int i = 0; i < n; i++) if (v[i] < 0 || v[i] > max) return false;
        return true;
    }

    synchronized void lockStatus(int[] v, int result) {
        events++; lockEvents++;
        int[] next = result == ATTR_VALID && sane(v, LOCK_KEYS.length, 1) ? (int[]) v.clone() : null;
        if (!same(lock, next)) { lock = next; dirty = true; }
    }
    synchronized void windowStatus(int[] v, int result) {
        events++; winEvents++;
        int[] next = result == ATTR_VALID && sane(v, WIN_KEYS.length, 2) ? (int[]) v.clone() : null;
        if (!same(win, next)) { win = next; dirty = true; }
    }
    synchronized int events() { return events; }
    synchronized int writeFailures() { return writeFailures; }
    synchronized String counters() {
        return "events=" + events + "\nev_lock=" + lockEvents + "\nev_window=" + winEvents + "\nwrite_failures=" + writeFailures + "\n";
    }

    /** The file text for the current values, or null when nothing was received yet. */
    synchronized String render(long nowMs) {
        if (lock == null && win == null) return null;
        StringBuffer b = new StringBuffer();
        if (lock != null) for (int i = 0; i < LOCK_KEYS.length; i++) b.append(LOCK_KEYS[i]).append('=').append(lock[i]).append('\n');
        if (win != null) for (int i = 0; i < WIN_KEYS.length; i++) b.append(WIN_KEYS[i]).append('=').append(win[i]).append('\n');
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
