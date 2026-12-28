"""Audits under other conditions, and what an app keeps when Android interrupts it. Only for emulators and test phones.

Two kinds of scenario:
  conditions  set before an audit and put back after it: font, density, right to left, dark theme, slow animations, network.
  events      done to the app on the main screen: pause and return, recreation, process death, rotation, offline and back.
And `overdraw`, which has Android paint how many times each pixel was drawn and reads it from the screen.

Everything that is changed is written down first and put back at the end, also after an error or Ctrl+C. If the computer or
the cable fails halfway, `audit.py restore` puts it back later. A phone that is not an emulator has to be named as a test
phone, and one with accounts is always refused: it looks like somebody's own.
Standard library only.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import signal
import struct
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET

from audit_report import AuditError, read, say
import native_engine

SETTLE_TRIES, SETTLE_PAUSE = 10, 0.7
#: The first build whose engine can audit; 1.1.0 was published as 11.
MIN_ENGINE = 12
#: Same as AuditRequest.java.
MAX_ROUNDS = 50
SETTING_NAME, SETTING_VALUE = re.compile(r"[a-z_]{1,64}"), re.compile(r"[A-Za-z0-9_.,:-]{1,64}")
OVERDRAW = "debug.hwui.overdraw"
ANIMATIONS = ("animator_duration_scale", "transition_animation_scale", "window_animation_scale")


class Adb:
    """One device. `shell` returns what a command line printed; a failure is an AuditError with the reason."""

    def __init__(self, serial, adb="adb", runner=subprocess.run):
        if not re.fullmatch(r"[A-Za-z0-9_.:\-]+", serial or ""):
            raise AuditError(say("Indica el móvil con --serial.", "Choose the device with --serial."))
        self.serial, self.adb, self.runner = serial, adb, runner

    def call(self, *args, timeout=60, binary=False):
        flags = {"creationflags": 0x08000000} if os.name == "nt" else {}
        try:
            p = self.runner([self.adb, "-s", self.serial, *args], stdin=subprocess.DEVNULL, capture_output=True, timeout=timeout, **flags)
        except FileNotFoundError:
            raise AuditError(say("No se encuentra adb. Indica --adb RUTA.", "adb was not found. Give --adb PATH.")) from None
        except subprocess.TimeoutExpired:
            raise AuditError(say("El móvil no respondió a tiempo: ", "The device did not answer in time: ") + " ".join(args)[:120]) from None
        out, err = p.stdout or b"", p.stderr or b""
        if p.returncode:
            raise AuditError((err.decode("utf-8", "replace").strip() or out.decode("utf-8", "replace").strip() or f"adb: {p.returncode}")[-400:])
        return out if binary else out.decode("utf-8", "replace").replace("\r\n", "\n").strip()

    def shell(self, line, timeout=30):
        return self.call("shell", line, timeout=timeout)

    def ask(self, line, timeout=30):
        """Like shell, but a device without that command answers nothing."""
        try:
            return self.shell(line, timeout)
        except AuditError:
            return ""


# ---------- which device ----------
def kind(adb):
    if os.environ.get("DEVICEFARM_DEVICE_UDID") == adb.serial:
        return "granja"
    hardware = adb.ask("getprop ro.hardware").strip()
    emulated = "1" in (adb.ask("getprop ro.kernel.qemu").strip(), adb.ask("getprop ro.boot.qemu").strip())
    return "emulador" if emulated or hardware in ("ranchu", "goldfish", "cutf_cvm") else "fisico"


def accounts(adb):
    counts = re.findall(r"^\s*Accounts: (\d+)", adb.ask("dumpsys account"), re.M)
    return sum(map(int, counts)) if counts else None


def guard(adb, declared=""):
    """Why the settings of this device cannot be touched, or "" when they can."""
    what = kind(adb)
    if what != "fisico":
        return ""
    if declared != adb.serial:
        return say(f"{adb.serial} no es un emulador. Los escenarios cambian ajustes del móvil: solo si es un móvil de pruebas, repite con --test-device {adb.serial}.",
                   f"{adb.serial} is not an emulator. Scenarios change settings of the phone: only if it is a test phone, repeat with --test-device {adb.serial}.")
    n = accounts(adb)
    if n is None:
        return say("No se puede saber si ese móvil tiene cuentas, así que no se toca.", "There is no telling whether that phone has accounts, so it is left alone.")
    return say(f"Ese móvil tiene {n} cuentas: parece personal y no se tocan sus ajustes.", f"That phone has {n} accounts: it looks personal and its settings are left alone.") if n else ""


# ---------- what can be changed ----------
def value(adb, what):
    """What there is now, as `put` takes it: None means what Android does by itself."""
    if what["kind"] == "setting":
        now = adb.shell(f"settings get {what['table']} {what['key']}")
        return None if now in ("null", "") else now
    if what["kind"] in ("density", "size"):
        found = re.search(r"Override \w+: (\S+)", adb.shell("wm " + what["kind"]))
        return found[1] if found else None
    if what["kind"] == "night":
        found = re.search(r"Night mode: (\w+)", adb.shell("cmd uimode night"))
        if not found or found[1] not in ("yes", "no", "auto"):
            raise AuditError(say("No se puede leer el tema de este móvil.", "The theme of this device cannot be read."))
        return found[1]
    if what["kind"] == "locale":
        found = re.search(r"are \[(.*)\]", adb.shell("cmd locale get-app-locales " + what["package"]))
        if not found:
            raise AuditError(say("Este Android no cambia el idioma de una sola app.", "This Android cannot change the language of a single app."))
        return found[1] or None
    if what["kind"] == "radio":
        return "enable" if adb.shell("settings get global " + {"wifi": "wifi_on", "data": "mobile_data"}[what["name"]]) not in ("0", "null", "") else "disable"
    if what["kind"] == "emulated_network":
        return None
    if what["kind"] == "overdraw":
        return adb.shell("getprop " + OVERDRAW) or None
    raise ValueError(what["kind"])


def put(adb, what, to):
    if to is not None and not SETTING_VALUE.fullmatch(to):
        raise ValueError("value")
    if what["kind"] == "setting":
        if what["table"] not in ("system", "global") or not SETTING_NAME.fullmatch(what["key"]):
            raise ValueError("setting")
        adb.shell(f"settings delete {what['table']} {what['key']}" if to is None else f"settings put {what['table']} {what['key']} {to}")
    elif what["kind"] in ("density", "size"):
        adb.shell(f"wm {what['kind']} {to or 'reset'}")
    elif what["kind"] == "night":
        adb.shell("cmd uimode night " + to)
    elif what["kind"] == "locale":
        if not native_engine.PACKAGE_NAME.fullmatch(what["package"]):
            raise ValueError("package")
        adb.shell(f"cmd locale set-app-locales {what['package']} --locales" + (f" {to}" if to else ""))
    elif what["kind"] == "radio":
        adb.shell(f"svc {what['name']} {to}")
    elif what["kind"] == "emulated_network":
        adb.call("emu", "network", "speed", to or "full")
        adb.call("emu", "network", "delay", to or "none")
    elif what["kind"] == "overdraw":
        adb.shell(f"setprop {OVERDRAW} " + (to or "''"))
        adb.ask("service call activity 1599295570")  # what Developer options does so that open apps notice (SYSPROPS_TRANSACTION)
    else:
        raise ValueError(what["kind"])


def state_file(serial):
    base = Path(os.environ.get("APK_EXPLORER_STATE") or Path(os.environ.get("LOCALAPPDATA") or Path.home() / ".local/state") / "apk-explorer")
    return base / ("restore-" + re.sub(r"[^A-Za-z0-9.-]", "_", serial) + ".json")


class Restorer:
    """Changes settings and puts them back. The values from before are on disk until they are confirmed to be back."""

    def __init__(self, adb):
        self.adb, self.path, self.done = adb, state_file(adb.serial), []

    def __enter__(self):
        if self.path.exists():
            left = restore(self.adb)
            if left:
                raise AuditError(say("Quedan ajustes de otra vez sin devolver: ", "There are settings from another time not put back: ") + ", ".join(left))
        self.term = signal.getsignal(signal.SIGTERM)
        try:
            signal.signal(signal.SIGTERM, lambda *_: (_ for _ in ()).throw(KeyboardInterrupt()))
        except ValueError:  # not the main thread: whoever runs us handles it
            self.term = None
        return self

    def change(self, what, to):
        if what not in [d["what"] for d in self.done]:
            self.done.append({"what": what, "before": value(self.adb, what)})
            self.path.parent.mkdir(parents=True, exist_ok=True)
            fresh = self.path.with_suffix(".tmp")
            fresh.write_text(json.dumps({"serial": self.adb.serial, "changes": self.done}), encoding="utf-8")
            fresh.replace(self.path)
        put(self.adb, what, to)

    def back(self, what):
        put(self.adb, what, next(d["before"] for d in self.done if d["what"] == what))

    def undo(self):
        """Everything back as it was, without giving up the notes on disk."""
        for d in reversed(self.done):
            put(self.adb, d["what"], d["before"])

    def __exit__(self, kind_, error, trace):
        try:
            left = restore(self.adb) if self.done else []
        finally:
            if self.term is not None:
                signal.signal(signal.SIGTERM, self.term)
        if left:
            raise AuditError(say("Sin devolver: ", "Not put back: ") + ", ".join(left) + say(". Repite con `audit.py restore`.", ". Try again with `audit.py restore`.")) from error


def restore(adb):
    """Puts back what a scenario left changed. Returns what could not be put back; the file stays until nothing is left."""
    path = state_file(adb.serial)
    if not path.exists():
        return []
    left = []
    for d in reversed(json.loads(path.read_text(encoding="utf-8"))["changes"]):
        what = d["what"]
        try:
            put(adb, what, d["before"])
            now = value(adb, what)
            same = now == d["before"] or number(now) is not None and number(now) == number(d["before"])
            if not same and what["kind"] == "radio":
                time.sleep(2)
                same = value(adb, what) == d["before"]
        except (AuditError, ValueError):
            same = False
        if not same:
            left.append(d)
    if left:
        path.write_text(json.dumps({"serial": adb.serial, "changes": left[::-1]}), encoding="utf-8")
    else:
        path.unlink()
    return [d["what"].get("key") or d["what"].get("name") or d["what"]["kind"] for d in left]


def number(text):
    try:
        return float(text)
    except (TypeError, ValueError):
        return None


# ---------- conditions ----------
def setting(table, key):
    return {"kind": "setting", "table": table, "key": key}


def changes(name, adb, package):
    """What a condition changes, and to what."""
    if name in ("letra_grande", "letra_maxima"):
        return [(setting("system", "font_scale"), "1.3" if name == "letra_grande" else "2.0")]
    if name in ("densidad_alta", "densidad_baja"):
        base = int(re.search(r"Physical density: (\d+)", adb.shell("wm density"))[1])
        return [({"kind": "density"}, str(round(base * (1.2 if name == "densidad_alta" else .85))))]
    if name == "derecha_a_izquierda":
        return [({"kind": "locale", "package": package}, "ar")]
    if name == "animaciones_lentas":
        return [(setting("global", key), "5") for key in ANIMATIONS]
    if name in ("tema_oscuro", "tema_claro"):
        return [({"kind": "night"}, "yes" if name == "tema_oscuro" else "no")]
    if name == "red_lenta":
        return [({"kind": "emulated_network"}, "edge")]
    if name == "sin_red":
        return [({"kind": "radio", "name": "wifi"}, "disable"), ({"kind": "radio", "name": "data"}, "disable")]
    if name == "normal":
        return []
    raise AuditError(say(f"Escenario desconocido: {name}. Valen: ", f"Unknown scenario: {name}. Choose one of: ") + ", ".join(CONDITIONS))


CONDITIONS = {
    "normal": ("Sin cambiar nada", "Nothing changed"),
    "letra_grande": ("Tamaño de letra 1,3", "Font size 1.3"),
    "letra_maxima": ("Tamaño de letra 2", "Font size 2"),
    "densidad_alta": ("Todo un 20 % más grande", "Everything 20% larger"),
    "densidad_baja": ("Todo un 15 % más pequeño", "Everything 15% smaller"),
    "derecha_a_izquierda": ("La app en árabe, de derecha a izquierda", "The app in Arabic, right to left"),
    "animaciones_lentas": ("Animaciones cinco veces más lentas", "Animations five times slower"),
    "tema_oscuro": ("Tema oscuro", "Dark theme"),
    "tema_claro": ("Tema claro", "Light theme"),
    "red_lenta": ("Red lenta (EDGE)", "Slow network (EDGE)"),
    "sin_red": ("Sin red", "No network"),
}
EVENTS = {
    "pausa": ("Salir al inicio y volver", "Go home and come back"),
    "recreacion": ("Recrear la pantalla con un cambio de densidad", "Recreate the screen with a change of density"),
    "muerte_del_proceso": ("Cerrar el proceso en segundo plano y volver", "Kill the process in the background and come back"),
    "rotacion": ("Girar y volver", "Rotate and back"),
    "tamano_pantalla": ("Cambiar el tamaño de la pantalla y volver", "Change the size of the screen and back"),
    "cambio_de_tema": ("Cambiar de tema y volver", "Change the theme and back"),
    "cambio_de_letra": ("Cambiar el tamaño de letra y volver", "Change the font size and back"),
    "sin_red_y_vuelta": ("Quedarse sin red y recuperarla", "Lose the network and get it back"),
}


def unavailable(name, adb, package="", what=None):
    """Why a scenario cannot be done on this device, or ""."""
    what = what or kind(adb)
    sdk = int(number(adb.ask("getprop ro.build.version.sdk")) or 0)
    if name == "red_lenta" and what != "emulador":
        return say("Solo en un emulador; en la granja de AWS se elige un perfil de red.", "Only on an emulator; on the AWS farm choose a network profile.")
    if name in ("sin_red", "sin_red_y_vuelta") and what != "emulador" and (":" in adb.serial or "_tcp" in adb.serial):
        return say("El móvil está conectado por red: al quitarla se perdería la conexión.", "The phone is connected over the network: cutting it would lose the connection.")
    if name == "derecha_a_izquierda":
        if sdk < 33:
            return say("Hace falta Android 13 para cambiar el idioma de una sola app.", "Changing the language of a single app needs Android 13.")
        if not package:
            return say("Indica la app.", "Give the app.")
    if name in ("tema_oscuro", "tema_claro", "cambio_de_tema") and not re.search(r"Night mode: (yes|no|auto)\b", adb.ask("cmd uimode night")):
        return say("El tema de este móvil no se puede leer para devolverlo.", "The theme of this device cannot be read to put it back.")
    return ""


def capabilities(adb, package="", declared=""):
    what, blocked = kind(adb), guard(adb, declared)
    rows = []
    for group, names in (("condicion", CONDITIONS), ("evento", EVENTS)):
        for name, text in names.items():
            why = "" if name == "normal" else blocked or unavailable(name, adb, package, what)
            rows.append({"name": name, "kind": group, "what": say(*text), "available": not why} | ({"reason": why} if why else {}))
    rows.append({"name": "sobredibujado", "kind": "medida", "what": say("Cuántas veces se pinta cada punto (orden overdraw)", "How many times each point is painted (overdraw command)"), "available": not blocked} | ({"reason": blocked} if blocked else {}))
    return {"serial": adb.serial, "device": what, "scenarios": rows,
            "note": say("Las condiciones se auditan en la pantalla virtual del motor (720x1600); el giro y el tamaño solo existen como eventos en la pantalla principal.",
                        "Conditions are audited on the engine's virtual display (720x1600); rotation and size only exist as events on the main screen.")}


def allowed(adb, package, extra=()):
    """The rule of the MCP server: debuggable apps, or those the person names."""
    if not native_engine.PACKAGE_NAME.fullmatch(package or ""):
        raise AuditError(say("Indica el paquete de la app, p. ej. com.empresa.app", "Give the package of the app, e.g. com.company.app"))
    if package in extra:
        return
    dump = adb.shell("dumpsys package " + package)
    if "Package [" + package + "]" not in dump:
        raise AuditError(say("App no instalada: ", "App not installed: ") + package)
    if not re.search(r"^\s*(?:pkgF|f)lags=\[[^\]]*\bDEBUGGABLE\b", dump, re.M):
        raise AuditError(say(f"{package} no es una compilación depurable. Si de verdad quieres auditarla, añade --allow {package}.",
                             f"{package} is not a debuggable build. If you really want to audit it, add --allow {package}."))


# ---------- audits ----------
def request(package, maximum=None, plan=None, rounds=1, scenario="normal"):
    out = {"package": package, "mode": "replay" if plan else "explore", "scenario": scenario}
    if plan:
        if maximum is not None:
            raise AuditError(say("El máximo de capturas solo vale para el recorrido automático.", "The maximum of captures only applies to the automatic run."))
        if type(rounds) is not int or not 1 <= rounds <= MAX_ROUNDS:
            raise AuditError(say(f"Las rondas van de 1 a {MAX_ROUNDS}.", f"Rounds go from 1 to {MAX_ROUNDS}."))
        return out | {"plan": json.dumps(plan, ensure_ascii=False), "rounds": rounds}
    if rounds != 1:
        raise AuditError(say("Las rondas solo valen al repetir un recorrido.", "Rounds only apply when repeating a run."))
    try:
        return out | {"max": native_engine.max_captures(12 if maximum is None else maximum)}
    except ValueError:
        raise AuditError(say("El máximo de capturas es un número entero de 1 en adelante.", "The maximum of captures is a whole number from 1 up.")) from None


def audit(adb, asked, output, declared="", log=print, condition=None):
    """Runs one audit on the device, under a condition if there is one, and leaves its evidence in `output`.
    `condition` is only given when the scenario is something set outside, such as the network of the AWS farm."""
    output, name = Path(output), asked["scenario"] if condition is None else condition
    if output.exists():
        raise AuditError(say(f"{output} ya existe", f"{output} already exists"))
    if name != "normal":
        if name not in CONDITIONS:
            changes(name, adb, "")
        why = guard(adb, declared) or unavailable(name, adb, asked["package"])
        if why:
            raise AuditError(why)
    try:
        app = native_engine.require(adb.ask)
    except native_engine.NotInstalled as exc:
        raise AuditError(str(exc)) from None
    if app["version_code"] < MIN_ENGINE:
        raise AuditError(say(f"La APK Explorer de ese móvil ({app['version_name']}, compilación {app['version_code']}) aún no tiene Auditoría completa: hace falta la compilación {MIN_ENGINE} o posterior.",
                             f"The APK Explorer on that phone ({app['version_name']}, build {app['version_code']}) does not have Full audit yet: it needs build {MIN_ENGINE} or later."))
    if name == "normal":
        run_engine(adb, app, asked, output, log)
    else:
        with Restorer(adb) as settings:
            for what, to in changes(name, adb, asked["package"]):
                settings.change(what, to)
            time.sleep(2)
            log(say("Escenario: ", "Scenario: ") + say(*CONDITIONS[name]))
            run_engine(adb, app, asked, output, log)
    return read(output)


def run_engine(adb, app, asked, output, log):
    token = uuid.uuid4().hex
    remote = "/data/local/tmp/apk-explorer-pc-" + token
    output.mkdir(parents=True)
    ask = output / "request.json"
    ask.write_text(json.dumps(asked, ensure_ascii=False), encoding="utf-8")
    steps = len(json.loads(asked["plan"]).get("steps", [])) * asked["rounds"] if asked["mode"] == "replay" else asked["max"]
    log(say("Auditando ", "Auditing ") + asked["package"] + say(" con APK Explorer ", " with APK Explorer ") + app["version_name"])
    finished = False
    try:
        adb.call("push", str(ask), remote + ".json", timeout=60)
        try:
            log(adb.shell(native_engine.command(app["apk"], "Engine", [asked["package"], asked.get("max", 1), remote + ".zip", "audit", remote + ".json"]),
                          timeout=native_engine.SESSION_TIMEOUT + 60 * steps)[-300:])
        except AuditError as exc:  # a session that ended in error still leaves its archive
            log(say("El motor terminó con error: ", "The engine ended with an error: ") + str(exc)[:300])
        finished = True
        archive = output / "session.zip"
        try:
            adb.call("pull", remote + ".zip", str(archive), timeout=900)
        except AuditError:
            raise AuditError(say("El motor no dejó resultados. ¿Está abierta la app en la pantalla principal o hay otra sesión en marcha?",
                                 "The engine left no results. Is the app open on the main screen, or another session running?")) from None
        native_engine.extract(archive, output)
    finally:
        ask.unlink(missing_ok=True)
        if not finished:  # Ctrl+C: without this the engine would go on by itself on the device
            adb.ask(f"pkill -f 'apk-explorer-p[c]-{token}'")
        adb.ask(f"rm -f {remote}.json {remote}.zip")


# ---------- events ----------
def launch(adb, package):
    found = [x.strip() for x in adb.shell("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " + package).splitlines()]
    component = next((x for x in reversed(found) if re.fullmatch(r"[\w.]+/[\w.$]+", x)), None)
    if not component:
        raise AuditError(say("La app no tiene pantalla de inicio.", "The app has no launcher screen."))
    # The flags of the launcher: they bring the task back as it was instead of starting another one.
    adb.shell("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n " + shlex.quote(component))


def tree(adb, package):
    remote = "/data/local/tmp/apk-explorer-pc-" + uuid.uuid4().hex + ".xml"
    try:
        adb.shell("uiautomator dump " + remote, timeout=35)
        return snapshot(adb.shell("cat " + remote), package)
    finally:
        adb.ask("rm -f " + remote)


def bounds(adb, package):
    """Where the app is on the main screen, in pixels."""
    remote = "/data/local/tmp/apk-explorer-pc-" + uuid.uuid4().hex + ".xml"
    try:
        adb.shell("uiautomator dump " + remote, timeout=35)
        found = re.search(r'<node [^>]*package="' + re.escape(package) + r'"[^>]*bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', adb.shell("cat " + remote))
    finally:
        adb.ask("rm -f " + remote)
    if not found:
        raise AuditError(say("La app no está en pantalla.", "The app is not on the screen."))
    return tuple(map(int, found.groups()))


def snapshot(raw, package):
    """What tells one state of a screen from another. The content of a text field is only kept as a digest."""
    try:
        nodes = [n for n in ET.fromstring(raw[raw.index("<"):raw.rindex(">") + 1]).iter("node") if n.get("package") == package]
    except (ET.ParseError, ValueError):
        raise AuditError(say("No se puede leer la pantalla.", "The screen cannot be read.")) from None
    shape, texts, fields, marks, seen = set(), set(), {}, {}, {}
    for n in nodes:
        name = (n.get("resource-id") or "").split("/")[-1] or (n.get("content-desc") or "")[:60] or n.get("class", "").split(".")[-1]
        seen[name] = seen.get(name, 0) + 1
        key = f"{name}#{seen[name]}"
        shape.add(n.get("class", "").split(".")[-1] + ":" + name)
        text = n.get("text") or ""
        if "EditText" in n.get("class", "") or n.get("password") == "true":
            fields[key] = hashlib.sha256(text.encode()).hexdigest()[:16] if text else ""
        elif text:
            texts.add(text[:80])
        for state in ("checked", "selected"):
            if n.get(state) == "true":
                marks[f"{key}.{state}"] = True
    return {"shape": shape, "texts": texts, "fields": fields, "marks": marks, "nodes": len(nodes)}


def settled(adb, package):
    before = None
    for _ in range(SETTLE_TRIES):
        time.sleep(SETTLE_PAUSE)
        try:
            now = tree(adb, package)
        except AuditError:  # uiautomator gives up while something moves
            continue
        if before is not None and now == before:
            return now
        before = now
    return before


def alike(a, b):
    whole = (a["shape"] | a["texts"], b["shape"] | b["texts"])
    return len(whole[0] & whole[1]) / (len(whole[0] | whole[1]) or 1)


def judge(before, after, crash=""):
    """conserva, pierde, cierra or indeterminado, and why. Losing something is a lead: the app may do it on purpose."""
    if crash:
        return "cierra", [crash]
    if not before or not before["nodes"]:
        return "indeterminado", [say("La pantalla de partida no se pudo leer.", "The first screen could not be read.")]
    if not after:
        return "indeterminado", [say("La pantalla no llegó a pararse.", "The screen never settled.")]
    if not after["nodes"]:
        return "pierde", [say("Al volver, la app ya no estaba delante.", "On returning, the app was no longer in front.")]
    if alike(before, after) < .5:
        return "pierde", [say("Al volver se ve otra pantalla.", "On returning there is another screen.")]
    why = []
    for key, digest in before["fields"].items():
        if digest and after["fields"].get(key) != digest:
            name = key.split("#")[0]
            why.append(say(f"El campo «{name}» perdió o cambió lo escrito.", f"The field “{name}” lost or changed what was typed."))
    gone = [k for k in before["marks"] if k not in after["marks"]]
    if gone:
        why.append(say("Se perdió lo marcado o elegido: ", "What was checked or chosen is gone: ") + ", ".join(k.split("#")[0] for k in gone[:5]))
    return ("pierde", why) if why else ("conserva", [])


def crashed(adb, package, since):
    """The first line of a crash of this app since then, without its message: it may carry the person's data."""
    raw = adb.ask(f"logcat -d -b crash -v epoch -T {since}", 20)
    for block in re.split(r"(?=FATAL EXCEPTION)", raw):
        if block.startswith("FATAL EXCEPTION") and re.search(r"Process: " + re.escape(package) + r"[,:]", block):
            found = re.search(r"AndroidRuntime: ((?:[a-z][\w$]*\.)+[A-Z][\w$]*)", block)
            return found[1] if found else "crash"
    return ""


