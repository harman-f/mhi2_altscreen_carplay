/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Settings snapshot for the native wireless daemon (settings-client on 127.0.0.1:19811).
 *
 * Derived from LuKa's CarPlaySettingsUi.formatDaemonSettings / publishDaemonSettings (mib2q-carplay-rgi, pinned
 * commit bfc8da9, GPL-3.0, Copyright (c) 2026 LuKa (@LuKa_dev)); adapted for the MIBR menu JAR
 * (CaneTLOTW/M.I.B._Research#194, beta10-hybrid).
 *
 * There is NO second settings store: the values come from the broker-owned durable switch files that the menu already
 * edits (MibrDurableSwitch.persistedValue(), read only):
 *   wireless_carplay = WIRELESS (wireless.conf)         usb_carplay  = WIRELESS_USB (wireless-usb.conf)
 *   auto_connect     = WIRELESS_AUTO                    wifi_internet = WIRELESS_INTERNET
 * hfp_active and standby are runtime states (setHfpActive / setStandby), not settings. Every change of the rendered
 * snapshot is pushed at once; the daemon turns the flags into SI_SET_POLICY, so a menu change now reaches the
 * running SI without restarting the wireless module.
 */
package de.mibr.hmi;

import java.io.FileOutputStream;

final class MibrDaemonSettings {
    private static final String STATUS = "/tmp/mibr-daemon-settings.status";
    private static MibrDaemonSettingsServer server;
    private static boolean started;
    private static volatile boolean standby;
    private static volatile boolean hfpActive;

    private MibrDaemonSettings() { }

    /** Never throws; idempotent. Started from MibrHomeCio.activatorStarted(). */
    static synchronized void start() {
        if (started) return;
        started = true;
        try {
            server = new MibrDaemonSettingsServer(MibrDaemonSettingsServer.PORT);
            server.start();
            Thread poll = new Thread(new Runnable() { public void run() { loop(); } }, "MibrSettingsPush");
            poll.setDaemon(true);
            poll.start();
        } catch (Throwable t) {
            status("failed:" + t.getClass().getName());
        }
    }

    static synchronized MibrDaemonSettingsServer server() { return server; }

    /** Daemon connected on the settings socket (used as "wireless daemon is up" next to its ready file). */
    static boolean daemonConnected() {
        MibrDaemonSettingsServer s = server();
        return s != null && s.clientConnected();
    }

    static void setStandby(boolean value) {
        if (standby == value) return;
        standby = value;
        pushNow();
    }

    static void setHfpActive(boolean value) {
        if (hfpActive == value) return;
        hfpActive = value;
        pushNow();
    }

    /** One-shot "wake=<reason>" event for the daemon (power / bt). */
    static void sendWake(String reason) {
        MibrDaemonSettingsServer s = server();
        if (s != null && reason != null && reason.length() > 0) s.sendEvent(formatEvent("wake", reason));
    }

    /** One-shot "forget_peer=<bt:..>" event (a phone removed from the CarPlay list). */
    static void sendForgetPeer(String sdkKey) {
        MibrDaemonSettingsServer s = server();
        if (s != null && sdkKey != null && sdkKey.length() > 0) s.sendEvent(formatEvent("forget_peer", sdkKey));
    }

    /** True when a value of the menu is on. */
    static boolean on(MibrDurableSwitch sw) { return "on".equals(sw.persistedValue()); }

    static boolean wirelessEnabled() { return on(MibrDurableSwitch.WIRELESS); }

    static String currentSnapshot() {
        return format(on(MibrDurableSwitch.WIRELESS), on(MibrDurableSwitch.WIRELESS_USB), on(MibrDurableSwitch.WIRELESS_INTERNET),
            on(MibrDurableSwitch.WIRELESS_AUTO), hfpActive, standby);
    }

    private static String last = "";

    private static synchronized void pushNow() {
        MibrDaemonSettingsServer s = server;
        if (s == null) return;
        String snap = currentSnapshot();
        last = snap;
        s.publish(snap);
    }

    private static void loop() {
        try {
            int tick = 0;
            while (true) {
                synchronized (MibrDaemonSettings.class) {
                    String snap = currentSnapshot();
                    if (!snap.equals(last)) {
                        last = snap;
                        server.publish(snap);
                        status("pushed");
                    }
                }
                if (++tick % 15 == 1) status(daemonConnected() ? "daemon-connected" : "waiting-for-daemon");
                Thread.sleep(2000L);
            }
        } catch (InterruptedException e) {
            return;
        } catch (Throwable t) {
            status("failed:" + t.getClass().getName());
        }
    }

    /* ---- pure formatting (host tested) ---- */

    /** The key block the daemon's SettingsSnapshot::parse reads; terminated by "---". */
    static String format(boolean wireless, boolean usb, boolean internet, boolean auto, boolean hfp, boolean standbyNow) {
        return "wireless_carplay=" + bit(wireless)
            + "\nusb_carplay=" + bit(usb)
            + "\nwifi_internet=" + bit(internet)
            + "\nauto_connect=" + bit(auto)
            + "\nhfp_active=" + bit(hfp)
            + "\nstandby=" + bit(standbyNow)
            + "\n---\n";
    }

    static String formatEvent(String key, String value) { return key + "=" + value + "\n---\n"; }

    private static int bit(boolean b) { return b ? 1 : 0; }

    private static void status(String text) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(STATUS);
            out.write(("state=" + text + "\n").getBytes("US-ASCII"));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }
}
