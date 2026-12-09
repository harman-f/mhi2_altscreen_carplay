package de.mibr.hmi;

/**
 * Native choice-page data model. OFFLINE DRAFT ONLY.
 * Does not speak to a broker, apply a runtime effect or save any file.
 * All canonical enum options derive from MibrSettingsCatalog generated from
 * the one Classic111 settings registry. Candidate URL/version presentation
 * values are intentionally not claimed validated until the live core accepts.
 */
public final class MibrDraftChoiceModel {
    private final int index;
    private String draft;

    public MibrDraftChoiceModel(int index) {
        if (index < 0 || index >= MibrPopupEditorModel.VIRTUAL_END)
            throw new IllegalArgumentException("index");
        this.index = index;
    }

    private static String[] fromSeparated(String input) {
        if (input == null || input.length() == 0) return new String[0];
        java.util.StringTokenizer t = new java.util.StringTokenizer(input, "|");
        String[] out = new String[t.countTokens()];
        for (int i = 0; i < out.length; i++) out[i] = t.nextToken();
        return out;
    }

    public String[] options() {
        if (index == MibrPopupEditorModel.ENGINE) return MibrEngineState.VALUES;
        if (index == MibrPopupEditorModel.MENU_LANGUAGE) return new String[]{"AUTO","de","en"};
        if (index == MibrPopupEditorModel.CALIB_IMAGE) return MibrCalibration.IDS;
        if (index == MibrPopupEditorModel.NAV_DEMO) return new String[]{"off","on"};
        if (MibrTrafficOptions.slot(index) >= 0) return MibrTrafficOptions.options(index);
        if (MibrPopupEditorModel.isSafe(index)) return MibrPopupEditorModel.safeField(index) == MibrSafeArea.RESET_FIELD ? MibrSafeArea.RESET_OPTIONS : MibrSafeArea.OPTIONS;
        if (index == MibrPopupEditorModel.EXPERT_MODE) return new String[]{"off","session","on"};
        if (MibrPopupEditorModel.durable(index) != null) return MibrPopupEditorModel.durable(index).values;
        if (MibrPopupEditorModel.isScaling(index)) return MibrMenuDefinition.VIRTUAL_CONTROL_OPTIONS[0][MibrScalingState.slot(index)];
        if (index > MibrPopupEditorModel.ENGINE && index < MibrPopupEditorModel.SCALE_MAIN) return MibrViewState.options(index - MibrPopupEditorModel.VIEW_FOLLOW);
        String kind = MibrSettingsCatalog.UI_KINDS[index];
        String key = MibrSettingsCatalog.KEYS[index];
        if ("STATUS".equals(kind)) return new String[0];
        if ("CHOICE_PENDING_CANONICAL_VALIDATOR".equals(kind)) {
            if ("navigation.url".equals(key))
                return new String[] {
                    "maps:/car/instrumentcluster",
                    "maps:/car/instrumentcluster/map",
                    "maps:/car/instrumentcluster/instructioncard"
                };
            if ("sourceVersion".equals(key))
                return new String[] { "950.7.1", "1005.8.1" };
            // For a multi-URL set, current schema has no per-choice allowlist.
            return new String[0];
        }
        if ("TOGGLE".equals(kind)) return new String[] { "0", "1" };
        if ("CHOICE".equals(kind) || "TRISTATE".equals(kind)) {
            // Three-view line: dropdown order Center, Voll, Wide = wire index 2, 1, 0.
            if ("viewarea.selected".equals(key)) return new String[] { "2", "1", "0" };
            String[] enumerated = fromSeparated(MibrSettingsCatalog.CHOICES[index]);
            if (enumerated.length > 0) return enumerated;
            // Registry constrains these to index 0..1; they are NOT booleans.
            if ("viewarea.selected".equals(key) || "viewareas.initial".equals(key) ||
                key.endsWith(".adjacent")) return new String[] { "0", "1" };
        }
        return new String[0];
    }

