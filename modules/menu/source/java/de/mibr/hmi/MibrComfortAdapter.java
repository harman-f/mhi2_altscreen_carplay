package de.mibr.hmi;

import org.dsi.ifc.carcomfort.DSICarComfortListener;
import org.dsi.ifc.carcomfort.DoorLockingLockStatus;
import org.dsi.ifc.carcomfort.DoorLockingWindowStatus;

/**
 * Listener object for the read-only comfort source (MibrComfortSource). The two real methods forward the raw OEM
 * door-lock and window status to the source; every other method of the exact MU1440 DSICarComfortListener is an empty
 * stub (generated from the interface of lsd.jar, same approach as MibrVstatusAdapter).
 */
final class MibrComfortAdapter implements DSICarComfortListener {
    private final MibrComfortSource sink;
    MibrComfortAdapter(MibrComfortSource sink) { this.sink = sink; }

    public void updateDoorLockingLockStatus(DoorLockingLockStatus v, int r) {
        try {
            if (v == null) sink.lockStatus(null, r);
            else sink.lockStatus(new int[] { v.vehicleLockState, v.vehicleSafe ? 1 : 0, v.driverDoor, v.codriverDoor,
                v.fondDoorLeft, v.fondDoorRight, v.bootlid, v.hood, v.flap }, r);
        } catch (Throwable t) { sink.fail(t); }
    }
    public void updateDoorLockingWindowStatus(DoorLockingWindowStatus v, int r) {
        try {
            if (v == null) sink.windowStatus(null, r);
            else sink.windowStatus(new int[] { v.windowDriver, v.windowCodriver, v.windowFondLeft, v.windowFondRight, v.sunRoof }, r);
        } catch (Throwable t) { sink.fail(t); }
    }
    public void asyncException(int code, String message, int requestId) { }

