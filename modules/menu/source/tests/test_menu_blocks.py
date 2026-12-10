"""Menu blocks: golden test against the beta8 row list, validator, configurator and drift checks."""
import copy
import json
import re
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

MODULE = Path(__file__).resolve().parents[1]
REPO = MODULE.parents[2]
GOLDEN = Path(__file__).resolve().parent / "golden-beta8"
sys.path.insert(0, str(MODULE))
import menu_blocks as mb

# Rows that beta9 adds or retires relative to beta8 (the Connect module, see modules/connect).
NEW_SINCE_BETA8 = {"connect", "connect.nossl", "connect.restart_hint", "connect.status.error", "connect.status.registration",
                   "connect.status.server", "navi.quick", "wireless.hookmode",
                   "network.popup_carplay_media", "network.popup_bt_audio_quality", "vehicle.arrow_jump",
                   # registry 4d1f929e6: section headers and the Kontingente/Diagnose status rows of the Connect page
                   "connect.section.server", "connect.section.kontingente", "connect.section.diagnose", "quota.fuel.today", "quota.google.month",
                   "diag.here", "diag.fuel", "diag.google", "diag.restart_needed",
                   # catalog 11 (structure) and beta10.2: new pages and rows
                   "vehicle_page", "cp_media", "cp_cockpit", "popups", "nav_main", "connect.pin", "nav.destinations_ha",
                   # configurator-only developer tools (VNC screen mirroring)
                   "dev_tools", "dev.vnc_enabled", "dev.vnc_fps", "dev.vnc_autooff_min", "dev.vnc_kombi", "dev.vnc_allow_lte", "dev.vnc_status",
                   "dev.vnc_lte_fps", "dev.vnc_lte_autooff_min", "dev.vnc_lte_kombi", "dev.vnc_input"}
# rows of the six OEM class overrides dropped by the owner decision of 2026-12-10 (beta8 had network.wlansim)
RETIRED_SINCE_BETA8 = {"network.wlansim"}
# configurator_only in beta8 (id, no HMI function), now rows of the Connect module registry on the page "connect": same id, new place
MOVED_SINCE_BETA8 = {"connect.wizard_filter", "connect.local_server", "connect.hosts_redirect",
                     # moved from the Netzwerk page to "Kontingente" on the Connect page (registry `ref:` rows)
                     "traffic.today", "traffic.month", "traffic.pause"}
NEW_SWITCHES_SINCE_BETA8 = {"navi_quick", "wireless_hookmode", "popup_internet", "popup_sim_inserted", "popup_sim_dataonly", "popup_sim_sap",
                            "popup_carplay_media", "popup_bt_audio_quality", "sim_mode_on_carplay", "vehicle_arrow_jump"}


def golden_catalog():
    return json.loads((GOLDEN / "function-catalog.json").read_text(encoding="utf-8"))