    public boolean isChoiceValidationProven() {
        if (MibrPopupEditorModel.isVirtual(index)) return true;
        // This flag is only about LOCAL canonical enum membership, never
        // backend availability or actual application of a selected value.
        String kind = MibrSettingsCatalog.UI_KINDS[index];
        return "CHOICE".equals(kind) || "TOGGLE".equals(kind) || "TRISTATE".equals(kind);
    }

    public String labelFor(String value) {
        if(index>=0&&index<MibrSettingsCatalog.KEYS.length&&"maxFPS".equals(MibrSettingsCatalog.KEYS[index])){
            if("30".equals(value))return MibrI18n.pick("30 FPS · Keyframe alle 20 Frames","30 FPS · keyframe every 20 frames");
            if("60".equals(value))return MibrI18n.pick("60 FPS · Keyframe alle 180 Frames","60 FPS · keyframe every 180 frames");
        }
        if (index == MibrPopupEditorModel.ENGINE) return MibrEngineState.valueLabel(value);
        if (index == MibrPopupEditorModel.MENU_LANGUAGE) {
            if ("AUTO".equals(value)) return MibrI18n.pick("Fahrzeugsprache","Vehicle language");
            if ("de".equals(value)) return "Deutsch";
            if ("en".equals(value)) return "English";
            return MibrI18n.pick("Unbekannt","Unknown");
        }
        if (MibrPopupEditorModel.isSafe(index)) {
            return MibrSafeArea.STANDARD.equals(value) ? MibrI18n.pick("Standard","Default") : value;
        }
        if (index == MibrPopupEditorModel.NAV_SOURCE) {
            if ("stock".equals(value)) return MibrI18n.pick("Original","Original");
            if ("phone".equals(value)) return "iPhone";
            return MibrI18n.pick("Automatisch","Automatic");
        }
        if (index == MibrPopupEditorModel.NAV_DISPLAY) {
            if ("top".equals(value)) return MibrI18n.pick("Nur oben","Top only");
            if ("both".equals(value)) return MibrI18n.pick("Seite und oben","Side and top");
            return MibrI18n.pick("Seite","Side");
        }
        if (index == MibrPopupEditorModel.NAV_BOTTOM) {
            return "rtt".equals(value) ? MibrI18n.pick("Restfahrzeit","Time remaining") : MibrI18n.pick("Ankunftszeit","Arrival time");
        }
        if (index == MibrPopupEditorModel.NAV_TEXT) {
            if ("dist".equals(value)) return MibrI18n.pick("Entfernung und Ziel","Distance and target");
            if ("street".equals(value)) return MibrI18n.pick("Nur Straße","Street only");
            return MibrI18n.pick("Aus","Off");
        }
        if (index == MibrPopupEditorModel.WL_PADMODE) {
            return "dpad".equals(value) ? MibrI18n.pick("Richtungstasten (D-Pad)","Direction keys (D-pad)") : MibrI18n.pick("Cursor","Cursor");
        }
        if (index == MibrPopupEditorModel.WL_SPEED) {
            if ("veryslow".equals(value)) return MibrI18n.pick("Sehr langsam","Very slow");
            if ("slow".equals(value)) return MibrI18n.pick("Langsam","Slow");
            if ("fast".equals(value)) return MibrI18n.pick("Schnell","Fast");
            return MibrI18n.pick("Normal","Normal");
        }
        if (index == MibrPopupEditorModel.WL_FPS) {
            return "60".equals(value) ? MibrI18n.pick("60 FPS (experimentell)","60 FPS (experimental)") : MibrI18n.pick("30 FPS","30 FPS");
        }
        if (index == MibrPopupEditorModel.WL_DEBUG) {
            if ("normal".equals(value)) return MibrI18n.pick("Normal","Normal");
            if ("intense".equals(value)) return MibrI18n.pick("Intensiv","Intense");
            return MibrI18n.pick("Aus","Off");
        }
        if (index == MibrPopupEditorModel.NAV_NIGHT) {
            if ("light".equals(value)) return MibrI18n.pick("Immer hell","Always light");
            if ("dark".equals(value)) return MibrI18n.pick("Immer dunkel","Always dark");
            return MibrI18n.pick("Automatisch","Automatic");
        }
        if (index == MibrPopupEditorModel.AUDIO_UPMIX) {
            if ("normal".equals(value)) return MibrI18n.pick("Normal","Normal");
            if ("intense".equals(value)) return MibrI18n.pick("Intensiv","Intense");
            return MibrI18n.pick("Aus","Off");
        }
        if (index == MibrPopupEditorModel.CONNECT_PIN) return value;   // the PIN itself, never translated
        if (MibrTrafficOptions.slot(index) >= 0) {
            if (index == MibrPopupEditorModel.NET_TR_INTERVAL) return value + MibrI18n.pick(" Min."," min");
            if (index == MibrPopupEditorModel.NET_TR_MB) return value + " MB";
            if (index == MibrPopupEditorModel.NET_TR_FUEL) return "e5".equals(value) ? "E5" : "diesel".equals(value) ? "Diesel" : "E10";
            if (index == MibrPopupEditorModel.NET_TR_SVRADIUS) return value + " m";
            if (index == MibrPopupEditorModel.NET_TR_INCIDENTS) return "0".equals(value) ? MibrI18n.pick("Aus","Off") : "1".equals(value) ? MibrI18n.pick("Jeder Abruf","Every fetch") : MibrI18n.pick("Jeder " + value + ". Abruf","Every " + value + " fetches");
            if (index == MibrPopupEditorModel.NET_TR_PROFILE) return "a".equals(value) ? "a" : "ab".equals(value) ? "ab" : "sec".equals(value) ? MibrI18n.pick("sec (Abschnittsbyte)","sec (section byte)") : "los".equals(value) ? MibrI18n.pick("los (Klasse aus jamFactor)","los (class from jamFactor)") : MibrI18n.pick("b (Standard)","b (default)");
            if (MibrTrafficOptions.slot(index) >= 8) return MibrI18n.t(MibrConnectMenu.valueKey(value));
            return value + MibrI18n.pick(" Anfragen"," requests");
        }
        if (index == MibrPopupEditorModel.CP_PHONE) {
            if ("carplay".equals(value)) return MibrI18n.pick("CarPlay","CarPlay");
            return MibrI18n.pick("Fahrzeug","Vehicle");
        }
        if (index == MibrPopupEditorModel.EXPERT_MODE) {
            if ("session".equals(value)) return MibrI18n.pick("Bis Neustart","Until restart");
            if ("on".equals(value)) return MibrI18n.pick("Dauerhaft","Permanent");
            return MibrI18n.pick("Aus","Off");
        }
        if (index == MibrPopupEditorModel.TELEMETRY_UPLINK) {
            if ("wlan_first".equals(value)) return MibrI18n.pick("WLAN zuerst","WLAN first");
            if ("lte_only".equals(value)) return MibrI18n.pick("Nur LTE","LTE only");
            if ("wlan_only".equals(value)) return MibrI18n.pick("Nur WLAN","WLAN only");
            if ("system".equals(value)) return MibrI18n.pick("Systemstandard","System default");
            return MibrI18n.pick("LTE zuerst","LTE first");
        }
        if (index == MibrPopupEditorModel.CALIB_IMAGE) {
            if ("grid".equals(value)) return MibrI18n.pick("Gitter","Grid");
            if ("black".equals(value)) return MibrI18n.pick("Schwarz","Black");
            if ("white".equals(value)) return MibrI18n.pick("Weiß","White");
            if ("contrast".equals(value)) return MibrI18n.pick("Kontrast","Contrast");
            if ("motion".equals(value)) return MibrI18n.pick("Bewegung","Motion");
            return MibrI18n.pick("Aus","Off");
        }
        if (MibrPopupEditorModel.isScaling(index)) {
            if (index==MibrPopupEditorModel.SCALE_PHYSICAL || index==MibrPopupEditorModel.SCALE_MAIN_PHYSICAL)
                // r15j: legacy presets and the 50..200 % steps (a slider value read on a dropdown profile)
                return MibrScalingState.physicalLabel(index==MibrPopupEditorModel.SCALE_MAIN_PHYSICAL,value);
            if("AUTO".equals(value))return MibrI18n.pick("Automatisch", "Automatic");
            if("70".equals(value)||"85".equals(value)||"100".equals(value)||"125".equals(value)||"150".equals(value))return value+" %";
            return value;
        }
        if (index > MibrPopupEditorModel.ENGINE && index < MibrPopupEditorModel.SCALE_MAIN) return MibrViewState.valueLabel(index - MibrPopupEditorModel.VIEW_FOLLOW, value);
        if (index == MibrPopupEditorModel.NAVI_QUICK) return MibrI18n.t("navi.quick.v." + value);
        if (index == MibrPopupEditorModel.POPUP_INTERNET) return MibrI18n.t("network.popup_internet.v." + value);
        if (index == MibrPopupEditorModel.POPUP_SIM_INSERTED) return MibrI18n.t("network.popup_sim_inserted.v." + value);
        if (index == MibrPopupEditorModel.POPUP_SIM_DATAONLY) return MibrI18n.t("network.popup_sim_dataonly.v." + value);
        if (index == MibrPopupEditorModel.POPUP_SIM_SAP) return MibrI18n.t("network.popup_sim_sap.v." + value);
        if (MibrPopupEditorModel.durableCheck(index)||index==MibrPopupEditorModel.NAV_DEMO) return "on".equals(value) ? MibrI18n.pick("Ein","On") : MibrI18n.pick("Aus","Off");
        if ("user".equals(value) && "TRISTATE".equals(MibrSettingsCatalog.UI_KINDS[index]))
            return MibrI18n.pick("App-Vorgabe", "App default");
        // Display labels only. chooseDraft retains exact canonical URL bytes.
        if ("navigation.url".equals(MibrSettingsCatalog.KEYS[index])) {
            if ("maps:/car/instrumentcluster".equals(value)) return "Cluster";
            if ("maps:/car/instrumentcluster/map".equals(value)) return MibrI18n.pick("Karte", "Map");
            if ("maps:/car/instrumentcluster/instructioncard".equals(value)) return MibrI18n.pick("Manoeverkarte", "Maneuver card");
        }
        // Wire values stay 0/1. 1 = Voll/Full, 0 = Wide (CPVC profile safe areas); Center later. Was: profile/negotiation
        // mapping is proven; until then the neutral index names.
        if ("viewarea.selected".equals(MibrSettingsCatalog.KEYS[index])) {
            if ("0".equals(value)) return MibrI18n.pick("Wide", "Wide");
            if ("1".equals(value)) return MibrI18n.pick("Voll", "Full");
            if ("2".equals(value)) return "Center";
        }
        String key = MibrSettingsCatalog.KEYS[index];
        if ("navigation.surface".equals(key)) {
            if ("base".equals(value)) return MibrI18n.pick("Standard", "Standard");
            if ("map".equals(value)) return MibrI18n.pick("Karte", "Map");
            if ("instructioncard".equals(value)) return MibrI18n.pick("Manöverkarte", "Maneuver card");
        }
        if ("navigation.maneuver".equals(key)) {
            if ("none".equals(value)) return MibrI18n.pick("Keiner", "None");
            if ("left".equals(value)) return MibrI18n.pick("Links", "Left");
            if ("right".equals(value)) return MibrI18n.pick("Rechts", "Right");
            if ("top".equals(value)) return MibrI18n.pick("Oben", "Top");
        }
        if ("carplay.enabled".equals(key)) {
            if ("1".equals(value)) return MibrI18n.pick("Aktiviert", "Enabled");
            if ("0".equals(value)) return MibrI18n.pick("Deaktiviert", "Disabled");
        }
        if ("yes".equals(value)) return MibrI18n.pick("Ja", "Yes");
        if ("no".equals(value)) return MibrI18n.pick("Nein", "No");
        return value;
    }

    public boolean chooseDraft(String proposed) {
        if (proposed == null) return false;
        String[] opts = options();
        for (int i = 0; i < opts.length; i++) {
            if (proposed.equals(opts[i])) {
                draft = proposed;
                return true;
            }
        }
        return false;
    }

    public boolean hasDraft() { return draft != null; }
    public String draft() { return draft; }
    public void discard() { draft = null; }

    /** Explicitly no SET/SAVE/ACTION in this class. */
}
