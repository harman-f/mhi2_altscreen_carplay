package de.mibr.hmi;

import de.vw.mib.asl.framework.api.framework.ASLFrameworkFactory;
import de.vw.mib.bap.mqbab2.common.api.APIFactory;
import de.vw.mib.bap.mqbab2.common.api.smartphoneintegration.SmartphoneIntegrationService;
import de.vw.mib.bap.mqbab2.common.api.smartphoneintegration.SmartphoneIntegrationServiceListener;
import de.vw.mib.genericevents.EventGeneric;
import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * The car's own phone while CarPlay is connected (durable switch cockpit_phone_mode: vehicle | carplay, default vehicle).
 *
 * Cockpit: the stock BAP telephone control unit (TelephoneFunctionControlUnit) asks the BAP API factory's
 * smartphone integration service for the active connection type and, on 2 (CarPlay), loads the CarPlay telephone
 * binding instead of the normal one. In mode vehicle a forwarding delegate takes the factory's service slot and
 * answers 0 (none) to that one caller; every other caller (audio source and station info, ...) and the listener
 * registration go to the stock service unchanged. The caller is told apart by the first stack frame outside this
 * class (Throwable.printStackTrace, so no 1.4 API is needed). The live control unit is found among the stock
 * service's registered listeners and told to re-check at once, also on every mode change. If it is not found,
 * the delegate acts at the next smartphone integration update.
 *
 * Internal SIM: when CarPlay connects, the stock phone setter may switch the unit's SIM to data only. If it was in
 * voice mode just before, the stock "SIM data only" setter event (the one of the phone settings) is sent once more
 * with false for a short time after the connect. Bluetooth hands-free is not touched.
 *
 * Every failure is swallowed and logged (size capped); the stock classes are not replaced, only the slot is.
 */
public final class MibrNativePhone {
    static final String LOG = "/tmp/mibr-native-phone-hmi.log";
    private static final long LOG_MAX = 262144L;
    private static final int LISTENER_ID = 2910018;   /* active connection method, SmartphoneIntegrationServiceListener */
    private static final int CARPLAY = 2;
    private static final int PHONE_SETTER_TARGET = 5252, SET_NAD_DATA_ONLY = 1073744689;
    private static final long POLL_MS = 1000L, SETTLE_MS = 3000L, RETRY_MS = 5000L, WINDOW_MS = 40000L;
    private static final int MAX_TRIES = 3, MAX_DECISION_LOGS = 12;

    private static boolean started;
    private static volatile boolean hide;
    /** beta10.3 (F17): a wireless CarPlay session is up (the module status says connected). The stock type only knows the USB/BT side. */
    private static volatile boolean wirelessSession;
    private static boolean lastWireless;
    /* ASL thread only */
    private static Field slot;
    private static Service delegate;
    private static boolean installTried;
    /* worker only */
    private static String lastMode;
    private static Field fNad, fCarPlay, fSim;
    private static Object phoneData;
    private static boolean seenCarPlay, sawVoice, restoreDone;
    private static int nadBefore, tries;
    private static long connectAt, lastTry;
    private static boolean nadUnavailableLogged;
    private static int decisionLogs;

    private MibrNativePhone() {}

    public static synchronized void start() {
        if (started) return;
        started = true;
        Thread t = new Thread(new Runnable() { public void run() { loop(); } }, "MibrNativePhone");
        t.setDaemon(true);
        t.start();
    }

    /**
     * One SIM rule (beta10.2). Primary path: patch 0003 (TargetASLPhoneSetter.setCarPlayConnected) stops the data-only switch at the
     * source when sim_mode_on_carplay = keep. This worker is only the fallback: with keep it restores the voice mode if the switch happened
     * anyway (any cockpit_phone_mode); with stock it acts exactly as before, only in cockpit_phone_mode = vehicle. It never acts against keep.
     */
    static boolean simFallback(boolean vehicle) {
        if ("keep".equals(MibrDurableSwitch.SIM_MODE_ON_CARPLAY.persistedValue())) return true;
        return vehicle;
    }

    static boolean vehicleMode() {
        return "vehicle".equals(MibrDurableSwitch.COCKPIT_PHONE_MODE.persistedValue());
    }

    private static void loop() {
        log("started");
        try { Thread.sleep(8000L); } catch (InterruptedException e) { return; }
        while (true) {
            try { tick(); } catch (Throwable t) { log("tick failed: " + t); }
            try { Thread.sleep(POLL_MS); } catch (InterruptedException e) { return; }
        }
    }

