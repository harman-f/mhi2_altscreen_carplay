package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

public final class MibrPhoneBatteryTest {
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); }

    static void write(File f, String s) throws Exception {
        FileOutputStream o = new FileOutputStream(f);
        o.write(s.getBytes("US-ASCII"));
        o.close();
    }

    static String snap(String hb, String batt) {
        return "MIBR_RGI/1\nseq=1\nhb=" + hb + "\nreceiving=1\nroute_state=0\n" + batt + "end=1\n";
    }

    static String batt(int level, int chg) {
        return (level < 0 ? "" : "batt_level=" + level + "\n") + (chg < 0 ? "" : "batt_chg=" + chg + "\n");
    }

    public static void main(String[] a) throws Exception {
        /* pure mapping */
        int[][] map = { { -5, 19 }, { 0, 19 }, { 19, 19 }, { 20, 39 }, { 39, 39 }, { 40, 59 }, { 59, 59 },
            { 60, 79 }, { 79, 79 }, { 80, 100 }, { 100, 100 }, { 150, 100 }, { 65535, 100 } };
        for (int i = 0; i < map.length; i++) check(MibrPhoneBattery.bucket(map[i][0]) == map[i][1], "bucket " + map[i][0]);
        check(MibrPhoneBattery.isCritical(0, 0) && MibrPhoneBattery.isCritical(19, 0), "critical below 20");
        check(MibrPhoneBattery.isCritical(10, -1), "unknown charging state counts as not charging");
        check(!MibrPhoneBattery.isCritical(20, 0), "20 not critical");
        check(!MibrPhoneBattery.isCritical(10, 1) && !MibrPhoneBattery.isCritical(10, 2), "charging or charged");
        check(!MibrPhoneBattery.isCritical(-1, 0), "unknown level");

        File dir = File.createTempFile("phonebatt", "");
        dir.delete();
        dir.mkdirs();
        File snapF = new File(dir, "guidance"), sw = new File(dir, "vd.conf"), log = new File(dir, "log");
        MibrPhoneBattery.guidanceFile = snapF.getPath();
        MibrPhoneBattery.logFile = log.getPath();
        MibrPhoneBattery.vdataSwitch = new MibrDurableSwitch(sw.getPath(), "MIBR_VEHICLE_DATA/1", "VEHICLE_DATA", "vehicle_data",
            new String[] { "off", "on" }, "on");
        MibrPhoneBattery.fakeNow = 1000000L;

        check(MibrPhoneBattery.enabled(), "switch default on");
        check(MibrPhoneBattery.bapLevel() == 254 && !MibrPhoneBattery.critical(), "no snapshot");
        write(snapF, "garbage");
        check(MibrPhoneBattery.bapLevel() == 254, "garbled");
        write(snapF, snap("1", ""));
        check(MibrPhoneBattery.bapLevel() == 254 && !MibrPhoneBattery.critical(), "level unknown");
        write(snapF, snap("2", batt(0, 0)));
        check(MibrPhoneBattery.bapLevel() == 19 && MibrPhoneBattery.critical(), "0 percent");
        write(snapF, snap("3", batt(19, 0)));
        check(MibrPhoneBattery.bapLevel() == 19 && MibrPhoneBattery.critical(), "19 percent");
        write(snapF, snap("4", batt(19, 1)));
        check(MibrPhoneBattery.bapLevel() == 19 && !MibrPhoneBattery.critical(), "19 percent charging");
        write(snapF, snap("5", batt(20, 0)));
        check(MibrPhoneBattery.bapLevel() == 39 && !MibrPhoneBattery.critical(), "20 percent");
        write(snapF, snap("6", batt(100, 2)));
        check(MibrPhoneBattery.bapLevel() == 100, "100 percent");
        write(snapF, snap("7", batt(150, -1)));
        check(MibrPhoneBattery.bapLevel() == 100, "150 clamped");
        write(snapF, snap("8", batt(55, -1)));
        check(MibrPhoneBattery.bapLevel() == 59, "55 percent, no guidance needed");

        /* stale heartbeat */
        MibrPhoneBattery.fakeNow += 5000L;
        check(MibrPhoneBattery.bapLevel() == 59, "same heartbeat, inside 5 s");
        MibrPhoneBattery.fakeNow += 1L;
        check(MibrPhoneBattery.bapLevel() == 254 && !MibrPhoneBattery.critical(), "stale");
        write(snapF, snap("9", batt(55, -1)));
        check(MibrPhoneBattery.bapLevel() == 59, "heartbeat changed again");

        /* switch */
        write(sw, "MIBR_VEHICLE_DATA/1\nrevision=1\nvalue=off\n");
        sw.setLastModified(System.currentTimeMillis() - 10000L);
        check(!MibrPhoneBattery.enabled() && MibrPhoneBattery.bapLevel() == 254 && !MibrPhoneBattery.critical(), "switch off");
        write(sw, "MIBR_VEHICLE_DATA/1\nrevision=2\nvalue=on\n");
        sw.setLastModified(System.currentTimeMillis() - 20000L);
        check(MibrPhoneBattery.enabled() && MibrPhoneBattery.bapLevel() == 59, "switch on");

        check(log.length() > 0L && log.length() < 4096L, "log written, changes only");
        sw.delete();
        snapF.delete();
        System.out.println("MIBR_PHONE_BATTERY_HOST_PASS");
    }
}
