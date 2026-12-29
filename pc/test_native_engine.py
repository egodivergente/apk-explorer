import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

import native_engine as n

APK = "/data/app/~~Zr1x==/com.egodivergente.apkexplorer-AbC_9==/base.apk"


def shell_with(pm, dumpsys):
    def shell(line):
        return pm if line.startswith("pm path") else dumpsys
    return shell


def session_zip(states, extra=()):
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w") as z:
        z.writestr("agent.json", json.dumps({"package": "com.me.app", "status": "finished_partial", "mode": "explore",
                                             "app_version": "2.1", "states": states, "pending_actions": 3, "actions": 7}))
        z.writestr("AUDIT.md", "# guide")
        for name in ("screens/main/001-home.png", "screens/main/001-home.xml", "screens/settings/002-settings.png"):
            z.writestr(name, "x")
        for name in extra:
            z.writestr(name, "evil")
    return data.getvalue()


class InstalledTests(unittest.TestCase):
    def test_reads_path_and_version(self):
        app = n.installed(shell_with("package:" + APK + "\n", "  versionCode=11 minSdk=34 targetSdk=36\n  versionName=1.1.0\n"))
        self.assertEqual(app, {"apk": APK, "version_code": 11, "version_name": "1.1.0"})

    def test_prefers_base_apk_of_split_install(self):
        app = n.installed(shell_with("package:/data/app/x/split_config.es.apk\npackage:/data/app/x/base.apk\n", "versionCode=12"))
        self.assertEqual(app["apk"], "/data/app/x/base.apk")

    def test_missing_or_odd_path_is_none(self):
        self.assertIsNone(n.installed(shell_with("", "")))
        self.assertIsNone(n.installed(shell_with("package:/data/app/x/base.apk; reboot\n", "versionCode=11")))

    def test_require_explains_what_to_do(self):
        with self.assertRaisesRegex(n.NotInstalled, "no está instalada"):
            n.require(shell_with("", ""))
        with self.assertRaisesRegex(n.NotInstalled, "1.0.1 es anterior a 1.1.0"):
            n.require(shell_with("package:" + APK, "versionCode=10 versionName=1.0.1"))
        self.assertEqual(n.require(shell_with("package:" + APK, "versionCode=11 versionName=1.1.0"))["apk"], APK)

    def test_require_says_when_android_is_too_old(self):
        props = {"getprop ro.build.version.sdk": "29\n", "getprop ro.build.version.release": "10\n"}
        with self.assertRaisesRegex(n.NotInstalled, r"Android 10 \(API 29\) y APK Explorer necesita Android 14"):
            n.require(lambda line: props.get(line, ""))
        props["getprop ro.build.version.sdk"] = "34\n"
        with self.assertRaisesRegex(n.NotInstalled, "no está instalada"):
            n.require(lambda line: props.get(line, ""))

    def test_detect_never_raises(self):
        class Old:
            def shell(self, *args):
                return {"pm": "package:" + APK, "dumpsys": "versionCode=10"}[args[0]]

        class Broken:
            def shell(self, *args):
                raise RuntimeError("offline")

        class Silent:
            def shell(self, *args):
                return None

        for device in (Old(), Broken(), Silent()):
            self.assertIsNone(n.detect(device))


class CommandTests(unittest.TestCase):
    def test_quotes_every_argument(self):
        line = n.command(APK, "Mcp", ["--allow", "com.a.b,com.c.d", "--lang", "es"])
        self.assertEqual(line, "CLASSPATH='" + APK + "' app_process / com.egodivergente.apkexplorer.Mcp --allow com.a.b,com.c.d --lang es")
        self.assertIn("com.egodivergente.apkexplorer.Engine com.me.app 12 /data/local/tmp/x.zip",
                      n.command("/data/local/tmp/e.apk", "Engine", ["com.me.app", 12, "/data/local/tmp/x.zip"]))
        self.assertIn("'a b'", n.command(APK, "Engine", ["a b"]))

    def test_refuses_other_classes_and_paths(self):
        for apk, main in ((APK, "Other"), ("/data/app/base.apk;id", "Mcp"), ("relative.apk", "Mcp")):
            with self.assertRaises(ValueError):
                n.command(apk, main)


