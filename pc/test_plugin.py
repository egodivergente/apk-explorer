import contextlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

import apk_explorer_mcp as m
import build_plugin

ROOT = build_plugin.HERE.parent
PLUGIN = ROOT / "plugins/apk-explorer"
sys.path.insert(1, str(build_plugin.SERVER))
import plugin_server  # noqa: E402

SPEC = {"version": "1.1.0", "instructions": "hello", "tools": [{"name": "list_apps"}]}

#: Answers like the phone; `die` leaves without answering.
PHONE = r'''
import json, sys
for line in sys.stdin:
    msg = json.loads(line)
    if "id" not in msg:
        continue
    if msg["method"] == "initialize":
        result = {"serverInfo": {"name": "apk-explorer", "version": "1.2.0"}, "capabilities": {"tools": {}}}
    elif msg["method"] == "tools/list":
        result = {"tools": [{"name": "list_apps"}, {"name": "new_tool"}]}
    elif msg["params"]["name"] == "die":
        print("apk-explorer mcp: cable out", file=sys.stderr, flush=True)
        sys.exit(1)
    else:
        result = {"content": [{"type": "text", "text": "ñ " + msg["params"]["name"]}], "isError": False}
    print(json.dumps({"jsonrpc": "2.0", "id": msg["id"], "result": result}), flush=True)
'''


def request(id_, method, **params):
    return (json.dumps({"jsonrpc": "2.0", "id": id_, "method": method, "params": params}) + "\n").encode()


def call(id_, name):
    return request(id_, "tools/call", name=name, arguments={})


class Output(io.BytesIO):
    """Collects the answers and lets a test wait for one before the agent leaves."""

    def __init__(self):
        super().__init__()
        self.changed = threading.Condition()

    def flush(self):
        with self.changed:
            self.changed.notify_all()

    def messages(self):
        return [json.loads(line) for line in self.getvalue().splitlines()]

    def wait_for(self, *ids):
        with self.changed:
            return self.changed.wait_for(lambda: set(ids) <= {m.get("id") for m in self.messages()}, 40)


