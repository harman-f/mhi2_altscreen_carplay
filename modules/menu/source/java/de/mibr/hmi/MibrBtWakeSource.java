/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * READ-ONLY HMI-side Bluetooth wake source for the native wireless daemon: writes /tmp/carplay_bt_wake when a known
 * CarPlay phone shows an active Bluetooth service (DSIBluetooth ATTR_TRUSTEDDEVICES) while no RFCOMM bootstrap link
 * exists, and reports MMI power standby (DSIPowerManagement) to the daemon's settings socket.
 *
 * Derived from the behaviour of LuKa's CarPlayBtProfileGuard (mib2q-carplay-rgi, pinned commit bfc8da9, GPL-3.0,
 * Copyright (c) 2026 LuKa (@LuKa_dev)); reimplemented for the MIBR menu JAR in the style of MibrComfortSource
 * (CaneTLOTW/M.I.B._Research#194, beta10-hybrid). NOT ported: LuKa's blocking/disconnecting of stock BT profiles,
 * the discoverable beacon and the new-phone probe (/tmp/carplay_bt_probe), so stock Bluetooth behaves as before.
 *
 * Subscribes with setNotification (DSIBluetooth: BTSTATE, TRUSTEDDEVICES; DSIPowerManagement: POWERMANAGEMENTSTATE,
 * CLAMPSIGNAL) and never calls a set*, request* or connect/disconnect method. Fail closed: any exception ends the
 * source for this boot (state=failed in the status file) and never reaches the HMI.
 * Inputs (all read only): /mnt/persist/mibr/wireless/policy.conf (known phones), /tmp/carplay_rfcomm_active and
 * /tmp/carplay_wireless_ready (written by the daemon), the wireless switch of the menu. Output: the wake file in the
 * format the daemon's BtWakeWatcher parses ("<MAC> <ms> <seq>"), written atomically, and wake=/standby= on :19811.
 */
package de.mibr.hmi;

import de.vw.mib.asl.framework.api.dsiproxy.DSIProxy;
import de.vw.mib.asl.framework.api.dsiproxy.DSIProxyFactory;
import de.vw.mib.asl.internal.system.SystemAccessor;
import de.vw.mib.genericevents.Target;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Set;
import org.dsi.ifc.base.DSIListener;
import org.dsi.ifc.bluetooth.DSIBluetooth;
import org.dsi.ifc.bluetooth.TrustedDevice;
import org.dsi.ifc.powermanagement.ClampSignal;
import org.dsi.ifc.powermanagement.DSIPowerManagement;

public final class MibrBtWakeSource {
    static String policyPath = "/mnt/persist/mibr/wireless/policy.conf";
    static String rfcommPath = "/tmp/carplay_rfcomm_active";
    static String readyPath = "/tmp/carplay_wireless_ready";
    static String wakePath = "/tmp/carplay_bt_wake";
    private static final String STATUS = "/tmp/mibr-bt-wake.status";
    private static final int[] BT_ATTRS = { DSIBluetooth.ATTR_BTSTATE, DSIBluetooth.ATTR_TRUSTEDDEVICES };
    private static final int[] POWER_ATTRS = { DSIPowerManagement.ATTR_POWERMANAGEMENTSTATE, DSIPowerManagement.ATTR_CLAMPSIGNAL };
    private static boolean started;

    private final MibrBtWakeLogic logic = new MibrBtWakeLogic(DSIPowerManagement.POWERSTATE_ON,
        DSIPowerManagement.POWERSTATE_ON_TEL, DSIBluetooth.BTSTATE_ON);
    private final MibrDsiTap btTap = new MibrDsiTap(DSIBluetooth.class);
    private final MibrDsiTap powerTap = new MibrDsiTap(DSIPowerManagement.class);
    private String[] addr;           /* newest valid trusted-device snapshot */
    private int[] active;
    private volatile String failure;
    private volatile long listenerEvents, tapFeeds, wakes;
    private String lastWake = "-";

    private MibrBtWakeSource() { }

    public static synchronized void start() {
        if (started) return;
        started = true;
        final MibrBtWakeSource source = new MibrBtWakeSource();
        Thread worker = new Thread(new Runnable() { public void run() { source.loop(); } }, "MibrBtWake");
        worker.setDaemon(true);
        worker.start();
    }

    void fail(Throwable t) { failure = t.getClass().getName(); }

    /* ---- callbacks from the adapters (any thread); tiny, never throw ---- */

    void trusted(String[] a, int[] act, int validFlag) {
        listenerEvents++;
        if (validFlag != 1 || a == null) return;
        synchronized (this) { addr = a; active = act; }
        evaluate(System.currentTimeMillis());
    }

    void btState(int state, int validFlag) {
        listenerEvents++;
        if (validFlag != 1) return;
        if (logic.onBtState(state, MibrDaemonSettings.wirelessEnabled(), System.currentTimeMillis())) MibrDaemonSettings.sendWake("bt");
        if (state != DSIBluetooth.BTSTATE_ON) synchronized (this) { addr = null; active = null; }
    }

    void powerState(int state, int validFlag) {
        listenerEvents++;
        if (validFlag != 1) return;
        power(logic.onPowerState(state, MibrDaemonSettings.wirelessEnabled(), System.currentTimeMillis()));
    }

    void clamp(int clampS, int validFlag) {
        listenerEvents++;
        if (validFlag != 1 || clampS < 0) return;
        power(logic.onClampSignal(clampS == 1, MibrDaemonSettings.wirelessEnabled(), System.currentTimeMillis()));
    }

    /** Standby is published before the wake event so the daemon is unblocked first. */
    private void power(int bits) {
        if ((bits & MibrBtWakeLogic.STANDBY_CHANGED) != 0) MibrDaemonSettings.setStandby((bits & MibrBtWakeLogic.STANDBY_NOW) != 0);
        if ((bits & MibrBtWakeLogic.WAKE) != 0) MibrDaemonSettings.sendWake("power");
    }

    /** Decide on the cached snapshot (also re-run by the loop, so a late daemon / wireless switch still gets its wake). */
    private void evaluate(long now) {
        String[] a;
        int[] act;
        synchronized (this) { a = addr; act = active; }
        if (a == null) return;
        Set known = MibrBtWakeLogic.knownMacs(read(policyPath));
        Set rfcomm = MibrBtWakeLogic.firstLineMac(read(rfcommPath));
        String mac = logic.evaluate(a, act, known, rfcomm, MibrDaemonSettings.wirelessEnabled(), new File(readyPath).exists(), now);
        if (mac != null) {
            writeWake(mac, now);
            wakes++;
            lastWake = mac;
        }
    }

    private void writeWake(String mac, long now) {
        FileOutputStream out = null;
        try {
            byte[] line = logic.wakeLine(mac, now).getBytes("ISO-8859-1");
            File tmp = new File(wakePath + ".tmp");
            out = new FileOutputStream(tmp);
            out.write(line);
            out.flush();
            out.close();
            out = null;
            if (!tmp.renameTo(new File(wakePath))) {
                /* rename onto an existing file can fail on some file systems: replace in place */
                out = new FileOutputStream(wakePath);
                out.write(line);
                out.flush();
                tmp.delete();
            }
        } catch (Throwable t) {
            fail(t);
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }

    static String read(String path) {
        FileInputStream in = null;
        try {
            File f = new File(path);
            long len = f.length();
            if (len <= 0L || len > 8192L) return null;
            byte[] b = new byte[(int) len];
            in = new FileInputStream(f);
            int n = 0, k;
            while (n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k;
            return new String(b, 0, n, "US-ASCII");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private void status(String text, boolean btAttached, boolean powerAttached) {
        FileOutputStream out = null;
        try {
            String s = "state=" + text + "\nbt=" + (btAttached ? "attached" : "waiting") + "\npower=" + (powerAttached ? "attached" : "waiting")
                + "\nstandby=" + (logic.standby() ? 1 : 0) + "\nlistener_events=" + listenerEvents + "\ntap_feeds=" + tapFeeds
                + "\nwakes=" + wakes + "\nlast_wake=" + lastWake + "\ndp_bt=" + btTap.present() + "\ndp_power=" + powerTap.present()
                + (btTap.error() != null ? "\ntap_error=" + btTap.error() : "") + "\n";
            out = new FileOutputStream(STATUS);
            out.write(s.getBytes("US-ASCII"));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }

    /** While the own listener never called back: replay what the stock DSI proxy holds (read only). */
    private void feedFromDatapool() {
        if (listenerEvents > 0) return;
        MibrBtWakeAdapter btl = new MibrBtWakeAdapter(this);
        Object[] a = btTap.readNew(DSIBluetooth.ATTR_BTSTATE);
        if (a != null && a.length > 0) { tapFeeds++; btl.updateBTState(MibrDsiTap.asInt(a[0], -1), MibrDsiTap.validity(a)); }
        a = btTap.readNew(DSIBluetooth.ATTR_TRUSTEDDEVICES);
        if (a != null && a.length > 0 && a[0] instanceof TrustedDevice[]) { tapFeeds++; btl.updateTrustedDevices((TrustedDevice[]) a[0], MibrDsiTap.validity(a)); }
        MibrBtWakeAdapter.Power pwl = new MibrBtWakeAdapter.Power(this);
        a = powerTap.readNew(DSIPowerManagement.ATTR_POWERMANAGEMENTSTATE);
        if (a != null && a.length > 0) { tapFeeds++; pwl.updatePowerManagementState(MibrDsiTap.asInt(a[0], -1), a.length > 2 ? MibrDsiTap.asInt(a[1], 0) : 0, MibrDsiTap.validity(a)); }
        a = powerTap.readNew(DSIPowerManagement.ATTR_CLAMPSIGNAL);
        if (a != null && a.length > 0) { tapFeeds++; pwl.updateClampSignal(a[0] instanceof ClampSignal ? (ClampSignal) a[0] : null, MibrDsiTap.validity(a)); }
    }

    private void loop() {
        MibrBtWakeAdapter btListener = new MibrBtWakeAdapter(this);
        MibrBtWakeAdapter.Power powerListener = new MibrBtWakeAdapter.Power(this);
        DSIBluetooth bt = null;
        DSIPowerManagement power = null;
        int tick = 0;
        String last = "";
        try {
            while (true) {
                if (failure != null) throw new IllegalStateException(failure);
                if (bt == null || power == null) {
                    DSIProxy proxy = DSIProxyFactory.getDSIProxyAPI().getDSIProxy();
                    Target owner = SystemAccessor.getVehicleStatesTarget();
                    if (proxy != null && owner != null) {
                        if (bt == null) {
                            DSIBluetooth b = (DSIBluetooth) proxy.getService(owner, DSIBluetooth.class);
                            if (b != null) { b.setNotification(BT_ATTRS, (DSIListener) btListener); bt = b; }
                        }
                        if (power == null) {
                            DSIPowerManagement p = (DSIPowerManagement) proxy.getService(owner, DSIPowerManagement.class);
                            if (p != null) { p.setNotification(POWER_ATTRS, (DSIListener) powerListener); power = p; }
                        }
                    }
                }
                feedFromDatapool();
                evaluate(System.currentTimeMillis());
                String text = bt != null && power != null ? "attached" : "waiting";
                if (!text.equals(last) || ++tick >= 15) { status(text, bt != null, power != null); last = text; tick = 0; }
                Thread.sleep(2000L);
            }
        } catch (InterruptedException e) {
            return;
        } catch (Throwable t) {
            try { if (bt != null) bt.clearNotification(BT_ATTRS, (DSIListener) btListener); } catch (Throwable ignored) { }
            try { if (power != null) power.clearNotification(POWER_ATTRS, (DSIListener) powerListener); } catch (Throwable ignored) { }
            status("failed:" + t.getClass().getName(), false, false);
        }
    }
}
