package de.mibr.hmi;

import de.vw.mib.asl.api.bap.BAPInterfaceProvider;
import de.vw.mib.asl.api.bap.dispatcher.BAPDispatcher;
import de.vw.mib.asl.api.bap.lcu.BAPLogicalControlUnit;
import de.vw.mib.asl.framework.api.framework.ASLFrameworkFactory;
import de.vw.mib.asl.internal.kombipictureserver.common.api.bap.audiosd.BapAudioSdActiveSource;
import de.vw.mib.asl.internal.kombipictureserver.common.api.bap.audiosd.BapAudioSdCurrentStationHandle;
import de.vw.mib.bap.mqbab2.generated.audiosd.serializer.CurrentStation_Handle_Status;
import de.vw.mib.asl.internal.kombipictureserver.common.api.bap.audiosd.BapAudioSdService;
import de.vw.mib.asl.internal.kombipictureserver.common.api.media.asl.MediaCoverArtService;
import de.vw.mib.bap.datatypes.BAPEntity;
import de.vw.mib.bap.functions.ArrayListener;
import de.vw.mib.bap.functions.BAPFunction;
import de.vw.mib.bap.functions.BAPFunctionController;
import de.vw.mib.bap.functions.MethodListener;
import de.vw.mib.bap.functions.Property;
import de.vw.mib.bap.functions.PropertyListener;
import de.vw.mib.bap.marshalling.BAPFunctionRegistry;
import de.vw.mib.bap.mqbab2.common.api.APIFactory;
import de.vw.mib.bap.mqbab2.common.api.stages.BAPStage;
import de.vw.mib.bap.mqbab2.common.api.stages.BAPStageContext;
import de.vw.mib.bap.mqbab2.generated.audiosd.serializer.CurrentStationInfo_Status;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.dsi.ifc.global.ResourceLocator;

/**
 * CarPlay title, artist, album and cover in the Skoda Virtual Cockpit media tab. The iAP2 side writes
 * /dev/shmem/mibr-np.state (format: see MibrNowPlayingRam) and the cover PNG next to it. Two overlays, both
 * only while the audio component is CarPlay (6) and the file carries data; otherwise stock is untouched:
 *
 * Text: the stock BAP function CurrentStationInfo (audio SD, logical unit 49) only sends "Apple CarPlay" for
 * component 6. We reach the function object through the BAP registry (BAPLogicalControlUnit
 * .getBapObserverRegistry, function id 21) and give it a forwarding BAPStageContext through its own public
 * setDelegate. The context forwards everything; only the PropertyListener it hands out fills primary
 * (title), secondary (artist) and tertiary (album) information of the CurrentStationInfo status just before
 * the stock listener sends it. No stock class is replaced.
 *
 * Cover: the stock picture server use case CoverArt (target 1480000, category 1480001) answers the
 * cluster's cover requests from two services (MediaCoverArtService: list 58, BapAudioSdService: BAP active
 * source and station handle). While we are active, forwarding services sit in its two private fields: the
 * cover service returns a ResourceLocator for the cover file, the BAP service reports a station handle when
 * stock has none (component 6: -1) and a source type the use case accepts. The use case then runs its own
 * code (check, responseCoverArt to the cluster, answer to the cluster's request). When we stop, the original
 * services go back and the use case is asked to resend its stock state.
 *
 * Every stock access runs on the ASL thread and every failure is swallowed; titles are never logged.
 */
