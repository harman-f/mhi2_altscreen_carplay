package de.mibr.hmi;

/**
 * RAM ring buffer and line formatting for the read-only HMI state-machine journal (sm-journal).
 * Pure Java 1.2, no OEM classes: the journal callbacks only call add() with plain numbers.
 * When the ring is full the oldest entry is overwritten and counted as dropped.
 */
final class MibrSmJournalLog {
    static final int K_EVENT = 0;       /* eventProcessing: event id */
    static final int K_FORWARD = 1;     /* event forwarded to top SM: top, event */
    static final int K_TRANS_INT = 2;   /* internal transition performing */
    static final int K_TRANS_TRG = 3;   /* triggered transition performing */
    static final int K_TRANS_UNT = 4;   /* untriggered transition performing */
    static final int K_ENTER = 5;       /* state entry */
    static final int K_EXIT = 6;        /* state exit */
    /** Marks a value that was not readable (printed as "?"). */
    static final int UNREADABLE = Integer.MIN_VALUE;
    /** Marks a field that does not apply to this kind (printed as "-"). */
    static final int NA = Integer.MIN_VALUE + 1;

    private static final String[] KIND = { "event", "fwd", "trans-int", "trans-trg", "trans-unt", "enter", "exit" };
    private static final int F = 10; /* ints per entry */

    private final int cap;
    private final long[] ms;
    private final int[] data;
    private int head;   /* index of oldest entry */
    private int size;
    private long dropped;

    MibrSmJournalLog(int capacity) {
        if (capacity < 1) capacity = 1;
        cap = capacity;
        ms = new long[cap];
        data = new int[cap * F];
    }

    synchronized void add(long tMs, int kind, int top, int sub, int state, int trans, int event,
                          int cur553, int tab, int subView) {
        int slot;
        if (size == cap) {
            slot = head;
            head = (head + 1) % cap;
            dropped++;
        } else {
            slot = (head + size) % cap;
            size++;
        }
        int o = slot * F;
        ms[slot] = tMs;
        data[o] = kind; data[o + 1] = top; data[o + 2] = sub; data[o + 3] = state; data[o + 4] = trans;
        data[o + 5] = event; data[o + 6] = cur553; data[o + 7] = tab; data[o + 8] = subView;
    }

    synchronized int size() { return size; }

    synchronized long dropped() { return dropped; }

    /** Removes up to max oldest entries, appends one formatted line each (plus a drop notice), returns the count. */
    synchronized int drain(StringBuffer out, int max) {
        if (dropped > 0) {
            out.append("# dropped=").append(dropped).append('\n');
            dropped = 0;
        }
        int n = 0;
        while (size > 0 && n < max) {
            int o = head * F;
            format(out, ms[head], data[o], data[o + 1], data[o + 2], data[o + 3], data[o + 4], data[o + 5],
                   data[o + 6], data[o + 7], data[o + 8]);
            head = (head + 1) % cap;
            size--;
            n++;
        }
        return n;
    }

    static void format(StringBuffer sb, long tMs, int kind, int top, int sub, int state, int trans, int event,
                       int cur553, int tab, int subView) {
        sb.append("t=").append(tMs);
        sb.append(" k=").append(kind >= 0 && kind < KIND.length ? KIND[kind] : "?");
        field(sb, " top=", top);
        field(sb, " sub=", sub);
        field(sb, " st=", state);
        field(sb, " tr=", trans);
        field(sb, " ev=", event);
        field(sb, " c553=", cur553);
        field(sb, " tab=", tab);
        field(sb, " sv=", subView);
        sb.append('\n');
    }

    private static void field(StringBuffer sb, String name, int v) {
        sb.append(name);
        if (v == UNREADABLE) sb.append('?');
        else if (v == NA) sb.append('-');
        else sb.append(v);
    }

    /** True once the run time is used up (also if the clock jumped backwards by more than a minute). */
    static boolean expired(long now, long start, long maxRunMs) {
        long d = now - start;
        return d >= maxRunMs || d < -60000L;
    }
}
