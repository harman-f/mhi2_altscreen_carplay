# Generated from modules/<module>/menu.registry.json by generate_catalog.py --blocks. Do not edit.
# Option table of mibr-options.lib.sh: every key options.conf may carry and the values it accepts.
MIBR_OPT_MAGIC=MIBR_OPTIONS/1
MIBR_OPT_MAX_BYTES=16384
# mibr_opt_check KEY VALUE: 0 = valid, 1 = invalid value, 2 = unknown key (shell builtins only)
mibr_opt_check(){
    case "$1" in
        version) case "$2" in 1) return 0 ;; esac; return 1 ;;
        export.id) mibr_opt_token "$2"; return $? ;;
        view_config_mode) case "$2" in global|per_view) return 0 ;; esac; return 1 ;;
        carplay_nav) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        menu.language) case "$2" in AUTO|de|en) return 0 ;; esac; return 1 ;;
        expert_mode) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        sd_log) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        telemetry_enabled) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        google_earth_enabled) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        audio_upmix) case "$2" in off|normal|intense) return 0 ;; esac; return 1 ;;
        nav_fuelprices) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        google_streetview) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        telemetry_traffic) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        telemetry_traffic_tfp) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        telemetry_traffic_interval_min) mibr_opt_range "$2" 1 1440; return $? ;;
        telemetry_traffic_daily) mibr_opt_range "$2" 10 500; return $? ;;
        telemetry_traffic_monthly) mibr_opt_range "$2" 100 2500; return $? ;;
        telemetry_traffic_mb) mibr_opt_range "$2" 1 1000; return $? ;;
        telemetry_traffic_tfp_profile) case "$2" in b|a|ab|sec|los) return 0 ;; esac; return 1 ;;
        telemetry_traffic_incidents_every) mibr_opt_range "$2" 0 6; return $? ;;
        telemetry_fuel_type) case "$2" in e10|e5|diesel) return 0 ;; esac; return 1 ;;
        telemetry_streetview_radius_m) mibr_opt_range "$2" 20 500; return $? ;;
        telemetry_fuel_daily) mibr_opt_range "$2" 1 5000; return $? ;;
        connect_pin) mibr_opt_digits "$2" 4 8; return $? ;;
        cockpit_phone_mode) case "$2" in vehicle|carplay) return 0 ;; esac; return 1 ;;
        dev_vnc_enabled) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        dev_vnc_fps) case "$2" in 1|2|5) return 0 ;; esac; return 1 ;;
        dev_vnc_autooff_min) case "$2" in 10|30|60) return 0 ;; esac; return 1 ;;
        dev_vnc_kombi) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        dev_vnc_allow_lte) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        dev_vnc_lte_fps) case "$2" in 1|2|5) return 0 ;; esac; return 1 ;;
        dev_vnc_lte_autooff_min) case "$2" in 10|30|60) return 0 ;; esac; return 1 ;;
        dev_vnc_lte_kombi) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        dev_vnc_input) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        scaling.main.zoomFactor) case "$2" in AUTO|70|85|100|125|150) return 0 ;; esac; return 1 ;;
        scaling.cluster.zoomFactor) case "$2" in AUTO|70|85|100|125|150) return 0 ;; esac; return 1 ;;
        scaling.main.physicalSize) case "$2" in BASE|P20|P30|P50) return 0 ;; esac; return 1 ;;
        scaling.cluster.physicalSize) case "$2" in BASE|P20|P30|P50) return 0 ;; esac; return 1 ;;
        telemetry_connect_server) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        connect_hosts) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        connect_nossl) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        connect_wizard_filter) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        nav_destinations_ha) case "$2" in on|off) return 0 ;; esac; return 1 ;;
        *) return 2 ;;
    esac
}
MIBR_OPT_KEYS="version export.id view_config_mode carplay_nav menu.language expert_mode sd_log telemetry_enabled google_earth_enabled audio_upmix nav_fuelprices google_streetview telemetry_traffic telemetry_traffic_tfp telemetry_traffic_interval_min telemetry_traffic_daily telemetry_traffic_monthly telemetry_traffic_mb telemetry_traffic_tfp_profile telemetry_traffic_incidents_every telemetry_fuel_type telemetry_streetview_radius_m telemetry_fuel_daily connect_pin cockpit_phone_mode dev_vnc_enabled dev_vnc_fps dev_vnc_autooff_min dev_vnc_kombi dev_vnc_allow_lte dev_vnc_lte_fps dev_vnc_lte_autooff_min dev_vnc_lte_kombi dev_vnc_input scaling.main.zoomFactor scaling.cluster.zoomFactor scaling.main.physicalSize scaling.cluster.physicalSize telemetry_connect_server connect_hosts connect_nossl connect_wizard_filter nav_destinations_ha"
