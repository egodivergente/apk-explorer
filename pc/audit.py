"""Full audits of an Android app from the computer: reproduce a problem, find it in the code and check that it is fixed.

  run        audits an installed app, or repeats the route of an earlier audit
  show       issues of an audit
  compare    two audits: builds, phones or conditions
  verify     whether one issue is fixed in the second audit
  locate     where the code may cause an issue (only reads the project)
  prepare    a new branch in a separate copy to fix it (needs --allow-changes)
  scenarios  which conditions and events this device allows
  events     pause, recreation, rotation, process death, network loss… and what the app keeps
  overdraw   how many times the app paints each point of the screen it is on
  restore    puts back settings left behind by an interrupted scenario
  farm       the same audit on physical phones of AWS Device Farm (devices, plan, submit, status, fetch, clean)

Needs ADB and an APK Explorer with Full audit (build 12 or later) on the phone. Audits run on a virtual display. Conditions and events change
settings of the device: only on emulators, farm phones and test phones named with --test-device, and always put back.
Exit codes: 0 fine, 1 problem, 2 regressions or an issue not fixed.
"""
import argparse
import json
from pathlib import Path
import shutil
import sys
import tempfile
import zipfile

import audit_farm as farm
import audit_report as report
from audit_report import AuditError, say
import audit_scenarios as scenarios
import audit_source as source
import native_engine
import replay_capture


def whole(text):
    """A whole number from 1 up, as written. Nothing is trimmed in silence."""
    if not (text.isascii() and text.isdigit()) or not 1 <= int(text) <= native_engine.MAX_INT:
        raise argparse.ArgumentTypeError(say("tiene que ser un número entero de 1 en adelante", "it has to be a whole number from 1 up"))
    return int(text)


def ask(o, scenario):
    """The request for the engine, from the options of `run` or `farm plan`."""
    if bool(o.package) == bool(o.repeat):
        raise AuditError(say("Indica una app o --repeat AUDITORIA.zip, una de las dos.", "Give an app or --repeat AUDIT.zip, one of them."))
    if not o.repeat:
        if not native_engine.PACKAGE_NAME.fullmatch(o.package):
            raise AuditError(say("Eso no es el paquete de una app.", "That is not the package of an app."))
        return scenarios.request(o.package, o.max, rounds=o.rounds, scenario=scenario)
    reference = Path(o.repeat)
    try:
        route, raw = replay_capture.load(reference / "session.zip" if reference.is_dir() else reference)
    except (KeyError, TypeError):
        raise AuditError(say("Ese ZIP no lleva un recorrido que se pueda repetir.", "That ZIP has no route that can be repeated.")) from None
    return scenarios.request(route["package"], o.max, json.loads(raw), o.rounds, scenario)



def note(text):
    print(text, file=sys.stderr)


def run(o):
    asked = ask(o, o.scenario)
    adb = scenarios.Adb(o.serial, o.adb)
    scenarios.allowed(adb, asked["package"], o.allow)
    files = scenarios.audit(adb, asked, o.out, o.test_device, note)
    result = {"audit": str(Path(o.out).resolve()), "zip": str((Path(o.out) / "session.zip").resolve()), "issues": report.items(files["issues"]["issues"])}
    if o.repeat:
        try:
            result["comparison"] = report.compare(report.read(o.repeat), files)
        except AuditError as exc:  # the reference was a plain run, without an audit
            note(str(exc))
    text = report.show(files) + ("\n\n" + report.show_comparison(result["comparison"]) if "comparison" in result else "") + "\n" + result["zip"]
    return result, text, 0


def show(o):
    files = report.read(o.audit)
    return (report.find(files, o.issue), None, 0) if o.issue else (files["issues"], report.show(files), 0)


def compare(o):
    result = report.compare(report.read(o.before), report.read(o.after))
    return result, report.show_comparison(result), 2 if any(result["regressions"].values()) else 0


def verify(o):
    result = report.verify(report.read(o.before), report.read(o.after), o.issue)
    text = say("Arreglada: se volvió a pasar por ahí y ya no aparece.", "Fixed: that place was visited again and it is no longer there.") if result["fixed"] else \
        say("Sigue ahí.", "Still there.") if result["issue"]["state"] == "sigue" else report.word(result["issue"]["state"])
    if not result["same_conditions"]:
        text += "\n" + say("Ojo: las condiciones no eran las mismas.", "Careful: the conditions were not the same.")
    return result, text, 0 if result["fixed"] else 2


