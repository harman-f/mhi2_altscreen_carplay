"""tools/i18n/check_i18n.py: the repository passes, and the checker catches the gaps it is meant to catch."""
import json
import pathlib
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools" / "i18n"))
import check_i18n  # noqa: E402


def write(root, rel, text):
    p = pathlib.Path(root) / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(text, encoding="utf-8")


class CheckI18n(unittest.TestCase):
    def test_repository_passes(self):
        r = subprocess.run([sys.executable, "-B", str(ROOT / "tools" / "i18n" / "check_i18n.py")], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("I18N_CHECK=PASS", r.stdout)

    def test_s18_parser_reads_both_languages(self):
        text = (ROOT / "tools" / "menu-editor" / "mibr-menu-editor.html").read_text(encoding="utf-8")
        s18 = check_i18n.parse_s18(text)
        self.assertEqual(set(s18), {"de", "en"})
        self.assertEqual(set(s18["de"]), set(s18["en"]))
        self.assertGreater(len(s18["en"]), 100)

    def test_i18n_file_checks(self):
        with tempfile.TemporaryDirectory() as d:
            good = {"schema": "mibr-i18n/1", "module": "x", "languages": ["en", "de"], "strings": {
                "a.title": {"en": "Hello {n}", "de": "Hallo {n}"},
                "a.count.one": {"en": "{n} item", "de": "{n} Eintrag"},
                "a.count.other": {"en": "{n} items", "de": "{n} Einträge"}}}
            write(d, "good.json", json.dumps(good))
            rep = check_i18n.Report()
            check_i18n.check_i18n_file(pathlib.Path(d) / "good.json", "good.json", rep)
            self.assertEqual(rep.errors, [])
            bad = json.loads(json.dumps(good))
            bad["strings"]["a.title"]["de"] = "Hallo {m}"
            bad["strings"]["b.only_en"] = {"en": "x"}
            del bad["strings"]["a.count.other"]
            write(d, "bad.json", json.dumps(bad))
            rep = check_i18n.Report()
            check_i18n.check_i18n_file(pathlib.Path(d) / "bad.json", "bad.json", rep)
            text = "\n".join(rep.errors)
            self.assertIn("placeholders differ", text)
            self.assertIn("b.only_en: missing or empty de", text)
            self.assertIn("plural .one without .other", text)

    def test_registry_missing_english_is_an_error_but_notes_only_warn(self):
        rep = check_i18n.Report()
        check_i18n.walk_registry({"rows": [{"id": "r", "label": {"de": "Eins", "en": ""}}],
                                  "configurator_only": [{"id": "c", "reason": {"de": "nur Text"}}]}, "m", False, rep)
        self.assertEqual(len(rep.errors), 1)
        self.assertIn("m.rows[r].label", rep.errors[0])
        self.assertEqual(len(rep.warnings), 1)

    def test_catalog_values_must_have_matching_english(self):
        with tempfile.TemporaryDirectory() as d:
            cat = {"kinds": {"list": {"de": "Auswahl", "en": "Choice"}},
                   "functions": [{"id": "x", "de": "A", "en": "A", "values": "Ein, Aus", "values_en": "On"}]}
            write(d, "c.json", json.dumps(cat))
            rep = check_i18n.Report()
            check_i18n.check_catalog(pathlib.Path(d) / "c.json", "c.json", rep)
            self.assertEqual(len(rep.errors), 1)
            self.assertIn("2 items, values_en 1", rep.errors[0])


if __name__ == "__main__":
    unittest.main()
