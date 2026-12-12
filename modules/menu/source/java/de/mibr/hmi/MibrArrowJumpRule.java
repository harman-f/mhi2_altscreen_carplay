package de.mibr.hmi;

/**
 * OEM-free decision of the arrow jump (see MibrCarArrowGate): which right/left arrow event of the factory sport
 * carousel is taken over. Measured on the unit: top SM 553 has two states, 93 = gauges and 91 = stopwatch, left arrow =
 * event 1234000557, right arrow = 1234000556. Sport gauges > stopwatch > our page; on our page left (and Back) returns
 * to the stopwatch, right is passed to the factory SM (91 > 93, gauges).
 */
final class MibrArrowJumpRule {
    private MibrArrowJumpRule() { }

    static final int EV_RIGHT = 1234000556, EV_LEFT = 1234000557;
    static final int TOP_SM = 553, ST_STOPWATCH = 91, ST_GAUGES = 93;
    static final String PAGE_ID = "vehicle.values";
    static final int PASS = 0, OPEN = 1, CLOSE = 2;

    /** Looked at only after the event id matched, so the hot path of every other event is two int compares. */
    interface Env {
        /** Current state of top SM 553. May throw; the caller passes the event on then. */
        int state();
        boolean enabled();
        boolean pageAvailable();
    }

    static int decide(int eventId, boolean jumpPageOpen, Env env) {
        if (eventId == EV_RIGHT) {
            if (jumpPageOpen || env.state() != ST_STOPWATCH) return PASS;
            return env.enabled() && env.pageAvailable() ? OPEN : PASS;
        }
        if (eventId == EV_LEFT) {
            // Close even when the switch was turned off meanwhile: the SM still believes the stopwatch is shown.
            return jumpPageOpen && env.state() == ST_STOPWATCH ? CLOSE : PASS;
        }
        return PASS;
    }

    /** Short name of the factory stopwatch view (Csc); the statistics sub view (Cscsd) is not it. Name format unverified on the unit. */
    static boolean isStopwatchView(String shortName) {
        return shortName != null && shortName.startsWith("Csc") && !shortName.startsWith("Cscsd");
    }
}
