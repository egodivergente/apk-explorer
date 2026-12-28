"""Synthetic: no phone, no AWS and no network."""
import contextlib
import io
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import audit
import audit_farm as farm
import audit_report as report
from audit_report import AuditError
import audit_scenarios as sc
import audit_source as source

ADB = sc.Adb
HERE = Path(__file__).resolve().parent
PKG = "com.ejemplo.app"
FIXTURE = json.loads((HERE / "fixtures/audit_compare.json").read_text(encoding="utf-8"))
ROUTE = {"schema": 1, "package": PKG, "steps": [{"kind": "tap", "label": "Ajustes"}, {"kind": "back"}]}


def audit_zip(path, side="before", route=ROUTE):
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("agent.json", json.dumps({"schema": 2, "package": PKG, "status": "finished", "states": []}))
        if route:
            z.writestr("route.json", json.dumps(route))
        for name, content in FIXTURE[side].items():
            z.writestr(name, json.dumps(content))
    return path


def screen(*nodes, package=PKG):
    body = "".join(f'<node package="{package}" class="android.widget.{cls}" resource-id="{PKG}:id/{rid}" text="{text}" content-desc="" checked="{checked}" selected="false" password="false" bounds="[0,0][1,1]"/>'
                   for cls, rid, text, checked in nodes)
    return f'<?xml version="1.0"?><hierarchy rotation="0">{body}</hierarchy>'


FORM = screen(("TextView", "title", "Perfil", "false"), ("EditText", "name", "hola", "false"), ("CheckBox", "ok", "Avisos", "true"))
EMPTY = screen(("TextView", "title", "Perfil", "false"), ("EditText", "name", "", "false"), ("CheckBox", "ok", "Avisos", "false"))


class Phone:
    """An Android that remembers its settings. `lines` is every order it was given."""

    def __init__(self, emulator=True, accounts=0, side="after"):
        self.lines, self.settings, self.wm, self.night, self.locale = [], {("system", "font_scale"): "1.15"}, {}, "no", ""
        self.radio = {"wifi": "1", "data": "1"}
        self.emulator, self.accounts, self.side = emulator, accounts, side
        self.screens, self.crash, self.fails, self.engine, self.debuggable = [FORM], "", "", None, True
        self.build, self.sdk, self.overdraw, self.picture = 12, "36", "", lambda painted: b""

    def __call__(self, args, **kw):
        assert args[1] == "-s"
        verb, rest = args[3], args[4:]
        self.lines.append(" ".join(args[3:]))
        if verb == "exec-out":
            return subprocess.CompletedProcess(args, 0, self.picture(self.overdraw == "show"), b"")
        if self.fails and re.search(self.fails, self.lines[-1]):
            return subprocess.CompletedProcess(args, 1, b"", b"no se pudo")
        if verb == "shell":
            return subprocess.CompletedProcess(args, 0, self.shell(rest[0]).encode(), b"")
        if verb == "push" and rest[1].endswith(".json"):
            self.engine = json.loads(Path(rest[0]).read_text(encoding="utf-8"))
        if verb == "pull":
            audit_zip(rest[1], self.side)
        return subprocess.CompletedProcess(args, 0, b"", b"")

    def shell(self, line):
        w = line.split()
        if line == "getprop debug.hwui.overdraw":
            return self.overdraw
        if w[:2] == ["setprop", "debug.hwui.overdraw"]:
            self.overdraw = w[2].strip("'")
        if line.startswith("getprop ro.kernel.qemu"):
            return "1" if self.emulator else ""
        if line == "getprop ro.build.version.sdk":
            return self.sdk
        if line == "dumpsys account":
            return f"User UserInfo{{0}}:\n  Accounts: {self.accounts}\n"
        if line.startswith("pm path"):
            return "package:/data/app/x/base.apk"
        if line == "dumpsys package com.egodivergente.apkexplorer":
            return f"versionCode={self.build} versionName=1.1.0"
        if line.startswith("dumpsys package"):
            return f"  Package [{PKG}] (1):\n    flags=[ {'DEBUGGABLE ' if self.debuggable else ''}HAS_CODE ]"
        if w[0] == "settings":
            key = (w[2], w[3])
            if w[1] == "get":
                return self.radio.get({"wifi_on": "wifi", "mobile_data": "data"}.get(w[3]), self.settings.get(key, "null"))
            self.settings.pop(key, None) if w[1] == "delete" else self.settings.__setitem__(key, w[4])
        if w[0] == "wm":
            if len(w) == 3:
                self.wm.pop(w[1], None) if w[2] == "reset" else self.wm.__setitem__(w[1], w[2])
                return ""
            word = {"density": ("density", "420"), "size": ("size", "1080x2400")}[w[1]]
            return f"Physical {word[0]}: {word[1]}" + (f"\nOverride {word[0]}: {self.wm[w[1]]}" if w[1] in self.wm else "")
        if line.startswith("cmd uimode night"):
            if len(w) == 4:
                self.night = w[3]
            return "Night mode: " + self.night
        if line.startswith("cmd locale get"):
            return f"Locales for {PKG} for user 0 are [{self.locale}]"
        if line.startswith("cmd locale set"):
            self.locale = w[5] if len(w) > 5 else ""
        if w[0] == "svc":
            self.radio[w[1]] = "1" if w[2] == "enable" else "0"
        if line.startswith("cmd package resolve-activity"):
            return f"priority=0\n{PKG}/.Main"
        if line.startswith("cat /data/local/tmp"):
            return self.screens.pop(0) if len(self.screens) > 1 else self.screens[0]
        if line.startswith("date"):
            return "1700000000.000"
        if line.startswith("logcat"):
            return self.crash
        return ""

    def adb(self, serial="emulator-5554"):
        return ADB(serial, "adb", self)

    def state(self):
        return dict(self.settings), dict(self.wm), self.night, self.locale, dict(self.radio), self.overdraw


