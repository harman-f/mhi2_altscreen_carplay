#!/usr/bin/env python3
"""Maintenance tool for i18n/configurator.json, the translation table of the two HTML configurators.

The German and English texts live in the editors (S18, HELP, ROOTSTD, brand notes) and in the embedded menu catalog
(<script id="catalogData">, generated from modules/*/menu.registry.json and not touched here). All further languages
live only in i18n/configurator.json and are embedded into both pages as <script type="application/json" id="i18nData">.

  build_configurator_i18n.py            extract en/de from the editors, keep other languages, embed into both pages
  build_configurator_i18n.py --extract  only update i18n/configurator.json
  build_configurator_i18n.py --embed    only update the embedded copies from i18n/configurator.json
  build_configurator_i18n.py --check    CI mode, writes nothing: embedded copies equal the file, en/de equal the editors
  build_configurator_i18n.py --accept-all   after re-translating: refresh the stored en hashes, clear the stale list

Key scheme (keys are language neutral):
  ui.<S18 key>            editor UI texts           help.<n>.title / help.<n>.p<m>   quick manual (n, m from 1)
  root.title              title of the root level   brand.note                       note for brands without a look
  fn.<id>.title|desc|values   catalog functions     kind.<kind>                      catalog entry kinds
A text that differs between the two editors is stored once per editor: the key of the configurator page gets the
suffix ".nav" in the file and is embedded under the plain key.

Stale translations: the file stores a hash of the English text per key (`en_hash`). If the English text of an editor
changes, the translations of that key are kept and the key is listed in `stale` until it is translated again.
"""
import hashlib
import json
import os
import re
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
CONFIG = os.path.join("i18n", "configurator.json")
EDITOR_DIR = os.path.join("tools", "menu-editor")
PAGES = ("mibr-menu-editor.html", "mibr-menu-editor-nav-views-mockup.html")
VARIANT = {"mibr-menu-editor.html": "", "mibr-menu-editor-nav-views-mockup.html": ".nav"}
SCHEMA = "mibr-i18n/1"
BASE_LANGS = ("en", "de")
EXTRA_LANGS = ("fr", "it", "nl", "pl", "cs", "sk", "hu", "sl")
LANG_NAMES = {"de": "Deutsch", "en": "English", "fr": "Français", "it": "Italiano", "nl": "Nederlands", "pl": "Polski",
              "cs": "Čeština", "sk": "Slovenčina", "hu": "Magyar", "sl": "Slovenščina"}
MACHINE_NOTE = ("Additional languages (everything except en and de) are machine translations and have not been "
                "reviewed by native speakers.")
SCRIPT_RE = re.compile(r'<script type="application/json" id="i18nData">.*?</script>', re.S)
CATALOG_RE = re.compile(r'<script type="application/json" id="catalogData">(.*?)</script>', re.S)


# ---------------------------------------------------------------- JavaScript literal parser (strings only)

_WS = re.compile(r"\s*")
_STR = re.compile(r'"(?:[^"\\]|\\.)*"')
_IDENT = re.compile(r"[A-Za-z_$][\w$]*")


def _parse(text, pos):
    pos = _WS.match(text, pos).end()
    ch = text[pos]
    if ch == '"':
        m = _STR.match(text, pos)
        return json.loads(m.group(0)), m.end()
    if ch in "{[":
        close = "}" if ch == "{" else "]"
        obj, pos = ({}, pos + 1) if ch == "{" else ([], pos + 1)
        while True:
            pos = _WS.match(text, pos).end()
            if text[pos] == close:
                return obj, pos + 1
            if ch == "{":
                m = _STR.match(text, pos)
                if m:
                    key = json.loads(m.group(0))
                else:
                    m = _IDENT.match(text, pos)
                    key = m.group(0)
                pos = _WS.match(text, m.end()).end()
                if text[pos] != ":":
                    raise ValueError("expected ':' near %r" % text[pos:pos + 30])
                val, pos = _parse(text, pos + 1)
                obj[key] = val
            else:
                val, pos = _parse(text, pos)
                obj.append(val)
            pos = _WS.match(text, pos).end()
            if text[pos] == ",":
                pos += 1
    raise ValueError("unsupported literal near %r" % text[pos:pos + 30])


def literal_after(text, marker):
    start = text.find(marker)
    if start < 0:
        raise ValueError("%s not found" % marker)
    return _parse(text, start + len(marker))[0]


# ---------------------------------------------------------------- reading the editors

def read_text(path):
    with open(path, encoding="utf-8", newline="") as fh:
        return fh.read()


