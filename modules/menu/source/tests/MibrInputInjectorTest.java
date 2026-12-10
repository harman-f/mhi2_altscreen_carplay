package de.mibr.hmi;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.util.Vector;

/** Host test of the input injector: parser, deny list, CONFIRM window, rate limit, coordinates, dry run with a fake sink, and a socket round trip. No OEM classes. */
public final class MibrInputInjectorTest {
    private static void check(boolean c, String name) { if (!c) throw new AssertionError(name); }
    private static void eq(String got, String want, String name) {
        if (!want.equals(got)) throw new AssertionError(name + ": got [" + got + "] want [" + want + "]");
    }

    /** Records every call as text. */
    static final class Fake implements MibrInputCore.Sink {
        final Vector calls = new Vector();
        boolean ready = true;
        boolean fail;
        public String name() { return "fake"; }
        public boolean ready() { return ready; }
        public void gesture(int g, int x, int y, int p1, int t) throws Exception {
            if (fail) throw new Exception("boom");
            calls.addElement("G" + g + " " + x + " " + y + " " + p1);
        }
        public void key(int kbd, int k, int st, int t) throws Exception {
            if (fail) throw new Exception("boom");
            calls.addElement("K" + kbd + " " + k + " " + st);
        }
        public void encoder(int kbd, int id, int d) throws Exception {
            if (fail) throw new Exception("boom");
            calls.addElement("E" + kbd + " " + id + " " + d);
        }
        String last() { return calls.isEmpty() ? "-" : (String) calls.lastElement(); }
    }

    private static MibrInputCore core(Fake f) { return new MibrInputCore(f, 2.0f, 2.0f); }

    public static void main(String[] args) throws Exception {
        parser();
        coordinates();
        touch();
        keys();
        confirm();
        encoders();
        rateLimit();
        watchdog();
        dryRun();
        lines();
        log();
        socket();
        System.out.println("MibrInputInjectorTest OK");
    }

    static void parser() {
        check(MibrInputCore.parseInt("+1", -8, 8) == 1, "plus sign");
        check(MibrInputCore.parseInt("-1", -8, 8) == -1, "minus sign");
        check(MibrInputCore.parseInt("0640", 0, 9999) == 640, "leading zero");
        String[] bad = { "", "+", "-", "1x", "0x10", " 1", "1.5", "99999999", "\u0663" };
        for (int i = 0; i < bad.length; i++) {
            boolean thrown = false;
            try { MibrInputCore.parseInt(bad[i], -100000, 100000); } catch (NumberFormatException e) { thrown = true; }
            check(thrown, "rejected: [" + bad[i] + "]");
        }
        boolean range = false;
        try { MibrInputCore.parseInt("9", 0, 8); } catch (NumberFormatException e) { range = "range".equals(e.getMessage()); }
        check(range, "range message");
        check(MibrInputCore.parseClamped("5000", 0, 1279) == 1279 && MibrInputCore.parseClamped("-7", 0, 1279) == 0, "clamp");
        check(MibrInputCore.tokens("  KEY\t13  88 1 ").length == 4, "tokens");
        Fake f = new Fake();
        MibrInputCore c = core(f);
        eq(c.execute("", 1000), "ERR empty", "empty");
        eq(c.execute("   ", 1000), "ERR empty", "blank");
        eq(c.execute("FOO 1", 1000), "ERR unknown_command", "unknown");
        eq(c.execute("ping", 1000), "OK PONG", "ping, case-insensitive");
        check(c.execute("QUIT", 1000) == null, "quit ends the session");
        eq(c.execute("HELLO", 1000), "OK MIBR-INPUT 1 1280x640 fake", "hello");
        eq(c.execute("TOUCH 1 2", 1000), "ERR usage", "touch usage");
        eq(c.execute("TOUCH a 2 press", 1000), "ERR number", "touch number");
        eq(c.execute("TOUCH 1 2 poke", 1000), "ERR phase", "touch phase");
        eq(c.execute("KEY 13 88", 1000), "ERR usage", "key usage");
        eq(c.execute("KEY 13 116 2", 1000), "ERR range", "key state range");
        eq(c.execute("KEY 0 116 1", 1000), "ERR range", "kbd range");
        eq(c.execute("KEY 13 119 1", 1000), "ERR range", "key range");
        check(f.calls.isEmpty(), "nothing injected on bad input");
    }

