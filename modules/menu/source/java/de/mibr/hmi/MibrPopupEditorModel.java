package de.mibr.hmi;

/** Java 1.2, owned session state. No transport, persistence, SET or SAVE. */
public final class MibrPopupEditorModel {
    /** r47: virtual row after the 48 registry keys: the engine type of the CarPlay Identify (not a registry setting). */
    public static final int ENGINE = MibrSettingsCatalog.KEYS.length;
    /** r55: virtual rows of "Bildbereich folgt Cockpit-Ansicht" (follow, pos, area at Voll / Wide / Center, sport). */
    public static final int VIEW_FOLLOW = ENGINE + 1, VIEW_POS = ENGINE + 2, VIEW_RS = ENGINE + 3, VIEW_MAP0 = ENGINE + 4,
        VIEW_MAP1 = ENGINE + 5, VIEW_MAP4 = ENGINE + 6, VIEW_SPORT = ENGINE + 7,
        SCALE_MAIN = ENGINE + 8, SCALE_CLUSTER = ENGINE + 9,
        MENU_LANGUAGE = ENGINE + 10,
        // ENGINE + 11 was the removed "Demo GPS position" row (r15k); the number stays unused, no renumbering.
        SCALE_PHYSICAL = ENGINE + 12,
        SCALE_MAIN_PHYSICAL = ENGINE + 13,
        /** R2 2026-10-31: main-list checkbox "CarPlay-Navigation" (broker CARPLAY_NAV_*, values on/off). */
        CARPLAY_NAV = ENGINE + 14,
        /** Erweitert checkbox "Logs auf SD-Karte" (broker SD_LOG_*, values on/off). */
        SD_LOG = ENGINE + 15,
        /** Pfeile im Cockpit, in menu order (broker NAV_*). */
        NAV_SOURCE = ENGINE + 16, NAV_DISPLAY = ENGINE + 17, NAV_TEXT = ENGINE + 18, NAV_BOTTOM = ENGINE + 19,
        NAV_SIDE = ENGINE + 20, NAV_LANES = ENGINE + 21,
        /** Demo route: RAM only, off again after every restart. */
        NAV_DEMO = ENGINE + 23,
        /** CarPlay map: automatic, light, dark. */
        NAV_NIGHT = ENGINE + 22,
        /** Safe areas: five rows (x, y, w, h, reset) each for Voll, Wide, Center. */
        SAFE_FIRST = ENGINE + 24, SAFE_END = SAFE_FIRST + 15,
        /** Expertenmodus: off, session (RAM), on (broker EXPERT_MODE). */
        EXPERT_MODE = SAFE_END,
        /** Kalibrierbild: RAM checkbox like the demo route. */
        CALIB_IMAGE = SAFE_END + 1,
        /** Wireless CarPlay (optional module): checkbox, broker WIRELESS_*, values on/off; applies after a restart. */
        WIRELESS = SAFE_END + 2,
        /** Wireless page options (broker switches; applied when the module starts): checkboxes USB/auto/keys/internet, dropdowns pad mode/speed/debug. */
        WL_USB = SAFE_END + 3, WL_AUTO = SAFE_END + 4, WL_KEYS = SAFE_END + 5, WL_PADMODE = SAFE_END + 6,
        WL_SPEED = SAFE_END + 7, WL_INTERNET = SAFE_END + 8, WL_DEBUG = SAFE_END + 9,
        /** CarPlay page: wireless options (follow, fps, AltScreen, zoom) and the cockpit adapters (calls, title/cover). */
        WL_FOLLOW = SAFE_END + 10, WL_FPS = SAFE_END + 11, WL_ALTSCREEN = SAFE_END + 12, WL_ZOOM = SAFE_END + 13,
        CP_CALLS = SAFE_END + 14, CP_COVER = SAFE_END + 15,
        /** r17: Erweitert checkbox "Telemetrie (MQTT)" (broker TELEMETRY_*, values on/off). */
        TELEMETRY = SAFE_END + 16,
        /** r17 Netzwerk page: SSH over the tailnet (checkbox) and the telemetry uplink (dropdown). */
        TELEMETRY_SSH = SAFE_END + 17, TELEMETRY_UPLINK = SAFE_END + 18,
        
