#!/usr/bin/env python3
"""Read-only Windows EasyDDL residency evidence; text-free logs and offline reports."""

import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import sys
import time
import unittest

CLASSES = {
    "EasyDDL.Rust.Receiver": "receiver",
    "EasyDDL.Window": "frame",
    "EasyDDL.DesktopDeadlineCard": "card",
}
EPOCH_MS = 11644473600000
HOUR = 3600000


def utc(ms):
    return dt.datetime.fromtimestamp(ms / 1000, dt.timezone.utc).isoformat(timespec="milliseconds")


def inspect_log(records, required_hours, require_resume):
    if not records or records[0].get("kind") != "start" or records[0].get("schema") != 1:
        raise ValueError("not a residency log v1")
    header = records[0]
    limit = int(header["poll_ms"])
    if not 1000 <= limit <= 60000:
        raise ValueError("invalid poll_ms")
    rows = [record for record in records[1:] if record.get("kind") == "sample"]
    if not rows:
        raise ValueError("no samples")
    first, last = rows[0], rows[-1]
    sleep, gaps, jumps, resets = [], [], [], []
    for a, b in zip(rows, rows[1:]):
        tick = b["tick_ms"] - a["tick_ms"]
        awake = b["awake_ms"] - a["awake_ms"]
        if tick < 0 or awake < 0 or b["session"] != a["session"]:
            resets.append(b["utc_ms"])
            continue
        if abs((b["utc_ms"] - a["utc_ms"]) - tick) > 5000:
            jumps.append(b["utc_ms"])
        if awake > 3 * limit:
            gaps.append(b["utc_ms"])
        # This brackets a suspend-like interval, not the exact resume instant.
        if tick - awake > 2000:
            sleep.append({
                "previous_sample_utc": utc(a["utc_ms"]),
                "first_sample_after_utc": utc(b["utc_ms"]),
                "estimated_sleep_ms": tick - awake,
                "visible_cards_after": b["visible_cards"],
                "same_receiver_owner_after": bool(a["owners"]) and a["owners"] == b["owners"],
            })
    span = max(0, last["tick_ms"] - first["tick_ms"]) if not resets else 0
    owners = {tuple(owner) for row in rows for owner in row["owners"]}
    dup = sum(row["card_windows"] > 1 or row["visible_cards"] > 1 or row["receivers"] > 1
              for row in rows)
    absent = sum(row["receivers"] != 1 for row in rows)
    no_card = sum(row["visible_cards"] != 1 for row in rows)
    errors = sum(bool(row["probe_error"]) for row in rows)
    complete = records[-1].get("kind") == "end" and records[-1].get("reason") == "duration"
    logon_ms = first.get("logon_utc_ms")
    first_owner = first["owners"][0][1] if len(first["owners"]) == 1 else None
    if dup or absent or len(owners) > 1 or resets:
        result = "failed_observation"
    elif not complete or span < required_hours * HOUR or gaps or jumps or errors or no_card \
            or (require_resume and not sleep):
        result = "incomplete_evidence"
    else:
        result = "passed_sampled_residency"
    return {
        "result": result,
        "binary_sha256": header["binary_sha256"],
        "sample_count": len(rows),
        "wall_coverage_hours_including_sleep": round(span / HOUR, 4),
        "session_logon_utc": utc(logon_ms) if logon_ms else None,
        "first_owner_process_start_utc": utc(first_owner) if first_owner else None,
        "owner_started_ms_after_session_logon": (
            first_owner - logon_ms if first_owner and logon_ms and first_owner >= logon_ms else None
        ),
        "first_sample_utc": utc(first["utc_ms"]),
        "last_sample_utc": utc(last["utc_ms"]),
        "distinct_receiver_owners": len(owners),
        "duplicate_window_samples": dup,
        "missing_receiver_samples": absent,
        "not_exactly_one_visible_card_samples": no_card,
        "probe_error_samples": errors,
        "awake_sampling_gaps_utc": [utc(t) for t in gaps],
        "wall_clock_changes_utc": [utc(t) for t in jumps],
        "session_or_boot_discontinuities_utc": [utc(t) for t in resets],
        "resume_candidates": sleep,
        "collector_finished_planned_duration": complete,
    }


