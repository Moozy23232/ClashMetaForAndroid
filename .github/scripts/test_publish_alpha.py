"""Offline fault tests. Only the in-memory API below can be called."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

import publish_alpha as alpha
import alpha_history as notes


class Interrupted(BaseException):
    """Lost runner: no catch or rollback handlers."""


class Publisher(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)
        self.main = "a" * 40
        self.tag = "b" * 40
        self.release = dict(id=1, tag_name=alpha.TAG, prerelease=True, draft=False)
        self.files = {}
        self.events = []
        self.trace = []
        delay = patch.object(alpha.time, "sleep")
        self.sleep = delay.start()
        self.addCleanup(delay.stop)
        entries = []
        for abi in sorted(alpha.ABIS):
            name = f"cmfa-1.2.3-alpha-{abi}-release.apk"
            content = abi.encode()
            (self.directory / name).write_bytes(content)
            entries.append(dict(abi=abi, name=name, bytes=len(content), sha256=hashlib.sha256(content).hexdigest()))
            self.files[len(self.files) + 1] = name
        self.index = self.directory / alpha.INDEX
        self.index.write_text(json.dumps(dict(commit=self.main, sequence=13, assets=entries)))
        (self.directory / "output-metadata.json").write_text("{}")
        self.files.update({6: "output-metadata.json", 7: alpha.INDEX, 8: "unrelated.txt"})
        prior = dict(sequence=12, commit=self.tag)
        self.content = {7: json.dumps(prior).encode(), 9: notes.build(prior, [], "First")}
        self.files[9] = notes.NAME
        self.original = self.files.copy()
        subject = patch.object(notes, "title", return_value="Next")
        subject.start()
        self.addCleanup(subject.stop)
        self.next_id = 10
        self.action = lambda event: None
        mock = patch.object(alpha, "api", self.api)
        mock.start()
        self.addCleanup(mock.stop)
        env = patch.dict(alpha.os.environ, GITHUB_REPOSITORY="example/synthetic")
        env.start()
        self.addCleanup(env.stop)
        reader = patch.object(alpha.subprocess, "check_output",
                              side_effect=lambda cmd, **_: self.content[int(cmd[-1].split("/")[-1])])
        reader.start()
        self.addCleanup(reader.stop)

    def api(self, path, data=None, *, method="GET", file=None):
        if path == "git/ref/heads/main":
            return {"object": {"sha": self.main}}
        if path == "releases?per_page=100":
            return [self.release] if self.release else []
        if path == "releases" and method == "POST":
            self.assertTrue(data["draft"] and data["prerelease"])
            self.release = dict(data, id=1)
            return self.release
        if path == "releases/1/assets?per_page=100":
            self.trace.append("read")
            return [dict(id=i, name=name, size=len(self.content.get(i, b"")), state="uploaded",
                         digest="sha256:" + hashlib.sha256(self.content.get(i, b"")).hexdigest())
                    for i, name in self.files.items()]
        if file:
            name = parse_qs(urlsplit(path).query)["name"][0]
            self.assertNotIn(name, self.files.values())
            self.next_id += 1
            self.files[self.next_id] = name
            self.content[self.next_id] = file.read_bytes()
            self.events.append("upload")
            self.action("upload")
            return dict(id=self.next_id, name=name, size=file.stat().st_size, state="uploaded",
                        digest="sha256:" + hashlib.sha256(file.read_bytes()).hexdigest())
        if path.startswith("releases/assets/"):
            key = int(path.split("/")[-1])
            if method == "DELETE":
                self.trace.append(f"delete:{key}")
                self.assertRegex(self.files[key], alpha.TEMP)
                self.action("cleanup")
                del self.files[key]
                self.action("deleted")
                return
            self.assertEqual(method, "PATCH")
            name = data["name"]
            self.trace.append("rename:" + name)
            self.action("rename:" + name)
            if self.files[key].startswith("cmfa-staged-"):
                self.action("promote:" + name)
            self.assertFalse(any(i != key and n == name for i, n in self.files.items()))
            self.files[key] = name
            self.events.append(name)
            self.action(name)
            return dict(id=key, name=name)
        if path == "git/matching-refs/tags/" + alpha.TAG:
            return [dict(ref="refs/tags/" + alpha.TAG, object={"sha": self.tag})] if self.tag else []
        if path in ["git/refs", "git/refs/tags/" + alpha.TAG]:
            self.assertEqual(method, "PATCH" if self.tag else "POST")
            self.assertFalse(data.get("force"))
            self.action("tag")
            self.tag = data["sha"]
            self.action("tagged")
            return
        if path == "releases/generate-notes":
            return {"body": "Notes"}
        if path == "releases/1" and method == "PATCH":
            self.release.update(data)
            return
        self.fail(f"Unexpected request {method} {path}")

    def run_publish(self):
        alpha.publish(self.directory, self.index, "a" * 40, 13)

    def test_existing_release_preserves_unrelated_files_and_retries_same_run(self):
        self.run_publish()
        self.assertEqual(self.events[:8], ["upload"] * 8)
        self.assertEqual(self.events[-1], alpha.INDEX)
        self.assertEqual(self.tag, self.main)
        self.assertEqual(self.files[8], "unrelated.txt")
        self.run_publish()
        self.assertCountEqual(self.files.values(), self.original.values())

    def test_both_indexes_agree_and_repeated_runs_do_not_duplicate_notes(self):
        original = self.index.read_bytes()
        for _ in range(2):
            self.run_publish()
            published = {n: self.content[i] for i, n in self.files.items() if n in (alpha.INDEX, notes.NAME)}
            self.assertEqual(published[alpha.INDEX], original)
            rows = notes.verify(json.loads(published[notes.NAME]), json.loads(original))
            self.assertEqual([(r["sequence"], r["title"]) for r in rows], [(12, "First"), (13, "Next")])
            self.assertLess(self.events.index(notes.NAME), self.events.index(alpha.INDEX))

    def test_legacy_rollout_and_missing_or_invalid_history(self):
        for previous in (None, b'{', notes.build(dict(sequence=11, commit=self.tag), [], "Not the tip")):
            with self.subTest(previous=previous):
                self.files = self.original.copy()
                if previous:
                    self.content[9] = previous
                else:
                    del self.files[9]
                self.run_publish()
                rows = json.loads(self.index.with_name(notes.NAME).read_bytes())["history"]
                self.assertEqual([r["title"] for r in rows], ["", "Next"])

    def test_first_v2_rollout_killed_before_v1_can_resume(self):
        del self.files[9]
        self.fail_once(notes.NAME, Interrupted)
        with self.assertRaises(Interrupted):
            self.run_publish()
        alpha.recover(1)
        self.assertEqual(self.files[7], alpha.INDEX)
        self.run_publish()
        self.assertCountEqual(self.files.values(), self.original.values())
        published = {n: self.content[i] for i, n in self.files.items() if n in (alpha.INDEX, notes.NAME)}
        rows = notes.verify(json.loads(published[notes.NAME]), json.loads(published[alpha.INDEX]))
        self.assertEqual([r["sequence"] for r in rows], [12, 13])
        self.assertEqual([r["title"] for r in rows], ["", "Next"])

    def test_interrupted_v2_swap_restores_both_old_indexes(self):
        self.fail_once(notes.NAME, Interrupted)
        with self.assertRaises(Interrupted):
            self.run_publish()
        alpha.recover(1)
        self.assertEqual(self.files, self.original)

    def test_draft_bootstrap_without_release_or_tag(self):
        self.release = self.tag = None
        self.files.clear()
        self.run_publish()
        self.assertEqual(self.tag, self.main)
        self.assertFalse(self.release["draft"])
        self.assertTrue(self.release["prerelease"])
        self.assertEqual(len(self.files), 8)

    def test_older_run_on_same_main_and_sequence_collision_are_refused(self):
        for old in (b'{"sequence":14}', b'{"sequence":13,"commit":"conflict"}'):
            self.content[7] = old
            with self.assertRaisesRegex(RuntimeError, "sequence"):
                self.run_publish()
            self.assertEqual(self.events, [])

    def test_head_changed_during_upload_leaves_canonical_names_and_tag(self):
        def advance(event):
            self.main = "c" * 40
        self.action = advance
        with self.assertRaisesRegex(RuntimeError, "stale"):
            self.run_publish()
        self.assertEqual(self.files, self.original)
        self.assertEqual(self.tag, "b" * 40)

    def test_incorrect_digest_and_stale_build_leave_old_downloads_untouched(self):
        next(self.directory.glob("*.apk")).write_bytes(b"bad")
        with self.assertRaisesRegex(RuntimeError, "Unverified"):
            self.run_publish()
        self.assertEqual(self.files, self.original)
        self.main = "c" * 40
        with self.assertRaisesRegex(RuntimeError, "stale"):
            self.run_publish()
        self.assertEqual(self.files, self.original)

    def fail_once(self, event, exception=RuntimeError):
        def action(step):
            if event == step:
                self.action = lambda _: None
                raise exception()
        self.action = action

    def test_failed_writes_restore_old_asset_ids(self):
        for step in ("upload", self.original[3], notes.NAME, alpha.INDEX, "tag"):
            with self.subTest(step=step):
                self.fail_once(step)
                with self.assertRaises(RuntimeError):
                    self.run_publish()
                self.assertEqual(self.files, self.original)
                self.assertEqual(self.tag, "b" * 40)

    def test_lost_tag_acknowledgement_and_interrupted_cleanup_keep_new_index(self):
        self.fail_once("tagged")
        self.run_publish()
        self.fail_once("cleanup", Interrupted)
        with self.assertRaises(Interrupted):
            self.run_publish()
        marker = max(self.files)
        alpha.recover(1)
        self.assertEqual(self.files[marker], alpha.INDEX)
        self.assertCountEqual(self.files.values(), self.original.values())

    def test_killed_before_commit_recovers_original_then_republishes(self):
        self.fail_once(self.original[2], Interrupted)
        with self.assertRaises(Interrupted):
            self.run_publish()
        self.assertEqual(self.files[7], alpha.INDEX)
        alpha.recover(1)
        self.assertEqual(self.files, self.original)
        self.run_publish()
        self.assertCountEqual(self.files.values(), self.original.values())

    def test_500_before_mutations_rechecks_original_id_before_retry(self):
        target = self.original[3]
        pending = {"rename:" + target, "cleanup"}

        def interrupt(step):
            if step in pending:
                pending.remove(step)
                raise alpha.ServerError()

        self.action = interrupt
        self.run_publish()
        self.assertFalse(pending)
        for op in ["rename:" + target, next(s for s in self.trace if s.startswith("delete:"))]:
            i = self.trace.index(op)
            self.assertEqual([op, "read", op], self.trace[i:i + 3])
        self.assertEqual(self.events[-1], alpha.INDEX)
        self.assertEqual(self.tag, self.main)
        self.assertCountEqual(self.files.values(), self.original.values())

    def test_lost_rename_and_cleanup_responses_never_repeat_applied_writes(self):
        failures = {self.original[2]: ConnectionResetError, alpha.INDEX: alpha.ServerError,
                    "deleted": TimeoutError}

        def lose_ack(step):
            if step in failures:
                raise failures.pop(step)()

        self.action = lose_ack
        self.run_publish()
        self.assertFalse(failures)
        self.assertEqual(self.sleep.call_count, 3)
        self.assertEqual(self.trace.count("rename:" + alpha.INDEX), 1)
        self.assertEqual(self.trace.count("rename:" + self.original[2]), 1)
        self.assertEqual(sum(s.startswith("delete:") for s in self.trace), 8)
        self.assertEqual(self.tag, self.main)
        self.assertCountEqual(self.files.values(), self.original.values())

    def test_persistent_500_before_index_restores_original_release(self):
        def down(step):
            if step == "promote:" + alpha.INDEX:
                raise alpha.ServerError()

        self.action = down
        with self.assertRaises(alpha.ServerError):
            self.run_publish()
        self.assertEqual(self.sleep.call_count, 3)
        self.assertEqual(self.tag, "b" * 40)
        self.assertEqual(self.files, self.original)

    def test_persistent_cleanup_failure_leaves_the_committed_release_recoverable(self):
        def down(step):
            if step == "cleanup":
                raise alpha.ServerError()

        self.action = down
        with self.assertRaises(alpha.ServerError):
            self.run_publish()
        self.assertEqual(self.tag, self.main)
        current = {k: v for k, v in self.files.items() if not alpha.TEMP.fullmatch(v)}
        self.assertCountEqual(current.values(), self.original.values())
        self.fail_once("deleted", alpha.ServerError)
        alpha.recover(1)
        self.assertEqual(self.files, current)

    def test_name_or_id_drift_and_failed_inventory_do_not_replay(self):
        for current in ({"elsewhere": {"id": 1}}, {"old": {"id": 2}},
                        {"old": {"id": 1}, "new": {"id": 2}}, alpha.ServerError()):
            with self.subTest(current=current), patch.object(alpha, "api", side_effect=alpha.ServerError()) as write:
                with patch.object(alpha, "assets", side_effect=[current]), self.assertRaises(RuntimeError):
                    alpha.change_asset(1, 1, "old", "new")
                write.assert_called_once()

    def test_cleanup_never_retries_when_an_id_is_back_under_a_canonical_name(self):
        with patch.object(alpha, "api", side_effect=alpha.ServerError()) as write:
            with patch.object(alpha, "assets", return_value={alpha.INDEX: {"id": 7}}):
                with self.assertRaisesRegex(RuntimeError, "Unexpected"):
                    alpha.change_asset(1, 7, f"cmfa-saved-17-{alpha.INDEX}.part")
            write.assert_called_once()

    def test_non_transient_errors_and_non_temporary_deletes_never_retry(self):
        with patch.object(alpha, "api", side_effect=RuntimeError("403")) as write:
            with self.assertRaisesRegex(RuntimeError, "403"):
                alpha.change_asset(1, 1, "old", "new")
            with self.assertRaises(ValueError):
                alpha.change_asset(1, 1, alpha.INDEX)
            write.assert_called_once()
            self.sleep.assert_not_called()


class History(unittest.TestCase):
    def test_localized_notes_preserve_v1_anchor_and_legacy_v2_digest(self):
        rows = [dict(sequence=100, commit="a" * 40, title="Current")]
        manifest = dict(sequence=101, commit="b" * 40)
        note = dict(zh="修复更新提示", en="Fix update notices")
        with patch.object(notes, "translations", return_value={"Update (#42)": note}):
            doc = json.loads(notes.build(manifest, rows, "Update (#42)"))
            self.assertEqual(doc["manifest"], manifest)
            self.assertEqual(doc["history"][:1], rows)
            self.assertEqual(doc["history"][-1]["title"], "Update (#42)")
            self.assertEqual(doc["localized"], [dict(sequence=101, **note)])
            # Also consumed in AlphaUpdatesTest on Android.
            self.assertEqual(doc["historySha256"], "03696103e712f14e0a15ebde9cbaae0378ad800ebf44584516bbb4ff7d4c73ba")
            self.assertEqual(doc["localizedSha256"], "351128723f1d50446f709c84f254b8bdd2a056115609ec95fd349bd46022a6b9")
            self.assertEqual(notes.verify(doc, manifest), doc["history"])
            for subject in ("Update (#43)", "", "Other (#42)"):
                self.assertNotIn("localized", json.loads(notes.build(manifest, rows, subject)))
            repeated = dict(sequence=102, commit=manifest["commit"])
            new = json.loads(notes.build(repeated, doc["history"], "Update (#42)"))
            self.assertEqual(new["localized"], doc["localized"])
            self.assertNotEqual(new["localizedSha256"], doc["localizedSha256"])

    def test_optional_translations_cannot_displace_anchors_or_break_the_parser_budget(self):
        rows = [dict(sequence=n, commit=f"{n:040x}", title="a" * 240) for n in range(1, 32)]
        manifest = dict(sequence=32, commit="b" * 40)
        for zh in ("界" * 80, "{" * 32):
            with patch.object(notes, "translations", return_value={"a" * 240: dict(zh=zh, en="b" * 240)}):
                raw = notes.build(manifest, rows, "a" * 240)
                self.assertLessEqual(len(raw), notes.MAX_BYTES)
                self.assertLessEqual(raw.count(b"{") + raw.count(b"["), 96)
                doc = json.loads(raw)
                self.assertEqual(notes.verify(doc, manifest)[:-1], rows)
                self.assertLess(len(doc["localized"]), notes.LIMIT)
                self.assertEqual(doc["localized"][-1]["sequence"], 32)

    def test_reviewed_notes_are_plain_text_and_optional(self):
        catalog = notes.translations()
        self.assertTrue(catalog)
        for subject, note in catalog.items():
            self.assertTrue(notes.plain(subject))
            self.assertEqual(set(note), {"zh", "en"})
            self.assertTrue(all(map(notes.plain, note.values())))
            self.assertRegex(note["zh"], "[一-鿿]")
            self.assertNotRegex(note["en"], "[一-鿿]")
        for bad in (" ", "over\nline", "名" * 81, "x\u202e", "x@y", "https://example.invalid", None):
            with patch.object(notes, "translations", return_value={"New": dict(zh=bad, en="English")}):
                raw = notes.build(dict(sequence=1, commit="a" * 40), [], "New")
                self.assertNotIn("localized", json.loads(raw))

    def test_rolling_budget_and_non_contiguous_run_numbers(self):
        rows = []
        for n in range(1, 79):
            m = dict(commit=f"{n:040x}", sequence=n * 2)
            data = notes.build(m, rows, "界" * 80)
            self.assertLessEqual(len(data), notes.MAX_BYTES)
            rows = notes.verify(json.loads(data), m)
        self.assertEqual([r["sequence"] for r in rows], list(range(94, 157, 2)))
        repeat = dict(m, sequence=161)
        self.assertEqual(json.loads(notes.build(repeat, rows, "Same code"))["history"][-1]["title"], "")
        for field, value in (("sequence", 0), ("commit", "b" * 40), ("title", "altered")):
            doc = json.loads(data)
            doc["history"][0][field] = value
            with self.assertRaises(ValueError):
                notes.verify(doc, m)

    def test_corrupt_prior_download_aborts_before_staging(self):
        with self.assertRaises(RuntimeError):
            notes.previous(dict(size=2, state="uploaded", digest="sha256:" + "f" * 64),
                           lambda _: b"{}", dict(sequence=1))

    def test_client_nesting_budget_also_counts_literal_brackets(self):
        with patch.object(notes.subprocess, "check_output", return_value=b"[" * 200):
            self.assertEqual(notes.title("a" * 40), "")
        rows = []
        for n in range(1, 12):
            m = dict(commit=f"{n:040x}", sequence=n)
            data = notes.build(m, rows, "[" * 48)
            self.assertLessEqual(data.count(b"{") + data.count(b"["), 96)
            rows = notes.verify(json.loads(data), m)
        self.assertEqual(rows[-1]["sequence"], 11)

    def test_release_subject_is_bounded_plain_text(self):
        for value in ("https://example.invalid", "invalid@example.invalid", "告" * 240, "test\u202eread"):
            with patch.object(notes.subprocess, "check_output", return_value=value.encode()):
                result = notes.title("a" * 40)
                self.assertLessEqual(len(result.encode()), 240)
                self.assertNotIn("example", result)
                self.assertNotIn("\u202e", result)


class HttpStatus(unittest.TestCase):
    @patch.dict(alpha.os.environ, GITHUB_REPOSITORY="example/synthetic", GH_TOKEN="unused")
    @patch.object(alpha.http.client, "HTTPSConnection")
    def test_only_http_500_maps_to_ambiguous_asset_error(self, connection):
        for code in (500, 401, 403, 404, 422, 429):
            connection.return_value.getresponse.return_value.status = code
            with self.assertRaises(RuntimeError) as raised:
                alpha.api("releases/assets/1", method="DELETE")
            self.assertEqual(isinstance(raised.exception, alpha.ServerError), code == 500)
