package de.mibr.hmi;

import de.vw.mib.view.internal.AbstractViewHandler;
import de.vw.mib.view.internal.CloneData;
import de.vw.mib.widgets.Button;
import de.vw.mib.widgets.ListItem;
import de.vw.mib.widgets.controller.AbstractWidgetController;
import de.vw.mib.widgets.controller.DefaultPushButtonController;
import de.vw.mib.widgets.event.OutEventListener;
import de.vw.mib.widgets.models.WidgetModel;
import java.lang.reflect.Field;
import java.util.Vector;

/**
 * Long press on the stock SmartPhoneIntegration HOME tile (SmartLink, CarPlay,
 * Android Auto, MirrorLink, CarLife: one tile, Sgm only swaps icon and text)
 * opens the owned CarPlay settings page.
 *
 * The stock tile button runs in buttonMode 0 (fires on release only). In
 * buttonMode 2 DefaultPushButtonController starts a startTimePrimary timer on
 * press and fires "longPressed"; the release after a long press fires
 * "longReleased" instead of "released", so Sgm's buttonReleased mapping (open
 * CarPlay/AA) is not triggered. A short tap is unchanged. Only clones that
 * match the exact Sgm layout are touched; every change is restored on detach.
 */
final class MibrOemTileLongPress {
    static final int LONG_PRESS_MS = 800;
    /** Tile id of the stock smartphone tile; the Sgm names its clone master, list item and button after it. */
    static final String TILE_SMARTPHONE = "SmartPhoneIntegration";
    /** Connect tile (confirmed from the SmJournal, ev 1234002896): ListItem "OnlineBrowser", clone master gridMenuPlateWidgetListOnlineBrowserCloneMaster, target 131741070; matched by item name, never by the button name. */
    static final String TILE_CONNECT = "item:OnlineBrowser";
    /*
     * A tile spec is a bare id (legacy: ListItem<id> + Button<id>, field ...ListListItem<id>CloneMaster),
     * "item:<ListItem name>" (button of any name, e.g. "Button") or "target:<numeric widget target id>".
     * Candidates for Connect (Earth thread): item:OnlineBrowser (target 131741070), item:Travellink (target 24090834).
     */
    private static final int STOCK_MODE = 0;
    private static final int LONG_MODE = 2;

    private final Field master;
    private final String itemName;
    private final String buttonName;
    private final AbstractViewHandler sgm;
    private final Runnable action;
    private final Vector hooks = new Vector();

    private final String targetId;

    private MibrOemTileLongPress(AbstractViewHandler sgm, Field master, Runnable action, String tile) {
        this.sgm = sgm; this.master = master; this.action = action;
        if (tile.startsWith("item:")) { itemName = tile.substring(5); buttonName = null; targetId = null; }
        else if (tile.startsWith("target:")) { itemName = null; buttonName = null; targetId = tile.substring(7); }
        else { itemName = "ListItem" + tile; buttonName = "Button" + tile; targetId = null; }
    }

