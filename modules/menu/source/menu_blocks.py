"""Menu blocks: per-module menu.registry.json files -> every generated menu artifact.

Source of truth: settings/registry.json (section "menu": module list, kinds, configurator_only,
static option keys) plus one modules/<module>/menu.registry.json per module. The blocks are
switch, dropdown, range and status; page/fixedpage/hint/action rows are structural pass-through.

Outputs (checked in, deterministic, `generate_catalog.py --blocks --check` fails on drift):
  tools/menu-editor/function-catalog.json   configurator catalog (also feeds MibrMenuCatalog + standard menu)
  tools/menu-editor/options.schema.json     options.conf keys of the configurator
  settings/registry.json                    "switches" array
  modules/broker/source/mibr-control/mibr_durable_switch.c   region mibr_switch_defs (C switch defs)
  modules/menu/source/java/de/mibr/hmi/MibrBlockTable.java   flat row table (Java 1.2)
  modules/menu/source/java/de/mibr/hmi/MibrI18nTable.java    key -> de/en table
  modules/broker/runtime/mibr-control/mibr-options.tab.sh    ksh option table of the options applier
"""
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
HERE = Path(__file__).resolve().parent

BLOCKS = ("switch", "dropdown", "range", "status")
STRUCT = ("page", "fixedpage", "hint", "action")
ALL_BLOCKS = BLOCKS + STRUCT
KIND_OF_BLOCK = {"switch": "toggle", "dropdown": "list", "range": ("list", "number"), "status": "status",
                 "page": "page", "fixedpage": "fixedpage", "hint": "hint", "action": "action"}
STORES = ("cas", "classic", "virtual", "none")      # or "options:<key>"
APPLY = ("live", "module-restart", "boot", "reconnect")
REQUIRES_KINDS = ("switch", "file", "capability", "module")
PROFILES = ("skoda-mu1440", "seat-mu1409", "seat-mu1447")
SWITCH_DIRS = ("navigation", "features", "cockpit")
STATES = ("OK", "STALE", "NA", "ERROR")
TMP = "/tmp/"
SOURCE_ROOTS = (TMP + "mibr-", "/fs/sda0/mib-", "/mnt/app/root/mibr/")
ID_RE = re.compile(r"^[A-Za-z0-9_.]+$")
VALUE_RE = re.compile(r"^[a-z0-9_]{1,19}$")


class RegistryError(ValueError):
    pass


