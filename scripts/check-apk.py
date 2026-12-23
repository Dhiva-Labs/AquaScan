#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Checks that a built APK keeps AquaScan's privacy and security promises.

    ./scripts/check-apk.py offline|cloud debug|release app.apk

- The permissions are exactly the expected ones (no internet in the offline build).
- No component is present, or reachable from other apps, that we did not choose,
  and nothing else starts together with the app. This catches libraries that
  add their own, such as ONNX Runtime's telemetry.
- Backups, transfers to a new phone and unencrypted traffic are off; release
  builds cannot be debugged or profiled.
- The native libraries are the expected ones, for every kind of phone. They are
  hardened and load on phones with 16 KB memory pages.
- Java and Kotlin code comes only from the libraries we know. This looks at beta
  and release builds; debug builds still hold parts of libraries that nothing uses.
- Nothing else is packed: no photo, no key, no file nobody expects. The text
  recognition models are there.

Everything is read from the APK itself. Needs readelf, or ANDROID_HOME with an NDK.
"""
import glob
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile

A = "{http://schemas.android.com/apk/res/android}"
APP = "com.dhivalabs.aquascan"

PERMISSIONS = {
    "offline": {"android.permission.CAMERA"},
    "cloud": {"android.permission.CAMERA", "android.permission.INTERNET"},
}
# Android finds the attributes of a manifest by these numbers, not by their names.
ATTRIBUTES = {
    0x01010003: "name",
    0x01010006: "permission",
    0x0101000F: "debuggable",
    0x01010010: "exported",
    0x01010280: "allowBackup",
    0x010104EC: "usesCleartextTraffic",
    0x01010527: "networkSecurityConfig",
    0x0101063E: "dataExtractionRules",
}
# Name -> may other apps reach it?
COMPONENTS = {
    f"{APP}.MainActivity": True,
    f"{APP}.data.DocumentProvider": False,
    "androidx.startup.InitializationProvider": False,
    # Only the system can use it (guarded by android.permission.DUMP).
    "androidx.profileinstaller.ProfileInstallReceiver": True,
    # CameraX: holds settings, is disabled and never runs.
    "androidx.camera.core.impl.MetadataHolderService": False,
}
# What androidx.startup runs when the app starts.
INITIALIZERS = {
    "androidx.emoji2.text.EmojiCompatInitializer",
    "androidx.lifecycle.ProcessLifecycleInitializer",
    "androidx.profileinstaller.ProfileInstallerInitializer",
}
ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64"}
LIBRARIES = {
    "libaquascan_jni.so",
    "libonnxruntime.so",
    "libonnxruntime4j_jni.so",
    # CameraX: converts camera frames.
    "libimage_processing_util_jni.so",
    "libsurface_util_jni.so",
    # Compose: draws paths.
    "libandroidx.graphics.path.so",
}
# Every class of a beta or release build is in one of these packages. A new library
# shows up here first: find out what it does before adding it.
PACKAGES = (
    "com/dhivalabs/aquascan/",
    "ai/onnxruntime/",
    "androidx/",
    "kotlin/",
    "kotlinx/coroutines/",
    "_COROUTINE/",
    # What CameraX is put together with: wiring and counters.
    "dagger/",
    "jakarta/inject/",
    "javax/inject/",
    "kotlinx/atomicfu/",
    # Annotations and the interface behind AndroidX futures: no code that does anything.
    "com/google/common/util/concurrent/ListenableFuture",
    "org/intellij/lang/annotations/",
    "org/jetbrains/annotations/",
    "org/jspecify/annotations/",
    # Parts of newer Java and Android versions for older phones, added by the build tools and AndroidX.
    "j$/",
    "android/",
)
MODELS = {f"assets/ocr/{n}" for n in ("det.onnx", "orient.onnx", "en.onnx", "en.txt", "hi.onnx", "hi.txt", "ta.onnx", "ta.txt", "MODELS.txt")}
FILES = re.compile("|".join((
    r"AndroidManifest\.xml|resources\.arsc|classes\d*\.dex",
    r"res/.+\.(xml|png|webp|ttf)",  # pictures: small ones only, see below
    r"assets/dexopt/baseline\.profm?",
    r"assets/models/[a-z0-9_-]+\.onnx",
    r"META-INF/.+\.(version|kotlin_module|properties|MF|SF|RSA)|META-INF/services/[\w.$]+|META-INF/.*(LICENSE|NOTICE).*",
    r"META-INF/version-control-info\.textproto",  # the commit it was built from
    r"kotlin/.+\.kotlin_builtins|DebugProbesKt\.bin|kotlin-tooling-metadata\.json",
    r"lib/[^/]+/[^/]+\.so",
)))
BIGGEST_PICTURE = 30_000
CLOUD_COMPONENTS = {f"{APP}.cloud.DriveReturnActivity": True}

errors = []


def expect(ok, message):
    if not ok:
        errors.append(message)


def strings(xml, start):
    """The texts of the string pool at [start] of a compiled XML file."""
    count, _, flags, first = struct.unpack_from("<4I", xml, start + 8)
    for offset in struct.unpack_from(f"<{count}I", xml, start + 28):
        at = start + first + offset
        if flags & 0x100:  # UTF-8: the length in characters, the length in bytes, the text
            for _ in range(2):
                size, at = xml[at], at + 1
                if size & 0x80:
                    size, at = (size & 0x7F) << 8 | xml[at], at + 1
            yield xml[at : at + size].decode()
        else:
            size, at = struct.unpack_from("<H", xml, at)[0], at + 2
            if size & 0x8000:
                size, at = (size & 0x7FFF) << 16 | struct.unpack_from("<H", xml, at)[0], at + 2
            yield xml[at : at + 2 * size].decode("utf-16-le")


def read_manifest(path):
    """The manifest inside an APK, which the build tools have compiled."""
    with zipfile.ZipFile(path) as apk:
        xml = apk.read("AndroidManifest.xml")
    kind, at, size = struct.unpack_from("<HHI", xml)
    if kind != 3 or size != len(xml):
        sys.exit(f"{path}: the manifest cannot be read")
    texts, ids, tree = [], (), ET.TreeBuilder()
    while at < size:
        kind, header, length = struct.unpack_from("<HHI", xml, at)
        if kind == 0x0001:
            texts = list(strings(xml, at))
        elif kind == 0x0180:
            ids = struct.unpack_from(f"<{(length - header) // 4}I", xml, at + header)
        elif kind == 0x0102:
            tag, start, step, count = struct.unpack_from("<IHHH", xml, at + header + 4)
            attributes = {}
            for i in range(count):
                _, name, _, _, _, form, value = struct.unpack_from("<IIIHBBI", xml, at + header + start + i * step)
                name = A + ATTRIBUTES[ids[name]] if name < len(ids) and ids[name] in ATTRIBUTES else texts[name]
                attributes[name] = texts[value] if form == 0x03 else str(value != 0).lower() if form == 0x12 else f"{value:#x}"
            tree.start(texts[tag], attributes)
        elif kind == 0x0103:
            tree.end(texts[struct.unpack_from("<I", xml, at + header + 4)[0]])
        at += length
    return tree.close()


def check_manifest(path, flavor, release):
    root = read_manifest(path)
    package = root.get("package")
    used = {e.get(A + "name") for tag in ("uses-permission", "uses-permission-sdk-23") for e in root.findall(tag)}
    # AndroidX adds this one for its own broadcasts; only this app can hold it.
    used.discard(f"{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    expect(used == PERMISSIONS[flavor], f"permissions are {sorted(used)}, expected {sorted(PERMISSIONS[flavor])}")

    app = root.find("application")
    expect(app.get(A + "name") == f"{APP}.AquaScanApp", f"the application class is {app.get(A + 'name')}")
    expect(app.get(A + "allowBackup") == "false", "allowBackup is not false")
    # On some phones allowBackup does not stop a transfer to a new phone, but these rules do.
    expect(app.get(A + "dataExtractionRules") is not None, "dataExtractionRules is not set")
    expect(app.get(A + "usesCleartextTraffic") == "false", "usesCleartextTraffic is not false")
    # It would override usesCleartextTraffic.
    expect(app.get(A + "networkSecurityConfig") is None, "a network security config is set")
    if release:
        expect(app.get(A + "debuggable") in (None, "false"), "the release build is debuggable")
        expect(app.find("profileable") is None, "the release build is profileable")

    allowed = dict(COMPONENTS, **(CLOUD_COMPONENTS if flavor == "cloud" else {}))
    for tag in ("activity", "activity-alias", "service", "receiver", "provider"):
        for e in app.findall(tag):
            name = e.get(A + "name")
            if name.startswith("."):
                name = package + name
            if name not in allowed:
                errors.append(f"unexpected {tag} {name}")
                continue
            exported = e.get(A + "exported") == "true"
            expect(exported == allowed[name], f"{tag} {name}: exported is {exported}, expected {allowed[name]}")
            if name.startswith("androidx.") and exported:
                expect(e.get(A + "permission") == "android.permission.DUMP", f"{name} is not guarded")
            if name == "androidx.startup.InitializationProvider":
                started = {m.get(A + "name") for m in e.findall("meta-data")}
                expect(started <= INITIALIZERS, f"starts with the app: {sorted(started - INITIALIZERS)}")


def classes(dex):
    """The names of the classes a .dex file defines, such as kotlin/Unit."""
    u32 = lambda at: struct.unpack_from("<I", dex, at)[0]
    strings, types = u32(0x3C), u32(0x44)
    count, defs = u32(0x60), u32(0x64)
    for i in range(count):
        at = u32(strings + 4 * u32(types + 4 * u32(defs + 32 * i)))
        while dex[at] & 0x80:  # the length, a LEB128 number
            at += 1
        yield dex[at + 1 : dex.index(b"\0", at)].decode(errors="replace").removeprefix("L").removesuffix(";")


def check_contents(path, release):
    with zipfile.ZipFile(path) as apk:
        names = set()
        for e in apk.infolist():
            if e.is_dir():
                continue
            names.add(e.filename)
            known = e.filename in MODELS or FILES.fullmatch(e.filename)
            expect(known, f"unexpected file {e.filename}")
            if e.filename.endswith((".png", ".webp")):
                expect(e.file_size <= BIGGEST_PICTURE, f"{e.filename} is a big picture ({e.file_size} bytes)")
        expect(MODELS <= names, f"text recognition would not work, missing: {sorted(MODELS - names)}")
        if not release:
            return
        strange = {}
        for name in sorted(n for n in names if re.fullmatch(r"classes\d*\.dex", n)):
            for c in classes(apk.read(name)):
                if not c.startswith(PACKAGES):
                    strange.setdefault("/".join(c.split("/")[:3]), c)
        expect(not strange, f"code from unknown libraries: {sorted(strange.values())[:100]}")


def readelf(*args):
    sdk = os.environ.get("ANDROID_HOME", "")
    ndk = sorted(glob.glob(f"{sdk}/ndk/*/toolchains/llvm/prebuilt/*/bin/llvm-readelf"))
    tool = shutil.which("readelf") or shutil.which("llvm-readelf") or (ndk[-1] if ndk else None)
    if not tool:
        sys.exit("readelf was not found: install binutils, or set ANDROID_HOME to an Android SDK with an NDK")
    return subprocess.run([tool, *args], capture_output=True, text=True, check=True).stdout


def check_native(path):
    seen = set()
    with zipfile.ZipFile(path) as apk, tempfile.TemporaryDirectory() as tmp:
        for entry in apk.namelist():
            # Code can hide under any name, so look at what a file is.
            with apk.open(entry) as f:
                native = f.read(4) == b"\x7fELF"
            if not native:
                expect(not entry.endswith(".so"), f"{entry}: not a library")
                continue
            if not re.fullmatch(r"lib/[^/]+/[^/]+\.so", entry):
                errors.append(f"native code in an unexpected place: {entry}")
                continue
            abi, lib = entry.split("/")[1:]
            seen.add((abi, lib))
            file = apk.extract(entry, tmp)
            out = readelf("-lW", "-dW", file)
            expect("GNU_RELRO" in out, f"{entry}: no RELRO")
            expect(re.search(r"BIND_NOW|FLAGS_1.*NOW", out), f"{entry}: lazy binding")
            expect("TEXTREL" not in out, f"{entry}: text relocations")
            if lib == "libaquascan_jni.so":
                symbols = readelf("--dyn-syms", "-W", file)
                expect("__stack_chk_fail" in symbols, f"{entry}: no stack protector")
            stack = re.search(r"GNU_STACK.*", out)
            expect(stack and "RWE" not in stack.group(), f"{entry}: executable stack")
            if abi in ("arm64-v8a", "x86_64"):
                aligns = [int(m, 16) for m in re.findall(r"^\s*LOAD\s.*\s(0x[0-9a-f]+)$", out, re.M)]
                expect(aligns and min(aligns) >= 0x4000, f"{entry}: not aligned for 16 KB pages")
    wanted = {(abi, lib) for abi in ABIS for lib in LIBRARIES}
    expect(seen <= wanted, f"unexpected native libraries: {sorted(seen - wanted)}")
    expect(wanted <= seen, f"missing native libraries: {sorted(wanted - seen)}")
    return sorted(seen)


def main():
    if len(sys.argv) != 4 or sys.argv[1] not in PERMISSIONS or sys.argv[2] not in ("debug", "release"):
        sys.exit(__doc__)
    flavor, kind, apk = sys.argv[1:]
    check_manifest(apk, flavor, kind == "release")
    check_contents(apk, kind == "release")
    libs = check_native(apk)
    for e in errors:
        print(f"::error title=APK check ({flavor} {kind})::{e}")
    if errors:
        sys.exit(1)
    print(f"{flavor} {kind}: permissions, components, {len(libs)} native libraries and all files are as expected")


if __name__ == "__main__":
    main()
