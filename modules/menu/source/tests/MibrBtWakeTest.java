package de.mibr.hmi;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Socket;
import java.util.HashSet;
import java.util.Set;

/** Host tests of the wake logic, the snapshot format and the :19811 server (loopback, ephemeral port). */
public final class MibrBtWakeTest {
    private static void check(boolean c, String name) { if (!c) throw new AssertionError(name); }
    private static final String A = "01:02:03:04:05:06";

    public static void main(String[] args) throws Exception {
        pure();
        logic();
        format();
        server();
        System.out.println("MibrBtWakeTest OK");
    }

    private static void pure() {
        check("AA:BB:CC:DD:EE:FF".equals(MibrBtWakeLogic.canonicalMac(" aa-bb-cc-dd-ee-ff ")), "canonical");
        check(MibrBtWakeLogic.canonicalMac("aa:bb") == null && MibrBtWakeLogic.canonicalMac("zz:bb:cc:dd:ee:ff") == null, "bad mac");
        check(A.equals(MibrBtWakeLogic.sdkKeyToMac("bt:06:05:04:03:02:01")), "sdk key reversed");
        check(MibrBtWakeLogic.sdkKeyToMac("wifi:06:05:04:03:02:01") == null, "not a bt key");
        Set k = MibrBtWakeLogic.knownMacs("version=1\nlast_used=bt:06:05:04:03:02:01\nknown=bt:0B:0A:09:08:07:06\ndenied=bt:0B:0A:09:08:07:06\n");
        check(k.size() == 1 && k.contains(A), "known minus denied");
        check(MibrBtWakeLogic.firstLineMac("01:02:03:04:05:06\nx").contains(A), "rfcomm first line");
        check(MibrBtWakeLogic.firstLineMac("").isEmpty() && MibrBtWakeLogic.firstLineMac(null).isEmpty(), "rfcomm empty");
    }

    private static MibrBtWakeLogic mk() { return new MibrBtWakeLogic(2, 3, 1); }

    private static void logic() {
        Set known = new HashSet(); known.add(A);
        Set none = new HashSet();
        String[] a = { A, "11:22:33:44:55:66" };
        int[] act = { 4, 4 };
        MibrBtWakeLogic l = mk();
        check(A.equals(l.evaluate(a, act, known, none, true, true, 100000L)), "known active phone wakes once");
        check(l.evaluate(a, act, known, none, true, true, 130000L) == null, "no repeat while it stays active");
        check(l.evaluate(a, new int[] { 0, 4 }, known, none, true, true, 140000L) == null, "idle edge");
        check(A.equals(l.evaluate(a, act, known, none, true, true, 200000L)), "new active edge wakes again");
        MibrBtWakeLogic t = mk();
        check(A.equals(t.evaluate(a, act, known, none, true, true, 1000L)), "first");
        t.evaluate(a, new int[] { 0, 0 }, known, none, true, true, 2000L);
        check(t.evaluate(a, act, known, none, true, true, 3000L) == null, "throttle blocks within 15 s");
        check(A.equals(t.evaluate(a, act, known, none, true, true, 17000L)), "stays eligible after the throttle");
        MibrBtWakeLogic u = mk();
        check(u.evaluate(a, act, known, none, false, true, 1L) == null, "wireless off");
        check(u.evaluate(a, act, known, none, true, false, 2L) == null, "daemon not ready");
        Set rf = new HashSet(); rf.add(A);
        check(u.evaluate(a, act, known, rf, true, true, 3L) == null, "rfcomm already up");
        MibrBtWakeLogic v = mk();
        v.onPowerState(0, true, 1L);
        check(v.standby(), "standby after power off");
        check(v.evaluate(a, act, known, none, true, true, 5L) == null, "no wake in standby");
        int r = v.onPowerState(2, true, 10000L);
        check((r & MibrBtWakeLogic.WAKE) != 0 && (r & MibrBtWakeLogic.STANDBY_CHANGED) != 0 && !v.standby(), "power on: wake + leave standby");
        check(A.equals(v.evaluate(a, act, known, none, true, true, 10001L)), "wake after standby");
        MibrBtWakeLogic c = mk();
        c.onPowerState(0, true, 1L); c.onClampSignal(false, true, 2L);
        r = c.onClampSignal(true, true, 20000L);
        check((r & MibrBtWakeLogic.WAKE) != 0 && !c.standby(), "clamp S 0->1 leaves standby");
        MibrBtWakeLogic b = mk();
        check(!b.onBtState(1, true, 1L), "first bt state");
        b.onBtState(0, true, 2L);
        check(b.onBtState(1, true, 10000L), "bt off->on");
        check(!b.onBtState(1, false, 20000L), "no repeat");
        String line = mk().wakeLine(A, 5L);
        check(line.startsWith(A + " 5 1") && line.endsWith("\n"), "wake line format");
    }

    private static void format() {
        check("wireless_carplay=1\nusb_carplay=0\nwifi_internet=1\nauto_connect=1\nhfp_active=0\nstandby=1\n---\n"
            .equals(MibrDaemonSettings.format(true, false, true, true, false, true)), "snapshot");
        check("wake=bt\n---\n".equals(MibrDaemonSettings.formatEvent("wake", "bt")), "event");
    }

    private static void server() throws Exception {
        MibrDaemonSettingsServer s = new MibrDaemonSettingsServer(0);
        s.start();
        for (int i = 0; i < 100 && s.boundPort() <= 0; i++) Thread.sleep(20);
        check(s.boundPort() > 0, "bound");
        s.publish("a=1\n---\n");
        Socket c = new Socket("127.0.0.1", s.boundPort());
        c.setSoTimeout(5000);
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        check("a=1".equals(r.readLine()) && "---".equals(r.readLine()), "latest snapshot on connect");
        s.publish("a=2\n---\n");
        check("a=2".equals(r.readLine()) && "---".equals(r.readLine()), "update pushed");
        s.sendEvent("wake=power\n---\n");
        check("wake=power".equals(r.readLine()) && "---".equals(r.readLine()), "event pushed");
        Socket c2 = new Socket("127.0.0.1", s.boundPort());
        c2.setSoTimeout(5000);
        BufferedReader r2 = new BufferedReader(new InputStreamReader(c2.getInputStream(), "UTF-8"));
        check("a=2".equals(r2.readLine()), "new client gets the newest snapshot");
        c.close(); c2.close();
        s.stop();
    }
}
