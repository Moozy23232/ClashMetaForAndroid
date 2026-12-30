"""One approved Meta release from a read-only Git revision. No branch writes."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import urlencode
import zipfile

from publish_alpha import api  # existing repository-scoped GitHub HTTP client

REPO = "Moozy23232/ClashMetaForAndroid"
SOURCE = "688a5b91e323934d753a9422a409b832ba6859aa"
TAG = "v0.1.0"
NAME = "0.1.0.Meta"
# Keep Android's upgrade counter independent of the fork's new public version.
# Increment the last compatible Meta code on each future stable release.
CODE = 211039 + 1
PACKAGE = "com.github.metacubex.clash.meta"
# Public signer certificate checked against the approved Alpha 61 APK.
CERT = "100340706138b6c6f6bf7de9cd518f530946d3beb28b61013c74e6be351e1ae5"
ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
TITLE = f"Clash Meta Sigma {TAG}"
MARKER = f"<!-- stable-meta {TAG} {SOURCE} -->"
REQUEST = Path(__file__).resolve().parents[1] / "releases" / f"{TAG}.sha"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def run(*args):
    return subprocess.check_output(args, text=True)


def prepare(path):
    require(path.resolve() != Path.cwd() and
            run("git", "-C", path, "rev-parse", "HEAD").strip() == SOURCE,
            "Not the approved isolated snapshot")
    run("git", "-C", path, "diff", "--quiet", "HEAD", "--")
    build = path / "build.gradle.kts"
    data = build.read_text()
    require(hashlib.sha256(data.encode()).hexdigest() ==
            "25baf8393578a3c4f15f1d48877a4bb08726924362a0e3d7cc5fed4a665bd4e8",
            "Unexpected Gradle inputs")
    # This detached checkout is disposable. Nothing is committed or pushed.
    data = data.replace('versionName = "2.11.39"', 'versionName = "0.1.0"')
    build.write_text(data.replace("versionCode = 211039", f"versionCode = {CODE}"))


def sdk_tools():
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools"
    versions = [p for p in tools.iterdir() if re.fullmatch(r"\d+\.\d+\.\d+", p.name)
                and all((p / tool).is_file() for tool in ["apksigner", "aapt2"])]
    return max(versions, key=lambda p: tuple(map(int, p.name.split("."))))


def check_signature(report, name):
    # apksigner 37 labels the certificate by scheme. Versions 35/36 use an index.
    lines = report.splitlines()
    certificates = [line for line in lines if "certificate SHA-256 digest:" in line]
    require("Number of signers: 1" in lines and
            "Verified using v2 scheme (APK Signature Scheme v2): true" in lines and
            certificates in ([f"Signer #1 certificate SHA-256 digest: {CERT}"],
                             [f"V2 Signer: certificate SHA-256 digest: {CERT}"]),
            f"Unexpected APK signature: {name}")


def inspect_apk(path, abi):
    tools = sdk_tools()
    out = run(tools / "aapt2", "dump", "badging", path)
    expected = f"package: name='{PACKAGE}' versionCode='{CODE}' versionName='{NAME}'"
    require(out.startswith(expected) and "application-label:'Clash Meta Sigma'" in out,
            f"Unexpected packaged identity: {path.name}")
    signatures = run(tools / "apksigner", "verify", "--verbose", "--print-certs", path)
    check_signature(signatures, path.name)
    with zipfile.ZipFile(path) as apk:
        packaged = {n.split("/")[1] for n in apk.namelist() if n.startswith("lib/") and n.endswith(".so")}
        require(packaged == (ABIS if abi == "universal" else {abi}), "Wrong native ABI set")
        for arch in packaged:
            for lib in ("libclash.so", "libbridge.so"):
                require(apk.getinfo(f"lib/{arch}/{lib}").file_size > 0, "Empty native library")


def verify(directory):
    metadata = json.loads((directory / "output-metadata.json").read_bytes())
    require(metadata["applicationId"] == PACKAGE and metadata["variantName"] == "metaRelease"
            and metadata["artifactType"]["type"] == "APK", "Expected a Meta release")
    files = {}
    for item in metadata["elements"]:
        filters = item["filters"]
        if item["type"] == "UNIVERSAL" and not filters:
            abi = "universal"
        else:
            require(item["type"] == "ONE_OF_MANY" and len(filters) == 1 and
                    filters[0]["filterType"] == "ABI", "Invalid split")
            abi = filters[0]["value"]
            require(abi in ABIS, "Unsupported architecture")
        name = f"cmfa-0.1.0-meta-{abi}-release.apk"
        require(item["versionName"] == NAME and item["versionCode"] == CODE and
                item["outputFile"] == name and name not in files, "Inconsistent version or split")
        path = directory / name
        require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= 536870912,
                "Invalid APK")
        inspect_apk(path, abi)
        with path.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        files[name] = (path.stat().st_size, "sha256:" + digest)
    require(len(files) == 5 and set(files) == {p.name for p in directory.glob("*.apk")},
            "Expected exactly four ABIs and the universal APK")
    print(PACKAGE, NAME, CODE, SOURCE, "certificate SHA-256", CERT)
    for name, (size, digest) in sorted(files.items()):
        print(name, size, digest)
    return files


def tag():
    ref = f"refs/tags/{TAG}"
    obj = next((r["object"] for r in api(f"git/matching-refs/tags/{TAG}") if r["ref"] == ref), None)
    if obj is not None:
        require(obj["type"] == "commit" and obj["sha"] == SOURCE, "Conflicting stable tag")
    return obj is not None


def owned_draft(release):
    require(release["draft"] and not release["prerelease"] and release["tag_name"] == TAG and
            release["target_commitish"] == SOURCE and release["name"] == TITLE and
            release["author"]["login"] == "github-actions[bot]" and
            (release.get("body") or "").startswith(MARKER), "Existing release must not be changed")
    return release["id"]


def upload(directory, files):
    # Only our unpublished recovery draft may be resumed. A pre-existing tag
    # without that draft, even at the same commit, belongs to someone else.
    releases = api("releases?per_page=100")
    matches = [r for r in releases if r["tag_name"] == TAG]
    require(len(releases) < 100 and len(matches) <= 1, "Ambiguous release history")
    if matches:
        draft = matches[0]
    else:
        require(not tag(), "Stable tag already exists")
        draft = api("releases", dict(tag_name=TAG, target_commitish=SOURCE, name=TITLE,
                                     body=MARKER, draft=True, prerelease=False), method="POST")
    rid = owned_draft(draft)

    def check_draft():
        require(owned_draft(api(f"releases/{rid}")) == rid, "Unexpected draft")
        tag()  # A previous attempt may have created the correct ref.

    def assets():
        items = api(f"releases/{rid}/assets?per_page=100")
        result = {a["name"]: a for a in items}
        require(len(items) == len(result) and result.keys() <= files.keys(), "Unexpected draft assets")
        return result

    def valid(asset):
        return asset["state"] == "uploaded" and (
            asset["size"], asset.get("digest")) == files[asset["name"]]

    check_draft()
    prior = assets()
    for name in sorted(files):
        if name in prior:
            if valid(prior[name]):
                continue
            # Only a partial upload or different rebuild in this private draft.
            check_draft()
            api(f"releases/assets/{prior[name]['id']}", method="DELETE")
        result = api(f"releases/{rid}/assets?" + urlencode({"name": name}),
                     method="POST", file=directory / name)
        require(result["name"] == name and valid(result), "Upload verification failed")

    check_draft()
    staged = assets()
    require(staged.keys() == files.keys() and all(map(valid, staged.values())), "Incomplete draft")
    if not tag():
        api("git/refs", dict(ref=f"refs/tags/{TAG}", sha=SOURCE), method="POST")
    require(tag(), "Missing stable tag")
    body = "\n".join([
        MARKER, "", "Android · Meta · 0.1.0", "",
        f"Package `{PACKAGE}` · versionCode `{CODE}` · source `{SOURCE}`",
        "Meta 与 Alpha 是两个独立应用，可并存，不能互相覆盖。此版本的应用内更新仅支持 Alpha。",
        "本构建沿用仓库公开的签名密钥。请从本仓库下载并核对文件摘要，签名本身无法证明发布者身份。",
        "", "The signing key is public. Verify these checksums against the official release.",
        "", f"Certificate SHA-256: {CERT}", "", "### APK SHA-256", "```",
        *(f"{digest.removeprefix('sha256:')}  {name}" for name, (_, digest) in sorted(files.items())),
        "```",
    ])
    published = api(f"releases/{rid}", dict(body=body, draft=False, prerelease=False,
                                             make_latest="true"), method="PATCH")
    require(published["id"] == rid and published["tag_name"] == TAG and not published["draft"]
            and not published["prerelease"] and tag(), "Check stable release state")
    print("Published", TAG, SOURCE, "release", rid)


def main(action, path):
    require(REQUEST.read_text().strip() == SOURCE and os.environ["CANDIDATE"] == SOURCE,
            "Unapproved release request")
    if action == "prepare":
        prepare(path)
    elif action == "verify":
        configs = list((path / "app/build/generated/source/buildConfig").rglob("com/github/kr328/clash/BuildConfig.java"))
        require(len(configs) == 1, "Expected only the Meta build configuration")
        config = configs[0].read_text()
        require(f'BUILD_SHA = "{SOURCE}";' in config and "ALPHA_RELEASE_SEQUENCE = 0L;" in config,
                "Wrong embedded build or channel")
        verify(path / "app/build/outputs/apk/meta/release")
    elif action == "publish":
        require(os.environ["GITHUB_REPOSITORY"] == REPO and os.environ["GITHUB_REF"] == "refs/heads/main"
                and os.environ["GITHUB_EVENT_NAME"] in ("push", "workflow_dispatch"),
                "Publication requires the approved main workflow")
        upload(path, verify(path))
    else:
        raise ValueError("Unknown release command")


if __name__ == "__main__":
    main(sys.argv[1], Path(sys.argv[2]))
