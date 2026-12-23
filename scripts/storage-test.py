#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Checks on an emulator that AquaScan's files are encrypted and cleaned up.

Usage: storage-test.py app-debug.apk

Installs a debug build (its files can be read with run-as), then
 - starts it with a PDF from before encryption and leftovers of a crash,
 - scans a page and saves it as a PDF (or imports a picture, where the
   emulator has no camera),
 - reads the documents the way another app does after Share or Open,
and looks at every file the app keeps. The emulator must allow "adb root"
(a google_apis image) for the last part.
"""
import re
import subprocess
import sys
import tempfile
import time

import phone

PKG = "com.dhivalabs.aquascan"
INPUT = "/data/local/tmp/aquascan-storage-test"
OLD_DATE = 1_600_000_000
SDK = 34  # the Android version of the emulator, as an API level
failures = []


def adb(*args: str, ok: bool = True) -> bytes:
    p = subprocess.run(["adb", *args], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=120)
    if ok and p.returncode:
        sys.exit(f"adb {' '.join(args)} failed: {(p.stderr or p.stdout).decode(errors='replace')}")
    return p.stdout


def app(command: str, data: bytes | None = None, ok: bool = True) -> bytes:
    """Runs a command as the app, in its data folder, and feeds it [data]."""
    quoted = command.replace("'", "'\\''")
    run = f"run-as {PKG} sh -c '{quoted}'"
    if data is None:
        return adb("exec-out", run, ok=ok)  # keeps the bytes as they are
    # Not with "exec-in": it does not wait for the command, and on Android 8 and 9 nothing arrives.
    with tempfile.NamedTemporaryFile() as f:
        f.write(data)
        f.flush()
        adb("push", f.name, INPUT)
    return adb("shell", f"cat {INPUT} | {run}; rm {INPUT}", ok=ok)


def files(folder: str) -> list[str]:
    # Unlike "ls", "find" prints one name per line, as it is.
    found = app(f"find {folder} -mindepth 1 -maxdepth 1 2>/dev/null", ok=False).decode().splitlines()
    return [f.removeprefix(folder + "/") for f in found]


def check(what: str, good: bool, detail: object = "") -> None:
    print(("ok    " if good else "FAIL  ") + what + (f": {detail}" if detail != "" and not good else ""))
    if not good:
        failures.append(what)


def screen() -> str:
    for _ in range(3):
        adb("shell", "uiautomator dump /sdcard/ui.xml", ok=False)
        xml = adb("exec-out", "cat /sdcard/ui.xml", ok=False).decode(errors="replace")
        if "<node" in xml:
            return xml
        time.sleep(1)
    return ""


def texts() -> list[str]:
    """What is on the screen, and where."""
    found = []
    for n in re.findall(r"<node [^>]*>", screen()):
        text = re.search(r' text="([^"]+)"', n) or re.search(r' content-desc="([^"]+)"', n)
        if text:
            found.append(re.search(r'bounds="([^"]*)"', n)[1] + " " + text[1])
    return found


def what_the_app_does() -> None:
    """For the log of a failed run: what the app reported, and where its threads are."""
    pid = adb("shell", f"pidof {PKG}", ok=False).decode().strip()
    print(f"--- log of the app (process {pid or 'gone'})")
    lines = adb("logcat", "-d", ok=False).decode(errors="replace").splitlines()
    camera = re.compile(r"CameraX|ImageCapture|TakePicture|CapturePipeline|CXCP|Camera3|CameraService|CameraProvider|Toast|ANR in|EmulatedCamera", re.I)
    chatter = re.compile(r"EGL_emulation|DeferrableSurface|SupportedOutputSizes|applyFeaturesToConfig|updateState|State3AControl|CameraQuirks")
    lines = [x[:200] for x in lines if not chatter.search(x) and (pid and re.search(rf"\b{pid}\b", x) or camera.search(x))]
    print("\n".join(lines[-260:]))
    print(adb("logcat", "-b", "crash", "-d", ok=False).decode(errors="replace")[-3000:])
    print(app("ls -l files/originals files/scratch cache", ok=False).decode(errors="replace"))
    if pid:
        adb("root", ok=False)
        adb("wait-for-device")
        time.sleep(2)
        for part in adb("shell", f"debuggerd -b {pid}", ok=False).decode(errors="replace").split("\n\n"):
            calls = [x.strip()[:160] for x in part.splitlines() if re.search(r"onnxruntime|aquascan|androidx", x)]
            if calls:
                print("\n".join([part.splitlines()[0], *calls[:12]]))
        print(adb("shell", f"top -H -b -n 1 -p {pid} | head -16", ok=False).decode(errors="replace"))


def tap(label: str, wait: float = 30) -> None:
    end = time.time() + wait
    while True:
        xml = screen()
        hits = [n for n in re.findall(r"<node [^>]*>", xml)
                if re.search(rf'(?:text|content-desc)="{re.escape(label)}"', n)]
        if hits:
            x0, y0, x1, y1 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', hits[-1]).groups())
            adb("shell", f"input tap {(x0 + x1) // 2} {(y0 + y1) // 2}")
            return
        if time.time() > end:
            what_the_app_does()
            labels = sorted(set(re.findall(r'(?:text|content-desc)="([^"]+)"', xml)))
            sys.exit(f'"{label}" is not on the screen. There is: {labels}')
        time.sleep(1)


def until(condition, seconds: float) -> bool:
    end = time.time() + seconds
    while time.time() < end:
        if condition():
            return True
        time.sleep(1)
    return False


def two_page_pdf() -> bytes:
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Count 2 /Kids [3 0 R 4 0 R] >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] >>",
        # Longer than one encrypted chunk.
        b"<< /Length 150000 >>\nstream\n" + b"x" * 150_000 + b"\nendstream",
    ]
    out, offsets = b"%PDF-1.7\n", []
    for i, o in enumerate(objects, 1):
        offsets.append(len(out))
        out += b"%d 0 obj\n%s\nendobj\n" % (i, o)
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objects) + 1)
    out += b"".join(b"%010d 00000 n \n" % o for o in offsets)
    return out + b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objects) + 1, xref)


def head(path: str, n: int = 4) -> bytes:
    # Android 8's "head" only counts lines.
    return app(f'dd if="{path}" bs={n} count=1 2>/dev/null')


def nothing_readable(when: str) -> None:
    # %PDF starts every PDF, ff d8 ff every JPEG.
    paths = app("find ./files ./cache -type f").decode().splitlines()
    bad = [p for p in paths if (h := head(p)).startswith(b"%PDF") or h.startswith(b"\xff\xd8\xff")]
    check(f"no readable PDF or photo among the app's {len(paths)} files {when}", "./files/documents/Old.pdf" in paths and not bad, bad or paths)


def content(path: str) -> bytes:
    return adb("exec-out", f"content read --uri 'content://{PKG}.files/{path}' 2>/dev/null", ok=False)


def saved(path: str) -> int:
    """When a file was saved, in milliseconds, as an app is told: part of a document's address."""
    seconds, exact = app(f'stat -c "%Y %y" "{path}"').decode().split(" ", 1)
    # Before Android 14 apps see whole seconds.
    fraction = re.search(r":\d\d\.(\d+)", exact) if SDK >= 34 else None
    return int(seconds) * 1000 + (int(fraction.group(1)[:3]) if fraction else 0)