        /** Vehicle data to the iPhone (broker VEHICLE_DATA_*, values on/off; also writes vdata.mode and vstatus.mode). */
        VEHICLE_DATA = SAFE_END + 19,
        /** beta4: Google Earth (satellite map) checkbox under Erweitert; broker GOOGLE_EARTH_*, takes effect after a full restart. */
        GOOGLE_EARTH = SAFE_END + 20,
        /** beta5 Netzwerk page: plan the aux heater from Home Assistant (checkbox, broker AUXHEATER_PLAN_*). */
        AUXHEATER_PLAN = SAFE_END + 21,
        /** Netzwerk page: Internet via LTE for nav/Earth (broker WIRELESS_LTEOPEN_*, values on/off, default on). */
        NET_LTEOPEN = SAFE_END + 22,
        /** CarPlay UpMix: off, normal, intense (broker AUDIO_UPMIX). */
        AUDIO_UPMIX = SAFE_END + 23, 
        /** CarPlay page: cockpit phone while CarPlay is connected, vehicle or carplay (broker COCKPIT_PHONE_*, default vehicle). */
        CP_PHONE = SAFE_END + 24, 
        /** Netzwerk page: HERE live traffic (broker TELEMETRY_TRAFFIC_*, values on/off, default on). */
        NET_TRAFFIC = SAFE_END + 25, 
        /** Netzwerk page: traffic flow TFP (broker TELEMETRY_TRAFFIC_TFP_*, values on/off, default on). */
        NET_TRAFFIC_TFP = SAFE_END + 26, 
        /** Erweitert: fuel prices in the navigation (broker NAV_FUELPRICES_*, values on/off, default off; row only with the gate JAR). */
        NAV_FUELPRICES = SAFE_END + 27, 
        /** Erweitert: Street View (broker GOOGLE_STREETVIEW_*, values on/off, default off; row only with the gate JAR). */
        GOOGLE_STREETVIEW = SAFE_END + 28,
        /** Netzwerk page: live traffic limits in options.conf (MibrTrafficOptions, no broker): interval, daily, monthly, MB, TFP profile. */
        NET_TR_INTERVAL = SAFE_END + 29, NET_TR_DAILY = SAFE_END + 30, NET_TR_MONTHLY = SAFE_END + 31, NET_TR_MB = SAFE_END + 32,
        NET_TR_PROFILE = SAFE_END + 33,
        /** Netzwerk/Erweitert: options.conf rows of the same mechanism: fuel type (e10|e5|diesel), Street View radius (m), traffic incidents every Nth fetch (0..6). */
        NET_TR_FUEL = SAFE_END + 34, NET_TR_SVRADIUS = SAFE_END + 35, NET_TR_INCIDENTS = SAFE_END + 36,
        /** Netzwerk page: WLAN alongside SIM (broker WIRELESS_WLANSIM_*, values on/off, default off). */
        /** Connect page (beta9): options.conf on/off rows in the slots after NET_TR_INCIDENTS (MibrTrafficOptions keeps them contiguous). */
        CONNECT_SERVER = SAFE_END + 37, CONNECT_HOSTS = SAFE_END + 38, CONNECT_NOSSL = SAFE_END + 39, CONNECT_WIZARD = SAFE_END + 40,
        NET_WLANSIM = SAFE_END + 41,
        /** Connect page: navigation quick buttons (broker NAVI_QUICK_*, off|traffic|streetview|both, default off). */
        NAVI_QUICK = SAFE_END + 42,
        /** Netzwerk page (beta10 popup filter, MibrPopupGate): factory popups. Internet ask|allow|deny, the others show|hide (broker POPUP_*), default = stock. */
        NET_POPUP_INTERNET = SAFE_END + 43, NET_POPUP_SIM_INSERTED = SAFE_END + 44, NET_POPUP_SIM_DATAONLY = SAFE_END + 45,
        NET_POPUP_SIM_SAP = SAFE_END + 46, NET_POPUP_CARPLAY_MEDIA = SAFE_END + 47, NET_POPUP_BT_AUDIO = SAFE_END + 48,
        /** Netzwerk page (beta10.2, live test only): keep the SIM mode when CarPlay connects, stock | keep. */
        NET_SIM_MODE = SAFE_END + 49,
        /** Connect page: owner PIN of the registration wizard (options.conf connect_pin, 4-8 digits, default 1234; slot 12 of MibrTrafficOptions). */
        CONNECT_PIN = SAFE_END + 50,
        /** Navigation page: destinations from Home Assistant (options.conf nav_destinations_ha on|off, slot 13 of MibrTrafficOptions, mirrored to the features file by the apply hook). */
        NAV_DEST_HA = SAFE_END + 51,
        /** Fahrzeug page (beta10.3): arrow jump from the factory sport stopwatch to the Fahrzeugwerte page (MibrCarArrowGate), on|off. */
        VEHICLE_ARROW = SAFE_END + 52,
        /** Fahrzeug page (beta10.4): compact Fahrzeugwerte page with round gauges (MibrGaugeBoard), on|off. */
        VEHICLE_COMPACT = SAFE_END + 53,
        VIRTUAL_END = SAFE_END + 54;
    /** The popup filter rows (all dropdowns). */
    static boolean isPopupFilter(int index){return index>=NET_POPUP_INTERNET&&index<=NET_SIM_MODE;}
    /** Menu row id of a popup filter row; the value labels are the i18n keys "<id>.v.<value>". */
    static String popupRowId(int index){
        return index==NET_POPUP_INTERNET?"network.popup_internet":index==NET_POPUP_SIM_INSERTED?"network.popup_sim_inserted":
            index==NET_POPUP_SIM_DATAONLY?"network.popup_sim_dataonly":index==NET_POPUP_SIM_SAP?"network.popup_sim_sap":
            index==NET_POPUP_CARPLAY_MEDIA?"network.popup_carplay_media":index==NET_POPUP_BT_AUDIO?"network.popup_bt_audio_quality":"network.sim_mode_on_carplay";
    }
    static boolean isSafe(int index){return index>=SAFE_FIRST&&index<SAFE_END;}
    static int safeField(int index){return (index-SAFE_FIRST)%5;}
    /** The first of the rows of a safe area, the key its broker readback is reported on. */
    static int safeBase(int index){return SAFE_FIRST+(index-SAFE_FIRST)/5*5;}
    /** The broker-owned durable choice behind a virtual row, or null. */
    static MibrDurableSwitch durable(int index) {
        if(index==CARPLAY_NAV)return MibrDurableSwitch.CARPLAY_NAV;
        if(index==SD_LOG)return MibrDurableSwitch.SD_LOG;
        if(index==NAV_SOURCE)return MibrDurableSwitch.NAV_SOURCE;
        if(index==NAV_DISPLAY)return MibrDurableSwitch.NAV_DISPLAY;
        if(index==NAV_TEXT)return MibrDurableSwitch.NAV_TEXT;
        if(index==NAV_BOTTOM)return MibrDurableSwitch.NAV_BOTTOM;
        if(index==NAV_SIDE)return MibrDurableSwitch.NAV_SIDE;
        if(index==NAV_LANES)return MibrDurableSwitch.NAV_LANES;
        if(index==NAV_NIGHT)return MibrDurableSwitch.NAV_NIGHT;
        if(index==EXPERT_MODE)return MibrDurableSwitch.EXPERT_MODE;
        if(index==WIRELESS)return MibrDurableSwitch.WIRELESS;
        if(index==WL_USB)return MibrDurableSwitch.WIRELESS_USB;
        if(index==WL_AUTO)return MibrDurableSwitch.WIRELESS_AUTO;
        if(index==WL_KEYS)return MibrDurableSwitch.WIRELESS_KEYS;
        if(index==WL_PADMODE)return MibrDurableSwitch.WIRELESS_PADMODE;
        if(index==WL_SPEED)return MibrDurableSwitch.WIRELESS_SPEED;
        if(index==WL_INTERNET)return MibrDurableSwitch.WIRELESS_INTERNET;
        if(index==WL_DEBUG)return MibrDurableSwitch.WIRELESS_DEBUG;
        if(index==WL_FOLLOW)return MibrDurableSwitch.WIRELESS_FOLLOW;
        if(index==WL_FPS)return MibrDurableSwitch.WIRELESS_FPS;
        if(index==WL_ALTSCREEN)return MibrDurableSwitch.WIRELESS_ALTSCREEN;
        if(index==WL_ZOOM)return MibrDurableSwitch.WIRELESS_ZOOM;
        if(index==CP_CALLS)return MibrDurableSwitch.CARPLAY_CALLS;
        if(index==CP_COVER)return MibrDurableSwitch.CARPLAY_COVER_COCKPIT;
        if(index==TELEMETRY)return MibrDurableSwitch.TELEMETRY;
        if(index==TELEMETRY_SSH)return MibrDurableSwitch.TELEMETRY_SSH;
        if(index==TELEMETRY_UPLINK)return MibrDurableSwitch.TELEMETRY_UPLINK;
        if(index==VEHICLE_DATA)return MibrDurableSwitch.VEHICLE_DATA;
        if(index==GOOGLE_EARTH)return MibrDurableSwitch.GOOGLE_EARTH;
        if(index==AUXHEATER_PLAN)return MibrDurableSwitch.AUXHEATER_PLAN;
        if(index==NET_LTEOPEN)return MibrDurableSwitch.WIRELESS_LTEOPEN;
        if(index==NET_WLANSIM)return MibrDurableSwitch.WIRELESS_WLANSIM;
        if(index==AUDIO_UPMIX)return MibrDurableSwitch.AUDIO_UPMIX;
        if(index==CP_PHONE)return MibrDurableSwitch.COCKPIT_PHONE_MODE;
        if(index==NET_TRAFFIC)return MibrDurableSwitch.TELEMETRY_TRAFFIC;
        if(index==NET_TRAFFIC_TFP)return MibrDurableSwitch.TELEMETRY_TRAFFIC_TFP;
        if(index==NAV_FUELPRICES)return MibrDurableSwitch.NAV_FUELPRICES;
        if(index==GOOGLE_STREETVIEW)return MibrDurableSwitch.GOOGLE_STREETVIEW;
        if(index==NAVI_QUICK)return MibrDurableSwitch.NAVI_QUICK;
        if(index==NET_POPUP_INTERNET)return MibrDurableSwitch.POPUP_INTERNET;
        if(index==NET_POPUP_SIM_INSERTED)return MibrDurableSwitch.POPUP_SIM_INSERTED;
        if(index==NET_POPUP_SIM_DATAONLY)return MibrDurableSwitch.POPUP_SIM_DATAONLY;
        if(index==NET_POPUP_SIM_SAP)return MibrDurableSwitch.POPUP_SIM_SAP;
        if(index==NET_POPUP_CARPLAY_MEDIA)return MibrDurableSwitch.POPUP_CARPLAY_MEDIA;
        if(index==NET_POPUP_BT_AUDIO)return MibrDurableSwitch.POPUP_BT_AUDIO_QUALITY;
        if(index==NET_SIM_MODE)return MibrDurableSwitch.SIM_MODE_ON_CARPLAY;
        if(index==VEHICLE_ARROW)return MibrDurableSwitch.VEHICLE_ARROW_JUMP;
        if(index==VEHICLE_COMPACT)return MibrDurableSwitch.VEHICLE_VALUES_COMPACT;
        if(isSafe(index)){
            int area=(index-SAFE_FIRST)/5;
            return area==0?MibrDurableSwitch.SAFE_VOLL:area==1?MibrDurableSwitch.SAFE_WIDE:MibrDurableSwitch.SAFE_CENTER;
        }
        return null;
    }
    static int keyOf(MibrDurableSwitch sw) {
        for(int i=ENGINE;i<VIRTUAL_END;i++)if(durable(i)==sw)return i;
        return -1;
    }
    /** Durable rows that are checkboxes; the other durable rows are dropdowns. */
    static boolean durableCheck(int index) {
        return index==CARPLAY_NAV||index==SD_LOG||index==NAV_SIDE||index==NAV_LANES||index==WIRELESS||
            index==WL_USB||index==WL_AUTO||index==WL_KEYS||index==WL_INTERNET||index==WL_FOLLOW||index==WL_ALTSCREEN||
            index==WL_ZOOM||index==CP_CALLS||index==CP_COVER||index==TELEMETRY||index==TELEMETRY_SSH||index==VEHICLE_DATA||index==GOOGLE_EARTH||index==AUXHEATER_PLAN||index==NET_LTEOPEN||index==NET_TRAFFIC||index==NET_TRAFFIC_TFP||index==NAV_FUELPRICES||index==GOOGLE_STREETVIEW||index==NET_WLANSIM||index==VEHICLE_ARROW||index==VEHICLE_COMPACT;
    }
    /** True for the engine row and the view rows: values come from the broker, not from the 48-key registry. */
    public static boolean isVirtual(int index) { return index >= ENGINE && index < VIRTUAL_END; }
    public static boolean isScaling(int index) { return index == SCALE_MAIN || index == SCALE_CLUSTER || index == SCALE_PHYSICAL || index == SCALE_MAIN_PHYSICAL; }
    public static String scalingId(int index) {
        if(index==SCALE_MAIN)return "scaling.main.zoomFactor";
        if(index==SCALE_CLUSTER)return "scaling.cluster.zoomFactor";
        if(index==SCALE_PHYSICAL)return "scaling.cluster.physicalSize";
        if(index==SCALE_MAIN_PHYSICAL)return "scaling.main.physicalSize";
        return null;
    }
    private final MibrDraftChoiceModel[] drafts = new MibrDraftChoiceModel[VIRTUAL_END];
    private final String[] current = new String[VIRTUAL_END];
    private final boolean[] tempReadback = new boolean[VIRTUAL_END];
    private int opened = -1;
    private int operation;
    private boolean available;

