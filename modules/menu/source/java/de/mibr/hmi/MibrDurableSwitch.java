package de.mibr.hmi;

import java.io.File;
import java.io.FileInputStream;

/**
 * A MIBR-owned on/off switch or short value list. The broker owns the only durable file (&lt;verb&gt;_SET, same CAS + atomic
 * scheme as the menu language); the menu row shows the broker readback. Other modules read the same file
 * directly (read only), so a switch works from boot on, also before the menu was ever opened. A missing
 * or damaged file means the default. A new switch is one constant here, one row in the broker's mibr_switch_defs
 * and its menu row.
 */
final class MibrDurableSwitch {
    private static final String[] ON_OFF={"off","on"};
    /* navigation and safe-area switches live in the shared view profile
     * (MIBR_NAV_VIEW_PROFILES/3, broker = only writer, same file as the HTML configurator). */
    static final int PK_NONE=0,PK_PLAIN=1,PK_BOOL=2,PK_BOTTOM=3,PK_RECT=4;
    static String profileFile="/mnt/app/root/mibr/config/cockpit/view-profiles.conf";
    /** "CarPlay-Navigation": route guidance of the iPhone in the cockpit. */
    static final MibrDurableSwitch CARPLAY_NAV=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/navigation/carplay-nav.conf","MIBR_CARPLAY_NAV/1","CARPLAY_NAV","carplay_nav",ON_OFF,"off");
    /** CarPlay calls in the cockpit phone tab (MibrCockpitCalls). Default on; it only acts while the RAM call file exists. */
    static final MibrDurableSwitch CARPLAY_CALLS=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/carplay-calls-cockpit.conf","MIBR_CARPLAY_CALLS/1","CARPLAY_CALLS","carplay_calls_cockpit",ON_OFF,"on");
    /** CarPlay title, artist and cover in the cockpit media tab (MibrCockpitNowPlaying). Default on; it only acts while the RAM
     *  now-playing file exists. */
    static final MibrDurableSwitch CARPLAY_COVER_COCKPIT=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/carplay-cover-cockpit.conf","MIBR_CARPLAY_COVER/1","CARPLAY_COVER","carplay_cover_cockpit",ON_OFF,"on");
    /** Which phone the cockpit shows while CarPlay is connected (MibrNativePhone): the car's own phone or the CarPlay one.
     *  Values vehicle (default) or carplay; broker verb COCKPIT_PHONE_*, the file is read-only for MibrNativePhone. */
    static final MibrDurableSwitch COCKPIT_PHONE_MODE=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/cockpit-phone.conf","MIBR_COCKPIT_PHONE/1","COCKPIT_PHONE","cockpit_phone_mode",
        new String[]{"vehicle","carplay"},"vehicle");
    /** "Diagnostic logs on SD card"; the cockpit supervisor script reads the same file. */
    static final MibrDurableSwitch SD_LOG=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/sd-log.conf","MIBR_SD_LOG/1","SD_LOG","sd_log",ON_OFF,"off");
    /** The line above the cockpit map: distance and target, street only, or nothing. */
    static final MibrDurableSwitch NAV_TEXT=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/navigation/nav-line.conf","MIBR_NAV_LINE/1","NAV_LINE","nav_line",
        new String[]{"dist","street","off"},"dist","global.legacyLine",PK_PLAIN);
    /** The CarPlay map: follow the car, always light, always dark. */
    static final MibrDurableSwitch NAV_NIGHT=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/navigation/nav-night.conf","MIBR_NAV_NIGHT/1","NAV_NIGHT","nav_night",
        new String[]{"auto","light","dark"},"auto");
    /** Where the arrows come from; "phone" also works while the stock map is in the cockpit. */
    static final MibrDurableSwitch NAV_SOURCE=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/navigation/nav-source.conf","MIBR_NAV_SOURCE/1","NAV_SOURCE","nav_source",
        new String[]{"auto","stock","phone"},"auto","global.source",PK_PLAIN);
    /** Side panel arrow, the small symbol in the lane strip at the top, or both. */
    static final MibrDurableSwitch NAV_DISPLAY=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/navigation/nav-display.conf","MIBR_NAV_DISPLAY/1","NAV_DISPLAY","nav_display",
        new String[]{"side","top","both"},"side","global.legacyDisplay",PK_PLAIN);
    /** Arrival time or remaining travel time at the bottom. */
    static final MibrDurableSwitch NAV_BOTTOM=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/navigation/nav-bottom.conf","MIBR_NAV_BOTTOM/1","NAV_BOTTOM","nav_bottom",
        new String[]{"eta","rtt"},"eta","global.bottom",PK_BOTTOM);
    /** Side streets drawn into the arrow. */
    static final MibrDurableSwitch NAV_SIDE=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/navigation/nav-side.conf","MIBR_NAV_SIDE/1","NAV_SIDE","nav_side",ON_OFF,"on","global.sideStreets",PK_BOOL);
    /** Real lane guidance from the phone. */
    static final MibrDurableSwitch NAV_LANES=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/navigation/nav-lanes.conf","MIBR_NAV_LANES/1","NAV_LANES","nav_lanes",ON_OFF,"on","global.legacyLanes",PK_BOOL);
    /** Safe areas as "x,y,w,h"; GEN2 reads the same files when CarPlay connects. */
    static final MibrDurableSwitch SAFE_VOLL=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/cockpit/safe-voll.conf","MIBR_SAFE_VOLL/1","SAFE_VOLL","safe_voll",null,"0,58,1010,248","view.full.safeArea",PK_RECT);
    static final MibrDurableSwitch SAFE_WIDE=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/cockpit/safe-wide.conf","MIBR_SAFE_WIDE/1","SAFE_WIDE","safe_wide",null,"200,58,590,248","view.wide.safeArea",PK_RECT);
    static final MibrDurableSwitch SAFE_CENTER=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/cockpit/safe-center.conf","MIBR_SAFE_CENTER/1","SAFE_CENTER","safe_center",null,"370,58,256,248","view.center.safeArea",PK_RECT);
    /** "Permanent" of the expert mode; "until restart" lives in MibrExpert. */
    static final MibrDurableSwitch EXPERT_MODE=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/expert-mode.conf","MIBR_EXPERT_MODE/1","EXPERT_MODE","expert_mode",ON_OFF,"off");
    /** Optional wireless CarPlay module: the choice of the user. The module reads this file at boot (mibr-wireless.ksh boot)
     *  and applies it; "on" takes effect with the next unit restart. */
    static final MibrDurableSwitch WIRELESS=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless.conf","MIBR_WIRELESS/1","WIRELESS","wireless",ON_OFF,"off");
    /** Options of the wireless menu page. mibr-wireless.ksh renders them into the policy file of the native receiver
     *  (policy.conf below /mnt/persist/mibr/wireless) when it starts; they take effect at the next start of the module. */
    static final MibrDurableSwitch WIRELESS_USB=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-usb.conf","MIBR_WIRELESS_USB/1","WIRELESS_USB","wireless_usb",ON_OFF,"on");
    static final MibrDurableSwitch WIRELESS_AUTO=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-auto.conf","MIBR_WIRELESS_AUTO/1","WIRELESS_AUTO","wireless_auto",ON_OFF,"on");
    static final MibrDurableSwitch WIRELESS_KEYS=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-keys.conf","MIBR_WIRELESS_KEYS/1","WIRELESS_KEYS","wireless_keys",ON_OFF,"on");
    static final MibrDurableSwitch WIRELESS_PADMODE=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-padmode.conf","MIBR_WIRELESS_PADMODE/1","WIRELESS_PADMODE","wireless_padmode",
        new String[]{"cursor","dpad"},"cursor");
    static final MibrDurableSwitch WIRELESS_SPEED=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-speed.conf","MIBR_WIRELESS_SPEED/1","WIRELESS_SPEED","wireless_speed",
        new String[]{"veryslow","slow","normal","fast"},"normal");
    static final MibrDurableSwitch WIRELESS_INTERNET=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-internet.conf","MIBR_WIRELESS_INTERNET/1","WIRELESS_INTERNET","wireless_internet",ON_OFF,"off");
    static final MibrDurableSwitch WIRELESS_DEBUG=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-debug.conf","MIBR_WIRELESS_DEBUG/1","WIRELESS_DEBUG","wireless_debug",
        new String[]{"off","normal","intense"},"off");
    /** Wireless options of the CarPlay page: hotspot follows the client channel, frame-rate ceiling, cockpit AltScreen, rotary zoom.
     *  mibr-wireless.ksh reads the same files; they take effect at the next start of the module / phone connection. */
    static final MibrDurableSwitch WIRELESS_FOLLOW=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-follow.conf","MIBR_WIRELESS_FOLLOW/1","WIRELESS_FOLLOW","wireless_follow",ON_OFF,"on");
    static final MibrDurableSwitch WIRELESS_FPS=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-fps.conf","MIBR_WIRELESS_FPS/1","WIRELESS_FPS","wireless_fps",
        new String[]{"30","60"},"30");
    static final MibrDurableSwitch WIRELESS_ALTSCREEN=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-altscreen.conf","MIBR_WIRELESS_ALTSCREEN/1","WIRELESS_ALTSCREEN","wireless_altscreen",ON_OFF,"off");
    static final MibrDurableSwitch WIRELESS_ZOOM=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-zoom.conf","MIBR_WIRELESS_ZOOM/1","WIRELESS_ZOOM","wireless_zoom",ON_OFF,"off");
    /** r17: in-car telemetry service (mibmqtt on the SD card); the broker runs mibr-telemetry.ksh after a change. */
    static final MibrDurableSwitch TELEMETRY=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/telemetry.conf","MIBR_TELEMETRY/1","TELEMETRY","telemetry_enabled",ON_OFF,"off");
    /** r17 Netzwerk page: SSH forwarding over the tailnet of the telemetry service (mibmqtt reads the file at start). */
    static final MibrDurableSwitch TELEMETRY_SSH=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/telemetry-ssh.conf","MIBR_TELEMETRY_SSH/1","TELEMETRY_SSH","telemetry_ssh",ON_OFF,"off");
    /** r17 Netzwerk page: connection of the telemetry service only (LTE first with WLAN as backup, ...). */
    static final MibrDurableSwitch TELEMETRY_UPLINK=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/telemetry-uplink.conf","MIBR_TELEMETRY_UPLINK/1","TELEMETRY_UPLINK","telemetry_uplink",
        new String[]{"lte_first","wlan_first","lte_only","wlan_only","system"},"lte_first");
    /** "Vehicle data to iPhone": the broker also mirrors the value into vehicle/vdata.mode and vehicle/vstatus.mode
     *  (on = send, off = off), the files the native vehicle-data hook and the Java sources read. Default on. */
    static final MibrDurableSwitch VEHICLE_DATA=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/vehicle-data.conf","MIBR_VEHICLE_DATA/1","VEHICLE_DATA","vehicle_data",ON_OFF,"on");
    /** beta4 optional Google Earth module: on = the broker keeps the file state/google_earth_enabled (mirror of this switch), off = it is
     *  removed. The row only exists while MIBR-GoogleEarthGate.jar is installed (MibrMenuFunctions.available). Default off. */
    static final MibrDurableSwitch GOOGLE_EARTH=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/google-earth.conf","MIBR_GOOGLE_EARTH/1","GOOGLE_EARTH","google_earth_enabled",ON_OFF,"off");
    /** beta5 Netzwerk page: plan the HA departure time into timer 1 of the factory aux heater (needs the telemetry service). */
    static final MibrDurableSwitch AUXHEATER_PLAN=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/auxheater-plan.conf","MIBR_AUXHEATER_PLAN/1","AUXHEATER_PLAN","auxheater_plan",ON_OFF,"off");
    /** Netzwerk page: "Internet über LTE für Navi/Earth" (mibr-wireless.ksh option lteopen, pf anchor mibr_uplink, RAM only). Default on. */
    static final MibrDurableSwitch WIRELESS_LTEOPEN=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-lteopen.conf","MIBR_WIRELESS_LTEOPEN/1","WIRELESS_LTEOPEN","wireless_lteopen",ON_OFF,"on");
    /** CarPlay UpMix level (off, normal, intense); the audio hook in dio_manager reads the same file, read only. */
    static final MibrDurableSwitch AUDIO_UPMIX=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/audio-upmix.conf","MIBR_AUDIO_UPMIX/1","AUDIO_UPMIX","audio_upmix",
        new String[]{"off","normal","intense"},"off");
    /** Netzwerk page: HERE live traffic into the navigation (mibmqtt polls this file). Default on; the service does nothing without a HERE key. */
    static final MibrDurableSwitch TELEMETRY_TRAFFIC=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/telemetry-traffic.conf","MIBR_TELEMETRY_TRAFFIC/1","TELEMETRY_TRAFFIC","telemetry_traffic",ON_OFF,"on");
    /** Netzwerk page: traffic flow (TFP) next to the traffic events (mibmqtt polls this file). Default on. */
    static final MibrDurableSwitch TELEMETRY_TRAFFIC_TFP=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/telemetry-traffic-tfp.conf","MIBR_TELEMETRY_TRAFFIC_TFP/1","TELEMETRY_TRAFFIC_TFP","telemetry_traffic_tfp",ON_OFF,"on");
    /** Erweitert: fuel prices in the navigation gas station search (Gate JAR v2d reads this file). Default off; only effective with the optional gate JAR. */
    static final MibrDurableSwitch NAV_FUELPRICES=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/nav-fuelprices.conf","MIBR_NAV_FUELPRICES/1","NAV_FUELPRICES","nav_fuelprices",ON_OFF,"off");
    /** Erweitert: Street View gate (Gate JAR v2d reads this file). Default off; only effective with the optional gate JAR and the Google Earth map. */
    static final MibrDurableSwitch GOOGLE_STREETVIEW=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/google-streetview.conf","MIBR_STREETVIEW/1","GOOGLE_STREETVIEW","google_streetview",ON_OFF,"off");
    /** Netzwerk page: "WLAN parallel zur SIM" (mibr-wireless.ksh option wlansim, pf anchor mibr_wlan, RAM only). Default off. */
    static final MibrDurableSwitch WIRELESS_WLANSIM=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/wireless-wlansim.conf","MIBR_WIRELESS_WLANSIM/1","WIRELESS_WLANSIM","wireless_wlansim",ON_OFF,"off");
    /** Connect module (beta9): navigation quick buttons; the Gate reads the file (line 1 magic, value=...). */
    static final MibrDurableSwitch NAVI_QUICK=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/navi-quickbuttons.conf","MIBR_NAVI_QUICKBUTTONS/1","NAVI_QUICK","navi_quick",
        new String[]{"off","traffic","streetview","both"},"off");
    /** beta10 popup filter (Skoda MU1440): read directly by MibrPopupGate in the OEM overrides; values show|hide, internet ask|allow|deny; default = stock. */
    private static final String[] SHOW_HIDE={"show","hide"};
    static final MibrDurableSwitch POPUP_INTERNET=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/popup-internet.conf","MIBR_POPUP_INTERNET/1","POPUP_INTERNET","popup_internet",
        new String[]{"ask","allow","deny"},"ask");
    static final MibrDurableSwitch POPUP_SIM_INSERTED=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/popup-sim-inserted.conf","MIBR_POPUP_SIM_INSERTED/1","POPUP_SIM_INSERTED","popup_sim_inserted",
        SHOW_HIDE,"show");
    static final MibrDurableSwitch POPUP_SIM_DATAONLY=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/popup-sim-dataonly.conf","MIBR_POPUP_SIM_DATAONLY/1","POPUP_SIM_DATAONLY","popup_sim_dataonly",
        SHOW_HIDE,"show");
    static final MibrDurableSwitch POPUP_SIM_SAP=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/popup-sim-sap.conf","MIBR_POPUP_SIM_SAP/1","POPUP_SIM_SAP","popup_sim_sap",
        SHOW_HIDE,"show");
    static final MibrDurableSwitch POPUP_CARPLAY_MEDIA=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/popup-carplay-media.conf","MIBR_POPUP_CARPLAY_MEDIA/1","POPUP_CARPLAY_MEDIA","popup_carplay_media",
        SHOW_HIDE,"show");
    static final MibrDurableSwitch POPUP_BT_AUDIO_QUALITY=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/popup-bt-audio-quality.conf","MIBR_POPUP_BT_AUDIO_QUALITY/1","POPUP_BT_AUDIO_QUALITY","popup_bt_audio_quality",
        SHOW_HIDE,"show");
    /** beta10.2 LIVE TEST ONLY: keep the SIM mode when CarPlay / Android Auto connects (read by MibrPopupGate.keepSimMode in the TargetASLPhoneSetter override); stock (default) | keep. */
    static final MibrDurableSwitch SIM_MODE_ON_CARPLAY=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/sim-mode-on-carplay.conf","MIBR_SIM_MODE_ON_CARPLAY/1","SIM_MODE_ON_CARPLAY","sim_mode_on_carplay",
        new String[]{"stock","keep"},"stock");
    /** beta10.3 arrow jump (MibrCarArrowGate): right arrow on the factory sport stopwatch opens Fahrzeugwerte. Default on. */
    static final MibrDurableSwitch VEHICLE_ARROW_JUMP=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/vehicle-arrow-jump.conf","MIBR_VEHICLE_ARROW_JUMP/1","VEHICLE_ARROW_JUMP","vehicle_arrow_jump",ON_OFF,"on");
    /** beta10.4 compact vehicle values (MibrGaugeBoard): round gauges and tiles on the Fahrzeugwerte page; off = text list. Default on. */
    static final MibrDurableSwitch VEHICLE_VALUES_COMPACT=new MibrDurableSwitch(
        "/mnt/app/root/mibr/config/features/vehicle-values-compact.conf","MIBR_VEHICLE_VALUES_COMPACT/1","VEHICLE_VALUES_COMPACT","vehicle_values_compact",ON_OFF,"on");
    static final MibrDurableSwitch[] ALL={CARPLAY_NAV,SD_LOG,NAV_TEXT,NAV_NIGHT,NAV_SOURCE,NAV_DISPLAY,NAV_BOTTOM,NAV_SIDE,NAV_LANES,
        SAFE_VOLL,SAFE_WIDE,SAFE_CENTER,EXPERT_MODE,WIRELESS,
        WIRELESS_USB,WIRELESS_AUTO,WIRELESS_KEYS,WIRELESS_PADMODE,WIRELESS_SPEED,WIRELESS_INTERNET,WIRELESS_DEBUG,
        WIRELESS_FOLLOW,WIRELESS_FPS,WIRELESS_ALTSCREEN,WIRELESS_ZOOM,CARPLAY_CALLS,CARPLAY_COVER_COCKPIT,
        TELEMETRY,TELEMETRY_SSH,TELEMETRY_UPLINK,VEHICLE_DATA,GOOGLE_EARTH,AUXHEATER_PLAN,WIRELESS_LTEOPEN,AUDIO_UPMIX,COCKPIT_PHONE_MODE,TELEMETRY_TRAFFIC,TELEMETRY_TRAFFIC_TFP,NAV_FUELPRICES,GOOGLE_STREETVIEW,NAVI_QUICK,POPUP_INTERNET,POPUP_SIM_INSERTED,POPUP_SIM_DATAONLY,POPUP_SIM_SAP,POPUP_CARPLAY_MEDIA,POPUP_BT_AUDIO_QUALITY,SIM_MODE_ON_CARPLAY,WIRELESS_WLANSIM,VEHICLE_ARROW_JUMP,VEHICLE_VALUES_COMPACT};

    final String file,verb,capability;
    private final String magic;
    final String[] values;
    private final String compiledDefault;
    private String defaultValue;
    private String value,revision;
    private boolean writer;
    private String message;
    private long fileStamp=-1L,fileLength=-1L;
    private String fileValue;
    /* Session state of the menu's broker connection. */
    boolean available,asked,setInFlight;
    /** r15 safe areas only: the newest live-edit wish not yet confirmed by the broker (MibrSafeArea), else null. */
    String wanted;
    /** Time of the newest wish (ms); the durable SET waits until the value was idle for MibrSafeArea.IDLE_MS. */
    long wantedAt;
    /** r15f: one STALE_REVISION was answered by a re-read; the next stale SET gives the wish up. */
    boolean staleRetry;
    /** r15f: re-send the newest wish once the running GET has read the current revision. */
    boolean resendAfterRead;

    final String profileKey;
    final int profileKind;
    MibrDurableSwitch(String file,String magic,String verb,String capability,String[] values,String defaultValue){
        this(file,magic,verb,capability,values,defaultValue,null,PK_NONE);
    }
    MibrDurableSwitch(String file,String magic,String verb,String capability,String[] values,String defaultValue,
                      String profileKey,int profileKind){
        this.profileKey=profileKey;this.profileKind=profileKind;
        this.file=file;this.magic=magic+"\nrevision=";this.verb=verb;this.capability=capability;
        this.values=values;compiledDefault=defaultValue;this.defaultValue=defaultValue;value=defaultValue;fileValue=defaultValue;
    }

    /** The platform default if the file has a valid one, else the compiled one. */
    final synchronized String defaultValue(){
        String platform=MibrPlatformDefaults.get(capability);
        defaultValue=valid(platform)?platform:compiledDefault;
        return defaultValue;
    }
    boolean valid(String v){
        if(values==null)return MibrSafeArea.parse(v)!=null;
        for(int i=0;i<values.length;i++)if(values[i].equals(v))return true;
        return false;
    }
    synchronized String value(){return value;}
    /**
     * r15f: profile-backed switches (view-profiles.conf) share ONE CAS revision (broker unit.revision). A verified SET of
     * any of them moves it for all; the others keep their value and take the new revision (never invent one).
     */
    synchronized void adoptRevision(String rev){
        if(profileKey!=null&&revision!=null&&rev!=null&&canonicalRevision(rev,0,rev.length()))revision=rev;
    }
    static void sharedRevision(MibrDurableSwitch writer,String rev){
        if(writer==null||writer.profileKey==null)return;
        for(int i=0;i<ALL.length;i++)if(ALL[i]!=writer)ALL[i].adoptRevision(rev);
    }
    synchronized String revision(){return revision;}
    synchronized boolean writable(){return writer&&revision!=null;}
    synchronized String message(){return MibrI18n.localize(message);}
    synchronized void loading(){writer=false;revision=null;message=null;}
    synchronized void failed(String why){writer=false;revision=null;message=why;}
    synchronized void saving(){writer=false;message=MibrI18n.pick("Speichern...","Saving...");}
    synchronized void readback(String v,String rev,boolean canWrite){readback(v,rev,canWrite,"VERIFIED");}
    /** stored = the broker's DEFAULT/VERIFIED; DEFAULT means the switch file is missing: then the effective state wins (see fileMissingValue). */
    synchronized void readback(String v,String rev,boolean canWrite,String stored){
        if(!valid(v)||rev==null||rev.length()==0)throw new IllegalArgumentException(verb+"_READBACK_INVALID");
        if(!canonicalRevision(rev,0,rev.length()))throw new IllegalArgumentException(verb+"_REVISION_INVALID");
        if("DEFAULT".equals(stored)){String eff=fileMissingValue();if(eff!=null)v=eff;}
        value=v;revision=rev;writer=canWrite;message=null;
        fileStamp=-1L; // readers of the file look again at once
    }

    /** Durable value as the broker wrote it; re-read only when the file changed. */
    synchronized String persistedValue(){
        if(profileKey==null&&!new File(file).exists()){String eff=fileMissingValue();if(eff!=null)return eff;}
        if(profileKey!=null){
            String body=MibrViewProfile.body(profileFile);
            if(body!=null){
                String v=MibrViewProfile.decode(body,profileKey,profileKind);
                return v!=null&&valid(v)?v:defaultValue();
            }
            /* no valid profile yet: the legacy file is the migration source */
        }
        return legacyPersistedValue();
    }
    private String legacyPersistedValue(){
        File f=new File(file);
        long stamp=f.lastModified(),length=f.length();
        /* Racy timestamp: a file changed within the last 2 s may change again with the same mtime and size. */
        long age=System.currentTimeMillis()-stamp;
        /* Only a recent past mtime is racy; a unit clock behind the file time keeps the old cache rule. */
        boolean racy=stamp!=0L&&age>=0L&&age<2000L;
        if(!racy&&stamp==fileStamp&&length==fileLength)return fileValue;
        /* A value read while the mtime was racy is never trusted later: the same tick may hold a newer write. */
        fileStamp=racy?-1L:stamp;fileLength=length;fileValue=defaultValue();
        if(stamp==0L||length<=0L||length>=96L)return fileValue;
        FileInputStream in=null;
        try{
            byte[] b=new byte[(int)length];
            in=new FileInputStream(f);
            int n=0,k;
            while(n<b.length&&(k=in.read(b,n,b.length-n))>0)n+=k;
            if(n!=b.length)return fileValue;
            fileValue=parseValue(new String(b,0,n,"US-ASCII"));
        }catch(Throwable t){
            fileValue=defaultValue;
        }finally{
            if(in!=null)try{in.close();}catch(Throwable ignored){}
        }
        return fileValue;
    }
    /** Presence file that is the real gate of Google Earth (the broker mirrors the switch into it); host tests reassign. */
    static String earthPresence="/mnt/app/root/mibr/state/google_earth_enabled";
    /** Config of the telemetry service on the SD card; its ssh_forward.enabled is in force while telemetry-ssh.conf is missing. */
    static String telemetryJson="/fs/sda0/mib-telemetry/telemetry.json";
    /**
     * Value that is really in force while this switch's own file is missing, or null when the default is the truth. Display only,
     * nothing is written: Google Earth = the presence file the gate reads; SSH via tailnet = ssh_forward.enabled of telemetry.json.
     */
    String fileMissingValue(){
        try{
            if(this==GOOGLE_EARTH)return new File(earthPresence).exists()?"on":null;
            if(this==TELEMETRY_SSH)return sshFromJson(readSmall(telemetryJson));
        }catch(Throwable t){}
        return null;
    }
    /** "on"/"off" from the ssh_forward block ("enabled": true|false) of a telemetry.json text, else null (not stated or unreadable). */
    static String sshFromJson(String text){
        if(text==null)return null;
        int at=text.indexOf("\"ssh_forward\"");
        if(at<0)return null;
        int en=text.indexOf("\"enabled\"",at);
        int close=text.indexOf('}',at);
        if(en<0||close>=0&&en>close)return null;
        int c=text.indexOf(':',en);
        if(c<0)return null;
        int i=c+1;
        while(i<text.length()&&(text.charAt(i)==' '||text.charAt(i)=='\t'||text.charAt(i)=='\r'||text.charAt(i)=='\n'))i++;
        if(text.startsWith("true",i))return "on";
        if(text.startsWith("false",i))return "off";
        return null;
    }
    private static String readSmall(String path){
        FileInputStream in=null;
        try{
            File f=new File(path);
            long len=f.length();
            if(!f.isFile()||len<=0L||len>65536L)return null;
            byte[] b=new byte[(int)len];
            in=new FileInputStream(f);
            int n=0,k;
            while(n<b.length&&(k=in.read(b,n,b.length-n))>0)n+=k;
            return new String(b,0,n,"UTF-8");
        }catch(Throwable t){
            return null;
        }finally{
            if(in!=null)try{in.close();}catch(Throwable ignored){}
        }
    }
    boolean persistedOn(){return "on".equals(persistedValue());}

    /** Exact canonical file only: "&lt;magic&gt;\nrevision=N\nvalue=X\n"; anything else is the default. */
    String parseValue(String text){
        if(text==null||!text.startsWith(magic))return defaultValue;
        int end=text.indexOf('\n',magic.length());
        if(end<=magic.length())return defaultValue;
        if(!canonicalRevision(text,magic.length(),end))return defaultValue;
        String rest=text.substring(end+1);
        if(!rest.startsWith("value=")||!rest.endsWith("\n"))return defaultValue;
        String v=rest.substring(6,rest.length()-1);
        return valid(v)?v:defaultValue;
    }
    /** Same rule as decimal() in mibr_durable_switch.c: non-empty, digits only, no leading zero except "0", at most UINT64_MAX. */
    static boolean canonicalRevision(String s,int from,int to){
        if(s==null||from<0||to>s.length()||to<=from)return false;
        int n=to-from;
        if(n>1&&s.charAt(from)=='0')return false;
        if(n>20)return false;
        for(int i=from;i<to;i++)if(s.charAt(i)<'0'||s.charAt(i)>'9')return false;
        if(n<20)return true;
        return s.substring(from,to).compareTo("18446744073709551615")<=0;
    }
    boolean parseOn(String text){return "on".equals(parseValue(text));}
}
