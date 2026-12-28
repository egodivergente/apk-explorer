"""Replay a native Explorer reference on an explicitly selected Android device.

No installation, force-stop or physical-screen input. Requires ADB and APK
Explorer 1.1.0 or later installed on the phone: the engine runs from it. --apk
runs another build of the engine instead (pushed, used and removed). Captures
run on the virtual display.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile
import uuid
import zipfile

import native_engine

#: Same as the app.
MAX_JSON_BYTES = 8000000


def with_capture_steps(route, raw, report):
    """The route to push: with the steps at which the reference kept a screen, as the app does, so that
    the replay keeps the same screens. Without that list the engine keeps one after every step."""
    states = report.get("states") if isinstance(report, dict) else None
    last = len(route["steps"])
    kept = sorted({s["route_step"] for s in states or [] if isinstance(s, dict)
                   and type(s.get("route_step")) is int and 0 <= s["route_step"] <= last})
    if not kept:
        return raw
    return json.dumps({**route, "capture_steps": kept}, ensure_ascii=False).encode("utf-8")


def load(reference):
    """The route of an export, checked, as (route, bytes to push). A cut or inconsistent route is refused."""
    with zipfile.ZipFile(reference) as z:
        entry = z.getinfo("route.json")
        if entry.file_size > MAX_JSON_BYTES:
            raise ValueError("Route exceeds size limit")
        raw = z.read(entry)
        route = json.loads(raw)
        report = None
        if "agent.json" in z.namelist():
            agent_entry = z.getinfo("agent.json")
            if agent_entry.file_size > MAX_JSON_BYTES:
                raise ValueError("Evidence report exceeds size limit")
            report = json.loads(z.read(agent_entry))
            if not isinstance(report, dict):
                raise ValueError("Invalid evidence report")
    package = route["package"]
    if not re.fullmatch(r"[A-Za-z]\w*(\.[A-Za-z]\w*)+", package):
        raise ValueError("Invalid package")
    total = route.get("total_steps", len(route["steps"]))
    if (route.get("schema") != 1 or route.get("mode", "explore") != "explore"
            or route.get("truncated", False) is not False
            or not 0 < len(route["steps"]) <= native_engine.MAX_ROUTE_STEPS
            or type(total) is not int or total != len(route["steps"])):
        raise ValueError("Unsupported or truncated route")
    if report is not None:
        reported_route = report.get("route")
        if (report.get("route_truncated", False) is not False
                or ("route_total_steps" in report and (type(report["route_total_steps"]) is not int or report["route_total_steps"] != len(route["steps"])))
                or (reported_route is not None and reported_route != route)):
            raise ValueError("Evidence report indicates an incomplete or inconsistent route")
    return route, with_capture_steps(route, raw, report)


def replay(reference, output, apk, adb, serial):
    """Replays the route of `reference` into the new ZIP `output`. `apk` None runs the engine of the installed app."""
    if output.exists():
        raise ValueError("Output already exists; choose a new ZIP")
    route, plan_bytes = load(reference)
    package = route["package"]
    prefix = "/data/local/tmp/apk-explorer-" + uuid.uuid4().hex

    def run(*args, timeout=30, check=True):
        return subprocess.run([str(adb), "-s", serial, *args], check=check,
                              capture_output=True, text=True, timeout=timeout)

    model = run("shell", "getprop", "ro.product.model").stdout.strip()
    engine = None if apk else native_engine.require(lambda line: run("shell", line, check=False).stdout)["apk"]
    with tempfile.TemporaryDirectory() as temporary:
        plan = Path(temporary) / "route.json"
        plan.write_bytes(plan_bytes)
        try:
            if engine is None:
                run("push", str(apk), prefix + ".apk", timeout=90)
                engine = prefix + ".apk"
            run("push", str(plan), prefix + ".json")
            result = run("shell", native_engine.command(engine, "Engine", [package, "1", prefix + ".zip", prefix + ".json"]),
                         timeout=native_engine.SESSION_TIMEOUT + 20 * len(route["steps"]), check=False)
            output.parent.mkdir(parents=True, exist_ok=True)
            run("pull", prefix + ".zip", str(output), timeout=900)
            with zipfile.ZipFile(output) as z:
                report = json.loads(z.read("agent.json"))
            return {"zip": str(output.resolve()), "device": model,
                    "status": report["status"], "captures": len(report["states"]),
                    "error": report.get("error"), "process_exit": result.returncode}
        finally:
            run("shell", "rm", "-f", prefix + ".apk", prefix + ".json", prefix + ".zip", check=False)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("reference", type=Path)
    p.add_argument("--out", required=True, type=Path)
    p.add_argument("--serial", required=True)
    p.add_argument("--adb", default="adb", type=Path)
    p.add_argument("--apk", type=Path, help="Engine build to push instead of the installed app (e.g. android/app/build/outputs/apk/debug/app-debug.apk)")
    args = p.parse_args()
    result = replay(args.reference, args.out, args.apk, args.adb, args.serial)
    print(json.dumps(result, ensure_ascii=False))
    return 0 if result["status"] == "replay_complete" else 2


if __name__ == "__main__":
    raise SystemExit(main())
