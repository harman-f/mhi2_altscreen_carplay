package de.mibr.hmi;

import de.vw.mib.event.HMIEvent;
import de.vw.mib.event.StartupEvent;
import de.vw.mib.event.Event;
import de.vw.mib.event.consumer.StatemachineManagerEventConsumer;
import de.vw.mib.sm.internal.ServiceManagerStatemachine;

/**
 * Arrow jump: wraps the factory statemachine event consumer (field de.vw.mib.event.internal.ServiceManager.statemachineManager)
 * and takes over exactly one event: right arrow on the factory stopwatch page opens our page "Fahrzeugwerte". On our page the
 * left arrow returns to the stopwatch. Everything else, and every failure, goes to the original consumer unchanged.
 * Hot path: no I/O, no lock, no allocation; the switch and the menu are looked at only for a matching arrow event.
 * Rule and ids: MibrArrowJumpRule. Not host-testable (OEM types).
 */
public final class MibrCarArrowGate implements StatemachineManagerEventConsumer {
    private static final int MAX_FAILURES = 2;
    private static MibrCarArrowGate gate;
    /** Our page was requested by the jump and is not closed yet (set on the HMI event thread, cleared on close). */
    private static volatile boolean jumpPageOpen;
    private static volatile int failures;

    private final StatemachineManagerEventConsumer original;
    private volatile boolean active = true;

    private static final MibrArrowJumpRule.Env ENV = new MibrArrowJumpRule.Env() {
        public int state() {
            return ServiceManagerStatemachine.statemachineManager.getCurrentStateIdForTopSmId(MibrArrowJumpRule.TOP_SM);
        }
        public boolean enabled() {
            return failures < MAX_FAILURES && "on".equals(MibrDurableSwitch.VEHICLE_ARROW_JUMP.persistedValue());
        }
        public boolean pageAvailable() {
            return MibrMenuLayout.current().pageById(MibrArrowJumpRule.PAGE_ID) != null
                && MibrMenuFunctions.available(MibrArrowJumpRule.PAGE_ID);
        }
    };

    private static final Runnable OPEN = new Runnable() {
        public void run() {
            boolean ok = false;
            try { ok = MibrOemPageEntry.requestOpenAt(MibrArrowJumpRule.PAGE_ID, true); } catch (Throwable ignored) { }
            if (!ok) { jumpPageOpen = false; failures++; }
        }
    };
    private static final Runnable CLOSE = new Runnable() {
        public void run() { try { MibrOemPageEntry.back(); } catch (Throwable ignored) { } }
    };

    private MibrCarArrowGate(StatemachineManagerEventConsumer original) { this.original = original; }

    /** Installs the wrapper if the field holds a live consumer that is not ours yet. Safe to call again (HOME capture, page open). */
    public static synchronized void install() {
        try {
            StatemachineManagerEventConsumer cur = de.vw.mib.event.internal.ServiceManager.statemachineManager;
            if (cur == null || cur instanceof MibrCarArrowGate || cur.getClass().getName().endsWith("NullConsumer")) return;
            gate = new MibrCarArrowGate(cur);
            de.vw.mib.event.internal.ServiceManager.statemachineManager = gate;
        } catch (Throwable ignored) { }
    }

    /** Restores the original consumer. A wrapper somebody else put on top of ours stays but passes everything through. */
    public static synchronized void uninstall() {
        try {
            MibrCarArrowGate g = gate;
            gate = null;
            if (g == null) return;
            g.active = false;
            if (de.vw.mib.event.internal.ServiceManager.statemachineManager == g)
                de.vw.mib.event.internal.ServiceManager.statemachineManager = g.original;
        } catch (Throwable ignored) { }
        jumpPageOpen = false;
    }

    /** Our page went away (Back, left arrow, factory navigation, failure). */
    static void pageClosed(boolean failed) {
        jumpPageOpen = false;
        if (failed) failures++;
    }

    private static void later(Runnable r) {
        de.vw.mib.widgets.internal.ServiceManager.eventDispatcher.invoke(r);
    }

    public boolean consumeEvent(HMIEvent event) {
        if (active) {
            try {
                int d = MibrArrowJumpRule.decide(event.getId(), jumpPageOpen, ENV);
                if (d != MibrArrowJumpRule.PASS) {
                    boolean open = d == MibrArrowJumpRule.OPEN;
                    if (open) jumpPageOpen = true;
                    try {
                        later(open ? OPEN : CLOSE);
                        event.setConsumed(true);
                        return true;
                    } catch (Throwable t) {
                        if (open) jumpPageOpen = false;
                    }
                }
            } catch (Throwable ignored) { }
        }
        return original.consumeEvent(event);
    }

    public void consumeEvent(StartupEvent event) { original.consumeEvent(event); }
    public void cycleBreakOut() { original.cycleBreakOut(); }
    public void cycleDetected(Event event) { original.cycleDetected(event); }
}
