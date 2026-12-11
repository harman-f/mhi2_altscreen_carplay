package de.mibr.hmi;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;

/**
 * Developer tool: input injector for the native screen mirroring server. It listens on 127.0.0.1:28750 only, serves one
 * client at a time and feeds touch, key and encoder events into the stock DSI key panel dispatcher, so the stock
 * listeners see them like events from the panel. Protocol and limits: MibrInputCore.
 *
 * Safety: the listener thread is a daemon and start() returns at once. A connection is accepted only while the file
 * /tmp/mibr-vnc-input.enabled exists (checked per connection, then every 250 ms; otherwise the session is closed and
 * everything released). With /tmp/mibr-vnc-input.dryrun nothing is injected, the events are only logged to
 * /tmp/mibr-vnc-input.log (flat file, 64 KB, restarted when full). Every failure is swallowed. The OEM classes are only
 * reached by reflection (Class.forName), there is no compile dependency; the dispatcher half is proven on the car only.
 */
public final class MibrInputInjector {
    static final String HOST = "127.0.0.1";
    static final int PORT = 28750;
    static final String ENABLE_NAME = "mibr-vnc-input.enabled";
    static final String DRYRUN_NAME = "mibr-vnc-input.dryrun";
    static final String LOG_NAME = "mibr-vnc-input.log";
    static final int LOG_MAX = 64 * 1024;
    static final long IDLE_TIMEOUT_MS = 90000L;
    static final String SCALE_X_PROP = "de.vw.mib.asl.keypanel.touch.scaleX";
    static final String SCALE_Y_PROP = "de.vw.mib.asl.keypanel.touch.scaleY";

    private static MibrInputInjector instance;

    private final String dir;
    private final int port;
    private final MibrInputCore.Log log;
    private final DispatcherSink dispatcher = new DispatcherSink();
    private volatile boolean running;
    private ServerSocket server;
    private Thread thread;
    private boolean busy;
    private long lastRejectLog;

    private MibrInputInjector(String dir, int port) {
        this.dir = dir;
        this.port = port;
        this.log = new MibrInputCore.Log(dir + "/" + LOG_NAME, LOG_MAX);
    }

    /** Idempotent. Starts a daemon thread and returns at once; never throws. */
    public static synchronized void start() {
        if (instance != null) return;
        try {
            MibrInputInjector i = new MibrInputInjector("/tmp", PORT);
            i.begin(false);
            instance = i;
        } catch (Throwable t) {
            instance = null;
        }
    }

    public static synchronized void stop() {
        try {
            if (instance != null) instance.end();
        } catch (Throwable ignored) { }
        instance = null;
    }

    /** Host test entry: other directory and port (0 = any), the socket is bound before this returns. */
    static MibrInputInjector forTest(String dir, int port) throws IOException {
        MibrInputInjector i = new MibrInputInjector(dir, port);
        i.begin(true);
        return i;
    }

    int boundPort() { return server == null ? -1 : server.getLocalPort(); }

    private void begin(boolean bindNow) throws IOException {
        if (bindNow) openServer();
        running = true;
        thread = new Thread(new Runnable() { public void run() { acceptLoop(); } }, "mibr-vnc-input");
        thread.setDaemon(true);
        thread.start();
    }

    void end() {
        running = false;
        closeServer();
        if (thread != null) thread.interrupt();
    }

    private void openServer() throws IOException {
        server = new ServerSocket(port, 1, InetAddress.getByName(HOST));
    }

    private void closeServer() {
        ServerSocket s = server;
        server = null;
        if (s != null) { try { s.close(); } catch (IOException ignored) { } }
    }

    private boolean exists(String name) {
        try { return new File(dir + "/" + name).exists(); } catch (Throwable t) { return false; }
    }

    private static long now() { return System.currentTimeMillis(); }

    /* ---- accept loop ---- */

    private void acceptLoop() {
        String lastErr = null;
        while (running) {
            try {
                if (server == null) openServer();
                ServerSocket s = server;
                if (s == null) continue;
                Socket c = s.accept();
                lastErr = null;
                handle(c);
            } catch (Throwable t) {
                if (!running) return;
                closeServer();
                String m = String.valueOf(t);
                if (!m.equals(lastErr)) { log.line("listener error " + m); lastErr = m; }
                try { Thread.sleep(5000L); } catch (InterruptedException e) { return; }
            }
        }
    }

