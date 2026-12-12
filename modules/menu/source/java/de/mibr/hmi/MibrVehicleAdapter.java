package de.mibr.hmi;

import org.dsi.ifc.carvehiclestates.DSICarVehicleStatesListener;

/**
 * Listener object of the vehicle-values page (MibrVehicleSource). The empty methods only satisfy the DSI listener
 * interface DSICarVehicleStatesListener (method list taken from the interface definition of the MU1440 firmware).
 * The six real ones forward the raw structs to MibrVehicleSource, which never throws. There is deliberately no
 * DSICarKombi listener: a second registration there could displace the factory on-board computer's listener.
 */
final class MibrVehicleAdapter implements DSICarVehicleStatesListener {
    MibrVehicleAdapter() { }

    public void asyncException(int code, String message, int requestId) { }

    public void updateOilLevelViewOption(org.dsi.ifc.global.CarViewOption p0, int p1) { }
    public void updateOilLevelData(org.dsi.ifc.carvehiclestates.OilLevelData p0, int p1) { }
    public void updateVINViewOption(org.dsi.ifc.global.CarViewOption p0, int p1) { }
    public void updateVINData(String p0, int p1) { }
    public void updateKeyViewOption(org.dsi.ifc.global.CarViewOption p0, int p1) { }
    public void updateKeyData(org.dsi.ifc.carvehiclestates.KeyData p0, int p1) { }
    public void updateDrvSchoolSystem(boolean p0, int p1) { }
    public void updateVehicleInfoViewOptions(org.dsi.ifc.carvehiclestates.VehicleInfoViewOptions p0, int p1) { }
    public void updateDynamicVehicleInfoHighFrequentViewOptions(org.dsi.ifc.carvehiclestates.DynamicVehicleInfoHighFrequentViewOptions p0, int p1) { MibrVehicleSource.highOptions(p0, p1); }
    public void updateDynamicVehicleInfoMidFrequentViewOptions(org.dsi.ifc.carvehiclestates.DynamicVehicleInfoMidFrequentViewOptions p0, int p1) { MibrVehicleSource.midOptions(p0, p1); }
    public void updateDynamicVehicleInfoHighFrequent(org.dsi.ifc.carvehiclestates.DynamicVehicleInfoHighFrequent p0, int p1) { MibrVehicleSource.highFrequent(p0, p1); }
    public void updateDynamicVehicleInfoMidFrequent(org.dsi.ifc.carvehiclestates.DynamicVehicleInfoMidFrequent p0, int p1) { MibrVehicleSource.midFrequent(p0, p1); }
    public void updateSemiStaticVehicleDataViewOptions(org.dsi.ifc.carvehiclestates.SemiStaticDataViewOptions p0, int p1) { MibrVehicleSource.semiOptions(p0, p1); }
    public void updateSemiStaticVehicleData(org.dsi.ifc.carvehiclestates.SemiStaticVehicleData p0, int p1) { MibrVehicleSource.semiStatic(p0, p1); }
    public void updateDynamicVehicleInfoSCR(org.dsi.ifc.carvehiclestates.DynamicVehicleInfoSCR p0, int p1) { }
}
