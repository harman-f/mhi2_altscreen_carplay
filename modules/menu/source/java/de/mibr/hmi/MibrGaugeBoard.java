/* SPDX-License-Identifier: MIT
 * Hosts the compact Fahrzeugwerte board as one image widget on top of the (empty) list of the owned page.
 */
package de.mibr.hmi;

import de.vw.mib.animation.easing.EasingParams;
import de.vw.mib.graphics.Color;
import de.vw.mib.graphics.Gradient;
import de.vw.mib.graphics.Insets;
import de.vw.mib.graphics.image.Image;
import de.vw.mib.widgets.WidgetList;
import de.vw.mib.widgets.models.AbstractTextModel;
import de.vw.mib.widgets.models.ContainerModel;
import de.vw.mib.widgets.models.ViewModel;
import de.vw.mib.widgets.models.WidgetModel;

/**
 * One MibrOwnedStaticImage (no picture, own UI MibrGaugeBoardUI) added to the container of the list, sized like the
 * list and shown only while the page is the compact Fahrzeugwerte page. Created and changed on the event thread;
 * repaint() may be called from there too (the refresh thread posts it through the event dispatcher).
 */
final class MibrGaugeBoard {
    private final MibrOwnedStaticImage image;
    private final WidgetList list;
    private final ContainerModel parent;
    private boolean visible;

    private MibrGaugeBoard(WidgetList list, ContainerModel parent, ViewModel view) {
        this.list = list;
        this.parent = parent;
        image = new MibrOwnedStaticImage("");
        Color transparent = new Color(0);
        image.init(true, 255, true, transparent, 0, transparent, false,
                new EasingParams[0], true, transparent, 0, false,
                new Gradient(), new Color[0], 8, new Image(), true,
                "MibrGaugeBoard", -8813, new Insets(), true, 8, 0, 0);
        image.setUI(new MibrGaugeBoardUI());
        image.set_visible(false);
        if (view != null) image.init(view);
    }

    /** Attaches the board next to the list; null when the page layout is unexpected (the text list is then used). */
    static MibrGaugeBoard attach(WidgetList list, ViewModel view, WidgetModel fontDonor) {
        try {
            WidgetModel parent = list.getParent();
            if (!(parent instanceof ContainerModel)) {
                MibrGaugeBoardModel.markBroken();
                MibrOemSsmTemplate.diag("MIBR_GAUGE_BOARD_NO_PARENT");
                return null;
            }
            if (fontDonor instanceof AbstractTextModel) MibrGaugeBoardUI.fontDonor((AbstractTextModel) fontDonor);
            MibrGaugeBoard board = new MibrGaugeBoard(list, (ContainerModel) parent, view);
            WidgetModel[] old = ((ContainerModel) parent).getChildren();
            int n = old == null ? 0 : old.length;
            WidgetModel[] next = new WidgetModel[n + 1];
            if (n > 0) System.arraycopy(old, 0, next, 0, n);
            next[n] = board.image;
            ((ContainerModel) parent).setChildren(next);
            if (view != null && view.is_activated()) board.image.activate();
            MibrOemSsmTemplate.diag("MIBR_GAUGE_BOARD_ATTACHED list=" + list.get_x() + "," + list.get_y() + " "
                + list.get_width() + "x" + list.get_height());
            return board;
        } catch (Throwable failure) {
            MibrGaugeBoardModel.markBroken();
            MibrOemSsmTemplate.diag("MIBR_GAUGE_BOARD_ATTACH_FAILED " + failure);
            return null;
        }
    }

    /** Shows (sized like the list) or hides the board. */
    void show(boolean on) {
        try {
            if (on) {
                image.set_x(list.get_x());
                image.set_y(list.get_y());
                image.set_width(list.get_width());
                image.set_height(list.get_height());
            }
            if (on != visible) {
                visible = on;
                image.set_visible(on);
            }
            if (on) image.repaint();
        } catch (Throwable failure) {
            MibrGaugeBoardModel.markBroken();
            MibrOemSsmTemplate.diag("MIBR_GAUGE_BOARD_SHOW_FAILED " + failure);
        }
    }

    boolean visible() { return visible; }

    /** Event thread: draw the newest Frame. */
    void repaint() {
        if (!visible) return;
        try { image.repaint(); } catch (Throwable ignored) { }
    }

    /** Menu closed: hide and take the widget out of the container again. */
    void detach() {
        try {
            image.set_visible(false);
            visible = false;
            WidgetModel[] old = parent.getChildren();
            if (old == null) return;
            int keep = 0;
            for (int i = 0; i < old.length; i++) if (old[i] != image) keep++;
            if (keep == old.length) return;
            WidgetModel[] next = new WidgetModel[keep];
            int k = 0;
            for (int i = 0; i < old.length; i++) if (old[i] != image) next[k++] = old[i];
            parent.setChildren(next);
        } catch (Throwable failure) {
            MibrOemSsmTemplate.diag("MIBR_GAUGE_BOARD_DETACH_FAILED " + failure);
        }
    }
}