    private void handle(final Socket c) {
        String why = null;
        synchronized (this) {
            if (busy) why = "busy";
            else if (!exists(ENABLE_NAME)) why = "disabled";
            else busy = true;
        }
        if (why != null) {
            try { c.close(); } catch (IOException ignored) { }
            long t = now();
            if (t - lastRejectLog > 60000L) { lastRejectLog = t; log.line("connection refused: " + why); }
            return;
        }
        try {
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try { session(c); }
                    catch (Throwable ignored) { }
                    finally {
                        try { c.close(); } catch (IOException ignored) { }
                        synchronized (MibrInputInjector.this) { busy = false; }
                    }
                }
            }, "mibr-vnc-input-session");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            try { c.close(); } catch (IOException ignored) { }
            synchronized (this) { busy = false; }
        }
    }

    /* ---- session ---- */

    private void session(Socket c) throws IOException {
        c.setSoTimeout(250);
        try { c.setTcpNoDelay(true); } catch (Throwable ignored) { }
        InputStream in = c.getInputStream();
        OutputStream out = c.getOutputStream();
        float sx = scale(SCALE_X_PROP), sy = scale(SCALE_Y_PROP);
        boolean dry = exists(DRYRUN_NAME);
        MibrInputCore core = new MibrInputCore(dry ? (MibrInputCore.Sink) new LogSink(log, dispatcher) : (MibrInputCore.Sink) dispatcher, sx, sy);
        log.line("session start sink=" + core.sink().name() + " scale=" + sx + "x" + sy);
        MibrInputCore.Lines lines = new MibrInputCore.Lines();
        long lastRx = now(), lastTick = lastRx;
        try {
            while (running) {
                int b;
                try { b = in.read(); }
                catch (InterruptedIOException tick) { b = -2; }
                long t = now();
                if (b == -1) break;                                   /* client gone */
                if (b != -2) lastRx = t;
                if (b == -2 || t - lastTick >= 250L) {
                    lastTick = t;
                    if (!exists(ENABLE_NAME)) { reply(out, "ERR disabled"); break; }
                    if (t - lastRx > IDLE_TIMEOUT_MS) { reply(out, "ERR idle"); break; }
                    boolean nowDry = exists(DRYRUN_NAME);
                    if (nowDry != (core.sink() instanceof LogSink)) {   /* mode switch: release on the old sink first */
                        core.releaseAll(t);
                        core.setSink(nowDry ? (MibrInputCore.Sink) new LogSink(log, dispatcher) : (MibrInputCore.Sink) dispatcher);
                        log.line("sink switched to " + core.sink().name());
                    }
                    core.tick(t);
                }
                if (b < 0) continue;
                String line = lines.feed(b);
                if (line == null) continue;
                String r = MibrInputCore.Lines.OVERLONG.equals(line) ? "ERR too_long" : core.execute(line, t);
                if (r == null) break;                                 /* QUIT */
                log.line("> " + line + " < " + r);
                reply(out, r);
            }
        } finally {
            core.releaseAll(now());                                   /* client end, disable or error: let go of everything */
            log.line("session end events=" + core.events() + " rejected=" + core.rejected());
        }
    }

    private static void reply(OutputStream out, String s) throws IOException {
        out.write((s + "\n").getBytes("US-ASCII"));
        out.flush();
    }

    /** Same source as the stock touch handler: a missing or broken property means 1.0. */
    static float scale(String prop) {
        float f = 1.0f;
        try {
            String v = System.getProperty(prop);
            if (v != null) f = Float.valueOf(v.trim()).floatValue();
        } catch (Throwable ignored) { }
        return f > 0f ? f : 1.0f;
    }

    /* ---- sinks ---- */

    /** Dry run: only logs what would be injected; resolves the dispatcher read-only so the log shows whether it was found. */
    static final class LogSink implements MibrInputCore.Sink {
        private final MibrInputCore.Log log;
        private final DispatcherSink probe;
        LogSink(MibrInputCore.Log log, DispatcherSink probe) { this.log = log; this.probe = probe; }
        public String name() { return "dryrun"; }
        public boolean ready() { return true; }
        public void gesture(int g, int x, int y, int p1, int t) {
            log.line("dryrun updateGesture2(13," + g + ",1,false," + x + "," + y + "," + p1 + ",0," + t + ",1) " + probe.describe());
        }
        public void key(int kbd, int key, int st, int t) {
            log.line("dryrun updateKey2(" + kbd + "," + key + "," + st + "," + t + ",1) " + probe.describe());
        }
        public void encoder(int kbd, int id, int d) {
            log.line("dryrun updateEncoder2(" + kbd + "," + id + "," + d + ",0,1) " + probe.describe());
        }
    }

    /**
     * Real path, by reflection only: DSIProxyFactory.getDSIProxyAPI().getServiceAdmin() is the DSIAdmin; its
     * getDispatcherList() holds the DSIKeyPanelDispatcher; the one with listeners for attribute 20/23/25 gets the calls.
     * Several candidates: the one of the system key panel instance, else none.
     */
    static final class DispatcherSink implements MibrInputCore.Sink {
        private static final String ADMIN = "de.esolutions.fw.dsi.admin.DSIAdmin";
        private static final String BASE = "de.esolutions.fw.dsi.base.AbstractDispatcher";
        private static final String KEYPANEL = "de.esolutions.fw.dsi.keypanel.DSIKeyPanelDispatcher";
        private static final Class[] NONE = new Class[0];
        private static final Object[] NOARGS = new Object[0];
        private static final Class I = Integer.TYPE;

        private Object gestureD, encD, keyD;
        private Method mGesture, mEnc, mKey, mHas;
        private long lastResolve;
        private String why = "unresolved";
        private String via = "";

        public String name() { return "dispatcher"; }
        public synchronized boolean ready() { resolve(); return gestureD != null && keyD != null; }

        synchronized String describe() {
            resolve();
            return "[g=" + (gestureD != null) + " k=" + (keyD != null) + " e=" + (encD != null) + " " + why + "]";
        }

        private synchronized void resolve() {
            long t = now();
            boolean complete = gestureD != null && keyD != null;
            if (t - lastResolve < (complete ? 30000L : 3000L) && lastResolve != 0L) return;
            lastResolve = t;
            Object g = null, e = null, k = null;
            int ng = 0, ne = 0, nk = 0;
            try {
                Class adminClass = null;   /* may be invisible to our loader; then match by name */
                try { adminClass = Class.forName(ADMIN); } catch (Throwable ignored) { }
                Object admin = findAdmin(adminClass);
                if (admin == null) { clear(); return; }
                /* resolve the dispatcher classes through the adapter's own loader (OSGi bundles may not share ours) */
                ClassLoader cl = admin.getClass().getClassLoader();
                Class kp = cl == null ? Class.forName(KEYPANEL) : Class.forName(KEYPANEL, true, cl);
                Class base = cl == null ? Class.forName(BASE) : Class.forName(BASE, true, cl);
                mHas = base.getMethod("hasNotificationListeners", new Class[] { I });
                mGesture = kp.getMethod("updateGesture2", new Class[] { I, I, I, Boolean.TYPE, I, I, I, I, I, I });
                mEnc = kp.getMethod("updateEncoder2", new Class[] { I, I, I, I, I });
                mKey = kp.getMethod("updateKey2", new Class[] { I, I, I, I, I });
                List all = (List) admin.getClass().getMethod("getDispatcherList", NONE).invoke(admin, NOARGS);
                for (int i = 0; i < all.size(); i++) {
                    Object d = all.get(i);
                    if (!kp.isInstance(d)) continue;
                    if (has(d, 20)) { if (g == null) g = d; ng++; }
                    if (has(d, 23)) { if (e == null) e = d; ne++; }
                    if (has(d, 25)) { if (k == null) k = d; nk++; }
                }
                if (ng > 1 || ne > 1 || nk > 1) {
                    int sys = systemKeyPanelInstance();
                    if (ng > 1) g = byInstance(all, kp, 20, sys);
                    if (ne > 1) e = byInstance(all, kp, 23, sys);
                    if (nk > 1) k = byInstance(all, kp, 25, sys);
                }
                why = "ok via=" + via + " n=" + ng + "/" + ne + "/" + nk;
            } catch (Throwable t2) {
                why = "err_" + t2.getClass().getName();
                g = e = k = null;
            }
            gestureD = g; encD = e; keyD = k;
        }

        private void clear() { gestureD = encD = keyD = null; }

        /**
         * The HMI's ServiceManager.dsiServiceAdmin is not the adapter's DSIAdmin but a startup wrapper
         * (DSIBootExtensionNEW, private field jdsi) around the OSGi ServiceAdmin. Unwrap it field by field; if that
         * fails, take the DSIAdmin the adapter handed to ListenerTracker (ListenerTracker.instance.admin).
         * Sets why to a short diagnosis when nothing is found.
         */
        private Object findAdmin(Class adminClass) {
            String seen = "";
            try {
                Object api = Class.forName("de.vw.mib.asl.framework.api.dsiproxy.DSIProxyFactory")
                    .getMethod("getDSIProxyAPI", NONE).invoke(null, NOARGS);
                Object o = Class.forName("de.vw.mib.asl.framework.api.dsiproxy.DSIProxyAPI")
                    .getMethod("getServiceAdmin", NONE).invoke(api, NOARGS);
                for (int depth = 0; o != null && depth < 4; depth++) {
                    seen = seen + (depth == 0 ? "" : ">") + o.getClass().getName();
                    if (isAdmin(o, adminClass)) { via = "proxy"; return o; }
                    o = innerOf(o, adminClass);
                }
            } catch (Throwable t) {
                seen = seen + "!" + t.getClass().getName();
            }
            try {
                Object lt = Class.forName("de.esolutions.fw.dsi.admin.ListenerTracker")
                    .getMethod("getInstance", NONE).invoke(null, NOARGS);
                Object inner = fieldValue(lt, "instance");
                Object a = inner == null ? null : fieldValue(inner, "admin");
                if (a != null && isAdmin(a, adminClass)) { via = "tracker"; return a; }
                seen = seen + " lt=" + (inner == null ? "null" : inner.getClass().getName()) + "/" + (a == null ? "null" : a.getClass().getName());
            } catch (Throwable t) {
                seen = seen + " lt!" + t.getClass().getName();
            }
            why = "no_DSIAdmin(" + seen + ")";
            return null;
        }

        /** The first non-null field value (any class in the hierarchy) that is a DSIAdmin, else one that is a ServiceAdmin. */
        private static Object innerOf(Object o, Class adminClass) throws Exception {
            Class sa = null;
            try { sa = Class.forName("org.dsi.ifc.base.ServiceAdmin"); } catch (Throwable ignored) { }
            Object fallback = null;
            for (Class c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                Field[] fs = c.getDeclaredFields();
                for (int i = 0; i < fs.length; i++) {
                    if (java.lang.reflect.Modifier.isStatic(fs[i].getModifiers()) || fs[i].getType().isPrimitive()) continue;
                    fs[i].setAccessible(true);
                    Object v = fs[i].get(o);
                    if (v == null || v == o) continue;
                    if (isAdmin(v, adminClass)) return v;
                    if (fallback == null && sa != null && sa.isInstance(v)) fallback = v;
                }
            }
            return fallback;
        }

        private static boolean isAdmin(Object o, Class adminClass) {
            return (adminClass != null && adminClass.isInstance(o)) || ADMIN.equals(o.getClass().getName());
        }

        private static Object fieldValue(Object o, String name) throws Exception {
            for (Class c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(o);
                } catch (NoSuchFieldException next) { /* try the superclass */ }
            }
            return null;
        }

        private boolean has(Object d, int attr) throws Exception {
            return ((Boolean) mHas.invoke(d, new Object[] { new Integer(attr) })).booleanValue();
        }

        private Object byInstance(List all, Class kp, int attr, int sys) throws Exception {
            if (sys < 0) return null;
            for (int i = 0; i < all.size(); i++) {
                Object d = all.get(i);
                if (kp.isInstance(d) && has(d, attr) && instanceOf(d) == sys) return d;
            }
            return null;
        }

        /** AbstractDispatcher.instance is protected. */
        private static int instanceOf(Object d) {
            try {
                Field f = Class.forName(BASE).getDeclaredField("instance");
                f.setAccessible(true);
                return f.getInt(d);
            } catch (Throwable t) { return -1; }
        }

        /** ConfigurationManagerDiag.getSystemKeyPanelInstance(), as the stock key panel handling reads it. */
        private static int systemKeyPanelInstance() {
            try {
                Object services = Class.forName("de.vw.mib.asl.internal.impl.system.SystemServicesProvider")
                    .getMethod("getSystemServices", NONE).invoke(null, NOARGS);
                Object diag = services.getClass().getMethod("getConfigManagerDiag", NONE).invoke(services, NOARGS);
                Object r = diag.getClass().getMethod("getSystemKeyPanelInstance", NONE).invoke(diag, NOARGS);
                return ((Integer) r).intValue();
            } catch (Throwable t) { return -1; }
        }

        private static Object[] args(int[] v) {
            Object[] a = new Object[v.length];
            for (int i = 0; i < v.length; i++) a[i] = new Integer(v[i]);
            return a;
        }

        private static void call(Method m, Object target, Object[] a, String missing) throws Exception {
            if (target == null || m == null) throw new MibrInputCore.SinkException(missing);
            try {
                m.invoke(target, a);
            } catch (InvocationTargetException e) {
                Throwable c = e.getTargetException();
                throw new MibrInputCore.SinkException("inject_" + (c == null ? "failed" : c.getClass().getName()));
            }
        }

        /* Field order as the RCC reply service decodes it: keyboard, gesture, 1, false, x, y, param1, param2, time, validity 1
           (no 0x80 bit: only listeners that already confirmed receive it). */
        public synchronized void gesture(int g, int x, int y, int p1, int t) throws Exception {
            Object[] a = args(new int[] { MibrInputCore.KBD_TOUCHSCREEN_FRONT, g, 1, 0, x, y, p1, 0, t, 1 });
            a[3] = Boolean.FALSE;
            call(mGesture, gestureD, a, "no_gesture_dispatcher");
        }

        public synchronized void key(int kbd, int k, int st, int t) throws Exception {
            call(mKey, keyD, args(new int[] { kbd, k, st, t, 1 }), "no_key_dispatcher");
        }

        public synchronized void encoder(int kbd, int id, int d) throws Exception {
            call(mEnc, encD, args(new int[] { kbd, id, d, 0, 1 }), "no_encoder_dispatcher");   /* stock handler needs validity 1 */
        }
    }
}
