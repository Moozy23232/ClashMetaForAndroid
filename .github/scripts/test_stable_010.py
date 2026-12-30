"""Offline tests. No GitHub requests, signing material or production mutations."""
import contextlib
import copy
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import stable_010 as s


class SignedOutputs(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.directory = Path(tmp.name)
        self.metadata = dict(variantName="metaRelease", artifactType={"type": "APK"},
                             applicationId=s.PACKAGE, elements=[])
        for abi in sorted(s.ABIS | {"universal"}):
            name = f"cmfa-0.1.0-meta-{abi}-release.apk"
            universal = abi == "universal"
            self.metadata["elements"].append(dict(
                type="UNIVERSAL" if universal else "ONE_OF_MANY",
                filters=[] if universal else [dict(filterType="ABI", value=abi)],
                outputFile=name, versionCode=s.CODE, versionName=s.NAME))
            with zipfile.ZipFile(self.directory / name, "w") as apk:
                for arch in s.ABIS if universal else {abi}:
                    for lib in ("libclash.so", "libbridge.so"):
                        apk.writestr(f"lib/{arch}/{lib}", b"fixture")
        self.identity = (f"package: name='{s.PACKAGE}' versionCode='211040' versionName='0.1.0.Meta'\n"
                         "application-label:'Clash Meta Sigma'\n")
        self.cert = s.CERT

    def verify(self):
        (self.directory / "output-metadata.json").write_text(json.dumps(self.metadata))

        def android(tool, *_):
            if tool.name == "aapt2":
                return self.identity
            return ("Number of signers: 1\n"
                    "Verified using v2 scheme (APK Signature Scheme v2): true\n"
                    f"Signer #1 certificate SHA-256 digest: {self.cert}\n")

        with patch.object(s, "sdk_tools", return_value=Path("sdk")), patch.object(s, "run", android), \
                contextlib.redirect_stdout(io.StringIO()):
            return s.verify(self.directory)

    def test_same_v2_signer_on_build_tools_35_36_and_37(self):
        for prefix in ("Signer #1", "V2 Signer:"):
            cert = f"{prefix} certificate SHA-256 digest: {s.CERT}\n"
            report = ("Number of signers: 1\n"
                      "Verified using v2 scheme (APK Signature Scheme v2): true\n" + cert)
            s.check_signature(report, "fixture.apk")
            for bad in (report.replace("signers: 1", "signers: 2"), report + cert,
                        report.replace(s.CERT, "0" * 64), report.replace("true", "false"),
                        report.replace(prefix, "V3 Signer:"), report.replace(cert, "")):
                self.assertRaises(ValueError, s.check_signature, bad, "fixture.apk")

    def test_all_five(self):
        self.assertEqual(len(self.verify()), 5)

    def test_mismatched_binary_despite_correct_metadata(self):
        initial = self.identity
        for old, new in [(".meta", ".alpha"), ("211040", "1000"), ("0.1.0.Meta", "2.11.39.Alpha")]:
            self.identity = initial.replace(old, new)
            self.assertRaises(ValueError, self.verify)
        self.identity = initial
        self.cert = "0" * 64
        self.assertRaises(ValueError, self.verify)

    def test_wrong_native_payload_or_missing_split(self):
        missing = self.metadata["elements"].pop()
        self.assertRaises(ValueError, self.verify)
        self.metadata["elements"].append(missing)
        with zipfile.ZipFile(self.directory / missing["outputFile"], "a") as apk:
            apk.writestr("lib/unexpected/libclash.so", b"fixture")
        self.assertRaises(ValueError, self.verify)

    def test_no_publish_from_pr(self):
        for event, ref in [("pull_request", "refs/heads/main"), ("push", "refs/heads/other")]:
            with patch.dict(s.os.environ, CANDIDATE=s.SOURCE, GITHUB_EVENT_NAME=event,
                            GITHUB_REF=ref, GITHUB_REPOSITORY=s.REPO), patch.object(s, "api") as api:
                self.assertRaises(ValueError, s.main, "publish", self.directory)
                api.assert_not_called()


class Publication(unittest.TestCase):
    def setUp(self):
        self.files = {f"{i}.apk": (i, "sha256:" + str(i) * 64) for i in range(1, 6)}
        self.release = None
        self.ref = None
        self.assets = {}
        self.requests = []
        self.interrupt = None
        self.corrupt = False

    def github(self, path, data=None, *, method="GET", file=None):
        if method != "GET":
            self.requests.append((method, path))
        if self.interrupt == (method, path):
            raise TimeoutError()
        if path == "releases?per_page=100":
            return [dict(tag_name="Prerelease-alpha")] + ([self.release] if self.release else [])
        if path == "git/matching-refs/tags/v0.1.0":
            return [] if not self.ref else [dict(ref="refs/tags/v0.1.0", object=dict(type="commit", sha=self.ref))]
        if (method, path) == ("POST", "releases"):
            self.assertIsNone(self.release)
            self.assertTrue(data["draft"])
            self.release = dict(data, id=7, author=dict(login="github-actions[bot]"))
            return self.release
        if path == "releases/7/assets?per_page=100":
            return list(self.assets.values())
        if method == "POST" and path.startswith("releases/7/assets?name="):
            self.assertTrue(self.release["draft"])
            self.assertNotIn(file.name, self.assets)
            size, digest = self.files[file.name]
            item = dict(id=size, size=size, state="uploaded", name=file.name,
                        digest="bad" if self.corrupt else digest)
            self.assets[file.name] = item
            return item
        if method == "DELETE" and path.startswith("releases/assets/"):
            self.assertTrue(self.release["draft"])
            del self.assets[path.split("/")[-1] + ".apk"]
            return None
        if (method, path) == ("POST", "git/refs"):
            self.assertIsNone(self.ref)
            self.assertEqual(set(self.assets), set(self.files))
            self.assertEqual(data, dict(ref="refs/tags/v0.1.0", sha=s.SOURCE))
            self.ref = data["sha"]
            return {}
        if path == "releases/7":
            if method == "PATCH":
                self.assertEqual(self.ref, s.SOURCE)
                self.assertTrue(self.release["draft"])
                self.assertFalse(data["draft"] or data["prerelease"])
                self.release.update(data)
            return copy.deepcopy(self.release)
        raise AssertionError(f"Unexpected operation {method} {path}")

    def publish(self):
        with patch.object(s, "api", self.github), contextlib.redirect_stdout(io.StringIO()):
            s.upload(Path("."), self.files)

    def test_existing_tag_or_public_release_not_overwritten(self):
        for sha in (s.SOURCE, "0" * 40):
            self.ref = sha
            self.assertRaises(ValueError, self.publish)
            self.assertFalse(self.requests)
        self.ref = None
        self.publish()
        self.assertFalse(self.release["draft"] or self.release["prerelease"])
        self.requests.clear()
        self.assertRaises(ValueError, self.publish)
        self.assertFalse(self.requests)

    def test_corrupt_upload_cannot_create_a_tag(self):
        self.corrupt = True
        self.assertRaises(ValueError, self.publish)
        self.assertIsNone(self.ref)
        self.assertTrue(self.release["draft"])
        self.corrupt = False
        self.publish()
        self.assertEqual(self.ref, s.SOURCE)

    def test_interrupted_upload_and_finalization_resume_without_moving_ref(self):
        self.interrupt = ("POST", "releases/7/assets?name=3.apk")
        self.assertRaises(TimeoutError, self.publish)
        self.assertEqual(len(self.assets), 2)
        self.assertIsNone(self.ref)
        self.interrupt = ("PATCH", "releases/7")
        self.assertRaises(TimeoutError, self.publish)
        self.assertEqual(self.ref, s.SOURCE)
        self.assertTrue(self.release["draft"])
        self.interrupt = None
        self.requests.clear()
        self.publish()
        self.assertEqual(self.requests, [("PATCH", "releases/7")])

    def test_unrelated_draft_untouched(self):
        self.interrupt = ("POST", "git/refs")
        self.assertRaises(TimeoutError, self.publish)
        self.release.update(body="unrelated")
        self.requests.clear()
        self.assertRaises(ValueError, self.publish)
        self.assertFalse(self.requests)
