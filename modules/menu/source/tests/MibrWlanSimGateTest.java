package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

public final class MibrWlanSimGateTest {
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); }

    static void write(File f, String s) throws Exception {
        FileOutputStream o = new FileOutputStream(f);
        o.write(s.getBytes("US-ASCII"));
        o.close();
    }

    public static void main(String[] a) throws Exception {
        /* parser */
        check(MibrWlanSimGate.parse("MIBR_WIRELESS_WLANSIM/1\nrevision=1\nvalue=on\n"), "on");
        check(MibrWlanSimGate.parse("MIBR_WIRELESS_WLANSIM/1\nrevision=1\nvalue=on"), "on without final newline");
        check(MibrWlanSimGate.parse("MIBR_WIRELESS_WLANSIM/1\r\nrevision=1\r\nvalue=on\r\n"), "crlf");
        check(!MibrWlanSimGate.parse("MIBR_WIRELESS_WLANSIM/1\nrevision=1\nvalue=off\n"), "off");
        check(!MibrWlanSimGate.parse("MIBR_WIRELESS_WLANSIM/1\nrevision=1\nvalue=onx\n"), "onx");
        check(!MibrWlanSimGate.parse("MIBR_WIRELESS_WLANSIM/1\nrevision=1\nvalue=\n"), "empty value");
        check(!MibrWlanSimGate.parse("MIBR_WIRELESS_LTEOPEN/1\nrevision=1\nvalue=on\n"), "wrong magic");
        check(!MibrWlanSimGate.parse("MIBR_WIRELESS_WLANSIM/1\nvalue=on\nrevision=1\n"), "value not on line 3");
        check(!MibrWlanSimGate.parse("MIBR_WIRELESS_WLANSIM/1\nrevision=1\n"), "too short");
        check(!MibrWlanSimGate.parse("junk"), "junk");
        check(!MibrWlanSimGate.parse(""), "empty");
        check(!MibrWlanSimGate.parse(null), "null");

        /* end to end with a temp file and a fake clock */
        File dir = File.createTempFile("wlansimgate", "");
        dir.delete();
        dir.mkdirs();
        File sw = new File(dir, "wireless-wlansim.conf");
        File log = new File(dir, "log");
        MibrWlanSimGate.switchFile = sw.getPath();
        MibrWlanSimGate.logFile = log.getPath();
        MibrWlanSimGate.fakeNow = 1000000L;
        MibrWlanSimGate.reset();

        check(!MibrWlanSimGate.allowClientWithSim(), "missing file = stock");
        write(sw, "MIBR_WIRELESS_WLANSIM/1\nrevision=1\nvalue=on\n");
        sw.setLastModified(1000000000L);
        /* inside 1 s stat throttle: still cached false */
        MibrWlanSimGate.fakeNow += 500L;
        check(!MibrWlanSimGate.allowClientWithSim(), "cached inside stat window");
        /* after 1 s the changed file is noticed although < 30 s passed */
        MibrWlanSimGate.fakeNow += 600L;
        check(MibrWlanSimGate.allowClientWithSim(), "changed file picked up early");
        /* unchanged: stays true, no reread needed */
        MibrWlanSimGate.fakeNow += 5000L;
        check(MibrWlanSimGate.allowClientWithSim(), "stays on");
        /* switch off */
        write(sw, "MIBR_WIRELESS_WLANSIM/1\nrevision=2\nvalue=off\n");
        sw.setLastModified(2000000000L);
        MibrWlanSimGate.fakeNow += 1100L;
        check(!MibrWlanSimGate.allowClientWithSim(), "off picked up");
        /* same size + same mtime change is only seen after 30 s */
        write(sw, "MIBR_WIRELESS_WLANSIM/1\nrevision=33\nvalue=on\n");
        sw.setLastModified(2000000000L);
        MibrWlanSimGate.fakeNow += 2000L;
        check(!MibrWlanSimGate.allowClientWithSim(), "identical stat: cache holds");
        MibrWlanSimGate.fakeNow += 30000L;
        check(MibrWlanSimGate.allowClientWithSim(), "30 s recheck");
        /* damaged file */
        write(sw, "garbage");
        sw.setLastModified(3000000000L);
        MibrWlanSimGate.fakeNow += 1100L;
        check(!MibrWlanSimGate.allowClientWithSim(), "garbled = stock");
        /* oversized file */
        StringBuffer big = new StringBuffer("MIBR_WIRELESS_WLANSIM/1\nrevision=1\nvalue=on\n");
        for (int i = 0; i < 40; i++) big.append("xxxxxxxxxxxxxxxxxxxx\n");
        write(sw, big.toString());
        sw.setLastModified(4000000000L);
        MibrWlanSimGate.fakeNow += 1100L;
        check(!MibrWlanSimGate.allowClientWithSim(), "oversized = stock");
        /* deleted */
        write(sw, "MIBR_WIRELESS_WLANSIM/1\nrevision=5\nvalue=on\n");
        sw.setLastModified(5000000000L);
        MibrWlanSimGate.fakeNow += 1100L;
        check(MibrWlanSimGate.allowClientWithSim(), "on again");
        sw.delete();
        MibrWlanSimGate.fakeNow += 1100L;
        check(!MibrWlanSimGate.allowClientWithSim(), "deleted = stock");
        /* unreadable path (directory) */
        MibrWlanSimGate.switchFile = dir.getPath();
        MibrWlanSimGate.reset();
        check(!MibrWlanSimGate.allowClientWithSim(), "directory = stock");

        /* the log holds state changes only: on, off ... never one line per call */
        long lines = 0;
        java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(log));
        while (r.readLine() != null) lines++;
        r.close();
        check(lines <= 12 && lines >= 4, "log lines " + lines);
        System.out.println("MIBR_WLANSIM_GATE_HOST_PASS");
    }
}
