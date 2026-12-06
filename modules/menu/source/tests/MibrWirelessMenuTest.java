package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

/** The wireless page: row visibility by module/switch/capabilities, status text, backend rows, action rows. */
public final class MibrWirelessMenuTest {
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); }
    static void write(File f, String text) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        out.write(text.getBytes("US-ASCII"));
        out.close();
    }
    static final class Fake implements MibrWirelessBackend {
        boolean ready = true, auto = true, memory = true, disconnected, disconnectWorks = true;
        public boolean ready() { return ready; }
        public boolean autoConnect() { return auto; }
        public boolean setAutoConnect(boolean on) { auto = on; return true; }
        public boolean rememberPhone() { return memory; }
        public boolean setRememberPhone(boolean on) { memory = on; return true; }
        public boolean disconnect() { disconnected = true; return disconnectWorks; }
    }
    static void status(File f, String state, String caps, String backend, String channel, String error) throws Exception {
        write(f, "state=" + state + "\nchannel=" + channel + "\nreceiver_pid=12\nbackend=" + backend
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
        String all = "auto,memory,disconnect,alt111,touch,cluster_keys,hotspot_auto,hotspot_internet,logs";

        // not installed: nothing of the module exists
        check(!MibrWirelessMenu.available("wireless_cp") && !MibrWirelessMenu.available("wireless"), "not installed");
        check(MibrWirelessMenu.available("expert.mode") && MibrWirelessMenu.available("advanced"), "other entries untouched");
        write(script, "x");
        check(MibrWirelessMenu.available("wireless_cp") && MibrWirelessMenu.available("wireless") && MibrWirelessMenu.available("wireless.hint"), "installed: page, switch row and note");
        // switch off (default): rows 2..12 hidden
        String[] below = {"wireless.status", "wireless.auto", "wireless.memory", "wireless.forget", "wireless.disconnect", "wireless.alt111",
            "wireless.touch", "wireless.touch.hint", "wireless.keys", "wireless.hotspot", "wireless.internet", "wireless.logs"};
        for (int i = 0; i < below.length; i++) check(!MibrWirelessMenu.available(below[i]), "hidden while off: " + below[i]);
        check("Aus".equals(MibrWirelessStatus.text(false, MibrWirelessStatus.read())), "status off");

        // switch on through the broker readback
        MibrDurableSwitch.WIRELESS.readback("on", "1", true);
        check(MibrWirelessMenu.available("wireless.status"), "status row with the switch on");
        // no status file yet: only the backend-neutral rows (options, logs)
        check(MibrWirelessMenu.available("wireless.alt111") && MibrWirelessMenu.available("wireless.logs") && MibrWirelessMenu.available("wireless.internet"), "options before the first status");
        check(!MibrWirelessMenu.available("wireless.auto") && !MibrWirelessMenu.available("wireless.memory") && !MibrWirelessMenu.available("wireless.disconnect"), "backend rows need a capability");
        check("Neustart nötig".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "switch on, nothing applied");
        write(marker, "1\n");
        check("Status unbekannt".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "applied but no status file");

        // ready, omonob capabilities (no forget)
        status(st, "ready", all, "omonob", "9", "");
        check(MibrWirelessMenu.available("wireless.auto") && MibrWirelessMenu.available("wireless.memory"), "backend rows with capability and adapter");
        check(!MibrWirelessMenu.available("wireless.forget"), "forget is not a capability of this backend");
        check(!MibrWirelessMenu.available("wireless.disconnect"), "disconnect only while connected");
        check("Bereit, wartet auf iPhone, Hotspot-Kanal 9".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), MibrWirelessStatus.text(true, MibrWirelessStatus.read()));
        status(st, "connected", all, "omonob", "11", "");
        check(MibrWirelessMenu.available("wireless.disconnect"), "disconnect while connected");
        check("Verbunden, Hotspot-Kanal 11".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "connected text");
        status(st, "error", all, "omonob", "", "UAP0_TIMEOUT");
        check("Fehler (UAP0_TIMEOUT)".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "error text");
        status(st, "starting", all, "omonob", "", "");
        check(MibrWirelessStatus.text(true, MibrWirelessStatus.read()).startsWith("Startet"), "starting text");
        // stale refreshed state is not trusted
        status(st, "connected", all, "omonob", "11", "");
        st.setLastModified(System.currentTimeMillis() - 60000L);
        check("Status unbekannt".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())) && !MibrWirelessMenu.available("wireless.disconnect"), "stale status");
        status(st, "stopped", all, "omonob", "", "");
        st.setLastModified(System.currentTimeMillis() - 60000L);
        check("Gestoppt".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "a stopped state stays readable");
        // restart needed the other way round
        status(st, "ready", all, "omonob", "9", "");
        marker.delete();
        check("Neustart nötig".equals(MibrWirelessStatus.text(true, MibrWirelessStatus.read())), "switch on, marker off");
        write(marker, "1\n");

        // a backend without a phone side and without these capabilities: rows hidden by the capabilities line
        status(st, "ready", "alt111,logs", "sourcebased", "6", "");
        check(!MibrWirelessMenu.available("wireless.auto") && !MibrWirelessMenu.available("wireless.touch") && !MibrWirelessMenu.available("wireless.touch.hint")
            && !MibrWirelessMenu.available("wireless.keys") && !MibrWirelessMenu.available("wireless.hotspot") && !MibrWirelessMenu.available("wireless.internet"), "capabilities hide rows");
        check(MibrWirelessMenu.available("wireless.alt111") && MibrWirelessMenu.available("wireless.logs"), "capable rows stay");
        // even with the capability a backend without adapter has no auto/memory/forget rows
        status(st, "ready", "auto,memory,forget,logs", "sourcebased", "6", "");
        check(!MibrWirelessMenu.available("wireless.auto") && !MibrWirelessMenu.available("wireless.forget"), "no adapter, no backend rows");
        // a backend that can forget
        Fake fake = new Fake();
        MibrWirelessMenu.forcedBackend = fake;
        status(st, "ready", "auto,memory,forget,disconnect,logs", "future", "6", "");
        check(MibrWirelessMenu.available("wireless.forget") && !MibrWirelessMenu.available("wireless.touch"), "forget with capability and adapter");

        // backend-owned checkboxes
        check(MibrWirelessMenu.backendReady() && MibrWirelessMenu.backendValue(MibrPopupEditorModel.WL_AUTO), "readback auto");
        check(MibrWirelessMenu.setBackend(MibrPopupEditorModel.WL_MEMORY, false) && !fake.memory && !MibrWirelessMenu.backendValue(MibrPopupEditorModel.WL_MEMORY), "set memory");
        fake.ready = false;
        MibrPopupEditorModel m = new MibrPopupEditorModel();
        check(m.liveViewGated(MibrPopupEditorModel.WL_AUTO), "grayed out while the backend is not loaded");
        check(MibrWirelessMenu.suffix("wireless.auto").equals(" (nach Neustart verfügbar)"), "suffix: " + MibrWirelessMenu.suffix("wireless.auto"));
        fake.ready = true;
        check(!m.liveViewGated(MibrPopupEditorModel.WL_AUTO) && MibrWirelessMenu.suffix("wireless.auto").length() == 0, "enabled again");
        m.setAvailable(true);
        m.readback(MibrPopupEditorModel.WL_AUTO, "on");
        check(m.directToggle(MibrPopupEditorModel.WL_AUTO) && m.toggle(MibrPopupEditorModel.WL_AUTO) && "off".equals(m.draft(MibrPopupEditorModel.WL_AUTO)), "toggle");
        check(MibrPopupEditorModel.backendCheck(MibrPopupEditorModel.WL_MEMORY) && MibrPopupEditorModel.durable(MibrPopupEditorModel.WL_AUTO) == null, "backend rows are not broker switches");

        // durable option rows
        int[] keys = {MibrPopupEditorModel.WL_ALT111, MibrPopupEditorModel.WL_TOUCH, MibrPopupEditorModel.WL_KEYS, MibrPopupEditorModel.WL_HOTSPOT, MibrPopupEditorModel.WL_INTERNET};
        String[] defaults = {"on", "off", "off", "on", "off"}, files = {"alt111", "touch", "keys", "hotspot", "internet"};
        for (int i = 0; i < keys.length; i++) {
            MibrDurableSwitch sw = MibrPopupEditorModel.durable(keys[i]);
            check(sw != null && MibrPopupEditorModel.durableCheck(keys[i]) && MibrPopupEditorModel.keyOf(sw) == keys[i], "durable checkbox " + i);
            check(sw.defaultValue().equals(defaults[i]) && sw.file.endsWith("/features/wireless-" + files[i] + ".conf"), "default and file " + files[i]);
            check(sw.verb.equals("WIRELESS_" + files[i].toUpperCase()) && sw.capability.equals("wireless_" + files[i]), "verb " + files[i]);
            check(sw.parseValue("MIBR_WIRELESS_" + files[i].toUpperCase() + "/1\nrevision=3\nvalue=" + ("on".equals(defaults[i]) ? "off" : "on") + "\n").equals("on".equals(defaults[i]) ? "off" : "on"), "file format " + files[i]);
        }
        check(MibrV3Protocol.request("r1", "WIRELESS_CTL", new String[]{"verb"}, new String[]{"collect-logs"}, "a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4").startsWith("MIBR/3 r1 WIRELESS_CTL verb=collect-logs"), "WIRELESS_CTL is a protocol verb");

        // action rows: forget needs a second tap, disconnect prefers the backend, logs and forget go to the broker
        final String[] sent = {null};
        MibrWirelessMenu.perform("wireless.disconnect", null);
        check(fake.disconnected && "getrennt".equals(MibrWirelessMenu.message("wireless.disconnect")), "disconnect through the adapter");
        fake.disconnectWorks = false;
        MibrWirelessMenu.perform("wireless.disconnect", null);
        check("nicht verfügbar".equals(MibrWirelessMenu.message("wireless.disconnect")), "fallback needs the broker session");
        MibrWirelessMenu.perform("wireless.logs", null);
        check("nicht verfügbar".equals(MibrWirelessMenu.message("wireless.logs")), "logs need the broker session");
        MibrWirelessMenu.perform("wireless.forget", null);
        check("zur Bestätigung nochmal tippen".equals(MibrWirelessMenu.message("wireless.forget")), "first tap asks");
        MibrWirelessMenu.perform("wireless.forget", null);
        check("nicht verfügbar".equals(MibrWirelessMenu.message("wireless.forget")), "second tap acts (no session in the host test)");
        check(MibrWirelessMenu.suffix("wireless.forget").equals(": nicht verfügbar") && "wireless.disconnect".equals(MibrWirelessMenu.idForVerb("disconnect")), "suffix shows the outcome");
        MibrWirelessMenu.resetMessages();
        MibrWirelessMenu.forcedBackend = null;
        check(MibrWirelessMenu.suffix("wireless.status").startsWith(": "), "status suffix");

        // the omonob adapter without the Omonob classes: not ready, never an exception
        MibrWirelessBackendOmonob omonob = new MibrWirelessBackendOmonob();
        check(!omonob.ready() && !omonob.autoConnect() && !omonob.setAutoConnect(true) && !omonob.disconnect(), "omonob adapter without its classes");

        MibrI18n.forced = "en_GB";
        marker.delete();
        check("Off".equals(MibrWirelessStatus.text(false, new MibrWirelessStatus.Info())), "english off");
        System.out.println("MibrWirelessMenuTest OK");
    }
}
