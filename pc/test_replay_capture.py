import json
from pathlib import Path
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
            {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}] * 161},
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

    def test_160_complete_steps_pass_route_validation(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            reference = base / "reference.zip"
            route = {"schema": 1, "package": "test.app", "steps": [{"kind": "back"}] * 160}
            with zipfile.ZipFile(reference, "w") as archive:
                archive.writestr("route.json", json.dumps(route))
            with patch("replay_capture.subprocess.run", side_effect=RuntimeError("ADB invoked")) as adb:
                with self.assertRaisesRegex(RuntimeError, "ADB invoked"):
                    replay(reference, base / "out.zip", base / "app.apk", "adb", "test")
                adb.assert_called_once()


if __name__ == "__main__":
    unittest.main()
