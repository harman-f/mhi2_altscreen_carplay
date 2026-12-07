package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

public final class MibrFuelPopupGateTest {
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); }

    static void write(File f, String s) throws Exception {
        FileOutputStream o = new FileOutputStream(f);
        o.write(s.getBytes("US-ASCII"));
        o.close();
    }

    public static void main(String[] a) throws Exception {
        /* all 32 combinations: true only for 1,1,1,1 and the fuel bit */
        int hits = 0;
        for (int i = 0; i < 32; i++) {
            boolean v = (i & 1) != 0, s = (i & 2) != 0, n = (i & 4) != 0, f = (i & 8) != 0;
            int want = (i & 16) != 0 ? 0x04 : 0x00;
            boolean exp = v && s && n && f && want == 0x04;
            check(MibrFuelPopupGate.decide(v, s, n, f, want) == exp, "combo " + i);
            if (exp) hits++;
        }
        check(hits == 1, "one hit");
        check(!MibrFuelPopupGate.decide(true, true, true, true, 0x03), "mask without 0x04");
        check(MibrFuelPopupGate.decide(true, true, true, true, 0xFF), "mask with 0x04 among others");

        /* parsing */
        check(MibrFuelPopupGate.parseWant("want=5 conn=1 mono_ms=1234\n") == 5, "good");
        check(MibrFuelPopupGate.parseWant("want=0x4 conn=1 mono_ms=1\n") == -1, "0x prefix is garbled");
        check(MibrFuelPopupGate.parseWant("want=1F conn=0 mono_ms=99") == 0x1F, "hex upper");
        check(MibrFuelPopupGate.parseWant("want=zz conn=1 mono_ms=1") == -1, "non hex");
        check(MibrFuelPopupGate.parseWant("want= conn=1 mono_ms=1") == -1, "empty want");
        check(MibrFuelPopupGate.parseWant("want=4 conn=x mono_ms=1") == -1, "bad conn");
        check(MibrFuelPopupGate.parseWant("want=4 conn=1") == -1, "missing field");
        check(MibrFuelPopupGate.parseWant("conn=1 want=4 mono_ms=1") == -1, "order");
        check(MibrFuelPopupGate.parseWant("") == -1 && MibrFuelPopupGate.parseWant(null) == -1, "empty/null");
        check(MibrFuelPopupGate.parseWant("want=4 conn=1 mono_ms=1\nwant=4 conn=1 mono_ms=1\n") == -1, "two lines");

        /* freshness rule */
        check(MibrFuelPopupGate.isFresh(10000L, 10000L), "same time");
        check(MibrFuelPopupGate.isFresh(8000L, 10000L), "inside tolerance");
        check(!MibrFuelPopupGate.isFresh(7999L, 10000L), "stale");
        check(!MibrFuelPopupGate.isFresh(0L, 10000L), "no mtime");
        check(!MibrFuelPopupGate.isFresh(10000L, 0L), "no session");

        /* end to end with temp files */
        File dir = File.createTempFile("fuelgate", "");
        dir.delete();
        dir.mkdirs();
        File sub = new File(dir, "sub"), sw = new File(dir, "vd.conf");
        MibrFuelPopupGate.subFile = sub.getPath();
        MibrFuelPopupGate.logFile = new File(dir, "log").getPath();
        MibrFuelPopupGate.vdataSwitch = new MibrDurableSwitch(sw.getPath(), "MIBR_VEHICLE_DATA/1", "VEHICLE_DATA", "vehicle_data",
            new String[] { "off", "on" }, "on");
        String good = "want=4 conn=1 mono_ms=100\n";

        check(!MibrFuelPopupGate.suppress(), "no session");
        MibrFuelPopupGate.session(true);
        check(!MibrFuelPopupGate.suppress(), "nav owner unknown");
        MibrFuelPopupGate.navOwner(true);
        check(!MibrFuelPopupGate.suppress(), "sub file missing");
        write(sub, "garbage");
        check(!MibrFuelPopupGate.suppress(), "sub file garbled");
        write(sub, good);
        check(MibrFuelPopupGate.suppress(), "all true, switch file missing = on");
        write(sub, "want=3 conn=1 mono_ms=100\n");
        check(!MibrFuelPopupGate.suppress(), "fuel bit not wanted");
        write(sub, good);
        check(MibrFuelPopupGate.suppress(), "again");

        /* stale: file older than the session */
        sub.setLastModified(System.currentTimeMillis() - 60000L);
        check(!MibrFuelPopupGate.suppress(), "stale sub file");
        sub.setLastModified(System.currentTimeMillis());
        check(MibrFuelPopupGate.suppress(), "fresh sub file");

        /* switch file */
        write(sw, "MIBR_VEHICLE_DATA/1\nrevision=1\nvalue=off\n");
        sw.setLastModified(System.currentTimeMillis() - 10000L);
        check(!MibrFuelPopupGate.suppress(), "switch off");
        write(sw, "MIBR_VEHICLE_DATA/1\nrevision=2\nvalue=on\n");
        sw.setLastModified(System.currentTimeMillis() - 20000L);
        check(MibrFuelPopupGate.suppress(), "switch on");
        write(sw, "junk");
        sw.setLastModified(System.currentTimeMillis() - 30000L);
        check(MibrFuelPopupGate.suppress(), "damaged switch file = default on");
        sw.delete();

        /* session change resets nav owner; a new session needs a file written after its start */
        MibrFuelPopupGate.session(true);
        check(!MibrFuelPopupGate.suppress(), "session reset clears nav owner");
        MibrFuelPopupGate.navOwner(true);
        sub.setLastModified(System.currentTimeMillis() - 60000L);
        check(!MibrFuelPopupGate.suppress(), "old file in new session");
        write(sub, good);
        check(MibrFuelPopupGate.suppress(), "rewritten in new session");
        MibrFuelPopupGate.navOwner(false);
        check(!MibrFuelPopupGate.suppress(), "nav owner other");
        MibrFuelPopupGate.navOwner(true);
        MibrFuelPopupGate.session(false);
        check(!MibrFuelPopupGate.suppress(), "session over");

        MibrFuelPopupGate.start();
        MibrFuelPopupGate.start();
        System.out.println("MIBR_FUEL_POPUP_GATE_HOST_PASS");
    }
}
