package de.mibr.hmi;

/** Function ID of the menu file -> row of the popup editor model. */
final class MibrMenuFunctions {
    private MibrMenuFunctions(){}
    private static final Object[][] VIRTUAL={
        {"engine.type",new Integer(MibrPopupEditorModel.ENGINE)},
        {"view.follow",new Integer(MibrPopupEditorModel.VIEW_FOLLOW)},
        {"view.now",new Integer(MibrPopupEditorModel.VIEW_POS)},
        {"view.resync",new Integer(MibrPopupEditorModel.VIEW_RS)},
        {"view.area_voll",new Integer(MibrPopupEditorModel.VIEW_MAP0)},
        {"view.area_wide",new Integer(MibrPopupEditorModel.VIEW_MAP1)},
        {"view.area_center",new Integer(MibrPopupEditorModel.VIEW_MAP4)},
        {"view.sport",new Integer(MibrPopupEditorModel.VIEW_SPORT)},
        {"scaling.main.zoomFactor",new Integer(MibrPopupEditorModel.SCALE_MAIN)},
        {"scaling.cluster.zoomFactor",new Integer(MibrPopupEditorModel.SCALE_CLUSTER)},
        {"scaling.cluster.physicalSize",new Integer(MibrPopupEditorModel.SCALE_PHYSICAL)},
        {"scaling.main.physicalSize",new Integer(MibrPopupEditorModel.SCALE_MAIN_PHYSICAL)},
        {"menu.language",new Integer(MibrPopupEditorModel.MENU_LANGUAGE)},
        {"carplay_nav",new Integer(MibrPopupEditorModel.CARPLAY_NAV)},
        {"sd_log",new Integer(MibrPopupEditorModel.SD_LOG)},
        {"wireless",new Integer(MibrPopupEditorModel.WIRELESS)},
        {"wireless.usb",new Integer(MibrPopupEditorModel.WL_USB)},
        {"wireless.auto",new Integer(MibrPopupEditorModel.WL_AUTO)},
        {"wireless.keys",new Integer(MibrPopupEditorModel.WL_KEYS)},
        {"wireless.padmode",new Integer(MibrPopupEditorModel.WL_PADMODE)},
        {"wireless.speed",new Integer(MibrPopupEditorModel.WL_SPEED)},
        {"wireless.internet",new Integer(MibrPopupEditorModel.WL_INTERNET)},
        {"wireless.debug",new Integer(MibrPopupEditorModel.WL_DEBUG)},
        /* CarPlay page: "cp.wireless" mirrors the master switch row (same durable switch), the others are new rows */
        {"cp.wireless",new Integer(MibrPopupEditorModel.WIRELESS)},
        {"cp.follow",new Integer(MibrPopupEditorModel.WL_FOLLOW)},
        {"cp.fps",new Integer(MibrPopupEditorModel.WL_FPS)},
        {"cp.altscreen",new Integer(MibrPopupEditorModel.WL_ALTSCREEN)},
        {"cp.zoom",new Integer(MibrPopupEditorModel.WL_ZOOM)},
        {"cp.calls",new Integer(MibrPopupEditorModel.CP_CALLS)},
        {"cp.cover",new Integer(MibrPopupEditorModel.CP_COVER)},
        {"vehicle_data",new Integer(MibrPopupEditorModel.VEHICLE_DATA)},
        {"vehicle.arrow_jump",new Integer(MibrPopupEditorModel.VEHICLE_ARROW)},
        {"vehicle.values_compact",new Integer(MibrPopupEditorModel.VEHICLE_COMPACT)},
        {"google.earth",new Integer(MibrPopupEditorModel.GOOGLE_EARTH)},
        {"nav_source",new Integer(MibrPopupEditorModel.NAV_SOURCE)},
        {"nav_display",new Integer(MibrPopupEditorModel.NAV_DISPLAY)},
        {"nav_line",new Integer(MibrPopupEditorModel.NAV_TEXT)},
        {"nav_bottom",new Integer(MibrPopupEditorModel.NAV_BOTTOM)},
        {"nav_side",new Integer(MibrPopupEditorModel.NAV_SIDE)},
        {"nav_lanes",new Integer(MibrPopupEditorModel.NAV_LANES)},
        {"nav_night",new Integer(MibrPopupEditorModel.NAV_NIGHT)},
        {"nav_demo",new Integer(MibrPopupEditorModel.NAV_DEMO)},
        {"audio.upmix",new Integer(MibrPopupEditorModel.AUDIO_UPMIX)},
        {"expert.mode",new Integer(MibrPopupEditorModel.EXPERT_MODE)},
        {"telemetry",new Integer(MibrPopupEditorModel.TELEMETRY)},
        {"network.lteopen",new Integer(MibrPopupEditorModel.NET_LTEOPEN)},
        {"network.wlansim",new Integer(MibrPopupEditorModel.NET_WLANSIM)},
        {"telemetry.ssh",new Integer(MibrPopupEditorModel.TELEMETRY_SSH)},
        {"telemetry.uplink",new Integer(MibrPopupEditorModel.TELEMETRY_UPLINK)},
        {"auxheater.plan",new Integer(MibrPopupEditorModel.AUXHEATER_PLAN)},
        {"cp.phone",new Integer(MibrPopupEditorModel.CP_PHONE)},
        {"telemetry.traffic",new Integer(MibrPopupEditorModel.NET_TRAFFIC)},
        {"telemetry.traffic.tfp",new Integer(MibrPopupEditorModel.NET_TRAFFIC_TFP)},
        {"nav.fuelprices",new Integer(MibrPopupEditorModel.NAV_FUELPRICES)},
        {"google.streetview",new Integer(MibrPopupEditorModel.GOOGLE_STREETVIEW)},
        {"traffic.interval",new Integer(MibrPopupEditorModel.NET_TR_INTERVAL)},
        {"traffic.daily",new Integer(MibrPopupEditorModel.NET_TR_DAILY)},
        {"traffic.monthly",new Integer(MibrPopupEditorModel.NET_TR_MONTHLY)},
        {"traffic.mb",new Integer(MibrPopupEditorModel.NET_TR_MB)},
        {"traffic.profile",new Integer(MibrPopupEditorModel.NET_TR_PROFILE)},
        {"fuel.type",new Integer(MibrPopupEditorModel.NET_TR_FUEL)},
        {"streetview.radius",new Integer(MibrPopupEditorModel.NET_TR_SVRADIUS)},
        {"traffic.incidents",new Integer(MibrPopupEditorModel.NET_TR_INCIDENTS)},
        {"calib.image",new Integer(MibrPopupEditorModel.CALIB_IMAGE)},
        {"connect.local_server",new Integer(MibrPopupEditorModel.CONNECT_SERVER)},
        {"connect.hosts_redirect",new Integer(MibrPopupEditorModel.CONNECT_HOSTS)},
        {"connect.nossl",new Integer(MibrPopupEditorModel.CONNECT_NOSSL)},
        {"connect.wizard_filter",new Integer(MibrPopupEditorModel.CONNECT_WIZARD)},
        {"connect.pin",new Integer(MibrPopupEditorModel.CONNECT_PIN)},
        {"nav.destinations_ha",new Integer(MibrPopupEditorModel.NAV_DEST_HA)},
        {"navi.quick",new Integer(MibrPopupEditorModel.NAVI_QUICK)},
        {"network.popup_internet",new Integer(MibrPopupEditorModel.NET_POPUP_INTERNET)},
        {"network.popup_sim_inserted",new Integer(MibrPopupEditorModel.NET_POPUP_SIM_INSERTED)},
        {"network.popup_sim_dataonly",new Integer(MibrPopupEditorModel.NET_POPUP_SIM_DATAONLY)},
        {"network.popup_sim_sap",new Integer(MibrPopupEditorModel.NET_POPUP_SIM_SAP)},
        {"network.popup_carplay_media",new Integer(MibrPopupEditorModel.NET_POPUP_CARPLAY_MEDIA)},
        {"network.popup_bt_audio_quality",new Integer(MibrPopupEditorModel.NET_POPUP_BT_AUDIO)},
        {"network.sim_mode_on_carplay",new Integer(MibrPopupEditorModel.NET_SIM_MODE)},
        /* Connect page mirrors of existing switches (same durable switch / options as the Netzwerk and Erweitert rows) */
        {"traffic.live",new Integer(MibrPopupEditorModel.NET_TRAFFIC)},
        {"fuel.online",new Integer(MibrPopupEditorModel.NAV_FUELPRICES)},
        {"streetview.enabled",new Integer(MibrPopupEditorModel.GOOGLE_STREETVIEW)},
        {"earth.enabled",new Integer(MibrPopupEditorModel.GOOGLE_EARTH)},
    };
    /** The optional Google Earth module: its gate JAR in the HMI jar directory; without it the row does not exist (the path is only reassigned by host tests). */
    static String googleEarthGate="/mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar";
    private static final String[] SAFE={"safe_voll.","safe_wide.","safe_center."};
    private static final String[] SAFE_FIELDS={"x","y","w","h","reset"};

