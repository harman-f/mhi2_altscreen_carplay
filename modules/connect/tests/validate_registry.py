#!/usr/bin/env python3
"""Validiert menu.registry.json gegen MENU_BLOCKS_CONCEPT (Abschnitt 2/3/7) und die BETA9-Schnittstelle. Nur Standardbibliothek."""
import json, re, sys

path = sys.argv[1] if len(sys.argv) > 1 else "menu.registry.json"
errs, n_ok = [], 0
def chk(cond, msg):
    global n_ok
    if cond: n_ok += 1
    else: errs.append(msg)

reg = json.load(open(path, encoding="utf-8"))
BLOCKS = {"switch", "dropdown", "range", "status"}
KNOWN_PROFILES = {"skoda-mu1440"}
REQ_PREFIX = set(reg.get("requires_vocabulary", []))
chk(REQ_PREFIX == {"module", "switch", "file", "capability"}, "requires_vocabulary muss module/switch/file/capability sein")
APPLY = {"live", "module-restart", "boot", "reconnect"}
rows = reg["rows"]
ids = [r.get("id") for r in rows]
chk(len(ids) == len(set(ids)), "doppelte IDs: %s" % [i for i in ids if ids.count(i) > 1])
refs = {r["id"] for r in reg.get("references", [])}
chk(refs.isdisjoint(ids), "references und rows ueberlappen: %s" % (refs & set(ids)))
markers = reg.get("marker_vocabulary", {})
chk(reg.get("module_marker") == markers.get("module:connect"), "module_marker != marker_vocabulary[module:connect]")
chk(all(p in KNOWN_PROFILES for p in reg.get("profiles", [])), "unbekanntes Profil im Kopf")
VAL = re.compile(r"^[a-z0-9]{1,10}$")
files, magics, stores = [], [], []
for r in rows:
    i = r.get("id", "?")
    for f in ("id", "block", "page"):
        chk(f in r, "%s: Pflichtfeld %s fehlt" % (i, f))
    b = r.get("block")
    chk(b in BLOCKS, "%s: Blocktyp %r unbekannt" % (i, b))
    chk(re.match(r"^[a-z0-9_]+(\.[a-z0-9_]+)+$", i), "%s: ID-Schema" % i)
    # nav.destinations_ha (since 11) is a navigation switch: it lives on the nav_main page
    # and mirrors its value into a file; every other row belongs to the connect page.
    chk(r.get("page") == (("nav_main") if i == "nav.destinations_ha" else reg["page"]), "%s: page != %s" % (i, reg["page"]))
    chk(set(r.get("profiles", reg["profiles"])) <= KNOWN_PROFILES, "%s: Profil" % i)
    lab = r.get("label", {})
    chk(lab.get("de") and lab.get("en"), "%s: label de/en fehlt" % i)
    if "hint" in r:
        chk(r["hint"].get("de") and r["hint"].get("en"), "%s: hint de/en" % i)
    for q in r.get("requires", []):
        m = re.match(r"^(module|switch|file|capability):(.+)$", q)
        chk(m is not None, "%s: requires %r Syntax" % (i, q))
        if not m: continue
        k, v = m.groups()
        if k == "module":
            chk(q in markers, "%s: requires %s ohne Marker im marker_vocabulary" % (i, q))
        elif k == "switch":
            name = v.split("=")[0]; val = v.split("=")[1] if "=" in v else None
            chk(name in ids or name in refs, "%s: requires %s verweist auf unbekannten Schalter" % (i, q))
            chk(val in ("on", "off"), "%s: requires %s Wert" % (i, q))
        elif k == "file":
            chk(v.startswith("/"), "%s: file: absolut" % i)
    if b == "status":
        chk((isinstance(r.get("map"), dict) and r["map"]) or r.get("format") == "count_of_limit", "%s: status ohne map/format" % i)
        chk(r.get("na_label", {}).get("de") and r["na_label"].get("en"), "%s: na_label de/en" % i)
        chk(re.match(r"^(file:/tmp/mibr-[a-z.\-]+#[a-z]+|file:/fs/sda0/mib-telemetry/state/[a-z\-]+\.json#[a-z_]+|ref:traffic\.(today|month|pause))$", r.get("source", "")), "%s: source Format/erlaubte Wurzel (/tmp/mibr-*)" % i)
        for k, v in r.get("map", {}).items():
            chk(VAL.match(k), "%s: map-Schluessel %r Zeichensatz" % (i, k))
            chk(v.get("de") and v.get("en"), "%s: map[%s] de/en" % (i, k))
        chk("store" not in r, "%s: status darf kein store haben" % i)
        continue
    # schreibende Zeilen
    chk("default" in r, "%s: default fehlt" % i)
    chk(r.get("apply") in APPLY, "%s: apply %r" % (i, r.get("apply")))
    st = r.get("store", "")
    if st == "cas":
        stores.append(i)
        chk(r.get("file"), "%s: cas ohne file" % i)
        chk(r.get("magic") or r.get("marker_file"), "%s: cas ohne magic (oder marker_file)" % i)
        if r.get("file"): files.append(r["file"])
        if r.get("magic"):
            magics.append(r["magic"]); chk(re.match(r"^MIBR_[A-Z_]+/1$", r["magic"]), "%s: magic Format" % i)
    else:
        m = re.match(r"^options:([a-z0-9_]+)$", st)
        chk(m is not None, "%s: store %r (cas oder options:<key>)" % (i, st))
        if m: stores.append(m.group(1))
    # Wertebereich
    if b == "switch":
        chk(r["default"] in ("on", "off"), "%s: switch-default %r" % (i, r["default"]))
    elif b == "dropdown":
        vals = r.get("values", [])
        chk(len(vals) >= 2, "%s: dropdown braucht values" % i)
        vs = [v["v"] for v in vals]
        chk(len(vs) == len(set(vs)), "%s: doppelte values" % i)
        chk(all(VAL.match(v["v"]) and v.get("de") and v.get("en") for v in vals), "%s: values Zeichensatz/Label" % i)
        chk(r["default"] in vs, "%s: default %r nicht in values" % (i, r["default"]))
    elif b == "range":
        vs = r.get("values")
        if vs: chk(r["default"] in vs, "%s: default nicht in values" % i)
        else: chk(r["min"] <= r["default"] <= r["max"], "%s: default ausserhalb min/max" % i)
    for u in r.get("uses", []):
        chk(u in refs, "%s: uses %s nicht unter references" % (i, u))
    if r.get("mirror_file"): chk(r["mirror_file"].startswith("/mnt/app/root/mibr/"), "%s: mirror_file Wurzel" % i)
