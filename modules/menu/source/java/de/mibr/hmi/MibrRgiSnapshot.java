package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;

/**
 * Reader for the route guidance snapshot of the mibr-rgi helper with the shared freshness rule: a snapshot
 * counts while its heartbeat changed within STALE_MS (the rule MibrRgiCockpit uses). Each user keeps its own
 * instance, so two consumers never disturb each other's heartbeat tracking. Host-testable, no OEM classes.
 */
final class MibrRgiSnapshot {
    static final long STALE_MS = 5000L;

    private String lastHeartbeat = "";
    private long heartbeatSeenAt;

    /** @param nowOverride 0 for the real clock, else a fake clock (tests) */
    synchronized MibrRgiGuidance fresh(String file, long nowOverride) {
        MibrRgiGuidance g = read(file);
        if (g == null) return null;
        long t = nowOverride != 0L ? nowOverride : System.currentTimeMillis();
        if (!g.heartbeat.equals(lastHeartbeat)) { lastHeartbeat = g.heartbeat; heartbeatSeenAt = t; }
        return t - heartbeatSeenAt <= STALE_MS ? g : null;
    }

    /** A complete snapshot or null. */
    static MibrRgiGuidance read(String file) {
        File f = new File(file);
        long n = f.length();
        if (n <= 0L || n > 8192L) return null;
        FileInputStream in = null;
        try {
            byte[] b = new byte[(int) n];
            in = new FileInputStream(f);
            int got = 0, k;
            while (got < b.length && (k = in.read(b, got, b.length - got)) > 0) got += k;
            return MibrRgiGuidance.parse(new String(b, 0, got, "UTF-8"));
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }
}