    static void coordinates() {
        check(MibrInputCore.toPanel(1279, 1280, 2.0f) == 639, "right edge");
        check(MibrInputCore.toPanel(0, 1280, 2.0f) == 0, "origin");
        check(MibrInputCore.toPanel(641, 1280, 2.0f) == 320, "odd pixel rounds down");
        check(MibrInputCore.toPanel(5000, 640, 2.0f) == 319, "clamp high");
        check(MibrInputCore.toPanel(-5, 640, 2.0f) == 0, "clamp low");
        check(MibrInputCore.toPanel(100, 640, 1.0f) == 100, "scale 1.0 keeps pixels");
        check(MibrInputInjector.scale("mibr.test.no.such.property") == 1.0f, "missing property is 1.0 like the stock handler");
        System.setProperty("mibr.test.scale", "2.0");
        check(MibrInputInjector.scale("mibr.test.scale") == 2.0f, "property read");
        System.setProperty("mibr.test.scale", "junk");
        check(MibrInputInjector.scale("mibr.test.scale") == 1.0f, "broken property");
        Fake f = new Fake();
        MibrInputCore c = core(f);
        eq(c.execute("TOUCH 5000 -3 press", 1000), "OK", "clamped press");
        eq(f.last(), "G4 639 0 1", "clamped to the last pixel, halved");
    }

    static void touch() {
        Fake f = new Fake();
        MibrInputCore c = core(f);
        eq(c.execute("TOUCH 640 330 move", 0), "ERR not_pressed", "move without press");
        eq(c.execute("TOUCH 640 330 release", 0), "ERR not_pressed", "release without press");
        eq(c.execute("TOUCH 640 330 press", 10), "OK", "press");
        eq(f.last(), "G4 320 165 1", "press gesture 4, halved");
        eq(c.execute("TOUCH 642 331 release", 20), "OK", "release");
        check(f.calls.size() == 3 && "G1 321 165 1".equals(f.calls.elementAt(1)) && "G3 321 165 1".equals(f.calls.elementAt(2)), "tap then release for a still finger");
        check(!c.touchDown(), "up");
        f.calls.removeAllElements();
        c.execute("TOUCH 100 100 press", 30);
        eq(c.execute("TOUCH 200 100 move", 40), "OK", "drag");
        eq(f.last(), "G5 100 50 1", "drag gesture 5");
        c.execute("TOUCH 300 100 release", 50);
        check("G3 150 50 1".equals(f.last()) && f.calls.size() == 3, "moved finger: release only, no tap");
        f.calls.removeAllElements();
        c.execute("TOUCH 10 10 press", 60);
        c.execute("TOUCH 20 20 press", 70);
        check(f.calls.size() == 4 && "G3 5 5 1".equals(f.calls.elementAt(2)) && "G4 10 10 1".equals(f.calls.elementAt(3)), "press while down closes the old touch first");
        f.fail = true;
        f.calls.removeAllElements();
        eq(c.execute("TOUCH 30 30 release", 80), "ERR inject_Exception", "sink failure reported");
        check(!c.touchDown(), "never stuck down after a sink failure");
        f.fail = false;
        f.ready = false;
        eq(c.execute("TOUCH 1 1 press", 90), "ERR no_dispatcher", "dispatcher missing");
        check(!c.touchDown(), "not down when nothing was sent");
    }