def locate(o):
    result = source.locate(report.read(o.audit), o.issue, o.project)
    text = "\n".join([f"[{c['confidence']}] {c['file']}:{c['line']}  {c['why']}\n    {c['code']}" for c in result["candidates"]] or [say("Nada en el código coincide con lo que se ve.", "Nothing in the code matches what is seen.")])
    return result, text + "\n" + result["note"], 0


def prepare(o):
    files = report.read(o.audit)
    found = source.locate(files, o.issue, o.project)
    made = source.prepare(o.project, o.issue, o.allow_changes, o.folder)
    here = Path(__file__).resolve()
    result = made | {"issue": found["issue"], "candidates": found["candidates"],
                     "then": [say("Corrige en esa carpeta, compila e instala la app en el dispositivo de pruebas.", "Fix it in that folder, build it and install the app on the test device."),
                              f"python {here} run --repeat {o.audit} --serial SERIAL --out DESPUES",
                              f"python {here} verify {o.audit} DESPUES {o.issue}"]}
    text = "\n".join([say("Rama ", "Branch ") + made["branch"] + say(" en ", " in ") + made["folder"]] + ([made["warning"]] if "warning" in made else []) + result["then"])
    return result, text, 0


def show_scenarios(o):
    result = scenarios.capabilities(scenarios.Adb(o.serial, o.adb), o.package or "", o.test_device)
    return result, "\n".join([f"{result['serial']}: {result['device']}"] + [f"  {'✓' if r['available'] else '–'} {r['name']}: {r['what']}" + (f" ({r['reason']})" if "reason" in r else "") for r in result["scenarios"]] + [result["note"]]), 0


def events(o):
    adb = scenarios.Adb(o.serial, o.adb)
    scenarios.allowed(adb, o.package, o.allow)
    result = scenarios.events(adb, o.package, o.events or list(scenarios.EVENTS), o.here, o.test_device, note)
    if o.out:
        if Path(o.out).exists():
            raise AuditError(say(f"{o.out} ya existe", f"{o.out} already exists"))
        Path(o.out).write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    bad = any(e["verdict"] in ("pierde", "cierra") for e in result["events"])
    return result, "\n".join([f"{e['event']}: {e['verdict']}" + "".join("\n    " + w for w in e["why"]) for e in result["events"]] + [result["limits"]]), 2 if bad else 0


def restore(o):
    left = scenarios.restore(scenarios.Adb(o.serial, o.adb))
    return {"left": left}, (say("Sin devolver: ", "Not put back: ") + ", ".join(left)) if left else say("Todo en su sitio.", "Everything is as it was."), 1 if left else 0


# ---------- Device Farm ----------
def overdraw(o):
    adb = scenarios.Adb(o.serial, o.adb)
    scenarios.allowed(adb, o.package, o.allow)
    r = scenarios.overdraw(adb, o.package, o.here, o.test_device)
    names = {"sin_capas_de_mas": ("sin capas de más", "no extra layers"), "una": ("una de más", "one extra"), "dos": ("dos de más", "two extra"),
             "tres": ("tres de más", "three extra"), "cuatro_o_mas": ("cuatro o más", "four or more")}
    lines = [r["verdict"] + (": " + r["why"] if "why" in r else "")] + [f"  {say(*names[k])}: {v} %" for k, v in r.get("extra_layers", {}).items()]
    return r, "\n".join(lines + [r["limits"]]), 2 if r["verdict"] == "mirar" else 0


def farm_job(o):
    """What runs on the AWS computer. It leaves the ZIP of the audit, the events and the reason when something fails."""
    import os
    job, out = json.loads(Path(o.job).read_text(encoding="utf-8")), Path(o.out)
    out.mkdir(parents=True, exist_ok=True)
    adb, problems = scenarios.Adb(os.environ.get("DEVICEFARM_DEVICE_UDID", ""), o.adb), []
    with tempfile.TemporaryDirectory() as tmp:
        try:
            scenarios.audit(adb, job["request"], Path(tmp) / "audit", log=note, condition=job["condition"])
        except (AuditError, ValueError, OSError) as exc:
            problems.append(str(exc))
        if (Path(tmp) / "audit/session.zip").is_file():
            shutil.copyfile(Path(tmp) / "audit/session.zip", out / "session.zip")
    if job["events"]:
        try:
            (out / "events.json").write_text(json.dumps(scenarios.events(adb, job["request"]["package"], job["events"], log=note), ensure_ascii=False), encoding="utf-8")
        except (AuditError, ValueError, OSError) as exc:
            problems.append(str(exc))
    if problems:
        (out / "problem.txt").write_text("\n".join(problems), encoding="utf-8")
    return {"problems": problems}, "\n".join(problems) or "ok", 1 if problems else 0


