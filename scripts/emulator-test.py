#!/usr/bin/env python3
"""Exercise the actual Android settings UI on an isolated Android emulator only."""

import argparse
import base64
import os
import re
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path


PACKAGE = "com.example.dateswitcher"
ACTIVITY = f"{PACKAGE}/.MainActivity"
SERVICE = f"{PACKAGE}/.DateService"
PROBE = f"{PACKAGE}.check/.UiProbe"
RECT = r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"
START_DATE = "2015-01-01"
END_DATE = "2037-12-31"
TARGETS = (
    ("com.android.deskclock", "Clock"),
    ("com.google.android.deskclock", "Clock"),
    ("com.android.calculator2", "Calculator"),
    ("com.google.android.calculator", "Calculator"),
)


def adb(*args, raw=False):
    result = subprocess.run(
        ("adb", *args), check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30
    )
    return result.stdout if raw else result.stdout.decode("utf-8").strip()


def shell(*args):
    return adb("shell", *args)


def wait_for(description, check, seconds=100):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = check()
        if value:
            print(f"PASS: {description}", flush=True)
            return value
        time.sleep(0.35)
    raise RuntimeError(f"Timed out: {description}")


def find_launcher():
    for package, label in TARGETS:
        activity = shell(
            "cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
            "-c", "android.intent.category.LAUNCHER", "-p", package
        ).splitlines()
        activity = activity[-1] if activity else ""
        if activity.startswith(f"{package}/"):
            return package, label, activity
    raise RuntimeError("No compatible Clock or Calculator launcher is installed on this image")


def build_and_install_probe():
    sdk_home = os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"]
    sdk = Path(sdk_home)
    tools = sdk / "build-tools" / "35.0.0"
    platform = sdk / "platforms" / "android-35" / "android.jar"
    source = Path(__file__).resolve().parent
    with tempfile.TemporaryDirectory(prefix="dateswitcher-probe-") as workdir:
        work = Path(workdir)
        unsigned = work / "probe-unsigned.apk"
        aligned = work / "probe-aligned.apk"
        signed = work / "probe.apk"
        key = work / "probe.jks"
        subprocess.run(["javac", "-encoding", "UTF-8", "--release", "8", "-classpath", platform,
                        "-d", work, source / "UiProbe.java"], check=True)
        subprocess.run([tools / "d8", "--lib", platform, "--min-api", "35", "--output", work,
                        work / "com/example/dateswitcher/check/UiProbe.class"], check=True)
        subprocess.run([tools / "aapt2", "link", "-o", unsigned, "-I", platform, "--manifest",
                        source / "probe-manifest.xml"], check=True)
        with zipfile.ZipFile(unsigned, "a") as archive:
            archive.write(work / "classes.dex", "classes.dex")
        subprocess.run([tools / "zipalign", "-f", "4", unsigned, aligned], check=True)
        subprocess.run(["keytool", "-genkeypair", "-keystore", key, "-storepass", "android",
                        "-keypass", "android", "-alias", "probe", "-keyalg", "RSA", "-dname",
                        "CN=DateSwitcher Emulator Probe", "-validity", "1000"], check=True)
        subprocess.run([tools / "apksigner", "sign", "--ks", key, "--ks-pass", "pass:android",
                        "--out", signed, aligned], check=True)
        adb("install", "-r", str(signed))


def snapshot():
    result = shell("am", "instrument", "-w", "-r", PROBE)
    encoded = re.search(r"(?m)^INSTRUMENTATION_RESULT: snapshot=(\S+)$", result)
    if encoded is None:
        raise RuntimeError(f"No UI snapshot returned: {result}")
    return base64.b64decode(encoded.group(1))


def dump_ui():
    return list(ET.fromstring(snapshot()).iter("node"))


def ui_element(description, predicate):
    return wait_for(
        description,
        lambda: next((node for node in dump_ui() if predicate(node)), None),
        seconds=20,
    )


def by_label(label, *, enabled=False, overlay=False, alternate=None):
    labels = {label.casefold()}
    if alternate:
        labels.add(alternate.casefold())
    return ui_element(
        f"visible UI label {label!r}",
        lambda node: (
            (not enabled or node.get("enabled") == "true")
            and (not overlay or node.get("overlay") == "true")
            and (node.get("text", "").casefold() in labels or node.get("content-desc", "").casefold() in labels)
        ),
    )


def tap(x, y):
    shell("input", "tap", str(x), str(y))


