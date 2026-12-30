"""Build the static update index from the exact five Alpha APKs to be uploaded."""

import hashlib
import json
import os
from datetime import datetime, timezone
from pathlib import Path
import re
import zipfile

ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64", "universal"}


def build(directory, commit, sequence, build_ms):
    metadata = json.loads((directory / "output-metadata.json").read_text(encoding="utf-8"))
    if (metadata["variantName"] != "alphaRelease" or metadata["artifactType"]["type"] != "APK"
            or metadata["applicationId"] != "com.github.metacubex.clash.alpha"
            or not re.fullmatch(r"[a-f0-9]{40}", commit) or commit == "0" * 40
            or not 0 < sequence < 2**53):
        raise ValueError("Invalid Alpha build identity")

    elements = metadata["elements"]
    version = elements[0]["versionName"]
    code = elements[0]["versionCode"]
    if not re.fullmatch(r"\d{1,5}\.\d{1,5}\.\d{1,5}\.Alpha", version) or not 0 < code <= 2100000000:
        raise ValueError("Invalid Alpha version")
    assets = {}
    for item in elements:
        if item["versionName"] != version or item["versionCode"] != code:
            raise ValueError("Mixed build outputs")
        filters = item["filters"]
        if item["type"] == "UNIVERSAL" and not filters:
            abi = "universal"
        elif (item["type"] == "ONE_OF_MANY" and len(filters) == 1
              and filters[0]["filterType"] == "ABI"):
            abi = filters[0]["value"]
        else:
            raise ValueError("Unexpected split")
        name = item["outputFile"]
        if (abi not in ABIS or abi in assets
                or name != f"cmfa-{version.removesuffix('.Alpha')}-alpha-{abi}-release.apk"):
            raise ValueError("Unexpected or duplicate Alpha APK")
        file = directory / name
        size = file.stat().st_size
        if file.is_symlink() or not 0 < size <= 536870912:
            raise ValueError(f"Invalid file size for {name}")
        with zipfile.ZipFile(file) as archive:
            archive.getinfo("AndroidManifest.xml")
            packaged = {entry.split("/")[1] for entry in archive.namelist()
                        if entry.startswith("lib/") and entry.endswith(".so")}
            if packaged != (ABIS - {"universal"} if abi == "universal" else {abi}):
                raise ValueError(f"Unexpected native ABIs in {name}")
        digest = hashlib.sha256()
        with file.open("rb") as stream:
            for block in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(block)
        assets[abi] = {"abi": abi, "name": name, "bytes": size, "sha256": digest.hexdigest()}

    if (assets.keys() != ABIS or {f.name for f in directory.glob("*.apk")}
            != {asset["name"] for asset in assets.values()}):
        raise ValueError("Missing or extra APKs")
    return {
        "schema": 1, "channel": "alpha", "applicationId": metadata["applicationId"],
        "versionName": version, "versionCode": code, "commit": commit, "sequence": sequence,
        "builtAt": datetime.fromtimestamp(build_ms / 1000, timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "assets": [assets[abi] for abi in sorted(assets)],
    }


if __name__ == "__main__":
    manifest = build(
        Path("app/build/outputs/apk/alpha/release"),
        os.environ["GITHUB_SHA"],
        int(os.environ["ALPHA_RELEASE_SEQUENCE"]),
        int(os.environ["ALPHA_BUILD_MS"]),
    )
    target = Path(os.environ["RUNNER_TEMP"]) / "alpha-update.json"
    target.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