class ExtractAndBundleTests(unittest.TestCase):
    STATES = [{"title": "Inicio", "image": "screens/main/001-home.png", "xml": "screens/main/001-home.xml", "section": "main", "route": []},
              {"title": "Malo", "image": "../../evil.png", "xml": ""},
              {"title": "Ajustes", "image": "screens/settings/002-settings.png", "xml": "screens/settings/002-settings.xml", "depth": 1}]

    def test_extract_keeps_only_engine_files(self):
        with tempfile.TemporaryDirectory() as d:
            archive = Path(d) / "s.zip"
            archive.write_bytes(session_zip(self.STATES, extra=("../outside.png", "screens/main/../../x.png", "notes.txt", "screens/main/run.sh")))
            out = Path(d) / "out"
            written = n.extract(archive, out)
            self.assertEqual(sorted(written), ["AUDIT.md", "agent.json", "screens/main/001-home.png", "screens/main/001-home.xml", "screens/settings/002-settings.png"])
            self.assertFalse((Path(d) / "outside.png").exists())
            self.assertFalse((out / "notes.txt").exists())

    def test_bundle_lists_existing_captures(self):
        with tempfile.TemporaryDirectory() as d:
            archive = Path(d) / "s.zip"
            archive.write_bytes(session_zip(self.STATES))
            out = Path(d) / "out"
            n.extract(archive, out)
            manifest = n.bundle(out)
            self.assertEqual(manifest["engine"], "native")
            self.assertEqual(manifest["package"], "com.me.app")
            self.assertEqual([s["title"] for s in manifest["screens"]], ["Inicio", "Ajustes"])
            self.assertEqual(manifest["screens"][1]["number"], 2)
            self.assertIsNone(manifest["screens"][1]["ui_tree"])
            self.assertTrue(manifest["screens"][0]["ui_tree"].endswith("001-home.xml"))
            self.assertEqual(manifest["coverage"]["pending_actions"], 3)
            self.assertFalse(manifest["coverage"]["complete"])
            self.assertEqual(json.loads(Path(manifest["manifest"]).read_text(encoding="utf-8"))["screens"][0]["title"], "Inicio")


class ExploreTests(unittest.TestCase):
    def test_runs_installed_engine_fetches_archive_and_cleans_up(self):
        calls = []
        archive = session_zip(ExtractAndBundleTests.STATES)

        class Device:
            def call(self, *args, binary=False, timeout=60):
                calls.append(args)
                if args[0] == "shell" and "app_process" in args[1]:
                    raise RuntimeError("exit 1")
                return archive if args[0] == "exec-out" else ""

        with tempfile.TemporaryDirectory() as d:
            manifest = n.explore(Device(), {"apk": APK, "version_code": 11, "version_name": "1.1.0"}, "com.me.app", 125,
                                 Path(d) / "run", log=lambda m: None)
            self.assertEqual(len(manifest["screens"]), 2)
            self.assertTrue((Path(d) / "run/session.zip").is_file())
        run = calls[0][1]
        self.assertTrue(run.startswith("CLASSPATH='" + APK + "' app_process / com.egodivergente.apkexplorer.Engine com.me.app 125 /data/local/tmp/apk-explorer-pc-"))
        remote = run.split()[-1]
        self.assertEqual(calls[1], ("exec-out", "cat " + remote))
        self.assertEqual(calls[2], ("shell", "rm -f " + remote))

    def test_the_maximum_is_taken_as_asked_or_refused(self):
        self.assertEqual([n.max_captures(v) for v in (1, 8, 15, 40, 5000)], [1, 8, 15, 40, 5000])
        for bad in (0, -1, 2.5, "7", True, None, 2 ** 31):
            with self.assertRaises(ValueError):
                n.max_captures(bad)

    def test_no_archive_is_an_error_and_still_cleans_up(self):
        calls = []

        class Device:
            def call(self, *args, binary=False, timeout=60):
                calls.append(args)
                return b"" if binary else ""

        with tempfile.TemporaryDirectory() as d:
            with self.assertRaisesRegex(RuntimeError, "no dejó archivo"):
                n.explore(Device(), {"apk": APK, "version_code": 11, "version_name": "1.1.0"}, "com.me.app", 5, Path(d) / "run", log=lambda m: None)
        self.assertTrue(calls[-1][1].startswith("rm -f /data/local/tmp/apk-explorer-pc-"))

    def test_invalid_package_touches_nothing(self):
        with tempfile.TemporaryDirectory() as d:
            with self.assertRaises(ValueError):
                n.explore(None, {"apk": APK}, "com.me.app;reboot", 5, Path(d) / "run")
            self.assertFalse((Path(d) / "run").exists())


if __name__ == "__main__":
    unittest.main()
