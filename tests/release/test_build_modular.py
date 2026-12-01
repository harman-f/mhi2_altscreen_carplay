"""End-to-end test of the modular assembler: synthetic native/HMI inputs -> real ZIP -> validator.

All inputs are synthetic; no OEM bytes. Host-only.
"""
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/release"))
sys.path.insert(0, str(ROOT / "tools"))
import build_modular as bm  # noqa: E402
import validate_modular_package as vmp  # noqa: E402
import wireless_inputs as wi  # noqa: E402

SINGLE = "skoda-mu1440-p4526"
SEAT = "seat-mu1409-p4708"
WIRELESS_LOCK = wi.LOCK_NAME
CONN_STOCK = b'{\n  "exec": "/eso/bin/apps/btstack",\n  "other": "/eso/bin/apps/x"\n}\n'


def fake_wireless(base, stock=CONN_STOCK):
    """A synthetic private input directory (dummy files, synthetic connectivity.json) with its lock."""
    base = Path(base)
    (base / "files").mkdir(parents=True)
    for name in wi.OPAQUE:
        (base / "files" / name).write_bytes(("synthetic " + name + "\n").encode())
    stock_file = base / "stock-connectivity.json"
    stock_file.write_bytes(stock)
    wi.make_lock(base, stock_file, ROOT)
    stock_file.unlink()
    return base


