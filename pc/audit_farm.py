"""Audits on physical phones of AWS Device Farm. Nothing is sent, and no minute is spent, without an explicit confirmation.

  devices    phones that can run APK Explorer (Android 14 or later)
  plan       what would be sent, to which phones and how much it could take at most. Sends nothing.
  submit     the same, for real: needs the code printed by `plan` and a statement that no private data goes in it
  status     how a run is going
  fetch      downloads the audits, one folder per phone, and compares them
  clean      deletes from AWS the files that were sent

Uses the AWS credentials this computer already has (boto3 and its profiles); none are written here nor in the app.
boto3 is only needed for these commands.
"""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import time
import urllib.request
import zipfile

from audit_report import AuditError, compare, read, say
import native_engine

HERE = Path(__file__).resolve().parent
REGION = "us-west-2"  # Device Farm only exists there
#: The scripts that run on the AWS computer next to the phone.
SCRIPTS = ("audit.py", "audit_report.py", "audit_scenarios.py", "audit_farm.py", "audit_source.py", "native_engine.py", "replay_capture.py", "source_discovery.py")
NETWORKS = {"normal": "public", "3g_buena": "public2", "3g_media": "public3", "3g_con_perdidas": "public4",
            "edge_buena": "public5", "edge_media": "public6", "edge_con_perdidas": "public7"}
#: Dollars per device minute after the trial. The page of AWS rules: https://aws.amazon.com/device-farm/pricing/
PRICE = 0.17
MINUTES = (5, 150)
MAX_DOWNLOAD = 2000 * 1024 * 1024
WAITING, DONE = ("PENDING", "PENDING_CONCURRENCY", "PENDING_DEVICE", "PROCESSING", "SCHEDULING", "PREPARING", "RUNNING", "STOPPING"), "COMPLETED"
ARN = re.compile(r"arn:aws:devicefarm:us-west-2:\d*:[a-z]+:[\w./-]+")
SPEC = """version: 0.1
android_test_host: amazon_linux_2023
phases:
  install:
    commands:
      - devicefarm-cli use python 3.12
  test:
    commands:
      - cd $DEVICEFARM_TEST_PACKAGE_PATH/pc && python audit.py farm-job ../job.json --out $DEVICEFARM_LOG_DIR/audit
artifacts:
  - $DEVICEFARM_LOG_DIR
"""


class Farm:
    def __init__(self, client, project):
        self.client, self.project = client, project

    def every(self, call, key, **args):
        """All the pages of a list: the first one can come empty."""
        while True:
            page = getattr(self.client, call)(**args)
            yield from page.get(key) or []
            if not page.get("nextToken"):
                return
            args["nextToken"] = page["nextToken"]


def connect(profile=None, project=None):
    profile, project = profile or os.environ.get("APK_EXPLORER_FARM_PROFILE"), project or os.environ.get("APK_EXPLORER_FARM_PROJECT")
    if not project:
        raise AuditError(say("Indica el proyecto de Device Farm con --project (nombre o ARN).", "Give the Device Farm project with --project (name or ARN)."))
    try:
        import boto3
        client = boto3.Session(profile_name=profile, region_name=REGION).client("devicefarm")
    except ImportError:
        raise AuditError(say("Falta boto3: pip install boto3", "boto3 is missing: pip install boto3")) from None
    except Exception as exc:
        raise AuditError(str(exc)[:300]) from None
    farm = Farm(client, project)
    if not project.startswith("arn:"):
        found = [p["arn"] for p in farm.every("list_projects", "projects") if p["name"] == project]
        if len(found) != 1:
            raise AuditError(say(f"Hay {len(found)} proyectos llamados «{project}».", f"There are {len(found)} projects called “{project}”."))
        farm.project = found[0]
    return farm


