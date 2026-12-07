package de.mibr.hmi;

/** r17: aux heater planner, host part: request parser, rejected cases, idempotence, confirmation, retry/failed, enabled=0. */
public final class MibrAuxHeaterPlanLogicTest {
    private static void check(boolean c, String name) { if (!c) throw new AssertionError(name); }

    /** Fake heater: records the writes; the feedback can be set by the test (and optionally follows the writes). */
    private static final class Fake implements MibrAuxHeaterPlanLogic.Port {
        StringBuffer log = new StringBuffer();
        int[] timer;
        int active = -1, running = -1, start = -1;
        boolean follow;
        int[] pending;
        public void writeTimer1(int h, int m, int dm, int y, int mo, int d) {
            log.append("T1(").append(h).append(',').append(m).append(',').append(dm).append(',').append(y).append(',')
               .append(mo).append(',').append(d).append(')');
            pending = new int[] { h, m, dm, y, mo, d };
            if (follow) timer = pending;
        }
        public void writeActiveTimer(int n) { log.append("A(").append(n).append(')'); if (follow) active = n; }
        public void writeRunningTime(int n) { log.append("R(").append(n).append(')'); if (follow) running = n; }
        public void writeStartMode(int n) { log.append("S(").append(n).append(')'); if (follow) start = n; }
        public int[] timer1() { return timer; }
        public int activeTimer() { return active; }
        public int runningTime() { return running; }
        public int startMode() { return start; }
    }

    private static String req(int seq, String rest) { return "MIBR_AUXHEATER_PLAN/1\nseq=" + seq + "\n" + rest; }
    private static final String ON730 = "enabled=1\nhour=7\nminute=30\ndate_mode=3\n";

