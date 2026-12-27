"""Collect Android counters only. No screenshots, UI automation or game input."""
import argparse
import csv
import re
import subprocess
import time


def field(text, pattern):
    match = re.search(pattern, text, re.MULTILINE)
    return match.group(1) if match else ""


def sample(dump, package):
    mem = dump("meminfo", package)
    cpu = dump("cpuinfo")
    power = dump("battery")
    thermal = dump("thermalservice")
    graphics = dump("gfxinfo", package)
    return [
        field(mem, r"TOTAL PSS:\s+(\d+)") or field(mem, r"^\s*TOTAL\s+(\d+)"),
        field(cpu, r"^\s*([\d.]+)%\s+\d+/" + re.escape(package) + r":"),
        field(power, r"^\s*level:\s*(\d+)"),
        field(power, r"^\s*temperature:\s*(-?\d+)"),
        field(thermal, r"Thermal Status:\s*(\d+)"),
        field(graphics, r"Total frames rendered:\s*(\d+)"),
        field(graphics, r"Janky frames:\s*(\d+)"),
    ]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output")
    parser.add_argument("--serial")
    parser.add_argument("--minutes", type=float, default=30)
    parser.add_argument("--interval", type=int, default=30)
    parser.add_argument("--package", choices=["com.wutflow.app", "com.wutflow.app.gridtest",
                                               "com.supercell.hayday"], default="com.wutflow.app")
    args = parser.parse_args()
    if args.interval < 5 or args.minutes < 0:
        parser.error("interval must be at least 5 s and minutes must be non-negative")
    adb = ["adb"] + (["-s", args.serial] if args.serial else [])
    subprocess.run(adb + ["get-state"], check=True)

    def dump(*params):
        try:
            return subprocess.run(adb + ["shell", "dumpsys", *params], text=True,
                                  stdout=subprocess.PIPE, timeout=15, check=True).stdout
        except (subprocess.TimeoutExpired, subprocess.CalledProcessError):
            return ""

    start = time.monotonic()
    with open(args.output, "x", newline="", encoding="utf-8") as stream:
        rows = csv.writer(stream)
        rows.writerow(["elapsed_s", "package", "pss_kb", "cpu_pct", "battery_level",
                       "battery_deci_c", "thermal_status", "ui_frames_total", "ui_jank_total"])
        while True:
            elapsed = time.monotonic() - start
            rows.writerow([round(elapsed, 2), args.package, *sample(dump, args.package)])
            stream.flush()
            if elapsed >= args.minutes * 60:
                return
            time.sleep(max(0, min(elapsed + args.interval, args.minutes * 60)
                           - (time.monotonic() - start)))


if __name__ == "__main__":
    main()
