package de.mibr.hmi;

import de.vw.mib.asl.framework.api.dsiproxy.DSIProxy;
import de.vw.mib.asl.framework.api.dsiproxy.DSIProxyFactory;
import de.vw.mib.asl.internal.system.SystemAccessor;
import de.vw.mib.genericevents.Target;
import org.dsi.ifc.base.DSIListener;
import org.dsi.ifc.carkombi.BCViewOptions;
import org.dsi.ifc.carkombi.DSICarKombi;
import org.dsi.ifc.carvehiclestates.DSICarVehicleStates;
import org.dsi.ifc.carvehiclestates.DynamicVehicleInfoHighFrequent;
import org.dsi.ifc.carvehiclestates.DynamicVehicleInfoHighFrequentViewOptions;
import org.dsi.ifc.carvehiclestates.DynamicVehicleInfoMidFrequent;
import org.dsi.ifc.carvehiclestates.DynamicVehicleInfoMidFrequentViewOptions;
import org.dsi.ifc.carvehiclestates.SemiStaticDataViewOptions;
import org.dsi.ifc.carvehiclestates.SemiStaticVehicleData;
import org.dsi.ifc.global.CarBCSpeed;
import org.dsi.ifc.global.CarBCTemperature;
import org.dsi.ifc.global.CarViewOption;

/**
 * READ-ONLY DSI source of the menu page "Fahrzeugwerte" (MibrVehicleValues holds what it delivers). It listens to the
 * same stock DSI values the factory sport page uses, in the lsd JVM, only while the page is visible:
 * - DSICarVehicleStates attributes 12 and 13 (view options high/mid frequent), 14 (DynamicVehicleInfoHighFrequent),
 *   15 (DynamicVehicleInfoMidFrequent), 16 (semi-static view options), 17 (SemiStaticVehicleData),
 * - DSICarKombi attribute 4 (BCViewOptions); once its oilTemperatureValue / coolantTemperature option exists
 *   (state not 0, as the stock on-board computer does) also attribute 64 (oil) / 63 (coolant), which is where the
 *   stock sport tubes get oil and coolant from.
 * It never calls a set* or request* method (in particular not DSICarKombi.setBCOilTemperature, which would change a
 * cluster setting). No network, no file, nothing written to flash. A callback only copies numbers into
 * MibrVehicleValues and never throws; any failure ends the attempt, shows "error (class)" on the page and leaves
 * the HMI untouched. setActive(true) is called on every page tick (cheap once attached), setActive(false) when the
 * page is left or the menu closes; both only from the menu refresh thread.
 */
final class MibrVehicleSource {
    private static final int[] VEHICLE_ATTRS = {
        DSICarVehicleStates.ATTR_DYNAMICVEHICLEINFOHIGHFREQUENTVIEWOPTIONS,
        DSICarVehicleStates.ATTR_DYNAMICVEHICLEINFOMIDFREQUENTVIEWOPTIONS,
        DSICarVehicleStates.ATTR_DYNAMICVEHICLEINFOHIGHFREQUENT,
        DSICarVehicleStates.ATTR_DYNAMICVEHICLEINFOMIDFREQUENT,
        DSICarVehicleStates.ATTR_SEMISTATICVEHICLEDATAVIEWOPTIONS,
        DSICarVehicleStates.ATTR_SEMISTATICVEHICLEDATA };
    private static final Object LOCK = new Object();
    private static MibrVehicleAdapter listener;
    private static DSICarVehicleStates vehicle;
    private static DSICarKombi kombi;
    private static volatile boolean active;
    private static boolean gaveUp;
    private static boolean oilOn, coolantOn;

    private MibrVehicleSource() { }

    /** true: page visible, attach (once); false: page left, detach. Never throws. */
    static void setActive(boolean on) {
        try {
            synchronized (LOCK) {
                if (on) attach(); else detach();
            }
        } catch (Throwable t) {
            active = false;
            MibrVehicleValues.shared().failed(t.getClass().getName());
            try { detach(); } catch (Throwable ignored) { }
            gaveUp = true;
        }
    }

    private static void attach() {
        if (vehicle != null || gaveUp) return;
        MibrVehicleValues.shared().open();
        DSIProxy proxy = DSIProxyFactory.getDSIProxyAPI().getDSIProxy();
        Target owner = SystemAccessor.getVehicleStatesTarget();
        if (proxy == null || owner == null) return;         /* not up yet: tried again on the next tick */
        DSICarVehicleStates v = (DSICarVehicleStates) proxy.getService(owner, DSICarVehicleStates.class);
        if (v == null) return;
        if (listener == null) listener = new MibrVehicleAdapter();
        DSICarKombi k = null;
        try { k = (DSICarKombi) proxy.getService(owner, DSICarKombi.class); } catch (Throwable ignored) { }
        active = true;
        vehicle = v;
        v.setNotification(VEHICLE_ATTRS, (DSIListener) listener);
        if (k != null) {
            kombi = k;
            try { k.setNotification(DSICarKombi.ATTR_BCVIEWOPTIONS, (DSIListener) listener); } catch (Throwable ignored) { }
        }
        MibrVehicleValues.shared().attached(true);
    }