class BuildModularZip(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.td = tempfile.TemporaryDirectory()
        t = Path(cls.td.name)
        cls.native, cls.inst, cls.hmi = t / "bo", t / "inst", t / "hmi"
        bm.fake_native(cls.native)
        bm.fake_installer(cls.inst)
        bm.fake_hmi(cls.hmi)
        cls.t = t

    @classmethod
    def tearDownClass(cls):
        cls.td.cleanup()

    def build(self, name, **kw):
        kw.setdefault("hmi_dir", self.hmi)
        kw.setdefault("allow_stale", True)  # synthetic inputs have no real source commit
        files, meta = bm.assemble(self.native, ROOT, self.inst, allow_dirty=True, **kw)
        return bm.write_zip(files, self.t / name), meta

    def test_three_profile_zip_deterministic_and_valid(self):
        a, meta = self.build("a.zip")
        b, _ = self.build("sub/b.zip")
        self.assertEqual(a, b)
        self.assertEqual(meta["package_status"], "complete")
        self.assertEqual(len(meta["profiles"]), 3)
        self.assertTrue(all(isinstance(v["install_enabled"], bool) for v in meta["profile_info"].values()))
        out = self.t / "extracted"
        with zipfile.ZipFile(self.t / "a.zip") as z:
            z.extractall(out)
        vmp.validate(out)                      # extracted tree
        vmp.validate(self.t / "a.zip", True)   # the ZIP itself
        listing = bm.load_zip(self.t / "a.zip")
        # Both profile and support JARs are supplied by private HMI staging, not public artifact copies.
        for pid in meta["profiles"]:
            self.assertIn("profiles/%s/hmi/MIBR-CarPlay.jar" % pid, listing)
            self.assertNotIn("profiles/%s/hmi/prebuilt/MIBR-CarPlay.jar" % pid, listing)
        self.assertEqual(bm.check_docs(listing), [])
        for name in (bm.README, bm.MATRIX):
            text = listing[name].decode()
            self.assertIn("/mnt/app/root/mibr", text)
            self.assertNotIn("altscreen-u2", text)
        profiles_list = listing["installer/config/profiles.list"].decode()
        self.assertIn("seat-mu1409-p4708 MHI2_ER_SEG11_P4708 1", profiles_list)
        pj = json.loads(listing["package.json"])
        self.assertTrue(all(r["status"] == "SOURCE_BUILD_PASS" for r in pj["binaries"]))
        self.assertTrue(all(pj["native_build"][k] for k in ("source_commit", "compiler", "image_source")))
        self.assertFalse(any(n.endswith(bm.BUILD_SUFFIX) for n in listing))

    def test_version_and_source_commit_in_package_json(self):
        _, meta = self.build("v.zip", version="1.5.0-beta.7")
        self.assertEqual(meta["version"], "1.5.0-beta.7")
        self.assertRegex(meta["source_commit"], r"^[0-9a-f]{40}$")
        pj = json.loads(bm.load_zip(self.t / "v.zip")["package.json"])
        self.assertEqual((pj["version"], pj["source_commit"]), (meta["version"], meta["source_commit"]))
        for bad in ("", "1 2", "1.0;x", "a/b"):
            with self.assertRaises(bm.AssembleError):
                self.build("bad.zip", version=bad)

    def test_input_change_changes_zip(self):
        a, _ = self.build("c.zip")
        (self.hmi / SINGLE / "MIBR-CarPlay.jar").write_bytes(b"PK other")
        try:
            b, _ = self.build("d.zip")
        finally:
            (self.hmi / SINGLE / "MIBR-CarPlay.jar").write_bytes(b"PK synthetic jar " + SINGLE.encode())
        self.assertNotEqual(a, b)

    def test_support_jars_from_hmi_staging_not_public_git(self):
        name = bm.SUPPORT_JARS[0]
        staged = self.hmi / "common" / name
        before = staged.read_bytes()
        a, _ = self.build("support-before.zip")
        staged.write_bytes(b"PK modified private support payload")
        try:
            b, _ = self.build("support-after.zip")
            with zipfile.ZipFile(self.t / "support-after.zip") as z:
                self.assertEqual(z.read("MIBR-CarPlay/common/menu/bin/" + name),
                                 b"PK modified private support payload")
        finally:
            staged.write_bytes(before)
        self.assertNotEqual(a, b)

    def test_stale_prebuilt_artifacts_rejected(self):
        # native built from a commit whose QNX sources differ from HEAD -> refuse to reuse
        with self.assertRaises(bm.AssembleError) as cm:
            self.build("stale.zip", allow_stale=False)
        self.assertIn("stale", str(cm.exception))
        head = bm.git(ROOT, "rev-parse", "HEAD")
        self.assertEqual(bm.stale_inputs(ROOT, head, bm.native_inputs(ROOT)), [])

    def test_incomplete_package(self):
        digest, meta = self.build("inc.zip", hmi_dir=None)
        self.assertEqual(meta["package_status"], "incomplete")
        self.assertEqual(sorted(m for m in meta["missing_inputs"]),
                         sorted(["common/menu/bin/" + bm.EXTENDER_JAR] +
                                ["common/menu/bin/" + name for name in bm.SUPPORT_JARS] +
                                ["profiles/%s/hmi/MIBR-CarPlay.jar" % p for p in meta["profiles"]]))
        vmp.validate(self.t / "inc.zip")
        with self.assertRaises(vmp.PackageError):
            vmp.validate(self.t / "inc.zip", True)

    def test_single_profile_scope_and_wrapper(self):
        _, meta = self.build("one.zip", profiles=[SINGLE], scope=bm.SCOPE_VALUE)
        self.assertEqual(meta["scope"], "single-profile")
        vmp.validate(self.t / "one.zip", True)
        out = self.t / "wrapper.zip"
        r = subprocess.run([sys.executable, "-B", str(ROOT / "tools/release/build_mu1440_modular.py"),
                            "--native-dir", str(self.native), "--hmi-dir", str(self.hmi),
                            "--installer-dir", str(self.inst), "--allow-dirty", "--allow-stale", "--out", str(out)],
                           capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(json.loads(bm.load_zip(out)["package.json"])["profiles"], [SINGLE])
        vmp.validate(out, True)

    # ---- optional wireless module (private inputs)
    def wl_native(self, name="wn"):
        native = self.t / name
        if native.exists():
            shutil.rmtree(native)
        shutil.copytree(self.native, native)
        (native / "bin/wireless").mkdir(parents=True)
        (native / "bin/wireless/mibr-wcp-alt-bridge").write_bytes(b"\x7fELF synthetic bridge\n")
        return native

    def wl_build(self, name, wdir, **kw):
        native = kw.pop("native", None) or self.wl_native()
        kw.setdefault("hmi_dir", self.hmi)
        kw.setdefault("allow_stale", True)
        files, meta = bm.assemble(native, ROOT, self.inst, allow_dirty=True, wireless_dir=wdir, **kw)
        return bm.write_zip(files, self.t / name), meta

    def test_wireless_skipped_without_private_inputs(self):
        _, meta = self.build("nowl.zip")
        self.assertEqual(meta["optional_modules"]["wireless"]["status"], "skipped")
        self.assertIn("no private wireless inputs", meta["optional_modules"]["wireless"]["reason"])
        listing = bm.load_zip(self.t / "nowl.zip")
        self.assertFalse([n for n in listing if "/wireless/" in n])
        self.assertNotIn(b"connectivity.json", listing["profiles/%s/integration/variants.list" % SINGLE])
        self.assertEqual(meta["package_status"], "complete")
        vmp.validate(self.t / "nowl.zip", True)
        r = subprocess.run([sys.executable, "-B", str(ROOT / "tools/release/build_modular.py"),
                            "--native-dir", str(self.native), "--hmi-dir", str(self.hmi),
                            "--installer-dir", str(self.inst), "--allow-dirty", "--allow-stale",
                            "--out", str(self.t / "cli.zip")], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("WIRELESS_MODULE=SKIPPED", r.stderr)

    def test_wireless_included_with_private_inputs(self):
        wdir = fake_wireless(self.t / "wl1")
        a, meta = self.wl_build("wl.zip", wdir)
        b, _ = self.wl_build("wl2.zip", wdir)
        self.assertEqual(a, b)
        wl = meta["optional_modules"]["wireless"]
        self.assertEqual(wl["status"], "included")
        listing = bm.load_zip(self.t / "wl.zip")
        root = "profiles/%s/" % SINGLE
        for name in wi.OPAQUE:
            self.assertEqual(listing[root + "wireless/opaque/" + name], ("synthetic " + name + "\n").encode())
        for name in wi.OWN_SCRIPTS:
            self.assertIn(root + "wireless/bin/" + name, listing)
        self.assertIn(root + "wireless/bin/mibr-wcp-alt-bridge", listing)
        manifest = listing[root + "payload.manifest"].decode()
        self.assertIn(" /mnt/ota/libbtwcp.so " + root + "wireless/opaque/libbtwcp.so", manifest)
        self.assertIn(" /mnt/app/carplaymaps/jars/CarPlayWireless-SI.jar ", manifest)
        self.assertIn("/mnt/app/root/mibr/addons/wireless/bin/mibr-wireless-btstack.ksh", manifest)
        self.assertIn("/mnt/app/root/mibr/addons/wireless/config/stock-btstack.expect", manifest)
        # modes come from the table, executables 755 and libraries/jars 644
        self.assertIn("755 /mnt/app/carplaymaps/wireless-receiver-exec ", manifest)
        self.assertIn("644 /mnt/app/carplaymaps/libv75-transport.so ", manifest)
        variants = listing[root + "integration/variants.list"].decode()
        row = [l for l in variants.splitlines() if l.startswith(wi.CONNECTIVITY)]
        self.assertEqual(len(row), 1, variants)
        stock = wl["connectivity_variant"]["stock_sha256"]
        self.assertEqual(row[0].split()[1], stock)
        self.assertEqual(row[0].split()[3], root + wi.CONNECTIVITY_TRANSFORM)
        # SEAT profiles carry nothing of it
        for pid in meta["profiles"]:
            if pid != SINGLE:
                self.assertFalse([n for n in listing if n.startswith("profiles/%s/wireless/" % pid)])
                self.assertNotIn(b"connectivity.json", listing["profiles/%s/integration/variants.list" % pid])
                self.assertNotIn("carplaymaps", listing["profiles/%s/payload.manifest" % pid].decode())
        self.assertNotIn("carplaymaps", listing["installer/config/payload.manifest"].decode())
        vmp.validate(self.t / "wl.zip", True)
        self.assertTrue(any(r["path"].endswith("mibr-wcp-alt-bridge") for r in meta["binaries"]))

    def test_wireless_inputs_fail_closed(self):
        good = fake_wireless(self.t / "wl3")

        def broken(name, fn):
            d = self.t / name
            shutil.copytree(good, d)
            fn(d)
            with self.assertRaises(bm.AssembleError) as cm:
                self.wl_build(name + ".zip", d)
            self.assertIn("WIRELESS_INPUTS_BLOCKED", str(cm.exception))
            return str(cm.exception)

        broken("wb1", lambda d: (d / "files/wcp_receiver").write_bytes(b"tampered"))
        broken("wb2", lambda d: (d / "files/extra.bin").write_bytes(b"unlisted"))
        broken("wb3", lambda d: (d / "files/libbtwcp.so").unlink())
        broken("wb4", lambda d: (d / WIRELESS_LOCK).write_text("{}"))
        broken("wb5", lambda d: (d / WIRELESS_LOCK).unlink())

        def unknown(d):
            lock = json.loads((d / WIRELESS_LOCK).read_text())
            lock["files"]["somebody-elses-file"] = lock["files"]["wcp_receiver"]
            (d / "files/somebody-elses-file").write_bytes((d / "files/wcp_receiver").read_bytes())
            (d / WIRELESS_LOCK).write_text(json.dumps(lock))
        self.assertIn("unknown files", broken("wb6", unknown))
        with self.assertRaises(bm.AssembleError) as cm:
            self.wl_build("pin.zip", good, wireless_lock_sha256="0" * 64)
        self.assertIn("pinned", str(cm.exception))
        # the pinned lock is accepted
        pin = wi.sha((good / WIRELESS_LOCK).read_bytes())
        self.wl_build("pin2.zip", good, wireless_lock_sha256=pin)
        # the bridge from the QNX build is part of the contract
        native = self.wl_native("wn2")
        (native / "bin/wireless/mibr-wcp-alt-bridge").unlink()
        with self.assertRaises(bm.MissingInput):
            self.wl_build("nb.zip", good, native=native)

    def test_wireless_skipped_for_a_package_without_the_skoda_profile(self):
        good = fake_wireless(self.t / "wl4")
        _, meta = self.wl_build("seatonly.zip", good, profiles=[SEAT], scope=bm.SCOPE_VALUE)
        self.assertEqual(meta["optional_modules"]["wireless"]["status"], "skipped")
        self.assertFalse([n for n in bm.load_zip(self.t / "seatonly.zip") if "/wireless/" in n])

    def test_validator_rejects_half_a_module(self):
        good = fake_wireless(self.t / "wl5")
        self.wl_build("half.zip", good)
        listing = bm.load_zip(self.t / "half.zip")
        root = "profiles/%s/" % SINGLE
        # declared skipped but parts present
        meta = json.loads(listing["package.json"])
        meta["optional_modules"]["wireless"] = {"status": "skipped", "reason": "x"}
        bad = dict(listing)
        bad["package.json"] = json.dumps(meta, indent=2, sort_keys=True).encode() + b"\n"
        bad["PACKAGE.sha256"] = "".join("%s  %s\n" % (bm.sha(d), n) for n, d in sorted(bad.items())
                                         if n != "PACKAGE.sha256").encode()
        bm.write_zip({n: (d, 0o644) for n, d in bad.items()}, self.t / "bad-skipped.zip")
        with self.assertRaises(vmp.PackageError) as cm:
            vmp.validate(self.t / "bad-skipped.zip")
        self.assertIn("wireless", str(cm.exception))

    def test_subset_without_scope_refused(self):
        with self.assertRaises(bm.AssembleError):
            bm.assemble(self.native, ROOT, self.inst, hmi_dir=self.hmi, profiles=[SINGLE], allow_stale=True,
                        allow_dirty=True)


if __name__ == "__main__":
    unittest.main()