    static void keys() {
        Fake f = new Fake();
        MibrInputCore c = core(f);
        int[] denied = { 69, 70, 32 };
        for (int i = 0; i < denied.length; i++) {
            for (int kbd = 1; kbd <= 17; kbd += 4) {
                eq(c.execute("KEY " + kbd + " " + denied[i] + " 1", 1000 + i), "ERR denied", "denied press " + denied[i]);
                eq(c.execute("KEY " + kbd + " " + denied[i] + " 0", 1000 + i), "ERR denied", "denied release " + denied[i]);
            }
        }
        c.execute("CONFIRM", 1000);
        eq(c.execute("KEY 13 69 1", 1001), "ERR denied", "confirm never lifts the deny list");
        check(f.calls.isEmpty(), "deny list injects nothing");
        eq(c.execute("KEY 13 116 1", 2000), "OK", "home press");
        eq(f.last(), "K13 116 1", "home sent");
        eq(c.execute("KEY 13 116 1", 2010), "OK repeat_ignored", "autorepeat dropped");
        check(f.calls.size() == 1, "autorepeat not injected");
        eq(c.execute("KEY 13 116 0", 2020), "OK", "home release");
        eq(c.execute("KEY 13 116 0", 2030), "OK not_pressed", "double release harmless");
        c.execute("KEY 13 1 1", 2040); c.execute("KEY 13 2 1", 2041); c.execute("KEY 13 3 1", 2042); c.execute("KEY 13 4 1", 2043);
        eq(c.execute("KEY 13 5 1", 2044), "ERR too_many_keys", "at most 4 keys");
        c.releaseAll(2050);
        check(c.pressedCount() == 0 && "K13 4 0".equals(f.last()) || f.calls.contains("K13 4 0"), "releaseall lets go");
        check(f.calls.contains("K13 1 0") && f.calls.contains("K13 2 0") && f.calls.contains("K13 3 0"), "every key released");
    }

    static void confirm() {
        Fake f = new Fake();
        MibrInputCore c = core(f);
        eq(c.execute("KEY 13 88 1", 100000), "ERR confirm_required", "power needs confirm");
        check(f.calls.isEmpty(), "nothing sent");
        c.execute("CONFIRM", 100000);
        eq(c.execute("KEY 13 88 1", 100000 + MibrInputCore.CONFIRM_WINDOW_MS), "OK", "inside the window");
        eq(f.last(), "K13 88 1", "power sent");
        eq(c.execute("KEY 13 88 0", 106000), "OK", "release needs no confirm");
        eq(f.last(), "K13 88 0", "power released");
        eq(c.execute("KEY 13 88 1", 106010), "ERR confirm_required", "one shot");
        c.execute("CONFIRM", 200000);
        eq(c.execute("KEY 13 88 1", 200000 + MibrInputCore.CONFIRM_WINDOW_MS + 1), "ERR confirm_required", "expired");
        c.execute("CONFIRM", 300000);
        c.execute("KEY 13 116 1", 300100);
        eq(c.execute("KEY 13 88 1", 300200), "ERR confirm_required", "another key press consumes the confirm");
        c.execute("CONFIRM", 400000);
        c.releaseAll(400001);
        eq(c.execute("KEY 13 88 1", 400002), "ERR confirm_required", "releaseall disarms");
    }

    static void encoders() {
        Fake f = new Fake();
        MibrInputCore c = core(f);
        eq(c.execute("ENC 4 44 +1", 1), "OK", "server format +1");
        eq(f.last(), "E4 44 1", "plus one");
        eq(c.execute("ENC 4 44 -1", 2), "OK", "minus one");
        eq(f.last(), "E4 44 -1", "minus one sent");
        eq(c.execute("ENC 4 16 3", 3), "OK", "id 16");
        eq(c.execute("ENC 17 17 -2", 4), "OK", "id 17");
        eq(c.execute("ENC 4 40 1", 5), "ERR encoder_id", "id 40 not allowed");
        eq(c.execute("ENC 4 1 1", 6), "ERR encoder_id", "id 1 not allowed");
        eq(c.execute("ENC 4 44 0", 7), "ERR delta", "zero delta");
        eq(c.execute("ENC 4 44 9", 8), "ERR range", "delta range");
        eq(c.execute("ENC 4 44", 9), "ERR usage", "usage");
        check(f.calls.size() == 4, "only the four valid ones injected");
    }