class Case(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)
        env = patch.dict(os.environ, {"APK_EXPLORER_STATE": str(self.tmp / "state"), "APK_EXPLORER_LANG": "es"})
        env.start()
        self.addCleanup(env.stop)
        os.environ.pop("DEVICEFARM_DEVICE_UDID", None)
        for name in ("SETTLE_PAUSE",):
            p = patch.object(sc, name, 0)
            p.start()
            self.addCleanup(p.stop)
        p = patch.object(sc.time, "sleep")
        p.start()
        self.addCleanup(p.stop)

    def main(self, *args, phone=None):
        out, err = io.StringIO(), io.StringIO()
        swap = patch.object(sc, "Adb", lambda serial, adb="adb": Phone.adb(phone, serial)) if phone else contextlib.nullcontext()
        with swap, contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = audit.main([str(a) for a in args])
        return code, out.getvalue(), err.getvalue()


class CompareTests(Case):
    def test_same_verdicts_as_the_app(self):
        result = report.compare(report.read(audit_zip(self.tmp / "a.zip")), report.read(audit_zip(self.tmp / "b.zip", "after")))

        def plain(x):
            if isinstance(x, dict):
                return {k: plain(v) for k, v in x.items()}
            if isinstance(x, list):
                return sorted((plain(v) for v in x), key=lambda v: json.dumps(v, sort_keys=True))
            return float(x) if isinstance(x, int) and not isinstance(x, bool) else x
        self.maxDiff = None
        self.assertEqual(plain(result), plain(FIXTURE["expected"]))

    def test_an_issue_is_only_fixed_when_its_place_was_visited(self):
        a, b = report.read(audit_zip(self.tmp / "a.zip")), report.read(audit_zip(self.tmp / "b.zip", "after"))
        states = {x["state"]: x["id"] for x in report.compare(a, b)["issues"]}
        self.assertTrue(report.verify(a, b, states["resuelta"])["fixed"])
        unseen = report.verify(a, b, states["sin_comprobar"])
        self.assertEqual((unseen["fixed"], unseen["checked"]), (False, False))
        self.assertFalse(report.verify(a, b, states["sigue"])["fixed"])
        self.assertEqual(self.main("verify", self.tmp / "a.zip", self.tmp / "b.zip", states["resuelta"])[0], 0)
        self.assertEqual(self.main("verify", self.tmp / "a.zip", self.tmp / "b.zip", states["sin_comprobar"])[0], 2)

    def test_what_is_not_an_audit_is_refused(self):
        with zipfile.ZipFile(self.tmp / "x.zip", "w") as z:
            z.writestr("agent.json", json.dumps({"package": PKG}))
        for path in (self.tmp / "x.zip", self.tmp / "none.zip"):
            with self.assertRaises(AuditError):
                report.read(path)