def event(name, adb, package, settings):
    """Does it and undoes it. Returns what was on screen in between, when that says something."""
    if name in ("pausa", "muerte_del_proceso"):
        adb.shell("input keyevent KEYCODE_HOME")
        time.sleep(3)
        if name == "muerte_del_proceso":
            adb.shell("am kill " + package)
            time.sleep(1)
            if adb.ask("pidof " + package):
                raise AuditError(say("Android no cerró el proceso: tiene algo en marcha en segundo plano.", "Android did not kill the process: it has something running in the background."))
        launch(adb, package)
        return None
    if name in ("recreacion", "tamano_pantalla"):
        what = {"kind": "density" if name == "recreacion" else "size"}
        now = adb.shell("wm " + what["kind"])
        base = re.search(r"Physical \w+: (\S+)", now)[1]
        w, _, h = base.partition("x")
        moves = [(what, str(round(int(base) * 1.1)) if name == "recreacion" else f"{w}x{round(int(h) * .7)}")]
    elif name == "rotacion":
        moves = [(setting("system", "accelerometer_rotation"), "0"), (setting("system", "user_rotation"), "0" if value(adb, setting("system", "user_rotation")) == "1" else "1")]
    elif name == "cambio_de_tema":
        moves = [({"kind": "night"}, "no" if value(adb, {"kind": "night"}) == "yes" else "yes")]
    elif name == "cambio_de_letra":
        moves = [(setting("system", "font_scale"), "1.3")]
    else:
        moves = changes("sin_red", adb, package)
    for what, to in moves:
        settings.change(what, to)
    time.sleep(3 if name == "sin_red_y_vuelta" else 1)
    middle = settled(adb, package)
    for what, _ in reversed(moves):
        settings.back(what)
    time.sleep(3 if name == "sin_red_y_vuelta" else 1)
    return middle


