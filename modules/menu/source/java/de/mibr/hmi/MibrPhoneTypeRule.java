package de.mibr.hmi;

/**
 * beta10.3 (F17): what the telephone control unit is told about the smartphone connection type. Java 1.2, no state.
 * Mode vehicle: CarPlay is hidden from the unit (answer none). Mode carplay: the stock answer, except that a wireless CarPlay session
 * (module status connected) counts as CarPlay for the unit even when the stock type says none: the bridge drops the Bluetooth link after
 * Wi-Fi auth, so the stock side sees no phone and the cluster asks to connect one. Every other caller gets the stock answer.
 */
final class MibrPhoneTypeRule {
    static final int NONE = 0, CARPLAY = 2;
    private MibrPhoneTypeRule() { }
    static int decide(int stockType, boolean hideCarPlay, boolean wirelessSession, boolean telephoneUnit) {
        if (stockType == CARPLAY) return hideCarPlay && telephoneUnit ? NONE : stockType;
        if (!hideCarPlay && telephoneUnit && wirelessSession) return CARPLAY;
        return stockType;
    }

    /**
     * Hard rule (beta10.3): the stock behaviour on CarPlay connect moves the SIM to data only and makes the paired phone's Bluetooth HFP the one
     * telephone (the cockpit phone needs it for calls and contacts). Putting the SIM back to voice demotes the HFP phone, so this worker acts ONLY
     * when the owner explicitly chose sim_mode_on_carplay = keep, never because of cockpit_phone_mode.
     */
    static boolean simFallbackFor(String simModeOnCarPlay, boolean vehicle) {
        return "keep".equals(simModeOnCarPlay);
    }
}
