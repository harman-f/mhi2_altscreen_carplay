package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;

/** r17: read-only auxiliary-heater source, host part: snapshot text, omission of never-received/invalid values, seq, error priority. */
public final class MibrAuxHeaterStateTest {
    private static void check(boolean c, String name) { if (!c) throw new AssertionError(name); }
    private static String read(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        byte[] b = new byte[2048];
        int n = in.read(b);
        in.close();
        return new String(b, 0, n, "US-ASCII");
    }

    public static void main(String[] args) throws Exception {
        File dir = File.createTempFile("mibr-auxheater", ".d");
        dir.delete();
        dir.mkdir();
        File out = new File(dir, "auxheater.vss");
        MibrAuxHeaterState s = new MibrAuxHeaterState(out.getPath());
        check(s.render(1L) == null && !s.publishIfDue(true, 1L) && !out.exists(), "nothing received: no file");

        s.onOff(true, 1);
        check(s.publishIfDue(false, 1000L), "a changed value is written");
        String t = read(out);
        check(t.equals("on=1\nseq=1\nupdated_ms=1000\n"), "only the received value: " + t);
        check(!new File(out.getPath() + ".tmp").exists(), "no temp file left behind");

        s.state(2, 1);
        s.remainingTime(45, 1);
        s.runningTime(60, 1);
        s.activeTimer(2, 1);
        s.timer(1, new int[] { 7, 30, 3, 0, 0, 0 }, 1);            /* no date: year/month/day omitted */
        s.timer(3, new int[] { 18, 5, 0, 2026, 12, 24 }, 1);       /* with date */
        s.startMode(2, 1);
        s.errorReason(new int[] { 1, 0, 1, 0 }, 1);
        s.publishIfDue(false, 2000L);
        t = read(out);
        check(t.equals("on=1\nstate=2\nremaining_min=45\nrun_time_min=60\nactive_timer=2\n" +
            "timer1_hour=7\ntimer1_minute=30\ntimer1_date_mode=3\n" +
            "timer3_hour=18\ntimer3_minute=5\ntimer3_date_mode=0\ntimer3_year=2026\ntimer3_month=12\ntimer3_day=24\n" +
            "start_mode=heat\nerror=battery_low\nseq=2\nupdated_ms=2000\n"), "full snapshot: " + t);
        check(t.indexOf("timer2_") < 0 && t.indexOf("timer1_year") < 0, "timer 2 never received, timer 1 has no date");

        check(!s.publishIfDue(false, 3000L), "unchanged value inside the heartbeat: no write");
        s.onOff(true, 1);
        check(!s.publishIfDue(false, 3000L), "identical value is not dirty");
        check(s.publishIfDue(false, 2000L + MibrAuxHeaterState.HEARTBEAT_MS), "heartbeat rewrite");
        check(read(out).indexOf("seq=3\n") > 0, "heartbeat bumps seq");

        check("none".equals(MibrAuxHeaterState.errorName(new int[] { 0, 0, 0, 0 })), "error none");
        check("battery_and_fuel_low".equals(MibrAuxHeaterState.errorName(new int[] { 1, 1, 1, 1 })), "battery+fuel beats the rest");
        check("fuel_low".equals(MibrAuxHeaterState.errorName(new int[] { 0, 1, 1, 0 })), "fuel before defect");
        check("defect".equals(MibrAuxHeaterState.errorName(new int[] { 0, 0, 1, 1 })), "defect before max_time");
        check("max_time".equals(MibrAuxHeaterState.errorName(new int[] { 0, 0, 0, 1 })), "max_time");

        s.startMode(1, 1);
        check(s.render(5L).indexOf("start_mode=vent\n") > 0, "vent");
        s.startMode(7, 1);
        check(s.render(5L).indexOf("start_mode=unknown\n") > 0, "unmapped start mode is unknown");

        s.state(2, 2);                                              /* attribute not valid: dropped */
        s.remainingTime(5000, 1);                                   /* out of range: dropped */
        s.timer(1, new int[] { 24, 0, 3, 0, 0, 0 }, 1);             /* bad hour: dropped */
        s.timer(3, new int[] { 1, 1 }, 1);                          /* wrong shape: dropped */
        s.errorReason(new int[] { 1, 0, 0, 0 }, 2);                 /* not valid: dropped */
        t = s.render(5L);
        check(t.indexOf("state=") < 0 && t.indexOf("remaining_min") < 0 && t.indexOf("timer1_") < 0 && t.indexOf("timer3_") < 0 && t.indexOf("error=") < 0,
            "invalid values dropped: " + t);
        check(t.indexOf("on=1\n") == 0 && t.indexOf("run_time_min=60\n") > 0, "valid values stay");

        /* stop command receipt and async error attribution */
        MibrAuxHeaterState st = new MibrAuxHeaterState(new File(dir, "stop.vss").getPath());
        st.onOff(true, 1);
        check(st.peekOnOff() == 1 && st.render(1L).indexOf("stop_") < 0, "no stop keys before the first report");
        st.onOff(false, 2);
        check(st.peekOnOff() == -1, "peekOnOff unknown when not valid");
        st.onOff(false, 1);
        check(st.peekOnOff() == 0, "peekOnOff off");
        st.stop(-1L, "off", "switch_off");
        t = st.render(2L);
        check(t.indexOf("stop_status=off\nstop_reason=switch_off\n") >= 0 && t.indexOf("stop_seq") < 0, "stop off, no seq: " + t);
        st.stop(12L, "sent", "written_1");
        t = st.render(3L);
        check(t.indexOf("stop_seq=12\nstop_status=sent\nstop_reason=written_1\n") >= 0, "stop sent: " + t);
        st.asyncError(5, 1005);
        st.asyncError(7, 1000);
        t = st.render(4L);
        check(t.indexOf("plan_last_error=1005:5\n") >= 0 && t.indexOf("stop_last_error=1000:7\n") >= 0, "async errors split by request id: " + t);
        st.stop(12L, "done", "stopped");
        t = st.render(5L);
        check(t.indexOf("stop_status=done\n") >= 0 && t.indexOf("stop_last_error") < 0 && t.indexOf("plan_last_error=1005:5\n") >= 0,
            "stop_last_error cleared on done, plan error untouched: " + t);

        MibrAuxHeaterState bad = new MibrAuxHeaterState(new File(dir, "missing/dir/auxheater.vss").getPath());
        bad.onOff(false, 1);
        check(bad.publishIfDue(false, 10L) && bad.writeFailures() == 1, "unwritable target counts write_failures and does not throw");
        check(bad.counters().indexOf("write_failures=1\n") >= 0 && bad.events() == 1, "counters");

        File[] left = dir.listFiles();
        for (int i = 0; i < left.length; i++) left[i].delete();
        dir.delete();
        System.out.println("MIBR_AUXHEATER_STATE_HOST_PASS");
    }
}
