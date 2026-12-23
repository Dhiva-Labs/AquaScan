#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Walks through a build of AquaScan on an emulator, as a user would.

Usage: smoke-test.py app.apk...

For each APK: installs it on its own, opens the settings (and the Google Drive
dialog in the cloud build), scans a page, imports a picture with words on it,
reads them, copies and pastes one, saves both pages as a PDF, and puts that on
the device's shared storage.
Fails when a step is not reached, when the app crashed or restarted, or when
its windows can be recorded. This is the only test of the optimised builds, in
which a missing class or native method shows only when it is used. The emulator's
camera sees a room without any text, and the picture is an easy one, so how well
text is read is not tested here. The screens it saw are kept in smoke/.
"""
import math
import pathlib
import re
import struct
import subprocess
import sys
import time
import zlib

OUT = pathlib.Path("smoke")
PICTURE = "aquascan-words.png"
WORDS = ["WHITE MILK", "TEN TALL MEN", "LIFT THE LATHE", "HEAT THE KILN"]
# The strokes of each letter, on a field 2 wide and 3 high.
STROKES = {
    "A": [(0, 3, 1, 0), (1, 0, 2, 3), (0.4, 2, 1.6, 2)],
    "E": [(0, 0, 0, 3), (0, 0, 2, 0), (0, 1.5, 1.6, 1.5), (0, 3, 2, 3)],
    "F": [(0, 0, 0, 3), (0, 0, 2, 0), (0, 1.5, 1.6, 1.5)],
    "H": [(0, 0, 0, 3), (2, 0, 2, 3), (0, 1.5, 2, 1.5)],
    "I": [(1, 0, 1, 3)],
    "K": [(0, 0, 0, 3), (2, 0, 0, 1.8), (0.7, 1.2, 2, 3)],
    "L": [(0, 0, 0, 3), (0, 3, 2, 3)],
    "M": [(0, 0, 0, 3), (0, 0, 1, 2), (1, 2, 2, 0), (2, 0, 2, 3)],
    "N": [(0, 0, 0, 3), (0, 0, 2, 3), (2, 0, 2, 3)],
    "T": [(0, 0, 2, 0), (1, 0, 1, 3)],
    "W": [(0, 0, 0.5, 3), (0.5, 3, 1, 1), (1, 1, 1.5, 3), (1.5, 3, 2, 0)],
}


class Failed(Exception):
    pass


def adb(*args: str, ok: bool = True) -> str:
    p = subprocess.run(["adb", *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=180)
    text = p.stdout.decode(errors="replace")
    if ok and p.returncode:
        raise Failed(f"adb {' '.join(args)}: {text.strip()[-500:]}")
    return text


def picture() -> bytes:
    """A white page with [WORDS] on it, as a PNG."""
    w, h, size, half = 1000, 1300, 22, 4
    rows = [bytearray(b"\xff" * w) for _ in range(h)]
    for n, line in enumerate(WORDS):
        for i, letter in enumerate(line):
            left, top = 90 + i * 2.8 * size, 200 + n * 200
            for x0, y0, x1, y1 in STROKES.get(letter, []):
                x0, x1, y0, y1 = left + x0 * size, left + x1 * size, top + y0 * size, top + y1 * size
                dx, dy = x1 - x0, y1 - y0
                for y in range(int(min(y0, y1) - 6), int(max(y0, y1) + 7)):
                    for x in range(int(min(x0, x1) - 6), int(max(x0, x1) + 7)):
                        t = max(0.0, min(1.0, ((x - x0) * dx + (y - y0) * dy) / (dx * dx + dy * dy)))
                        away = math.hypot(x - x0 - t * dx, y - y0 - t * dy) - half
                        rows[y][x] = min(rows[y][x], int(255 * max(0.0, min(1.0, away + 0.5))))

    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 0, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(b"".join(b"\0" + r for r in rows))) + chunk(b"IEND", b""))


def put_picture() -> None:
    """Puts [picture] where the phone keeps its photos."""
    file = OUT / PICTURE
    file.write_bytes(picture())
    adb("push", str(file), f"/sdcard/Pictures/{PICTURE}")
    # The way to have it noticed changed with Android 10 and 11.
    said = [adb("shell", command + " 2>&1", ok=False) for command in (
        f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/{PICTURE}",
        f"content call --uri content://media --method scan_file --arg /storage/emulated/0/Pictures/{PICTURE}",
        "content call --uri content://media --method scan_volume --arg external_primary",
    )]
    for _ in range(30):
        listed = adb("shell", "content query --uri content://media/external/images/media --projection _display_name 2>&1", ok=False)
        if PICTURE in listed:
            return
        time.sleep(1)
    print(f"The phone's list of photos does not have the picture: {listed}\n" + "\n".join(said), flush=True)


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

    def import_picture(self) -> None:
        """Through the system's photo picker, or the list of files on versions without one."""
        self.tap("Import")
        self.tap(rf"Photo taken on .*|{re.escape(PICTURE)}.*", 60)
        if not re.search(pattern("Save PDF"), self.see(r"Save PDF|Add \(1\)|Add|Done|Open|OPEN|Select|SELECT")):
            self.tap(r"Add \(1\)|Add|Done|Open|OPEN|Select|SELECT")
        # On a small screen, the second page itself is further down.
        self.see("2 pages", 60)

    def copy_a_word(self) -> None:
        """With the text field's own menu and keys, which other clipboard code answers than the Copy button."""
        words = rf"[^\"]*(?:{'|'.join(w for line in WORDS for w in line.split() if len(w) > 3)})[^\"]*"
        field = next(n for n in re.findall(r"<node [^>]*>", self.see(words)) if re.search(pattern(words), n))
        x0, y0, _, y1 = map(int, re.search(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', field).groups())
        x, y = x0 + 60, (y0 + y1) // 2
        adb("shell", f"input swipe {x} {y} {x} {y} 1200")  # a long press
        time.sleep(2)
        for key in ("KEYCODE_COPY", "KEYCODE_PASTE", "KEYCODE_PASTE"):
            adb("shell", f"input keyevent {key}")
            time.sleep(1)
        self.see(r'[^"]*([A-Z]{3,})\1[^"]*')

    def save_to_device(self) -> None:
        """Through the system's own screen for it. The file must be a whole PDF."""
        def pdfs() -> set[str]:
            return {f for f in adb("shell", "find /sdcard/ -name '*.pdf'", ok=False).splitlines() if f.startswith("/") and f.endswith(".pdf")}
        before = pdfs()
        self.tap("More")
        self.tap("Save to device")
        self.tap("SAVE|Save", 60)
        end = time.time() + 60
        while True:
            for file in pdfs() - before:
                data = subprocess.run(["adb", "exec-out", f"cat '{file}'"], capture_output=True, timeout=60).stdout
                if data.startswith(b"%PDF-") and b"%%EOF" in data[-32:]:
                    self.see("1 document")
                    return
            if time.time() > end:
                raise Failed(f"the PDF is not on the device. New there: {pdfs() - before}")
            time.sleep(1)

    def back(self) -> None:
        adb("shell", "input keyevent KEYCODE_BACK")

    def pid(self) -> str:
        return adb("shell", f"pidof {self.package}", ok=False).strip()

    def not_recordable(self) -> None:
        """Every window of the app must keep its content out of screenshots."""
        dump = adb("shell", "dumpsys window windows")
        windows = [w for w in re.split(r"\n  Window #\d+ ", dump) if re.match(rf"Window\{{\S+ \S+ {re.escape(self.package)}/", w)]
        # Before Android 9 the flags are listed as a number.
        numbers = [re.search(r"\bfl=#([0-9a-f]+)", w) for w in windows]
        if not windows or not all(int(n[1], 16) & 0x2000 if n else re.search(r"\bSECURE\b", w) for w, n in zip(windows, numbers)):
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
        self.tap("Review 1 page", 60)
        self.see("Save PDF", 60)
        self.import_picture()
        # Text recognition, with its library and models: an error leaves the review open.
        self.scroll_to("Copy text", "Import|Rotate|Crop")
        self.tap("Copy text")
        self.see("Save .txt", 180)
        self.copy_a_word()
        # The first one may only close the keyboard.
        for _ in range(3):
            self.back()
            time.sleep(1)
            if not re.search(pattern("Save .txt"), self.screen()):
                break
        self.tap("Save PDF")
        self.see("Page size")
        self.not_recordable()
        self.tap("Save PDF")
        self.see("1 document", 180)
        # Listed with its pages, so the PDF reader could open it. That line may be below the edge of the screen.
        adb("shell", "input swipe 160 450 160 200 600")
        self.see(r"2 pages.{1,6}· .*")
        self.save_to_device()

        crashes = adb("logcat", "-b", "crash", "-d", ok=False)
        if self.package in crashes:
            raise Failed("the app crashed:\n" + crashes[-6000:])
        if not pid or self.pid() != pid:
            raise Failed(f"the app was restarted or is gone (process {pid}, now {self.pid()})")


def main() -> None:
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    OUT.mkdir(exist_ok=True)
    # The storage test needs root, but the system does not know root as a user of its photos.
    adb("unroot", ok=False)
    time.sleep(3)
    adb("wait-for-device")
    # With buttons instead of gestures, the system leaves the swipes at the edges to the app.
    adb("shell", "cmd overlay enable com.android.internal.systemui.navbar.threebutton", ok=False)
    put_picture()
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