    public void updateRGSViewOptions(org.dsi.ifc.carcomfort.RGSViewOptions p0, int p1) { }
    public void updateRGSBeltPretensionDataFront(org.dsi.ifc.carcomfort.RGSBeltPretensionData p0, int p1) { }
    public void updateRGSBeltPretensionDataRear(org.dsi.ifc.carcomfort.RGSBeltPretensionData p0, int p1) { }
    public void updateRGSPreCrashSystem(boolean p0, int p1) { }
    public void acknowledgeRgsSetFactoryDefault(boolean p0) { }
    public void updateRGSPreSenseSystem(boolean p0, int p1) { }
    public void updateRGSPreSenseWarning(int p0, int p1) { }
    public void updateRGSLocalHazardDetection(org.dsi.ifc.carcomfort.RGSLocalHazardDetection p0, int p1) { }
    public void updateDoorLockingViewOptions(org.dsi.ifc.carcomfort.DoorLockingViewOptions p0, int p1) { }
    public void updateDoorLockingMessage(org.dsi.ifc.carcomfort.DoorLockingMessage p0, int p1) { }
    public void updateDoorLockingComfortOpenSettings(org.dsi.ifc.carcomfort.DoorLockingComfortOpenSettings p0, int p1) { }
    public void updateDoorLockingTheftWarningSettings(org.dsi.ifc.carcomfort.DoorLockingTheftWarningSettings p0, int p1) { }
    public void updateDoorLockingClBootOpen(boolean p0, int p1) { }
    public void updateDoorLockingBootOpen(boolean p0, int p1) { }
    public void updateDoorLockingBootClose(boolean p0, int p1) { }
    public void updateDoorLockingUnlockingMode(int p0, int p1) { }
    public void updateDoorLockingAutoLock(int p0, int p1) { }
    public void updateDoorLockingAutoUnlock(boolean p0, int p1) { }
    public void updateDoorLockingClBootLock(boolean p0, int p1) { }
    public void updateDoorLockingMirrorProtection(boolean p0, int p1) { }
    public void updateDoorLockingConfirmation(boolean p0, int p1) { }
    public void updateDoorLockingRainClosing(boolean p0, int p1) { }
    public void updateDoorLockingRearBlind(org.dsi.ifc.carcomfort.DoorLockingRearBlind p0, int p1) { }
    public void acknowledgeDoorLockingSetFactoryDefault(boolean p0) { }
    public void acknowledgeDoorLockingRemoteLockUnlock(String p0, boolean p1) { }
    public void acknowledgeDoorLockingRemoteBlinking(boolean p0) { }
    public void acknowledgeDoorLockingRemoteHorn(boolean p0) { }
    public void receivedDoorLockingRemoteLockUnlockSignatureVerification(String p0) { }
    public void receivedDoorLockingRemoteLockUnlockAuthentification(String p0, int p1) { }
    public void responseDoorLockingUserListRA1(org.dsi.ifc.carcomfort.DoorLockingUserListUpdateInfo p0, org.dsi.ifc.carcomfort.DoorLockingUserListRA1[] p1) { }
    public void responseDoorLockingUserListRAF(org.dsi.ifc.carcomfort.DoorLockingUserListUpdateInfo p0, int[] p1) { }
    public void updateDoorLockingUserListUpdateInfo(org.dsi.ifc.carcomfort.DoorLockingUserListUpdateInfo p0, int p1) { }
    public void updateDoorLockingUserListTotalNumberOfElements(int p0, int p1) { }
    public void updateDoorLockingActiveUser(int p0, int p1) { }
    public void updateDoorLockingUserProfileOnOff(org.dsi.ifc.carcomfort.DoorLockingUserProfileOnOff p0, int p1) { }
    public void acknowledgeDoorLockingUserProfileControl(int p0, boolean p1) { }
    public void updateDoorLockingUserProfileControlProcessing(boolean p0, int p1, boolean p2, int p3) { }
    public void updateDoorLockingWindowAutoClose(boolean p0, int p1) { }
    public void updateDoorLockingBlindsControl(int p0, int p1) { }
    public void updateDoorLockingBlindsControlExtended(org.dsi.ifc.carcomfort.DoorLockingBootBlindState p0, int p1) { }
    public void updateDoorLockingLeftSideBlindControl(int p0, int p1) { }
    public void updateDoorLockingRightSideBlindControl(int p0, int p1) { }
    public void updateDoorLockingTurnIndRepeat(boolean p0, int p1) { }
    public void updateDoorLockingKeyless(boolean p0, int p1) { }
    public void updateWiperViewOptions(org.dsi.ifc.carcomfort.WiperViewOptions p0, int p1) { }
    public void updateWiperServicePosition(boolean p0, int p1) { }
    public void updateWiperRainSensorOnOff(boolean p0, int p1) { }
    public void updateWiperRainSensorConfig(int p0, int p1) { }
    public void updateWiperRearWiping(boolean p0, int p1) { }
    public void updateWiperTearsWiping(boolean p0, int p1) { }
    public void updateWiperWinterPosition(boolean p0, int p1) { }
    public void updateEasyEntrySteeringColumn(boolean p0, int p1) { }
    public void acknowledgeWiperSetFactoryDefault(boolean p0) { }
    public void updateUGDOViewOptions(org.dsi.ifc.carcomfort.UGDOViewOptions p0, int p1) { }
    public void updateUGDOLearningData(org.dsi.ifc.carcomfort.UGDOLearningData p0, int p1) { }
    public void updateUGDODestinationReached(org.dsi.ifc.carcomfort.UGDODestinationReached p0, int p1) { }
    public void updateUGDOOpenDoor(org.dsi.ifc.carcomfort.UGDOOpenDoor p0, int p1) { }
    public void updateUGDOContent(org.dsi.ifc.carcomfort.UGDOContent p0, int p1) { }
    public void updateUGDOVersionData(org.dsi.ifc.carcomfort.UGDOVersionData p0, int p1) { }
    public void acknowledgeUGDOSetFactoryDefault(boolean p0) { }
    public void updateUGDOButtonListUpdateInfo(org.dsi.ifc.carcomfort.UGDOButtonListUpdateInfo p0, int p1) { }
    public void updateUGDOButtonListTotalNumberOfElements(int p0, int p1) { }
    public void requestUGDOPopup(org.dsi.ifc.carcomfort.UGDOContent p0) { }
    public void acknowledgeUGDOPopup(org.dsi.ifc.carcomfort.UGDOContent p0) { }
    public void acknowledgeUGDODeleteButton(boolean p0) { }
    public void acknowledgeUGDOSynchronisation(org.dsi.ifc.carcomfort.UGDOSynchronisation p0) { }
    public void acknowledgeUGDOLearning(int p0, int p1) { }
    public void requestUGDOSynchronisation(org.dsi.ifc.carcomfort.UGDOSynchronisation p0) { }
    public void responseUGDOButtonListRA0(org.dsi.ifc.carcomfort.UGDOButtonListUpdateInfo p0, org.dsi.ifc.carcomfort.UGDOButtonListRA0[] p1) { }
    public void responseUGDOButtonListRA1(org.dsi.ifc.carcomfort.UGDOButtonListUpdateInfo p0, org.dsi.ifc.carcomfort.UGDOButtonListRA1[] p1) { }
    public void responseUGDOButtonListRA2(org.dsi.ifc.carcomfort.UGDOButtonListUpdateInfo p0, org.dsi.ifc.carcomfort.UGDOButtonListRA2[] p1) { }
    public void responseUGDOButtonListRA3(org.dsi.ifc.carcomfort.UGDOButtonListUpdateInfo p0, org.dsi.ifc.carcomfort.UGDOButtonListRA3[] p1) { }
    public void responseUGDOButtonListRA4(org.dsi.ifc.carcomfort.UGDOButtonListUpdateInfo p0, org.dsi.ifc.carcomfort.UGDOButtonListRA4[] p1) { }
    public void responseUGDOButtonListRA5(org.dsi.ifc.carcomfort.UGDOButtonListUpdateInfo p0, org.dsi.ifc.carcomfort.UGDOButtonListRA5[] p1) { }
    public void responseUGDOButtonListRAF(org.dsi.ifc.carcomfort.UGDOButtonListUpdateInfo p0, int[] p1) { }
    public void updateRDKViewOptions(org.dsi.ifc.carcomfort.RDKViewOptions p0, int p1) { }
    public void updateRDKSystemOnOff(boolean p0, int p1) { }
    public void updateRDKTireSetupTireList(org.dsi.ifc.carcomfort.RDKTireInfo[] p0, int p1) { }
    public void updateRDKTireSetupSelectedTire(int p0, int p1) { }
    public void updateRDKTireDisplay(org.dsi.ifc.carcomfort.RDKTireDisplayData p0, int p1) { }
    public void updateRDKSpeedLimit(int p0, int p1) { }
    public void responseRDKTireChanged(int p0) { }
    public void responseRDKPressureChanged(int p0) { }
    public void responseRDKLifeMonitoring() { }
    public void updateRDKPressureLevel(byte p0, int p1) { }
    public void acknowledgeRDKSetFactoryDefault(boolean p0) { }
    public void acknowledgeRDKPressureChanged(boolean p0) { }
    public void updateMirrorViewOptions(org.dsi.ifc.carcomfort.MirrorViewOptions p0, int p1) { }
    public void updateMirrorLowering(boolean p0, int p1) { }
    public void updateMirrorSyncAdjust(boolean p0, int p1) { }
    public void updateMirrorFolding(boolean p0, int p1) { }
    public void updateMirrorDimming(boolean p0, int p1) { }
    public void updateMirrorHeating(boolean p0, int p1) { }
    public void acknowledgeMirrorSetFactoryDefault(boolean p0) { }
    public void updateBrakeViewOptions(org.dsi.ifc.carcomfort.BrakeViewOptions p0, int p1) { }
    public void updateBrakeElectricalParking(boolean p0, int p1) { }
    public void updateBrakeAutoHold(int p0, int p1) { }
    public void updateBrakeEscMode(int p0, int p1) { }
    public void updateBrakeHdcMode(boolean p0, int p1) { }
    public void updateRDKDifferentialPressure(org.dsi.ifc.carcomfort.RDKWheelPressures p0, int p1) { }
    public void updateRDKResidualBatteryLifetime(org.dsi.ifc.carcomfort.RDKResidualBatteryLifetime p0, int p1) { }
    public void acknowledgeDoorLockingPrompt(int p0) { }
    public void requestDoorLockingPrompt(int p0) { }
    public void updateDoorLockingPromptContent(int p0, int p1) { }
}
