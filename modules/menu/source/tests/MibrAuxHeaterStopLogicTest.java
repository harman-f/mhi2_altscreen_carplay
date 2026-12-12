package de.mibr.hmi;

/** Aux heater stop, host part: parser, switch off consumes the seq, baseline/stale, expired, not_running, confirm, retry/failed, restart, never on. */
public final class MibrAuxHeaterStopLogicTest {
    private static void check(boolean c, String name) { if (!c) throw new AssertionError(name); }

    private static final class Fake implements MibrAuxHeaterStopLogic.Port {
        int writes;
        int on = -1;
        boolean follow;
        public void writeOff() { writes++; if (follow) on = 0; }
        public int onOff() { return on; }
    }

    private static String req(long seq) { return "MIBR_AUXHEATER_STOP/1\nseq=" + seq + "\n"; }
    private static final long T0 = 1000000L;

    public static void main(String[] args) {
        MibrAuxHeaterStopLogic.Request r = MibrAuxHeaterStopLogic.parse(req(5));
        check(r.error == null && r.seq == 5, "valid request");
        r = MibrAuxHeaterStopLogic.parse("MIBR_AUXHEATER_STOP/1\r\nfoo=1\r\nseq=7\r\n");
        check(r.error == null && r.seq == 7, "CRLF tolerated, unknown key ignored");
        String[][] bad = {
            { "MIBR_AUXHEATER_STOP/2\nseq=1\n", "bad_magic" }, { "MIBR_AUXHEATER_PLAN/1\nseq=1\n", "bad_magic" },
            { "MIBR_AUXHEATER_STOP/1\n", "bad_seq" }, { "MIBR_AUXHEATER_STOP/1\nseq=x\n", "bad_seq" },
            { "MIBR_AUXHEATER_STOP/1\nseq=\n", "bad_seq" }, { "MIBR_AUXHEATER_STOP/1\nseq=-1\n", "bad_seq" },
            { "MIBR_AUXHEATER_STOP/1\nseq=1234567890123456\n", "bad_seq" },
        };
        for (int i = 0; i < bad.length; i++) {
            r = MibrAuxHeaterStopLogic.parse(bad[i][0]);
            check(bad[i][1].equals(r.error), "rejected " + i + ": " + r.error);
        }
        StringBuffer big = new StringBuffer(req(1));
        while (big.length() < 1024) big.append("x=y\n");
        check("too_large".equals(MibrAuxHeaterStopLogic.parse(big.toString()).error), "too_large");
        check(MibrAuxHeaterStopLogic.parse(null).error != null, "null text");

        /* fresh request, running heater: write, confirm */
        Fake f = new Fake(); f.on = 1; f.follow = true;
        MibrAuxHeaterStopLogic l = new MibrAuxHeaterStopLogic();
        l.poll(T0, true, null, -1, f);
        check("idle".equals(l.status()) && f.writes == 0, "no file: idle");
        l.poll(T0 + 5000, true, req(1), T0 + 4000, f);
        check(f.writes == 1 && "sent".equals(l.status()) && l.seq() == 1, "fresh baseline acts");
        l.poll(T0 + 10000, true, req(1), T0 + 4000, f);
        check("done".equals(l.status()) && "stopped".equals(l.reason()) && f.writes == 1, "confirmed stopped");
        l.poll(T0 + 15000, true, req(1), T0 + 4000, f);
        check("done".equals(l.status()) && f.writes == 1, "same seq never acts twice");

        /* stale baseline */
        f = new Fake(); f.on = 1; l = new MibrAuxHeaterStopLogic();
        l.poll(T0, true, req(9), T0 - 61000, f);
        check("idle".equals(l.status()) && "stale".equals(l.reason()) && f.writes == 0 && l.seq() == 9, "stale baseline consumed");
        l.poll(T0 + 5000, true, req(9), T0 - 61000, f);
        check(f.writes == 0, "stale seq stays consumed");
        /* exactly 60 s is still fresh */
        f = new Fake(); f.on = 1; l = new MibrAuxHeaterStopLogic();
        l.poll(T0, true, req(9), T0 - 60000, f);
        check(f.writes == 1, "60 s is fresh");

        /* expired: a new seq with an old mtime */
        f = new Fake(); f.on = 1; l = new MibrAuxHeaterStopLogic();
        l.poll(T0, true, null, -1, f);
        l.poll(T0 + 5000, true, req(2), T0 - 100000, f);
        check("expired".equals(l.status()) && f.writes == 0, "expired");
        l.poll(T0 + 10000, true, req(3), T0 + 9000, f);
        check(f.writes == 1 && "sent".equals(l.status()), "later fresh seq acts");

        /* not running: known off is no write; unknown writes */
        f = new Fake(); f.on = 0; l = new MibrAuxHeaterStopLogic();
        l.poll(T0, true, req(1), T0, f);
        check("done".equals(l.status()) && "not_running".equals(l.reason()) && f.writes == 0, "not_running");
        f = new Fake(); f.on = -1; l = new MibrAuxHeaterStopLogic();
        l.poll(T0, true, req(1), T0, f);
        check(f.writes == 1 && "sent".equals(l.status()), "unknown feedback writes");

        /* switch off consumes the seq, also later when switched on */
        f = new Fake(); f.on = 1; l = new MibrAuxHeaterStopLogic();
        l.poll(T0, false, req(4), T0, f);
        check("off".equals(l.status()) && "switch_off".equals(l.reason()) && f.writes == 0, "switch off");
        l.poll(T0 + 5000, true, req(4), T0, f);
        check(f.writes == 0 && "idle".equals(l.status()), "old request does not fire after switching on");
        l.poll(T0 + 10000, false, req(5), T0 + 9000, f);
        l.poll(T0 + 15000, true, req(5), T0 + 9000, f);
        check(f.writes == 0, "request made while off does not fire after switching on");
        l.poll(T0 + 20000, true, req(6), T0 + 19000, f);
        check(f.writes == 1, "request after switching on fires");
        l = new MibrAuxHeaterStopLogic();
        l.poll(T0, false, null, -1, f);
        check("off".equals(l.status()), "switch off without file");
        l.poll(T0, false, "garbage", T0, f);
        check("off".equals(l.status()) && f.writes == 1, "switch off with garbage file");

        /* retry, then failed after 3 writes */
        f = new Fake(); f.on = 1; l = new MibrAuxHeaterStopLogic();
        long t = T0;
        l.poll(t, true, req(1), t, f);
        check(f.writes == 1, "write 1");
        l.poll(t + 5000, true, req(1), t, f);
        l.poll(t + 15000, true, req(1), t, f);
        check(f.writes == 1 && "confirming".equals(l.reason()), "no retry inside the confirm window");
        l.poll(t + 20000, true, req(1), t, f);
        check(f.writes == 2, "retry 1 after 20 s");
        l.poll(t + 40000, true, req(1), t, f);
        check(f.writes == 3, "retry 2");
        l.poll(t + 60000, true, req(1), t, f);
        check(f.writes == 3 && "failed".equals(l.status()) && "not_confirmed".equals(l.reason()), "failed after 3 writes");
        l.poll(t + 120000, true, req(1), t, f);
        check(f.writes == 3 && l.writeCount() == 3, "no more writes");
        f.on = 0;
        l.poll(t + 125000, true, req(1), t, f);
        check("failed".equals(l.status()), "failed is final for the seq");

        /* late confirmation after a retry */
        f = new Fake(); f.on = 1; l = new MibrAuxHeaterStopLogic();
        l.poll(t, true, req(1), t, f);
        l.poll(t + 20000, true, req(1), t, f);
        f.on = 0;
        l.poll(t + 25000, true, req(1), t, f);
        check("done".equals(l.status()) && "stopped".equals(l.reason()) && f.writes == 2, "confirmed after retry");

        /* a newer seq restarts the attempt */
        f = new Fake(); f.on = 1; l = new MibrAuxHeaterStopLogic();
        l.poll(t, true, req(1), t, f);
        l.poll(t + 20000, true, req(1), t, f);
        l.poll(t + 25000, true, req(2), t + 24000, f);
        check(f.writes == 3 && l.seq() == 2 && "sent".equals(l.status()), "newer seq writes at once");
        l.poll(t + 45000, true, req(2), t + 24000, f);
        check(f.writes == 4, "restarted attempt has its own retries");

        /* rejected: seq consumed, no write */
        f = new Fake(); f.on = 1; l = new MibrAuxHeaterStopLogic();
        l.poll(t, true, "MIBR_AUXHEATER_STOP/1\nseq=abc\n", t, f);
        check("rejected".equals(l.status()) && "bad_seq".equals(l.reason()) && f.writes == 0, "rejected bad_seq");
        l.poll(t + 5000, true, "MIBR_AUXHEATER_PLAN/1\nseq=3\n", t + 4000, f);
        check("rejected".equals(l.status()) && "bad_magic".equals(l.reason()) && f.writes == 0, "rejected bad_magic");
        l.poll(t + 10000, true, big.toString(), t + 9000, f);
        check("rejected".equals(l.status()) && "too_large".equals(l.reason()) && f.writes == 0, "rejected too_large");
        l.poll(t + 15000, true, req(8), t + 14000, f);
        check(f.writes == 1, "valid request after rejected ones acts");

        /* reset (telemetry off): next file is a baseline again */
        f = new Fake(); f.on = 1; l = new MibrAuxHeaterStopLogic();
        l.poll(t, true, req(1), t, f);
        l.reset();
        check(l.status() == null, "reset forgets status");
        l.poll(t + 100000, true, req(1), t, f);
        check("stale".equals(l.reason()) && f.writes == 1, "after reset an old file is a stale baseline");

        /* never a write while the switch is off, whatever the file says */
        f = new Fake(); f.on = 1; l = new MibrAuxHeaterStopLogic();
        for (int i = 0; i < 20; i++) l.poll(t + i * 5000L, false, req(i + 1), t + i * 5000L, f);
        check(f.writes == 0 && l.writeCount() == 0, "no write with the switch off");
        System.out.println("MibrAuxHeaterStopLogicTest OK");
    }
}