def page_sources(text):
    """All German/English texts of one page as {key: {"de":..., "en":...}}."""
    out = {}

    def put(key, de, en):
        if key in out and out[key] != {"de": de, "en": en}:
            raise ValueError("duplicate key %s" % key)
        out[key] = {"de": de, "en": en}

    s18 = literal_after(text, "var S18=")
    for k in s18["en"]:
        put("ui." + k, s18["de"][k], s18["en"][k])
    help_ = literal_after(text, "var HELP=")
    for n, (sde, sen) in enumerate(zip(help_["de"], help_["en"]), 1):
        if len(sde[1]) != len(sen[1]):
            raise ValueError("HELP section %d: paragraph counts differ" % n)
        if sen[0] != "KINDS":
            put("help.%d.title" % n, sde[0], sen[0])
        for m, (pde, pen) in enumerate(zip(sde[1], sen[1]), 1):
            put("help.%d.p%d" % (n, m), pde, pen)
    root = literal_after(text, "var ROOTSTD=")
    put("root.title", root["de"], root["en"])
    notes = {(n["de"], n["en"]) for n in re.findall(r"note:(\{de:\"(?:[^\"\\]|\\.)*\",en:\"(?:[^\"\\]|\\.)*\"\})", text)
             for n in [_parse(n, 0)[0]]}
    if len(notes) != 1:
        raise ValueError("expected exactly one distinct brand note, found %d" % len(notes))
    de, en = next(iter(notes))
    put("brand.note", de, en)
    m = CATALOG_RE.search(text)
    if not m:
        raise ValueError("no embedded catalogData")
    cat = json.loads(m.group(1))
    for kind, v in cat["kinds"].items():
        put("kind." + kind, v["de"], v["en"])
    for f in cat["functions"]:
        put("fn.%s.title" % f["id"], f["de"], f["en"])
        if "desc_en" in f:
            put("fn.%s.desc" % f["id"], f["desc_de"], f["desc_en"])
        if "values" in f:
            # a catalog without values_en: the English list is authored in the translation file (en is None here)
            put("fn.%s.values" % f["id"], f["values"], f.get("values_en"))
    return out


def extract(root):
    """Merge the sources of both pages. Returns (strings, page_maps): page_maps[page] = {page key: file key}.
    A source en of None means the editors have no English text for that key (only fn.*.values)."""
    strings, maps = {}, {}
    for name in PAGES:
        src = page_sources(read_text(os.path.join(root, EDITOR_DIR, name)))
        mp = maps[name] = {}
        for key, val in src.items():
            fkey = key
            if key in strings and strings[key] != val:
                fkey = key + VARIANT[name]
                if not VARIANT[name] or (fkey in strings and strings[fkey] != val):
                    raise ValueError("conflicting texts for %s in %s" % (key, name))
            strings.setdefault(fkey, val)
            mp[key] = fkey
    return strings, maps


def keys_without_en(strings):
    """File keys whose English text is not in the editors; the English text is then embedded as well."""
    return {k for k, v in strings.items() if v["en"] is None}


# ---------------------------------------------------------------- the translation file

def en_hash(text):
    return hashlib.sha1(text.encode("utf-8")).hexdigest()[:10]


def load_config(root):
    path = os.path.join(root, CONFIG)
    if not os.path.exists(path):
        return None
    with open(path, encoding="utf-8") as fh:
        return json.load(fh)


def merge_config(old, strings, accept_all=False):
    """New config object: en/de from the editors, other languages and hashes kept from the old file."""
    old_strings = (old or {}).get("strings", {})
    old_hash = (old or {}).get("en_hash", {})
    out_strings, hashes, stale = {}, {}, []
    for key in sorted(strings, key=sort_key):
        prev = old_strings.get(key, {})
        en = strings[key]["en"] or prev.get("en") or strings[key]["de"]
        entry = {"en": en, "de": strings[key]["de"]}
        for lang in EXTRA_LANGS:
            if prev.get(lang):
                entry[lang] = prev[lang]
        # keys without an editor English text (fn.*.values) are tracked through the German source
        h = en_hash(entry["en"] if strings[key]["en"] is not None else entry["de"])
        if accept_all or key not in old_hash:
            hashes[key] = h
        else:
            hashes[key] = old_hash[key]
            if old_hash[key] != h and any(l in entry for l in EXTRA_LANGS):
                stale.append(key)
        out_strings[key] = entry
    return {
        "schema": SCHEMA,
        "module": "configurator",
        "languages": list(BASE_LANGS) + list(EXTRA_LANGS),
        "machine_translated": list(EXTRA_LANGS),
        "note": MACHINE_NOTE,
        "stale": stale,
        "en_hash": hashes,
        "strings": out_strings,
    }


def sort_key(key):
    parts = re.split(r"(\d+)", key)
    return [int(p) if p.isdigit() else p for p in parts]


def dump_config(cfg):
    lines = ["{"]
    for field in ("schema", "module", "languages", "machine_translated", "note", "stale"):
        lines.append("  %s: %s," % (json.dumps(field), json.dumps(cfg[field], ensure_ascii=False)))
    lines.append('  "en_hash": {')
    items = list(cfg["en_hash"].items())
    for i, (k, v) in enumerate(items):
        lines.append("    %s: %s%s" % (json.dumps(k), json.dumps(v), "," if i + 1 < len(items) else ""))
    lines.append("  },")
    lines.append('  "strings": {')
    items = list(cfg["strings"].items())
    for i, (k, v) in enumerate(items):
        lines.append("    %s: %s%s" % (json.dumps(k), json.dumps(v, ensure_ascii=False), "," if i + 1 < len(items) else ""))
    lines.append("  }")
    lines.append("}")
    return "\n".join(lines) + "\n"