def jload(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def need(cond, text):
    if not cond:
        raise RegistryError(text)


def text2(value, where):
    need(isinstance(value, dict) and set(value) == {"de", "en"} and
         all(isinstance(v, str) and v for v in value.values()), where + ": label needs non-empty de and en")


class Model:
    pass


def load_model(root=ROOT, registry_path=None, extra_registries=()):
    """Read and validate everything. `extra_registries` (paths) are added to the module list (tests)."""
    m = Model()
    m.root = Path(root)
    m.reg_path = Path(registry_path) if registry_path else m.root / "settings/registry.json"
    m.registry = jload(m.reg_path)
    menu = m.registry.get("menu")
    need(isinstance(menu, dict), "settings/registry.json has no menu section")
    m.menu = menu
    m.modules = []
    paths = [m.root / p for p in menu["registries"]] + [Path(p) for p in extra_registries]
    for p in paths:
        mod = jload(p)
        need(mod.get("schema") == 1 and isinstance(mod.get("module"), str), "%s: schema 1 and module name needed" % p)
        mod["_path"] = str(p)
        m.modules.append(mod)
    m.switches, m.rows, m.options = [], [], []
    m.notes = []
    base = {}
    for mod in m.modules:
        if "page" not in mod:
            for sw in mod.get("switches", []):
                base[sw["id"]] = sw
            for row in mod.get("rows", []):
                base["row:" + row["id"]] = row
    m.modules = [adapt_package(mod, base, m.notes) if "page" in mod else mod for mod in m.modules]
    for mod in m.modules:
        for sw in mod.get("switches", []):
            sw = dict(sw)
            sw["module"] = mod["module"]
            m.switches.append(sw)
        for row in mod.get("rows", []):
            row = dict(row)
            row["module"] = mod["module"]
            m.rows.append(row)
        for opt in mod.get("options", []):
            opt = dict(opt)
            opt["module"] = mod["module"]
            m.options.append(opt)
    m.switches.sort(key=lambda s: s["pos"])
    m.rows.sort(key=lambda r: r["pos"])
    m.options.sort(key=lambda o: o["pos"])
    m.markers = {}
    for mod in m.modules:
        if mod.get("marker"):
            m.markers[mod["module"]] = mod["marker"]
        for name, path in mod.get("marker_vocabulary", {}).items():
            m.markers.setdefault(name.split(":", 1)[1], path)
    apply_moves(m)
    apply_structure(m)
    validate(m)
    return m


PACKAGE_POS = 1300      # first row position of a module package page (above the generated module rows)


def adapt_package(mod, base, notes):
    """Module package format (modules/<m>/menu.registry.json with `page` and `rows` carrying `block`, `store`, `file`, `magic`)
    -> generator format. Rows with `configurator_id` are aliases of existing rows: checked, not duplicated.
    Every new row is flagged configurator_only: the HMI function (popup indices, long-press tile) comes with the Java wiring."""
    name = mod["module"]
    out = {"module": name, "schema": 1, "switches": [], "options": [], "rows": [],
           "marker_vocabulary": mod.get("marker_vocabulary", {}), "install_defaults": mod.get("install_defaults", {}),
           "_package": True, "_path": mod.get("_path")}
    page = mod["page"]
    pos = PACKAGE_POS
    out["rows"].append({"pos": pos, "id": page, "parent": "root", "kind": "page", "since": 10, "block": "page",
                        "label": {"de": mod.get("page_label", {}).get("de", "Connect"), "en": mod.get("page_label", {}).get("en", "Connect")},
                        "desc": {"de": "Seite der Connect-Kachel (Langdruck). Nur mit installiertem Modul.", "en": "Page of the Connect tile (long press). Only with the module installed."},
                        "requires": ["module:" + name], "profiles": list(mod.get("profiles", []))})
    opos, spos = 300, 420
    # `configurator_only` entries (registry 4d1f929e6): never a menu row of the unit. With configurator_id: alias check only; without: a row flagged
    # configurator_only (editor/configurator catalog), same generation as a menu row.
    items = [dict(r) for r in mod["rows"]] + [dict(r, _cfg=True) for r in mod.get("configurator_only", [])]
    sections = {x["id"]: x["label"] for x in mod.get("sections", [])}
    cur_section = None
    moves = []
    for r in items:
        rid = r["id"]
        cfg = r.pop("_cfg", False)
        # a row without `section` continues the section of the row before it (the registry lists the status rows last, they are diagnostics)
        sec = r.get("section", cur_section) if not cfg else None
        if not cfg and sec and sec != cur_section:
            need(sec in sections, "%s: unknown section %s" % (rid, sec))
            pos += 10
            out["rows"].append({"pos": pos, "id": page + ".section." + sec, "parent": page, "since": 10, "kind": "hint", "block": "hint",
                                "label": sections[sec], "requires": ["module:" + name], "profiles": list(mod.get("profiles", []))})
            cur_section = sec
        if r.get("block") == "status" and str(r.get("source", "")).startswith("ref:"):
            # an existing row of another module (registry: "move the existing row, not twice"): moved onto this page at this position
            pos += 10
            moves.append({"id": r["source"][4:], "pos": pos, "label": r["label"]})
            continue
        if r.get("configurator_id"):
            alias = base.get("row:" + r["configurator_id"])
            need(alias is not None, "%s: configurator_id %s is not an existing row" % (rid, r["configurator_id"]))
            sw = base.get(alias.get("switch", ""))
            if r.get("store") == "cas" and sw is not None and "file" in r:
                need(r["file"] == sw["dir"] + "/" + sw["basename"] or r["file"].endswith("google_earth_enabled"),
                     "%s: file %s differs from switch %s" % (rid, r["file"], sw["id"]))
                need(r.get("magic") in (None, sw["magic"]) or r["file"].endswith("google_earth_enabled"),
                     "%s: magic differs from switch %s" % (rid, sw["id"]))
            if "default" in r and sw is not None and r["default"] != sw["default"]:
                notes.append("default %s: module %s, existing %s (%s)" % (rid, r["default"], sw["default"], alias["id"]))
            out.setdefault("aliases", []).append({"id": rid, "row": alias["id"]})
            if cfg or r.get("menu") is False:
                continue
            # a mirror row on the page: same switch / store as the existing row, own id (like cp.wireless), module labels
            pos += 10
            mir = {k: alias[k] for k in ("kind", "block", "store", "switch", "default", "apply", "values", "values_text") if k in alias}
            mir.update({"pos": pos, "id": rid, "parent": page, "since": 10, "label": r["label"],
                        "profiles": list(r.get("profiles", mod.get("profiles", [])))})
            if "hint" in r:
                mir["desc"] = r["hint"]
            reqs = [("switch:telemetry_enabled=on" if q == "switch:telemetry=on" else q) for q in r.get("requires", [])]
            if reqs:
                mir["requires"] = reqs
            out["rows"].append(mir)
            continue
        pos += 10
        row = {"pos": pos, "id": rid, "parent": page, "since": r.get("since", 10), "block": r["block"],
               "label": r["label"], "profiles": list(r.get("profiles", mod.get("profiles", [])))}
        if "hint" in r:
            row["desc"] = r["hint"]
        if r.get("experimental"):
            row["experimental"] = True
        if cfg or r.get("menu") is False:
            row["configurator_only"] = True
        reqs = []
        for q in r.get("requires", []):
            if q == "switch:telemetry=on":
                q = "switch:telemetry_enabled=on"
            reqs.append(q)
            if q == "module:google-earth":
                reqs.append("file:/mnt/app/eso/hmi/lsd/jars/MIBR-GoogleEarthGate.jar")     # the parts live in flash; the SD marker is only state
        if reqs:
            row["requires"] = reqs
        if r["block"] == "status":
            row.update({"kind": "status", "source": r["source"], "stale_after_s": r["stale_after_s"], "map": r.get("map", {}),
                        "na_label": r["na_label"]})
        elif r["block"] == "switch":
            row.update({"kind": "toggle", "store": r["store"], "default": r["default"], "apply": r["apply"]})
            key = r["store"][8:]
            out["options"].append({"key": key, "pos": opos, "kind": "enum", "allowed": ["on", "off"], "default": r["default"]})
            opos += 10
            for extra in ("mirror_file", "default_effective", "implies"):
                if extra in r:
                    row[extra] = r[extra]
        elif r["block"] == "dropdown":
            vals = [{"v": v["v"], "de": v["de"], "en": v["en"]} for v in r["values"]]
            sid = r["id"].replace(".", "_")
            out["switches"].append({"id": sid, "pos": spos, "verb": sid.upper(), "magic": r["magic"], "dir": r["file"].split("/")[0],
                                    "basename": r["file"].split("/")[1], "type": "enum", "allowed": [v["v"] for v in vals],
                                    "default": r["default"], "c_only": True,
                                    "c_comment": ["    /* Connect module (beta9): %s. No Java switch yet (c_only); the Gate reads the file. */" % rid]})
            spos += 10
            row.update({"kind": "list", "store": "cas", "switch": sid, "values": vals, "default": r["default"], "apply": r["apply"],
                        "values_text": ", ".join(v["de"] for v in vals)})
        else:
            need(False, "%s: block %s not supported in a module package" % (rid, r["block"]))
        out["rows"].append(row)
    for r in out["rows"]:
        for tgt in r.get("implies", {}):
            need(tgt in {x["id"] for x in out["rows"]}, "%s: implies unknown row %s" % (r["id"], tgt))
    known = {r["id"] for r in out["rows"]} | {a["id"] for a in out.get("aliases", [])}
    for k in out["install_defaults"]:
        need(k in known, "install_defaults: unknown row %s" % k)
    out["configurator_only"] = []
    # `moves`: rows of ANOTHER module that move onto this package page by page assignment only (parent changes, id/switch/store stay).
    #   "moves": ["traffic.today", ...] or [{"id": "traffic.today", "pos": 1400}], optional "moves_since" (catalog version of the move, default
    #   the version of the package rows). A saved menu of an older catalog gets the row moved (not duplicated), see MibrMenuLayout.
    if mod.get("moves") or moves:
        need(isinstance(mod.get("moves", []), list), "moves: list expected")
        out["moves"] = [dict(x) if isinstance(x, dict) else {"id": x} for x in mod.get("moves", [])] + moves
        out["moves_since"] = mod.get("moves_since", 10)
        out["moves_page"] = page
    return out


def apply_moves(m):
    """Reparent the rows named in a package registry's `moves` onto its page. Without `moves` nothing changes."""
    byid = {r["id"]: r for r in m.rows}
    for mod in m.modules:
        moves = mod.get("moves")
        if not moves:
            continue
        page = mod["moves_page"]
        need(page in byid and byid[page]["kind"] == "page", "moves: page %s missing" % page)
        last = max([r["pos"] for r in m.rows if r["parent"] == page] or [byid[page]["pos"]])
        for mv in moves:
            rid = mv["id"]
            r = byid.get(rid)
            need(r is not None, "moves: unknown row %s" % rid)
            need(r["kind"] != "page" and not r.get("module") == mod["module"], "moves: %s must be a row of another module" % rid)
            need("moved" not in r, "moves: %s moved twice" % rid)
            old = r["parent"]
            need(old != page, "moves: %s is already on page %s" % (rid, page))
            used = {x["pos"] for x in m.rows}
            if "pos" in mv:
                need(mv["pos"] not in used, "moves: %s pos %s taken" % (rid, mv["pos"]))
                r["pos"] = mv["pos"]
            else:
                last += 10
                while last in used:
                    last += 1
                r["pos"] = last
            r["parent"] = page
            r["moved"] = {"since": mod["moves_since"], "from": old}
            if "label" in mv:
                r["label"] = mv["label"]
    m.rows.sort(key=lambda r: r["pos"])


def apply_structure(m):
    """Menu structure (catalog 11): `structure` of the module "menu" lists, per parent page, the ordered ids it shows.
    Rows and pages that were already in an older catalog and change the page get `moved` (saved menus follow, see MibrMenuLayout);
    new pages/rows (since >= structure.since) only get their parent and position. `labels` renames rows (id stays)."""
    spec = None
    for mod in m.modules:
        if mod.get("structure"):
            spec = mod["structure"]
    if not spec:
        return
    since = spec["since"]
    byid = {r["id"]: r for r in m.rows}
    seen = set()
    k = 0
    used = {r["pos"] for r in m.rows}
    for grp in spec["order"]:
        parent = grp["parent"]
        need(parent == "root" or (parent in byid and byid[parent]["kind"] == "page"), "structure: %s is not a page" % parent)
        for rid in grp["ids"]:
            r = byid.get(rid)
            need(r is not None, "structure: unknown row %s" % rid)
            need(rid not in seen, "structure: %s listed twice" % rid)
            seen.add(rid)
            need(rid != parent, "structure: %s under itself" % rid)
            if "moved" in r:
                continue        # already placed by a module package (`moves`, e.g. the Connect rows): the package wins
            k += 1
            pos = spec["pos_base"] + 10 * k
            need(pos not in used, "structure: pos %d taken" % pos)
            old = r["parent"]
            if old != parent:
                if r.get("since", 1) < since:
                    need("moved" not in r, "structure: %s moved twice" % rid)
                    r["moved"] = {"since": since, "from": old}
                r["parent"] = parent
            r["pos"] = pos
    for rid, lab in spec.get("labels", {}).items():
        need(rid in byid, "structure: label of unknown row %s" % rid)
        byid[rid]["label"] = lab
    m.rows.sort(key=lambda r: r["pos"])


def sw_verb(sw):
    return sw["verb"]


def sw_dir_file(sw):
    return "%s/%s" % (sw["dir"], sw["basename"])


def validate(m):
    ids, pos = set(), set()
    swids = {}
    for sw in m.switches:
        sid = sw["id"]
        need(sid not in swids, "duplicate switch id " + sid)
        swids[sid] = sw
        need(sw["dir"] in SWITCH_DIRS, "%s: dir must be one of %s" % (sid, SWITCH_DIRS))
        need(sw["type"] in ("enum", "rect"), sid + ": type enum|rect")
        if sw["type"] == "enum":
            allowed = sw["allowed"]
            need(sw["default"] in allowed, sid + ": default not in allowed")
            need(all(VALUE_RE.match(v) for v in allowed), sid + ": values must be [a-z0-9_]{1,19} (broker value buffer is 20)")
        need(re.match(r"^[A-Z0-9_]+$", sw["verb"]), sid + ": verb")
        need(re.match(r"^MIBR_[A-Z0-9_]+/1$", sw["magic"]), sid + ": magic")
    for key in ("magic", "verb"):
        vals = [s[key] for s in m.switches]
        need(len(vals) == len(set(vals)), "duplicate switch " + key)
    files = [sw_dir_file(s) for s in m.switches]
    need(len(files) == len(set(files)), "duplicate switch file")
    need(len({s["pos"] for s in m.switches}) == len(m.switches), "duplicate switch pos")
    m.swids = swids
    optkeys = {}
    for opt in m.options:
        k = opt["key"]
        need(k not in optkeys, "duplicate option key " + k)
        optkeys[k] = opt
        need(opt["kind"] in ("enum", "range", "digits"), k + ": kind enum|range|digits")
        if opt["kind"] == "enum":
            need(opt["default"] in opt["allowed"], k + ": default not allowed")
        elif opt["kind"] == "digits":
            need(str(opt["default"]).isdigit() and opt["min"] <= len(str(opt["default"])) <= opt["max"], k + ": default not min..max digits")
        else:
            need(opt["min"] <= int(opt["default"]) <= opt["max"], k + ": default outside min..max")
    m.optkeys = optkeys
    for sw in m.switches:
        if sw.get("options_export"):
            need("options_pos" in sw, sw["id"] + ": options_pos")
    rowids = {r["id"] for r in m.rows}
    need(len(rowids) == len(m.rows), "duplicate row id")
    need(len({r["pos"] for r in m.rows}) == len(m.rows), "duplicate row pos")
    for r in m.rows:
        rid = r["id"]
        need(ID_RE.match(rid), "bad row id " + rid)
        b = r["block"]
        need(b in ALL_BLOCKS, "%s: unknown block %s" % (rid, b))
        kinds = KIND_OF_BLOCK[b]
        need(r["kind"] in (kinds if isinstance(kinds, tuple) else (kinds,)), "%s: kind %s does not fit block %s" % (rid, r["kind"], b))
        need(r["parent"] == "root" or r["parent"] in rowids, "%s: unknown parent %s" % (rid, r["parent"]))
        text2(r["label"], rid)
        if "desc" in r:
            text2(r["desc"], rid + " desc")
        for p in r.get("profiles", ()):
            need(p in PROFILES, "%s: unknown profile %s" % (rid, p))
        for req in r.get("requires", ()):
            kind, _, arg = req.partition(":")
            need(kind in REQUIRES_KINDS and arg, "%s: bad requires %r" % (rid, req))
            if kind == "switch":
                name = arg.split("=")[0]
                need(name in swids or name in rowids, "%s: requires unknown switch %s" % (rid, name))
            if kind == "module":
                need(arg in m.markers, "%s: module %s has no marker" % (rid, arg))
        if b in BLOCKS:
            validate_block(m, r, swids, optkeys)
    cfg = sorted(r["id"] for r in m.rows if r.get("configurator_only"))
    need(cfg == sorted(m.menu.get("configurator_only", [])), "configurator_only list differs from the flagged rows: %s" % cfg)
    for k, v in m.menu["kinds"].items():
        text2(v, "kind " + k)


def validate_block(m, r, swids, optkeys):
    rid, b, store = r["id"], r["block"], r.get("store", "none")
    need(store in STORES or store.startswith("options:"), "%s: bad store %s" % (rid, store))
    if "apply" in r:
        need(r["apply"] in APPLY, "%s: bad apply" % rid)
    if b == "status":
        src = r["source"]
        need(src.startswith("file:") and "#" in src, rid + ": source file:<path>#<key>")
        need(src[5:].startswith(SOURCE_ROOTS), rid + ": source path outside allowed roots")
        need(isinstance(r["stale_after_s"], int) and r["stale_after_s"] >= 0, rid + ": stale_after_s")
        for k, v in r.get("map", {}).items():
            text2(v, "%s map %s" % (rid, k))
        text2(r["na_label"], rid + " na_label")
        return
    if store == "cas":
        sw = swids.get(r["switch"])
        need(sw is not None, "%s: unknown switch %s" % (rid, r.get("switch")))
        if r.get("field"):
            need(sw["type"] == "rect", rid + ": field needs a rect switch")
            return
        if b == "switch":
            need(sw["type"] == "enum" and set(sw["allowed"]) == {"on", "off"}, rid + ": switch block needs an on/off switch")
        elif b == "dropdown":
            vs = [v["v"] for v in r["values"]]
            need(len(vs) == len(set(vs)) and set(vs) == set(sw["allowed"]) or r.get("values_extra"), "%s: values differ from switch %s" % (rid, sw["id"]))
            need(r["default"] == sw["default"] if "default" in r else True, rid + ": default differs from switch")
            for v in r["values"]:
                text2({"de": v["de"], "en": v["en"]}, "%s value %s" % (rid, v["v"]))
    elif store.startswith("options:"):
        opt = optkeys.get(store[8:])
        need(opt is not None, "%s: unknown option key %s" % (rid, store))
        need(b in ("dropdown", "range", "switch"), rid + ": block for options")
        if b != "switch":
            vs = [v["v"] for v in r["values"]]
            need(str(r["default"]) in vs, "%s: default not in values" % rid)
            if opt["kind"] == "range":
                need(all(opt["min"] <= int(v) <= opt["max"] for v in vs), "%s: value outside min..max" % rid)
            elif opt["kind"] == "digits":
                need(all(v.isdigit() and opt["min"] <= len(v) <= opt["max"] for v in vs), "%s: value is not min..max digits" % rid)
            else:
                need(set(vs) <= set(opt["allowed"]), "%s: value not allowed by option" % rid)
            for v in r["values"]:
                text2({"de": v["de"], "en": v["en"]}, "%s value %s" % (rid, v["v"]))


# ------------------------------------------------------------------ renderers

def catalog_rows(m):
    out = []
    for r in m.rows:
        d = {"id": r["id"], "parent": r["parent"], "kind": r["kind"]}
        if "since" in r:
            d["since"] = r["since"]
        if "moved" in r:
            d["moved"] = r["moved"]
        d["de"], d["en"] = r["label"]["de"], r["label"]["en"]
        for k in ("values_text", "warn", "locked", "configurator_only"):
            if k in r:
                d["values" if k == "values_text" else k] = r[k]
        if "desc" in r:
            d["desc_de"], d["desc_en"] = r["desc"]["de"], r["desc"]["en"]
        out.append(d)
    return out


def render_function_catalog(m):
    cat = {"schema": "mibr-menu-catalog/1", "catalog": m.menu["catalog"], "kinds": m.menu["kinds"],
           "functions": catalog_rows(m)}
    return json.dumps(cat, indent=0, ensure_ascii=False) + "\n"


def switch_registry_entries(m):
    out = []
    for sw in m.switches:
        e = {"id": sw["id"], "magic": sw["magic"], "format": "cas", "basename": sw["basename"], "type": sw["type"]}
        if sw["type"] == "enum":
            e["allowed"] = list(sw["allowed"])
        e.update({"default": sw["default"], "get_op": sw["verb"] + "_GET", "set_op": sw["verb"] + "_SET",
                  "storage_group": sw.get("storage_group", "broker." + sw["id"]), "writer": "broker"})
        out.append(e)
    return out


def render_registry(m):
    reg = json.loads(json.dumps(m.registry))
    reg["switches"] = switch_registry_entries(m)
    return json.dumps(reg, indent=2, ensure_ascii=False) + "\n"


C_BEGIN = "/* BEGIN GENERATED mibr_switch_defs (modules/<module>/menu.registry.json via generate_catalog.py --blocks; do not edit) */\n"
C_END = "/* END GENERATED mibr_switch_defs */\n"


def render_c_region(m):
    out = ["const struct mibr_switch_def mibr_switch_defs[MIBR_SWITCH_COUNT]={\n"]
    for sw in m.switches:
        for line in sw.get("c_comment", []):
            out.append(line + "\n")
        vals = '"%s"' % "|".join(sw["allowed"]) if sw["type"] == "enum" else "NULL"
        verb = sw["verb"]
        out.append('    {"%s",%s,"%s",MIBR_CONFIG_DIR "/%s/%s","%s_GET","%s_SET","%s",\n' % (
            sw["magic"], vals, sw["default"], sw["dir"], sw["basename"], verb, verb, sw["id"]))
        out.append('     "MIBR_V3_HOST_%s_PATH","%smibr-%s-readonly.conf"},\n' % (verb, TMP, verb.lower().replace("_", "-")))
    out.append("};\n")
    return "".join(out)


def splice_c(text, region):
    """Replace the generated region (or, the first time, the hand-written table) of mibr_durable_switch.c."""
    if C_BEGIN in text:
        a, b = text.index(C_BEGIN), text.index(C_END) + len(C_END)
    else:
        a = text.index("const struct mibr_switch_def mibr_switch_defs[MIBR_SWITCH_COUNT]={")
        b = text.index("\n};\n", a) + 4
    return text[:a] + C_BEGIN + region + C_END + text[b:]


def jstr(value):
    return json.dumps(value, ensure_ascii=True)


def jarr(name, values, typ="String"):
    return " static final %s[] %s={\n  %s\n };\n" % (typ, name, ",\n  ".join(values))


def row_values(r):
    return [v["v"] for v in r.get("values", [])]


def block_rows(m):
    return [r for r in m.rows if r["block"] in BLOCKS]


def render_block_table(m):
    rows = block_rows(m)
    s = ["/* Generated from modules/<module>/menu.registry.json by generate_catalog.py --blocks. Do not edit. */\n",
         "package de.mibr.hmi;\n\n/** Flat row and switch table of the menu blocks (Java 1.2: arrays only, no parser on the unit). */\n",
         "final class MibrBlockTable {\n private MibrBlockTable(){}\n"]
    s.append(jarr("IDS", [jstr(r["id"]) for r in rows]))
    s.append(jarr("BLOCK", [jstr(r["block"]) for r in rows]))
    s.append(jarr("PAGE", [jstr(r["parent"]) for r in rows]))
    s.append(jarr("STORE", [jstr(r.get("store", "none")) for r in rows]))
    s.append(jarr("TARGET", [jstr(r.get("switch") or (r["store"][8:] if r.get("store", "").startswith("options:") else "")) for r in rows]))
    s.append(jarr("DEFAULT", [jstr(str(r.get("default", ""))) for r in rows]))
    s.append(jarr("VALUES", [jstr("|".join(row_values(r))) for r in rows]))
    s.append(jarr("VALUES_DE", [jstr("|".join(v["de"] for v in r.get("values", []))) for r in rows]))
    s.append(jarr("VALUES_EN", [jstr("|".join(v["en"] for v in r.get("values", []))) for r in rows]))
    s.append(jarr("APPLY", [jstr(r.get("apply", "live")) for r in rows]))
    s.append(jarr("REQUIRES", [jstr(";".join(r.get("requires", []))) for r in rows]))
    s.append(jarr("PROFILES", [jstr(",".join(r.get("profiles", []))) for r in rows]))
    s.append(jarr("SOURCE", [jstr(r.get("source", "")) for r in rows]))
    s.append(" static final int[] STALE_AFTER_S={%s};\n" % ",".join(str(r.get("stale_after_s", -1)) for r in rows))
    s.append(" static final boolean[] CONFIGURATOR_ONLY={%s};\n" % ",".join("true" if r.get("configurator_only") else "false" for r in rows))
    s.append(jarr("SW_ID", [jstr(x["id"]) for x in m.switches]))
    s.append(jarr("SW_VERB", [jstr(x["verb"]) for x in m.switches]))
    s.append(jarr("SW_FILE", [jstr("/mnt/app/root/mibr/config/" + sw_dir_file(x)) for x in m.switches]))
    s.append(jarr("SW_MAGIC", [jstr(x["magic"]) for x in m.switches]))
    s.append(jarr("SW_VALUES", [jstr("|".join(x["allowed"]) if x["type"] == "enum" else "") for x in m.switches]))
    s.append(jarr("SW_DEFAULT", [jstr(x["default"]) for x in m.switches]))
    s.append(jarr("OPT_KEY", [jstr(o["key"]) for o in m.options]))
    s.append(jarr("OPT_DEFAULT", [jstr(str(o["default"])) for o in m.options]))
    s.append(" static final int[] OPT_MIN={%s};\n" % ",".join(str(o.get("min", 0)) for o in m.options))
    s.append(" static final int[] OPT_MAX={%s};\n" % ",".join(str(o.get("max", 0)) for o in m.options))
    s.append(" /** Row index of an id, or -1. */\n static int row(String id){for(int i=0;i<IDS.length;i++)if(IDS[i].equals(id))return i;return -1;}\n")
    s.append(" /** Switch index of a capability (switch id), or -1. */\n static int sw(String id){for(int i=0;i<SW_ID.length;i++)if(SW_ID[i].equals(id))return i;return -1;}\n")
    s.append("}\n")
    return "".join(s)


def i18n_entries(m):
    e = {"common.on": ("Ein", "On"), "common.off": ("Aus", "Off")}
    for k, v in m.menu.get("status_labels", {}).items():
        e["status." + k] = (v["de"], v["en"])
    for r in m.rows:
        e[r["id"]] = (r["label"]["de"], r["label"]["en"])
        if "hint" in r:
            e[r["id"] + ".hint"] = (r["hint"]["de"], r["hint"]["en"])
        for v in r.get("values", []):
            e["%s.v.%s" % (r["id"], v["v"])] = (v["de"], v["en"])
        for k, v in r.get("map", {}).items():
            e["%s.st.%s" % (r["id"], k)] = (v["de"], v["en"])
        if "na_label" in r:
            e[r["id"] + ".na"] = (r["na_label"]["de"], r["na_label"]["en"])
    return dict(sorted(e.items()))


def render_i18n_table(m):
    e = i18n_entries(m)
    s = ["/* Generated from modules/<module>/menu.registry.json by generate_catalog.py --blocks. Do not edit. */\n",
         "package de.mibr.hmi;\n\n/** key -> {de, en}; keys are sorted. Code asks MibrI18n.t(key). */\n",
         "final class MibrI18nTable {\n private MibrI18nTable(){}\n"]
    s.append(jarr("KEYS", [jstr(k) for k in e]))
    s.append(jarr("DE", [jstr(v[0]) for v in e.values()]))
    s.append(jarr("EN", [jstr(v[1]) for v in e.values()]))
    s.append("}\n")
    return "".join(s)


def option_entries(m):
    ents = []
    for o in m.menu.get("options_static", []):
        ents.append(dict(o))
    for o in m.options:
        ents.append(dict(o))
    for sw in m.switches:
        if sw.get("options_export"):
            ents.append({"key": sw["id"], "kind": "enum", "allowed": list(sw["allowed"]), "default": sw["default"],
                         "pos": sw["options_pos"]})
    ents.sort(key=lambda o: o["pos"])
    keys = [o["key"] for o in ents]
    need(len(keys) == len(set(keys)), "duplicate options.conf key")
    return ents


def render_options_schema(m):
    out = {"schema": "mibr-options-schema/1", "magic": m.menu["options_file"]["magic"], "keys": []}
    for o in option_entries(m):
        e = {"key": o["key"], "kind": o["kind"]}
        if o["kind"] == "enum":
            e["allowed"] = o["allowed"]
        elif o["kind"] in ("range", "digits"):
            e["min"], e["max"] = o["min"], o["max"]
        e["default"] = str(o["default"])
        if o.get("editor") is False:
            e["editor"] = False
        out["keys"].append(e)
    return json.dumps(out, indent=1, ensure_ascii=False) + "\n"


def render_options_tab_sh(m):
    of = m.menu["options_file"]
    s = ["# Generated from modules/<module>/menu.registry.json by generate_catalog.py --blocks. Do not edit.\n",
         "# Option table of mibr-options.lib.sh: every key options.conf may carry and the values it accepts.\n",
         "MIBR_OPT_MAGIC=%s\n" % of["magic"],
         "MIBR_OPT_MAX_BYTES=%d\n" % of["max_bytes"],
         "# mibr_opt_check KEY VALUE: 0 = valid, 1 = invalid value, 2 = unknown key (shell builtins only)\n",
         "mibr_opt_check(){\n    case \"$1\" in\n"]
    for o in option_entries(m):
        key = o["key"]
        if o["kind"] == "enum":
            s.append('        %s) case "$2" in %s) return 0 ;; esac; return 1 ;;\n' % (key, "|".join(o["allowed"])))
        elif o["kind"] == "range":
            s.append('        %s) mibr_opt_range "$2" %d %d; return $? ;;\n' % (key, o["min"], o["max"]))
        elif o["kind"] == "digits":
            s.append('        %s) mibr_opt_digits "$2" %d %d; return $? ;;\n' % (key, o["min"], o["max"]))
        else:
            s.append('        %s) mibr_opt_token "$2"; return $? ;;\n' % key)
    s.append("        *) return 2 ;;\n    esac\n}\n")
    s.append("MIBR_OPT_KEYS=\"%s\"\n" % " ".join(o["key"] for o in option_entries(m)))
    return "".join(s)


def outputs(m):
    """relative path -> text of every generated file (the C file and registry are spliced by the caller)."""
    from generate_menu_catalog import render as render_menu
    cat_text = render_function_catalog(m)
    java, standard = render_menu(json.loads(cat_text))
    return {
        "tools/menu-editor/function-catalog.json": cat_text,
        "tools/menu-editor/standard-menu.txt": standard,
        "modules/menu/source/java/de/mibr/hmi/MibrMenuCatalog.java": java,
        "tools/menu-editor/options.schema.json": render_options_schema(m),
        "settings/registry.json": render_registry(m),
        "modules/menu/source/java/de/mibr/hmi/MibrBlockTable.java": render_block_table(m),
        "modules/menu/source/java/de/mibr/hmi/MibrI18nTable.java": render_i18n_table(m),
        "modules/broker/runtime/mibr-control/mibr-options.tab.sh": render_options_tab_sh(m),
        "modules/broker/source/mibr-control/mibr_durable_switch.c": None,   # spliced
    }


def run(root=ROOT, check=False, extra_registries=()):
    import sys
    sys.path.insert(0, str(HERE))
    m = load_model(root, extra_registries=extra_registries)
    outs = outputs(m)
    root = Path(root)
    cpath = "modules/broker/source/mibr-control/mibr_durable_switch.c"
    outs[cpath] = splice_c((root / cpath).read_text(encoding="utf-8"), render_c_region(m))
    header = (root / "modules/broker/source/mibr-control/mibr_durable_switch.h").read_text(encoding="utf-8")
    need("#define MIBR_SWITCH_COUNT %du" % len(m.switches) in header, "MIBR_SWITCH_COUNT in mibr_durable_switch.h differs from %d switches" % len(m.switches))
    drift = []
    for rel, text in outs.items():
        p = root / rel
        cur = p.read_text(encoding="utf-8") if p.exists() else None
        if cur != text:
            drift.append(rel)
            if not check:
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text(text, encoding="utf-8", newline="\n")
    return m, drift