    /** Entries of an optional module exist only while the module is installed and, below its first row, switched on. */
    static boolean available(String id){
        if(MibrConnectMenu.known(id))return MibrConnectMenu.available(id);
        if("google.earth".equals(id))return new java.io.File(googleEarthGate).exists();
        // the two Gate v2d switches only mean something with the gate JAR (it reads their files)
        if("nav.fuelprices".equals(id)||"google.streetview".equals(id))return new java.io.File(googleEarthGate).exists();
        // fuel type and Street View radius only act with the gate JAR (fuel prices / Street View proxy), like their switches
        if("fuel.type".equals(id)||"streetview.radius".equals(id))return new java.io.File(googleEarthGate).exists()&&MibrTrafficOptions.available();
        if(MibrTrafficOptions.isRow(id))return MibrTrafficOptions.available();
        if(MibrTrafficStatus.isRow(id))return MibrTrafficStatus.available(id);
        return MibrWirelessMenu.available(id);
    }

    /** The row, or -1 for an ID without a function in this build. */
    static int key(String id){
        for(int i=0;i<VIRTUAL.length;i++)
            if(id.equals(VIRTUAL[i][0]))return ((Integer)VIRTUAL[i][1]).intValue();
        for(int a=0;a<SAFE.length;a++)for(int f=0;f<SAFE_FIELDS.length;f++)
            if(id.equals(SAFE[a]+SAFE_FIELDS[f]))return MibrPopupEditorModel.SAFE_FIRST+5*a+f;
        for(int i=0;i<MibrSettingsCatalog.KEYS.length;i++)
            if(id.equals(MibrSettingsCatalog.KEYS[i]))return i;
        return -1;
    }
}
