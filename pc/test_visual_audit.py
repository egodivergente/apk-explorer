import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile
from PIL import Image
from visual_audit import compare, hints


class VisualAuditTests(unittest.TestCase):
    def evidence(self, folder, name, *, replay=False, color="white", steps=None, status=None, environment=None, state_steps=None, truncated=False):
        path = folder / (name + ".zip")
        image = io.BytesIO()
        Image.new("RGB", (40, 80), color).save(image, "PNG")
        steps = [{"kind": "click", "label": "home"}] if steps is None else steps
        report = {"schema": 2, "package": "test.app", "replay": replay,
                  "status": status or ("replay_complete" if replay else "finished_partial"),
                  "environment": environment or {"density_dpi": 320}, "route": {"steps": steps},
                  "states": [{"route_step": step, "image": f"{i}.png", "xml": f"{i}.xml"} for i, step in enumerate(range(len(steps)+1) if state_steps is None else state_steps)]}
        if truncated:
            report["route_truncated"] = True
            report["route_total_steps"] = len(steps) + 1
            report["route"].update({"truncated": True, "total_steps": len(steps) + 1})
        with zipfile.ZipFile(path, "w") as z:
            z.writestr("agent.json", json.dumps(report))
            for s in report["states"]:
                z.writestr(s["image"], image.getvalue())
                z.writestr(s["xml"], '<hierarchy><node clickable="true" bounds="[0,0][40,60]" text="A"/></hierarchy>')
        return path

    def test_identical_replay(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            r = compare(self.evidence(p, "a"), self.evidence(p, "b", replay=True), p/"out")
            self.assertTrue(r["comparison_complete"])
            self.assertEqual(r["pairs"][0]["changed_pixel_percent"], 0)

    def test_changed_pixels(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            r = compare(self.evidence(p, "a"), self.evidence(p, "b", replay=True, color="black"), p/"out")
            self.assertEqual(r["pairs"][0]["changed_pixel_percent"], 100)

    def test_divergent_route_not_paired(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            r = compare(self.evidence(p, "a"), self.evidence(p, "b", replay=True, steps=[{"kind": "back"}]), p/"out")
            self.assertFalse(r["comparison_complete"])
            self.assertEqual(r["missing_steps"], [1])

    def test_failed_replay_and_environment_not_complete(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            r = compare(self.evidence(p, "a"), self.evidence(p, "b", replay=True, status="error", environment={"density_dpi": 160}), p/"out")
            self.assertFalse(r["comparison_complete"])
            self.assertFalse(r["environment_equal"])

    def test_older_capture_was_drawn_at_its_stated_density(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            for drawn, same in ((320, True), (560, False)):
                r = compare(self.evidence(p, "a"), self.evidence(p, "b", replay=True, environment={"density_dpi": 320, "render_density_dpi": drawn}), p/str(drawn))
                self.assertEqual(r["environment_equal"], same)
                self.assertEqual(r["comparison_complete"], same)

    def test_requires_replay(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            with self.assertRaisesRegex(ValueError, "replay"):
                compare(self.evidence(p, "a"), self.evidence(p, "b"), p/"out")

    def test_truncated_route_only_pairs_verified_prefix(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            r = compare(self.evidence(p, "a", state_steps=[0, 1, 2], truncated=True),
                        self.evidence(p, "b", replay=True, state_steps=[0, 1, 2], truncated=True), p/"out")
            self.assertEqual([pair["route_step"] for pair in r["pairs"]], [0, 1])
            self.assertEqual(r["missing_steps"], [2])
            self.assertTrue(r["route_incomplete"])
            self.assertFalse(r["comparison_complete"])

    def test_truncation_is_not_complete_even_if_all_states_are_within_prefix(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            r = compare(self.evidence(p, "a", truncated=True), self.evidence(p, "b", replay=True), p/"out")
            self.assertEqual(len(r["pairs"]), 2)
            self.assertFalse(r["comparison_complete"])

    def test_duplicate_steps_are_not_paired(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            r = compare(self.evidence(p, "a", state_steps=[0, 0, 1]), self.evidence(p, "b", replay=True), p/"out")
            self.assertEqual([pair["route_step"] for pair in r["pairs"]], [1])
            self.assertEqual(r["missing_steps"], [0, 0])
            self.assertFalse(r["comparison_complete"])

    def test_boolean_step_count_never_marks_comparison_complete(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            before = self.evidence(p, "a")
            with zipfile.ZipFile(before) as source:
                content = {name: source.read(name) for name in source.namelist()}
            report = json.loads(content["agent.json"])
            report["route_total_steps"] = True
            content["agent.json"] = json.dumps(report).encode()
            with zipfile.ZipFile(before, "w") as archive:
                for name, data in content.items():
                    archive.writestr(name, data)
            r = compare(before, self.evidence(p, "b", replay=True), p/"out")
            self.assertTrue(r["route_incomplete"])
            self.assertFalse(r["comparison_complete"])

    def test_missing_route_reports_clear_error(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            before = p / "missing-route.zip"
            with zipfile.ZipFile(before, "w") as archive:
                archive.writestr("agent.json", json.dumps({"schema": 2, "package": "test.app"}))
            with self.assertRaisesRegex(ValueError, "recorded route"):
                compare(before, self.evidence(p, "b", replay=True), p/"out")

    def test_geometry_hint_uses_density(self):
        result = hints('<node clickable="true" bounds="[0,0][80,96]"/>', 2)
        self.assertEqual(result[0]["width_dp"], 40)
        self.assertEqual(hints('<node clickable="true" bounds="[0,0][96,96]"/>', 2), [])


if __name__ == "__main__":
    unittest.main()