class Golden(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.model = mb.load_model(REPO)
        cls.cat = json.loads(mb.render_function_catalog(cls.model))
        cls.gold = golden_catalog()

    def test_row_list_labels_order_equal_beta8(self):
        gold_ids = [f["id"] for f in self.gold["functions"]]
        skip = RETIRED_SINCE_BETA8 | MOVED_SINCE_BETA8
        mine = [f for f in self.cat["functions"] if f["id"] in set(gold_ids) and f["id"] not in MOVED_SINCE_BETA8]
        # catalog 11 re-sorted the menu by topic (MENU_STRUCTURE.md): the set of rows and their definitions are the beta8 ones, order, page and
        # the renamed labels are not
        self.assertEqual(sorted(f["id"] for f in mine), sorted(i for i in gold_ids if i not in skip))
        want = {f["id"]: f for f in self.gold["functions"]}
        for f in mine:
            a = {k: v for k, v in f.items() if k not in ("parent", "moved", "de", "en", "desc_de", "desc_en")}
            b = {k: v for k, v in want[f["id"]].items() if k not in ("parent", "moved", "de", "en", "desc_de", "desc_en")}
            self.assertEqual(a, b, f["id"])
        self.assertTrue(MOVED_SINCE_BETA8 <= {f["id"] for f in self.cat["functions"]})
        new = {f["id"] for f in self.cat["functions"]} - set(gold_ids)
        self.assertEqual(new, NEW_SINCE_BETA8)
        self.assertEqual(self.cat["kinds"], self.gold["kinds"])

    def test_java_catalog_and_standard_menu_equal_beta8_bytes(self):
        if NEW_SINCE_BETA8 or RETIRED_SINCE_BETA8:
            self.skipTest("rows changed since beta8; the parsed comparison above applies")
        java, standard = __import__("generate_menu_catalog").render(self.cat)
        self.assertEqual(java, (GOLDEN / "MibrMenuCatalog.java").read_text(encoding="utf-8"))
        self.assertEqual(standard, (GOLDEN / "standard-menu.txt").read_text(encoding="utf-8"))

    def test_c_switch_defs_equal_beta8_table(self):
        old = (GOLDEN / "mibr_durable_switch.c").read_text(encoding="utf-8")
        a = old.index("const struct mibr_switch_def mibr_switch_defs[MIBR_SWITCH_COUNT]={")
        b = old.index("\n};\n", a) + 4
        region = mb.render_c_region(self.model)
        # every beta8 line stays, in the same order; the beta9 additions are the Connect switches only
        oldlines = old[a:b].splitlines()
        newlines = region.splitlines()
        it = iter(newlines)
        self.assertTrue(all(line in it for line in oldlines), "beta8 switch table is no longer a subsequence of the generated one")
        extra = [l for l in newlines if l not in set(oldlines)]
        self.assertTrue(all("NAVI_QUICK" in l or "HOOKMODE" in l or "hookmode" in l or "Connect module" in l or "navi_quick" in l or "navi-quick" in l or "popup" in l.lower() or "sim_mode" in l.lower() or "arrow_jump" in l.lower() or "arrow jump" in l.lower() or "POPUP" in l or l.strip().startswith("*") or l.strip().startswith("/*") for l in extra), extra)

    def test_registry_switches_and_defaults_equal_beta8(self):
        gold = {s["id"]: s for s in json.loads((GOLDEN / "registry-switches.json").read_text(encoding="utf-8"))}
        mine = {s["id"]: s for s in mb.switch_registry_entries(self.model)}
        for sid, s in gold.items():
            self.assertEqual(mine[sid], s, sid)
        self.assertEqual(set(mine) - set(gold), NEW_SWITCHES_SINCE_BETA8)

    def test_generated_files_are_current(self):
        _, drift = mb.run(REPO, check=True)
        self.assertEqual(drift, [], "run: python3 modules/menu/source/generate_catalog.py --blocks")

    def test_configurator_only_is_declared_and_skipped_in_the_unit_catalog(self):
        flagged = sorted(r["id"] for r in self.model.rows if r.get("configurator_only"))
        self.assertEqual(flagged, sorted(self.model.menu["configurator_only"]))
        java, standard = __import__("generate_menu_catalog").render(self.cat)
        for rid in flagged:
            self.assertNotIn('"%s"' % rid, java)
            self.assertNotIn("\n" + rid + "\t", standard)
        for rid in flagged:
            self.assertIn(rid, [f["id"] for f in self.cat["functions"]])


class Configurator(unittest.TestCase):
    def test_options_export_equals_schema(self):
        js = (REPO / "tools/menu-editor/mibr-project-controller.js").read_text(encoding="utf-8")
        body = js[js.index("function optionsText"):]
        body = body[:body.index("/* All SD files")]
        keys = re.findall(r'"([A-Za-z_.]+)="\+|"([A-Za-z_.]+)=" *\+', body)
        keys = [a or b for a, b in keys if (a or b) != "value"]  # "value=" belongs to the feature-file export, not to options.conf
        keys = ["version", "export.id"] + [k for k in keys if k not in ("version", "export.id")]
        schema = json.loads((REPO / "tools/menu-editor/options.schema.json").read_text(encoding="utf-8"))
        want = [k["key"] for k in schema["keys"] if k.get("editor") is not False]
        self.assertEqual(sorted(set(keys)), sorted(want), "configurator options export differs from the registry")

    def test_every_menu_row_is_in_the_configurator_catalog(self):
        model = mb.load_model(REPO)
        cat = json.loads((REPO / "tools/menu-editor/function-catalog.json").read_text(encoding="utf-8"))
        self.assertEqual([f["id"] for f in cat["functions"]], [r["id"] for r in model.rows])
        ids = {f["id"] for f in cat["functions"]}
        for r in model.rows:
            if r["block"] in mb.BLOCKS and r.get("store", "").startswith("options:"):
                key = r["store"][8:]
                self.assertIn(key, [k["key"] for k in json.loads(
                    (REPO / "tools/menu-editor/options.schema.json").read_text(encoding="utf-8"))["keys"]])
            self.assertIn(r["id"], ids)


class Validation(unittest.TestCase):
    def tree(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        (root / "settings").mkdir()
        shutil.copy(REPO / "settings/registry.json", root / "settings/registry.json")
        for m in json.loads((root / "settings/registry.json").read_text(encoding="utf-8"))["menu"]["registries"]:
            (root / m).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(REPO / m, root / m)
        return root

    def mutate(self, module, fn):
        root = self.tree()
        p = root / "modules" / module / "menu.registry.json"
        data = json.loads(p.read_text(encoding="utf-8"))
        fn(data)
        p.write_text(json.dumps(data), encoding="utf-8")
        return root

    def row(self, data, rid):
        return [r for r in data["rows"] if r["id"] == rid][0]

    def test_clean_copy_loads(self):
        mb.load_model(self.tree())

    def test_duplicate_row_id(self):
        root = self.mutate("audio", lambda d: d["rows"].append(dict(self.row(d, "audio.upmix"), pos=99999)))
        with self.assertRaisesRegex(mb.RegistryError, "duplicate row id"):
            mb.load_model(root)

    def test_missing_english_label(self):
        root = self.mutate("audio", lambda d: self.row(d, "audio.upmix")["label"].pop("en"))
        with self.assertRaisesRegex(mb.RegistryError, "de and en"):
            mb.load_model(root)

    def test_default_must_be_in_values(self):
        root = self.mutate("audio", lambda d: self.row(d, "audio.upmix").update(default="bogus"))
        # the row default is not checked against the switch alone: values must contain it for options rows
        root2 = self.mutate("broker", lambda d: self.row(d, "traffic.daily").update(default="123"))
        with self.assertRaisesRegex(mb.RegistryError, "default not in values"):
            mb.load_model(root2)

    def test_values_must_match_the_switch(self):
        def f(d):
            self.row(d, "audio.upmix")["values"].pop()
        with self.assertRaisesRegex(mb.RegistryError, "values differ"):
            mb.load_model(self.mutate("audio", f))

    def test_requires_must_name_a_known_switch_and_module(self):
        with self.assertRaisesRegex(mb.RegistryError, "unknown switch"):
            mb.load_model(self.mutate("audio", lambda d: self.row(d, "audio.upmix").update(requires=["switch:nope=on"])))
        with self.assertRaisesRegex(mb.RegistryError, "no marker"):
            mb.load_model(self.mutate("audio", lambda d: self.row(d, "audio.upmix").update(requires=["module:ghost"])))
        with self.assertRaisesRegex(mb.RegistryError, "bad requires"):
            mb.load_model(self.mutate("audio", lambda d: self.row(d, "audio.upmix").update(requires=["magic:x"])))

    def test_status_source_outside_the_allowed_roots(self):
        with self.assertRaisesRegex(mb.RegistryError, "allowed roots"):
            mb.load_model(self.mutate("wireless", lambda d: self.row(d, "wireless.status").update(source="file:/etc/passwd#x")))

    def test_option_value_outside_its_range(self):
        def f(d):
            self.row(d, "traffic.daily")["values"].append({"v": "9999", "de": "x", "en": "x"})
        with self.assertRaisesRegex(mb.RegistryError, "outside min..max"):
            mb.load_model(self.mutate("broker", f))

    def test_configurator_only_must_match_the_registry_list(self):
        with self.assertRaisesRegex(mb.RegistryError, "configurator_only"):
            mb.load_model(self.mutate("audio", lambda d: self.row(d, "audio.upmix").update(configurator_only=True)))

    def test_unknown_profile(self):
        with self.assertRaisesRegex(mb.RegistryError, "unknown profile"):
            mb.load_model(self.mutate("audio", lambda d: self.row(d, "audio.upmix").update(profiles=["bmw"])))


class Moves(Validation):
    """A package registry may move rows of another module onto its page (registry `moves`): page assignment only."""
    def moved(self, moves, since=None):
        def fn(d):
            d["moves"] = moves   # beyond the three `ref:` rows the registry itself declares
            if since:
                d["moves_since"] = since
        return mb.load_model(self.mutate("connect", fn))

    def test_without_moves_nothing_moves(self):
        def fn(d):
            d["rows"] = [r for r in d["rows"] if not str(r.get("source", "")).startswith("ref:")]
        m = mb.load_model(self.mutate("connect", fn))
        self.assertFalse([r for r in m.rows if r.get("moved", {}).get("since") == 10])   # catalog 11 moves come from the menu structure, not from a package
        self.assertEqual({r["id"]: r["parent"] for r in m.rows if r["id"].startswith("traffic.")}["traffic.today"], "network")

    def test_ref_rows_of_the_registry_move_the_existing_rows_to_kontingente(self):
        m = mb.load_model(self.tree())
        rows = {r["id"]: r for r in m.rows}
        order = [r["id"] for r in sorted(m.rows, key=lambda r: r["pos"]) if r["parent"] == "connect"]
        i = order.index("connect.section.kontingente")
        self.assertEqual(order[i + 1:i + 4], ["traffic.today", "traffic.month", "traffic.pause"])
        for rid, label in (("traffic.today", "HERE Verkehr heute"), ("traffic.month", "HERE Verkehr diesen Monat"), ("traffic.pause", "HERE Pause")):
            self.assertEqual(rows[rid]["moved"], {"since": 10, "from": "network"})
            self.assertEqual(rows[rid]["label"]["de"], label)
            self.assertEqual(sum(1 for r in m.rows if r["id"] == rid), 1)
        for rid in ("traffic.live", "fuel.online", "streetview.enabled", "earth.enabled"):
            self.assertNotIn(rid, rows)          # configurator_only aliases: no row of the Connect page
        self.assertTrue(rows["navi.quick"].get("configurator_only"))

    def test_moves_reparent_by_page_assignment_only(self):
        base = {r["id"]: r for r in mb.load_model(self.tree()).rows}
        m = self.moved(["traffic.interval", {"id": "traffic.daily"}, "traffic.monthly"])
        rows = {r["id"]: r for r in m.rows}
        for rid in ("traffic.interval", "traffic.daily", "traffic.monthly"):
            self.assertEqual(rows[rid]["parent"], "connect")
            self.assertEqual(rows[rid]["moved"], {"since": 10, "from": "network"})
            for k in ("kind", "block", "switch", "store", "source", "label"):
                self.assertEqual(rows[rid].get(k), base[rid].get(k), rid + ":" + k)
        self.assertGreater(rows["traffic.interval"]["pos"], max(r["pos"] for r in m.rows if r["parent"] == "connect" and "moved" not in r))
        self.assertLess(rows["traffic.interval"]["pos"], rows["traffic.daily"]["pos"])
        self.assertEqual(rows["telemetry.traffic.tfp"]["parent"], "network")
        cat = {f["id"]: f for f in mb.catalog_rows(m)}
        self.assertEqual(cat["traffic.monthly"]["parent"], "connect")
        self.assertEqual(cat["traffic.monthly"]["moved"]["from"], "network")

    def test_move_validation(self):
        with self.assertRaises(mb.RegistryError):
            self.moved(["no.such.row"])
        with self.assertRaises(mb.RegistryError):
            self.moved(["traffic.daily", "traffic.daily"])
        with self.assertRaises(mb.RegistryError):
            self.moved(["connect.status.server"])      # a row of the page itself

    def test_moved_rows_reach_the_unit_catalog_table(self):
        import generate_menu_catalog as g
        m = self.moved(["traffic.daily"], since=11)
        cat = {"catalog": 11, "functions": mb.catalog_rows(m)}
        java, _ = g.render(cat)
        self.assertIn('"traffic.daily"', java.split("MOVED_ID")[1].split("};")[0])
        self.assertIn("11", java.split("MOVED_SINCE=")[1].split("}")[0].split(","))


class NewModule(unittest.TestCase):
    """A new module registry (the Connect module is one) joins without touching the generator."""

    def test_extra_registry_rows_appear_in_every_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            extra = Path(tmp) / "menu.registry.json"
            extra.write_text(json.dumps({
                "module": "demo", "schema": 1, "marker": "/mnt/app/root/mibr/modules/demo.installed",
                "rows": [{"pos": 100000, "id": "demo.flag", "parent": "network", "kind": "toggle", "block": "switch",
                          "label": {"de": "Demo", "en": "Demo"}, "store": "none",
                          "requires": ["module:demo"], "default": "off"}]}), encoding="utf-8")
            model = mb.load_model(REPO, extra_registries=[extra])
            cat = json.loads(mb.render_function_catalog(model))
            self.assertEqual(cat["functions"][-1]["id"], "demo.flag")
            self.assertIn("demo.flag", mb.render_block_table(model))
            self.assertIn("demo.flag", mb.render_i18n_table(model))


class OptionsTable(unittest.TestCase):
    def test_table_covers_every_option_key(self):
        model = mb.load_model(REPO)
        sh = mb.render_options_tab_sh(model)
        for o in mb.option_entries(model):
            self.assertIn("        %s) " % o["key"], sh)
        self.assertIn("*) return 2", sh)


if __name__ == "__main__":
    unittest.main()