def write_text(path, text):
    with open(path, "w", encoding="utf-8", newline="") as fh:
        fh.write(text)


# ---------------------------------------------------------------- embedding

def embedded_block(cfg, pagemap, newline, noen):
    """The <script> element for one page: only the extra languages and only keys the page uses."""
    langs = [l for l in cfg["languages"] if l not in BASE_LANGS]
    rows = []
    for pkey, fkey in pagemap.items():
        entry = cfg["strings"].get(fkey, {})
        sub = {l: entry[l] for l in langs if entry.get(l)}
        if fkey in noen and entry.get("en"):
            sub["en"] = entry["en"]
        if sub:
            rows.append((pkey, sub))
    rows.sort(key=lambda r: sort_key(r[0]))
    body = ["{" + '"languages":' + json.dumps(langs, ensure_ascii=False) + ',"strings":{']
    for i, (k, v) in enumerate(rows):
        body.append(json.dumps(k) + ":" + json.dumps(v, ensure_ascii=False, separators=(",", ":")) + ("," if i + 1 < len(rows) else ""))
    body.append("}}")
    text = newline.join(body).replace("</", "<\\/").replace("<!--", "<\\!--")
    return '<script type="application/json" id="i18nData">' + text + "</script>"


def newline_of(text):
    return "\r\n" if "\r\n" in text else "\n"


def embed_into(text, block):
    if SCRIPT_RE.search(text):
        return SCRIPT_RE.sub(lambda m: block, text, count=1)
    m = CATALOG_RE.search(text)
    if not m:
        raise ValueError("no catalogData script to anchor the i18n data")
    return text[:m.end()] + newline_of(text) + block + text[m.end():]


# ---------------------------------------------------------------- check

def check(root):
    """Returns (errors, warnings)."""
    errors, warnings = [], []
    cfg = load_config(root)
    if cfg is None:
        return ["%s is missing" % CONFIG], warnings
    try:
        strings, maps = extract(root)
    except (ValueError, KeyError) as exc:
        return ["cannot read editor sources: %s" % exc], warnings
    cs = cfg.get("strings", {})
    for key, val in sorted(strings.items(), key=lambda kv: sort_key(kv[0])):
        entry = cs.get(key)
        if entry is None:
            errors.append("%s: key %s is in the editors but not in the file (run build_configurator_i18n.py)" % (CONFIG, key))
            continue
        for lang in BASE_LANGS:
            if val[lang] is not None and entry.get(lang) != val[lang]:
                errors.append("%s: %s.%s differs from the editor source (run build_configurator_i18n.py)" % (CONFIG, key, lang))
    for key in sorted(set(cs) - set(strings)):
        errors.append("%s: key %s is not used by any editor (run build_configurator_i18n.py)" % (CONFIG, key))
    for key in cfg.get("stale", []):
        warnings.append("%s: translations of %s are stale (English text changed)" % (CONFIG, key))
    for name in PAGES:
        rel = os.path.join(EDITOR_DIR, name)
        text = read_text(os.path.join(root, rel))
        want = embedded_block(cfg, maps[name], newline_of(text), keys_without_en(strings))
        m = SCRIPT_RE.search(text)
        if not m:
            errors.append("%s: no embedded i18nData (run build_configurator_i18n.py)" % rel)
        elif m.group(0) != want:
            errors.append("%s: embedded i18nData differs from %s (run build_configurator_i18n.py)" % (rel, CONFIG))
    return errors, warnings


def run(root, do_extract, do_embed, accept_all):
    old = load_config(root)
    strings, maps = extract(root)
    cfg = merge_config(old, strings, accept_all) if do_extract else old
    if do_extract:
        write_text(os.path.join(root, CONFIG), dump_config(cfg))
    if do_embed:
        for name in PAGES:
            path = os.path.join(root, EDITOR_DIR, name)
            text = read_text(path)
            new = embed_into(text, embedded_block(cfg, maps[name], newline_of(text), keys_without_en(strings)))
            if new != text:
                write_text(path, new)
    return cfg


def main(argv):
    args = [a for a in argv[1:] if not a.startswith("--")]
    flags = {a for a in argv[1:] if a.startswith("--")}
    root = os.path.abspath(args[0]) if args else ROOT
    if "--check" in flags:
        errors, warnings = check(root)
        for w in warnings:
            print("WARNING " + w)
        for e in errors:
            print("ERROR " + e)
        print("CONFIGURATOR_I18N_CHECK=%s errors=%d warnings=%d" % ("FAIL" if errors else "PASS", len(errors), len(warnings)))
        return 1 if errors else 0
    only_extract, only_embed = "--extract" in flags, "--embed" in flags
    cfg = run(root, not only_embed, not only_extract, "--accept-all" in flags)
    print("keys=%d stale=%d" % (len(cfg["strings"]), len(cfg["stale"])))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