def main() -> None:
    global SDK
    phone.only_on_an_emulator()
    SDK = phone.sdk()
    adb("uninstall", PKG, ok=False)
    adb("install", "-g", sys.argv[1])
    old = two_page_pdf()
    app("mkdir -p files/documents files/originals files/scratch cache")
    app("cat > files/documents/Old.pdf", data=old)
    size = app("stat -c %s files/documents/Old.pdf").decode().strip()
    if size != str(len(old)):
        sys.exit(f"could not write the old PDF: {size} bytes")
    # "touch" on older versions does not know "-d @seconds".
    app(f"TZ=UTC touch -t {time.strftime('%Y%m%d%H%M.%S', time.gmtime(OLD_DATE))} files/documents/Old.pdf")
    app("cat > files/originals/left.jpg", data=b"\xff\xd8\xff left over")
    app("cat > files/scratch/half", data=b"%PDF half written")
    app("mkdir -p cache/camera")
    camera = ("cache/CameraX123.tmp", "cache/temp123tmp", "cache/camera/temp456tmp")
    for f in camera:
        app(f"cat > {f}", data=b"\xff\xd8\xff left over")

    adb("shell", f"am start -W -n {PKG}/.MainActivity")
    check("a PDF from before is encrypted", until(lambda: head("files/documents/Old.pdf") == b"AQV1", 30), head("files/documents/Old.pdf"))
    date = app("stat -c %Y files/documents/Old.pdf").decode().strip()
    check("it keeps its date", date == str(OLD_DATE), date)
    check("it is listed with its pages, so the PDF reader can open it", until(lambda: "2 pages" in screen(), 20))
    for folder in ("files/originals", "files/scratch"):
        check(f"leftovers in {folder} are gone", not files(folder), files(folder))
    left = app("find cache -type f").decode().split()
    check("leftover camera files are gone", not set(camera) & set(left), left)
    keys = [f for f in files("files/vault") if f.endswith(".key")]
    check("there is one library key", len(keys) == 1, files("files/vault"))

    ready = until(lambda: b"page finder ready" in adb("logcat", "-d", "-s", "AquaScan"), 30)
    check("the page finder starts", ready)
    print(adb("logcat", "-d", "-s", "AquaScan").decode(errors="replace"))
    for tag in ("ImageCapture", "TakePictureManager", "CapturePipeline", "CameraX", "CXCP"):
        adb("shell", f"setprop log.tag.{tag} DEBUG")
    if not ready:
        what_the_app_does()

    if phone.has_camera():
        tap("Scan")
        # The button is there before the camera is, and a photo taken that early fails.
        check("the camera opens", until(lambda: phone.camera_is_open(PKG), 40))
        tap("Capture", 40)
        tap("Review 1 page", 60)
    else:
        phone.put_picture()
        tap("Import photos")
        check("the picture is offered", until(lambda: phone.tile(screen()), 60))
        adb("shell", "input tap {} {}".format(*(phone.tile(screen()) or (0, 0))))
    until(lambda: files("files/originals"), 10)
    photos = files("files/originals")
    check("the photo of the scan in progress is kept", len(photos) == 1, photos)
    check("it is encrypted", all(head(f"files/originals/{p}") == b"AQV1" for p in photos))
    nothing_readable("while scanning")

    tap("Save PDF")
    check("the sheet opens", until(lambda: "Page size" in screen(), 30))
    before = texts()
    tap("Save PDF")  # the button of the sheet
    closed = until(lambda: "Page size" not in (screen() or "Page size"), 20)
    check("the sheet closes", closed, [before, texts()])
    is_saved = until(lambda: len(files("files/documents")) == 2, 180 if closed else 5)
    if not closed:
        tap("Save PDF")
        time.sleep(15)
        print("after a second tap:", texts(), files("files/documents"))
    check("the scan is saved", is_saved, [files("files/documents"), texts()])
    if not is_saved:
        what_the_app_does()
    new = next((f for f in files("files/documents") if f != "Old.pdf"), None)
    check("the photo is deleted after saving", until(lambda: not files("files/originals"), 20), files("files/originals"))
    check("no temporary file is left", not files("files/scratch"), files("files/scratch"))
    nothing_readable("after saving")

    # The system may read any provider, so this stands in for an app that was given the document.
    if b"cannot run as root" in adb("root", ok=False):
        sys.exit("this emulator does not allow adb root: use a google_apis image, not one with Google Play")
    adb("wait-for-device")
    time.sleep(2)
    check("a shared document is the original, byte for byte", content(f"documents/{OLD_DATE * 1000}/Old.pdf") == old)
    if new:
        pdf = content(f"documents/{saved('files/documents/' + new)}/" + new.replace(" ", "%20"))
        check("the new PDF is complete", pdf.startswith(b"%PDF-1.7") and pdf.rstrip().endswith(b"%%EOF"), pdf[:40] + b" ... " + pdf[-40:])
        check("the PDF reader can open it, too", until(lambda: re.search(r'"1 page.{1,6}· ', screen()), 20), re.findall(r'text="([^"]+)"', screen()))
        check("it does not carry its title", b"/Title" not in pdf)
    key = "vault/" + (keys[0] if keys else "x")
    for what, path in (
        ("a key", key),
        ("a key as a document", f"documents/{saved('files/' + key) if keys else 0}/..%2F{key.replace('/', '%2F')}"),
        ("a document saved at another time", f"documents/{OLD_DATE * 1000 + 1}/Old.pdf"),
        ("a missing document", f"documents/{OLD_DATE * 1000}/missing.pdf"),
    ):
        check(f"{what} cannot be opened", content(path) == b"")
    check("no temporary file is left after sharing", not files("files/scratch"), files("files/scratch"))

    crashes = adb("logcat", "-b", "crash", "-d").decode(errors="replace")
    check("no crash", PKG not in crashes, crashes[-3000:])
    if failures:
        sys.exit(f"{len(failures)} checks failed")
    print("Storage test passed")


main()