def events(adb, package, names, here=False, declared="", log=print):
    """Does each event to the app from the same place and tells what it kept. `here` starts from the screen it is on now."""
    for name in names:
        if name not in EVENTS:
            raise AuditError(say(f"Evento desconocido: {name}. Valen: ", f"Unknown event: {name}. Choose one of: ") + ", ".join(EVENTS))
    why = guard(adb, declared)
    if why:
        raise AuditError(why)
    out = []
    with Restorer(adb) as settings:
        for name in names:
            row = {"event": name, "what": say(*EVENTS[name])}
            why = unavailable(name, adb, package)
            if why:
                out.append(row | {"verdict": "no_disponible", "why": [why]})
                continue
            log(say(*EVENTS[name]))
            if not here:
                launch(adb, package)
            before = settled(adb, package)
            since = adb.shell("date +%s.000")
            middle, began = None, time.monotonic()
            try:
                middle = event(name, adb, package, settings)
                verdict, why = judge(before, settled(adb, package), crashed(adb, package, since))
            except AuditError as exc:
                verdict, why = "indeterminado", [str(exc)]
                settings.undo()  # the next event starts from the usual settings
            row |= {"verdict": verdict, "why": why, "seconds": round(time.monotonic() - began, 1)}
            if middle is not None and before and not middle["nodes"] and verdict == "conserva":
                row["why"] = [say("Durante el cambio la app se quedó sin nada en pantalla.", "During the change the app had nothing on screen.")]
            out.append(row)
    return {"schema": 1, "package": package, "device": kind(adb), "sdk": int(number(adb.ask("getprop ro.build.version.sdk")) or 0), "events": out, "restored": True,
            "limits": say("Mira lo que se ve en el árbol de la pantalla: la posición de una lista o un vídeo no se compara. «pierde» es un indicio que hay que mirar.",
                          "It looks at what the tree of the screen says: the position of a list or a video is not compared. “pierde” is a lead to look at.")}