public final class MibrCockpitNowPlaying {
    static final String STATE = "/dev/shmem/mibr-np.state";
    static final String COVER_DIR = "/dev/shmem/";
    static final String LOG = "/tmp/mibr-nowplaying-hmi.log";
    private static final long LOG_MAX = 262144L;
    private static final int POLL_MS = 500, VERIFY_TICKS = 2;
    private static final int COMPONENT_SMARTPHONE = 6, BAP_AUDIO_SD = 49, FUNCTION_CURRENT_STATION_INFO = 21, FUNCTION_CURRENT_STATION_HANDLE = 22;
    /* Picture server target / CoverArt category ids differ per OEM generation (verified in the lsd.jar of each profile:
     * PictureServerController.getDefaultTargetId and CoverArt.getIdentifier). Skoda MU1440 p4526: 0x40951600 / 0x41951600
     * (the old 1480000/1480001 are not in that jar, so the lookup failed there); SEAT MU1409 p4708 and MU1447 p4709: 1480000 / 1480001. */
    private static final int[][] PICTURE_SERVER_IDS = { { 1083512320, 1100289536 }, { 1480000, 1480001 } };
    private static int pictureMiss;
    private static final int FALLBACK_SOURCE_TYPE = 19;

    private static boolean started;
    /* worker only */
    private static long stamp = -1L, length = -1L, lastGen = -1L, lastSeq = -1L;
    private static MibrNowPlayingRam current;
    private static boolean fed;
    private static int tick;
    /* written on the ASL thread, read by the stock threads that call our overlays (ASL thread, too) */
    private static volatile MibrNowPlayingRam overlay;
    private static volatile ResourceLocator coverLocator;
    /* ASL thread only: text */
    private static BAPStage stage;
    private static BAPStageContext stageOriginal;
    private static boolean textInstalled, textShown;
    private static long textSeq = -1L;
    /* ASL thread only: cover */
    private static Object coverArt;
    private static Field fieldMedia, fieldBap;
    private static Object originalMedia, originalBap;
    private static boolean coverInstalled;
    private static String coverUrl;
    private static int lastComponent = -1;
    /* Station handle shared by the BAP CurrentStationHandle status and the cover use case; alternates 1/2 per new cover. */
    private static volatile int coverHandle = 1;
    /* ASL thread only: handle */
    private static BAPStage handleStage;
    private static BAPStageContext handleOriginal;
    private static boolean handleInstalled;

    private MibrCockpitNowPlaying() {}

    public static synchronized void start() {
        if (started) return;
        started = true;
        Thread t = new Thread(new Runnable() { public void run() { loop(); } }, "MibrCockpitNowPlaying");
        t.setDaemon(true);
        t.start();
    }

    private static void loop() {
        log("started");
        try { Thread.sleep(7000L); } catch (InterruptedException e) { return; }
        while (true) {
            try { tick(); } catch (Throwable t) { log("tick failed: " + t); }
            try { Thread.sleep((long) POLL_MS); } catch (InterruptedException e) { return; }
        }
    }

    private static void tick() {
        /* Switch: durable carplay-cover-cockpit.conf, default on; no RAM file = nothing to do. */
        boolean on = MibrDurableSwitch.CARPLAY_COVER_COCKPIT.persistedOn();
        File f = new File(STATE);
        boolean exists = on && f.exists();
        if (exists) {
            long st = f.lastModified(), len = f.length();
            if (st != stamp || len != length || current == null) {
                MibrNowPlayingRam r = parse(read(f));
                stamp = st; length = len;
                if (r != null && (r.gen != lastGen || r.seq != lastSeq)) {
                    lastGen = r.gen; lastSeq = r.seq;
                    current = r;
                    tick = VERIFY_TICKS; /* new data: apply now */
                } /* unreadable or same seq: keep the previous snapshot */
            }
        } else if (current != null) {
            current = null; stamp = length = lastGen = lastSeq = -1L; tick = VERIFY_TICKS;
        }
        MibrNowPlayingRam c = current;
        final MibrNowPlayingRam desired = exists && c != null && (c.hasText() || c.coverName() != null) ? c : null;
        if (desired == null && !fed) return;
        /* apply on a new snapshot, and every VERIFY_TICKS polls: the audio component changes without a file change,
         * and stock may rebuild the objects we sit in */
        if (++tick < VERIFY_TICKS) return;
        tick = 0;
        fed = desired != null;
        publish(desired);
    }

