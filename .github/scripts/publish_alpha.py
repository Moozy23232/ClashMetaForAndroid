"""Publish only Prerelease-alpha. Never delete the tag or Release.

GitHub cannot atomically swap two files with the same name. Upload and verify
everything under temporary names first, then only rename assets by ID. The
canonical index is the commit marker for recovery after an interrupted swap.
"""
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import subprocess
import time
from urllib.parse import urlencode

import alpha_history
from alpha_manifest import ABIS

TAG = "Prerelease-alpha"
INDEX = "alpha-update.json"
TEMP = re.compile(r"cmfa-(saved|staged)-(\d+)-(alpha-update(?:-v2)?\.json|output-metadata\.json|cmfa-[\w.\-]+\.apk)\.part")


class ServerError(RuntimeError):
    """A 500 response does not say whether GitHub applied an asset mutation."""


def api(path, data=None, *, method="GET", file=None):
    host = "uploads.github.com" if file else "api.github.com"
    connection = http.client.HTTPSConnection(host, timeout=180)
    headers = {"User-Agent": "cmfa-alpha", "Authorization": "Bearer " + os.environ["GH_TOKEN"],
               "Content-Type": "application/json", "Accept": "application/vnd.github+json"}
    url = f"/repos/{os.environ['GITHUB_REPOSITORY']}/{path}"
    try:
        if file:
            headers["Content-Length"] = str(file.stat().st_size)
            if file.suffix == ".apk":
                headers["Content-Type"] = "application/vnd.android.package-archive"
            with file.open("rb") as source:
                connection.request("POST", url, source, headers)
        else:
            connection.request(method, url, json.dumps(data) if data else None, headers)
        response = connection.getresponse()
        if not 200 <= response.status < 300:
            error = ServerError if response.status == 500 else RuntimeError
            raise error(f"GitHub returned {response.status} for {path}")
        return None if response.status == 204 else json.load(response)
    finally:
        connection.close()


def assets(release):
    items = api(f"releases/{release}/assets?per_page=100")
    if len(items) >= 100:
        raise RuntimeError("Inspect the Alpha assets before continuing")
    current = {a["name"]: a for a in items}
    if len(current) != len(items):
        raise RuntimeError("Ambiguous Alpha asset names")
    return current


def change_asset(release, asset_id, source, target=None, *, rollback=False):
    """Rename by ID or remove a temporary file. Never replay an uncertain write blindly."""
    if target is None and not TEMP.fullmatch(source):
        raise ValueError("Only temporary Alpha assets can be deleted")

    def applied():
        current = assets(release)
        name = next((k for k, item in current.items() if item["id"] == asset_id), None)
        if name == target:  # For DELETE, the original ID is absent.
            return True
        if name != source or target in current:
            raise RuntimeError(f"Unexpected Alpha asset state for ID {asset_id}")
        return False

    # A failed switch may have left the candidate under its original staged name.
    if rollback and applied():
        return
    path = f"releases/assets/{asset_id}"
    for attempt in range(3):
        try:
            if target is None:
                api(path, method="DELETE")
            else:
                result = api(path, {"name": target}, method="PATCH")
                if result["id"] != asset_id or result["name"] != target:
                    raise RuntimeError("Unexpected asset rename")
            return
        except (ServerError, TimeoutError, ConnectionError, http.client.IncompleteRead, json.JSONDecodeError):
            time.sleep(2 ** attempt)
            if applied():
                return
            if attempt == 2:
                raise


def recover(release):
    # A saved name includes the ID of the transaction's new index. If that
    # index never became canonical, restore old files before the next upload.
    current = assets(release)
    committed = current.get(INDEX, {}).get("id")
    for key, saved in sorted(current.items(), key=lambda pair: pair[0].endswith(INDEX + ".part")):
        match = TEMP.fullmatch(key)
        if not match or match[1] != "saved" or int(match[2]) == committed:
            continue
        name = match[3]
        if name in current:
            asset_id = current[name]["id"]
            change_asset(release, asset_id, name, f"cmfa-staged-{asset_id}-{name}.part")
        change_asset(release, saved["id"], key, name)
    # Delete only our staging files and backups of a committed transaction.
    for key, item in assets(release).items():
        match = TEMP.fullmatch(key)
        if match and (match[1] == "staged" or int(match[2]) == committed):
            change_asset(release, item["id"], key)


def tag(sha):
    def current():
        refs = api(f"git/matching-refs/tags/{TAG}")
        return next((r["object"]["sha"] for r in refs if r["ref"] == f"refs/tags/{TAG}"), None)

    before = current()
    if before == sha:
        return
    try:
        if before:
            api(f"git/refs/tags/{TAG}", {"sha": sha, "force": False}, method="PATCH")
        else:
            api("git/refs", {"ref": f"refs/tags/{TAG}", "sha": sha}, method="POST")
    except Exception:
        # A timeout can arrive after GitHub has already applied the write.
        if current() != sha:
            raise