class SafetyTests(Case):
    def test_only_emulators_farm_phones_and_declared_test_phones_without_accounts(self):
        own = Phone(emulator=False, accounts=2)
        self.assertIn("--test-device", sc.guard(own.adb("SER")))
        self.assertIn("personal", sc.guard(own.adb("SER"), "SER"))
        self.assertEqual(sc.guard(Phone(emulator=False).adb("SER"), "SER"), "")
        self.assertEqual(sc.guard(Phone().adb()), "")
        with patch.dict(os.environ, {"DEVICEFARM_DEVICE_UDID": "SER"}):
            self.assertEqual(sc.guard(own.adb("SER")), "")

    def test_a_personal_phone_is_not_touched(self):
        phone = Phone(emulator=False, accounts=1)
        before = phone.state()
        with self.assertRaises(AuditError):
            sc.audit(phone.adb("SER"), sc.request(PKG, 5, scenario="letra_grande"), self.tmp / "o", "SER", lambda *_: None)
        with self.assertRaises(AuditError):
            sc.events(phone.adb("SER"), PKG, ["pausa"], declared="SER")
        self.assertEqual(phone.state(), before)
        self.assertFalse([x for x in phone.lines if re.search(r"settings (put|delete)|svc |input |am |wm \w+ \S", x)])

    def test_apps_of_others_need_to_be_named(self):
        phone = Phone()
        phone.debuggable = False
        with self.assertRaisesRegex(AuditError, "--allow"):
            sc.allowed(phone.adb(), PKG)
        sc.allowed(phone.adb(), PKG, [PKG])


class ScenarioTests(Case):
    def test_each_condition_is_put_back(self):
        for name in sc.CONDITIONS:
            with self.subTest(name=name):
                phone, seen = Phone(), []
                before, engine = phone.state(), sc.run_engine
                with patch.object(sc, "run_engine", lambda *a: (seen.append(phone.state()), engine(*a))):
                    sc.audit(phone.adb(), sc.request(PKG, 5, scenario=name), self.tmp / name, log=lambda *_: None)
                self.assertEqual(phone.state(), before)
                if name == "red_lenta":
                    self.assertIn("emu network speed edge", phone.lines)
                    self.assertEqual(phone.lines[-1], "emu network delay none")
                else:
                    self.assertEqual(seen[0] == before, name in ("normal", "tema_claro"))  # the light theme was already on
                self.assertFalse(sc.state_file("emulator-5554").exists())
                self.assertEqual(phone.engine, {"package": PKG, "mode": "explore", "scenario": name, "max": 5})

    def test_an_error_halfway_also_puts_it_back(self):
        phone = Phone()
        before = phone.state()
        with patch.object(sc, "run_engine", side_effect=KeyboardInterrupt), self.assertRaises(KeyboardInterrupt):
            sc.audit(phone.adb(), sc.request(PKG, scenario="animaciones_lentas"), self.tmp / "o", log=lambda *_: None)
        self.assertEqual(phone.state(), before)

    def test_what_could_not_be_put_back_is_kept_and_restored_later(self):
        phone = Phone()
        before = phone.state()

        def cable(*_):
            phone.fails = r"settings (put|delete)"
        with patch.object(sc, "run_engine", cable), self.assertRaisesRegex(AuditError, "font_scale"):
            sc.audit(phone.adb(), sc.request(PKG, scenario="letra_maxima"), self.tmp / "o", log=lambda *_: None)
        self.assertEqual(phone.settings[("system", "font_scale")], "2.0")
        self.assertTrue(sc.state_file("emulator-5554").exists())
        phone.fails = ""
        self.assertEqual(self.main("restore", "--serial", "emulator-5554", phone=phone)[0], 0)
        self.assertEqual(phone.state(), before)
        self.assertFalse(sc.state_file("emulator-5554").exists())

    def test_capabilities_say_why_not(self):
        phone = Phone(emulator=False)
        phone.sdk = "32"
        rows = {r["name"]: r for r in sc.capabilities(phone.adb("192.168.1.9:5555"), PKG, "192.168.1.9:5555")["scenarios"]}
        self.assertTrue(rows["letra_grande"]["available"])
        for name in ("red_lenta", "sin_red", "sin_red_y_vuelta", "derecha_a_izquierda"):
            self.assertTrue(rows[name]["reason"], name)

    def test_requests_keep_the_number_as_given(self):
        for n in (1, 8, 15, 40, 125, 5000):
            self.assertEqual(sc.request(PKG, n)["max"], n)
        for bad in (0, -3, 2 ** 31, 2.5, True):
            with self.assertRaises(AuditError):
                sc.request(PKG, bad)
        with self.assertRaises(AuditError):
            sc.request(PKG, 5, ROUTE)
        with self.assertRaises(AuditError):
            sc.request(PKG, None, ROUTE, 51)
        for bad in ("0", "-1", "2.5", "", "x", "99999999999"):
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                audit.main(["run", PKG, "--serial", "s", "--out", "o", "--max", bad])