    private static void tick() {
        boolean vehicle = vehicleMode();
        String mode = vehicle ? "vehicle" : "carplay";
        boolean wl = false;
        try { wl = MibrWirelessStatus.connected(MibrWirelessStatus.read()); } catch (Throwable ignored) { }
        wirelessSession = wl;
        boolean wlChanged = wl != lastWireless;
        lastWireless = wl;
        if (wlChanged) log("wireless session " + (wl ? "connected" : "gone"));
        if (!mode.equals(lastMode)) {
            lastMode = mode;
            hide = vehicle;
            log("mode " + mode);
            onAsl(new Runnable() { public void run() { applyOnAsl(); } });
        } else if (wlChanged && !vehicle) {
            onAsl(new Runnable() { public void run() { applyOnAsl(); } });
        }
        if (simFallback(vehicle)) restoreSim();
    }

    /* ---------- cockpit ---------- */

    private static void onAsl(Runnable r) {
        try {
            ASLFrameworkFactory.getASLFrameworkAPI().getServices().getASLThreadSwitch().enqueue(r);
        } catch (Throwable t) { log("ASL thread not available: " + t); }
    }

    private static void applyOnAsl() {
        try {
            if (!installTried) { installTried = true; install(); }
            if (delegate != null) nudge();
        } catch (Throwable t) { log("cockpit hand-over failed: " + t); }
    }

    /** Once: the delegate takes the factory slot (created first by the factory's own getter) and stays; it forwards. */
    private static void install() throws Exception {
        SmartphoneIntegrationService current = APIFactory.getAPIFactory().getSmartphoneIntegrationService();
        if (current == null) { log("smartphone integration service missing"); return; }
        if (current.getClass().getName().indexOf("Dummy") >= 0) { log("smartphone integration not coded: left alone"); return; }
        Field[] fields = APIFactory.class.getDeclaredFields();
        for (int i = 0; i < fields.length; i++)
            if (fields[i].getType() == SmartphoneIntegrationService.class && java.lang.reflect.Modifier.isStatic(fields[i].getModifiers()))
                slot = fields[i];
        if (slot == null) { log("smartphone integration slot not found"); return; }
        slot.setAccessible(true);
        Service s = new Service(current);
        slot.set(null, s);
        delegate = s;
        log("smartphone integration delegate installed over " + current.getClass().getName());
    }

    /** Lets the live telephone control unit run its own check again (its update callback re-reads the type, now through the delegate). */
    private static void nudge() {
        Service d = delegate;
        List listeners = registeredListeners(d.stock);
        int n = 0;
        for (int i = 0; listeners != null && i < listeners.size(); i++) {
            Object l = listeners.get(i);
            if (l == null || l.getClass().getName().indexOf("TelephoneFunctionControlUnit") < 0) continue;
            ((SmartphoneIntegrationServiceListener) l).updateSmartphoneIntegrationData(d, LISTENER_ID);
            n++;
        }
        log(n > 0 ? "telephone control unit re-checked (" + n + ")" : "telephone control unit not found: acts at the next update");
    }

    private static List registeredListeners(Object stock) {
        try {
            for (Class c = stock.getClass(); c != null; c = c.getSuperclass()) {
                Method[] ms = c.getDeclaredMethods();
                for (int i = 0; i < ms.length; i++) {
                    Class[] p = ms[i].getParameterTypes();
                    if ("getRegisteredServiceDelegates".equals(ms[i].getName()) && p.length == 1 && p[0] == Integer.TYPE) {
                        ms[i].setAccessible(true);
                        Object r = ms[i].invoke(stock, new Object[] { new Integer(LISTENER_ID) });
                        return r instanceof List ? new ArrayList((List) r) : null;
                    }
                }
            }
        } catch (Throwable t) { log("listener lookup failed: " + t); }
        return null;
    }