    private static void detach() {
        active = false;
        DSICarVehicleStates v = vehicle;
        DSICarKombi k = kombi;
        vehicle = null;
        kombi = null;
        oilOn = false;
        coolantOn = false;
        gaveUp = false;
        MibrVehicleValues.shared().attached(false);
        if (listener == null) return;
        if (v != null) try { v.clearNotification(VEHICLE_ATTRS, (DSIListener) listener); } catch (Throwable ignored) { }
        if (k != null) {
            try { k.clearNotification(new int[] { DSICarKombi.ATTR_BCVIEWOPTIONS, DSICarKombi.ATTR_BCOILTEMPERATUREVALUE,
                DSICarKombi.ATTR_BCCOOLANTTEMPERATURE }, (DSIListener) listener); } catch (Throwable ignored) { }
        }
    }

    /* ---- callbacks from MibrVehicleAdapter (any thread); tiny, never throw ---- */

    private static int state(CarViewOption o, int result) {
        return o == null || result != MibrVehicleValues.RESULT_VALID ? -1 : o.state;
    }

    static void highOptions(DynamicVehicleInfoHighFrequentViewOptions o, int result) {
        try {
            if (!active || o == null) return;
            MibrVehicleValues.shared().highOptions(state(o.engineSpeed, result), state(o.vehicleSpeed, result),
                state(o.absChargingAirPressure, result), state(o.currentOutputPower, result),
                state(o.currentTorque, result), state(o.longitudinalAcceleration, result),
                state(o.lateralAcceleration, result), state(o.acceleratorPosition, result));
        } catch (Throwable ignored) { }
    }

    static void midOptions(DynamicVehicleInfoMidFrequentViewOptions o, int result) {
        try {
            if (!active || o == null) return;
            MibrVehicleValues.shared().midOptions(state(o.currentGear, result), state(o.automaticGearShiftTransMode, result));
        } catch (Throwable ignored) { }
    }

    static void highFrequent(DynamicVehicleInfoHighFrequent v, int result) {
        try {
            if (!active || v == null) return;
            CarBCSpeed s = v.vehicleSpeed;
            MibrVehicleValues.shared().highFrequent(result, System.currentTimeMillis(), v.engineSpeed,
                v.longitudinalAcceleration, v.lateralAcceleration, v.absChargingAirPressure, v.currentOutputPower,
                v.currentTorque, v.acceleratorPosition, s == null ? 0f : s.speedValue,
                s == null ? 0 : s.speedValueState, s == null ? 0 : s.speedUnit);
        } catch (Throwable ignored) { }
    }

    static void midFrequent(DynamicVehicleInfoMidFrequent v, int result) {
        try {
            if (!active || v == null) return;
            MibrVehicleValues.shared().midFrequent(result, System.currentTimeMillis(), v.currentGear,
                v.automaticGearShiftTransMode);
        } catch (Throwable ignored) { }
    }

    static void semiOptions(SemiStaticDataViewOptions o, int result) {
        try {
            if (!active || o == null) return;
            MibrVehicleValues.shared().semiOptions(state(o.maxOutputPower, result));
        } catch (Throwable ignored) { }
    }

    static void semiStatic(SemiStaticVehicleData v, int result) {
        try {
            if (!active || v == null) return;
            MibrVehicleValues.shared().semiStatic(result, System.currentTimeMillis(), v.maxOutputPower);
        } catch (Throwable ignored) { }
    }

    /** Like the stock on-board computer: attributes 64/63 are subscribed once their option is not 0, and cleared again. */
    static void kombiOptions(BCViewOptions o, int result) {
        try {
            if (!active || o == null) return;
            MibrVehicleValues.shared().kombiOptions(state(o.oilTemperatureValue, result), state(o.coolantTemperature, result));
            DSICarKombi k = kombi;
            if (k == null || listener == null) return;
            boolean wantOil = o.oilTemperatureValue != null && o.oilTemperatureValue.state != 0;
            boolean wantCoolant = o.coolantTemperature != null && o.coolantTemperature.state != 0;
            if (wantOil != oilOn) {
                oilOn = wantOil;
                if (wantOil) k.setNotification(DSICarKombi.ATTR_BCOILTEMPERATUREVALUE, (DSIListener) listener);
                else k.clearNotification(DSICarKombi.ATTR_BCOILTEMPERATUREVALUE, (DSIListener) listener);
            }
            if (wantCoolant != coolantOn) {
                coolantOn = wantCoolant;
                if (wantCoolant) k.setNotification(DSICarKombi.ATTR_BCCOOLANTTEMPERATURE, (DSIListener) listener);
                else k.clearNotification(DSICarKombi.ATTR_BCCOOLANTTEMPERATURE, (DSIListener) listener);
            }
        } catch (Throwable ignored) { }
    }

    static void oil(CarBCTemperature t, int result) { temperature(MibrVehicleValues.OIL, t, result); }

    static void coolant(CarBCTemperature t, int result) { temperature(MibrVehicleValues.COOLANT, t, result); }

    private static void temperature(int ch, CarBCTemperature t, int result) {
        try {
            if (!active || t == null) return;
            MibrVehicleValues.shared().temperature(ch, result, System.currentTimeMillis(), t.state,
                t.temperatureValue, t.temperatureUnit);
        } catch (Throwable ignored) { }
    }
}