    private static MibrNowPlayingRam parse(String text) {
        MibrNowPlayingRam r = MibrNowPlayingRam.parse(text);
        if (r == null && text != null) log("state file rejected (v/format)");
        return r;
    }

    private static String read(File f) {
        long n = f.length();
        if (n <= 0L || n > (long) MibrNowPlayingRam.MAX_BYTES) return null;
        FileInputStream in = null;
        try {
            byte[] b = new byte[(int) n];
            in = new FileInputStream(f);
            int got = 0, k;
            while (got < b.length && (k = in.read(b, got, b.length - got)) > 0) got += k;
            return new String(b, 0, got, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static void publish(final MibrNowPlayingRam d) {
        try {
            ASLFrameworkFactory.getASLFrameworkAPI().getServices().getASLThreadSwitch().enqueue(new Runnable() {
                public void run() {
                    try { apply(d); } catch (Throwable t) { log("inject failed: " + t); }
                }
            });
        } catch (Throwable t) {
            log("ASL thread not available: " + t);
        }
    }

    /* ---- ASL thread ---- */

    /** d == null: give everything back to stock. */
    private static void apply(MibrNowPlayingRam d) {
        overlay = d;
        boolean carplay = d != null && carplayAudio();
        String file = d == null ? null : d.coverName();
        String url = file != null && new File(COVER_DIR + file).isFile() ? COVER_DIR + file : null;
        try { applyText(d, carplay && d.hasText()); } catch (Throwable t) { log("text overlay failed: " + t); }
        try { applyCover(carplay ? url : null); } catch (Throwable t) { log("cover overlay failed: " + t); }
    }

    private static boolean carplayAudio() {
        try {
            int comp = APIFactory.getAPIFactory().getSoundService().getCurrentAudioComponent();
            if (comp != lastComponent) { lastComponent = comp; log("audio component " + comp); }
            if (comp != COMPONENT_SMARTPHONE) return false;
            int type = APIFactory.getAPIFactory().getSmartphoneIntegrationService().getSmarphoneIntegrationActiveConnectionType();
            return type == 0 || type == 2; /* not MirrorLink, Android Auto, CarLife */
        } catch (Throwable t) {
            return false;
        }
    }

    /* ---- text ---- */

    private static void applyText(MibrNowPlayingRam d, boolean show) throws Exception {
        if (d == null) {
            boolean was = textShown;
            uninstallText();
            if (was) { textShown = false; resend(); }
            return;
        }
        if (!installText()) return;
        if (show != textShown || (show && d.seq != textSeq)) {
            textShown = show;
            textSeq = d.seq;
            resend();
        }
    }

    private static void resend() {
        BAPStage s = stage;
        if (s != null) s.process(-1); /* CurrentStationInfo recomputes and sends */
    }

    private static boolean installText() throws Exception {
        Field fd = BAPInterfaceProvider.class.getDeclaredField("_bapDispatcher");
        fd.setAccessible(true);
        Object disp = fd.get(null); /* never create one here */
        if (!(disp instanceof BAPDispatcher)) { log("BAP dispatcher not up"); return false; }
        BAPLogicalControlUnit lcu = ((BAPDispatcher) disp).getLogicalControlUnit(BAP_AUDIO_SD);
        Object reg = lcu == null ? null : lcu.getBapObserverRegistry();
        if (!(reg instanceof BAPFunctionRegistry) || !(reg instanceof BAPStageContext)) { log("BAP audio SD registry not reachable"); return false; }
        Object fn = ((BAPFunctionRegistry) reg).getBAPFunction(FUNCTION_CURRENT_STATION_INFO);
        if (!(fn instanceof BAPStage) || fn.getClass().getName().indexOf("CurrentStationInfo") < 0) { log("CurrentStationInfo function not found"); return false; }
        if (fn != stage) { /* first time or rebuilt by stock: the old delegate is gone with the old object */
            stage = (BAPStage) fn; stageOriginal = (BAPStageContext) reg; textInstalled = false; textShown = false; textSeq = -1L;
        }
        if (!textInstalled) {
            stage.setDelegate(new Context(stageOriginal));
            textInstalled = true;
            log("title overlay installed");
        }
        return true;
    }

    private static void uninstallText() {
        if (textInstalled && stage != null && stageOriginal != null) {
            try { stage.setDelegate(stageOriginal); } catch (Throwable t) { log("uninstall failed: " + t); }
            log("title overlay removed");
        }
        textInstalled = false;
    }

    /* ---- station handle (BAP function 22) ---- */

    private static void resendHandle() {
        BAPStage s = handleStage;
        if (s != null) s.process(-1); /* CurrentStationHandle recomputes and sends */
    }

    private static boolean installHandle() throws Exception {
        Field fd = BAPInterfaceProvider.class.getDeclaredField("_bapDispatcher");
        fd.setAccessible(true);
        Object disp = fd.get(null);
        if (!(disp instanceof BAPDispatcher)) return false;
        BAPLogicalControlUnit lcu = ((BAPDispatcher) disp).getLogicalControlUnit(BAP_AUDIO_SD);
        Object reg = lcu == null ? null : lcu.getBapObserverRegistry();
        if (!(reg instanceof BAPFunctionRegistry) || !(reg instanceof BAPStageContext)) return false;
        Object fn = ((BAPFunctionRegistry) reg).getBAPFunction(FUNCTION_CURRENT_STATION_HANDLE);
        if (!(fn instanceof BAPStage) || fn.getClass().getName().indexOf("CurrentStationHandle") < 0) { log("CurrentStationHandle function not found"); return false; }
        if (fn != handleStage) { handleStage = (BAPStage) fn; handleOriginal = (BAPStageContext) reg; handleInstalled = false; }
        if (!handleInstalled) {
            handleStage.setDelegate(new HandleContext(handleOriginal));
            handleInstalled = true;
            log("handle overlay installed");
        }
        return true;
    }

    private static void uninstallHandle() {
        boolean was = handleInstalled;
        if (was && handleStage != null && handleOriginal != null) {
            try { handleStage.setDelegate(handleOriginal); resendHandle(); } catch (Throwable t) { log("handle uninstall failed: " + t); }
            log("handle overlay removed");
        }
        handleInstalled = false;
    }

    /** Replaces only the station handle of the CurrentStationHandle status (stock sends -1 for CarPlay). */
    static void fillHandle(BAPEntity e) {
        try {
            if (e instanceof CurrentStation_Handle_Status && coverLocator != null && carplayAudio()) {
                ((CurrentStation_Handle_Status) e).fsgHandle = coverHandle;
            }
        } catch (Throwable ignored) {
        }
    }

    private static final class HandleContext implements BAPStageContext {
        private final BAPStageContext orig;
        HandleContext(BAPStageContext orig) { this.orig = orig; }
        public void updateStages(BAPStage s, int[] ids, Object o) { orig.updateStages(s, ids, o); }
        public BAPEntity dequeueBAPEntity(BAPStage s, Class c) { return orig.dequeueBAPEntity(s, c); }
        public int getLogicalControlUnitID() { return orig.getLogicalControlUnitID(); }
        public ArrayListener getArrayListener(BAPFunctionController c) { return orig.getArrayListener(c); }
        public MethodListener getMethodListener(BAPFunctionController c) { return orig.getMethodListener(c); }
        public PropertyListener getPropertyListener(BAPFunctionController c) {
            final PropertyListener real = orig.getPropertyListener(c);
            return real == null ? null : new PropertyListener() {
                public boolean statusProperty(BAPEntity e, Property p) { fillHandle(e); return real.statusProperty(e, p); }
                public boolean statusAckProperty(BAPEntity e, Property p) { return real.statusAckProperty(e, p); }
                public void requestError(int code, BAPFunction f) { real.requestError(code, f); }
            };
        }
    }

    /** Fills title, artist and album into the CurrentStationInfo status just before the stock listener sends it. */
    static void fill(BAPEntity e) {
        try {
            MibrNowPlayingRam d = overlay;
            if (!(e instanceof CurrentStationInfo_Status) || d == null || !d.hasText() || !carplayAudio()) return;
            CurrentStationInfo_Status s = (CurrentStationInfo_Status) e;
            if (d.title.length() > 0) {
                s.primaryInformation.setContent(d.title); s.pi_Type = 72; s.pi_Id = 0;
                s.secondaryInformation.setContent(d.artist); s.si_Type = d.artist.length() > 0 ? 73 : 0;
            } else {
                s.primaryInformation.setContent(d.artist); s.pi_Type = 73; s.pi_Id = 0;
                s.secondaryInformation.setContent(""); s.si_Type = 0;
            }
            s.tertiaryInformation.setContent(d.album); s.ti_Type = d.album.length() > 0 ? 74 : 0;
        } catch (Throwable ignored) {
        }
    }

    private static final class Context implements BAPStageContext {
        private final BAPStageContext orig;
        Context(BAPStageContext orig) { this.orig = orig; }
        public void updateStages(BAPStage s, int[] ids, Object o) { orig.updateStages(s, ids, o); }
        public BAPEntity dequeueBAPEntity(BAPStage s, Class c) { return orig.dequeueBAPEntity(s, c); }
        public int getLogicalControlUnitID() { return orig.getLogicalControlUnitID(); }
        public ArrayListener getArrayListener(BAPFunctionController c) { return orig.getArrayListener(c); }
        public MethodListener getMethodListener(BAPFunctionController c) { return orig.getMethodListener(c); }
        public PropertyListener getPropertyListener(BAPFunctionController c) {
            final PropertyListener real = orig.getPropertyListener(c);
            return real == null ? null : new PropertyListener() {
                public boolean statusProperty(BAPEntity e, Property p) { fill(e); return real.statusProperty(e, p); }
                public boolean statusAckProperty(BAPEntity e, Property p) { return real.statusAckProperty(e, p); }
                public void requestError(int code, BAPFunction f) { real.requestError(code, f); }
            };
        }
    }

    /* ---- cover ---- */

    private static void applyCover(String url) throws Exception {
        if (url == null) {
            if (coverInstalled) restoreCover();
            return;
        }
        Object ca = findCoverArt();
        if (ca == null) return;
        if (ca != coverArt) { /* first time or rebuilt */
            coverArt = ca; coverInstalled = false; coverUrl = null;
            Class c = ca.getClass();
            fieldMedia = c.getDeclaredField("_mediaCoverArtService");
            fieldBap = c.getDeclaredField("_bapAudioSdService");
            fieldMedia.setAccessible(true);
            fieldBap.setAccessible(true);
        }
        if (!coverInstalled) {
            Object m = fieldMedia.get(ca), b = fieldBap.get(ca);
            if (!(m instanceof MediaCoverArtService) || !(b instanceof BapAudioSdService)) { log("cover use case not initialised yet"); return; }
            originalMedia = m; originalBap = b;
            fieldMedia.set(ca, new Cover((MediaCoverArtService) m));
            fieldBap.set(ca, new Bap((BapAudioSdService) b));
            coverInstalled = true;
            coverUrl = null;
            log("cover overlay installed");
        }
        if (!url.equals(coverUrl)) {
            coverUrl = url;
            coverLocator = new ResourceLocator(url);
            /* Stock asks the cluster for a cover again when the handle changes (USB track change): do the same. */
            coverHandle = coverHandle == 1 ? 2 : 1;
            try { if (installHandle()) resendHandle(); } catch (Throwable t) { log("handle overlay failed: " + t); }
            refreshCover(((BapAudioSdService) fieldBap.get(ca)));
            log("cover sent to cluster");
        }
    }

    private static void restoreCover() throws Exception {
        coverInstalled = false;
        coverUrl = null;
        coverLocator = null;
        uninstallHandle();
        if (coverArt == null) return;
        fieldMedia.set(coverArt, originalMedia);
        fieldBap.set(coverArt, originalBap);
        refreshCover((BapAudioSdService) originalBap);
        log("cover overlay removed");
    }

    /** The use case takes its source type from the service it is told about, then resends its state. */
    private static void refreshCover(BapAudioSdService bap) throws Exception {
        Class c = coverArt.getClass();
        c.getMethod("updateBapAudioSd", new Class[] { BapAudioSdService.class, Integer.TYPE })
            .invoke(coverArt, new Object[] { bap, new Integer(16) }); /* 16: active source */
        /* (0, 0, 255) is the use case's "resend the current cover" request */
        c.getMethod("dsiKombiPictureServerIndicationCoverArt", new Class[] { Long.TYPE, Integer.TYPE, Integer.TYPE })
            .invoke(coverArt, new Object[] { new Long(0L), new Integer(0), new Integer(255) });
    }

    private static Object findCoverArt() throws Exception {
        for (int i = 0; i < PICTURE_SERVER_IDS.length; i++) {
            Object target = ASLFrameworkFactory.getASLFrameworkAPI().getServices().getGenericEvents()
                .getEventDispatcher().getTarget(PICTURE_SERVER_IDS[i][0]);
            if (target == null) continue;
            Object cat = target.getClass().getMethod("getCategory", new Class[] { Integer.TYPE })
                .invoke(target, new Object[] { new Integer(PICTURE_SERVER_IDS[i][1]) });
            if (cat == null || cat.getClass().getName().indexOf("CoverArt") < 0) { log("cover use case not found (target " + PICTURE_SERVER_IDS[i][0] + ")"); return null; }
            if (pictureMiss != -1) { log("picture server target " + PICTURE_SERVER_IDS[i][0] + " found"); pictureMiss = -1; }
            return cat;
        }
        /* logged on a doubling schedule: this is polled about once a second */
        if (pictureMiss >= 0 && ++pictureMiss > 0 && (pictureMiss & (pictureMiss - 1)) == 0) log("picture server target not found (" + pictureMiss + " tries)");
        return null;
    }

    private static boolean coverSupported(int type) {
        switch (type) {
            case 6: case 7: case 8: case 10: case 11: case 15: case 16:
            case 18: case 19: case 20: case 21: case 22:
                return true;
            default:
                return false;
        }
    }

    /** Cover service of the use case: our file while active. */
    private static final class Cover implements MediaCoverArtService {
        private final MediaCoverArtService orig;
        Cover(MediaCoverArtService orig) { this.orig = orig; }
        public ResourceLocator getCoverArt() { ResourceLocator l = coverLocator; return l != null ? l : orig.getCoverArt(); }
        public boolean isCoverValid() { return coverLocator != null || orig.isCoverValid(); }
    }

    /** BAP audio SD view of the use case: a source type that supports covers and a handle, stock values when they work. */
    private static final class Bap implements BapAudioSdService, BapAudioSdActiveSource, BapAudioSdCurrentStationHandle {
        private final BapAudioSdService orig;
        Bap(BapAudioSdService orig) { this.orig = orig; }
        public BapAudioSdActiveSource getActiveSource() { return this; }
        public BapAudioSdCurrentStationHandle getCurrentStationHandle() { return this; }
        public int getActiveSourceSourceType() {
            int t = orig.getActiveSource().getActiveSourceSourceType();
            return coverSupported(t) ? t : FALLBACK_SOURCE_TYPE;
        }
        public int getActiveSourceSourceListReference() { return orig.getActiveSource().getActiveSourceSourceListReference(); }
        public int getCurrentStationHandleCurrentStationHandle() {
            return coverHandle; /* same value the BAP CurrentStationHandle status reports */
        }
        public int getCurrentStationHandlePresetListReference() { return orig.getCurrentStationHandle().getCurrentStationHandlePresetListReference(); }
        public int getCurrentStationHandlePresetListAbsPos() { return orig.getCurrentStationHandle().getCurrentStationHandlePresetListAbsPos(); }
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
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
    }
}