# ---------- choosing ----------
def devices(farm, emulators=False):
    """Phones where the engine can run, once each. An AWS device named “Emulator” is not a physical phone."""
    filters = [{"attribute": "PLATFORM", "operator": "EQUALS", "values": ["ANDROID"]}, {"attribute": "FORM_FACTOR", "operator": "EQUALS", "values": ["PHONE"]}]
    out = {}
    for d in farm.every("list_devices", "devices", filters=filters):
        version = re.match(r"\d+", d.get("os") or "")
        physical = "emulator" not in (d.get("name", "") + d.get("model", "")).lower()
        if version and int(version[0]) >= 14 and (physical or emulators):
            out[d["arn"]] = {"arn": d["arn"], "name": d.get("name", ""), "os": d["os"], "physical": physical, "availability": d.get("availability", ""), "fleet": d.get("fleetType", "")}
    return sorted(out.values(), key=lambda d: (d["name"], d["os"]))


def choose(farm, wanted):
    """The phones asked for, by ARN or exact name. Nothing is swapped for something similar."""
    if not wanted:
        raise AuditError(say("Elige al menos un móvil con --device.", "Choose at least one phone with --device."))
    every, out = devices(farm, emulators=True), []
    for w in wanted:
        found = [d for d in every if w in (d["arn"], d["name"], f"{d['name']} ({d['os']})")]
        if len(found) != 1:
            raise AuditError(say(f"{len(found)} móviles se llaman «{w}»; usa el ARN de `farm devices`." if found else f"Device Farm no ofrece «{w}» con Android 14 o posterior.",
                                 f"{len(found)} phones are called “{w}”; use the ARN from `farm devices`." if found else f"Device Farm does not offer “{w}” with Android 14 or later."))
        if found[0] not in out:
            out.append(found[0])
    return out


def estimate(farm, count, minutes, price=PRICE):
    """The most it can take: the phones stop at `minutes`. The trial is spent first; what is beyond it is paid."""
    trial = (farm.client.get_account_settings().get("accountSettings") or {}).get("trialMinutes") or {}
    left, top = float(trial.get("remaining") or 0), count * minutes
    paid = max(0.0, top - left)
    return {"devices": count, "minutes_each_at_most": minutes, "minutes_at_most": top, "trial_minutes_left": round(left, 1),
            "paid_minutes_at_most": round(paid, 1), "usd_at_most": round(paid * price, 2), "usd_per_minute": price}


# ---------- what is sent ----------
def bundle(asked, condition, events):
    """The test package: these scripts and what to audit. No export, capture or log goes in it."""
    job = {"request": asked, "condition": condition, "events": list(events)}
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        def add(name, data):
            z.writestr(zipfile.ZipInfo(name, (2020, 1, 1, 0, 0, 0)), data)  # same content, same bytes
        for name in SCRIPTS:
            add("pc/" + name, (HERE / name).read_bytes())
        add("job.json", json.dumps(job, ensure_ascii=False, sort_keys=True))
        add("requirements.txt", "pytest>=8.0\n")  # Device Farm asks for both, although the spec does not use pytest
        add("tests/test_audit.py", "def test_audit():\n    \"\"\"The audit is run by the test spec.\"\"\"\n")
    return out.getvalue()