def windows_probe(exe):
    import ctypes as c
    from ctypes import wintypes as w

    kernel = c.WinDLL("kernel32", use_last_error=True)
    user = c.WinDLL("user32", use_last_error=True)
    wts = c.WinDLL("wtsapi32", use_last_error=True)

    def bind(dll, name, restype, *args):
        f = getattr(dll, name)
        f.restype, f.argtypes = restype, args
        return f

    dword_p = c.POINTER(w.DWORD)
    filetime_p = c.POINTER(w.FILETIME)
    ptr = c.c_void_p
    callback = c.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)
    enum_top = bind(user, "EnumWindows", w.BOOL, callback, w.LPARAM)
    enum_child = bind(user, "EnumChildWindows", w.BOOL, w.HWND, callback, w.LPARAM)
    class_name = bind(user, "GetClassNameW", c.c_int, w.HWND, w.LPWSTR, c.c_int)
    pid_of = bind(user, "GetWindowThreadProcessId", w.DWORD, w.HWND, dword_p)
    visible = bind(user, "IsWindowVisible", w.BOOL, w.HWND)
    tick = bind(kernel, "GetTickCount64", c.c_ulonglong)
    unbiased = bind(kernel, "QueryUnbiasedInterruptTime", w.BOOL, c.POINTER(c.c_ulonglong))
    open_process = bind(kernel, "OpenProcess", w.HANDLE, w.DWORD, w.BOOL, w.DWORD)
    image_name = bind(kernel, "QueryFullProcessImageNameW", w.BOOL, w.HANDLE, w.DWORD, w.LPWSTR, dword_p)
    times = bind(kernel, "GetProcessTimes", w.BOOL, w.HANDLE, filetime_p, filetime_p, filetime_p, filetime_p)
    close = bind(kernel, "CloseHandle", w.BOOL, w.HANDLE)
    session_of = bind(kernel, "ProcessIdToSessionId", w.BOOL, w.DWORD, dword_p)
    wts_query = bind(wts, "WTSQuerySessionInformationW", w.BOOL, w.HANDLE, w.DWORD,
                     c.c_int, c.POINTER(ptr), dword_p)
    wts_free = bind(wts, "WTSFreeMemory", None, ptr)

    session = w.DWORD()
    if not session_of(os.getpid(), c.byref(session)) or not session.value:
        raise RuntimeError("run in the test session's interactive desktop, not as a service")
    expected = os.path.normcase(str(exe))

    class SessionInfo(c.Structure):
        # WTSINFOW: event times follow 8 DWORDs and 70 WCHARs. Use uint16
        # storage for the string slots; none is read or passed to the log.
        _fields_ = [("state_and_counts", w.DWORD * 8),
                    ("ignored_names", c.c_uint16 * 70),
                    ("connect", c.c_int64), ("disconnect", c.c_int64),
                    ("last_input", c.c_int64), ("logon", c.c_int64),
                    ("current", c.c_int64)]

    def logon_time():
        data, length = ptr(), w.DWORD()
        if not wts_query(None, session.value, 24, c.byref(data), c.byref(length)):
            return None
        try:
            if length.value < c.sizeof(SessionInfo):
                return None
            info = c.cast(data, c.POINTER(SessionInfo)).contents
            if info.state_and_counts[1] != session.value or not 0 < info.logon <= info.current:
                return None
            return info.logon // 10000 - EPOCH_MS
        finally:
            wts_free(data)

    logon = logon_time()

    def identity(pid):
        process = open_process(0x1000, False, pid)  # PROCESS_QUERY_LIMITED_INFORMATION
        if not process:
            raise OSError("could not identify matched window process")
        try:
            path = c.create_unicode_buffer(32768)
            n = w.DWORD(len(path))
            if not image_name(process, 0, path, c.byref(n)):
                raise OSError("could not identify matched window executable")
            if os.path.normcase(path.value) != expected:
                return None
            creation, exit_time, kernel_time, user_time = (w.FILETIME() for _ in range(4))
            if not times(process, c.byref(creation), c.byref(exit_time),
                         c.byref(kernel_time), c.byref(user_time)):
                raise OSError("could not identify matched window start")
            value = (creation.dwHighDateTime << 32) | creation.dwLowDateTime
            return (pid, value // 10000 - EPOCH_MS)
        finally:
            close(process)

    def snapshot():
        found, tops = {}, []

        @callback
        def record(hwnd, _):
            name = c.create_unicode_buffer(64)
            if hwnd not in found and class_name(hwnd, name, len(name)) and name.value in CLASSES:
                pid = w.DWORD()
                if pid_of(hwnd, c.byref(pid)):
                    found[hwnd] = (CLASSES[name.value], pid.value, bool(visible(hwnd)))
            return True

        @callback
        def top(hwnd, _):
            tops.append(hwnd)
            record(hwnd, 0)
            return True

        ok = enum_top(top, 0)
        for hwnd in tops:  # card may be parented to a shell desktop window
            enum_child(hwnd, record, 0)
        known, counts, owners = {}, {"receiver": 0, "frame": 0, "card": 0}, set()
        visible_cards = visible_frames = 0
        for role, pid, shown in found.values():
            try:
                if pid not in known:
                    known[pid] = identity(pid)
                who = known[pid]
            except OSError:
                ok = False
                continue
            if not who:
                continue
            counts[role] += 1
            if role == "receiver":
                owners.add(who)
            elif role == "card":
                visible_cards += shown
            elif role == "frame":
                visible_frames += shown
        active = c.c_ulonglong()
        if not unbiased(c.byref(active)):
            raise RuntimeError("QueryUnbiasedInterruptTime failed")
        return {
            "kind": "sample", "utc_ms": time.time_ns() // 1000000,
            "tick_ms": tick(), "awake_ms": active.value // 10000,
            "session": session.value, "logon_utc_ms": logon, "receivers": counts["receiver"],
            "frame_windows": counts["frame"], "visible_frames": visible_frames,
            "card_windows": counts["card"], "visible_cards": visible_cards,
            "owners": sorted(owners), "probe_error": not bool(ok),
        }

    return snapshot


def collect(args):
    if os.name != "nt":
        raise RuntimeError("Windows required for collection; report and self-test are portable")
    exe = args.exe.resolve(strict=True)
    if exe.name.casefold() != "easyddl.exe":
        raise ValueError("expected EasyDDL.exe")
    hasher = hashlib.sha256()
    with exe.open("rb") as binary:
        for chunk in iter(lambda: binary.read(65536), b""):
            hasher.update(chunk)
    fingerprint = hasher.hexdigest()
    if args.expected_sha256.lower() != fingerprint:
        raise ValueError("executable hash did not match the approved test binary")
    sample = windows_probe(exe)
    reason = "interrupted"
    with args.out.open("x", encoding="utf-8", newline="\n") as output:
        def append(row):
            output.write(json.dumps(row, separators=(",", ":")) + "\n")
            output.flush()
            os.fsync(output.fileno())

        append({"kind": "start", "schema": 1, "binary_sha256": fingerprint,
                "poll_ms": args.poll_seconds * 1000})
        first = None
        try:
            while True:
                row = sample()
                append(row)
                if first is None:
                    first = row["tick_ms"]
                if row["tick_ms"] - first >= args.hours * HOUR:
                    reason = "duration"
                    break
                time.sleep(args.poll_seconds)
        except KeyboardInterrupt:
            pass
        except Exception:
            reason = "probe_error"
            raise
        finally:
            append({"kind": "end", "reason": reason})
    return 0 if reason == "duration" else 2


def read_records(path):
    with path.open(encoding="utf-8") as stream:
        for line in stream:
            try:
                yield json.loads(line)
            except json.JSONDecodeError as exc:
                if line.endswith("\n"):
                    raise ValueError("invalid JSONL record") from exc
                # An unexpected shutdown may leave one truncated final sample.
                # With no valid end marker the run cannot pass.


def self_test():
    class ReportTests(unittest.TestCase):
        def make(self, hours, suspend=False, fail=None):
            t0 = 1760000000000
            rows = [{"kind": "start", "schema": 1, "binary_sha256": "0" * 64, "poll_ms": 15000}]
            for i, offset in enumerate(range(0, int(hours * HOUR) + 1, 15000)):
                if suspend and HOUR < offset < 2 * HOUR:
                    continue
                awake = offset - (HOUR - 15000 if suspend and offset >= 2 * HOUR else 0)
                row = {"kind": "sample", "utc_ms": t0 + offset, "tick_ms": offset, "awake_ms": awake,
                       "session": 2, "logon_utc_ms": t0 - 10000, "receivers": 1, "card_windows": 1,
                       "visible_cards": 1, "owners": [[440, t0 - 5000]], "probe_error": False}
                if fail == "duplicates" and i == 5:
                    row.update(card_windows=2, visible_cards=2)
                if fail == "restart" and i >= 5:
                    row["owners"] = [[440, t0 + 20_000]]  # same PID, different process creation
                if fail == "wall-clock" and i >= 5:
                    row["utc_ms"] += 30_000
                if fail == "gap" and 5 <= i < 12:
                    continue
                rows.append(row)
            if fail != "partial":
                rows.append({"kind": "end", "reason": "duration"})
            return rows

        def test_complete_overnight_with_resume(self):
            result = inspect_log(self.make(9, suspend=True), 8, True)
            self.assertEqual(result["result"], "passed_sampled_residency")
            self.assertTrue(result["resume_candidates"][0]["same_receiver_owner_after"])
            self.assertEqual(result["owner_started_ms_after_session_logon"], 5000)

        def test_short_or_unfinished_is_not_a_pass(self):
            self.assertEqual(inspect_log(self.make(3 + 55 / 60), 8, False)["result"],
                             "incomplete_evidence")
            self.assertEqual(inspect_log(self.make(9, fail="partial"), 8, False)["result"],
                             "incomplete_evidence")

        def test_duplicates_or_pid_reuse_fail(self):
            for bad in ("duplicates", "restart"):
                self.assertEqual(inspect_log(self.make(9, fail=bad), 8, False)["result"],
                                 "failed_observation")

        def test_awake_gaps_wall_clock_jump_and_missing_suspend(self):
            for bad in ("gap", "wall-clock", None):
                result = inspect_log(self.make(9, fail=bad), 8, bad is None)
                self.assertEqual(result["result"], "incomplete_evidence")

    return 0 if unittest.TextTestRunner(verbosity=2).run(
        unittest.defaultTestLoader.loadTestsFromTestCase(ReportTests)).wasSuccessful() else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    c = commands.add_parser("collect")
    c.add_argument("--exe", type=Path, required=True)
    c.add_argument("--expected-sha256", required=True)
    c.add_argument("--out", type=Path, required=True)
    c.add_argument("--hours", type=int, choices=range(1, 25), default=9)
    c.add_argument("--poll-seconds", type=int, choices=range(1, 61), default=15)
    r = commands.add_parser("report")
    r.add_argument("log", type=Path)
    r.add_argument("--minimum-hours", type=int, choices=range(1, 25), default=8)
    r.add_argument("--require-resume", action="store_true")
    commands.add_parser("self-test")
    args = parser.parse_args()
    try:
        if args.command == "collect":
            return collect(args)
        if args.command == "self-test":
            return self_test()
        result = inspect_log(list(read_records(args.log)), args.minimum_hours, args.require_resume)
        print(json.dumps(result, indent=2))
        return {"passed_sampled_residency": 0, "failed_observation": 1, "incomplete_evidence": 2}[
            result["result"]]
    except (ValueError, KeyError, OSError, RuntimeError) as exc:
        # Do not print data, paths, environment values or arbitrary log contents.
        print("Residency QA failed: " + type(exc).__name__, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