    static void rateLimit() {
        Fake f = new Fake();
        MibrInputCore c = core(f);
        int ok = 0, limited = 0;
        for (int i = 0; i < 300; i++) {
            String r = c.execute("ENC 4 44 +1", 5000);        /* all in the same millisecond */
            if ("OK".equals(r)) ok++; else if ("ERR rate".equals(r)) limited++;
        }
        check(ok == 100 && limited == 200, "burst is one second worth: " + ok + "/" + limited);
        eq(c.execute("ENC 4 44 +1", 5010), "OK", "10 ms later one more is allowed");
        eq(c.execute("ENC 4 44 +1", 5010), "ERR rate", "but only one");
        eq(c.execute("RELEASEALL", 5010), "OK", "releaseall is never rate limited");
        check(c.execute("ENC 4 44 +1", 6100) != null && "OK".equals(c.execute("ENC 4 44 +1", 6100)), "refilled after a second");
        Fake f2 = new Fake();
        MibrInputCore c2 = core(f2);
        int accepted = 0;
        for (int i = 0; i < 1000; i++) if ("OK".equals(c2.execute("ENC 4 44 +1", 1000 + i * 10L))) accepted++;
        check(accepted == 1000, "steady 100/s passes");
        int fast = 0;
        for (int i = 0; i < 2000; i++) if ("OK".equals(c2.execute("ENC 4 44 +1", 20000 + i * 5L))) fast++;
        check(fast < 1100 && fast > 900, "steady 200/s is cut to about 100/s: " + fast);
    }

    static void watchdog() {
        Fake f = new Fake();
        MibrInputCore c = core(f);
        c.execute("TOUCH 10 10 press", 1000);
        c.execute("KEY 4 16 1", 1000);
        c.tick(1000 + MibrInputCore.KEY_HOLD_MAX_MS - 1);
        check(c.pressedCount() == 1 && c.touchDown(), "not yet");
        c.tick(1000 + MibrInputCore.KEY_HOLD_MAX_MS + 1);
        check(c.pressedCount() == 0 && "K4 16 0".equals(f.last()), "stuck key released after 15 s");
        c.tick(1000 + MibrInputCore.TOUCH_HOLD_MAX_MS + 1);
        check(!c.touchDown(), "stuck touch released after 20 s");
    }

    static void dryRun() {
        Fake f = new Fake();
        MibrInputCore c = core(f);
        eq(c.execute("TOUCH 100 100 press", 1), "OK", "press goes to the sink");
        c.setSink(new Fake());
        check(c.sink() != f, "sink replaced");
        MibrInputCore.Sink s = c.sink();
        eq(c.execute("TOUCH 100 100 release", 2), "OK", "release goes to the new sink");
        check(((Fake) s).calls.size() == 2, "tap and release on the new sink");
        check(f.calls.size() == 1, "old sink saw only the press");
        File tmp = null;
        try {
            tmp = File.createTempFile("mibr-inj", "");
            tmp.delete();
            tmp.mkdir();
            String d = tmp.getPath();
            MibrInputCore.Log log = new MibrInputCore.Log(d + "/l.log", 20000);
            MibrInputInjector.LogSink ls = new MibrInputInjector.LogSink(log, new MibrInputInjector.DispatcherSink());
            MibrInputCore dc = new MibrInputCore(ls, 2.0f, 2.0f);
            check("OK".equals(dc.execute("TOUCH 640 330 press", 1)), "dry press accepted");
            check("OK".equals(dc.execute("KEY 13 116 1", 2)), "dry key accepted");
            check("OK".equals(dc.execute("ENC 4 44 +1", 3)), "dry encoder accepted");
            String text = read(d + "/l.log");
            check(text.indexOf("dryrun updateGesture2(13,4,1,false,320,165,1,0,") >= 0, "dry gesture logged: " + text);
            check(text.indexOf("dryrun updateKey2(13,116,1,") >= 0 && text.indexOf("dryrun updateEncoder2(4,44,1,0,1)") >= 0, "dry key and encoder logged");
            check(text.indexOf("no_DSIAdmin") >= 0 || text.indexOf("err_") >= 0, "dispatcher not resolvable on the host, reported not thrown");
        } catch (java.io.IOException e) {
            throw new AssertionError(String.valueOf(e));
        } finally {
            deleteAll(tmp);
        }
    }

    static void lines() {
        MibrInputCore.Lines l = new MibrInputCore.Lines();
        String r = null;
        String in = "PING\r\n";
        for (int i = 0; i < in.length(); i++) { String x = l.feed(in.charAt(i)); if (x != null) r = x; }
        eq(r, "PING", "CRLF line");
        StringBuffer sb = new StringBuffer();
        for (int i = 0; i < 200; i++) sb.append('A');
        sb.append('\n');
        r = null;
        for (int i = 0; i < sb.length(); i++) { String x = l.feed(sb.charAt(i)); if (x != null) r = x; }
        eq(r, MibrInputCore.Lines.OVERLONG, "over-long line");
        in = "PING\n";
        r = null;
        for (int i = 0; i < in.length(); i++) { String x = l.feed(in.charAt(i)); if (x != null) r = x; }
        eq(r, "PING", "recovers after an over-long line");
    }

