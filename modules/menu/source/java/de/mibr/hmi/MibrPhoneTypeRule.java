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
}