chk(len(files) == len(set(files)), "doppelte file-Pfade")
chk(len(magics) == len(set(magics)), "doppelte magic")
chk(len(stores) == len(set(stores)), "doppelte Speicherorte/Optionsschluessel")
# AUFTRAG-Standardwerte
exp = {"connect.local_server": "off", "connect.hosts_redirect": "off", "connect.nossl": "off", "connect.wizard_filter": "off",
       }
by = {r["id"]: r for r in rows}
for k, v in exp.items():
    chk(k in by and by[k].get("default") == v, "%s: Standard soll %s sein" % (k, v))
# Owner 2026-12-09: nichts doppelt -> Dienst-Schalter nur im Konfigurator, nicht auf der Langdruck-Seite
co = {c["id"]: c for c in reg.get("configurator_only", [])}
for k, v in {"traffic.live": "on", "fuel.online": "on", "streetview.enabled": "on", "earth.enabled": "on", "navi.quick": "off"}.items():
    chk(k not in by, "%s darf nicht auf der Seite stehen" % k)
    chk(k in co and co[k].get("menu") is False, "%s muss configurator_only mit menu=false sein" % k)
chk({"quota.here.today", "quota.here.month", "quota.here.pause", "diag.here", "diag.fuel", "diag.google"} <= set(ids), "Kontingent-/Diagnosezeilen fehlen")
for r in rows:
    if r["id"] == "nav.destinations_ha": continue  # nav_main row, no connect section
    chk(r.get("section") in ("server", "kontingente", "diagnose"), "%s: section fehlt/ungueltig" % r["id"])
chk({"connect.status.server", "connect.status.registration", "connect.status.error", "connect.restart_hint"} <= set(ids), "Statuszeilen fehlen")
for k in ("connect.local_server", "connect.hosts_redirect", "connect.nossl", "connect.wizard_filter"):
    chk(by[k]["store"].startswith("options:"), "%s: store muss options:<key> sein" % k)
chk(by["connect.local_server"]["store"] == "options:telemetry_connect_server" and by["connect.hosts_redirect"]["store"] == "options:connect_hosts" and by["connect.wizard_filter"]["store"] == "options:connect_wizard_filter", "Options-Schluessel laut AUFTRAG")
# keine IDs aus Konfigurator doppelt: Zeilen duerfen nur ueber configurator_id auf Bestehendes zeigen, references sind keine rows
for r in rows:
    if "configurator_id" in r: chk(re.match(r"^[a-z.]+$", r["configurator_id"]), "%s: configurator_id Format" % r["id"])
print("Zeilen: %d, Pruefungen ok: %d, Fehler: %d" % (len(rows), n_ok, len(errs)))
for e in errs: print("FAIL", e)
print("RESULT: %s" % ("PASS" if not errs else "FAIL"))
sys.exit(1 if errs else 0)