class EventTests(Case):
    def one(self, name, screens, phone=None, **more):
        phone = phone or Phone()
        phone.screens = [s for s in screens for _ in (0, 1)]
        before = phone.state()
        result = sc.events(phone.adb(), PKG, [name], log=lambda *_: None, **more)["events"][0]
        self.assertEqual(phone.state(), before)
        return result

    def test_what_is_typed_and_checked_survives_or_not(self):
        self.assertEqual(self.one("pausa", [FORM, FORM])["verdict"], "conserva")
        lost = self.one("recreacion", [FORM, EMPTY, EMPTY])
        self.assertEqual(lost["verdict"], "pierde")
        self.assertIn("name", " ".join(lost["why"]))
        self.assertNotIn("hola", json.dumps(lost))

    def test_every_event_puts_the_device_back(self):
        for name in sc.EVENTS:
            with self.subTest(name=name):
                self.assertEqual(self.one(name, [FORM])["verdict"], "conserva")

    def test_a_crash_is_told_without_its_message(self):
        phone = Phone()
        phone.crash = f"1700000001.1 1 1 E AndroidRuntime: FATAL EXCEPTION: main\nE AndroidRuntime: Process: {PKG}, PID: 9\nE AndroidRuntime: java.lang.IllegalStateException: correo ana@ejemplo.com"
        crash = self.one("rotacion", [FORM], phone)
        self.assertEqual((crash["verdict"], crash["why"]), ("cierra", ["java.lang.IllegalStateException"]))
        phone.crash = phone.crash.replace(PKG, "com.otra.app")
        self.assertEqual(self.one("rotacion", [FORM], phone)["verdict"], "conserva")

    def test_a_failed_event_does_not_spoil_the_next_one(self):
        phone = Phone()
        phone.fails = "user_rotation 1"
        phone.settings[("system", "accelerometer_rotation")] = "1"
        rows = sc.events(phone.adb(), PKG, ["rotacion", "pausa"], log=lambda *_: None)["events"]
        self.assertEqual([r["verdict"] for r in rows], ["indeterminado", "conserva"])
        self.assertEqual(phone.settings[("system", "accelerometer_rotation")], "1")

    def test_leaving_the_app_or_another_screen(self):
        other = screen(("TextView", "x", "Otra", "false"), ("Button", "y", "Entrar", "false"))
        self.assertEqual(self.one("muerte_del_proceso", [FORM, other])["verdict"], "pierde")
        self.assertEqual(self.one("pausa", [FORM, screen(("TextView", "z", "Inicio", "false"), package="com.launcher")])["verdict"], "pierde")


def raw(pixels, w=40, h=40, head=4):
    """What `screencap` gives: width, height, format, colour space and RGBA."""
    return struct.pack("<3I", w, h, 1) + bytes(head) + b"".join(bytes(pixels(x, y)) + b"\xff" for y in range(h) for x in range(w))