def plan(farm, app, engine, asked, wanted, minutes=30, network="normal", condition="normal", events=(), price=PRICE):
    """Everything `submit` would do, and the code that ties a confirmation to exactly this."""
    app, engine = Path(app), Path(engine)
    for path in (app, engine):
        if path.suffix.lower() != ".apk" or not path.is_file() or not zipfile.is_zipfile(path):
            raise AuditError(say(f"{path} no es un APK", f"{path} is not an APK"))
    if type(minutes) is not int or not MINUTES[0] <= minutes <= MINUTES[1]:
        raise AuditError(say(f"Los minutos por móvil van de {MINUTES[0]} a {MINUTES[1]}.", f"Minutes per phone go from {MINUTES[0]} to {MINUTES[1]}."))
    if network not in NETWORKS:
        raise AuditError(say("Redes: ", "Networks: ") + ", ".join(NETWORKS))
    if network != "normal":
        if condition != "normal":
            raise AuditError(say("Elige una red o un escenario, no los dos: no se sabría a qué se debe un cambio.", "Choose a network or a scenario, not both: there would be no telling what caused a change."))
        asked = asked | {"scenario": "red_" + network}
    package = bundle(asked, condition, events)
    phones = choose(farm, wanted)
    files = [{"what": what, "name": name, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(), "type": kind} for what, name, data, kind in (
        (say("La app que se audita", "The app under audit"), app.name, app.read_bytes(), "ANDROID_APP"),
        ("APK Explorer", engine.name, engine.read_bytes(), "ANDROID_APP"),
        (say("Guiones de la auditoría y qué auditar", "Audit scripts and what to audit"), "apk-explorer-audit.zip", package, "APPIUM_PYTHON_TEST_PACKAGE"),
        (say("Qué se ejecuta", "What is run"), "apk-explorer-audit.yml", SPEC.encode(), "APPIUM_PYTHON_TEST_SPEC"))]
    out = {"package": asked["package"], "mode": asked["mode"], "scenario": asked["scenario"], "events": list(events), "network": network, "project": farm.project,
           "devices": phones, "files": files, "estimate": estimate(farm, len(phones), minutes, price)}
    out["confirm"] = hashlib.sha256(json.dumps([out["package"], [d["arn"] for d in phones], [f["sha256"] for f in files], minutes, network, farm.project]).encode()).hexdigest()[:10]
    return out, (app.read_bytes, engine.read_bytes, lambda: package, SPEC.encode)


def submit(farm, planned, record, confirm="", no_private_data=False, accept_cost=False, put=None, pause=3, log=print):
    """Sends and starts what `plan` described. `record` is the file that remembers it, to follow it and clean up."""
    what, contents = planned
    record = Path(record)
    if confirm != what["confirm"]:
        raise AuditError(say(f"No se ha enviado nada. Para enviarlo, repite con --confirm {what['confirm']}", f"Nothing was sent. To send it, repeat with --confirm {what['confirm']}"))
    if not no_private_data:
        raise AuditError(say("No se ha enviado nada. Confirma con --no-private-data que la app no lleva datos privados, cuentas ni claves de nadie.",
                             "Nothing was sent. State with --no-private-data that the app carries nobody's private data, accounts or keys."))
    if what["estimate"]["paid_minutes_at_most"] and not accept_cost:
        raise AuditError(say(f"No se ha enviado nada. Podría costar hasta {what['estimate']['usd_at_most']} $; añade --accept-cost si lo aceptas.",
                             f"Nothing was sent. It could cost up to ${what['estimate']['usd_at_most']}; add --accept-cost if you accept it."))
    if record.exists():
        raise AuditError(say(f"{record} ya existe", f"{record} already exists"))
    record.parent.mkdir(parents=True, exist_ok=True)
    kept = {"schema": 1, "package": what["package"], "project": what["project"], "devices": what["devices"], "network": what["network"], "scenario": what["scenario"], "uploads": [], "run": None}

    def note():
        record.write_text(json.dumps(kept, ensure_ascii=False, indent=2), encoding="utf-8")
    try:
        for f, content in zip(what["files"], contents):
            log(say("Enviando ", "Sending ") + f["name"])
            made = farm.client.create_upload(projectArn=farm.project, name=f["name"], type=f["type"])["upload"]
            kept["uploads"].append(made["arn"])
            note()
            (put or put_file)(made["url"], content())
            wait_upload(farm, made["arn"], f["name"], pause)
        app, engine, package, spec = kept["uploads"]
        run = farm.client.schedule_run(
            projectArn=farm.project, appArn=app, name=f"apk-explorer {what['package']} {what['scenario']}"[:256],
            deviceSelectionConfiguration={"filters": [{"attribute": "ARN", "operator": "IN", "values": [d["arn"] for d in what["devices"]]}], "maxDevices": len(what["devices"])},
            test={"type": "APPIUM_PYTHON", "testPackageArn": package, "testSpecArn": spec},
            configuration={"networkProfileArn": f"arn:aws:devicefarm:{REGION}::networkprofile:{NETWORKS[what['network']]}", "auxiliaryApps": [engine], "billingMethod": "METERED"},
            executionConfiguration={"jobTimeoutMinutes": what["estimate"]["minutes_each_at_most"], "videoCapture": False, "appPackagesCleanup": True, "accountsCleanup": True})["run"]
        kept["run"] = run["arn"]
        note()
    except BaseException:
        if not kept["run"]:  # nothing was started: do not leave the app in AWS
            clean(farm, kept)
            note()
        raise
    return kept


