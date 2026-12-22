#!/usr/bin/env python3
"""Synthetic data checks for a disposable Windows 0.6 upgrade matrix.

This tool fingerprints packages and prepares/verifies fixtures. It never runs,
extracts, signs, installs or overwrites a package and never opens an app profile.
"""

import argparse
import hashlib
import json
from pathlib import Path
import re
import stat
import sys
import tempfile
import time
import unittest
import uuid

ROUTES = {
    "setup": "easyddl-win-setup-x64-{}.exe",
    "portable": "easyddl-win-x64-{}.zip",
    "msix": "easyddl-win-notifications-x64-{}.msix",
}
HEADER = b"#EasyDdl inbox\n#EasyDDL SHA-256 "
MARKER = "upgrade-qa.json"
INBOX = "inbox.properties"
MODE = "appearance.preference"
STYLE = "interface-style.json"
APPEARANCE_FIXTURE = 1
RUN_PREFIX = "easyddl-upgrade-qa-"


def check_plain(path, directory=False):
    s = path.lstat()
    expected = stat.S_ISDIR if directory else stat.S_ISREG
    if not expected(s.st_mode) or getattr(s, "st_file_attributes", 0) & 0x400:
        raise ValueError("expected non-link path")
    return path


def safe_child(path, directory=False):
    check_plain(path, directory=directory)
    for parent in path.parents:
        check_plain(parent, directory=True)
    return path


def hashes(directory, version):
    if not re.fullmatch(r"0\.6\.[0-9]+", version):
        raise ValueError("expected explicit 0.6 release version")
    directory = directory.absolute()
    safe_child(directory, directory=True)
    fingerprints = {}
    for route, pattern in ROUTES.items():
        filename = pattern.format(version)
        path = safe_child(directory / filename)
        with path.open("rb") as f:
            sha = hashlib.sha256()
            for block in iter(lambda: f.read(1 << 20), b""):
                sha.update(block)
            length = f.tell()
        if not length:
            raise ValueError("empty package")
        fingerprints[route] = {"basename": filename, "sha256": sha.hexdigest(), "bytes": length}
    return fingerprints


def fields(key, now):
    base = {"format": "1", "items": "3", "next": "8204", "feeds": "0",
            "rule.hours": "0", "qa.upgrade.synthetic": key}
    for i, (kind, state) in enumerate([("HOMEWORK", False), ("EVENT", True), ("OTHER", False)]):
        ident = f"{key}-{i}"
        due = str(now + (i + 1) * 86400000)
        common = {
            "id": str(8201+i), "kind": kind, "title": f"QA synthetic {i+1}",
            "identity": ident, "updated": str(now), "count": "1",
            "done": str(state).lower(), "due": due, "reminderOverride": "0",
            "e.0.channel": "IMPORT", "e.0.origin": "QA synthetic",
            "e.0.body": f"Fixture only {i+1}", "e.0.time": str(now),
            "e.0.key": hashlib.sha256(ident.encode()).hexdigest(),
        }
        if state:
            common["completedAt"] = str(now)
        base.update({f"i.{i}.{n}": v for n, v in common.items()})
    return base


def encode(fs):
    body = "".join(f"{k}={v}\n" for k, v in sorted(fs.items())).encode("utf-8")
    return HEADER + hashlib.sha256(body).hexdigest().encode("ascii") + b"\n" + body


def small_file(path):
    safe_child(path)
    with path.open("rb") as f:
        raw = f.read(1024 * 1024 + 1)
    if len(raw) > 1024 * 1024:
        raise ValueError("fixture exceeds bound")
    return raw


def decode(raw):
    if not raw.startswith(HEADER):
        raise ValueError("missing 0.6-style inbox checksum")
    digest, sep, body = raw[len(HEADER):].partition(b"\n")
    if not sep or digest != hashlib.sha256(body).hexdigest().encode("ascii"):
        raise ValueError("inbox checksum mismatch")
    result = {}
    for line in body.decode("utf-8").split("\n"):
        if not line or line.startswith(("#", "!")):
            continue
        k, sep, v = line.partition("=")
        # Only the simple, ASCII seeded keys are part of this comparison;
        # no generic app parser or interpretation of other stored fields.
        if not sep or not re.fullmatch(r"[a-zA-Z0-9_.]+", k):
            continue
        if k in result:
            raise ValueError("duplicate plain inbox field")
        result[k] = v.rstrip("\r")
    return result


def appearance(route, phase):
    return {
        "text": 120 if phase in ("after-save", "after-reopen") else {
            "setup": 107, "portable": 108, "msix": 109,
        }[route],
        "spacing": 112, "corners": 120, "width": 660,
        "motion": False, "timeline": "below", "panes": "list-right",
        "listShare": 31, "dock": "center",
        "colors": {"paper": "#171717", "primary": "#ededed", "secondary": "#333333"},
    }


