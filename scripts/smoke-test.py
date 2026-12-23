#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Walks through a build of AquaScan on an emulator, as a user would.

Usage: smoke-test.py app.apk...

For each APK: installs it on its own, opens the settings (and the Google Drive
dialog in the cloud build), scans a page, reads its text and saves it as a PDF.
Fails when a step is not reached, when the app crashed or restarted, or when
its windows can be recorded. This is the only test of the optimised builds, in
which a missing class or native method shows only when it is used. The emulator's
camera sees a room without any text, so how well text is read is not tested here.
The screens it saw are kept in smoke/.
"""
import pathlib
import re
import subprocess
import sys
import time

OUT = pathlib.Path("smoke")


class Failed(Exception):
    pass


def adb(*args: str, ok: bool = True) -> str:
    p = subprocess.run(["adb", *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=180)
    text = p.stdout.decode(errors="replace")
    if ok and p.returncode:
        raise Failed(f"adb {' '.join(args)}: {text.strip()[-500:]}")
    return text


def places(xml: str) -> str:
    """What the screen shows, and where."""
    nodes = re.findall(r'<node [^>]*?text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="([^"]*)"', xml)
    return "\n".join(f"  {where} {text or desc}" for text, desc, where in nodes if text or desc)


def pattern(label: str) -> str:
    return rf'(?:text|content-desc)="(?:{label})"'


class Walk:
    def __init__(self, apk: str):
        self.name = pathlib.Path(apk).stem
        self.cloud = "-cloud-" in self.name
        self.package = "com.dhivalabs.aquascan" + (".beta" if self.name.endswith("-beta") else "")
        self.shots = 0

    def screen(self) -> str:
        for _ in range(3):
            adb("shell", "rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", ok=False)
            xml = adb("exec-out", "cat /sdcard/ui.xml", ok=False)
            if "<node" in xml:
                return xml
            time.sleep(1)
        return ""

    def see(self, label: str, wait: float = 30) -> str:
        """Waits until [label], a regular expression, is on the screen, and keeps that screen."""
        end = time.time() + wait
        while True:
            xml = self.screen()
            if re.search(pattern(label), xml):
                self.shots += 1
                (OUT / f"{self.name}-{self.shots:02}.xml").write_text(xml)
                return xml
            if time.time() > end:
                (OUT / f"{self.name}-failed.xml").write_text(xml)
                raise Failed(f'"{label}" is not on the screen. There is:\n{places(xml)}')
            time.sleep(1)

    def middle(self, label: str, wait: float = 30) -> tuple[int, int]:
        nodes = [n for n in re.findall(r"<node [^>]*>", self.see(label, wait)) if re.search(pattern(label), n)]
        x0, y0, x1, y1 = map(int, re.search(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', nodes[-1]).groups())
        return (x0 + x1) // 2, (y0 + y1) // 2

    def tap(self, label: str, wait: float = 30) -> None:
        x, y = self.middle(label, wait)
        adb("shell", f"input tap {x} {y}")

    def scroll_to(self, label: str, neighbour: str) -> None:
        """Moves the row that [neighbour] is in to the left until [label] shows."""
        for _ in range(8):
            if re.search(pattern(label), self.see(f"{neighbour}|{label}")):
                return
            # Not on the text itself: at the very bottom of the screen, the system takes
            # a swipe for its own gesture. Above the text is the icon.
            x, y = self.middle(neighbour)
            adb("shell", f"input swipe {x} {y - 30} 10 {y - 30} 600")
            time.sleep(1)

    def back(self) -> None:
        adb("shell", "input keyevent KEYCODE_BACK")

    def pid(self) -> str:
        return adb("shell", f"pidof {self.package}", ok=False).strip()

    def not_recordable(self) -> None:
        """Every window of the app must keep its content out of screenshots."""
        dump = adb("shell", "dumpsys window windows")
        windows = [w for w in re.split(r"\n  Window #\d+ ", dump) if re.match(rf"Window\{{\S+ \S+ {re.escape(self.package)}/", w)]
        if not windows or not all(re.search(r"\bSECURE\b", w) for w in windows):
            raise Failed(f"a window of the app can be recorded: {[w[:300] for w in windows]}")

    def run(self, apk: str) -> None:
        # Both flavors share an id: nothing of the build before may be left to test by mistake.
        for package in ("com.dhivalabs.aquascan", "com.dhivalabs.aquascan.beta"):
            adb("uninstall", package, ok=False)
        adb("logcat", "-b", "all", "-c", ok=False)
        adb("install", "-g", apk)
        adb("shell", f"am start -W -n {self.package}/com.dhivalabs.aquascan.MainActivity")
        library = self.see("Scan", 60)
        pid = self.pid()
        self.not_recordable()

        if self.cloud:
            self.tap("Drive")
            self.see("Google Drive")
            # The link at the end of the sign-in page comes back to this very dialog.
            adb("shell", "input keyevent KEYCODE_HOME")
            time.sleep(2)
            adb("shell", "am start -W -a android.intent.action.VIEW -c android.intent.category.BROWSABLE "
                f"-d {self.package}://drive-connected {self.package}")
            self.see("Google Drive")
            self.not_recordable()
            self.back()
        elif re.search(pattern("Drive"), library):
            raise Failed("the offline build offers Google Drive")

        self.tap("Settings")
        self.tap("Dark")
        self.tap("System")
        self.back()

        # The emulator's camera shows a room; the camera permission was given by "install -g".
        self.tap("Scan")
        # The button is there before the camera is, and a photo taken that early fails.
        end = time.time() + 60
        while self.package not in adb("shell", "dumpsys media.camera", ok=False).partition("Active Camera Clients")[2].partition("Allowed user IDs")[0]:
            if time.time() > end:
                raise Failed("the camera does not open")
            time.sleep(1)
        self.tap("Capture", 60)
        self.tap(r"Done \(1\)|Review 1 page", 60)
        self.see("Save PDF", 60)
        # Text recognition, with its library and models: an error leaves the review open.
        self.scroll_to("Copy text", "Rotate")
        self.tap("Copy text")
        self.see("Save .txt", 180)
        self.back()
        self.tap("Save PDF")
        self.see("Save as PDF")
        self.not_recordable()
        self.tap("Save PDF")
        self.see("1 document", 180)
        # Listed with its page, so the PDF reader could open it. That line may be below the edge of the screen.
        adb("shell", "input swipe 160 450 160 200 600")
        self.see(r"1 page.{1,6}· .*")

        crashes = adb("logcat", "-b", "crash", "-d", ok=False)
        if self.package in crashes:
            raise Failed("the app crashed:\n" + crashes[-6000:])
        if not pid or self.pid() != pid:
            raise Failed(f"the app was restarted or is gone (process {pid}, now {self.pid()})")


def main() -> None:
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    OUT.mkdir(exist_ok=True)
    # With buttons instead of gestures, the system leaves the swipes at the edges to the app.
    adb("shell", "cmd overlay enable com.android.internal.systemui.navbar.threebutton", ok=False)
    failed = 0
    for apk in sys.argv[1:]:
        walk = Walk(apk)
        try:
            walk.run(apk)
            print(f"{walk.name}: passed", flush=True)
        except (Failed, subprocess.TimeoutExpired) as e:
            failed += 1
            print(f"::error title=Smoke test::{walk.name}: {str(e).splitlines()[0]}\n{e}", flush=True)
            (OUT / f"{walk.name}-log.txt").write_text(adb("logcat", "-d", ok=False))
    sys.exit(1 if failed else 0)


main()