# ---------- overdraw ----------
#: Colour and opacity Android adds for one, two, three, and four or more extra layers (HWUI, Properties::OverdrawColorSet).
LAYERS = ((0, 0, 255, 0x2F), (0, 255, 0, 0x2F), (255, 0, 0, 0x3F), (255, 0, 0, 0x7F))
OVERDRAW_WAIT = 2


def screen(adb):
    """The main screen without compressing: (width, height, offset, bytes)."""
    raw = adb.call("exec-out", "screencap", timeout=40, binary=True)
    w, h, form = struct.unpack_from("<3I", raw) if len(raw) > 16 else (0, 0, 0)
    head = len(raw) - w * h * 4
    if form != 1 or head not in (12, 16):
        raise AuditError(say("Este móvil no da la imagen en un formato conocido.", "This phone does not give its screen in a known format."))
    return w, h, head, raw


def layers(before, after, box, step=4):
    """Share of the app's area by extra layers, from the same screen without and with Android's paint. Exact colours only."""
    w, h, head, a = before
    if after[:3] != before[:3]:
        raise AuditError(say("La pantalla giró mientras se medía.", "The screen rotated while measuring."))
    b, count, moved, dark, total = after[3], [0] * 5, 0, 0, 0
    left, top, right, bottom = max(0, box[0]), max(0, box[1]), min(w, box[2]), min(h, box[3])
    for y in range(top, bottom, step):
        for x in range(left, right, step):
            i, total = head + 4 * (y * w + x), total + 1
            was, now = a[i:i + 3], b[i:i + 3]
            dark += was == b"\0\0\0"
            if was == now:
                count[0] += 1
                continue
            for n, (red, green, blue, alpha) in enumerate(LAYERS, 1):
                if all(abs(v - (u * (255 - alpha) + c * alpha) / 255) <= 3 for u, v, c in zip(was, now, (red, green, blue))):
                    count[n] += 1
                    break
            else:
                moved += 1
    if not total:
        raise AuditError(say("La app no ocupa la pantalla.", "The app is not on the screen."))
    return [round(100 * n / total, 1) for n in count], round(100 * moved / total, 1), dark == total