def appearance_differences(profile, route, phase):
    differences = []
    # Compare encoded preference and known fields only; preserve no private
    # inputs and never print a malformed file or any actual field values.
    if small_file(profile / MODE).strip() != b"system":
        differences.append(MODE)

    def unique_object(pairs):
        result = dict(pairs)
        if len(result) != len(pairs):
            raise ValueError("duplicate appearance field")
        return result

    actual = json.loads(small_file(profile / STYLE), object_pairs_hook=unique_object)
    expected = appearance(route, phase)
    if not isinstance(actual, dict):
        raise ValueError("appearance fixture must be a JSON object")
    for key, value in expected.items():
        candidate = actual.get(key)
        if type(candidate) is not type(value) or candidate != value:
            differences.append(f"{STYLE}:{key}")
    return differences


def prepare(before, old_version, after, new_version, with_appearance=False):
    old, new = hashes(before, old_version), hashes(after, new_version)
    if any(old[r]["sha256"] == new[r]["sha256"] for r in ROUTES):
        raise ValueError("a baseline/candidate pair has identical bytes")
    root = Path(tempfile.gettempdir()).resolve()
    safe_child(root, directory=True)
    run = Path(tempfile.mkdtemp(prefix=RUN_PREFIX, dir=root))
    token, now = uuid.uuid4().hex, int(time.time() * 1000)
    for r in ROUTES:
        profile = run / r
        profile.mkdir()
        marker = {"schema": 1, "token": token, "route": r, "started": now,
                  "baseline_version": old_version, "candidate_version": new_version,
                  "baseline": old[r], "candidate": new[r]}
        if with_appearance:
            marker["appearance_fixture"] = APPEARANCE_FIXTURE
            (profile / MODE).write_bytes(b"system")
            (profile / STYLE).write_text(
                json.dumps(appearance(r, "before-upgrade")) + "\n", encoding="utf-8"
            )
        (profile / MARKER).write_text(json.dumps(marker, indent=2) + "\n", encoding="utf-8")
        (profile / INBOX).write_bytes(encode(fields(f"{token}-{r}", now)))
    return run


def check(profile, phase):
    profile = profile.absolute()
    root = Path(tempfile.gettempdir()).resolve()
    if (profile.parent.parent != root or not profile.parent.name.startswith(RUN_PREFIX)
            or profile.name not in ROUTES):
        raise ValueError("not a disposable profile produced by this tool")
    safe_child(profile, directory=True)
    marker = json.loads(small_file(profile / MARKER))
    route, token, now = marker["route"], marker["token"], marker["started"]
    if (marker["schema"] != 1 or route != profile.name or not re.fullmatch(r"[0-9a-f]{32}", token)
            or not isinstance(now, int) or now <= 0):
        raise ValueError("fixture marker invalid")
    expected = fields(f"{token}-{route}", now)
    actual = decode(small_file(profile / INBOX))
    expected["i.2.done"] = "true" if phase in ("after-save", "after-reopen") else "false"
    # Updating one item can update its timestamp; pre-existing records are unchanged.
    phase_differences = []
    if expected["i.2.done"] == "true":
        expected.pop("i.2.updated")
        for key in ("i.2.updated", "i.2.completedAt"):
            if int(actual.get(key, "0")) < now:
                phase_differences.append(key)
    elif actual.get("i.2.completedAt"):
        phase_differences.append("i.2.completedAt")
    differences = sorted(set(phase_differences) | {k for k, v in expected.items() if actual.get(k) != v})
    appearance_version = marker.get("appearance_fixture")
    style_diff = None
    if "appearance_fixture" in marker:
        if type(appearance_version) is not int or appearance_version != APPEARANCE_FIXTURE:
            raise ValueError("unknown appearance fixture")
        style_diff = appearance_differences(profile, route, phase)
    return {
        "route": route, "checkpoint": phase,
        "result": "fixture_matches" if not (differences or style_diff) else "fixture_mismatch",
        "mismatching_synthetic_keys": differences,
        "appearance_checked": style_diff is not None,
        "mismatching_appearance_fields": style_diff,
        "baseline": marker["baseline"], "candidate": marker["candidate"],
        "scope": "fixture bytes and selected fields only; not installation or runtime evidence",
    }


