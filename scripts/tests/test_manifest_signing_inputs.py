"""Offline signing checks with an ephemeral RSA key, never a release credential."""
import base64
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]


class SigningInputTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.classes = Path(tmp.name)
        subprocess.run(["javac", "--release", "17", "-d", cls.classes,
                        ROOT / "scripts/GenerateUpdateManifest.java"], check=True)
        key = subprocess.run(["openssl", "genpkey", "-algorithm", "RSA",
                              "-pkeyopt", "rsa_keygen_bits:2048"], capture_output=True, check=True).stdout
        pub = subprocess.run(["openssl", "pkey", "-pubout", "-outform", "DER"],
                             input=key, capture_output=True, check=True).stdout
        cls.env = dict(os.environ,
                       UPDATE_MANIFEST_PRIVATE_KEY_BASE64=base64.b64encode(key).decode("ascii"),
                       UPDATE_MANIFEST_PUBLIC_KEY_BASE64=base64.b64encode(pub).decode("ascii"))

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.apk = self.root / "AdAway_13.5.9b.apk"
        self.apk.write_bytes(b"local fixture")
        self.out = self.root / "manifest.json"
        self.args = ["java", "-cp", self.classes, "GenerateUpdateManifest", "--apk", self.apk,
                     "--version", "13.5.9b", "--version-code", "130509", "--cert-sha256", "ab" * 32,
                     "--apk-url", "https://github.com/stevesolun/AdAway/releases/download/v13.5.9b/" +
                     self.apk.name, "--out", self.out]

    def generate(self, *args):
        return subprocess.run(self.args + list(args), env=self.env, capture_output=True,
                              text=True, timeout=15)

    def test_beta_is_signed_using_environment_only(self):
        result = self.generate("--channel", "beta")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(json.loads(self.out.read_text())["payload"])["channel"], "beta")
        self.assertTrue(self.out.with_suffix(".json.sha256").is_file())

    def test_ambiguous_arguments_cannot_write_a_signed_manifest(self):
        for args, error in [
                (["--channnel", "beta"], "Unknown argument"),
                (["--channel", "beta", "--channel", "stable"], "Duplicate argument"),
                (["--channel", "--store", "adaway"], "Missing value"),
                (["--channel", "betaa"], "channel must be"),
        ]:
            with self.subTest(args=args):
                self.out.write_text("keep existing")
                self.out.with_suffix(".json.sha256").unlink(missing_ok=True)
                result = self.generate(*args)
                self.assertNotEqual(result.returncode, 0, "ambiguous arguments were signed")
                self.assertIn(error, result.stderr)
                self.assertEqual(self.out.read_text(), "keep existing")
                self.assertFalse(self.out.with_suffix(".json.sha256").exists())

    def test_invalid_inline_option_does_not_echo_its_value(self):
        result = self.generate("--private-key-base64=QA-SENSITIVE-MARKER")
        self.assertNotEqual(result.returncode, 0)
        self.assertNotIn("QA-SENSITIVE-MARKER", result.stderr)

    def test_an_output_cannot_overwrite_the_apk_or_another_file_via_a_link(self):
        original = self.apk.read_bytes()
        for kind in ["same path", "sidecar hardlink", "manifest symlink", "sidecar directory",
                     "linked outputs"]:
            with self.subTest(kind=kind):
                with tempfile.TemporaryDirectory() as sub:
                    apk = Path(sub) / self.apk.name
                    apk.write_bytes(original)
                    self.args[self.args.index("--apk") + 1] = apk
                    dest = apk if kind == "same path" else Path(sub) / "manifest.json"
                    sidecar = Path(str(dest) + ".sha256")
                    if kind == "sidecar hardlink":
                        os.link(apk, sidecar)
                    elif kind == "manifest symlink":
                        dest.symlink_to(apk)
                    elif kind == "sidecar directory":
                        sidecar.mkdir()
                    elif kind == "linked outputs":
                        dest.write_text("keep existing")
                        os.link(dest, sidecar)
                    # Replace the one --out value; this is not a duplicate-option test.
                    self.args[-1] = dest
                    result = self.generate("--channel", "beta")
                    self.assertNotEqual(result.returncode, 0)
                    self.assertEqual(apk.read_bytes(), original)
                    if kind == "linked outputs":
                        self.assertEqual(dest.read_text(), "keep existing")
                    if kind in ["sidecar directory", "sidecar hardlink"]:
                        self.assertFalse(dest.exists())
                    if kind == "same path":
                        self.assertFalse(sidecar.exists())
