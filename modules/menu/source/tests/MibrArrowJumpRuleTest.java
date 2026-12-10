package de.mibr.hmi;

/** Arrow jump decision: only the exact event/state/switch/page combination is taken over. */
public final class MibrArrowJumpRuleTest {
    private static final class Env implements MibrArrowJumpRule.Env {
        int state = MibrArrowJumpRule.ST_STOPWATCH;
        boolean enabled = true, available = true, throwing;
        int stateReads, enabledReads, availableReads;
        public int state() { stateReads++; if (throwing) throw new IllegalStateException("sm"); return state; }
        public boolean enabled() { enabledReads++; return enabled; }
        public boolean pageAvailable() { availableReads++; return available; }
    }

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }

    public static void main(String[] args) {
        Env e = new Env();
        int R = MibrArrowJumpRule.EV_RIGHT, L = MibrArrowJumpRule.EV_LEFT;
        check(R == 1234000556 && L == 1234000557 && MibrArrowJumpRule.ST_STOPWATCH == 91 && MibrArrowJumpRule.TOP_SM == 553, "measured ids");
        check(MibrArrowJumpRule.decide(R, false, e) == MibrArrowJumpRule.OPEN, "right on the stopwatch opens");
        // everything else passes and does not even look at the environment
        Env quiet = new Env();
        int[] others = {0, -1, 386, 387, R - 1, R + 2, L + 1, 1234004261, Integer.MAX_VALUE};
        for (int i = 0; i < others.length; i++)
            check(MibrArrowJumpRule.decide(others[i], i % 2 == 0, quiet) == MibrArrowJumpRule.PASS, "other event " + others[i]);
        check(quiet.stateReads == 0 && quiet.enabledReads == 0 && quiet.availableReads == 0, "no environment access for other events");
        // right: wrong state
        e.state = MibrArrowJumpRule.ST_GAUGES;
        check(MibrArrowJumpRule.decide(R, false, e) == MibrArrowJumpRule.PASS, "right on the gauges is factory");
        e.state = 92;
        check(MibrArrowJumpRule.decide(R, false, e) == MibrArrowJumpRule.PASS, "right in another state is factory");
        e.state = MibrArrowJumpRule.ST_STOPWATCH;
        // right: switch off / page missing / already open
        e.enabled = false;
        check(MibrArrowJumpRule.decide(R, false, e) == MibrArrowJumpRule.PASS, "switch off");
        e.enabled = true; e.available = false;
        check(MibrArrowJumpRule.decide(R, false, e) == MibrArrowJumpRule.PASS, "page unavailable");
        e.available = true;
        check(MibrArrowJumpRule.decide(R, true, e) == MibrArrowJumpRule.PASS, "right on our page goes to the factory SM (stopwatch > gauges)");
        // left
        check(MibrArrowJumpRule.decide(L, false, e) == MibrArrowJumpRule.PASS, "left on the stopwatch is factory");
        check(MibrArrowJumpRule.decide(L, true, e) == MibrArrowJumpRule.CLOSE, "left on our page returns to the stopwatch");
        e.enabled = false;
        check(MibrArrowJumpRule.decide(L, true, e) == MibrArrowJumpRule.CLOSE, "left still closes when the switch was turned off meanwhile");
        e.enabled = true; e.state = MibrArrowJumpRule.ST_GAUGES;
        check(MibrArrowJumpRule.decide(L, true, e) == MibrArrowJumpRule.PASS, "left with a foreign SM state is factory");
        // a failing SM lookup surfaces to the caller, which passes the event on
        e.state = MibrArrowJumpRule.ST_STOPWATCH; e.throwing = true;
        boolean threw = false;
        try { MibrArrowJumpRule.decide(R, false, e); } catch (RuntimeException x) { threw = true; }
        check(threw, "state lookup failure is not swallowed by the rule");
        // view names
        check(MibrArrowJumpRule.isStopwatchView("Csc") && MibrArrowJumpRule.isStopwatchView("Csc_1A2B"), "stopwatch view names");
        check(!MibrArrowJumpRule.isStopwatchView("Cscsd") && !MibrArrowJumpRule.isStopwatchView("Csd") && !MibrArrowJumpRule.isStopwatchView(null)
              && !MibrArrowJumpRule.isStopwatchView("Sgm"), "other view names");
        System.out.println("MIBR_ARROW_JUMP_RULE_PASS");
    }
}
