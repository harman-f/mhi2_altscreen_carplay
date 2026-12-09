package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

public final class MibrPopupGateTest {
    static void check(boolean b, String m) { if (!b) throw new RuntimeException("FAIL: " + m); }

    static void write(File f, String s) throws Exception {
        FileOutputStream o = new FileOutputStream(f);
        o.write(s.getBytes("US-ASCII"));
        o.close();
    }

    static String conf(String magic, int rev, String v) { return magic + "\nrevision=" + rev + "\nvalue=" + v + "\n"; }

    public static void main(String[] a) throws Exception {
        final int I = MibrPopupGate.INTERNET, S1 = MibrPopupGate.SIM_INSERTED, S2 = MibrPopupGate.SIM_DATAONLY, S3 = MibrPopupGate.SIM_SAP;
        /* parser: every key, every value */
        check(MibrPopupGate.parse(I, conf("MIBR_POPUP_INTERNET/1", 1, "ask")) == 0, "ask");
        check(MibrPopupGate.parse(I, conf("MIBR_POPUP_INTERNET/1", 1, "allow")) == 1, "allow");
        check(MibrPopupGate.parse(I, conf("MIBR_POPUP_INTERNET/1", 1, "deny")) == 2, "deny");
        check(MibrPopupGate.parse(I, conf("MIBR_POPUP_INTERNET/1", 1, "hide")) == 0, "hide is not an internet value");
        check(MibrPopupGate.parse(I, conf("MIBR_POPUP_INTERNET/1", 1, "ALLOW")) == 0, "case sensitive");
        check(MibrPopupGate.parse(I, conf("MIBR_POPUP_INTERNET/1", 1, "allowx")) == 0, "allowx");
        check(MibrPopupGate.parse(I, conf("MIBR_POPUP_INTERNET/1", 1, "")) == 0, "empty value");
        check(MibrPopupGate.parse(I, "MIBR_POPUP_INTERNET/1\r\nrevision=1\r\nvalue=deny\r\n") == 2, "crlf");
        check(MibrPopupGate.parse(I, "MIBR_POPUP_INTERNET/1\nrevision=1\nvalue=deny") == 2, "no final newline");
        check(MibrPopupGate.parse(I, conf("MIBR_POPUP_SIM_SAP/1", 1, "deny")) == 0, "foreign magic");
        check(MibrPopupGate.parse(I, "MIBR_POPUP_INTERNET/1\nvalue=deny\nrevision=1\n") == 0, "value not on line 3");
        check(MibrPopupGate.parse(I, "MIBR_POPUP_INTERNET/1\nrevision=1\n") == 0, "too short");
        check(MibrPopupGate.parse(I, "junk") == 0 && MibrPopupGate.parse(I, "") == 0 && MibrPopupGate.parse(I, null) == 0, "junk/empty/null");
        String[] magic = {"MIBR_POPUP_INTERNET/1", "MIBR_POPUP_SIM_INSERTED/1", "MIBR_POPUP_SIM_DATAONLY/1", "MIBR_POPUP_SIM_SAP/1"};
        for (int s = 1; s <= 3; s++) {
            check(MibrPopupGate.parse(s, conf(magic[s], 1, "show")) == 0, "show " + s);
            check(MibrPopupGate.parse(s, conf(magic[s], 1, "hide")) == 1, "hide " + s);
            check(MibrPopupGate.parse(s, conf(magic[s], 1, "allow")) == 0, "allow is no popup value " + s);
            check(MibrPopupGate.parse(s, conf(magic[(s % 3) + 1], 1, "hide")) == 0, "wrong magic " + s);
        }
        /* the event ids are the verified ones and nothing else is ever dropped */
        check(MibrPopupGate.EV_SIM_INSERTED == 576 && MibrPopupGate.EV_SIM_DATAONLY == -461171456 && MibrPopupGate.EV_SIM_SAP == -427617024, "ids");

        File dir = File.createTempFile("popupgate", "");
        dir.delete();
        dir.mkdirs();
        File log = new File(dir, "log");
        MibrPopupGate.dir = dir.getPath() + File.separator;
        MibrPopupGate.logFile = log.getPath();
        MibrPopupGate.fakeNow = 1000000L;
        MibrPopupGate.reset();

        /* nothing there = stock */
        check(MibrPopupGate.internetMode() == 0, "missing internet file = ask");
        check(!MibrPopupGate.dropEvent(576) && !MibrPopupGate.dropEvent(-461171456) && !MibrPopupGate.dropEvent(-427617024), "missing files = no drop");
        check(!MibrPopupGate.dropEvent(15) && !MibrPopupGate.dropEvent(0) && !MibrPopupGate.dropEvent(1410020), "other ids never dropped");

        /* each key on its own; the others stay stock */
        File fi = new File(dir, "popup-internet.conf");
        File f1 = new File(dir, "popup-sim-inserted.conf");
        File f2 = new File(dir, "popup-sim-dataonly.conf");
        File f3 = new File(dir, "popup-sim-sap.conf");
        write(fi, conf(magic[0], 1, "allow"));
        write(f1, conf(magic[1], 1, "hide"));
        fi.setLastModified(1000000000L);
        f1.setLastModified(1000000000L);
        MibrPopupGate.fakeNow += 500L;
        check(MibrPopupGate.internetMode() == 0, "cached inside the 1 s stat window");
        MibrPopupGate.fakeNow += 600L;
        check(MibrPopupGate.internetMode() == 1, "allow picked up early");
        check(MibrPopupGate.dropEvent(576), "sim_inserted hide drops 576");
        check(!MibrPopupGate.dropEvent(-461171456), "dataonly stays (no file)");
        check(!MibrPopupGate.dropEvent(-427617024), "sap stays (no file)");
        write(f2, conf(magic[2], 1, "hide"));
        write(f3, conf(magic[3], 1, "hide"));
        MibrPopupGate.fakeNow += 1100L;
        check(MibrPopupGate.dropEvent(-461171456) && MibrPopupGate.dropEvent(-427617024) && MibrPopupGate.dropEvent(576), "all three drop");
        /* deny */
        write(fi, conf(magic[0], 2, "deny"));
        fi.setLastModified(2000000000L);
        MibrPopupGate.fakeNow += 1100L;
        check(MibrPopupGate.internetMode() == 2, "deny picked up");
        /* back to the defaults */
        write(fi, conf(magic[0], 3, "ask"));
        write(f1, conf(magic[1], 2, "show"));
        fi.setLastModified(3000000000L);
        f1.setLastModified(3000000000L);
        MibrPopupGate.fakeNow += 1100L;
        check(MibrPopupGate.internetMode() == 0 && !MibrPopupGate.dropEvent(576), "back to stock");
        /* file removed = stock after the stat check */
        fi.delete();
        MibrPopupGate.fakeNow += 1100L;
        write(fi, conf(magic[0], 4, "allow"));
        fi.setLastModified(4000000000L);
        MibrPopupGate.fakeNow += 1100L;
        check(MibrPopupGate.internetMode() == 1, "re-created file");
        fi.delete();
        MibrPopupGate.fakeNow += 1100L;
        check(MibrPopupGate.internetMode() == 0, "deleted file = ask again");
        /* damaged and oversized files = stock */
        write(fi, "garbage garbage");
        fi.setLastModified(5000000000L);
        MibrPopupGate.fakeNow += 1100L;
        check(MibrPopupGate.internetMode() == 0, "damaged = ask");
        StringBuffer big = new StringBuffer(conf(magic[0], 5, "deny"));
        while (big.length() < 300) big.append("# padding padding padding\n");
        write(fi, big.toString());
        fi.setLastModified(6000000000L);
        MibrPopupGate.fakeNow += 1100L;
        check(MibrPopupGate.internetMode() == 0, "oversized (> 256 bytes) = ask");
        /* same size + same mtime change is only seen after 30 s */
        write(fi, conf(magic[0], 10, "deny"));
        fi.setLastModified(7000000000L);
        MibrPopupGate.fakeNow += 1100L;
        check(MibrPopupGate.internetMode() == 2, "deny");
        write(fi, conf(magic[0], 7, "allow"));
        fi.setLastModified(7000000000L);
        MibrPopupGate.fakeNow += 2000L;
        check(MibrPopupGate.internetMode() == 2, "same size+mtime: still cached");
        MibrPopupGate.fakeNow += 30000L;
        check(MibrPopupGate.internetMode() == 1, "re-read after 30 s");
        /* unreadable directory = stock, no exception */
        MibrPopupGate.dir = "/nonexistent-dir-xyz/";
        MibrPopupGate.reset();
        check(MibrPopupGate.internetMode() == 0 && !MibrPopupGate.dropEvent(576), "unreadable = stock");
        /* clock going backwards does not wedge the cache */
        MibrPopupGate.dir = dir.getPath() + File.separator;
        MibrPopupGate.reset();
        write(fi, conf(magic[0], 8, "deny"));
        fi.setLastModified(8000000000L);
        MibrPopupGate.fakeNow = 5000000L;
        check(MibrPopupGate.internetMode() == 2, "after reset");
        MibrPopupGate.fakeNow = 10L;
        check(MibrPopupGate.internetMode() == 2, "clock back");

        /* log is capped and only state changes + rate limited answers are written */
        check(log.exists() && log.length() > 0L && log.length() < MibrPopupGate.LOG_MAX + 200L, "log exists and is bounded");
        MibrPopupGate.logFile = new File(dir, "nodir/x/log").getPath();
        MibrPopupGate.reset();
        check(MibrPopupGate.internetMode() == 2 || MibrPopupGate.internetMode() == 0, "unwritable log does not throw");
        System.out.println("MibrPopupGateTest PASS");
    }
}
