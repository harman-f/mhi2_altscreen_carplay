/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Listener objects for the read-only Bluetooth wake source (MibrBtWakeSource): DSIBluetoothListener and
 * DSIPowerManagementListener. Only updateTrustedDevices, updateBTState, updatePowerManagementState and
 * updateClampSignal do anything (they forward to the source); every other method is an empty stub.
 *
 * The method lists follow the interfaces as LuKa's CarPlayBtProfileGuard implements them (mib2q-carplay-rgi, pinned
 * commit bfc8da9, GPL-3.0, Copyright (c) 2026 LuKa (@LuKa_dev)). The exact MU1440 interfaces are in lsd.jar, which this
 * repository does not hold: tools/verify_dsi_listener_stubs.py compares this file with `javap` output of that jar and
 * fails on any missing method (CaneTLOTW/M.I.B._Research#194, beta10-hybrid).
 */
package de.mibr.hmi;

import org.dsi.ifc.bluetooth.DSIBluetoothListener;
import org.dsi.ifc.bluetooth.DiscoveredDevice;
import org.dsi.ifc.bluetooth.MasterRoleRequestStruct;
import org.dsi.ifc.bluetooth.PasskeyStateStruct;
import org.dsi.ifc.bluetooth.ReconnectInfo;
import org.dsi.ifc.bluetooth.RequestIncomingService;
import org.dsi.ifc.bluetooth.ServiceRequestStateStruct;
import org.dsi.ifc.bluetooth.TrustedDevice;
import org.dsi.ifc.powermanagement.ClampSignal;
import org.dsi.ifc.powermanagement.DSIPowerManagementListener;

final class MibrBtWakeAdapter implements DSIBluetoothListener {
    private final MibrBtWakeSource sink;
    MibrBtWakeAdapter(MibrBtWakeSource sink) { this.sink = sink; }

    public void updateTrustedDevices(TrustedDevice[] devices, int validFlag) {
        try {
            if (devices == null) { sink.trusted(null, null, validFlag); return; }
            String[] addr = new String[devices.length];
            int[] active = new int[devices.length];
            for (int i = 0; i < devices.length; i++) {
                if (devices[i] == null) continue;
                addr[i] = devices[i].getDeviceAddress();
                active[i] = devices[i].getActiveServiceTypes();
            }
            sink.trusted(addr, active, validFlag);
        } catch (Throwable t) { sink.fail(t); }
    }
    public void updateBTState(int state, int validFlag) {
        try { sink.btState(state, validFlag); } catch (Throwable t) { sink.fail(t); }
    }
    public void asyncException(int errorCode, String errorMsg, int requestType) { }
    public void updateIncomingServiceRequest(RequestIncomingService req, int validFlag) { }
    public void responseAbortConnectService(int result) { }
    public void responseAbortInquiry(int result) { }
    public void responseAcceptIncomingServiceRequest(int result) { }
    public void responseConnectService(String addr, String name, int svc, int inst, int result) { }
    public void responseConnectServiceToInstance(String addr, String name, int svc, int inst, int result) { }
    public void responseDisconnectService(String addr, int svc, int result) { }
    public void responseGetServices(String addr, String name, int svcs, int result) { }
    public void responseInquiry(int result, int count) { }
    public void responsePasskeyResponse(String addr, String name, int result) { }
    public void responseRemoveAuthentication(String addr, String name, int result) { }
    public void responseRestoreFactorySettings(int result) { }
    public void responseSetA2DPUserSetting(int result) { }
    public void responseSetAccessibleMode(int result) { }
    public void responseSwitchBTState(int result) { }
    public void removeAuthenticationNoSupport(String addr, String name) { }
    public void updateAccessibleMode(int mode, boolean discoverable, int validFlag) { }
    public void updateDiscoveredDevices(DiscoveredDevice dev, int validFlag) { }
    public void updateHUCandBTHSState(int state, int validFlag) { }
    public void updateMasterRoleRequestError(MasterRoleRequestStruct s, int validFlag) { }
    public void updatePasskeyState(PasskeyStateStruct s, int validFlag) { }
    public void updateReconnectIndicator(ReconnectInfo info, int validFlag) { }
    public void updateServiceRequestState(ServiceRequestStateStruct s, int validFlag) { }
    public void updateSupportedBTProfiles(int profiles, int validFlag) { }
    public void updateUserFriendlyName(String name, int validFlag) { }
    public void updateA2DPUserSetting(boolean enabled, int validFlag) { }
    public void updatePriorizedDeviceReconnect(boolean active, String addr, int validFlag) { }
    public void deviceDisonnectionInfo(String addr, String name, int reason) { }
    public void serviceRejectNoSupport(String addr, String name) { }
    public void responseReconnectSuspend(int result) { }
    public void responseSetPriorizedDeviceReconnect(int result) { }

    /** DSIPowerManagementListener part, a separate object so the two services keep separate listeners. */
    static final class Power implements DSIPowerManagementListener {
        private final MibrBtWakeSource sink;
        Power(MibrBtWakeSource sink) { this.sink = sink; }

        public void updatePowerManagementState(int state, int stateInfo, int validFlag) {
            try { sink.powerState(state, validFlag); } catch (Throwable t) { sink.fail(t); }
        }
        public void updateClampSignal(ClampSignal clampSignal, int validFlag) {
            try { sink.clamp(clampSignal == null ? -1 : (clampSignal.isClampS() ? 1 : 0), validFlag); } catch (Throwable t) { sink.fail(t); }
        }
        public void updatePowerManagementStateRight(int state, int stateInfo, int validFlag) { }
        public void updateBEMState(int state, int validFlag) { }
        public void updateTelMaxPopup(boolean show, int validFlag) { }
        public void updateTStandbyPopup(boolean show, int validFlag) { }
        public void updateRVCActive(boolean active, int validFlag) { }
        public void updateChildLockState(int state, int validFlag) { }
        public void updateLastOn(int time, int validFlag) { }
        public void updateSplashScreenAnimation(int anim, int validFlag) { }
        public void asyncException(int errorCode, String errorMsg, int requestType) { }
    }
}