class RelayTests(unittest.TestCase):
    def talk(self, command, lines, **options):
        """The answers to `lines`, each sent once the one before has been answered."""
        out = Output()
        relay = plugin_server.Relay(command, SPEC, out, **options)

        def one_by_one():
            for line in lines:
                yield line
                id_ = json.loads(line).get("id") if line.startswith(b"{") else None
                if id_ is not None:
                    self.assertTrue(out.wait_for(id_), "no answer to " + repr(id_))
        with contextlib.redirect_stderr(io.StringIO()):
            relay.serve(one_by_one())
        return out.messages()

    def test_opening_does_not_need_or_look_for_the_phone(self):
        with patch.object(plugin_server, "Phone", side_effect=AssertionError("phone used")):
            replies = self.talk(["none"], [request(1, "initialize", protocolVersion="2025-06-18"),
                                           b'{"jsonrpc":"2.0","method":"notifications/initialized"}\n',
                                           request("b", "tools/list"), request(3, "ping"), request(4, "resources/list"), b"nonsense\n"])
        self.assertEqual([r["id"] for r in replies], [1, "b", 3, 4, None])
        self.assertEqual(replies[0]["result"]["protocolVersion"], "2025-06-18")
        self.assertEqual(replies[0]["result"]["instructions"], "hello")
        self.assertEqual(replies[1]["result"]["tools"], SPEC["tools"])
        self.assertEqual(replies[3]["error"]["code"], -32601)

    def test_calls_reach_the_phone_and_its_own_tool_list_wins(self):
        replies = self.talk([sys.executable, "-c", PHONE], [call(1, "list_apps"), call("1", "list_apps")])
        self.assertEqual(replies[0]["method"], "notifications/tools/list_changed")
        self.assertEqual([r["id"] for r in replies[1:]], [1, "1"])
        self.assertEqual(replies[1]["result"]["content"][0]["text"], "ñ list_apps")

    def test_without_a_phone_the_call_says_why(self):
        missing = "import sys; print('apk-explorer mcp: no hay ningún móvil', file=sys.stderr); sys.exit(2)"
        replies = self.talk([sys.executable, "-c", missing], [call(1, "list_apps")])
        self.assertTrue(replies[0]["result"]["isError"])
        self.assertIn("nothing was done: no hay ningún móvil\n", replies[0]["result"]["content"][0]["text"])
        replies = self.talk(["/no/such/program"], [call(1, "list_apps")])
        self.assertTrue(replies[0]["result"]["isError"])

    def test_a_silent_phone_is_given_up(self):
        replies = self.talk([sys.executable, "-c", "import time; time.sleep(60)"], [call(1, "list_apps")], connect_timeout=2)
        self.assertIn("did not answer", replies[0]["result"]["content"][0]["text"])

    def test_a_lost_phone_answers_the_call_and_the_next_one_reconnects(self):
        replies = {r["id"]: r["result"] for r in self.talk([sys.executable, "-c", PHONE], [call(1, "die"), call(2, "list_apps")]) if "id" in r}
        self.assertTrue(replies[1]["isError"])
        self.assertIn("lost: cable out", replies[1]["content"][0]["text"])
        self.assertFalse(replies[2]["isError"])

    def test_a_phone_that_leaves_while_opening_does_not_stop_the_next_calls(self):
        leaves = ("import json, sys, os; m = json.loads(sys.stdin.readline()); os.close(0); "
                  "print(json.dumps({'jsonrpc': '2.0', 'id': m['id'], 'result': {}}), flush=True)")
        write = plugin_server.Phone.write

        def slow(phone, message):
            if message["method"] == "notifications/initialized":
                phone.process.wait(20)
            write(phone, message)
        with patch.object(plugin_server.Phone, "write", slow):
            replies = self.talk([sys.executable, "-c", leaves], [call(1, "list_apps"), call(2, "list_apps")])
        self.assertEqual([(r["id"], r["result"]["isError"]) for r in replies], [(1, True), (2, True)])

    def test_giving_up_leaves_no_process_behind(self):
        """The launcher's own child, adb, holds the pipes and ignores that they closed."""
        with tempfile.TemporaryDirectory() as folder:
            alive = Path(folder) / "alive"
            child = f"import time\nwhile True:\n open({str(alive)!r}, 'a').write('x'); time.sleep(0.1)"
            launcher = f"import subprocess, sys; subprocess.run([sys.executable, '-c', {child!r}])"
            self.talk([sys.executable, "-c", launcher], [call(1, "list_apps")], connect_timeout=2)
            size = alive.stat().st_size
            self.assertGreater(size, 0)
            time.sleep(1)
            self.assertEqual(alive.stat().st_size, size)

    def test_an_old_connection_cannot_answer_for_the_new_one(self):
        out = Output()
        relay = plugin_server.Relay(["none"], SPEC, out)
        quiet = [sys.executable, "-c", "import sys; sys.stdin.read()"]
        old, new = (plugin_server.Phone(quiet, relay.from_phone, relay.lost, relay.closing) for _ in range(2))
        old.expect(1)
        new.expect(2)
        old.kill()
        self.assertTrue(out.wait_for(1))
        relay.from_phone(old, {"jsonrpc": "2.0", "id": 1, "result": {}})
        relay.from_phone(new, {"jsonrpc": "2.0", "id": 2, "result": {}})
        new.kill()
        self.assertEqual([m["id"] for m in out.messages()], [1, 2])

    def test_nothing_starts_on_the_phone_once_the_agent_has_gone(self):
        out = Output()
        relay = plugin_server.Relay([sys.executable, "-c", "import time; time.sleep(60)"], SPEC, out)
        start = time.monotonic()
        with contextlib.redirect_stderr(io.StringIO()):
            relay.serve([call(i, "explore") for i in range(4)])
        self.assertLess(time.monotonic() - start, 15)
        self.assertNotIn("isError\": false", out.getvalue().decode())

    def test_settings_left_empty_are_ignored(self):
        self.assertEqual(plugin_server.clean(["--allow", "", "--serial", " "]), [])
        self.assertEqual(plugin_server.clean(["--allow", "com.a.b, com.c.d", "--serial", "", "--allow-any"]),
                         ["--allow", "com.a.b, com.c.d", "--allow-any"])

    def test_the_start_script_runs_the_server(self):
        script = str(build_plugin.SERVER / ("start.cmd" if os.name == "nt" else "start"))
        if os.name != "nt" and not os.access(script, os.X_OK):
            self.fail("server/start must be executable")
        p = subprocess.run([script, "--allow", "", "--serial", ""], input=request(1, "tools/list"), capture_output=True, timeout=60)
        self.assertEqual(len(json.loads(p.stdout)["result"]["tools"]), 13, p.stderr)
        self.assertEqual(p.returncode, 0)


