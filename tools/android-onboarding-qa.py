#!/usr/bin/env python3
"""Synthetic onboarding QA, only for an owned disposable emulator (see docs/qa)."""
import argparse
import json
from pathlib import Path
import re
import struct
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "app.easyddl.android"
COMPONENT = PACKAGE + "/.MainActivity"
WELCOME = "把作业放上时间轴"
WIDGET = "添加桌面卡片"
STAGE = "开启桌面小组件"


def png_size(data):
    if data[:8] != b"\x89PNG\r\n\x1a\n" or data[12:16] != b"IHDR" or len(data) < 24:
        raise AssertionError("screencap did not return a PNG")
    return struct.unpack(">II", data[16:24])


def node(root, label, attr="text", clickable=None):
    return next((n for n in root.iter("node")
                 if n.get("package") == PACKAGE and n.get(attr) == label
                 and (clickable is None or n.get("clickable") == str(clickable).lower())), None)


def bounds(n, size):
    m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    if not m:
        raise AssertionError("missing UI rectangle")
    x, y, right, bottom = map(int, m.groups())
    if not (0 <= x < right <= size[0] and 0 <= y < bottom <= size[1]):
        raise AssertionError(f"UI rectangle {(x, y, right, bottom)} exceeds screenshot {size}")
    return x, y, right, bottom


def overlaps(a, b):
    return max(a[0], b[0]) < min(a[2], b[2]) and max(a[1], b[1]) < min(a[3], b[3])