def publish(directory, index, sha, sequence):
    manifest = json.loads(index.read_bytes())
    entries = manifest["assets"]
    if (manifest["commit"] != sha or manifest["sequence"] != sequence or
            len(entries) != len(ABIS) or {a["abi"] for a in entries} != ABIS or
            {a["name"] for a in entries} != {p.name for p in directory.glob("*.apk")}):
        raise ValueError("Alpha outputs do not match this run")
    files = [(directory / a["name"], a["bytes"], "sha256:" + a["sha256"]) for a in entries]

    def check_main():
        if api("git/ref/heads/main")["object"]["sha"] != sha:
            raise RuntimeError("Refusing a stale Alpha rerun: main has changed")

    check_main()
    # Include drafts so a failed first publication can be resumed as well.
    releases = api("releases?per_page=100")
    release = next((r for r in releases if r["tag_name"] == TAG), None)
    if release is None:
        if len(releases) >= 100:
            raise RuntimeError("Could not safely identify the Alpha release")
        release = api("releases", dict(tag_name=TAG, target_commitish=sha, draft=True,
                                        prerelease=True, generate_release_notes=True), method="POST")
    if not release["prerelease"] or release.get("immutable"):
        raise RuntimeError("Only mutable prereleases can be updated")
    rid = release["id"]
    recover(rid)
    previous = assets(rid)
    # A manual re-run can still target HEAD but carry an older run_number.
    # Read by asset ID through gh (which handles the private download redirect).
    def read(item):
        path = f"repos/{os.environ['GITHUB_REPOSITORY']}/releases/assets/{item['id']}"
        return subprocess.check_output(["gh", "api", "-H", "Accept: application/octet-stream", path], timeout=60)

    prior = json.loads(read(previous[INDEX])) if INDEX in previous else None
    if prior is not None:
        if prior["sequence"] > sequence or (prior["sequence"] == sequence and prior["commit"] != sha):
            raise RuntimeError("Refusing a stale or conflicting Alpha sequence")
    rows = alpha_history.previous(previous.get(alpha_history.NAME), read, prior)
    history = index.with_name(alpha_history.NAME)
    history.write_bytes(alpha_history.build(manifest, rows, alpha_history.title(sha)))
    # Only v1 is the transaction marker. Both clients still verify their APKs.
    for path in (directory / "output-metadata.json", history, index):
        files.append((path, path.stat().st_size, "sha256:" + hashlib.sha256(path.read_bytes()).hexdigest()))

    staged = {}
    switched = []
    try:
        for path, size, digest in files:
            name = f"cmfa-staged-{sequence}-{path.name}.part"
            item = api(f"releases/{rid}/assets?" + urlencode({"name": name}), file=path)
            if (item["name"] != name or item["state"] != "uploaded" or
                    item["size"] != size or item["digest"] != digest):
                raise RuntimeError(f"Unverified upload: {path.name}")
            staged[path.name] = item

        check_main()
        marker = staged[INDEX]["id"]
        # Preserve each original asset until its replacement is ready. Upload
        # order is five APKs, Gradle metadata, notes, then the fixed v1 index.
        for name, item in staged.items():
            if name in previous:
                change_asset(rid, previous[name]["id"], name, f"cmfa-saved-{marker}-{name}.part")
            switched.append(name)
            change_asset(rid, item["id"], item["name"], name)
        tag(sha)
    except Exception:
        # Undo even a lost response to the final rename. If recovery itself
        # fails, leave the saved IDs on GitHub for the next serialized run.
        for name in reversed(switched):
            change_asset(rid, staged[name]["id"], name, staged[name]["name"], rollback=True)
            if name in previous:
                change_asset(rid, previous[name]["id"], f"cmfa-saved-{marker}-{name}.part", name, rollback=True)
        recover(rid)
        raise

    if release["draft"]:
        api(f"releases/{rid}", dict(draft=False, prerelease=True, target_commitish=sha), method="PATCH")
    else:
        try:
            notes = api("releases/generate-notes", dict(tag_name=TAG, target_commitish=sha), method="POST")
            api(f"releases/{rid}", dict(body=notes["body"]), method="PATCH")
        except Exception:
            print("::warning::Alpha assets published but release notes could not be refreshed")
    # The marker is now live. Only the exact superseded asset IDs may be removed.
    for name in staged.keys() & previous.keys():
        change_asset(rid, previous[name]["id"], f"cmfa-saved-{marker}-{name}.part")


if __name__ == "__main__":
    publish(Path("app/build/outputs/apk/alpha/release"), Path(os.environ["RUNNER_TEMP"]) / INDEX,
            os.environ["GITHUB_SHA"], int(os.environ["GITHUB_RUN_NUMBER"]))
