package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

/** The wireless pages: row and page visibility by module/switch/capabilities, status texts, option rows, action rows. */
public final class MibrWirelessMenuTest {
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); }
    static void write(File f, String text) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        out.write(text.getBytes("UTF-8"));
        out.close();
    }
    static void status(File f, String state, String phase, String phone, String caps, String channel, String error) throws Exception {
        write(f, "state=" + state + "\nphase=" + phase + "\nphone=" + phone + "\nchannel=" + channel + "\nreceiver_pid=12\nbackend=native"
            + "\ncapabilities=" + caps + "\nlast_error=" + error + "\n");
        f.setLastModified(System.currentTimeMillis());
    }
    public static void main(String[] a) throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "mibr-wl-test-" + System.currentTimeMillis());
        check(dir.mkdirs(), "temp dir");
        File script = new File(dir, "mibr-wireless.ksh"), st = new File(dir, "status"), marker = new File(dir, "marker");
        MibrWirelessMenu.scriptPath = script.getPath();
        MibrWirelessStatus.path = st.getPath();
        MibrWirelessStatus.featuresDir = dir.getPath();
        MibrWirelessStatus.markerName = "marker";
        MibrDurableSwitch.WIRELESS.loading();
        MibrI18n.forced = "de_DE";
        String all = "policy,forget,disconnect,keys,touchpad,cursor_speed,hotspot_internet,logs";

        // not installed: nothing of the module exists
        String[] pages = {"wireless_cp", "wireless_status", "wireless_conn", "wireless_ctl", "wireless_net", "wireless_diag"};
        for (int i = 0; i < pages.length; i++) check(!MibrWirelessMenu.available(pages[i]), "not installed: " + pages[i]);
        check(!MibrWirelessMenu.available("wireless") && !MibrWirelessMenu.available("wireless.status"), "not installed: rows");
        check(MibrWirelessMenu.available("expert.mode") && MibrWirelessMenu.available("advanced"), "other entries untouched");
        // CarPlay page: only the two cockpit adapters need no module
        String[] cpWl = {"cp.wireless", "cp.follow", "cp.fps", "cp.altscreen", "cp.zoom", "cp.forget"};
        for (int i = 0; i < cpWl.length; i++) check(!MibrWirelessMenu.available(cpWl[i]), "not installed: " + cpWl[i]);
        check(MibrWirelessMenu.available("carplay_cp") && MibrWirelessMenu.available("cp.calls") && MibrWirelessMenu.available("cp.cover"), "calls and cover do not need the module");
        write(script, "x");
        check(MibrWirelessMenu.available("cp.wireless") && !MibrWirelessMenu.available("cp.follow") && !MibrWirelessMenu.available("cp.fps")
            && !MibrWirelessMenu.available("cp.altscreen") && !MibrWirelessMenu.available("cp.zoom") && !MibrWirelessMenu.available("cp.forget"), "installed, switch off: only the master mirror");
        check(MibrWirelessMenu.available("wireless_cp") && MibrWirelessMenu.available("wireless_status") && MibrWirelessMenu.available("wireless_conn"), "installed: root page, status and connection pages");
        check(MibrWirelessMenu.available("wireless") && MibrWirelessMenu.available("wireless.hint"), "installed: switch row and note");
        check(MibrWirelessMenu.available("wireless.status") && MibrWirelessMenu.available("wireless.phase") && MibrWirelessMenu.available("wireless.phone")
            && MibrWirelessMenu.available("wireless.channel") && MibrWirelessMenu.available("wireless.error"), "status rows are always readable");
        // switch off (default): only the switch, the status rows and the log copy
        String[] hidden = {"wireless.usb", "wireless.auto", "wireless.forget", "wireless.disconnect", "wireless.keys", "wireless.padmode",
            "wireless.speed", "wireless.internet", "wireless.debug"};
        for (int i = 0; i < hidden.length; i++) check(!MibrWirelessMenu.available(hidden[i]), "hidden while off: " + hidden[i]);
        check(MibrWirelessMenu.available("wireless.logs") && MibrWirelessMenu.available("wireless_diag"), "logs stay reachable while off");
        check(!MibrWirelessMenu.available("wireless_ctl") && !MibrWirelessMenu.available("wireless_net"), "pages without a visible row are hidden");
        check("Aus".equals(MibrWirelessStatus.text(false, MibrWirelessStatus.read())), "status off");

        // switch on through the broker readback, no status file yet: only what the script itself implements
        MibrDurableSwitch.WIRELESS.readback("on", "1", true);
        check(MibrWirelessMenu.available("wireless.usb") && MibrWirelessMenu.available("wireless.auto") && MibrWirelessMenu.available("wireless.forget")
            && MibrWirelessMenu.available("wireless.debug") && MibrWirelessMenu.available("wireless.logs"), "default capabilities: policy, forget, logs");
        for (int i = 0; i < cpWl.length; i++) check(MibrWirelessMenu.available(cpWl[i]), "switch on: " + cpWl[i]);
        check(!MibrWirelessMenu.available("wireless.keys") && !MibrWirelessMenu.available("wireless.padmode") && !MibrWirelessMenu.available("wireless.speed")
            && !MibrWirelessMenu.available("wireless.internet") && !MibrWirelessMenu.available("wireless.disconnect"), "not implemented yet: hidden");
        check(!MibrWirelessMenu.available("wireless_ctl") && !MibrWirelessMenu.available("wireless_net") && MibrWirelessMenu.available("wireless_diag"), "pages follow their rows");
        check("Neustart nötig".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "switch on, nothing applied");
        write(marker, "1\n");
        check("Status unbekannt".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "applied but no status file");

        // ready, everything reported
        status(st, "ready", "wlan", "", all, "", "");
        for (int i = 0; i < hidden.length; i++)
            if (!hidden[i].equals("wireless.disconnect")) check(MibrWirelessMenu.available(hidden[i]), "capable: " + hidden[i]);
        check(MibrWirelessMenu.available("wireless_ctl") && MibrWirelessMenu.available("wireless_net"), "pages with rows");
        check(!MibrWirelessMenu.available("wireless.disconnect"), "disconnect only while connected");
        check("Bereit, wartet auf iPhone".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), MibrWirelessStatus.text(true, MibrWirelessStatus.read()));
        check(": WLAN".equals(MibrWirelessMenu.suffix("wireless.phase")) && ": -".equals(MibrWirelessMenu.suffix("wireless.phone")) && ": -".equals(MibrWirelessMenu.suffix("wireless.channel")), "ready: phase only");
        status(st, "connected", "session", "Anna's iPhone", all, "11", "");
        check(MibrWirelessMenu.available("wireless.disconnect"), "disconnect while connected");
        check("Verbunden".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "connected text");
        check(": Sitzung".equals(MibrWirelessMenu.suffix("wireless.phase")) && ": Anna's iPhone".equals(MibrWirelessMenu.suffix("wireless.phone"))
            && ": 11".equals(MibrWirelessMenu.suffix("wireless.channel")) && ": -".equals(MibrWirelessMenu.suffix("wireless.error")), "connected rows");
        status(st, "connected", "streaming", "iPhone ..C3:F8", all, "6", "");
        check(": Streaming".equals(MibrWirelessMenu.suffix("wireless.phase")) && ": iPhone ..C3:F8".equals(MibrWirelessMenu.suffix("wireless.phone")) && ": 6".equals(MibrWirelessMenu.suffix("wireless.channel")), "streaming phase of a connected session");
        status(st, "connected", "bluetooth", "Name\u0001With\u001bControl", all, "11", "");
        check(": NameWithControl".equals(MibrWirelessMenu.suffix("wireless.phone")), "control characters never reach the menu");
        status(st, "connected", "iap2", "", all, "11", "");
        check(": iAP2".equals(MibrWirelessMenu.suffix("wireless.phase")) && ": -".equals(MibrWirelessMenu.suffix("wireless.phone")), "no name: dash");
        StringBuffer longName = new StringBuffer();
        for (int i = 0; i < 100; i++) longName.append('x');
        status(st, "connected", "session", longName.toString(), all, "11", "");
        check(MibrWirelessMenu.suffix("wireless.phone").length() == 2 + MibrWirelessStatus.NAME_MAX, "phone name is bounded");
        status(st, "error", "", "", all, "", "BT_PATCH_MISSING");
        check("Fehler".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "error text without the raw code (beta9: the code goes to the log)");
        check(": Fehler (siehe Log)".equals(MibrWirelessMenu.suffix("wireless.error")) && ": -".equals(MibrWirelessMenu.suffix("wireless.phase")), "error row");
        status(st, "starting", "bluetooth", "", all, "", "");
        check("Startet".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())) && ": Bluetooth".equals(MibrWirelessMenu.suffix("wireless.phase")), "starting text");
        // stale refreshed state is not trusted
        status(st, "connected", "session", "Phone", all, "11", "");
        st.setLastModified(System.currentTimeMillis() - 60000L);
        check("Status unbekannt".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())) && !MibrWirelessMenu.available("wireless.disconnect"), "stale status");
        check(": -".equals(MibrWirelessMenu.suffix("wireless.phone")) && ": -".equals(MibrWirelessMenu.suffix("wireless.phase")), "stale status shows no phone or phase");
        status(st, "stopped", "", "", all, "", "");
        st.setLastModified(System.currentTimeMillis() - 60000L);
        check("Gestoppt".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "a stopped state stays readable");
        // restart needed the other way round
        status(st, "ready", "wlan", "", all, "", "");
        marker.delete();
        check("Neustart nötig".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "switch on, marker off");
        write(marker, "1\n");
        // an oversized status file is ignored
        StringBuffer big = new StringBuffer();
        for (int i = 0; i < 300; i++) big.append("junk=xxxx\n");
        write(st, big.toString());
        check(!MibrWirelessStatus.read().present, "oversized status file is not read");

        // option rows: durable switches with their defaults, files and verbs
        int[] keys = {MibrPopupEditorModel.WL_USB, MibrPopupEditorModel.WL_AUTO, MibrPopupEditorModel.WL_KEYS, MibrPopupEditorModel.WL_INTERNET};
        String[] defaults = {"on", "on", "on", "off"}, files = {"usb", "auto", "keys", "internet"};
        for (int i = 0; i < keys.length; i++) {
            MibrDurableSwitch sw = MibrPopupEditorModel.durable(keys[i]);
            check(sw != null && MibrPopupEditorModel.durableCheck(keys[i]) && MibrPopupEditorModel.keyOf(sw) == keys[i], "durable checkbox " + i);
            check(sw.defaultValue().equals(defaults[i]) && sw.file.endsWith("/features/wireless-" + files[i] + ".conf"), "default and file " + files[i]);
            check(sw.verb.equals("WIRELESS_" + files[i].toUpperCase()) && sw.capability.equals("wireless_" + files[i]), "verb " + files[i]);
            check(sw.parseValue("MIBR_WIRELESS_" + files[i].toUpperCase() + "/1\nrevision=3\nvalue=" + ("on".equals(defaults[i]) ? "off" : "on") + "\n").equals("on".equals(defaults[i]) ? "off" : "on"), "file format " + files[i]);
        }
        int[] lists = {MibrPopupEditorModel.WL_PADMODE, MibrPopupEditorModel.WL_SPEED, MibrPopupEditorModel.WL_DEBUG};
        String[] ldef = {"cursor", "normal", "off"}, lfile = {"padmode", "speed", "debug"}, lbad = {"swipe", "warp", "loud"}, lok = {"dpad", "fast", "intense"};
        for (int i = 0; i < lists.length; i++) {
            MibrDurableSwitch sw = MibrPopupEditorModel.durable(lists[i]);
            check(sw != null && !MibrPopupEditorModel.durableCheck(lists[i]) && MibrPopupEditorModel.keyOf(sw) == lists[i], "durable list " + i);
            check(sw.defaultValue().equals(ldef[i]) && sw.file.endsWith("/features/wireless-" + lfile[i] + ".conf"), "list default and file " + lfile[i]);
            check(sw.verb.equals("WIRELESS_" + lfile[i].toUpperCase()), "list verb " + lfile[i]);
            check(sw.parseValue("MIBR_WIRELESS_" + lfile[i].toUpperCase() + "/1\nrevision=1\nvalue=" + lok[i] + "\n").equals(lok[i]), "list value " + lfile[i]);
            check(sw.parseValue("MIBR_WIRELESS_" + lfile[i].toUpperCase() + "/1\nrevision=1\nvalue=" + lbad[i] + "\n").equals(ldef[i]), "list falls back to the default on a foreign value " + lfile[i]);
        }
        check(MibrPopupEditorModel.durable(MibrPopupEditorModel.WL_SPEED).values.length == 4, "four cursor speeds");
        check(MibrV3Protocol.request("r2", "WIRELESS_SPEED_SET", new String[]{"value"}, new String[]{"fast"}, "a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4") != null, "option verbs pass the protocol");
        check(MibrV3Protocol.request("r1", "WIRELESS_CTL", new String[]{"verb"}, new String[]{"collect-logs"}, "a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4").startsWith("MIBR/3 r1 WIRELESS_CTL verb=collect-logs"), "WIRELESS_CTL is a protocol verb");

        // action rows: forget needs a second tap; without the broker session every action answers "not available"
        MibrWirelessMenu.perform("wireless.disconnect", null);
        check("nicht verfügbar".equals(MibrWirelessMenu.message("wireless.disconnect")), "disconnect needs the broker session");
        MibrWirelessMenu.perform("wireless.logs", null);
        check("nicht verfügbar".equals(MibrWirelessMenu.message("wireless.logs")), "logs need the broker session");
        MibrWirelessMenu.perform("wireless.forget", null);
        check("zur Bestätigung nochmal tippen".equals(MibrWirelessMenu.message("wireless.forget")), "first tap asks");
        MibrWirelessMenu.perform("wireless.forget", null);
        check("nicht verfügbar".equals(MibrWirelessMenu.message("wireless.forget")), "second tap acts (no session in the host test)");
        check(MibrWirelessMenu.suffix("wireless.forget").equals(": nicht verfügbar") && "wireless.disconnect".equals(MibrWirelessMenu.idForVerb("disconnect")), "suffix shows the outcome");
        MibrWirelessMenu.resetMessages();
        check(MibrWirelessMenu.suffix("wireless.status").startsWith(": "), "status suffix");

        MibrI18n.forced = "en_GB";
        marker.delete();
        check("Off".equals(MibrWirelessStatus.text(false, new MibrWirelessStatus.Info())), "english off");
        System.out.println("MibrWirelessMenuTest OK");
    }
}