def farm_devices(o):
    found = farm.devices(farm.connect(o.profile, o.project), o.emulators)
    return {"devices": found}, "\n".join(f"{d['name']} · Android {d['os']} · {d['availability']}\n    {d['arn']}" for d in found) or say("Ninguno.", "None."), 0


def farm_planned(o, connected):
    unknown = [e for e in o.event if e not in scenarios.EVENTS]
    if o.scenario not in scenarios.CONDITIONS or unknown:
        raise AuditError(say("Escenarios: ", "Scenarios: ") + ", ".join(scenarios.CONDITIONS) + say(". Eventos: ", ". Events: ") + ", ".join(scenarios.EVENTS))
    if o.scenario == "red_lenta":
        raise AuditError(say("En la granja la red lenta se elige con --network.", "On the farm a slow network is chosen with --network."))
    return farm.plan(connected, o.app, o.engine, ask(o, o.scenario), o.device, o.minutes, o.network, o.scenario, o.event, o.price)


def farm_plan(o):
    what, _ = farm_planned(o, farm.connect(o.profile, o.project))
    return what, farm.show_plan(what), 0


def farm_submit(o):
    connected = farm.connect(o.profile, o.project)
    kept = farm.submit(connected, farm_planned(o, connected), o.record, o.confirm, o.no_private_data, o.accept_cost, log=note)
    return kept, say("En marcha. Síguelo con: farm status ", "Started. Follow it with: farm status ") + str(o.record), 0


def farm_status(o):
    kept = farm.load(o.record)
    now = farm.status(farm.connect(o.profile, kept["project"]), kept)
    return now, "\n".join([now["status"] + (f" · {now['result']}" if now["result"] else "")] + [f"  {j['device']} · Android {j['os']}: {j['status']} {j['result']} {j['message']}".rstrip() for j in now["devices"]]), 0


def farm_fetch(o):
    kept = farm.load(o.record)
    result = farm.fetch(farm.connect(o.profile, kept["project"]), kept, o.out, o.against)
    lines = []
    for d in result["devices"]:
        lines.append(f"{d['device']} · Android {d['os']}: " + (d.get("problem") or say(f"{d['issues']} incidencias", f"{d['issues']} issues") + f" · {d['audit']}"))
        if "comparison" in d:
            lines += [say("  frente a ", "  against ") + d["compared_with"]] + ["  " + x for x in report.show_comparison(d["comparison"]).splitlines()]
    bad = any(any(d["comparison"]["regressions"].values()) for d in result["devices"] if "comparison" in d) if o.against else False
    return result, "\n".join(lines), 1 if any("problem" in d for d in result["devices"]) else 2 if bad else 0


def farm_clean(o):
    kept = farm.load(o.record)
    left = farm.clean(farm.connect(o.profile, kept["project"]), kept)
    Path(o.record).write_text(json.dumps(kept, ensure_ascii=False, indent=2), encoding="utf-8")
    return {"left": left}, say("Sin borrar: ", "Not deleted: ") + ", ".join(left) if left else say("Borrado de AWS lo que se envió.", "What was sent has been deleted from AWS."), 1 if left else 0


