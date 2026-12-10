package de.mibr.hmi;

import org.dsi.ifc.carauxheatercooler.AuxHeaterCoolerErrorReason;
import org.dsi.ifc.carauxheatercooler.AuxHeaterCoolerTimer;
import org.dsi.ifc.carauxheatercooler.DSICarAuxHeaterCoolerListener;

/**
 * Listener object for the read-only auxiliary-heater source (MibrAuxHeaterSource). The real methods forward the raw OEM
 * values (state, on/off, remaining/running time, active timer, timers 1-3, default start mode, error reason) to the
 * source; every other method of the DSICarAuxHeaterCoolerListener is an empty stub.
 */
final class MibrAuxHeaterAdapter implements DSICarAuxHeaterCoolerListener {
    private final MibrAuxHeaterSource sink;
    MibrAuxHeaterAdapter(MibrAuxHeaterSource sink) { this.sink = sink; }

    public void updateAuxHeaterCoolerState(int v, int r) {
        try { sink.state(v, r); } catch (Throwable t) { sink.fail(t); }
    }
    public void updateAuxHeaterCoolerOnOff(boolean v, int r) {
        try { sink.onOff(v, r); } catch (Throwable t) { sink.fail(t); }
    }
    public void updateAuxHeaterCoolerRemainingTime(short v, int r) {
        try { sink.remainingTime(v, r); } catch (Throwable t) { sink.fail(t); }
    }
    public void updateAuxHeaterCoolerRunningTime(short v, int r) {
        try { sink.runningTime(v, r); } catch (Throwable t) { sink.fail(t); }
    }
    public void updateAuxHeaterCoolerActiveTimer(int v, int r) {
        try { sink.activeTimer(v, r); } catch (Throwable t) { sink.fail(t); }
    }
    public void updateAuxHeaterCoolerDefaultStartMode(int v, int r) {
        try { sink.startMode(v, r); } catch (Throwable t) { sink.fail(t); }
    }
    public void updateAuxHeaterCoolerTimer1(AuxHeaterCoolerTimer v, int r) { timer(1, v, r); }
    public void updateAuxHeaterCoolerTimer2(AuxHeaterCoolerTimer v, int r) { timer(2, v, r); }
    public void updateAuxHeaterCoolerTimer3(AuxHeaterCoolerTimer v, int r) { timer(3, v, r); }
    public void updateAuxHeaterCoolerErrorReason(AuxHeaterCoolerErrorReason v, int r) {
        try {
            if (v == null) sink.errorReason(null, r);
            else sink.errorReason(new int[] { v.batteryLow ? 1 : 0, v.fuelLow ? 1 : 0, v.heaterDefect ? 1 : 0,
                v.maxOperationTime ? 1 : 0 }, r);
        } catch (Throwable t) { sink.fail(t); }
    }
    /** Failed set request (e.g. 1005 = Timer1, 1004 = ActiveTimer): only code and requestId are kept (diagnosis). */
    public void asyncException(int code, String message, int requestId) {
        try { sink.asyncError(code, requestId); } catch (Throwable t) { sink.fail(t); }
    }
    private void timer(int n, AuxHeaterCoolerTimer v, int r) {
        try {
            if (v == null) sink.timer(n, null, r);
            else sink.timer(n, new int[] { v.hour, v.minute, v.dateMode, v.year, v.month, v.day }, r);
        } catch (Throwable t) { sink.fail(t); }
    }

    public void updateAuxHeaterCoolerViewOptions(org.dsi.ifc.carauxheatercooler.AuxHeaterCoolerViewOptions p0, int p1) { }
    public void updateAuxHeaterCoolerCurrentHeaterState(AuxHeaterCoolerErrorReason p0, int p1) { }
    public void updateAuxHeaterCoolerMode(int p0, int p1) { }
    public void updateAuxHeaterCoolerEngineHeater(boolean p0, int p1) { }
    public void acknowledgeAuxHeaterSetFactoryDefault(boolean p0) { }
    public void updateAuxHeaterCoolerPopup(int p0, int p1) { }
    public void updateAuxHeaterCoolerMode2(org.dsi.ifc.carauxheatercooler.AuxHeaterCoolerMode p0, int p1) { }
    public void updateAuxHeaterCoolerExtendedConditioning(org.dsi.ifc.carauxheatercooler.AuxHeaterCoolerExtendedConditioning p0, org.dsi.ifc.carauxheatercooler.AuxHeaterCoolerExtendedConditioning p1, int p2) { }
    public void updateAuxHeaterCoolerWindowHeating(boolean p0, boolean p1, int p2) { }
    public void updateAuxHeaterCoolerUnlockClimating(int p0, int p1) { }
    public void updateAuxHeaterCoolerTargetTemperature(org.dsi.ifc.global.CarBCTemperature p0, int p1) { }
    public void updateAuxHeaterCoolerAirQuality(boolean p0, boolean p1, int p2) { }
}
