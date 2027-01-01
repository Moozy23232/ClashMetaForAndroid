"""Bounded release notes for the static Alpha index. Old clients require the exact v1 shape."""
import hashlib
import json
import re
import subprocess
import unicodedata
from pathlib import Path

NAME = "alpha-update-v2.json"
LIMIT = 32
MAX_BYTES = 16 * 1024


def title(sha):
    # GitHub's squash subject is already public. Never include the body, log or author.
    value = subprocess.check_output(["git", "show", "-s", "--format=%s", sha, "--"], timeout=15)
    text = " ".join(value.decode("utf-8", errors="replace").split())
    if any(part in text for part in ("://", "@", "\ufffd")):
        return ""
    text = "".join(c for c in text if unicodedata.category(c) not in ("Cc", "Cf"))
    if text.count('[') + text.count('{') > 48:
        return ""
    if len(text.encode()) > 240:
        text = text.encode()[:237].decode(errors="ignore").rstrip() + "…"
    return text


def checksum(rows):
    lines = "".join(f"{r['sequence']} {r['commit']} {r['title']}\n" for r in rows)
    return hashlib.sha256(lines.encode()).hexdigest()


def verify(document, manifest):
    if document["schema"] != 2 or document["manifest"] != manifest:
        raise ValueError("Alpha history does not match the live v1 manifest")
    rows = document["history"]
    if not isinstance(rows, list) or not 1 <= len(rows) <= LIMIT:
        raise ValueError("Invalid Alpha history length")
    last = 0
    for row in rows:
        if (not isinstance(row, dict) or row.keys() != {"sequence", "commit", "title"}
                or type(row["sequence"]) is not int or not last < row["sequence"] < 2**53
                or not re.fullmatch("[a-f0-9]{40}", row["commit"]) or row["commit"] == "0" * 40
                or not isinstance(row["title"], str) or len(row["title"].encode()) > 240
                or any(unicodedata.category(c) in ("Cc", "Cf") for c in row["title"])):
            raise ValueError("Invalid Alpha history entry")
        last = row["sequence"]
    if (last != manifest["sequence"] or rows[-1]["commit"] != manifest["commit"]
            or checksum(rows) != document["historySha256"]):
        raise ValueError("Invalid Alpha history tip or checksum")
    return rows


def previous(asset, read, prior):
    if asset and prior:
        if asset.get("state") != "uploaded" or not 0 < asset["size"] <= MAX_BYTES:
            raise RuntimeError("Unexpected Alpha history asset")
        data = read(asset)
        if len(data) != asset["size"] or "sha256:" + hashlib.sha256(data).hexdigest() != asset["digest"]:
            raise RuntimeError("Could not verify the previous Alpha history download")
        try:
            return verify(json.loads(data), prior)
        except (ValueError, TypeError, KeyError, RecursionError):
            # An invalid or interrupted first rollout cannot establish a trustworthy chain.
            print("::warning::Previous Alpha notes unavailable, keeping only the v1 boundary")
    if prior:
        return [dict(sequence=prior["sequence"], commit=prior["commit"], title="")]
    return []


def translations():
    """Keys are exact public squash subjects, never inferred from a run number."""
    try:
        notes = json.loads(Path(__file__).with_name("alpha_notes.json").read_text(encoding="utf-8"))
        return notes if isinstance(notes, dict) else {}
    except (OSError, ValueError):
        return {}


def plain(text):
    return (isinstance(text, str) and bool(text.strip())
            and not any(part in text for part in ("://", "@", "\ufffd"))
            and all(unicodedata.category(c) not in ("Cc", "Cf", "Cs") for c in text)
            and len(text.encode()) <= 240)


def serialize(document):
    data = json.dumps(document, separators=(",", ":"), ensure_ascii=False).encode()
    if len(data) <= MAX_BYTES and data.count(b"{") + data.count(b"[") <= 96:
        return data


def localize(document, data):
    # Preserve all rows and their checksum for older clients. Spend only spare space,
    # newest first. Bind this optional section to the exact verified source history.
    catalog = translations()
    selected = []
    for row in reversed(document["history"]):
        note = catalog.get(row["title"])
        if (not row["title"] or not isinstance(note, dict) or note.keys() != {"zh", "en"}
                or not all(plain(value) for value in note.values())):
            continue
        batch = [dict(sequence=row["sequence"], **note)] + selected
        lines = document["historySha256"] + "\n" + "".join(
            f"{n['sequence']}\t{n['zh']}\t{n['en']}\n" for n in batch)
        candidate = serialize(dict(document, localized=batch,
                                   localizedSha256=hashlib.sha256(lines.encode()).hexdigest()))
        if candidate:
            selected, data = batch, candidate
    return data


def build(manifest, rows, subject):
    current = dict(sequence=manifest["sequence"], commit=manifest["commit"], title=subject)
    # Retries reuse run_number. A different run for the same commit adds no new changes.
    if rows and rows[-1]["sequence"] == current["sequence"]:
        rows = rows[:-1]
    if rows and rows[-1]["commit"] == current["commit"]:
        current["title"] = ""
    rows = (rows + [current])[-LIMIT:]
    while rows:
        document = dict(schema=2, manifest=manifest, history=rows, historySha256=checksum(rows))
        verify(document, manifest)
        data = serialize(document)
        if data:
            return localize(document, data)
        rows = rows[1:]
    raise ValueError("Alpha index exceeds the byte budget")
