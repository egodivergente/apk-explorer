import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile
from replay_capture import replay


class ReplayRouteTests(unittest.TestCase):
    def test_non_replayable_routes_are_rejected_before_adb(self):
        routes = [
            {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}], "truncated": True},
            {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}], "truncated": True, "total_steps": 2},
            {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}], "total_steps": 2},
            {"schema": 1, "package": "test.app", "steps": [], "mode": "observe"},
            {"schema": 1, "package": "test.app", "steps": []},
            {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}] * 3001},
            {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}], "total_steps": True},
        ]
        for route in routes:
            with self.subTest(route=route), tempfile.TemporaryDirectory() as tmp:
                base = Path(tmp)
                reference = base / "reference.zip"
                with zipfile.ZipFile(reference, "w") as archive:
                    archive.writestr("route.json", json.dumps(route))
                with patch("replay_capture.subprocess.run") as adb:
                    with self.assertRaisesRegex(ValueError, "route"):
                        replay(reference, base / "out.zip", base / "app.apk", "adb", "test")
                    adb.assert_not_called()


    def test_truncation_in_agent_report_blocks_replay(self):
        route = {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}]}
        reports = [
            {"route_truncated": True},
            {"route_total_steps": 2},
            {"route_total_steps": True},
            {"route": {**route, "truncated": True}},
        ]
        for report in reports:
            with self.subTest(report=report), tempfile.TemporaryDirectory() as tmp:
                base = Path(tmp)
                reference = base / "reference.zip"
                with zipfile.ZipFile(reference, "w") as archive:
                    archive.writestr("route.json", json.dumps(route))
                    archive.writestr("agent.json", json.dumps(report))
                with patch("replay_capture.subprocess.run") as adb:
                    with self.assertRaisesRegex(ValueError, "route"):
                        replay(reference, base / "out.zip", base / "app.apk", "adb", "test")
                    adb.assert_not_called()

    def test_consistent_agent_report_does_not_block_replay(self):
        route = {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}]}
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            reference = base / "reference.zip"
            with zipfile.ZipFile(reference, "w") as archive:
                archive.writestr("route.json", json.dumps(route))
                archive.writestr("agent.json", json.dumps({"route": route, "route_total_steps": 1, "route_truncated": False}))
            with patch("replay_capture.subprocess.run", side_effect=RuntimeError("ADB invoked")) as adb:
                with self.assertRaisesRegex(RuntimeError, "ADB invoked"):
                    replay(reference, base / "out.zip", base / "app.apk", "adb", "test")
                adb.assert_called_once()

    def test_the_longest_complete_route_passes_route_validation(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            reference = base / "reference.zip"
            route = {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}] * 3000}
            with zipfile.ZipFile(reference, "w") as archive:
                archive.writestr("route.json", json.dumps(route))
            with patch("replay_capture.subprocess.run", side_effect=RuntimeError("ADB invoked")) as adb:
                with self.assertRaisesRegex(RuntimeError, "ADB invoked"):
                    replay(reference, base / "out.zip", base / "app.apk", "adb", "test")
                adb.assert_called_once()

    def test_installed_app_runs_the_replay_without_pushing_an_apk(self):
        route = {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}]}
        installed = "/data/app/~~x==/com.egodivergente.apkexplorer-y==/base.apk"
        calls = []

        def fake_run(argv, **kwargs):
            calls.append(argv[3:])
            line = " ".join(argv[3:])
            stdout = {"shell getprop ro.product.model": "Pixel 8 Pro",
                      "shell pm path com.egodivergente.apkexplorer": "package:" + installed + "\n",
                      "shell dumpsys package com.egodivergente.apkexplorer": "versionCode=11 versionName=1.1.0"}.get(line, "")
            if argv[3] == "pull":
                with zipfile.ZipFile(argv[5], "w") as z:
                    z.writestr("agent.json", json.dumps({"status": "replay_complete", "states": [{}, {}]}))
            return subprocess.CompletedProcess(argv, 0, stdout, "")

        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            reference = base / "reference.zip"
            with zipfile.ZipFile(reference, "w") as archive:
                archive.writestr("route.json", json.dumps(route))
            with patch("replay_capture.subprocess.run", side_effect=fake_run):
                result = replay(reference, base / "out.zip", None, "adb", "test")
        self.assertEqual(result["status"], "replay_complete")
        self.assertEqual(result["captures"], 2)
        self.assertFalse(any(c[0] == "push" and str(c[1]).endswith(".apk") for c in calls))
        engine = next(c for c in calls if c[0] == "shell" and "app_process" in c[1])
        self.assertTrue(engine[1].startswith("CLASSPATH='" + installed + "' app_process / com.egodivergente.apkexplorer.Engine test.app 1 "))

    def test_replay_keeps_the_screens_the_reference_kept(self):
        route = {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}] * 3}
        states = [{"route_step": 0}, {"route_step": 2}, {"route_step": 2}, {"route_step": True},
                  {"route_step": 9}, {"route_step": -1}, {}, "x"]
        for report, expected in (({"states": states}, [0, 2]), ({"states": [{}]}, None), (None, None)):
            pushed = []

            def fake_run(argv, **kwargs):
                if argv[3] == "push" and str(argv[5]).endswith(".json"):
                    pushed.append(json.loads(Path(argv[4]).read_text(encoding="utf-8")))
                if argv[3] == "pull":
                    with zipfile.ZipFile(argv[5], "w") as z:
                        z.writestr("agent.json", json.dumps({"status": "replay_complete", "states": [{}, {}]}))
                return subprocess.CompletedProcess(argv, 0, "Pixel", "")

            with self.subTest(report=report), tempfile.TemporaryDirectory() as tmp:
                base = Path(tmp)
                reference = base / "reference.zip"
                with zipfile.ZipFile(reference, "w") as archive:
                    archive.writestr("route.json", json.dumps(route))
                    if report is not None:
                        archive.writestr("agent.json", json.dumps(report))
                with patch("replay_capture.subprocess.run", side_effect=fake_run):
                    replay(reference, base / "out.zip", base / "app.apk", "adb", "test")
                self.assertEqual(len(pushed), 1)
                self.assertEqual(pushed[0].get("capture_steps"), expected)
                self.assertEqual(pushed[0]["steps"], route["steps"])

    def test_old_app_is_refused_with_instructions(self):
        route = {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}]}

        def fake_run(argv, **kwargs):
            line = " ".join(argv[3:])
            stdout = "package:/data/app/x/base.apk" if "pm path" in line else "versionCode=10 versionName=1.0.1"
            return subprocess.CompletedProcess(argv, 0, stdout, "")

        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            reference = base / "reference.zip"
            with zipfile.ZipFile(reference, "w") as archive:
                archive.writestr("route.json", json.dumps(route))
            with patch("replay_capture.subprocess.run", side_effect=fake_run):
                with self.assertRaisesRegex(RuntimeError, "anterior a 1.1.0"):
                    replay(reference, base / "out.zip", None, "adb", "test")


if __name__ == "__main__":
    unittest.main()
