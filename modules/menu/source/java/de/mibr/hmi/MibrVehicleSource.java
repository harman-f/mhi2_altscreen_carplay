package de.mibr.hmi;

import de.vw.mib.asl.framework.api.dsiproxy.DSIProxy;
import de.vw.mib.asl.framework.api.framework.ASLFrameworkFactory;
import de.vw.mib.asl.framework.api.dsiproxy.DSIProxyFactory;
import de.vw.mib.asl.internal.system.SystemAccessor;
import de.vw.mib.datapool.ASLDatapool;
import de.vw.mib.genericevents.Target;
import org.dsi.ifc.base.DSIListener;
import org.dsi.ifc.carvehiclestates.DSICarVehicleStates;
import org.dsi.ifc.carvehiclestates.DynamicVehicleInfoHighFrequent;
import org.dsi.ifc.carvehiclestates.DynamicVehicleInfoHighFrequentViewOptions;
import org.dsi.ifc.carvehiclestates.DynamicVehicleInfoMidFrequent;
import org.dsi.ifc.carvehiclestates.DynamicVehicleInfoMidFrequentViewOptions;
import org.dsi.ifc.carvehiclestates.SemiStaticDataViewOptions;
import org.dsi.ifc.carvehiclestates.SemiStaticVehicleData;
import org.dsi.ifc.global.CarBCSpeed;
import org.dsi.ifc.global.CarViewOption;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

/**
 * READ-ONLY DSI source of the menu page "Fahrzeugwerte" (MibrVehicleValues holds what it delivers). It listens to the
 * same stock DSI values the factory sport page uses, in the lsd JVM, only while the page is visible:
 * - DSICarVehicleStates attributes 12 and 13 (view options high/mid frequent), 14 (DynamicVehicleInfoHighFrequent),
 *   15 (DynamicVehicleInfoMidFrequent), 16 (semi-static view options), 17 (SemiStaticVehicleData),
 * Oil and coolant temperature: NO DSICarKombi registration of our own. MibrVstatusSource documents (vehicle
 * finding) that a second DSICarKombi registration never delivered anything and can displace the factory listener,
 * and the factory on-board computer must not be disturbed. Instead the values the factory on-board computer
 * (ASLCarBordComputerHsmTarget, dsiCarKombiUpdateBCOilTemperatureValue / ...CoolantTemperature) already publishes
 * are only READ from the ASL datapool (de.vw.mib.datapool.ASLDatapool, the OSGi service the HMI bundle registers,
 * looked up the way the factory navigation debug flags do it, through the ASL framework BundleContext): oil value
 * 10535, unit 10536 (0 Celsius, 1 Fahrenheit), valid 10537; coolant value 10538, unit 10539, valid 10540. Those are
 * public ASL ids, which ASLDatapool maps to its internal property ids (a ModelDatapool is addressed by those
 * internal ids and would be the wrong reader). Only the getInteger(id) / getBoolean(id) variants without default
 * are used: the variants with a default WRITE the default into the datapool when the id is unknown. The factory
 * clamps and sets "valid" false outside 50..150 (oil) / 50..130 (coolant) Celsius: valid false is the dash here.
 * The read runs on the HMI event thread (the thread that applies datapool updates) through the same
 * ViewEventDispatcher.invoke the menu already uses, once per page tick; no observer is registered and nothing is
 * written.
 * It never calls a set* or request* method on DSI. No network, no file, nothing written to flash. A callback only copies numbers into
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
    private static volatile boolean active;
    private static boolean gaveUp;

    private MibrVehicleSource() { }

    /** true: page visible, attach (once); false: page left, detach. Never throws. */
    static void setActive(boolean on) {
        try {
            synchronized (LOCK) {
                if (on) { attach(); pollDatapool(); } else detach();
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
        active = true;
        vehicle = v;
        v.setNotification(VEHICLE_ATTRS, (DSIListener) listener);
        MibrVehicleValues.shared().attached(true);
    }

    private static void detach() {
        active = false;
        DSICarVehicleStates v = vehicle;
        vehicle = null;
        gaveUp = false;
        MibrVehicleValues.shared().attached(false);
        if (listener == null) return;
        if (v != null) try { v.clearNotification(VEHICLE_ATTRS, (DSIListener) listener); } catch (Throwable ignored) { }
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

    /* ---- oil / coolant: read-only view of the factory on-board computer's ASL datapool values ---- */

    private static final String DATAPOOL_SERVICE = "de.vw.mib.datapool.ASLDatapool";
    /** ASLCarBordComputerListenerConstants: BC_OIL_TEMPERATURE_VALUE / _UNIT / OIL_TEMPERATURE_VALID. */
    private static final int OIL_VALUE = 10535, OIL_UNIT = 10536, OIL_VALID = 10537;
    /** BC_COOLANT_TEMPERATURE_VALUE / _UNIT / _VALID. */
    private static final int COOLANT_VALUE = 10538, COOLANT_UNIT = 10539, COOLANT_VALID = 10540;
    private static ASLDatapool datapool;
    private static volatile boolean pollQueued;

    /** Once per tick: queue one read on the HMI event thread (never two at a time). Never throws. */
    private static void pollDatapool() {
        try {
            if (pollQueued) return;
            pollQueued = true;
            de.vw.mib.widgets.internal.ServiceManager.eventDispatcher.invoke(new Runnable() {
                public void run() {
                    try { readDatapool(); } finally { pollQueued = false; }
                }
            });
        } catch (Throwable t) {
            pollQueued = false;
            publish(MibrVehicleValues.DP_NONE, MibrVehicleValues.DP_NONE);
        }
    }

    private static void readDatapool() {
        ASLDatapool dp = null;
        try { if (active) dp = datapool(); } catch (Throwable ignored) { }
        if (!active) return;
        if (dp == null) { publish(MibrVehicleValues.DP_NONE, MibrVehicleValues.DP_NONE); return; }
        publishOne(dp, MibrVehicleValues.OIL, OIL_VALUE, OIL_UNIT, OIL_VALID);
        publishOne(dp, MibrVehicleValues.COOLANT, COOLANT_VALUE, COOLANT_UNIT, COOLANT_VALID);
    }

    /** Reads one channel; any exception (unknown id: the datapool throws) means "not readable", never a number. */
    private static void publishOne(ASLDatapool dp, int ch, int valueId, int unitId, int validId) {
        int status = MibrVehicleValues.DP_NONE, value = 0, unit = 0;
        try {
            if (dp.getBoolean(validId)) {
                value = dp.getInteger(valueId);
                unit = dp.getInteger(unitId);
                status = MibrVehicleValues.DP_OK;
            } else {
                status = MibrVehicleValues.DP_INVALID;
            }
        } catch (Throwable ignored) { status = MibrVehicleValues.DP_NONE; }
        MibrVehicleValues.shared().datapool(ch, status, value, unit);
    }

    private static void publish(int oil, int coolant) {
        try {
            MibrVehicleValues.shared().datapool(MibrVehicleValues.OIL, oil, 0, 0);
            MibrVehicleValues.shared().datapool(MibrVehicleValues.COOLANT, coolant, 0, 0);
        } catch (Throwable ignored) { }
    }

    private static ASLDatapool datapool() {
        if (datapool != null) return datapool;
        BundleContext ctx = ASLFrameworkFactory.getASLFrameworkAPI().getServices().getBundleContext();
        ServiceReference ref = ctx == null ? null : ctx.getServiceReference(DATAPOOL_SERVICE);
        Object service = ref == null ? null : ctx.getService(ref);
        if (service instanceof ASLDatapool) datapool = (ASLDatapool) service;
        return datapool;
    }
}
