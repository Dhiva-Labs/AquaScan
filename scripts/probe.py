# SPDX-License-Identifier: GPL-3.0-or-later
"""For one run only: does the Save button of the sheet work while the keyboard is open?"""
import re
import sys
import time

import phone
from phone import adb

PKG = "com.dhivalabs.aquascan"


def screen() -> str:
    for _ in range(5):
        adb("shell", "rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", ok=False)
        xml = adb("exec-out", "cat /sdcard/ui.xml", ok=False)
        if "<node" in xml:
            return xml
        time.sleep(1)
    return ""


def texts(xml: str) -> list[tuple[str, list[int]]]:
    found = []
    for n in re.findall(r"<node [^>]*>", xml):
        text = re.search(r' text="([^"]+)"', n) or re.search(r' content-desc="([^"]+)"', n)
        if text:
            focused = " FOCUSED" if 'focused="true"' in n else ""
            found.append((text[1] + focused, [int(x) for x in re.search(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', n).groups()]))
    return found


def show(when: str) -> str:
    xml = screen()
    print(f"--- {when}: keyboard {keyboard()}")
    print("   ", [f"{b} {t}" for t, b in texts(xml)], flush=True)
    return xml


def keyboard() -> str:
    return " ".join(re.findall(r"mInputShown=\w+|mShowRequested=\w+|mIsInputViewShown=\w+", adb("shell", "dumpsys input_method")))


def windows() -> None:
    for w in re.split(r"\n  Window #\d+ ", adb("shell", "dumpsys window windows"))[1:]:
        name = w.splitlines()[0]
        if PKG in name or "InputMethod" in name or "opup" in name:
            print("    window", name)
            for line in w.splitlines():
                if re.search(r"mFrame=|containing=|mGiven|ouchable|mAttrs|sim=|fl=|mSurface.*shown|isReadyForDisplay|Insets|Shown", line):
                    print("       ", line.strip()[:260])
    print("   ", re.findall(r"m(?:InputMethodTarget|CurrentFocus|InputMethodWindow|ImeLayeringTarget)\S*=.*", adb("shell", "dumpsys window")), flush=True)


def spot(label: str, wait: float = 40) -> tuple[int, int]:
    end = time.time() + wait
    while True:
        hits = [b for t, b in texts(screen()) if re.fullmatch(label, t.removesuffix(" FOCUSED"))]
        if hits:
            x0, y0, x1, y1 = hits[-1]
            return (x0 + x1) // 2, (y0 + y1) // 2
        if time.time() > end:
            show("the end")
            sys.exit(f"{label} is not on the screen")
        time.sleep(1)


def tap(label: str) -> None:
    adb("shell", "input tap {} {}".format(*spot(label)))


def closed(what: str) -> bool:
    time.sleep(4)
    gone = "Page size" not in screen()
    print(f"RESULT {what}: {'the sheet is closed' if gone else 'nothing happened'}", flush=True)
    return gone


def main() -> None:
    phone.only_on_an_emulator()
    phone.put_picture()
    adb("install", "-g", sys.argv[1])
    adb("shell", f"am start -W -n {PKG}/.MainActivity")
    if phone.has_camera():
        tap("Scan")
        end = time.time() + 60
        while not phone.camera_is_open(PKG) and time.time() < end:
            time.sleep(1)
        time.sleep(2)
        tap("Capture")
        tap("Review 1 page")
    else:
        tap("Import photos")
        time.sleep(5)
        adb("shell", "input tap {} {}".format(*phone.tile(screen())))
    tap("Save PDF")
    spot("Page size")
    time.sleep(3)
    print("SDK", phone.sdk())
    show("sheet")
    if "mInputShown=true" not in keyboard():
        tap("Scan .*")
        time.sleep(4)
        show("after a tap on the name")
    windows()
    x, y = spot("Save PDF")
    for what, do in (
        ("input tap", lambda: adb("shell", f"input tap {x} {y}")),
        ("a slow tap", lambda: adb("shell", f"input swipe {x} {y} {x} {y} 120")),
        ("a real touch", lambda: phone.touch(x, y)),
        ("the upper edge", lambda: adb("shell", f"input tap {x} {y - 20}")),
        ("the lower edge", lambda: adb("shell", f"input tap {x} {y + 20}")),
    ):
        do()
        if closed(what + ", keyboard open"):
            break
    else:
        windows()
        adb("shell", "input keyevent KEYCODE_BACK")
        time.sleep(3)
        show("after Back")
        windows()
        tap("Save PDF")
        closed("input tap, after Back")
    show("the end")


main()