    /** Stock service with one change: the telephone control unit does not see CarPlay while hide is set. */
    private static final class Service implements SmartphoneIntegrationService {
        final SmartphoneIntegrationService stock;
        Service(SmartphoneIntegrationService stock) { this.stock = stock; }
        public void addSmartphoneIntegrationServiceListener(SmartphoneIntegrationServiceListener l, int[] ids) {
            stock.addSmartphoneIntegrationServiceListener(l, ids);
        }
        public void removeSmartphoneIntegrationServiceListener(SmartphoneIntegrationServiceListener l, int[] ids) {
            stock.removeSmartphoneIntegrationServiceListener(l, ids);
        }
        public int getSmarphoneIntegrationActiveConnectionType() {
            int type = stock.getSmarphoneIntegrationActiveConnectionType();
            if (type != CARPLAY && !(wirelessSession && !hide)) return type;
            if (type == CARPLAY && !hide) return type;
            try {
                String caller = caller();
                boolean tel = caller != null && caller.indexOf("TelephoneFunctionControlUnit") >= 0;
                int answer = MibrPhoneTypeRule.decide(type, hide, wirelessSession, tel);
                if (decisionLogs < MAX_DECISION_LOGS) { decisionLogs++; log("connection type " + type + " asked by " + caller + ": answered " + answer); }
                return answer;
            } catch (Throwable t) { return type; }
        }
    }

    /** First stack frame outside this class, as text ("pkg.Class.method(File:line)"); null if the VM prints no frames. */
    private static String caller() {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        new Throwable().printStackTrace(pw);
        pw.flush();
        String s = sw.toString();
        int pos = 0;
        while (pos < s.length()) {
            int end = s.indexOf('\n', pos);
            if (end < 0) end = s.length();
            String line = s.substring(pos, end).trim();
            pos = end + 1;
            if (!line.startsWith("at ")) continue;
            if (line.indexOf("MibrNativePhone") >= 0 || line.indexOf("java.lang.Throwable") >= 0) continue;
            return line.substring(3);
        }
        return null;
    }

    /* ---------- internal SIM ---------- */

    private static void restoreSim() {
        try {
            if (fNad == null) {
                Class c = Class.forName("de.vw.mib.asl.internal.phone.ASLPhoneData");
                phoneData = c.getMethod("getInstance", new Class[0]).invoke(null, new Object[0]);
                fNad = c.getField("nadMode");
                fCarPlay = c.getField("carPlayConnected");
                fSim = c.getField("internalSIMConnected");
            }
        } catch (Throwable t) {
            if (!nadUnavailableLogged) { nadUnavailableLogged = true; log("phone data not available: " + t); }
            return;
        }
        try {
            boolean carPlay = fCarPlay.getBoolean(phoneData), sim = fSim.getBoolean(phoneData);
            int nad = fNad.getInt(phoneData);
            long now = System.currentTimeMillis();
            if (!carPlay) {
                if (seenCarPlay) log("CarPlay gone");
                seenCarPlay = false; restoreDone = false; tries = 0;
                if (sim && nad != 0) { sawVoice = nad == 1; }
                return;
            }
            if (!seenCarPlay) {
                seenCarPlay = true; connectAt = now; lastTry = 0L; tries = 0; restoreDone = false;
                nadBefore = sawVoice ? 1 : 0;
                log("CarPlay connected: sim=" + sim + " nad=" + nad + " voiceBefore=" + sawVoice);
            }
            if (restoreDone || !sim || nadBefore != 1) return;
            if (nad == 1) { if (tries > 0) { restoreDone = true; log("SIM voice mode kept"); } return; }
            if (nad != 2) return;
            if (now - connectAt < SETTLE_MS || now - connectAt > WINDOW_MS || now - lastTry < RETRY_MS) return;
            if (tries >= MAX_TRIES) { restoreDone = true; log("SIM voice mode not restored, giving up"); return; }
            tries++; lastTry = now;
            sendVoiceMode();
        } catch (Throwable t) { log("SIM check failed: " + t); }
    }

    /** The settings event "SIM data only" (stock phone setter) with false = voice and data. */
    private static void sendVoiceMode() {
        try {
            de.vw.mib.genericevents.GenericEvents ge = ASLFrameworkFactory.getASLFrameworkAPI().getServices().getGenericEvents();
            EventGeneric ev = ge.getEventFactory().newEvent(0, PHONE_SETTER_TARGET, SET_NAD_DATA_ONLY);
            ev.setBoolean(0, false);
            ge.getEventDispatcher().sendSafe(ev);
            log("SIM data only was set with CarPlay: asked for voice and data again (try " + tries + ")");
        } catch (Throwable t) { log("SIM event failed: " + t); }
    }

    static void log(String msg) {
        FileOutputStream out = null;
        try {
            File f = new File(LOG);
            if (f.length() > LOG_MAX) return;
            out = new FileOutputStream(LOG, true);
            out.write((System.currentTimeMillis() + " " + msg + "\n").getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }
}
