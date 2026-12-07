package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;

/** r17: read-only comfort source, host part: snapshot text, omission of never-received/invalid groups, seq, write failures. */
public final class MibrComfortStateTest {
    private static void check(boolean c, String name) { if (!c) throw new AssertionError(name); }
    private static String read(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        byte[] b = new byte[2048];
        int n = in.read(b);
        in.close();
        return new String(b, 0, n, "US-ASCII");
    }

    public static void main(String[] args) throws Exception {
        File dir = File.createTempFile("mibr-comfort", ".d");
        dir.delete();
        dir.mkdir();
        File out = new File(dir, "comfort.vss");
        MibrComfortState s = new MibrComfortState(out.getPath());
        check(s.render(1L) == null && !s.publishIfDue(true, 1L) && !out.exists(), "nothing received: no file");

        s.lockStatus(new int[] { 0, 1, 0, 1, 0, 0, 1, 0, 0 }, 1);
        check(s.publishIfDue(false, 1000L), "a changed value is written");
        String t = read(out);
        check(t.equals("lock_state=0\nsafe=1\nlock_driver=0\nlock_codriver=1\nlock_rear_left=0\nlock_rear_right=0\n" +
            "lock_bootlid=1\nlock_hood=0\nlock_flap=0\nseq=1\nupdated_ms=1000\n"), "lock group only, windows omitted: " + t);
        check(t.indexOf("win_") < 0 && t.indexOf("sunroof") < 0, "never-received windows are omitted");
        check(!new File(out.getPath() + ".tmp").exists(), "no temp file left behind");

        s.windowStatus(new int[] { 0, 1, 2, 0, 1 }, 1);
        s.publishIfDue(false, 2000L);
        t = read(out);
        check(t.indexOf("win_driver=0\nwin_codriver=1\nwin_rear_left=2\nwin_rear_right=0\nsunroof=1\nseq=2\nupdated_ms=2000\n") > 0 &&
              t.startsWith("lock_state=0\n"), "both groups, key order, seq 2: " + t);

        check(!s.publishIfDue(false, 3000L), "unchanged value inside the heartbeat: no write");
        check(s.publishIfDue(false, 2000L + MibrComfortState.HEARTBEAT_MS), "heartbeat rewrite");
        check(read(out).indexOf("seq=3\n") > 0, "heartbeat bumps seq");

        s.lockStatus(new int[] { 0, 1, 0, 1, 0, 0, 1, 0, 0 }, 1);
        check(!s.publishIfDue(false, 2000L + MibrComfortState.HEARTBEAT_MS + 1L), "identical lock status is not dirty");

        s.windowStatus(new int[] { 0, 1, 2, 0, 1 }, 2);          /* attribute not valid: group dropped */
        s.lockStatus(new int[] { 0, 1, 0 }, 1);                  /* wrong shape: group dropped */
        check(!s.publishIfDue(false, 90000L), "dropped groups: nothing left to write");
        check(s.render(5L) == null, "both groups invalid: nothing to publish");

        s.lockStatus(new int[] { 0, 0, 0, 0, 0, 0, 0, 0, 2 }, 1); /* 2 is not a lock value */
        check(s.render(5L) == null, "out-of-range lock value rejected");
        s.windowStatus(new int[] { 0, 0, 0, 0, 3 }, 1);            /* 3 is not a window value */
        check(s.render(5L) == null, "out-of-range window value rejected");

        MibrComfortState bad = new MibrComfortState(new File(dir, "missing/dir/comfort.vss").getPath());
        bad.windowStatus(new int[] { 0, 0, 0, 0, 0 }, 1);
        check(bad.publishIfDue(false, 10L) && bad.writeFailures() == 1, "unwritable target counts write_failures and does not throw");
        check(bad.counters().indexOf("write_failures=1\n") >= 0 && bad.events() == 1, "counters");

        File[] left = dir.listFiles();
        for (int i = 0; i < left.length; i++) left[i].delete();
        dir.delete();
        System.out.println("MIBR_COMFORT_STATE_HOST_PASS");
    }
}
