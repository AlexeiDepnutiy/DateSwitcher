#!/usr/bin/env python3
"""Exercise the actual Android settings UI on an isolated Android emulator only."""

import argparse
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path


PACKAGE = "com.example.dateswitcher"
ACTIVITY = f"{PACKAGE}/.MainActivity"
SERVICE = f"{PACKAGE}/.DateService"
OVERLAY = "DateSwitcher controls"
RECT = r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"
DUMP_PATH = "/data/local/tmp/dateswitcher-ui.xml"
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
        ).splitlines()[-1]
        if activity.startswith(f"{package}/"):
            return package, label, activity
    raise RuntimeError("No compatible Clock or Calculator launcher is installed on this image")


def dump_ui():
    shell("rm", "-f", DUMP_PATH)
    result = shell("uiautomator", "dump", DUMP_PATH)
    if "dumped to" not in result.lower():
        return ()
    return list(ET.fromstring(shell("cat", DUMP_PATH)).iter("node"))


def ui_element(description, predicate):
    return wait_for(
        description,
        lambda: next((node for node in dump_ui() if predicate(node)), None),
        seconds=20,
    )


def by_label(label):
    return ui_element(
        f"visible UI label {label!r}",
        lambda node: label.casefold() in (
            node.get("text", "").casefold(), node.get("content-desc", "").casefold()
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


def overlay_frame():
    windows = shell("dumpsys", "window", "-a", "windows")
    for section in re.split(r"(?m)^\s+Window #\d+ ", windows):
        if not section.splitlines() or OVERLAY not in section.splitlines()[0]:
            continue
        if "mHasSurface=true" not in section:
            continue
        match = re.search(r"\b(?:frame|mFrame)=" + RECT, section)
        if match:
            return tuple(map(int, match.groups()))
    return None


def tap_overlay(*, stop):
    left, top, right, bottom = wait_for("floating controls window", overlay_frame, seconds=10)
    density_line = shell("wm", "density").splitlines()[-1]
    density_scale = int(density_line.rsplit(":", 1)[1]) / 160
    # The bottom row is 48dp high, with Continue on the left and Stop on the right.
    x = left + int((right - left) * (0.79 if stop else 0.30))
    y = max(top, bottom - round(25 * density_scale))
    tap(x, y)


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
        dump_ui()
        (directory / "screen.xml").write_text(shell("cat", DUMP_PATH), encoding="utf-8")
    except (OSError, ET.ParseError, subprocess.SubprocessError) as error:
        print(f"Could not capture screen.xml: {error}", flush=True)


def run(apk):
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    shell("wm", "dismiss-keyguard")
    adb("install", "-r", str(apk))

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
    tap_element(by_label(label))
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
    start = by_label("Старт")
    # UiAutomator detaches before the service starts its cycle, so it cannot suppress the service
    # while that service drives the Settings UI. All running-state checks use read-only dumps.
    time.sleep(0.75)
    start_epoch = int(shell("date", "+%s"))
    start_tick = time.monotonic()
    tap_element(start)

    wait_for(f"{START_DATE} and {label} foreground", lambda: phase(target, START_DATE))
    wait_for(f"{END_DATE} and {label} foreground", lambda: phase(target, END_DATE))
    time.sleep(2)
    if not phase(target, END_DATE):
        raise RuntimeError("Second launch changed date or left the target before Continue")
    tap_overlay(stop=False)
    wait_for(f"Continue opens {label} at {START_DATE}", lambda: phase(target, START_DATE))
    wait_for(f"second cycle opens {label} at {END_DATE}", lambda: phase(target, END_DATE))
    tap_overlay(stop=True)
    wait_for(
        "Stop restores the actual date and automatic time",
        lambda: foreground(PACKAGE)
        and shell("settings", "get", "global", "auto_time") == "1"
        and shell("date", "+%F") == restore_date_after(start_epoch, start_tick),
    )
    wait_for("floating controls disappear", lambda: overlay_frame() is None, seconds=10)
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