def overdraw(adb, package, here=False, declared=""):
    """How many times the app paints each point of the screen it is on. Changes a developer setting and puts it back."""
    why = guard(adb, declared)
    if why:
        raise AuditError(why)
    out = {"schema": 1, "package": package, "device": kind(adb), "source": OVERDRAW, "unit": "porcentaje de la zona de la app",
           "limits": say("Solo la pantalla que se ve en ese momento, y solo lo que dibuja Android (HWUI): juegos, vídeo, mapas, Flutter y contenido web quedan fuera. Pintar dos veces no siempre es un problema.",
                         "Only the screen shown at that moment, and only what Android draws (HWUI): games, video, maps, Flutter and web content are left out. Painting twice is not always a problem.")}
    with Restorer(adb) as settings:
        what = {"kind": "overdraw"}
        if value(adb, what) not in (None, "false"):
            settings.change(what, None)
        if not here:
            launch(adb, package)
        if not settled(adb, package):
            raise AuditError(say("La pantalla no llegó a pararse.", "The screen never settled."))
        box = bounds(adb, package)
        before = screen(adb)
        settings.change(what, "show")
        time.sleep(OVERDRAW_WAIT)
        after = screen(adb)
    share, moved, dark = layers(before, after, box)
    painted = {"sin_capas_de_mas": share[0], "una": share[1], "dos": share[2], "tres": share[3], "cuatro_o_mas": share[4]}
    if dark:
        return out | {"verdict": "indeterminado", "why": say("La pantalla sale en negro: la app no deja capturarla.", "The screen comes out black: the app does not let it be captured.")}
    if moved > 20:
        return out | {"verdict": "indeterminado", "why": say(f"El {moved} % de la pantalla cambió mientras se medía.", f"{moved}% of the screen changed while measuring.")}
    if not sum(share[1:]):
        return out | {"verdict": "indeterminado", "why": say("Android no marcó nada: o no hay capas de más o la app no dibuja con HWUI.", "Android marked nothing: either there are no extra layers or the app does not draw with HWUI.")}
    return out | {"verdict": "mirar" if share[3] + share[4] > 25 else "normal", "extra_layers": painted, "unreadable": moved}
