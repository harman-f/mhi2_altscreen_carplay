#!/usr/bin/env python3
"""Completeness check for the user-visible texts (German + English are mandatory, English is the fallback).

Checks (exit status 1 if any error is found, warnings never fail the run):
  * modules/*/menu.registry.json: every label/description object with `de` has a non-empty `en` (and the other
    way round); free-text metadata of `configurator_only` entries (reason, default_note, layout_note) only warns;
    values_text / values_text_en list the same number of items.
  * tools/menu-editor/function-catalog.json and editor-catalog.json: de+en for every function and kind, desc_de+desc_en,
    values_en with as many items as values.
  * Both HTML editors: the S18 key sets of `de` and `en` are identical and the {0}-style placeholders match.
  * i18n/*.json (schema "mibr-i18n/1"): every key has en and de, the placeholders ({name} and {0}) are identical in
    all languages, plural suffixes come in .one/.other pairs. Further languages are optional: a key without a
    translation only warns, a listed language must not be empty, `*.values` lists keep their number of items.
  * i18n/configurator.json: the embedded copies in both editors equal the file and en/de equal the editors
    (tools/i18n/build_configurator_i18n.py --check).
"""
import glob
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_configurator_i18n  # noqa: E402

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
EDITOR_DIR = os.path.join("tools", "menu-editor")
EDITORS = ("mibr-menu-editor.html", "mibr-menu-editor-nav-views-mockup.html")
SCHEMA = "mibr-i18n/1"
SOFT_KEYS = ("reason", "default_note", "layout_note")
PH_INDEX = re.compile(r"\{\d+\}")
PH_NAME = re.compile(r"\{[A-Za-z_][A-Za-z0-9_]*\}")
PH_ANY = re.compile(r"\{[A-Za-z0-9_]+\}")
BASE_LANGS = ("en", "de")


class Report:
    def __init__(self):
        self.errors, self.warnings = [], []

    def error(self, where, msg):
        self.errors.append("%s: %s" % (where, msg))

    def warn(self, where, msg):
        self.warnings.append("%s: %s" % (where, msg))


def load_json(path):
    with open(path, encoding="utf-8") as fh:
        return json.load(fh)


def items(text):
    return [x for x in text.split(", ")] if text else []


# ---------------------------------------------------------------- menu.registry.json

def walk_registry(node, where, soft, rep):
    if isinstance(node, dict):
        if isinstance(node.get("de"), str) or isinstance(node.get("en"), str):
            de, en = node.get("de"), node.get("en")
            report = rep.warn if soft else rep.error
            if isinstance(de, str) and de.strip() and not (isinstance(en, str) and en.strip()):
                report(where, "German text without English text: %r" % de[:60])
            elif isinstance(en, str) and en.strip() and not (isinstance(de, str) and de.strip()):
                report(where, "English text without German text: %r" % en[:60])
        for k, v in node.items():
            walk_registry(v, "%s.%s" % (where, k), soft or k in SOFT_KEYS, rep)
    elif isinstance(node, list):
        for i, v in enumerate(node):
            tag = v.get("id") if isinstance(v, dict) and isinstance(v.get("id"), str) else str(i)
            walk_registry(v, "%s[%s]" % (where, tag), soft, rep)


def check_registries(root, rep):
    for path in sorted(glob.glob(os.path.join(root, "modules", "*", "menu.registry.json"))):
        rel = os.path.relpath(path, root)
        data = load_json(path)
        walk_registry(data, rel, False, rep)
        for sec in ("rows", "configurator_only"):
            for r in data.get(sec, []):
                if not isinstance(r, dict):
                    continue
                vt, ve = r.get("values_text"), r.get("values_text_en")
                if vt is not None and ve is None:
                    rep.error("%s[%s]" % (rel, r.get("id")), "values_text without values_text_en")
                elif vt is not None and len(items(vt)) != len(items(ve)):
                    rep.error("%s[%s]" % (rel, r.get("id")), "values_text has %d items, values_text_en %d" % (len(items(vt)), len(items(ve))))


