package de.mibr.hmi;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Read-only tap on the OEM DSI proxy's notification datapool (de.vw.mib.asl.framework.internal.framework.dsi.proxy
 * .NotificationDatapool): the newest notification arguments of every attribute of one DSI service, kept by the stock
 * proxy for the whole HMI process (instance 0). It is the fallback of MibrComfortSource / MibrAuxHeaterSource for the
 * case that our own DSIListener never gets a callback (car test beta5: attached, 0 callbacks). The tap never
 * subscribes, never calls a DSI method and never writes into the datapool; every failure is swallowed into
 * error(). The datapool only holds attributes somebody subscribed for (our own setNotification included), so an
 * empty tap together with silence on the listener means the server does not send the attribute at all.
 *
 * The pure helpers (asInt, asBool, path) are covered by MibrDsiTapTest; the reflection part needs the OEM jar.
 */
final class MibrDsiTap {
    private static final String BASE = "de.vw.mib.asl.framework.internal.framework.dsi.";

    private final Class service;
    private boolean ready;
    private String error;
    private int[] attrs;          /* notification attribute ids of the service; datapool key = position */
    private int objIdx = -1;
    private Field pool;
    private Method mapGet;
    private Object[] seen;

    MibrDsiTap(Class service) { this.service = service; }

    String error() { return error; }

    private void init() throws Exception {
        Class utils = Class.forName(BASE + "util.Utils");
        Class pt = Class.forName(BASE + "util.Cfg$PT");
        int type = ((Integer) utils.getMethod("getTypeIndex", new Class[] { Class.class }).invoke(null, new Object[] { service })).intValue();
        attrs = (int[]) pt.getMethod("getNotificationAttrs", new Class[] { Integer.TYPE }).invoke(null, new Object[] { new Integer(type) });
        objIdx = ((Integer) utils.getMethod("getInstDepObjIdx", new Class[] { Integer.TYPE, Integer.TYPE })
            .invoke(null, new Object[] { new Integer(type), new Integer(0) })).intValue();
        pool = Class.forName(BASE + "proxy.NotificationDatapool").getDeclaredField("NOTIF_DP_MX");
        pool.setAccessible(true);
        seen = new Object[attrs.length];
        ready = true;
    }

    private Object map() throws Exception {
        if (!ready) init();
        Object arr = pool.get(null);
        return arr == null ? null : Array.get(arr, objIdx);
    }

    private Object[] entry(Object map, int key) throws Exception {
        if (mapGet == null) {
            mapGet = map.getClass().getMethod("get", new Class[] { Integer.TYPE });
            mapGet.setAccessible(true);
        }
        Object o = mapGet.invoke(map, new Object[] { new Integer(key) });
        return o instanceof Object[] ? (Object[]) o : null;
    }

    private int position(int attrId) {
        for (int i = 0; attrs != null && i < attrs.length; i++) if (attrs[i] == attrId) return i;
        return -1;
    }

    /**
     * The datapool arguments (the update method's parameters, last one the validity) of attrId when they are new since the
     * previous call, else null. Never throws.
     */
    synchronized Object[] readNew(int attrId) {
        try {
            Object m = map();
            int p = position(attrId);
            if (m == null || p < 0) return null;
            Object[] e = entry(m, p);
            if (e == null || e == seen[p]) return null;
            seen[p] = e;
            return e;
        } catch (Throwable t) {
            error = t.getClass().getName();
            return null;
        }
    }

    /** "7,8" - the attribute ids the datapool holds a value for, "-" for none; "?" when the datapool is unreachable. */
    synchronized String present() {
        try {
            Object m = map();
            if (m == null) return "-";
            StringBuffer b = new StringBuffer();
            for (int i = 0; i < attrs.length; i++) {
                if (entry(m, i) != null) { if (b.length() > 0) b.append(','); b.append(attrs[i]); }
            }
            return b.length() == 0 ? "-" : b.toString();
        } catch (Throwable t) {
            error = t.getClass().getName();
            return "?";
        }
    }

    /* ---- pure helpers ---- */

    static int asInt(Object o, int dflt) { return o instanceof Number ? ((Number) o).intValue() : dflt; }

    static boolean asBool(Object o) { return o instanceof Boolean && ((Boolean) o).booleanValue(); }

    /** Validity argument: the last element of the notification arguments. */
    static int validity(Object[] args) { return args == null || args.length == 0 ? -1 : asInt(args[args.length - 1], -1); }

    /** Which read path delivered the values: the DSI listener wins as soon as it ever called back. */
    static String path(boolean attached, long listenerEvents, long tapFeeds) {
        if (listenerEvents > 0) return "listener";
        if (tapFeeds > 0) return "datapool";
        return attached ? "none" : "detached";
    }
}
