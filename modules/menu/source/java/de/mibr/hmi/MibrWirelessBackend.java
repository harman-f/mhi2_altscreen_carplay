package de.mibr.hmi;

/**
 * What the wireless menu page needs from the receiver behind the module, and nothing more. The page itself never
 * names a concrete receiver: the status file of the module says which backend runs ("backend=") and what it can do
 * ("capabilities="); {@link MibrWirelessMenu} picks the adapter that implements this interface for that name.
 * Everything a backend does inside the HMI process (its own settings, its own session) lives in its adapter only.
 */
interface MibrWirelessBackend {
    /** The backend's HMI side is loaded and can be used right now (false: the row is shown grayed out). */
    boolean ready();
    boolean autoConnect();
    boolean setAutoConnect(boolean on);
    boolean rememberPhone();
    boolean setRememberPhone(boolean on);
    /** End the running session. False when the backend could not do it here (the caller asks the control script). */
    boolean disconnect();
}
