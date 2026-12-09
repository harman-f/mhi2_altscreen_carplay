package de.mibr.hmi;

/** The standard menu: one scrolling list per level. */
public final class MibrCarPlayMenuModelTest implements MibrCarPlayMenuModel.View {
    private int screen;
    private String title;
    private String[] rows;
    private String detail;

    public void show(int screen, String title, String[] rows, String detail) {
        this.screen = screen;
        this.title = title;
        this.rows = rows;
        this.detail = detail;
        // Only the empty diagnostics submenu leaves its single row for the status line.
        for (int i = 0; i < rows.length; i++)
            if (rows[i] == null && !(screen == MibrCarPlayMenuModel.ITEMS && rows.length == 1))
                throw new AssertionError("no blank padding rows");
    }

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }

    private static int index(String key) {
        for (int i = 0; i < MibrSettingsCatalog.KEYS.length; i++)
            if (key.equals(MibrSettingsCatalog.KEYS[i])) return i;
        throw new AssertionError(key);
    }

    private static int visitSetting(MibrCarPlayMenuModel menu, MibrCarPlayMenuModelTest view,
                                    boolean[] visited, int row, int returnScreen) {
        String label = view.rows[row];
        menu.select(row);
        check(view.screen == MibrCarPlayMenuModel.DETAIL, "detail");
        int k = menu.selected();
        String key = MibrSettingsCatalog.KEYS[k];
        check(MibrSettingsCatalog.UI_KINDS[k].length() > 0, "widget kind per key");
        if ("sourceVersion".equals(key))
            check("CHOICE_PENDING_CANONICAL_VALIDATOR".equals(MibrSettingsCatalog.UI_KINDS[k]), "no free text");
        if ("maxFPS".equals(key)) {
            check("CHOICE".equals(MibrSettingsCatalog.UI_KINDS[k]), "fps choice");
            check(MibrSettingsCatalog.CHOICES[k].indexOf("35") < 0, "35 must remain blocked until canonical validator approves");
        }
        if ("navigation.compass".equals(key)) {
            check("TRISTATE".equals(MibrSettingsCatalog.UI_KINDS[k]), "do not erase user wire state");
            check(view.detail.indexOf("yes/no/user") >= 0, "compass tri-state");
        }
        check(view.detail.indexOf(key) >= 0, "key binding");
        check(!visited[k], "duplicate key");
        visited[k] = true;
        menu.back();
        check(view.screen == returnScreen, "detail back returns to its own list");
        return 1;
    }

    /** The menu file the installer ships. */
    private static void useStandardFile() {
        try {
            java.io.File f = java.io.File.createTempFile("mibr-menu", ".conf");
            f.deleteOnExit();
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            java.io.FileInputStream in = new java.io.FileInputStream(System.getProperty("mibr.menu.standard"));
            byte[] b = new byte[16384];
            int n = in.read(b);
            out.write(b, 0, n);
            in.close();
            out.close();
            MibrMenuLayout.storedPath = f.getPath();
        } catch (java.io.IOException e) {
            throw new AssertionError(e.toString());
        }
    }

    private static int rowOf(MibrCarPlayMenuModelTest view, String title) {
        for (int i = 0; i < view.rows.length; i++) if (title.equals(view.rows[i])) return i;
        throw new AssertionError("no row " + title + " on " + view.title);
    }

    /** Opens the page row with this title and checks the page title. */
    private static void into(MibrCarPlayMenuModel menu, MibrCarPlayMenuModelTest view, String row, String page) {
        menu.select(rowOf(view, row));
        check(view.screen == MibrCarPlayMenuModel.ITEMS && page.equals(view.title), row + " opens " + page + " (is " + view.title + ")");
    }

    public static void main(String[] args) {
        MibrI18n.forced = "de_DE";
        useStandardFile();
        MibrCarPlayMenuModelTest view = new MibrCarPlayMenuModelTest();
        MibrCarPlayMenuModel menu = new MibrCarPlayMenuModel(view);
        check(MibrSettingsCatalog.KEYS.length == 48, "registry count");
        check(MibrSettingsCatalog.UI_SECTIONS.length == MibrSettingsCatalog.KEYS.length, "visibility metadata count");
        boolean[] visited = new boolean[MibrSettingsCatalog.KEYS.length];
        int count = 0;
        menu.open();
        check(view.screen == MibrCarPlayMenuModel.CATEGORIES, "main list");
        check("CarPlay-Einstellungen".equals(view.title), "main list title");
        // catalog 11: the main list has the topic pages only. Connect exists only with its module (absent in this host test).
        String[] top = {"CarPlay", "Navigation", "Netzwerk", "Fahrzeug", "System"};
        check(view.rows.length == top.length, "main list has 5 rows without the Connect module");
        for (int i = 0; i < top.length; i++) {
            check(top[i].equals(view.rows[i]), "main row " + i + " " + top[i]);
            check(menu.keyForRow(i) == -1 && menu.groupForRow(i) >= 0, "main row " + i + " is a page, never a key");
        }
        MibrPopupEditorModel editor = new MibrPopupEditorModel();

        // ---- CarPlay ----
        into(menu, view, "CarPlay", "CarPlay");
        String[] cp = {"Cockpit", "Pfeile im Cockpit", "Telefon, Anrufe, Cover", "CarPlay UpMix"};
        // The Wireless-Verbindung page and the wireless switch exist only while the wireless module is installed.
        check(view.rows.length == cp.length, "CarPlay page rows");
        for (int i = 0; i < cp.length; i++) check(cp[i].equals(view.rows[i]), "CarPlay row " + i);
        check(menu.keyForRow(3) == MibrPopupEditorModel.AUDIO_UPMIX && menu.groupForRow(3) == -1, "CarPlay UpMix is a value row (virtual key)");

        // Cockpit
        into(menu, view, "Cockpit", "Cockpit");
        String[] cockpit = {"CarPlay im Cockpit", "Ansicht", "FPS Virtual Cockpit", "Ansichten", "Skalierung", "Safe Area Voll", "Safe Area Wide", "Safe Area Center"};
        check(view.rows.length == cockpit.length, "Cockpit rows");
        for (int i = 0; i < cockpit.length; i++) check(cockpit[i].equals(view.rows[i]), "Cockpit row " + i);
        count += visitSetting(menu, view, visited, 0, MibrCarPlayMenuModel.ITEMS);   // carplay.enabled
        count += visitSetting(menu, view, visited, 1, MibrCarPlayMenuModel.ITEMS);   // viewarea.selected
        count += visitSetting(menu, view, visited, 2, MibrCarPlayMenuModel.ITEMS);   // maxFPS (renamed row, same key)
        check(menu.keyForRow(2) == index("maxFPS"), "FPS Virtual Cockpit is the maxFPS key");
        for (int r = 3; r < 8; r++) check(menu.keyForRow(r) == -1 && menu.groupForRow(r) >= 0, "Cockpit link row " + r + " is a page");
        into(menu, view, "Ansichten", "Ansichten");
        String[] views = {"Bildbereich folgt Cockpit-Ansicht", "Cockpit-Ansicht jetzt", "Resync-Ansicht (Langdruck rechts)",
            "Bildbereich bei Voll", "Bildbereich bei Wide", "Bildbereich bei Center", "Sporttacho vorhanden"};
        check(view.rows.length == views.length, "Ansichten: the seven view rows (the calibration picture lives on System)");
        for (int i = 0; i < views.length; i++) check(views[i].equals(view.rows[i]), "Ansichten row " + i);
        check(menu.keyForRow(0) == MibrPopupEditorModel.VIEW_FOLLOW && menu.keyForRow(1) == MibrPopupEditorModel.VIEW_POS
              && menu.keyForRow(2) == MibrPopupEditorModel.VIEW_RS && menu.keyForRow(3) == MibrPopupEditorModel.VIEW_MAP0
              && menu.keyForRow(4) == MibrPopupEditorModel.VIEW_MAP1 && menu.keyForRow(5) == MibrPopupEditorModel.VIEW_MAP4
              && menu.keyForRow(6) == MibrPopupEditorModel.VIEW_SPORT, "view rows map to the virtual keys in order");
        menu.select(1);
        check(view.screen == MibrCarPlayMenuModel.ITEMS && "Ansichten".equals(view.title), "select() on a view row changes nothing");
        menu.back();
        check("Cockpit".equals(view.title), "Ansichten backs to Cockpit");
        into(menu, view, "Safe Area Wide", "Safe Area Wide");
        check(view.rows.length == 6 && "Rechte Kante".equals(view.rows[2]) && "Zurücksetzen".equals(view.rows[4]), "safe area page");
        check(menu.keyForRow(0) == MibrPopupEditorModel.SAFE_FIRST + 5 && menu.keyForRow(4) == MibrPopupEditorModel.SAFE_FIRST + 9, "safe rows");
        check(menu.keyForRow(5) == -1 && menu.noteRow(5), "the note row is no key");
        check(MibrPopupEditorModel.durable(menu.keyForRow(2)) == MibrDurableSwitch.SAFE_WIDE, "wide row belongs to its store");
        menu.back();
        check("Cockpit".equals(view.title), "safe area backs to Cockpit");
        into(menu, view, "Skalierung", "Skalierung");
        check(view.rows.length == 5, "Skalierung has four controls and one read-only notice (r14c: no apply row)");
        check("Zoomfaktor Hauptdisplay".equals(view.rows[0]) && "Zoomfaktor Virtual Cockpit".equals(view.rows[1]) && "Physische Displaygröße Virtual Cockpit".equals(view.rows[2]), "scaling rows");
        check(menu.scalingPageOpen() && menu.keyForRow(0) == MibrPopupEditorModel.SCALE_MAIN && menu.keyForRow(1) == MibrPopupEditorModel.SCALE_CLUSTER && menu.keyForRow(2) == MibrPopupEditorModel.SCALE_PHYSICAL, "scaling keys");
        for (int r = 0; r < view.rows.length; r++) check(view.rows[r].indexOf("übernehmen") < 0 && !menu.loadRow(r), "r14c: no zoom apply action in the standard menu");
        check("Mehr % = kleinere Darstellung. % wirkt sofort, Auto beim nächsten Verbinden".equals(view.rows[4]) && menu.keyForRow(4) == -1 && menu.noteRow(4), "read-only notice");
        menu.select(4);
        check(menu.scalingPageOpen() && view.rows.length == 5, "notice is not selectable");
        MibrI18n.forced = "en_GB"; menu.refresh();
        check("More % = smaller display. % applies immediately, Auto on the next connect".equals(view.rows[4]) && "Main display zoom factor".equals(view.rows[0]), "English notice and controls");
        MibrI18n.forced = "de_DE"; menu.refresh();
        boolean refused = false;
        try { MibrV3Protocol.request("rc1", "CARPLAY_RECONNECT", new String[0], new String[0], "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"); }
        catch (RuntimeException noVerb) { refused = true; }
        check(refused, "r15i: the client no longer knows the removed CARPLAY_RECONNECT verb");
        String[] scaleChoices = new MibrDraftChoiceModel(MibrPopupEditorModel.SCALE_MAIN).options();
        check(scaleChoices.length == 6 && "AUTO".equals(scaleChoices[0]) && "150".equals(scaleChoices[5]), "scaling domain includes AUTO and five raw factors");
        MibrScalingState.reset();
        MibrScalingState.readback(MibrPopupEditorModel.SCALE_MAIN, "AUTO", "UNKNOWN", "UNKNOWN", "UNKNOWN", "DEFAULT", "0", "RECONNECT", "ENABLED", "0");
        check(MibrScalingState.writable(MibrPopupEditorModel.SCALE_MAIN) && "0".equals(MibrScalingState.revision(MibrPopupEditorModel.SCALE_MAIN)), "validated per-display ENABLED capability and revision enable the dropdown");
        check(MibrScalingState.status(MibrPopupEditorModel.SCALE_MAIN).indexOf("Wirkung unbekannt") >= 0, "requested value never claims actual stream effect");
        MibrScalingState.failed(MibrPopupEditorModel.SCALE_MAIN, "read failure");
        check(!MibrScalingState.writable(MibrPopupEditorModel.SCALE_MAIN) && MibrScalingState.revision(MibrPopupEditorModel.SCALE_MAIN) == null, "failed readback clears writer capability and revision");
        menu.back();
        check("Cockpit".equals(view.title), "Scaling back to Cockpit");
        menu.back();
        check("CarPlay".equals(view.title), "Cockpit back to CarPlay");

        // Pfeile
        into(menu, view, "Pfeile im Cockpit", "Pfeile im Cockpit");
        String[] arrows = {"Quelle", "Anzeige", "Text über der Karte", "Unten", "Seitenstraßen", "Spurempfehlung", "Karte Tag/Nacht", "Demo-Route"};
        check(view.rows.length == arrows.length, "eight rows");
        for (int i = 0; i < arrows.length; i++) check(arrows[i].equals(view.rows[i]), "arrow row " + i);
        check(menu.keyForRow(0) == MibrPopupEditorModel.NAV_SOURCE && menu.keyForRow(2) == MibrPopupEditorModel.NAV_TEXT &&
              menu.keyForRow(5) == MibrPopupEditorModel.NAV_LANES && menu.keyForRow(6) == MibrPopupEditorModel.NAV_NIGHT && menu.keyForRow(7) == MibrPopupEditorModel.NAV_DEMO, "rows map to the keys in order");
        check(editor.directToggle(MibrPopupEditorModel.NAV_SIDE) && !editor.directToggle(MibrPopupEditorModel.NAV_TEXT), "checkbox and dropdown rows");
        check(new MibrDraftChoiceModel(MibrPopupEditorModel.NAV_TEXT).options().length == 3, "three text modes");
        check(editor.directToggle(MibrPopupEditorModel.NAV_DEMO) && MibrPopupEditorModel.durable(MibrPopupEditorModel.NAV_DEMO) == null, "demo is a RAM checkbox");
        menu.select(0);
        check(view.screen == MibrCarPlayMenuModel.ITEMS, "select() on the value row opens no page");
        menu.back();
        check("CarPlay".equals(view.title), "Pfeile back to CarPlay");

        // Telefon, Anrufe, Cover
        into(menu, view, "Telefon, Anrufe, Cover", "Telefon, Anrufe, Cover");
        check(view.rows.length == 3 && "Anrufe im Cockpit".equals(view.rows[0]) && "Titel und Cover im Cockpit".equals(view.rows[1]) && view.rows[2].startsWith("Cockpit-Telefon"), "phone page rows");
        check(menu.keyForRow(2) == MibrPopupEditorModel.CP_PHONE, "Cockpit-Telefon is a durable choice row");
        menu.back(); menu.back();
        check(view.screen == MibrCarPlayMenuModel.CATEGORIES, "CarPlay back to the main list");

        // ---- Navigation ----
        into(menu, view, "Navigation", "Navigation");
        String[] nav = {"Kartenanzeige", "Ankunftszeit", "Tempolimit", "Kompass", "Abbiegehinweis", "CarPlay-Navigation"};
        // Fuel prices, Google Earth and Street View rows need their module/JAR (absent here).
        check(view.rows.length == nav.length, "Navigation rows");
        for (int i = 0; i < nav.length; i++) check(nav[i].equals(view.rows[i]), "Navigation row " + i);
        for (int row = 0; row < 5; row++) count += visitSetting(menu, view, visited, row, MibrCarPlayMenuModel.ITEMS);
        check(menu.keyForRow(4) == index("navigation.maneuver"), "root nav rows map to settings");
        check(menu.keyForRow(5) == MibrPopupEditorModel.CARPLAY_NAV && menu.groupForRow(5) == -1, "CarPlay-Navigation is the checkbox key");
        menu.select(5);
        check(view.screen == MibrCarPlayMenuModel.ITEMS && "Navigation".equals(view.title), "the checkbox row opens no page");
        menu.back();

        // ---- Netzwerk ----
        into(menu, view, "Netzwerk", "Netzwerk");
        check(view.rows.length == 8 && "Internet über LTE für Navi/Earth".equals(view.rows[0]) && "WLAN parallel zur SIM".equals(view.rows[1]) && "Pop-ups".equals(view.rows[2])
              && "Telemetrie (MQTT)".equals(view.rows[3]) && "SSH über Tailnet".equals(view.rows[4]) && "Telemetrie-Verbindung".equals(view.rows[5])
              && "Live-Verkehr (HERE)".equals(view.rows[6]) && "Verkehrsfluss (TFP)".equals(view.rows[7]), "Netzwerk rows (LTE, WLAN with SIM, Pop-ups, telemetry, traffic)");
        check(menu.keyForRow(0) == MibrPopupEditorModel.NET_LTEOPEN && editor.directToggle(MibrPopupEditorModel.NET_LTEOPEN) &&
              MibrPopupEditorModel.durable(MibrPopupEditorModel.NET_LTEOPEN) == MibrDurableSwitch.WIRELESS_LTEOPEN &&
              "on".equals(MibrDurableSwitch.WIRELESS_LTEOPEN.defaultValue()) && "wireless_lteopen".equals(MibrDurableSwitch.WIRELESS_LTEOPEN.capability),
              "Internet via LTE for nav/Earth is a durable direct toggle, default on");
        check(menu.keyForRow(1) == MibrPopupEditorModel.NET_WLANSIM && editor.directToggle(MibrPopupEditorModel.NET_WLANSIM) &&
              MibrPopupEditorModel.durable(MibrPopupEditorModel.NET_WLANSIM) == MibrDurableSwitch.WIRELESS_WLANSIM &&
              "off".equals(MibrDurableSwitch.WIRELESS_WLANSIM.defaultValue()), "WLAN alongside SIM is a durable direct toggle, default off");
        check(menu.keyForRow(3) == MibrPopupEditorModel.TELEMETRY && menu.groupForRow(3) == -1 &&
              editor.directToggle(MibrPopupEditorModel.TELEMETRY) && editor.liveViewGated(MibrPopupEditorModel.TELEMETRY) &&
              MibrPopupEditorModel.durable(MibrPopupEditorModel.TELEMETRY) == MibrDurableSwitch.TELEMETRY &&
              "off".equals(MibrDurableSwitch.TELEMETRY.defaultValue()) && "on".equals(editor.options(MibrPopupEditorModel.TELEMETRY)[1]),
              "Telemetrie (MQTT) is a durable direct toggle, default off, gated until the broker answers");
        check(menu.keyForRow(4) == MibrPopupEditorModel.TELEMETRY_SSH && editor.directToggle(MibrPopupEditorModel.TELEMETRY_SSH) &&
              MibrPopupEditorModel.durable(MibrPopupEditorModel.TELEMETRY_SSH) == MibrDurableSwitch.TELEMETRY_SSH &&
              "off".equals(MibrDurableSwitch.TELEMETRY_SSH.defaultValue()), "SSH über Tailnet is a durable direct toggle, default off");
        check(menu.keyForRow(5) == MibrPopupEditorModel.TELEMETRY_UPLINK && !editor.directToggle(MibrPopupEditorModel.TELEMETRY_UPLINK) &&
              MibrPopupEditorModel.durable(MibrPopupEditorModel.TELEMETRY_UPLINK) == MibrDurableSwitch.TELEMETRY_UPLINK &&
              "lte_first".equals(MibrDurableSwitch.TELEMETRY_UPLINK.defaultValue()) && editor.options(MibrPopupEditorModel.TELEMETRY_UPLINK).length == 5,
              "Telemetrie-Verbindung is a durable dropdown with five modes, default LTE first");
        // beta10.1: the four popup switches are native rows on Netzwerk > Pop-ups
        check(menu.keyForRow(2) == -1 && menu.groupForRow(2) >= 0, "Pop-ups is a page");
        into(menu, view, "Pop-ups", "Pop-ups");
        check(view.rows.length == 7 && "Internetzugriff-Abfrage".equals(view.rows[0]) && "Popup: neue SIM (Daten/Telefonie)".equals(view.rows[1])
              && "Hinweis: SIM nur für Daten".equals(view.rows[2]) && "Hinweis: SAP-Herabstufung".equals(view.rows[3])
              && view.rows[4].startsWith("Hinweis: Verbindung") && view.rows[5].startsWith("Hinweis: Bluetooth") && view.rows[6].startsWith("SIM bei C"), "Pop-ups rows");
        check(menu.keyForRow(0) == MibrPopupEditorModel.NET_POPUP_INTERNET && menu.keyForRow(1) == MibrPopupEditorModel.NET_POPUP_SIM_INSERTED
              && menu.keyForRow(2) == MibrPopupEditorModel.NET_POPUP_SIM_DATAONLY && menu.keyForRow(3) == MibrPopupEditorModel.NET_POPUP_SIM_SAP, "popup rows map to their virtual keys");
        check(MibrPopupEditorModel.durable(MibrPopupEditorModel.NET_POPUP_INTERNET) == MibrDurableSwitch.POPUP_INTERNET && "ask".equals(MibrDurableSwitch.POPUP_INTERNET.defaultValue())
              && editor.options(MibrPopupEditorModel.NET_POPUP_INTERNET).length == 3 && !editor.directToggle(MibrPopupEditorModel.NET_POPUP_INTERNET), "internet popup: dropdown ask/allow/deny, default ask");
        check(!editor.directToggle(MibrPopupEditorModel.NET_POPUP_SIM_SAP) && "show".equals(MibrDurableSwitch.POPUP_SIM_SAP.defaultValue())
              && editor.options(MibrPopupEditorModel.NET_POPUP_SIM_SAP).length == 2, "SIM notices: show/hide dropdowns (not on/off checkboxes), default show");
        menu.back();
        check("Netzwerk".equals(view.title), "Pop-ups back to Netzwerk");
        menu.back();

        // ---- Fahrzeug ----
        into(menu, view, "Fahrzeug", "Fahrzeug");
        check(view.rows.length == 5 && "Fahrzeugwerte".equals(view.rows[0]) && "Fahrzeugdaten ans iPhone".equals(view.rows[1]) && "Motorart".equals(view.rows[2])
              && "Standheizung aus HA planen".equals(view.rows[3]) && "Pfeil-Sprung Sport".equals(view.rows[4]), "Fahrzeug rows");
        check(menu.keyForRow(4) == MibrPopupEditorModel.VEHICLE_ARROW && menu.groupForRow(4) == -1 &&
              MibrPopupEditorModel.durable(MibrPopupEditorModel.VEHICLE_ARROW) == MibrDurableSwitch.VEHICLE_ARROW_JUMP &&
              MibrPopupEditorModel.durableCheck(MibrPopupEditorModel.VEHICLE_ARROW) &&
              "on".equals(MibrDurableSwitch.VEHICLE_ARROW_JUMP.defaultValue()), "arrow jump is a durable checkbox, default on");
        check(menu.keyForRow(1) == MibrPopupEditorModel.VEHICLE_DATA && menu.groupForRow(1) == -1, "Fahrzeugdaten ans iPhone is a checkbox key");
        check(menu.keyForRow(2) == MibrPopupEditorModel.ENGINE && menu.groupForRow(2) == -1, "engine row is a value row (virtual key), never a link");
        check(MibrPopupEditorModel.ENGINE == MibrSettingsCatalog.KEYS.length, "virtual key sits after the 48 registry keys");
        check(menu.keyForRow(3) == MibrPopupEditorModel.AUXHEATER_PLAN && editor.directToggle(MibrPopupEditorModel.AUXHEATER_PLAN) &&
              MibrPopupEditorModel.durable(MibrPopupEditorModel.AUXHEATER_PLAN) == MibrDurableSwitch.AUXHEATER_PLAN &&
              "off".equals(MibrDurableSwitch.AUXHEATER_PLAN.defaultValue()), "Standheizung aus HA planen is a durable direct toggle, default off");
        editor.setAvailable(true);
        String[] choices = editor.options(MibrPopupEditorModel.ENGINE);
        check(choices.length == 4 && "gas".equals(choices[0]) && "diesel".equals(choices[1]) && "cng".equals(choices[2]) && "electric".equals(choices[3]), "engine dropdown choices");
        MibrEngineState.confirmed("diesel", "gas", "1");
        check("Diesel (nach Neustart; aktuell Benzin)".equals(editor.label(MibrPopupEditorModel.ENGINE, "diesel")), "pending note on the set value");
        check("Benzin".equals(editor.label(MibrPopupEditorModel.ENGINE, "gas")), "other values plain");
        MibrEngineState.confirmed("gas", "gas", "0");
        editor.readback(MibrPopupEditorModel.ENGINE, MibrEngineState.engine());
        check(editor.open(MibrPopupEditorModel.ENGINE) && editor.selectedOption(MibrPopupEditorModel.ENGINE) == 0, "dropdown opens with petrol selected");
        check(editor.choose(1) && "diesel".equals(editor.draft(MibrPopupEditorModel.ENGINE)), "choosing diesel makes a draft only");
        editor.discardDraft(MibrPopupEditorModel.ENGINE);
        check(!editor.directToggle(MibrPopupEditorModel.ENGINE) && !MibrPopupEditorModel.saveAllowed(MibrPopupEditorModel.ENGINE), "never a toggle or a registry save");
        menu.select(2);
        check(view.screen == MibrCarPlayMenuModel.ITEMS && "Fahrzeug".equals(view.title), "select() on the engine row changes nothing");
        MibrViewState.reset();
        MibrViewState.confirmed(new String[] {"1", "0", "1", "0", "2", "0", "4"});
        String[] posChoices = editor.options(MibrPopupEditorModel.VIEW_POS);
        check(posChoices.length == 4 && "0".equals(posChoices[0]) && "4".equals(posChoices[3]), "no speedometer position without the sport option");
        check("Center".equals(editor.label(MibrPopupEditorModel.VIEW_POS, "4")) && "Voll".equals(editor.label(MibrPopupEditorModel.VIEW_POS, "0")), "view labels");
        check(!editor.directToggle(MibrPopupEditorModel.VIEW_FOLLOW) && !MibrPopupEditorModel.saveAllowed(MibrPopupEditorModel.VIEW_SPORT), "view rows are never toggles or registry saves");
        MibrViewState.reset();
        // r18: Fahrzeugwerte
        MibrVehicleValues.shared().open();
        into(menu, view, "Fahrzeugwerte", "Fahrzeugwerte");
        check(menu.onVehicle() && !menu.onDiagnostics() && !menu.onVersion(), "Fahrzeugwerte page");
        check(view.rows.length == MibrVehicleValues.ROWS + 1, "Fahrzeugwerte: values, status line, two diagnostic lines, action");
        check("Drehzahl: \u2013".equals(view.rows[0]) && "Ladedruck (absolut): \u2013".equals(view.rows[4]), "no data: dashes, never invented values");
        check(view.rows[MibrVehicleValues.ROWS - 3].indexOf("keine Daten") > 0 && "Min/Max zurücksetzen".equals(view.rows[MibrVehicleValues.ROWS]), "status line and action row");
        check(menu.keyForRow(0) == -1 && menu.groupForRow(0) == -1 && !menu.loadRow(0), "value rows open nothing");
        MibrI18n.forced = "en_GB"; menu.refresh();
        check("Vehicle values".equals(view.title) && "Engine speed: \u2013".equals(view.rows[0]) && "Reset min/max".equals(view.rows[MibrVehicleValues.ROWS]), "English vehicle page");
        MibrI18n.forced = "de_DE"; menu.refresh();
        menu.back();
        check("Fahrzeug".equals(view.title) && !menu.onVehicle(), "Fahrzeugwerte back to Fahrzeug");
        menu.back();
        check(view.screen == MibrCarPlayMenuModel.CATEGORIES, "Fahrzeug back to the main list");

        // ---- System ----
        into(menu, view, "System", "System");
        String[] sys = {"Version", "Menüsprache", "Logs auf SD-Karte", "Diagnose", "Kalibrierbild", "Quellversion", "Expertenmodus", "Menü laden: aus Datei"};
        check(view.rows.length == sys.length, "System rows");
        for (int i = 0; i < sys.length; i++) check(sys[i].equals(view.rows[i]), "System row " + i);
        count += visitSetting(menu, view, visited, 5, MibrCarPlayMenuModel.ITEMS);   // sourceVersion
        check(menu.keyForRow(1) == MibrPopupEditorModel.MENU_LANGUAGE && menu.keyForRow(2) == MibrPopupEditorModel.SD_LOG &&
              menu.groupForRow(1) == -1 && menu.groupForRow(2) == -1, "language and SD log map to virtual settings, not submenu links");
        String[] languages = editor.options(MibrPopupEditorModel.MENU_LANGUAGE);
        check(languages.length == 3 && "AUTO".equals(languages[0]) && "de".equals(languages[1]) && "en".equals(languages[2]), "language enum");
        check(editor.liveViewGated(MibrPopupEditorModel.MENU_LANGUAGE), "unqualified backend cannot open the language dropdown");
        check(editor.directToggle(MibrPopupEditorModel.SD_LOG) && editor.liveViewGated(MibrPopupEditorModel.SD_LOG) &&
              "on".equals(editor.options(MibrPopupEditorModel.SD_LOG)[1]), "SD log is a direct toggle gated until the broker answers");
        check(!editor.open(MibrPopupEditorModel.MENU_LANGUAGE), "disabled rows never create drafts");
        menu.select(1);
        check(view.screen == MibrCarPlayMenuModel.ITEMS && "System".equals(view.title), "language row is never a separate navigation page");
        check(menu.loadRow(7) && !menu.loadRow(6) && menu.keyForRow(7) == -1, "menu load is an action row");
        check(menu.keyForRow(4) == MibrPopupEditorModel.CALIB_IMAGE, "calibration picture");
        check(menu.keyForRow(6) == MibrPopupEditorModel.EXPERT_MODE, "expert mode is a value row");
        check(menu.keyForRow(3) == -1 && menu.groupForRow(3) >= 0, "Diagnose link is a page, not a registry key");
        into(menu, view, "Diagnose", "Diagnose");
        check(view.rows.length == 7, "Diagnose seven vehicle-data rows");
        check(view.rows[3].indexOf("Identify") >= 0 && view.rows[4].indexOf("iPhone") >= 0, "diagnostics rows come from status files only");
        MibrCarPlayMenuModel.Snapshot diag = menu.snapshot();
        int diagGroup = menu.group();
        menu.back();
        check("System".equals(view.title), "Diagnose back to System");
        menu.select(rowOf(view, "Quellversion"));
        MibrCarPlayMenuModel.Snapshot srcDetail = menu.snapshot();
        menu.back(); menu.back();
        menu.restore(diag);
        check(menu.screen() == MibrCarPlayMenuModel.ITEMS && menu.group() == diagGroup, "restore Diagnose");
        menu.back();
        check("System".equals(view.title), "restored Diagnose backs to System");
        menu.restore(srcDetail);
        check(menu.screen() == MibrCarPlayMenuModel.DETAIL && menu.selected() == index("sourceVersion"), "restore detail");
        menu.back();
        check(menu.screen() == MibrCarPlayMenuModel.ITEMS && "System".equals(view.title), "detail backs to System");
        into(menu, view, "Version", "Version");
        check(menu.onVersion(), "Version read-only metadata page");
        check(view.rows.length > 0 && (view.rows[0].indexOf("No installed version metadata") >= 0 || view.rows[0].indexOf("Versionsdaten nicht installiert") >= 0), "Version page reports unknown when receipt is absent");
        menu.back(); menu.back();

        check(count == 9, "exactly nine user-facing settings reachable (is " + count + ")");
        int hidden = 0;
        for (int k = 0; k < MibrSettingsCatalog.KEYS.length; k++) {
            String section = MibrSettingsCatalog.UI_SECTIONS[k];
            if ("hidden".equals(section)) { check(!visited[k], "hidden key never a row"); hidden++; }
            else check(visited[k], "allowlisted key appears once");
        }
        check(hidden == 39, "exact hidden count");
        check("hidden".equals(MibrSettingsCatalog.UI_SECTIONS[index("preset.id")]), "Profil hidden");
        check("hidden".equals(MibrSettingsCatalog.UI_SECTIONS[index("navigation.url")]), "URL hidden");
        check(MibrMenuDefinition.NATIVE_UI_KEYS.length == 11, "native scope=ui keeps 11 rows");
        for (int i = 0; i < 3; i++) { menu.close(); menu.open(); check(view.rows.length == 5, "reopen"); }
        // F8: a page opened straight from a home tile (Connect long press) returns to where the user came from
        menu.close();
        MibrConnectMenu.startPage = "network";
        menu.open();
        check(view.screen == MibrCarPlayMenuModel.ITEMS && "Netzwerk".equals(view.title), "start page opens directly");
        menu.back();
        check(view.screen == MibrCarPlayMenuModel.HOME, "back from the entry page leaves the menu (home), not the CarPlay settings list");
        // arrow jump: direct entry on the Fahrzeugwerte page by id; Back leaves the menu (the host then re-enters the factory stopwatch)
        menu.close();
        check(!menu.atDirectEntry(), "closed menu is no direct entry");
        check(menu.openPage("vehicle.values"), "openPage finds the Fahrzeugwerte page");
        check(view.screen == MibrCarPlayMenuModel.ITEMS && "Fahrzeugwerte".equals(view.title) && menu.onVehicle(), "openPage shows the page");
        check(menu.atDirectEntry(), "page opened by id is a direct entry");
        menu.back();
        check(view.screen == MibrCarPlayMenuModel.HOME && !menu.atDirectEntry(), "back from the direct entry leaves the menu");
        check(!menu.openPage("no.such.page") && view.screen == MibrCarPlayMenuModel.CATEGORIES && !menu.atDirectEntry(), "unknown id: main list, no direct entry");
        check(!menu.openPage("root") && !menu.atDirectEntry(), "the root is no page");
        menu.close();
        menu.open();
        into(menu, view, "Netzwerk", "Netzwerk");
        menu.back();
        check(view.screen == MibrCarPlayMenuModel.CATEGORIES, "a page reached through the list still backs to the list");
        menu.close();
        menu.open();
        MibrI18n.forced = "en_GB";
        menu.refresh();
        check("CarPlay settings".equals(view.title) && "CarPlay".equals(view.rows[0]) && "Navigation".equals(view.rows[1]) && "Network".equals(view.rows[2])
              && "Vehicle".equals(view.rows[3]) && "System".equals(view.rows[4]), "English main list");
        MibrI18n.forced = null;
        menu.refresh();
        check("CarPlay settings".equals(view.title), "unreadable language falls back to English");
        menu.close();
        System.out.println("MIBR_CARPLAY_MENU_MODEL_PASS registry=48 visible=" + count + " hidden=" + hidden +
                           " main_rows=5 native_ui=11");
    }
}