    public MibrPopupEditorModel() {
        for (int i = 0; i < drafts.length; i++) drafts[i] = new MibrDraftChoiceModel(i);
    }
    public void setAvailable(boolean value) { available = value; if (!value) cancel(); }
    public boolean available() { return available; }
    public static boolean visible(int index) {
        if (isVirtual(index)) return true;
        return index >= 0 && index < MibrSettingsCatalog.KEYS.length &&
            !"hidden".equals(MibrSettingsCatalog.UI_SECTIONS[index]);
    }
    /**
     * r10 (owner 2026-10-20): Ankunftszeit, Tempolimit and Kompass are stock
     * CHECK rows over the canonical yes/no values. The canonical "user"
     * (App-Vorgabe) is not offered, but a read-back "user" is shown unchecked.
     */
    public boolean directToggle(int index) {
        if(durableCheck(index)||index==NAV_DEMO)return true;
        if(!visible(index) || isVirtual(index))return false;
        String key=MibrSettingsCatalog.KEYS[index];
        return "navigation.ETA".equals(key) || "navigation.speedLimit".equals(key) ||
               "navigation.compass".equals(key);
    }
    /** Checkbox state of a direct toggle for a value (never inferred when unknown). */
    public boolean checked(int index, String value) {
        return "yes".equals(value) || "1".equals(value) || "on".equals(value);
    }
    /** Owner-approved HMI writes. FPS is persisted with unit-reboot apply semantics. */
    public static boolean saveAllowed(int index) {
        if(!visible(index) || isVirtual(index))return false;
        String key=MibrSettingsCatalog.KEYS[index];
        // r14: Ansicht (viewarea.selected) is a live TEMP index and saved like the navigation values.
        // r23: carplay.enabled ("CarPlay im Cockpit") is the runtime pause shared with the KEY40 long press.
        return "viewarea.selected".equals(key) || "carplay.enabled".equals(key) || "maxFPS".equals(key) ||
               key.startsWith("navigation.") && !"navigation.url".equals(key);
    }
    /**
     * viewarea.selected ("Ansicht" dropdown) is a live index into the two
     * viewareas CarPlay negotiated, not a preference. No qualified
     * requestViewArea/updateViewArea owner exists yet, so the row is shown but
     * never opens, drafts or SETs.
     */
    public boolean liveViewGated(int index) {
        if(isScaling(index))return !MibrScalingState.writable(index);
        // No writable UI without a separately verified MIBR/3 language store
        if(index==MENU_LANGUAGE)return !MibrI18n.menuWritable();
        if(MibrTrafficOptions.slot(index)>=0)return !MibrTrafficOptions.available();
        if(durable(index)!=null)return !durable(index).writable();
        if(!visible(index) || isVirtual(index))return false;
        String key=MibrSettingsCatalog.KEYS[index];
        // carplay.enabled (r10 dropdown under Erweitert) needs a qualified
        // session owner as well (native session_control=0).
        return false;
    }
    public String[] options(int index) {
        if(index>=0&&index<MibrSettingsCatalog.KEYS.length&&"maxFPS".equals(MibrSettingsCatalog.KEYS[index]))
            return new String[]{"30","60"};
        return drafts[index].options();
    }
    public String label(int index, String value) { return drafts[index].labelFor(value); }
    public String draft(int index) { return drafts[index].draft(); }
    public String current(int index) { return current[index]; }
    /** Snapshot input only, never inferred from catalog defaults or a draft. */
    public void readback(int index, String value) { readback(index,value,false); }
    /** Desired/persisted/profile snapshot, NEVER effective runtime state. */
    public void readback(int index,String value,boolean fromTemp){
        current[index]=value;tempReadback[index]=fromTemp;
    }
    public boolean isTempConfirmed(int index){return tempReadback[index];}
    /** Called only after independent matching TEMP GET for all batch keys. */
    /** Only after verified MIBR/3 durable receipt AND matching atomic post-commit snapshot. */
    public void confirmPersistent(int index,String value){
        if(value==null || !value.equals(drafts[index].draft()))
            throw new IllegalStateException("PERSISTENT_DRAFT_RACE");
        readback(index,value,false);drafts[index].discard();
    }
    public void confirmTemp(int index,String value){
        if(value==null || !value.equals(drafts[index].draft()))
            throw new IllegalStateException("TEMP_DRAFT_RACE");
        readback(index,value,true);drafts[index].discard();
    }
    /** A refused save drops the wish; the row shows the stored value again. */
    public void discardDraft(int index){drafts[index].discard();}
    public String valueText(int index) {
        return drafts[index].hasDraft() ? "DRAFT: " + drafts[index].draft() :
            "CURRENT: " + (current[index] == null ? "UNKNOWN" : current[index]);
    }
    public int selectedOption(int index) {
        String value = drafts[index].hasDraft() ? drafts[index].draft() : current[index];
        String[] opts = options(index);
        for (int i = 0; i < opts.length; i++) if (opts[i].equals(value)) return i;
        return -1; // UNKNOWN and current URL 'auto' are not fabricated choices.
    }
    public boolean open(int index) {
        cancel();
        if (!available || !visible(index) || directToggle(index) || liveViewGated(index) ||
            options(index).length == 0) return false;
        opened = index; return true;
    }
    public boolean choose(int option) {
        if (opened < 0) return false;
        String[] opts = options(opened);
        if (option < 0 || option >= opts.length) return false;
        boolean accepted = drafts[opened].chooseDraft(opts[option]);
        if (accepted) cancel();
        return accepted;
    }
    public boolean toggle(int index) {
        if (!available || !directToggle(index)) return false;
        String value = drafts[index].hasDraft() ? drafts[index].draft() : current[index];
        // First explicit tap selects 1 if current UNKNOWN. Never display an
        // inferred effective value: the draft is only local and not ACKed.
        if (durableCheck(index)||index==NAV_DEMO) return drafts[index].chooseDraft(checked(index, value) ? "off" : "on");
        String on = "TRISTATE".equals(MibrSettingsCatalog.UI_KINDS[index]) ? "yes" : "1";
        String off = "TRISTATE".equals(MibrSettingsCatalog.UI_KINDS[index]) ? "no" : "0";
        return drafts[index].chooseDraft(checked(index, value) ? off : on);
    }
    public int opened() { return opened; }
    public int operationToken() { return operation; }
    public void cancelIfOperation(int token) { if(token==operation)cancel(); }
    public void cancel() { opened = -1; operation++; }
    public void detach() { available = false; cancel(); for (int i=0;i<drafts.length;i++) drafts[i].discard(); }

    /** Bounded native scrolling, never a fixed two-choice slice. */
    public static final class Bounds {
        public final int x, y, width, height, rowHeight;
        public final boolean scroll;
        public Bounds(int hostWidth, int hostHeight, int anchorY, int count, int requestedRowHeight) {
            if (hostWidth < 360 || hostHeight < 280 || count < 1 || count > 128)
                throw new IllegalArgumentException("popup bounds");
            int margin = 12;
            x = margin; width = hostWidth - 2 * margin;
            rowHeight = Math.max(64, requestedRowHeight);
            int availableHeight = hostHeight - 2 * margin;
            height = Math.min(availableHeight, count * rowHeight + 24);
            y = Math.max(margin, Math.min(anchorY, hostHeight - margin - height));
            scroll = count * rowHeight > height - 24;
        }
    }
}