    public static void main(String[] args) throws Exception {
        /* ---- parser ---- */
        MibrAuxHeaterPlanLogic.Request r = MibrAuxHeaterPlanLogic.parse(req(5, ON730));
        check(r.error == null && r.seq == 5 && r.enabled && r.hour == 7 && r.minute == 30 && r.dateMode == 3 &&
              r.year == 2255 && r.month == 255 && r.day == 255 && r.runTime == -1 && r.startMode == -1, "no-date request");
        r = MibrAuxHeaterPlanLogic.parse(req(6, "enabled=1\nhour=23\nminute=50\ndate_mode=0\nyear=2027\nmonth=2\nday=3\n" +
            "run_time_min=45\nstart_mode=vent\nfuture_key=whatever\n"));
        check(r.error == null && r.year == 2027 && r.month == 2 && r.day == 3 && r.runTime == 45 &&
              r.startMode == MibrAuxHeaterPlanLogic.START_VENT, "dated request, unknown key ignored");
        r = MibrAuxHeaterPlanLogic.parse(req(7, "enabled=1\nhour=0\nminute=0\ndate_mode=3\nstart_mode=heat\r\n"));
        check(r.error == null && r.startMode == MibrAuxHeaterPlanLogic.START_HEAT, "CRLF tolerated");
        r = MibrAuxHeaterPlanLogic.parse(req(8, "enabled=0\n"));
        check(r.error == null && !r.enabled, "enabled=0 needs only seq and enabled");

        String[][] bad = {
            { "MIBR_AUXHEATER_PLAN/2\nseq=1\nenabled=0\n", "bad_magic" },
            { "", "bad_magic" },
            { "MIBR_AUXHEATER_PLAN/1\nenabled=0\n", "bad_seq" },
            { "MIBR_AUXHEATER_PLAN/1\nseq=x\nenabled=0\n", "bad_seq" },
            { req(1, "hour=7\n"), "bad_enabled" },
            { req(1, "enabled=2\n"), "bad_enabled" },
            { req(1, "enabled=1\nminute=30\ndate_mode=3\n"), "bad_hour" },
            { req(1, "enabled=1\nhour=24\nminute=30\ndate_mode=3\n"), "bad_hour" },
            { req(1, "enabled=1\nhour=7\ndate_mode=3\n"), "bad_minute" },
            { req(1, "enabled=1\nhour=7\nminute=60\ndate_mode=3\n"), "bad_minute" },
            { req(1, "enabled=1\nhour=7\nminute=35\ndate_mode=3\n"), "minute_not_10_step" },
            { req(1, "enabled=1\nhour=7\nminute=30\n"), "bad_date_mode" },
            { req(1, "enabled=1\nhour=7\nminute=30\ndate_mode=1\n"), "bad_date_mode" },
            { req(1, "enabled=1\nhour=7\nminute=30\ndate_mode=0\nmonth=1\nday=1\n"), "bad_year" },
            { req(1, "enabled=1\nhour=7\nminute=30\ndate_mode=0\nyear=1999\nmonth=1\nday=1\n"), "bad_year" },
            { req(1, "enabled=1\nhour=7\nminute=30\ndate_mode=0\nyear=2100\nmonth=1\nday=1\n"), "bad_year" },
            { req(1, "enabled=1\nhour=7\nminute=30\ndate_mode=0\nyear=2027\nmonth=13\nday=1\n"), "bad_month" },
            { req(1, "enabled=1\nhour=7\nminute=30\ndate_mode=0\nyear=2027\nmonth=1\nday=32\n"), "bad_day" },
            { req(1, ON730 + "run_time_min=5\n"), "bad_run_time" },
            { req(1, ON730 + "run_time_min=61\n"), "bad_run_time" },
            { req(1, ON730 + "start_mode=cool\n"), "bad_start_mode" },
        };
        for (int i = 0; i < bad.length; i++) {
            r = MibrAuxHeaterPlanLogic.parse(bad[i][0]);
            check(bad[i][1].equals(r.error), "rejected " + i + ": " + r.error);
        }
        check(MibrAuxHeaterPlanLogic.parse(null).error != null, "null text");

        /* ---- rejected request: status, no write ---- */
        MibrAuxHeaterPlanLogic l = new MibrAuxHeaterPlanLogic();
        Fake f = new Fake();
        l.poll(0L, null, f);
        check(l.status() == null, "no request yet: no status");
        l.poll(1000L, req(1, "enabled=1\nhour=7\nminute=35\ndate_mode=3\n"), f);
        check("rejected".equals(l.status()) && "minute_not_10_step".equals(l.reason()) && l.seq() == 1 && f.log.length() == 0,
              "rejected, nothing written");

        /* ---- new request, feedback missing: waits, then writes ---- */
        l = new MibrAuxHeaterPlanLogic();
        f = new Fake();
        l.poll(0L, req(2, ON730), f);
        check("pending".equals(l.status()) && "waiting_feedback".equals(l.reason()) && f.log.length() == 0, "waits for feedback");
        f.active = 0;
        f.timer = new int[] { 6, 0, 3, 2255, 255, 255 };
        l.poll(5000L, req(2, ON730), f);
        check("T1(7,30,3,2255,255,255)A(1)".equals(f.log.toString()) && "written_1".equals(l.reason()) && l.seq() == 2,
              "writes timer 1 then activates it: " + f.log);
        check(l.writeSequences() == 1, "one write sequence");

        /* confirmation: values do not match yet -> confirming, no second write inside 20 s */
        l.poll(15000L, req(2, ON730), f);
        l.poll(24000L, req(2, ON730), f);
        check("confirming".equals(l.reason()) && l.writeSequences() == 1, "no rewrite inside 20 s");
        /* feedback arrives */
        f.timer = new int[] { 7, 30, 3, 2255, 255, 255 }; f.active = 1;
        l.poll(26000L, req(2, ON730), f);
        check("applied".equals(l.status()) && "confirmed".equals(l.reason()) && l.writeSequences() == 1, "applied after feedback");
        /* the retained message arrives again: nothing happens */
        f.log.setLength(0);
        l.poll(31000L, req(2, ON730), f);
        l.poll(300000L, req(2, ON730), f);
        check(f.log.length() == 0 && "applied".equals(l.status()), "same seq is not processed again");

        /* ---- idempotent: feedback already equals the request ---- */
        l = new MibrAuxHeaterPlanLogic();
        f = new Fake();
        f.timer = new int[] { 7, 30, 3, 2255, 255, 255 }; f.active = 1;
        l.poll(0L, req(3, ON730), f);
        check("applied".equals(l.status()) && "already_set".equals(l.reason()) && f.log.length() == 0, "idempotent, no write");
        /* a changed request with a new seq writes (no earlier write sequence in this run) */
        l.poll(2000L, req(4, "enabled=1\nhour=8\nminute=0\ndate_mode=3\n"), f);
        check(f.log.toString().startsWith("T1(8,0,3,2255,255,255)A(1)") && l.writeSequences() == 1, "new seq writes: " + f.log);
        /* optional run time and start mode */
        l = new MibrAuxHeaterPlanLogic();
        f = new Fake(); f.follow = true; f.active = 0;
        l.poll(0L, req(5, ON730 + "run_time_min=30\nstart_mode=heat\n"), f);
        check("T1(7,30,3,2255,255,255)A(1)R(30)S(2)".equals(f.log.toString()), "optional writes: " + f.log);
        l.poll(5000L, req(5, ON730 + "run_time_min=30\nstart_mode=heat\n"), f);
        check("applied".equals(l.status()), "followed feedback confirms at once");
        /* dated timer: year/month/day are compared */
        String dated = "enabled=1\nhour=6\nminute=10\ndate_mode=0\nyear=2027\nmonth=1\nday=9\n";
        f.log.setLength(0);
        f.follow = false; f.timer = new int[] { 6, 10, 0, 2027, 1, 8 }; f.active = 1;
        l.poll(40000L, req(6, dated), f);
        check(f.log.toString().startsWith("T1(6,10,0,2027,1,9)"), "different day is not a match: " + f.log);

        /* ---- retry -> failed: 3 write sequences, 20 s apart, then failed ---- */
        l = new MibrAuxHeaterPlanLogic();
        f = new Fake(); f.active = 0; f.timer = new int[] { 6, 0, 3, 2255, 255, 255 };
        String q = req(9, ON730);
        l.poll(0L, q, f);
        check(l.writeSequences() == 1, "attempt 1");
        l.poll(19000L, q, f);
        check(l.writeSequences() == 1, "still confirming at 19 s");
        l.poll(20000L, q, f);
        check(l.writeSequences() == 2, "attempt 2 after 20 s");
        l.poll(40000L, q, f);
        check(l.writeSequences() == 3 && "pending".equals(l.status()), "attempt 3");
        l.poll(59000L, q, f);
        check("pending".equals(l.status()) && l.writeSequences() == 3, "waiting for the last confirmation");
        l.poll(60000L, q, f);
        check("failed".equals(l.status()) && "no_confirmation".equals(l.reason()) && l.writeSequences() == 3, "failed after 3 attempts");
        l.poll(200000L, q, f);
        check("failed".equals(l.status()) && l.writeSequences() == 3, "failed is final for this seq");
        /* a new seq starts again, but the global 10 s gap holds */
        f.log.setLength(0);
        l.poll(61000L, req(10, ON730), f);
        check(l.writeSequences() == 4 && "written_1".equals(l.reason()), "new seq after failed starts afresh");

        /* global gap between two different sequences */
        l = new MibrAuxHeaterPlanLogic();
        f = new Fake(); f.active = 0; f.timer = new int[] { 6, 0, 3, 2255, 255, 255 }; f.follow = true;
        l.poll(0L, req(11, ON730), f);
        check(l.writeSequences() == 1, "first write");
        f.follow = false;
        l.poll(3000L, req(12, "enabled=1\nhour=9\nminute=0\ndate_mode=3\n"), f);
        check(l.writeSequences() == 1 && "rate_limit".equals(l.reason()), "second request waits for the 10 s gap");
        l.poll(10000L, req(12, "enabled=1\nhour=9\nminute=0\ndate_mode=3\n"), f);
        check(l.writeSequences() == 2, "written after 10 s");

        /* ---- enabled=0 ---- */
        l = new MibrAuxHeaterPlanLogic();
        f = new Fake(); f.active = 0;
        l.poll(0L, req(20, "enabled=0\n"), f);
        check("applied".equals(l.status()) && "timer1_not_active".equals(l.reason()) && f.log.length() == 0, "timer 1 not active: nothing to do");
        l = new MibrAuxHeaterPlanLogic();
        f = new Fake(); f.active = 2;
        l.poll(0L, req(21, "enabled=0\n"), f);
        check("timer1_not_active".equals(l.reason()) && f.log.length() == 0, "timer 2 active: left alone");
        l = new MibrAuxHeaterPlanLogic();
        f = new Fake(); f.active = 1;
        l.poll(0L, req(22, "enabled=0\n"), f);
        check("A(0)".equals(f.log.toString()) && "pending".equals(l.status()), "timer 1 active: only active timer 0 is written");
        l.poll(5000L, req(22, "enabled=0\n"), f);
        check(l.writeSequences() == 1 && "pending".equals(l.status()), "waits for confirmation");
        f.active = 0;
        l.poll(6000L, req(22, "enabled=0\n"), f);
        check("applied".equals(l.status()) && "confirmed".equals(l.reason()), "applied once active_timer is 0");
        l = new MibrAuxHeaterPlanLogic();
        f = new Fake();
        l.poll(0L, req(23, "enabled=0\n"), f);
        check("waiting_feedback".equals(l.reason()), "active timer unknown: wait first");
        l.poll(31000L, req(23, "enabled=0\n"), f);
        check("applied".equals(l.status()) && f.log.length() == 0, "still unknown after the wait: nothing written");

        /* ---- reset (switch off): the same retained request is checked again, the global gap stays ---- */
        l = new MibrAuxHeaterPlanLogic();
        f = new Fake(); f.active = 0; f.timer = new int[] { 6, 0, 3, 2255, 255, 255 };
        l.poll(0L, req(30, ON730), f);
        l.reset();
        check(l.status() == null && !l.haveSeq(), "reset forgets");
        l.poll(2000L, req(30, ON730), f);
        check(l.writeSequences() == 1 && "rate_limit".equals(l.reason()), "global gap survives reset");

        /* ---- state receipt lines ---- */
        java.io.File dir = java.io.File.createTempFile("mibr-auxplan", ".d");
        dir.delete(); dir.mkdir();
        java.io.File out = new java.io.File(dir, "aux.vss");
        MibrAuxHeaterState s = new MibrAuxHeaterState(out.getPath());
        s.onOff(false, 1);
        s.plan(7L, "pending", "written_1");
        check(s.render(1L).indexOf("plan_seq=7\nplan_status=pending\nplan_reason=written_1\nseq=") > 0, "receipt lines");
        s.plan(-1L, "off", "switch_off");
        String t = s.render(2L);
        check(t.indexOf("plan_seq") < 0 && t.indexOf("plan_status=off\nplan_reason=switch_off\n") > 0, "off without seq");
        s.activeTimer(1, 1);
        s.timer(1, new int[] { 7, 30, 3, 2255, 255, 255 }, 1);
        check(s.peekActive() == 1 && s.peekTimer(1)[1] == 30 && s.peekTimer(2) == null && s.peekRunning() == -1, "peek");
        new java.io.File(out.getPath()).delete();
        dir.delete();
        System.out.println("MibrAuxHeaterPlanLogicTest OK");
    }
}
