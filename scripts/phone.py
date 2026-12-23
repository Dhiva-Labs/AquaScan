# SPDX-License-Identifier: GPL-3.0-or-later
"""What the tests on an emulator share: a picture with words on it, and the camera."""
import math
import re
import struct
import subprocess
import sys
import tempfile
import time
import zlib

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
    with tempfile.NamedTemporaryFile() as f:
        f.write(picture())
        f.flush()
        adb("push", f.name, f"/sdcard/Pictures/{PICTURE}")
    adb("shell", f"chmod 660 /sdcard/Pictures/{PICTURE}", ok=False)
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


def only_on_an_emulator() -> None:
    """Both tests uninstall the app, and with it go all its documents."""
    if not adb("get-serialno", ok=False).startswith("emulator-") and adb("shell", "getprop ro.hardware", ok=False).strip() not in ("ranchu", "goldfish"):
        sys.exit("This deletes all AquaScan documents on the device, so it runs only on an emulator.")


def sdk() -> int:
    """The Android version of the emulator, as an API level."""
    return int(adb("shell", "getprop ro.build.version.sdk"))


def has_camera() -> bool:
    """Version 37.3 of the emulator ends with "Unknown format: 0x18" as soon as an app opens the camera of Android 9."""
    return sdk() != 28


def camera_is_open(package: str) -> bool:
    if sdk() < 28:
        # The camera service of Android 8 crashes when it is asked. This is CameraX's own word for it.
        return "Opened CameraId-" in adb("logcat", "-d", "-s", "CXCP")
    clients = adb("shell", "dumpsys media.camera", ok=False).partition("Active Camera Clients")[2]
    return package in clients.partition("Allowed user IDs")[0]


def close_keyboard() -> bool:
    """
    True when it was open. On a fresh emulator with Android 8 it shows a tip in
    a bubble above its keys, which takes the taps for the buttons below it.
    """
    def is_open() -> bool:
        return "mInputShown=true" in adb("shell", "dumpsys input_method", ok=False)

    if not is_open():
        return False
    adb("shell", "input keyevent KEYCODE_BACK")
    end = time.time() + 15
    while is_open() and time.time() < end:
        time.sleep(1)
    time.sleep(2)  # what it covered moves down
    return True


def touch(x: int, y: int) -> None:
    """
    With a finger on the emulator's own screen. The taps of "input" do not say
    what they are made with, and the list of files of Android 11 ignores those.
    """
    for pressed in (1, 0):
        answer = adb("emu", f"event mouse {x} {y} 0 {pressed}")
        if "KO" in answer:
            raise Failed(f"the emulator takes no touch: {answer.strip()}")
        time.sleep(0.1)


def tile(xml: str, attempt: int = 0) -> tuple[int, int] | None:
    """
    Where to tap for the picture, in the system's photo picker or the list of
    files on versions without one. Which part of a tile takes the picture
    differs between versions, so each attempt goes for another one.
    """
    names = rf'(?:text|content-desc)="(?:Photo taken on |{re.escape(PICTURE)})'
    nodes = [n for n in re.findall(r"<node [^>]*>", xml) if re.search(names, n)]
    if not nodes:
        return None
    x0, y0, x1, y1 = map(int, re.search(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', nodes[-1]).groups())
    # Never the upper right part: the list of files has a button for a preview there.
    across, down = ((0.25, 0.75), (0.25, 0.25), (0.75, 0.85))[attempt % 3]
    return int(x0 + (x1 - x0) * across), int(y0 + (y1 - y0) * down)
