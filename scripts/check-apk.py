#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Checks that a built APK keeps AquaScan's privacy and security promises.

    ./scripts/check-apk.py offline|cloud debug|release merged/AndroidManifest.xml app.apk

- The permissions are exactly the expected ones (no internet in the offline build).
- No component is present, or reachable from other apps, that we did not choose,
  and nothing else starts together with the app. This catches libraries that
  add their own, such as ONNX Runtime's telemetry.
- Backups and unencrypted traffic are off; release builds are not debuggable.
- The native libraries are the expected ones, for every kind of phone. They are
  hardened and load on phones with 16 KB memory pages.

Needs readelf (binutils).
"""
import re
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
CLOUD_COMPONENTS = {f"{APP}.cloud.DriveReturnActivity": True}

errors = []


def expect(ok, message):
    if not ok:
        errors.append(message)


def check_manifest(path, flavor, release):
    root = ET.parse(path).getroot()
    package = root.get("package")
    used = {e.get(A + "name") for tag in ("uses-permission", "uses-permission-sdk-23") for e in root.findall(tag)}
    # AndroidX adds this one for its own broadcasts; only this app can hold it.
    used.discard(f"{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    expect(used == PERMISSIONS[flavor], f"permissions are {sorted(used)}, expected {sorted(PERMISSIONS[flavor])}")

    app = root.find("application")
    expect(app.get(A + "allowBackup") == "false", "allowBackup is not false")
    expect(app.get(A + "usesCleartextTraffic") == "false", "usesCleartextTraffic is not false")
    # It would override usesCleartextTraffic.
    expect(app.get(A + "networkSecurityConfig") is None, "a network security config is set")
    if release:
        expect(app.get(A + "debuggable") in (None, "false"), "the release build is debuggable")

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
            out = subprocess.run(["readelf", "-lW", "-dW", file], capture_output=True, text=True, check=True).stdout
            expect("GNU_RELRO" in out, f"{entry}: no RELRO")
            expect(re.search(r"BIND_NOW|FLAGS_1.*NOW", out), f"{entry}: lazy binding")
            expect("TEXTREL" not in out, f"{entry}: text relocations")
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
    if len(sys.argv) != 5 or sys.argv[1] not in PERMISSIONS or sys.argv[2] not in ("debug", "release"):
        sys.exit(__doc__)
    flavor, kind, manifest, apk = sys.argv[1:]
    check_manifest(manifest, flavor, kind == "release")
    libs = check_native(apk)
    for e in errors:
        print(f"::error title=APK check ({flavor} {kind})::{e}")
    if errors:
        sys.exit(1)
    print(f"{flavor} {kind}: permissions, components and {len(libs)} native libraries are as expected")


if __name__ == "__main__":
    main()