class ConfigTests(unittest.TestCase):
    def options(self, **values):
        base = {"allow": None, "allow_any": False, "lang": None, "rish": False, "adb": None, "serial": None}
        return m.argparse.Namespace(**dict(base, **values))

    def settle(self, config, termux=False, rish=None, env=None, **options):
        with patch.object(m, "in_termux", return_value=termux), patch.object(m, "find_rish", return_value=rish), \
                patch.dict(os.environ, env or {}):
            if not env:
                os.environ.pop("ANDROID_SERIAL", None)
            return m.settle(self.options(**options), config)

    def test_transport_is_rish_in_termux_and_adb_elsewhere(self):
        self.assertFalse(self.settle({}, rish="/bin/rish").rish)
        self.assertEqual(self.settle({}, termux=True, rish="/bin/rish").rish, "/bin/rish")
        self.assertFalse(self.settle({}, termux=True).rish)
        self.assertFalse(self.settle({}, termux=True, rish="/bin/rish", serial="abc").rish)
        self.assertFalse(self.settle({}, termux=True, rish="/bin/rish", env={"ANDROID_SERIAL": "abc"}).rish)
        self.assertFalse(self.settle({"rish": False}, termux=True, rish="/bin/rish").rish)
        self.assertEqual(self.settle({"serial": "abc"}, termux=True, rish="/bin/rish").serial, "abc")
        self.assertEqual(self.settle({"serial": "abc"}, adb="/sdk/adb").serial, "abc")
        self.assertEqual(self.settle({"serial": "abc"}, env={"ANDROID_SERIAL": "xyz"}).serial, "xyz")

    def test_config_adds_to_the_command_line(self):
        o = self.settle({"allow": ["com.a.b"], "serial": "abc", "lang": "en"}, allow=["com.c.d"], serial="xyz")
        self.assertEqual((o.allow, o.serial, o.lang, o.allow_any), (["com.c.d", "com.a.b"], "xyz", "en", False))
        self.assertEqual(self.settle({"allow": "com.a.b,com.c.d"}).allow, ["com.a.b,com.c.d"])

    def test_a_mistake_in_the_config_is_not_ignored(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "config.json"
            with patch.dict(os.environ, {"APK_EXPLORER_CONFIG": str(path)}):
                self.assertEqual(m.read_config(), {})
                path.write_text('\ufeff{"allow": ["com.a.b"]}', encoding="utf-8")
                self.assertEqual(m.read_config(), {"allow": ["com.a.b"]})
                for bad in ("{", "[]", '{"alow": "com.a.b"}', '{"allow": [1]}', '{"allow_any": "no"}', '{"lang": "fr"}'):
                    path.write_text(bad, encoding="utf-8")
                    with self.subTest(bad), contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                        m.read_config()


class PackageTests(unittest.TestCase):
    def read(self, path):
        return json.loads((ROOT / path).read_text(encoding="utf-8"))

    def test_shared_files_are_the_same(self):
        for name in build_plugin.SHARED:
            self.assertEqual(build_plugin.text(build_plugin.HERE / name), build_plugin.text(build_plugin.SERVER / name),
                             "run: python pc/build_plugin.py")

    def test_the_tool_list_matches_the_app(self):
        source = (ROOT / "android/app/src/main/java/com/egodivergente/apkexplorer/AgentToolSpec.java").read_text(encoding="utf-8")
        spec = self.read("plugins/apk-explorer/server/spec.json")
        self.assertEqual([t["name"] for t in spec["tools"]], re.findall(r't\.put\(tool\("(\w+)"', source))
        block = source[source.index("INSTRUCTIONS ="):source.index("static JSONArray tools()")]
        self.assertEqual(spec["instructions"], "".join(json.loads(s) for s in re.findall(r'"(?:[^"\\]|\\.)*"', block)))

    def test_every_agent_gets_the_same_plugin(self):
        claude, portable = self.read("plugins/apk-explorer/.claude-plugin/plugin.json"), self.read("plugins/apk-explorer/plugin.json")
        for key in ("name", "version", "description"):
            self.assertEqual(claude[key], portable[key])
        for market in (".claude-plugin/marketplace.json", ".agents/plugins/marketplace.json"):
            entry = self.read(market)["plugins"][0]
            source = entry["source"] if isinstance(entry["source"], str) else entry["source"]["path"]
            self.assertEqual((entry["name"], (ROOT / source).resolve()), (claude["name"], PLUGIN.resolve()))
        for config in ("mcp.json", "mcp_config.json"):
            self.assertEqual(self.read("plugins/apk-explorer/" + config)["mcpServers"]["apk-explorer"]["command"], "./server/start")


if __name__ == "__main__":
    unittest.main()