def self_test():
    class UpgradeFixtureTests(unittest.TestCase):
        def setUp(self):
            self.builds = tempfile.TemporaryDirectory()
            self.addCleanup(self.builds.cleanup)
            p = Path(self.builds.name)
            self.before, self.after = p / "old", p / "new"
            for d, ver in ((self.before, "0.6.0"), (self.after, "0.6.1")):
                d.mkdir()
                for name in ROUTES.values():
                    (d / name.format(ver)).write_bytes((d.name + name).encode())

        def make(self, with_appearance=False):
            import shutil
            run = prepare(self.before, "0.6.0", self.after, "0.6.1", with_appearance)
            self.addCleanup(shutil.rmtree, run)
            return run

        def test_three_independent_checkpoints(self):
            run = self.make()
            profiles = [run / name for name in ROUTES]
            for p in profiles:
                self.assertEqual(check(p, "before-upgrade")["result"], "fixture_matches")
                self.assertEqual(check(p, "after-open")["result"], "fixture_matches")
            a = profiles[0] / INBOX
            f = decode(a.read_bytes())
            self.assertEqual(check(profiles[0], "after-reopen")["result"], "fixture_mismatch")
            f.update({"i.2.done": "true", "i.2.completedAt": f["i.2.updated"]})
            a.write_bytes(encode(f))
            self.assertEqual(check(profiles[0], "after-save")["result"], "fixture_matches")
            self.assertEqual(check(profiles[0], "after-reopen")["result"], "fixture_matches")
            self.assertEqual(check(profiles[1], "after-open")["result"], "fixture_matches")
            (profiles[1] / INBOX).write_bytes(a.read_bytes())
            self.assertEqual(check(profiles[1], "after-open")["result"], "fixture_mismatch")

        def test_corruption_checkout_and_missing_original(self):
            run = self.make()
            profile = run / "msix"
            path = profile / INBOX
            path.write_bytes(path.read_bytes()[:-9])
            with self.assertRaises(ValueError):
                check(profile, "after-open")
            with self.assertRaises(ValueError):
                check(self.after, "after-open")
            (self.after / ROUTES["msix"].format("0.6.1")).unlink()
            with self.assertRaises(OSError):
                self.make()

        def test_appearance_keeps_each_route_and_requires_candidate_font_save(self):
            run = self.make(with_appearance=True)
            for route in ROUTES:
                profile = run / route
                for phase in ("before-upgrade", "after-open"):
                    result = check(profile, phase)
                    self.assertTrue(result["appearance_checked"])
                    self.assertEqual(result["result"], "fixture_matches")
                font = profile / STYLE
                prior = json.loads(font.read_bytes())
                inbox = profile / INBOX
                data = decode(inbox.read_bytes())
                data.update({"i.2.done": "true", "i.2.completedAt": data["i.2.updated"]})
                inbox.write_bytes(encode(data))
                result = check(profile, "after-save")
                self.assertEqual(result["mismatching_appearance_fields"], [f"{STYLE}:text"])
                self.assertEqual(result["result"], "fixture_mismatch")
                font.write_text(json.dumps({**prior, "text": 120}), encoding="utf-8")
                self.assertEqual(check(profile, "after-save")["result"], "fixture_matches")
                self.assertEqual(check(profile, "after-reopen")["result"], "fixture_matches")

        def test_appearance_drops_palette_changes_mode_and_rejects_invalid_bool(self):
            run = self.make(with_appearance=True)
            profile = run / "setup"
            font = profile / STYLE
            change = appearance("setup", "after-open")
            del change["colors"]
            change["motion"] = 0  # JSON number must not compare equal to false.
            font.write_text(json.dumps(change), encoding="utf-8")
            (profile / MODE).write_bytes(b"dark")
            result = check(profile, "after-open")
            self.assertEqual(result["mismatching_appearance_fields"],
                             [MODE, f"{STYLE}:motion", f"{STYLE}:colors"])
            self.assertEqual(result["result"], "fixture_mismatch")
            font.write_text('{"text":107,"text":108}', encoding="utf-8")
            with self.assertRaises(ValueError):
                check(profile, "after-open")

        def test_identical_original_pair(self):
            (self.after / ROUTES["portable"].format("0.6.1")).write_bytes(
                (self.before / ROUTES["portable"].format("0.6.0")).read_bytes())
            with self.assertRaises(ValueError):
                self.make()

    result = unittest.TextTestRunner(verbosity=2).run(
        unittest.defaultTestLoader.loadTestsFromTestCase(UpgradeFixtureTests))
    return 0 if result.wasSuccessful() else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    s = parser.add_subparsers(dest="command", required=True)
    p = s.add_parser("prepare")
    p.add_argument("--baseline-dir", required=True, type=Path)
    p.add_argument("--baseline-version", default="0.6.0")
    p.add_argument("--candidate-dir", required=True, type=Path)
    p.add_argument("--candidate-version", required=True)
    p.add_argument("--with-appearance", action="store_true",
                   help="also seed synthetic custom colors and a non-preset text size")
    c = s.add_parser("check")
    c.add_argument("profile", type=Path)
    c.add_argument("phase", choices=("before-upgrade", "after-open", "after-save", "after-reopen"))
    s.add_parser("self-test")
    args = parser.parse_args()
    try:
        if args.command == "self-test":
            return self_test()
        if args.command == "prepare":
            root = prepare(args.baseline_dir, args.baseline_version,
                           args.candidate_dir, args.candidate_version, args.with_appearance)
            print(root)
            return 0
        result = check(args.profile, args.phase)
        print(json.dumps(result, indent=2))
        return 0 if result["result"] == "fixture_matches" else 1
    except (ValueError, TypeError, KeyError, OSError) as exc:
        # Errors can arise from untrusted input; don't expose contents or paths.
        print(f"Upgrade QA cannot complete the requested check ({type(exc).__name__}).", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