    static void log() throws Exception {
        File tmp = File.createTempFile("mibr-inj", "");
        tmp.delete();
        tmp.mkdir();
        try {
            String p = tmp.getPath() + "/x.log";
            MibrInputCore.Log log = new MibrInputCore.Log(p, 1000);
            for (int i = 0; i < 500; i++) log.line("line " + i + " 0123456789");
            File f = new File(p);
            check(f.length() <= 1000 && f.length() > 0, "log stays under the limit: " + f.length());
            String t = read(p);
            check(t.indexOf("line 499") >= 0 && t.indexOf("line 0 ") < 0 && t.startsWith("# log restarted"), "newest lines kept after truncation");
        } finally {
            deleteAll(tmp);
        }
    }

    /** Socket round trip on an ephemeral loopback port with the files in a temp directory. */
    static void socket() throws Exception {
        File tmp = File.createTempFile("mibr-inj", "");
        tmp.delete();
        tmp.mkdir();
        String d = tmp.getPath();
        System.setProperty(MibrInputInjector.SCALE_X_PROP, "2.0");
        System.setProperty(MibrInputInjector.SCALE_Y_PROP, "2.0");
        MibrInputInjector inj = MibrInputInjector.forTest(d, 0);
        try {
            int port = inj.boundPort();
            check(port > 0, "bound");
            /* no enable file: closed at once */
            Socket s = new Socket(InetAddress.getByName("127.0.0.1"), port);
            s.setSoTimeout(3000);
            check(s.getInputStream().read() == -1, "refused without the enable file");
            s.close();
            new FileOutputStream(d + "/" + MibrInputInjector.ENABLE_NAME).close();
            new FileOutputStream(d + "/" + MibrInputInjector.DRYRUN_NAME).close();
            s = new Socket(InetAddress.getByName("127.0.0.1"), port);
            s.setSoTimeout(3000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "US-ASCII"));
            OutputStream out = s.getOutputStream();
            out.write("HELLO\nTOUCH 640 330 press\nENC 4 44 +1\nKEY 13 88 1\nCONFIRM\nKEY 13 88 1\nPING\n".getBytes("US-ASCII"));
            out.flush();
            eq(in.readLine(), "OK MIBR-INPUT 1 1280x640 dryrun", "hello says dryrun");
            eq(in.readLine(), "OK", "touch");
            eq(in.readLine(), "OK", "encoder");
            eq(in.readLine(), "ERR confirm_required", "power without confirm");
            eq(in.readLine(), "OK", "confirm");
            eq(in.readLine(), "OK", "power with confirm");
            eq(in.readLine(), "OK PONG", "ping");
            /* second client while one is active: closed at once */
            Socket s2 = new Socket(InetAddress.getByName("127.0.0.1"), port);
            s2.setSoTimeout(3000);
            check(s2.getInputStream().read() == -1, "second client refused");
            s2.close();
            s.close();                                         /* client end: automatic release */
            String log = "";
            for (int i = 0; i < 50 && log.indexOf("session end") < 0; i++) { Thread.sleep(100); log = read(d + "/" + MibrInputInjector.LOG_NAME); }
            check(log.indexOf("session start sink=dryrun") >= 0, "session start logged");
            check(log.indexOf("dryrun updateGesture2(13,4,1,false,320,165") >= 0, "press logged");
            check(log.indexOf("dryrun updateGesture2(13,3,1,false,320,165") >= 0, "release on disconnect logged");
            check(log.indexOf("dryrun updateKey2(13,88,0,") >= 0, "power released on disconnect");
            check(log.indexOf("session end") >= 0, "session end logged");
        } finally {
            inj.end();
            deleteAll(tmp);
        }
    }

    static String read(String path) throws java.io.IOException {
        File f = new File(path);
        if (!f.exists()) return "";
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            return new String(b, 0, n, "US-ASCII");
        } finally { in.close(); }
    }

    static void deleteAll(File f) {
        if (f == null) return;
        File[] k = f.listFiles();
        for (int i = 0; k != null && i < k.length; i++) deleteAll(k[i]);
        f.delete();
    }
}
