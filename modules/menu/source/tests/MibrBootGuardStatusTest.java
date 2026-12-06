package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

public final class MibrBootGuardStatusTest {
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); }
    static void write(File dir, String name, String text) throws Exception {
        FileOutputStream out = new FileOutputStream(new File(dir, name));
        out.write(text.getBytes("US-ASCII"));
        out.close();
    }
    public static void main(String[] a) throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "mibr-guard-test-" + System.currentTimeMillis());
        check(dir.mkdirs(), "temp dir");
        MibrBootGuardStatus.dir = dir.getPath();
        MibrI18n.forced = "de_DE";
        String s = MibrBootGuardStatus.statusLine();
        check("Notschalter: aus (Fehlstarts 0/6)".equals(s), s);
        write(dir, "boot-count", "4\n");
        s = MibrBootGuardStatus.statusLine();
        check("Notschalter: aus (Fehlstarts 4/6)".equals(s), s);
        write(dir, "boot-count", "x9\n");
        check("Notschalter: aus (Fehlstarts 0/6)".equals(MibrBootGuardStatus.statusLine()), "malformed counter is 0");
        write(dir, "disabled", "auto: 6 boots without a confirmed HMI start\n");
        s = MibrBootGuardStatus.statusLine();
        check("Notschalter: AUSGELÖST (automatisch) – Probestart läuft".equals(s), s);
        write(dir, "last-trip", "auto: 6 boots without a confirmed HMI start\n");
        s = MibrBootGuardStatus.statusLine();
        check(s.endsWith("; zuletzt ausgelöst, selbst geheilt"), s);
        write(dir, "disabled", "manual\n");
        new File(dir, "last-trip").delete();
        s = MibrBootGuardStatus.statusLine();
        check("Notschalter: AUSGELÖST (manuell)".equals(s), s);
        // A file over 512 bytes is not read; the kill switch still counts as set (manual).
        StringBuffer big = new StringBuffer();
        for (int i = 0; i < 600; i++) big.append('a');
        write(dir, "disabled", big.toString());
        check(MibrBootGuardStatus.statusLine().endsWith("(manuell)"), "oversized switch file");
        MibrI18n.forced = "en_GB";
        s = MibrBootGuardStatus.statusLine();
        check("Kill switch: TRIPPED (manual)".equals(s), s);
        // A directory in place of the switch file must not throw.
        new File(dir, "disabled").delete();
        check(new File(dir, "disabled").mkdir(), "dir as switch");
        check(MibrBootGuardStatus.statusLine().startsWith("Kill switch: "), "no throw");
        // A missing state directory is the normal "off" state, never an exception.
        MibrBootGuardStatus.dir = new File(dir, "nope").getPath();
        check("Kill switch: off (failed starts 0/6)".equals(MibrBootGuardStatus.statusLine()), MibrBootGuardStatus.statusLine());
        check("Reset kill switch".equals(MibrBootGuardStatus.resetRowLabel()), "action label");
        MibrBootGuardStatus.message("reset");
        check("Reset kill switch: reset".equals(MibrBootGuardStatus.resetRowLabel()), "action label with outcome");
        MibrBootGuardStatus.message(null);
        MibrI18n.forced = "de_DE";
        check("Notschalter zurücksetzen".equals(MibrBootGuardStatus.resetRowLabel()), "german action label");
        System.out.println("MibrBootGuardStatusTest OK");
    }
}