class Check:
    def __init__(self, adb, serial, output, interactive=False):
        if not re.fullmatch(r"emulator-\d+", serial):
            raise AssertionError("pass only a serial from the dedicated AVD launcher")
        self.adb, self.serial, self.output = adb, serial, output
        self.interactive = interactive
        self.index = 0
        self.remote = "/data/local/tmp/easyddl-onboarding-qa.xml"

    def run(self, *args):
        return subprocess.run([self.adb, "-s", self.serial, *args], check=True,
                              timeout=30, capture_output=True).stdout

    def size(self):
        return png_size(self.run("exec-out", "screencap", "-p"))

    def tree(self):
        self.run("shell", "uiautomator", "dump", self.remote)
        return self.run("exec-out", "cat", self.remote)

    def record(self, name, raw, nodes):
        shot = self.run("exec-out", "screencap", "-p")
        size = png_size(shot)
        metadata = {name: bounds(n, size) for name, n in nodes.items()}
        self.index += 1
        prefix = self.output / f"{self.index:02d}-{name}"
        prefix.with_suffix(".png").write_bytes(shot)
        prefix.with_suffix(".xml").write_bytes(raw)
        prefix.with_suffix(".json").write_text(json.dumps({"screen": size, "bounds": metadata}), encoding="utf-8")
        return metadata

    def wait(self, predicate, timeout=25):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            try:
                raw = self.tree()
                root = ET.fromstring(raw)
            except (ET.ParseError, subprocess.CalledProcessError):
                time.sleep(0.4)
                continue
            result = predicate(root)
            if result is not None and result is not False:
                return raw, result
            time.sleep(0.4)
        raise AssertionError(f"UI condition not met before timeout; evidence index {self.index}")

    def tap(self, n):
        x, y, right, bottom = bounds(n, self.size())
        self.run("shell", "input", "tap", str((x + right) // 2), str((y + bottom) // 2))

    def launch(self):
        text = self.run("shell", "am", "start", "-W", "-n", COMPONENT).decode()
        if "Status: ok" not in text:
            raise AssertionError("EasyDDL activity did not launch")

    def fresh(self):
        assert self.run("shell", "pm", "clear", PACKAGE).strip() == b"Success"
        self.launch()

    def find(self, label, attr="text", click=None):
        return self.wait(lambda root: node(root, label, attr, click))

    def welcome(self, mark, demo=True):
        action = "先看示例" if demo else "下一步"

        def controls(root):
            values = {"heading": node(root, WELCOME), "action": node(root, action, clickable=True),
                      "skip": node(root, "跳过引导", clickable=True)}
            return values if all(v is not None for v in values.values()) else None

        raw, values = self.wait(controls)
        regions = self.record(mark, raw, values)
        assert not overlaps(regions["action"], regions["skip"]), "welcome actions overlap"
        return values

    def replay(self):
        _, settings = self.find("设置", click=True)
        self.tap(settings)
        self.find("通知", click=True)
        w, h = self.size()
        for _ in range(20):
            try:
                _, replay = self.wait(lambda root: node(root, "使用引导", clickable=True), timeout=2)
                self.tap(replay)
                break
            except AssertionError:
                self.run("shell", "input", "swipe", str(w // 2), str(h * 4 // 5),
                         str(w // 2), str(h // 4), "320")
        else:
            raise AssertionError("could not reach the replay button in Settings")
        welcome = self.welcome("replay-welcome-200", demo=False)
        self.tap(welcome["action"])

    def cases(self):
        self.run("shell", "settings", "put", "system", "font_scale", "1.0")
        self.fresh()
        welcome = self.welcome("fresh-welcome-100")
        self.tap(welcome["skip"])
        self.wait(lambda root: node(root, "设置", clickable=True) is not None and node(root, "跳过引导") is None)
        self.run("shell", "am", "force-stop", PACKAGE)
        self.launch()
        raw, _ = self.wait(lambda root: node(root, "设置", clickable=True) is not None and node(root, "跳过引导") is None)
        self.record("skip-kept-after-relaunch", raw, {})

        self.run("shell", "settings", "put", "system", "font_scale", "2.0")
        assert float(self.run("shell", "settings", "get", "system", "font_scale").strip()) == 2.0
        self.fresh()
        welcome = self.welcome("fresh-welcome-200")
        self.tap(welcome["action"])
        def demo_title(root):
            if node(root, "跳过引导") is not None:
                return None
            return next((n for n in root.iter("node") if n.get("package") == PACKAGE and
                         any(label in (n.get("text") or "") for label in
                             ("多元函数微分", "英文摘要", "指针与数组", "驻波实验报告", "图与树"))), None)
        raw, sample = self.wait(demo_title)
        self.record("demo-after-welcome-200", raw, {"sample": sample})
        self.replay()

        def controls(root):
            values = {"heading": node(root, STAGE),
                      "anchor": node(root, WIDGET, "content-desc", True),
                      "back": node(root, "上一步", clickable=True),
                      "continue": node(root, "继续", clickable=True)}
            return values if all(v is not None for v in values.values()) else None

        raw, values = self.wait(controls)
        regions = self.record("widget-spotlight-before-anchor-tap-200", raw, values)
        assert not overlaps(regions["back"], regions["continue"]), "stage action rectangles overlap"
        w, h = self.size()
        x, y, right, bottom = regions["anchor"]
        overlay = (right - x > w // 2 and bottom - y > h // 2)
        if overlay:
            # TalkBack intentionally exposes a full-size action for the original control. A
            # screenshot reviewer must locate the lit underlying target, not tap that node's center.
            if not self.interactive:
                raise AssertionError("real hit rectangle hidden by accessibility overlay; rerun with --interactive-anchor")
            screenshot = self.output / f"{self.index:02d}-widget-spotlight-before-anchor-tap-200.png"
            raw_point = input(f"Open {screenshot}. Enter the lit underlying control's center (x y, PNG pixels): ")
            if not re.fullmatch(r"\d+\s+\d+", raw_point.strip()):
                raise AssertionError("expected two non-negative PNG coordinates")
            px, py = map(int, raw_point.split())
            if not (0 <= px < w and 0 <= py < h):
                raise AssertionError("tap point outside screenshot")
        else:
            for action in ("back", "continue"):
                assert not overlaps(regions["anchor"], regions[action]), "guide card button covers its target"
            px, py = (x + right) // 2, (y + bottom) // 2
        for name in ("heading", "back", "continue"):
            assert not overlaps((px, py, px + 1, py + 1), regions[name]), "tap is inside the guide card"
        (self.output / "anchor-tap.json").write_text(json.dumps({
            "screen": [w, h], "point": [px, py], "source": "reviewed-png" if overlay else "uia-bounds"
        }), encoding="utf-8")
        self.run("shell", "input", "tap", str(px), str(py))
        raw, dialog = self.find(WIDGET)
        self.record("widget-setup-opened-by-anchor-tap-200", raw, {"setup": dialog})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--interactive-anchor", action="store_true")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=False)
    check = Check(args.adb, args.serial, args.out, args.interactive_anchor)
    assert check.run("shell", "getprop", "ro.kernel.qemu").strip() == b"1", "not an emulator"
    user = check.run("shell", "am", "get-current-user").decode().strip()
    existing = check.run("shell", "pm", "list", "packages", "--user", user, PACKAGE).decode().splitlines()
    if f"package:{PACKAGE}" in existing:
        raise AssertionError("already installed: use a dedicated clean AVD; never clear an existing installation")
    baseline = check.run("shell", "settings", "get", "system", "font_scale").decode().strip()
    installed = False
    try:
        assert b"Success" in check.run("install", "--user", user, str(args.apk.resolve()))
        installed = True
        check.cases()
        print(f"PASS: synthetic onboarding; scale 1.0 and 2.0; evidence: {args.out}")
    finally:
        if baseline == "null":
            check.run("shell", "settings", "delete", "system", "font_scale")
        else:
            check.run("shell", "settings", "put", "system", "font_scale", baseline)
        if installed:
            check.run("uninstall", "--user", user, PACKAGE)
        check.run("shell", "rm", "-f", check.remote)


if __name__ == "__main__":
    main()