# ---------------------------------------------------------------- catalogs

def check_catalog(path, rel, rep):
    cat = load_json(path)
    for k, v in cat.get("kinds", {}).items():
        for lang in ("de", "en"):
            if not (isinstance(v.get(lang), str) and v[lang].strip()):
                rep.error("%s kind %s" % (rel, k), "missing %s" % lang)
    for f in cat.get("functions", []):
        w = "%s %s" % (rel, f.get("id"))
        for lang in ("de", "en"):
            if not (isinstance(f.get(lang), str) and f[lang].strip()):
                rep.error(w, "missing %s title" % lang)
        if ("desc_de" in f) != ("desc_en" in f) or ("desc_de" in f and not (f["desc_de"].strip() and f["desc_en"].strip())):
            rep.error(w, "desc_de/desc_en must both be present and non-empty")
        if "values" in f:
            if "values_en" not in f:
                rep.warn(w, "values without values_en (generated with the next menu package)")
            elif len(items(f["values"])) != len(items(f["values_en"])):
                rep.error(w, "values has %d items, values_en %d" % (len(items(f["values"])), len(items(f["values_en"]))))
        elif "values_en" in f:
            rep.error(w, "values_en without values")
    return cat


def embedded_catalog(path):
    with open(path, encoding="utf-8") as fh:
        m = re.search(r'<script type="application/json" id="catalogData">(.*?)</script>', fh.read(), re.S)
    return json.loads(m.group(1)) if m else None


# ---------------------------------------------------------------- editor S18 tables

TOKEN = re.compile(r'\s*(?:(?P<str>"(?:[^"\\]|\\.)*")|(?P<id>[A-Za-z_$][\w$]*)|(?P<p>[{}:,]))')


def parse_s18(text):
    """Parse the `var S18={de:{key:"text",...},en:{...}};` literal (strings, identifiers and braces only)."""
    start = text.find("var S18=")
    if start < 0:
        raise ValueError("no S18 table")
    pos = text.index("{", start)
    stack, key, out, cur_lang = [], None, {}, None
    while True:
        m = TOKEN.match(text, pos)
        if not m:
            raise ValueError("unexpected character in S18 near %r" % text[pos:pos + 40])
        pos = m.end()
        if m.group("p") == "{":
            stack.append({})
            if len(stack) == 2:
                cur_lang = key
            key = None
        elif m.group("p") == "}":
            d = stack.pop()
            if not stack:
                return out
            out[cur_lang] = d
        elif m.group("p") == ":":
            pass
        elif m.group("p") == ",":
            pass
        elif m.group("id") is not None:
            key = m.group("id")
        else:
            val = json.loads(m.group("str"))
            if key is None:
                raise ValueError("string without key in S18 near %r" % text[pos - 40:pos])
            if len(stack) == 2:
                stack[-1][key] = val
            key = None


def check_editor(root, name, rep):
    rel = os.path.join(EDITOR_DIR, name)
    with open(os.path.join(root, rel), encoding="utf-8") as fh:
        text = fh.read()
    try:
        s18 = parse_s18(text)
    except ValueError as exc:
        rep.error(rel, str(exc))
        return
    de, en = s18.get("de", {}), s18.get("en", {})
    for k in sorted(set(de) - set(en)):
        rep.error(rel, "S18 key only in de: %s" % k)
    for k in sorted(set(en) - set(de)):
        rep.error(rel, "S18 key only in en: %s" % k)
    for k in sorted(set(de) & set(en)):
        if not en[k].strip() and de[k].strip():
            rep.error(rel, "S18 key %s has an empty en text" % k)
        if sorted(PH_INDEX.findall(de[k])) != sorted(PH_INDEX.findall(en[k])):
            rep.error(rel, "S18 key %s: placeholders differ (de %s, en %s)" % (k, PH_INDEX.findall(de[k]), PH_INDEX.findall(en[k])))