    /** Clone master field of a spec: by name patterns, for target specs the first CloneData field whose clones hold the target. */
    private static Field findMaster(AbstractViewHandler sgm, String tile) {
        String id = tile;
        if (tile.startsWith("item:")) id = tile.substring(5);
        else if (tile.startsWith("target:")) id = null;
        Class c = sgm.getClass();
        if (id != null) {
            String[] names = tile.startsWith("item:")
                ? new String[] {"gridMenuPlateWidgetList" + id + "CloneMaster", "gridMenuPlateWidgetListListItem" + id + "CloneMaster"}
                : new String[] {"gridMenuPlateWidgetListListItem" + id + "CloneMaster"};
            for (int i = 0; i < names.length; i++) {
                try { return c.getDeclaredField(names[i]); } catch (NoSuchFieldException absent) { }
            }
            return null;
        }
        Field[] all = c.getDeclaredFields();
        for (int i = 0; i < all.length; i++) {
            if (all[i].getType() == CloneData.class && all[i].getName().startsWith("gridMenuPlateWidgetList") && all[i].getName().endsWith("CloneMaster")) {
                all[i].setAccessible(true);
                try {
                    for (CloneData cd = (CloneData) all[i].get(sgm); cd != null; cd = cd.next)
                        if (cd.widgets != null && cd.widgets.length > 1 && cd.widgets[1] instanceof Button && targetMatches(cd.widgets[1], tile.substring(7))) return all[i];
                } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    /** Target id of a widget by the usual accessor names (unverified on the unit, hence reflective); false when none answers. */
    static boolean targetMatches(Object widget, String id) {
        String[] names = {"get_targetId", "getTargetId", "get_target", "getTarget", "getId", "get_id"};
        for (int i = 0; i < names.length; i++) {
            try {
                Object v = widget.getClass().getMethod(names[i], new Class[0]).invoke(widget, new Object[0]);
                if (v != null && id.equals(String.valueOf(v))) return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    /** Null when the handler is not the exact Sgm with the SmartPhoneIntegration clone master. */
    static MibrOemTileLongPress install(AbstractViewHandler sgm, Runnable action) throws Exception {
        return install(sgm, action, TILE_SMARTPHONE);
    }

    /** Same for any tile id; null for an empty id (tile not known yet) or a handler without that clone master. */
    static MibrOemTileLongPress install(AbstractViewHandler sgm, Runnable action, String tile) throws Exception {
        if (sgm == null || action == null || tile == null || tile.length() == 0) return null;
        Field field = findMaster(sgm, tile);
        if (field == null) return null;
        if (field.getType() != CloneData.class) return null;
        field.setAccessible(true);
        MibrOemTileLongPress press = new MibrOemTileLongPress(sgm, field, action, tile);
        press.refresh();
        return press;
    }

    /** Hooks every matching clone not yet hooked; re-arms clones Sgm re-initialised. */
    int refresh() throws Exception {
        int armed = 0;
        for (CloneData cd = (CloneData) master.get(sgm); cd != null; cd = cd.next) {
            Button button = tileButton(cd);
            if (button == null) continue;
            Hook hook = find(button);
            boolean reRegister = MibrOemProfiles.current().listenersClearedOnDeInit();
            if (reRegister && hook != null && hook.controller != button.getController()) {
                hook.controller.removeOutEventListener(hook);
                hooks.removeElement(hook);
                hook = null;
            }
            if (hook == null) {
                if (button.get_buttonMode() != STOCK_MODE) continue;
                hook = new Hook(button);
                if (hook.controller == null) continue;
                hooks.addElement(hook);
                if (!reRegister) hook.controller.addOutEventListener(hook);
            }
            // deInit clears all listeners and addOutEventListener is addIfAbsent,
            // so re-registering after a pooled clone reinitialization cannot duplicate.
            if (reRegister) hook.controller.addOutEventListener(hook);
            if (button.get_buttonMode() != LONG_MODE || button.get_startTimePrimary() != LONG_PRESS_MS) {
                button.set_buttonMode(LONG_MODE);
                button.set_startTimePrimary(LONG_PRESS_MS);
                button.setTimerChanged(true);
            }
            armed++;
        }
        return armed;
    }

    /** Puts every hooked tile back into its stock state. */
    void restore() {
        for (int i = 0; i < hooks.size(); i++) {
            Hook hook = (Hook) hooks.elementAt(i);
            try {
                hook.controller.removeOutEventListener(hook);
                hook.button.set_buttonMode(hook.oldMode);
                hook.button.set_startTimePrimary(hook.oldStart);
                hook.button.setTimerChanged(true);
            } catch (Throwable failure) {
                System.err.println("MIBR_OEM_LONGPRESS_RESTORE_FAILED " + failure);
            }
        }
        hooks.removeAllElements();
    }

    private Button tileButton(CloneData cd) {
        WidgetModel[] w = cd.widgets;
        if (w == null || w.length < 2) return null;
        if (!(w[1] instanceof Button)) return null;
        if (targetId != null) return targetMatches(w[1], targetId) ? (Button) w[1] : null;
        if (!(w[0] instanceof ListItem) || !itemName.equals(((ListItem) w[0]).get_name())) return null;
        if (buttonName != null && !buttonName.equals(((Button) w[1]).get_name())) return null;
        return (Button) w[1];
    }

    private Hook find(Button button) {
        for (int i = 0; i < hooks.size(); i++) {
            Hook hook = (Hook) hooks.elementAt(i);
            if (hook.button == button) return hook;
        }
        return null;
    }

    private final class Hook implements OutEventListener {
        final Button button;
        final int oldMode, oldStart;
        final AbstractWidgetController controller;

        Hook(Button button) {
            this.button = button;
            this.oldMode = button.get_buttonMode();
            this.oldStart = button.get_startTimePrimary();
            Object c = button.getController();
            this.controller = c instanceof DefaultPushButtonController ? (AbstractWidgetController) c : null;
        }

        public void outHMIEventFired(String event) {
            if (!"longPressed".equals(event)) return;
            try { action.run(); }
            catch (Throwable failure) { System.err.println("MIBR_OEM_LONGPRESS_ACTION_FAILED " + failure); }
        }
        public void outIntegerEventFired(String e, int v) {}
        public void outBooleanEventFired(String e, boolean v) {}
        public void outStringEventFired(String e, String v) {}
        public void outPointEventFired(String e, int a, int b, int c, int d) {}
        public void outListItemEventFired(String e, int a, int b, int c, int d, String s, long l) {}
        public void outSpellerEventFired(String e, String s, int a, int b, int c) {}
    }
}