class OverdrawTests(Case):
    APP = FORM.replace("[0,0][1,1]", "[0,8][40,40]", 1)

    def phone(self, tint, base=(200, 180, 160), **kw):
        phone = Phone(**kw)
        phone.screens = [self.APP]

        def mix(x, y, painted):
            c = tint(x, y)
            return tuple(round((u * (255 - c[3]) + v * c[3]) / 255) for u, v in zip(base, c)) if painted and c else base
        phone.picture = lambda painted: raw(lambda x, y: mix(x, y, painted))
        return phone

    def test_layers_are_read_from_the_colours_of_android_inside_the_app_only(self):
        # The bar above the app is painted red and must not count; the app is half clean and half with four layers.
        phone = self.phone(lambda x, y: sc.LAYERS[3] if y < 8 or x >= 20 else None)
        before = phone.state()
        r = sc.overdraw(phone.adb(), PKG)
        self.assertEqual((r["verdict"], r["extra_layers"]), ("mirar", {"sin_capas_de_mas": 50, "una": 0, "dos": 0, "tres": 0, "cuatro_o_mas": 50}))
        self.assertEqual(phone.state(), before)
        self.assertFalse(sc.state_file("emulator-5554").exists())

    def test_each_layer_is_told_from_the_others(self):
        phone = self.phone(lambda x, y: sc.LAYERS[x // 10])
        r = sc.overdraw(phone.adb(), PKG)
        self.assertEqual(sum(r["extra_layers"].values()), 100)
        self.assertGreater(min(list(r["extra_layers"].values())[1:]), 15)

    def test_what_cannot_be_read_is_not_a_figure(self):
        for tint, base in ((lambda x, y: None, (9, 9, 9)), (lambda x, y: sc.LAYERS[0], (0, 0, 0)), (lambda x, y: (90, 10, 200, 200), (200, 180, 160))):
            r = sc.overdraw(self.phone(tint, base).adb(), PKG)
            self.assertEqual(r["verdict"], "indeterminado")
            self.assertNotIn("extra_layers", r)

    def test_a_failure_halfway_puts_the_setting_back(self):
        phone = self.phone(lambda x, y: None)
        phone.picture = lambda painted: raw(lambda x, y: (1, 2, 3)) if not painted else b""
        with self.assertRaises(AuditError):
            sc.overdraw(phone.adb(), PKG)
        self.assertEqual(phone.overdraw, "")

    def test_a_personal_phone_is_left_alone(self):
        phone = self.phone(lambda x, y: None, emulator=False, accounts=1)
        with self.assertRaises(AuditError):
            sc.overdraw(phone.adb("SER"), PKG, declared="SER")
        self.assertFalse([x for x in phone.lines if "setprop" in x or "am start" in x])

    def test_from_the_command_line(self):
        code, out, err = self.main("overdraw", PKG, "--serial", "emulator-5554", "--json", phone=self.phone(lambda x, y: sc.LAYERS[1]))
        self.assertEqual((code, json.loads(out)["extra_layers"]["dos"]), (0, 100), err)


class RunTests(Case):
    def test_an_engine_without_audits_says_so_before_touching_anything(self):
        phone = Phone()
        phone.build = 11
        before = phone.state()
        with self.assertRaisesRegex(AuditError, "compilación 12"):
            sc.audit(phone.adb(), sc.request(PKG, 8, scenario="letra_maxima"), self.tmp / "x", log=lambda *_: None)
        self.assertEqual((phone.state(), phone.engine), (before, None))

    def test_an_audit_leaves_its_files_and_nothing_on_the_phone(self):
        phone = Phone()
        code, out, _ = self.main("run", PKG, "--serial", "emulator-5554", "--max", 15, "--out", self.tmp / "o", "--json", phone=phone)
        self.assertEqual(code, 0)
        self.assertEqual(phone.engine["max"], 15)
        self.assertTrue((self.tmp / "o/issues.json").is_file())
        self.assertFalse((self.tmp / "o/request.json").exists())
        self.assertTrue(json.loads(out)["issues"])
        self.assertRegex(phone.lines[-1], r"^shell rm -f \S+\.json \S+\.zip$")
        engine = next(x for x in phone.lines if "app_process" in x)
        self.assertRegex(engine, rf"Engine {PKG} 15 \S+\.zip audit \S+\.json$")

    def test_repeating_compares_with_the_reference(self):
        phone = Phone()
        reference = audit_zip(self.tmp / "before.zip")
        code, out, _ = self.main("run", "--repeat", reference, "--rounds", 3, "--serial", "emulator-5554", "--out", self.tmp / "o", "--json", phone=phone)
        self.assertEqual(code, 0)
        self.assertEqual((phone.engine["mode"], phone.engine["rounds"], json.loads(phone.engine["plan"])["steps"]), ("replay", 3, ROUTE["steps"]))
        self.assertNotIn("max", phone.engine)
        self.assertEqual(json.loads(out)["comparison"]["counts"]["resuelta"], FIXTURE["expected"]["counts"]["resuelta"])
        self.assertEqual(self.main("run", "--repeat", audit_zip(self.tmp / "manual.zip", route=None), "--serial", "e", "--out", self.tmp / "p", phone=phone)[0], 1)

    def test_nothing_is_overwritten(self):
        (self.tmp / "o").mkdir()
        self.assertEqual(self.main("run", PKG, "--serial", "emulator-5554", "--out", self.tmp / "o", phone=Phone())[0], 1)


class SourceTests(Case):
    def setUp(self):
        super().setUp()
        self.project = self.tmp / "proyecto"
        for name, text in {"app/src/main/java/Pago.kt": "class Pago {\n  fun cobrar() {\n    error(\"x\")\n  }\n}\n", "app/src/main/java/Ajustes.kt": "val a = R.string.save\nButton(id = R.id.btn_save)\n",
                           "app/src/main/res/values/strings.xml": "<resources>\n<string name=\"save\">Guardar</string>\n</resources>\n", "build/Pago.kt": "nada\nnada\nnada\n"}.items():
            path = self.project / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")

    def files(self):
        return {"issues": {"issues": [{"id": "I-abc123", "area": "estabilidad", "screen": "Ajustes", "evidence": [{"file": "errors.json", "ref": "E-1"}], "repro": {"steps": [{"action": "pulsar", "control": "Guardar"}]}},
                                      {"id": "I-def456", "area": "visual", "where": {"resource_id": PKG + ":id/btn_save"}}]},
                "errors": {"events": [{"id": "E-1", "frames": ["com.ejemplo.Pago.cobrar(Pago.kt:3)"]}]}}

    def test_the_trace_goes_first_and_text_leads_through_resources(self):
        found = source.locate(self.files(), "I-abc123", self.project)["candidates"]
        self.assertEqual((found[0]["file"], found[0]["line"], found[0]["confidence"]), ("app/src/main/java/Pago.kt", 3, "alta"))
        self.assertIn(("app/src/main/java/Ajustes.kt", 1), [(c["file"], c["line"]) for c in found])
        self.assertEqual(source.locate(self.files(), "I-def456", self.project)["candidates"][0]["line"], 2)

    def test_a_fix_needs_permission_and_leaves_the_project_as_it_was(self):
        def git(*a):
            return subprocess.run(["git", "-C", str(self.project), "-c", "user.name=t", "-c", "user.email=t@t", *a], check=True, capture_output=True, text=True).stdout
        git("init", "-q", "-b", "main")
        git("add", ".")
        git("commit", "-qm", "x")
        (self.project / "sin-guardar.txt").write_text("x")
        with self.assertRaisesRegex(AuditError, "--allow-changes"):
            source.prepare(self.project, "I-abc123")
        self.assertEqual(git("branch", "--format=%(refname:short)").split(), ["main"])
        made = source.prepare(self.project, "I-abc123", True)
        self.assertTrue((Path(made["folder"]) / "app/src/main/java/Pago.kt").is_file())
        self.assertIn("warning", made)
        self.assertEqual(git("branch", "--show-current").strip(), "main")
        self.assertEqual(git("status", "--porcelain").strip(), "?? sin-guardar.txt")
        with self.assertRaises(AuditError):
            source.prepare(self.project, "I-abc123", True)


class Aws:
    """The part of Device Farm that is used. `calls` is what it was asked."""

    def __init__(self, remaining=800.0, fail_upload=False):
        self.calls, self.remaining, self.fail_upload, self.n, self.status = [], remaining, fail_upload, 0, "COMPLETED"

    def list_devices(self, **k):
        self.calls.append("list_devices")
        if "nextToken" not in k:
            return {"devices": [], "nextToken": "2"}
        base = "arn:aws:devicefarm:us-west-2::device:"
        return {"devices": [{"arn": base + "A", "name": "Google Pixel 8a", "os": "17", "availability": "AVAILABLE"}, {"arn": base + "B", "name": "Google Pixel 9 Emulator", "os": "16"},
                            {"arn": base + "C", "name": "Samsung S9", "os": "10"}, {"arn": base + "D", "name": "Google Pixel 10", "os": "17", "availability": "BUSY"}]}

    def get_account_settings(self):
        return {"accountSettings": {"trialMinutes": {"total": 1000.0, "remaining": self.remaining}}}

    def create_upload(self, **k):
        self.n += 1
        self.calls.append(("create_upload", k["type"]))
        return {"upload": {"arn": f"arn:aws:devicefarm:us-west-2:1:upload:p/{self.n}", "url": f"https://s3/{self.n}"}}

    def get_upload(self, arn):
        return {"upload": {"status": "FAILED" if self.fail_upload and arn.endswith("/3") else "SUCCEEDED", "message": "malo"}}

    def delete_upload(self, arn):
        self.calls.append(("delete_upload", arn[-1]))

    def schedule_run(self, **k):
        self.calls.append("schedule_run")
        self.run = k
        return {"run": {"arn": "arn:aws:devicefarm:us-west-2:1:run:p/r"}}

    def get_run(self, arn):
        return {"run": {"status": self.status, "result": "PASSED", "deviceMinutes": {"total": 9.5, "metered": 9.5}}}

    def list_jobs(self, arn):
        return {"jobs": [{"arn": "arn:aws:devicefarm:us-west-2:1:job:p/r/" + x, "status": "COMPLETED", "result": "PASSED", "device": {"name": name, "os": "17"}} for x, name in (("1", "Google Pixel 8a"), ("2", "Google Pixel 10"), ("3", "../../x"))]}

    def list_artifacts(self, arn, type):
        return {"artifacts": [{"type": "TESTSPEC_OUTPUT", "url": "https://s3/log"}, {"type": "CUSTOMER_ARTIFACT", "url": "https://s3/" + arn[-1]}]}


class FarmTests(Case):
    def setUp(self):
        super().setUp()
        for name in ("app.apk", "engine.apk"):
            with zipfile.ZipFile(self.tmp / name, "w") as z:
                z.writestr("AndroidManifest.xml", name)
        self.sent = []

    def plan(self, aws, **more):
        args = {"asked": sc.request(PKG, 15), "wanted": ["Google Pixel 8a", "Google Pixel 10"], "minutes": 20} | more
        return farm.plan(farm.Farm(aws, "arn:p"), self.tmp / "app.apk", self.tmp / "engine.apk", **args)

    def submit(self, aws, planned, **more):
        args = {"confirm": planned[0]["confirm"], "no_private_data": True} | more
        return farm.submit(farm.Farm(aws, "arn:p"), planned, self.tmp / "envio.json", put=lambda url, data: self.sent.append((url, data)), pause=0, log=lambda *_: None, **args)

    def test_only_physical_phones_that_can_run_it(self):
        f = farm.Farm(Aws(), "arn:p")
        self.assertEqual([d["name"] for d in farm.devices(f)], ["Google Pixel 10", "Google Pixel 8a"])
        self.assertEqual(len(farm.devices(f, True)), 3)
        with self.assertRaises(AuditError):
            farm.choose(f, ["Samsung S9"])

    def test_the_plan_sends_nothing_and_tells_the_most_it_can_cost(self):
        aws = Aws(remaining=30)
        what, _ = self.plan(aws)
        self.assertEqual(aws.calls, ["list_devices", "list_devices"])
        self.assertEqual((what["estimate"]["minutes_at_most"], what["estimate"]["paid_minutes_at_most"], what["estimate"]["usd_at_most"]), (40, 10.0, 1.7))
        with self.assertRaisesRegex(AuditError, "--accept-cost"):
            self.submit(aws, (what, _))
        with self.assertRaises(AuditError):
            self.plan(aws, minutes=151)

    def test_nothing_is_sent_without_the_code_and_the_statement(self):
        aws = Aws()
        planned = self.plan(aws)
        for more in ({"confirm": ""}, {"confirm": "otra"}, {"no_private_data": False}):
            with self.assertRaises(AuditError):
                self.submit(aws, planned, **more)
        self.assertEqual((self.sent, "schedule_run" in aws.calls), ([], False))
        self.assertNotEqual(planned[0]["confirm"], self.plan(aws, minutes=21)[0]["confirm"])
        self.assertEqual(planned[0]["confirm"], self.plan(aws)[0]["confirm"])

    def test_what_is_sent_and_how_it_is_run(self):
        aws = Aws()
        kept = self.submit(aws, self.plan(aws, network="3g_media", events=("pausa",)))
        self.assertEqual([u for u, _ in self.sent], [f"https://s3/{n}" for n in range(1, 5)])
        with zipfile.ZipFile(io.BytesIO(self.sent[2][1])) as z:
            self.assertEqual(set(z.namelist()), {"pc/" + n for n in farm.SCRIPTS} | {"job.json", "requirements.txt", "tests/test_audit.py"})
            job = json.loads(z.read("job.json"))
        self.assertEqual((job["condition"], job["events"], job["request"]["scenario"], job["request"]["max"]), ("normal", ["pausa"], "red_3g_media", 15))
        self.assertEqual(aws.run["deviceSelectionConfiguration"]["maxDevices"], 2)
        self.assertEqual(aws.run["executionConfiguration"]["jobTimeoutMinutes"], 20)
        self.assertTrue(aws.run["configuration"]["networkProfileArn"].endswith(":public3"))
        self.assertEqual(aws.run["configuration"]["auxiliaryApps"], [kept["uploads"][1]])
        self.assertEqual(farm.load(self.tmp / "envio.json"), kept)
        self.assertEqual(farm.clean(farm.Farm(aws, "arn:p"), kept), [])

    def test_a_refused_file_starts_nothing_and_is_deleted(self):
        aws = Aws(fail_upload=True)
        with self.assertRaisesRegex(AuditError, "malo"):
            self.submit(aws, self.plan(aws))
        self.assertNotIn("schedule_run", aws.calls)
        self.assertEqual([c for c in aws.calls if c[0] == "delete_upload"], [("delete_upload", "1"), ("delete_upload", "2"), ("delete_upload", "3")])

    def test_results_come_back_one_folder_per_phone_and_compared(self):
        aws = Aws()
        kept = self.submit(aws, self.plan(aws))

        def get(url):
            out = io.BytesIO()
            with zipfile.ZipFile(out, "w") as z:
                if url[-1] in "12":
                    z.write(audit_zip(self.tmp / ("j" + url[-1]), "before" if url[-1] == "1" else "after"), "Host_Machine_Files/$DEVICEFARM_LOG_DIR/audit/session.zip")
                else:
                    z.writestr("x/audit/problem.txt", "APK Explorer no está instalada")
            return out.getvalue()
        result = farm.fetch(farm.Farm(aws, "arn:p"), kept, self.tmp / "vuelta", get=get)
        a, b, c = result["devices"]
        self.assertEqual(b["comparison"]["counts"], FIXTURE["expected"]["counts"])
        self.assertEqual(b["compared_with"], "Google Pixel 8a")
        self.assertIn("no está instalada", c["message"])
        self.assertIn("problem", c)
        self.assertEqual(sorted(p.name for p in (self.tmp / "vuelta").iterdir()), ["01-google-pixel-8a-17", "02-google-pixel-10-17", "farm.json"])
        aws.status = "RUNNING"
        with self.assertRaises(AuditError):
            farm.fetch(farm.Farm(aws, "arn:p"), kept, self.tmp / "otra", get=get)

    def test_the_job_on_the_farm_leaves_the_audit_and_the_events(self):
        with zipfile.ZipFile(io.BytesIO(farm.bundle(sc.request(PKG, 8), "letra_grande", ["pausa"]))) as z:
            (self.tmp / "job.json").write_bytes(z.read("job.json"))
        phone = Phone(emulator=False, accounts=3)
        before = phone.state()
        with patch.dict(os.environ, {"DEVICEFARM_DEVICE_UDID": "FARM1"}):
            code, _, err = self.main("farm-job", self.tmp / "job.json", "--out", self.tmp / "log/audit", phone=phone)
        self.assertEqual((code, phone.state()), (0, before), err)
        self.assertEqual(sorted(p.name for p in (self.tmp / "log/audit").iterdir()), ["events.json", "session.zip"])

    def test_the_scripts_sent_are_enough_on_their_own(self):
        with zipfile.ZipFile(io.BytesIO(farm.bundle(sc.request(PKG, 8), "normal", []))) as z:
            z.extractall(self.tmp / "aws")
        p = subprocess.run([os.sys.executable, "-I", "-c", "import sys;sys.path.insert(0,'.');import audit;audit.parser()"], cwd=self.tmp / "aws/pc", capture_output=True, text=True)
        self.assertEqual(p.returncode, 0, p.stderr)


if __name__ == "__main__":
    unittest.main()