# ---------------------------------------------------------------- i18n/*.json

def check_i18n_file(path, rel, rep):
    try:
        data = load_json(path)
    except ValueError as exc:
        rep.error(rel, "invalid JSON: %s" % exc)
        return
    if data.get("schema") != SCHEMA:
        rep.error(rel, "schema must be %r" % SCHEMA)
    langs = data.get("languages")
    if not isinstance(langs, list) or "en" not in langs or "de" not in langs:
        rep.error(rel, "languages must list en and de")
        langs = ["en", "de"]
    strings = data.get("strings")
    if not isinstance(strings, dict) or not strings:
        rep.error(rel, "strings must be a non-empty object")
        return
    missing = {l: 0 for l in langs if l not in BASE_LANGS}
    for key, entry in sorted(strings.items()):
        w = "%s %s" % (rel, key)
        if not isinstance(entry, dict):
            rep.error(w, "entry must be an object")
            continue
        for lang in langs:
            val = entry.get(lang)
            if isinstance(val, str) and val.strip():
                continue
            if lang in BASE_LANGS:
                rep.error(w, "missing or empty %s" % lang)
            elif lang in entry:
                rep.error(w, "empty %s text (leave the language out instead)" % lang)
            else:
                missing[lang] += 1
        for lang in entry:
            if lang not in langs:
                rep.error(w, "language %s is not listed in languages" % lang)
        sets = {l: sorted(PH_ANY.findall(entry[l])) for l in langs if isinstance(entry.get(l), str)}
        if len({tuple(v) for v in sets.values()}) > 1:
            rep.error(w, "placeholders differ between languages: %s" % sets)
        if key.endswith(".values"):
            counts = {l: len(items(entry[l])) for l in langs if isinstance(entry.get(l), str)}
            if len(set(counts.values())) > 1:
                rep.error(w, "number of list items differs between languages: %s" % counts)
    for lang, n in sorted(missing.items()):
        if n:
            rep.warn(rel, "%d of %d keys have no %s translation (English is used)" % (n, len(strings), lang))
    for key in strings:
        if key.endswith(".one") and key[:-4] + ".other" not in strings:
            rep.error("%s %s" % (rel, key), "plural .one without .other")
        if key.endswith(".other") and key[:-6] + ".one" not in strings:
            rep.error("%s %s" % (rel, key), "plural .other without .one")


def run(root):
    rep = Report()
    check_registries(root, rep)
    base = None
    for name in ("function-catalog.json", "editor-catalog.json"):
        rel = os.path.join(EDITOR_DIR, name)
        cat = check_catalog(os.path.join(root, rel), rel, rep)
        base = base or cat
    for name in EDITORS:
        emb = embedded_catalog(os.path.join(root, EDITOR_DIR, name))
        if emb is None:
            rep.error(name, "no embedded catalogData")
        elif emb != base:
            rep.error(name, "embedded catalog differs from function-catalog.json")
        check_editor(root, name, rep)
    for path in sorted(glob.glob(os.path.join(root, "i18n", "*.json"))):
        check_i18n_file(path, os.path.relpath(path, root), rep)
    errors, warnings = build_configurator_i18n.check(root)
    for e in errors:
        rep.error("configurator i18n", e)
    for w in warnings:
        rep.warn("configurator i18n", w)
    return rep


def main(argv):
    root = os.path.abspath(argv[1]) if len(argv) > 1 else ROOT
    rep = run(root)
    for w in rep.warnings:
        print("WARNING " + w)
    for e in rep.errors:
        print("ERROR " + e)
    print("I18N_CHECK=%s errors=%d warnings=%d" % ("FAIL" if rep.errors else "PASS", len(rep.errors), len(rep.warnings)))
    return 1 if rep.errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