def parser():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="command", required=True)

    def add(where, name, call, *positional, device=False, aws=False):
        c = where.add_parser(name)
        c.set_defaults(call=call)
        c.add_argument("--json", action="store_true", help="the result as JSON")
        for x in positional:
            c.add_argument(x)
        if device:
            c.add_argument("--serial", required=True)
            c.add_argument("--adb", default="adb")
            c.add_argument("--test-device", default="", metavar="SERIAL", help="states that this physical phone is only for tests")
        if aws:
            c.add_argument("--profile", help="profile of the AWS credentials of this computer")
        return c

    def scope(c):
        c.add_argument("package", nargs="?", help="app to audit with an automatic run")
        c.add_argument("--repeat", help="ZIP of an earlier audit or run: repeats its route and compares")
        c.add_argument("--max", type=whole, help="most captures of an automatic run: any whole number (12)")
        c.add_argument("--rounds", type=whole, default=1, help="times the route is repeated, to see whether memory grows")
        c.add_argument("--scenario", default="normal", help="condition for the audit; see `scenarios`")
    c = add(sub, "run", run, device=True)
    scope(c)
    c.add_argument("--out", required=True, help="new folder")
    c.add_argument("--allow", action="append", default=[], metavar="PACKAGE", help="allows an app that is not debuggable")
    c = add(sub, "show", show, "audit")
    c.add_argument("--issue")
    add(sub, "compare", compare, "before", "after")
    add(sub, "verify", verify, "before", "after", "issue")
    c = add(sub, "locate", locate, "audit", "issue")
    c.add_argument("--project", required=True, help="folder of the source code")
    c = add(sub, "prepare", prepare, "audit", "issue")
    c.add_argument("--project", required=True)
    c.add_argument("--allow-changes", action="store_true", help="the owner of the project allows a new branch in it")
    c.add_argument("--folder", help="new folder for the copy (next to the project)")
    c = add(sub, "scenarios", show_scenarios, device=True)
    c.add_argument("package", nargs="?")
    c = add(sub, "events", events, "package", device=True)
    c.add_argument("events", nargs="*")
    c.add_argument("--here", action="store_true", help="starts from the screen the app is on, with whatever is typed in it")
    c.add_argument("--allow", action="append", default=[], metavar="PACKAGE")
    c.add_argument("--out", help="also writes the JSON to this file")
    c = add(sub, "overdraw", overdraw, "package", device=True)
    c.add_argument("--here", action="store_true", help="measures the screen the app is on now")
    c.add_argument("--allow", action="append", default=[], metavar="PACKAGE")
    add(sub, "restore", restore, device=True)
    c = add(sub, "farm-job", farm_job, "job")  # used by the test spec on the AWS computer
    c.add_argument("--out", required=True)
    c.add_argument("--adb", default="adb")
    f = sub.add_parser("farm").add_subparsers(dest="farm", required=True)
    c = add(f, "devices", farm_devices, aws=True)
    c.add_argument("--project")
    c.add_argument("--emulators", action="store_true")
    for name, call in (("plan", farm_plan), ("submit", farm_submit)):
        c = add(f, name, call, aws=True)
        scope(c)
        c.add_argument("--project")
        c.add_argument("--app", required=True, help="APK of the app under audit")
        c.add_argument("--engine", required=True, help="APK of APK Explorer")
        c.add_argument("--device", action="append", default=[], help="ARN or exact name; repeat it for more phones")
        c.add_argument("--minutes", type=whole, default=30, help="most minutes per phone (5 to 150)")
        c.add_argument("--network", default="normal", help=", ".join(farm.NETWORKS))
        c.add_argument("--event", action="append", default=[], help="event to try after the audit; see `scenarios`")
        c.add_argument("--price", type=float, default=farm.PRICE, help="dollars per minute after the trial, for the estimate")
        if name == "submit":
            c.add_argument("--record", required=True, help="new file that remembers the submission")
            c.add_argument("--confirm", default="", help="the code printed by `plan`")
            c.add_argument("--no-private-data", action="store_true", help="states that the app carries no private data, accounts or keys")
            c.add_argument("--accept-cost", action="store_true")
    add(f, "status", farm_status, "record", aws=True)
    c = add(f, "fetch", farm_fetch, "record", aws=True)
    c.add_argument("--out", required=True)
    c.add_argument("--against", help="earlier audit to compare every phone with")
    add(f, "clean", farm_clean, "record", aws=True)
    return p


def main(argv=None):
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    o = parser().parse_args(argv)
    try:
        result, text, code = o.call(o)
    except (AuditError, ValueError, OSError, zipfile.BadZipFile) as exc:
        if o.json:
            print(json.dumps({"error": str(exc)}, ensure_ascii=False))
        else:
            note(str(exc))
        return 1
    except KeyboardInterrupt:
        note(say("Cancelado.", "Cancelled."))
        return 1
    print(json.dumps(result, ensure_ascii=False, indent=2) if o.json or text is None else text)
    return code


if __name__ == "__main__":
    raise SystemExit(main())