def put_file(url, data):
    if not url.startswith("https://"):
        raise AuditError("https")
    with urllib.request.urlopen(urllib.request.Request(url, data=data, method="PUT", headers={"Content-Type": "application/octet-stream"}), timeout=900) as r:
        r.read()


def get_file(url):
    if not url.startswith("https://"):
        raise AuditError("https")
    with urllib.request.urlopen(url, timeout=900) as r:
        data = r.read(MAX_DOWNLOAD + 1)
    if len(data) > MAX_DOWNLOAD:
        raise AuditError(say("La descarga es mayor de lo esperado.", "The download is larger than expected."))
    return data


def wait_upload(farm, arn, name, pause, tries=100):
    for _ in range(tries):
        now = farm.client.get_upload(arn=arn)["upload"]
        if now["status"] == "SUCCEEDED":
            return
        if now["status"] == "FAILED":
            raise AuditError(f"{name}: " + str(now.get("message") or now.get("metadata") or "FAILED")[:400])
        time.sleep(pause)
    raise AuditError(say(f"Device Farm no terminó de revisar {name}.", f"Device Farm did not finish checking {name}."))


# ---------- afterwards ----------
def load(record):
    try:
        kept = json.loads(Path(record).read_text(encoding="utf-8"))
        good = kept["schema"] == 1 and all(ARN.fullmatch(a) for a in kept["uploads"]) and (kept["run"] is None or ARN.fullmatch(kept["run"]))
    except (OSError, ValueError, KeyError, TypeError):
        good = False
    if not good:
        raise AuditError(say(f"{record} no es el registro de un envío", f"{record} is not the record of a submission"))
    return kept


def status(farm, kept):
    if not kept["run"]:
        raise AuditError(say("Ese envío no llegó a empezar.", "That submission never started."))
    run = farm.client.get_run(arn=kept["run"])["run"]
    jobs = [{"device": j.get("device", {}).get("name", "?"), "os": j.get("device", {}).get("os", ""), "status": j["status"], "result": j.get("result", ""), "message": (j.get("message") or "")[:300], "arn": j["arn"]}
            for j in farm.every("list_jobs", "jobs", arn=kept["run"])]
    used = run.get("deviceMinutes") or {}
    return {"status": run["status"], "result": run.get("result", ""), "finished": run["status"] == DONE, "minutes": used.get("total"), "metered_minutes": used.get("metered"), "devices": jobs}


