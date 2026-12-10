package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;

/** Host test for the sm-journal ring buffer, line format, run-time limit and size-bounded rotation. */
public final class MibrSmJournalLogTest {
    private static void check(boolean c, String name) { if (!c) throw new AssertionError(name); }

    private static String read(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        byte[] b = new byte[(int) f.length()];
        int n = 0;
        while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
        in.close();
        return new String(b);
    }

    public static void main(String[] args) throws Exception {
        final int NA = MibrSmJournalLog.NA, UN = MibrSmJournalLog.UNREADABLE;
        // format
        StringBuffer sb = new StringBuffer();
        MibrSmJournalLog.format(sb, 1234L, MibrSmJournalLog.K_TRANS_TRG, 553, 4, 93, 77, NA, 93, 3, UN);
        check("t=1234 k=trans-trg top=553 sub=4 st=93 tr=77 ev=- c553=93 tab=3 sv=?\n".equals(sb.toString()), "format: " + sb);
        sb.setLength(0);
        MibrSmJournalLog.format(sb, 5L, MibrSmJournalLog.K_EVENT, NA, NA, NA, NA, 1234001816, UN, UN, UN);
        check("t=5 k=event top=- sub=- st=- tr=- ev=1234001816 c553=? tab=? sv=?\n".equals(sb.toString()), "format event");
        sb.setLength(0);
        MibrSmJournalLog.format(sb, 0L, 99, 1, 2, 3, 4, 5, 6, 7, 8);
        check(sb.toString().indexOf("k=?") > 0, "unknown kind");

        // order, drain limit
        MibrSmJournalLog r = new MibrSmJournalLog(4);
        for (int i = 1; i <= 3; i++) r.add(i * 10L, MibrSmJournalLog.K_ENTER, 553, 4, i, NA, NA, i, 0, 0);
        check(r.size() == 3 && r.dropped() == 0, "size 3");
        sb.setLength(0);
        check(r.drain(sb, 2) == 2 && r.size() == 1, "drain max 2");
        check(sb.toString().startsWith("t=10 ") && sb.toString().indexOf("t=20 ") > 0 && sb.toString().indexOf("t=30") < 0, "oldest first");
        sb.setLength(0);
        check(r.drain(sb, 10) == 1 && r.size() == 0 && sb.toString().startsWith("t=30 "), "drain rest");
        check(r.drain(sb, 10) == 0, "drain empty");

        // overwrite oldest + drop notice (once)
        r = new MibrSmJournalLog(3);
        for (int i = 1; i <= 7; i++) r.add(i, MibrSmJournalLog.K_EXIT, 553, 4, i, NA, NA, 0, 0, 0);
        check(r.size() == 3 && r.dropped() == 4, "overwrite counts");
        sb.setLength(0);
        r.drain(sb, 10);
        String s = sb.toString();
        check(s.startsWith("# dropped=4\nt=5 ") && s.indexOf("t=7 ") > 0 && s.indexOf("t=4 ") < 0, "ring keeps newest: " + s);
        check(r.dropped() == 0, "drop counter reset");
        r.add(9, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        r.add(10, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        r.add(11, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        r.add(12, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        sb.setLength(0);
        r.drain(sb, 10);
        check(sb.toString().startsWith("# dropped=1\nt=10 "), "wrap again");
        check(new MibrSmJournalLog(0).size() == 0, "capacity clamp");

        // run-time limit
        long m = 15L * 60L * 1000L;
        check(!MibrSmJournalLog.expired(1000L, 1000L, m), "not expired at start");
        check(!MibrSmJournalLog.expired(1000L + m - 1, 1000L, m), "not expired before limit");
        check(MibrSmJournalLog.expired(1000L + m, 1000L, m), "expired at limit");
        check(MibrSmJournalLog.expired(0L, 10L * 60000L, m), "clock jumped back");
        check(!MibrSmJournalLog.expired(1000L - 5000L, 1000L, m), "small clock step back tolerated");

        // sink: rotation, bound
        File dir = File.createTempFile("smj", "d");
        dir.delete();
        dir.mkdirs();
        String p = new File(dir, "sm-journal.log").getPath();
        MibrSmJournalSink k = new MibrSmJournalSink(p, 100L);
        String line = "0123456789012345678\n"; // 20 bytes
        for (int i = 0; i < 5; i++) check(k.append(line), "append " + i);
        check(new File(p).length() == 100L && !new File(p + ".1").exists(), "fills to limit, no rotation yet");
        check(k.append(line), "rotating append");
        check(new File(p).length() == 20L && new File(p + ".1").length() == 100L, "rotated to .1");
        for (int i = 0; i < 40; i++) k.append(line);
        check(new File(p).length() <= 100L && new File(p + ".1").length() <= 100L, "bounded after 40 more");
        // restart: existing size is honoured
        MibrSmJournalSink k2 = new MibrSmJournalSink(p, 100L);
        long before = new File(p).length();
        k2.append(line);
        check(new File(p).length() <= 100L, "restart bounded");
        check(before == 0 || read(new File(p)).length() <= 100, "content readable");
        check(k2.append(""), "empty append ok");
        // unwritable target: no exception, false
        MibrSmJournalSink bad = new MibrSmJournalSink(new File(dir, "nodir/x/y.log").getPath(), 100L);
        check(!bad.append("x\n"), "unwritable returns false");
        new File(p).delete(); new File(p + ".1").delete(); dir.delete();
        System.out.println("MIBR_SM_JOURNAL_LOG_TEST_PASS");
    }
}
