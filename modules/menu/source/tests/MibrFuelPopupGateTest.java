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

    static String snap(String hb, int routeState, String vs) {
        return "MIBR_RGI/1\nseq=1\nhb=" + hb + "\nreceiving=1\nroute_state=" + routeState + "\n"
            + (vs == null ? "" : "vs_want=" + vs + "\n") + "end=1\n";
    }

    public static void main(String[] a) throws Exception {
        /* all 16 combinations: true only for 1,1,1 and the fuel bit */
        int hits = 0;
        for (int i = 0; i < 16; i++) {
            boolean v = (i & 1) != 0, f = (i & 2) != 0, g = (i & 4) != 0;
            int want = (i & 8) != 0 ? 0x04 : 0x00;
            boolean exp = v && f && g && want == 0x04;
            check(MibrFuelPopupGate.decide(v, f, g, want) == exp, "combo " + i);
            if (exp) hits++;
        }
        check(hits == 1, "one hit");
        check(!MibrFuelPopupGate.decide(true, true, true, 0x03), "mask without 0x04");
        check(MibrFuelPopupGate.decide(true, true, true, 0xFF), "mask with 0x04 among others");

        /* snapshot parsing */
        MibrRgiGuidance g = MibrRgiGuidance.parse(snap("1", 1, "5"));
        check(g != null && g.vehicleStatusWant == 5 && g.guiding(), "vs_want 5");
        g = MibrRgiGuidance.parse(snap("1", 1, null));
        check(g != null && g.vehicleStatusWant == 0, "vs_want absent");
        g = MibrRgiGuidance.parse(snap("1", 1, "0"));
        check(g != null && g.vehicleStatusWant == 0, "vs_want 0");
        g = MibrRgiGuidance.parse(snap("1", 1, "zz"));
        check(g != null && g.vehicleStatusWant == 0, "vs_want garbled = 0");
        g = MibrRgiGuidance.parse(snap("1", 1, "1F"));
        check(g != null && g.vehicleStatusWant == 0x1F, "vs_want hex upper");
        g = MibrRgiGuidance.parse(snap("1", 1, "7").replace("end=1", "batt_level=15\nbatt_chg=1\nend=1"));
        check(g != null && g.vehicleStatusWant == 7 && g.battLevel == 15 && g.battChg == 1, "batt parsed");
        g = MibrRgiGuidance.parse(snap("1", 1, "4"));
        check(g != null && g.battLevel == -1 && g.battChg == -1, "batt absent = -1");
        check(MibrRgiGuidance.parse("MIBR_RGI/1\nvs_want=4\nroute_state=1\n") == null, "incomplete");
        check(!MibrRgiGuidance.parse(snap("1", 0, "4")).guiding(), "no route");
        check(!MibrRgiGuidance.parse(snap("1", 3, "4")).guiding(), "loading");

        /* end to end with temp files and a fake clock */
        File dir = File.createTempFile("fuelgate", "");
        dir.delete();
        dir.mkdirs();
        File snapF = new File(dir, "guidance"), sw = new File(dir, "vd.conf");
        MibrFuelPopupGate.guidanceFile = snapF.getPath();
        MibrFuelPopupGate.logFile = new File(dir, "log").getPath();
        MibrFuelPopupGate.vdataSwitch = new MibrDurableSwitch(sw.getPath(), "MIBR_VEHICLE_DATA/1", "VEHICLE_DATA", "vehicle_data",
            new String[] { "off", "on" }, "on");
        MibrFuelPopupGate.fakeNow = 1000000L;

        check(!MibrFuelPopupGate.suppress(), "no snapshot");
        write(snapF, "garbage");
        check(!MibrFuelPopupGate.suppress(), "garbled snapshot");
        write(snapF, "MIBR_RGI/1\nseq=1\nhb=1\nroute_state=1\nvs_want=4\n");
        check(!MibrFuelPopupGate.suppress(), "no end marker");
        write(snapF, snap("1", 1, "4"));
        check(MibrFuelPopupGate.suppress(), "all true, switch file missing = on");
        write(snapF, snap("2", 1, "3"));
        check(!MibrFuelPopupGate.suppress(), "fuel bit not subscribed");
        write(snapF, snap("3", 1, null));
        check(!MibrFuelPopupGate.suppress(), "vs_want absent");
        write(snapF, snap("4", 0, "4"));
        check(!MibrFuelPopupGate.suppress(), "phone does not guide");
        write(snapF, snap("5", 5, "4"));
        check(MibrFuelPopupGate.suppress(), "rerouting guides");

        /* stale heartbeat */
        MibrFuelPopupGate.fakeNow += 5000L;
        check(MibrFuelPopupGate.suppress(), "same heartbeat, still inside 5 s");
        MibrFuelPopupGate.fakeNow += 1L;
        check(!MibrFuelPopupGate.suppress(), "heartbeat unchanged > 5 s");
        write(snapF, snap("6", 5, "4"));
        check(MibrFuelPopupGate.suppress(), "heartbeat changed again");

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
        snapF.delete();
        check(!MibrFuelPopupGate.suppress(), "snapshot removed");

        System.out.println("MIBR_FUEL_POPUP_GATE_HOST_PASS");
    }
}