def fetch(farm, kept, output, against=None, get=get_file):
    """Brings the audits and compares: with `against` when there is one, else every phone with the first."""
    now = status(farm, kept)
    if not now["finished"]:
        raise AuditError(say("Aún no ha terminado: ", "Not finished yet: ") + now["status"])
    output = Path(output)
    if output.exists():
        raise AuditError(say(f"{output} ya existe", f"{output} already exists"))
    output.mkdir(parents=True)
    rows, base = [], (say("la referencia", "the reference"), read(against)) if against else None
    for n, job in enumerate(now["devices"], 1):
        row = {"device": job["device"], "os": job["os"], "result": job["result"]} | ({"message": job["message"]} if job["message"] else {})
        folder = output / (f"{n:02d}-" + (re.sub(r"[^a-z0-9]+", "-", f"{job['device']} {job['os']}".lower()).strip("-") or "movil"))
        try:
            found = False
            for a in farm.every("list_artifacts", "artifacts", arn=job["arn"], type="FILE"):
                if a.get("type") == "CUSTOMER_ARTIFACT" and unpack(get(a["url"]), folder, row):
                    found = True
                    break
            if not found:
                raise AuditError(say("No dejó auditoría. Mira el registro en la consola de Device Farm.", "It left no audit. Look at the log in the Device Farm console."))
            files = read(folder)
            if files["issues"].get("package") != kept["package"]:
                raise AuditError(say("La auditoría es de otra app.", "The audit is of another app."))
            row |= {"audit": str(folder), "issues": len(files["issues"]["issues"])}
            if base:
                row |= {"compared_with": base[0], "comparison": compare(base[1], files)}
            else:
                base = (job["device"], files)
        except (AuditError, zipfile.BadZipFile, ValueError, OSError) as exc:
            row["problem"] = str(exc)[:400]
        rows.append(row)
    result = {"schema": 1, "package": kept["package"], "scenario": kept["scenario"], "network": kept["network"], "minutes": now["minutes"], "devices": rows}
    (output / "farm.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    return result


def unpack(raw, folder, row):
    """Takes the audit out of what a phone left. Names inside are never used as paths."""
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        names = {i.filename: i for i in z.infolist()}
        inner = next((n for n in names if re.search(r"(^|/)audit/session\.zip$", n)), None)
        for n in names:
            if re.search(r"(^|/)audit/events\.json$", n) and names[n].file_size < 1_000_000:
                row["events"] = json.loads(z.read(n)).get("events", [])
            if re.search(r"(^|/)audit/problem\.txt$", n) and names[n].file_size < 100_000:
                row["message"] = z.read(n).decode("utf-8", "replace")[:400]
        if not inner:
            return False
        if names[inner].file_size > native_engine.MAX_ARCHIVE_BYTES:
            raise AuditError(say("La auditoría es mayor de lo esperado.", "The audit is larger than expected."))
        folder.mkdir()
        (folder / "session.zip").write_bytes(z.read(inner))
    native_engine.extract(folder / "session.zip", folder)
    return True


def clean(farm, kept):
    """Deletes from AWS what was sent. The results of the run stay there until AWS drops them."""
    left = []
    for arn in kept["uploads"]:
        try:
            farm.client.delete_upload(arn=arn)
        except Exception:  # each one on its own; what stays is told
            left.append(arn)
    kept["uploads"] = left
    return left


def show_plan(what):
    e = what["estimate"]
    lines = [say("Se enviaría a AWS:", "This would be sent to AWS:")]
    lines += [f"  {f['name']} ({f['bytes'] / 1048576:.1f} MB): {f['what']}" for f in what["files"]]
    lines += [say("Móviles:", "Phones:")] + [f"  {d['name']} · Android {d['os']}" + ("" if d["physical"] else say(" (emulador)", " (emulator)")) for d in what["devices"]]
    lines += [say(f"Red: {what['network']} · escenario: {what['scenario']}", f"Network: {what['network']} · scenario: {what['scenario']}"),
              say(f"Como mucho {e['minutes_at_most']} minutos; quedan {e['trial_minutes_left']} de prueba. Coste máximo aproximado: {e['usd_at_most']} $",
                  f"At most {e['minutes_at_most']} minutes; {e['trial_minutes_left']} left of the trial. Approximate most it can cost: ${e['usd_at_most']}"),
              say(f"No se ha enviado nada. Para enviarlo: --confirm {what['confirm']} --no-private-data", f"Nothing was sent. To send it: --confirm {what['confirm']} --no-private-data")]
    return "\n".join(lines)
