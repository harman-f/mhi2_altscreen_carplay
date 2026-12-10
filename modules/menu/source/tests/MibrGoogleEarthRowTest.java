package de.mibr.hmi;

import java.io.File;
import java.io.FileOutputStream;

/** Host test of the optional Google Earth row (beta4): visible only with the gate JAR, durable on/off checkbox, default off. */
public final class MibrGoogleEarthRowTest {
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); }
    public static void main(String[] a) throws Exception {
        String saved = MibrMenuFunctions.googleEarthGate;
        File gate = File.createTempFile("MIBR-GoogleEarthGate", ".jar");
        gate.delete();
        MibrMenuFunctions.googleEarthGate = gate.getPath();
        check(!MibrMenuFunctions.available("google.earth"), "no gate JAR: the row does not exist");
        FileOutputStream o = new FileOutputStream(gate);
        o.write(1);
        o.close();
        check(MibrMenuFunctions.available("google.earth"), "gate JAR present: the row exists");
        check(MibrMenuFunctions.available("nav.fuelprices") && MibrMenuFunctions.available("google.streetview"), "gate JAR present: fuel prices and Street View rows exist");
        gate.delete();
        check(!MibrMenuFunctions.available("google.earth"), "gate JAR removed: the row is gone again");
        check(!MibrMenuFunctions.available("nav.fuelprices") && !MibrMenuFunctions.available("google.streetview"), "gate JAR removed: fuel prices and Street View rows are gone");
        check("off".equals(MibrDurableSwitch.NAV_FUELPRICES.defaultValue()) && "off".equals(MibrDurableSwitch.GOOGLE_STREETVIEW.defaultValue()), "both gate switches default off");
        check("on".equals(MibrDurableSwitch.TELEMETRY_TRAFFIC.defaultValue()) && "on".equals(MibrDurableSwitch.TELEMETRY_TRAFFIC_TFP.defaultValue()), "traffic switches default on");
        MibrMenuFunctions.googleEarthGate = saved;
        check("/mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar".equals(saved), "production gate path");
        int key = MibrMenuFunctions.key("google.earth");
        check(key == MibrPopupEditorModel.GOOGLE_EARTH && MibrPopupEditorModel.isVirtual(key), "catalog id maps to the virtual row");
        check(MibrPopupEditorModel.durable(key) == MibrDurableSwitch.GOOGLE_EARTH && MibrPopupEditorModel.keyOf(MibrDurableSwitch.GOOGLE_EARTH) == key,
              "row is backed by the durable switch");
        check(MibrPopupEditorModel.durableCheck(key), "checkbox row");
        check("off".equals(MibrDurableSwitch.GOOGLE_EARTH.defaultValue()), "default off");
        check("/mnt/app/root/mibr/config/features/google-earth.conf".equals(MibrDurableSwitch.GOOGLE_EARTH.file), "switch file");
        check("GOOGLE_EARTH".equals(MibrDurableSwitch.GOOGLE_EARTH.verb) && "google_earth_enabled".equals(MibrDurableSwitch.GOOGLE_EARTH.capability), "verb and capability");
        boolean known = false;
        for (int i = 0; i < MibrMenuCatalog.IDS.length; i++) if ("google.earth".equals(MibrMenuCatalog.IDS[i])) known = true;
        check(known, "catalog row");
        // effective state while the switch file is missing (display only): Earth = presence file, SSH = telemetry.json
        String savedPresence = MibrDurableSwitch.earthPresence, savedJson = MibrDurableSwitch.telemetryJson;
        File presence = File.createTempFile("google_earth_enabled", ".flag");
        MibrDurableSwitch.earthPresence = presence.getPath();
        MibrDurableSwitch e = MibrDurableSwitch.GOOGLE_EARTH;
        e.readback("off", "0", true, "DEFAULT");
        check("on".equals(e.value()), "no switch file but the gate's presence file: shown on");
        e.readback("off", "0", true, "VERIFIED");
        check("off".equals(e.value()), "a stored off wins over the presence file");
        check("on".equals(e.persistedValue()), "no broker session, no switch file, presence file: on");
        presence.delete();
        e.readback("off", "0", true, "DEFAULT");
        check("off".equals(e.value()) && "off".equals(e.persistedValue()), "neither file: off");
        MibrDurableSwitch.earthPresence = savedPresence;
        check(MibrDurableSwitch.sshFromJson("{\"ssh_forward\": {\"enabled\": true, \"port\": 22}}").equals("on")
              && MibrDurableSwitch.sshFromJson("{\"ssh_forward\":{\"enabled\":false}}").equals("off")
              && MibrDurableSwitch.sshFromJson("{\"ssh_forward\":{\"port\":22},\"x\":{\"enabled\":true}}") == null
              && MibrDurableSwitch.sshFromJson("{\"a\":1}") == null && MibrDurableSwitch.sshFromJson(null) == null, "ssh_forward.enabled parser");
        File json = File.createTempFile("telemetry", ".json");
        FileOutputStream jo = new FileOutputStream(json);
        jo.write("{\"ssh_forward\":{\"enabled\":true}}".getBytes("US-ASCII"));
        jo.close();
        MibrDurableSwitch.telemetryJson = json.getPath();
        MibrDurableSwitch s = MibrDurableSwitch.TELEMETRY_SSH;
        s.readback("off", "0", true, "DEFAULT");
        check("on".equals(s.value()), "ssh switch file missing, telemetry.json says on: shown on");
        s.readback("off", "3", true, "VERIFIED");
        check("off".equals(s.value()), "ssh switch file present: its value wins");
        json.delete();
        s.readback("off", "0", true, "DEFAULT");
        check("off".equals(s.value()), "no json: default");
        MibrDurableSwitch.telemetryJson = savedJson;
        System.out.println("GOOGLE_EARTH_ROW_TEST=PASS");
    }
}