def tap_element(element):
    bounds = re.fullmatch(RECT, element.get("bounds", ""))
    if bounds is None:
        raise RuntimeError(f"No clickable bounds for {element.attrib}")
    left, top, right, bottom = map(int, bounds.groups())
    tap((left + right) // 2, (top + bottom) // 2)


def foreground(package):
    windows = shell("dumpsys", "window", "windows")
    return any(package + "/" in line for line in windows.splitlines() if "mCurrentFocus=" in line)


def phase(package, date):
    return shell("date", "+%F") == date and foreground(package)


def restore_date_after(start_epoch, start_tick):
    estimated_epoch = start_epoch + int(time.monotonic() - start_tick)
    return shell("date", "-d", f"@{estimated_epoch}", "+%F")


def capture_failure(directory):
    directory.mkdir(parents=True, exist_ok=True)
    diagnostics = (
        ("activity.txt", ("shell", "dumpsys", "activity", "activities")),
        ("windows.txt", ("shell", "dumpsys", "window", "-a", "windows")),
        ("clock.txt", ("shell", "dumpsys", "time_detector")),
        ("logcat.txt", ("logcat", "-d", "-t", "1500")),
        ("screen.png", ("exec-out", "screencap", "-p")),
    )
    for name, command in diagnostics:
        try:
            (directory / name).write_bytes(adb(*command, raw=True))
        except (OSError, subprocess.SubprocessError) as error:
            print(f"Could not capture {name}: {error}", flush=True)
    try:
        (directory / "screen.xml").write_bytes(snapshot())
    except (OSError, RuntimeError, subprocess.SubprocessError) as error:
        print(f"Could not capture screen.xml: {error}", flush=True)


def run(apk):
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    shell("wm", "dismiss-keyguard")
    adb("install", "-r", str(apk))
    build_and_install_probe()

    # CI setup equivalent to enabling the service in Settings. DateSwitcher changes every tested
    # date itself using the system screen.
    shell("settings", "put", "secure", "enabled_accessibility_services", SERVICE)
    shell("settings", "put", "secure", "accessibility_enabled", "1")
    shell("settings", "put", "global", "auto_time", "1")
    shell("settings", "put", "secure", "show_ime_with_hard_keyboard", "1")

    target, label, target_activity = find_launcher()
    shell("am", "start", "-W", "-n", target_activity)
    wait_for(f"{label} opens standalone", lambda: foreground(target), seconds=15)
    shell("am", "start", "-W", "-n", ACTIVITY)
    tap_element(by_label("Выбрать приложение"))
    tap_element(by_label(label, alternate=f"{label}\n{target}"))
    delay = ui_element(
        "first-run delay field",
        lambda node: node.get("class") == "android.widget.EditText" and node.get("package") == PACKAGE,
    )
    tap_element(delay)
    shell("input", "keyevent", "KEYCODE_MOVE_END")
    for _ in delay.get("text", ""):
        shell("input", "keyevent", "KEYCODE_DEL")
    shell("input", "text", "15")
    ui_element(
        "15-second first run",
        lambda node: node.get("class") == "android.widget.EditText" and node.get("text") == "15",
    )
    shell("input", "keyevent", "KEYCODE_BACK")
    start = by_label("Старт", enabled=True)
    start_epoch = int(shell("date", "+%s"))
    start_tick = time.monotonic()
    tap_element(start)

    wait_for(f"{START_DATE} and {label} foreground", lambda: phase(target, START_DATE))
    wait_for(f"{END_DATE} and {label} foreground", lambda: phase(target, END_DATE))
    time.sleep(2)
    if not phase(target, END_DATE):
        raise RuntimeError("Second launch changed date or left the target before Continue")
    tap_element(by_label("Продолжить", enabled=True, overlay=True))
    wait_for(f"Continue opens {label} at {START_DATE}", lambda: phase(target, START_DATE))
    wait_for(f"second cycle opens {label} at {END_DATE}", lambda: phase(target, END_DATE))
    tap_element(by_label("Стоп", enabled=True, overlay=True))
    wait_for(
        "Stop restores the actual date and automatic time",
        lambda: foreground(PACKAGE)
        and shell("settings", "get", "global", "auto_time") == "1"
        and shell("date", "+%F") == restore_date_after(start_epoch, start_tick),
    )
    wait_for(
        "floating controls disappear",
        lambda: not any(node.get("overlay") == "true" for node in dump_ui()),
        seconds=10,
    )
    by_label("Выполнено циклов: 2")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--diagnostics", type=Path, default=Path("emulator-test-results"))
    args = parser.parse_args()
    if shell("getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("This test is only for a disposable Android emulator")
    try:
        run(args.apk)
    except Exception:
        capture_failure(args.diagnostics)
        raise


if __name__ == "__main__":
    main()
