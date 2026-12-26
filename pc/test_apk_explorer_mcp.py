import argparse
import contextlib
import io
import sys
import unittest
from unittest.mock import patch

import apk_explorer_mcp as m

FAKE_SERVER = r'''
import json, sys
print("apk-explorer mcp 1.1.0 ready \u00b7 allowed: debuggable apps", file=sys.stderr)
for line in sys.stdin:
    msg = json.loads(line)
    if "id" not in msg:
        continue
    if msg["method"] == "initialize":
        result = {"protocolVersion": msg["params"]["protocolVersion"], "serverInfo": {"name": "apk-explorer", "version": "1.1.0"}, "capabilities": {"tools": {}}}
    elif msg["method"] == "tools/list":
        result = {"tools": [{"name": "list_apps"}, {"name": "explore"}]}
    else:
        apps = {"allowed": "debuggable apps", "apps": [{"package": "com.me.app", "allowed": True}]}
        result = {"content": [{"type": "text", "text": json.dumps(apps)}], "isError": False}
    print(json.dumps({"jsonrpc": "2.0", "id": msg["id"], "result": result}), flush=True)
'''


def options(**values):
    base = {"allow": None, "allow_any": False, "lang": None, "rish": False, "adb": None, "serial": None, "check": False}
    base.update(values)
    return argparse.Namespace(**base)


class LauncherTests(unittest.TestCase):
    def quiet(self):
        return contextlib.redirect_stderr(io.StringIO())

    def test_choose_device(self):
        with patch.dict("os.environ", {}, clear=False) as env:
            env.pop("ANDROID_SERIAL", None)
            self.assertEqual(m.choose(["one"]), "one")
            self.assertEqual(m.choose(["one", "two"], "two"), "two")
            with self.quiet(), self.assertRaises(SystemExit):
                m.choose(["one", "two"])
            with self.quiet(), self.assertRaises(SystemExit):
                m.choose([])
            with self.quiet(), self.assertRaises(SystemExit):
                m.choose(["one"], "three")
        with patch.dict("os.environ", {"ANDROID_SERIAL": "two"}):
            self.assertEqual(m.choose(["one", "two"]), "two")

    def test_server_args(self):
        self.assertEqual(m.server_args(options()), [])
        self.assertEqual(m.server_args(options(allow=["com.a.b, com.c.d", "com.a.b"], allow_any=True, lang="en")),
                         ["--allow", "com.a.b,com.c.d", "--allow-any", "--lang", "en"])
        with self.quiet(), self.assertRaises(SystemExit):
            m.server_args(options(allow=["com.a.b;reboot"]))

    def test_check_talks_mcp(self):
        result = m.check([sys.executable, "-c", FAKE_SERVER], timeout=30)
        self.assertEqual(result["protocol"], "2025-06-18")
        self.assertEqual(result["server"], "1.1.0")
        self.assertEqual(result["tools"], ["list_apps", "explore"])
        self.assertEqual(result["allowed"], "debuggable apps")
        self.assertEqual(result["apps"], ["com.me.app"])

    def test_check_reports_a_server_that_does_not_answer(self):
        with self.assertRaisesRegex(RuntimeError, "boom"):
            m.check([sys.executable, "-c", "import sys; print('boom', file=sys.stderr)"], timeout=30)

    def test_check_gives_up_on_a_server_that_hangs(self):
        with self.assertRaisesRegex(RuntimeError, "no respondió"):
            m.check([sys.executable, "-c", "import sys, time; sys.stdin.readline(); time.sleep(60)"], timeout=3)

    def test_helper_commands_never_read_the_agent_stdin(self):
        with patch.object(m.subprocess, "run") as run:
            run.return_value.stdout = "List of devices attached\nabc\tdevice\n"
            self.assertEqual(m.connected("adb"), ["abc"])
            self.assertIs(run.call_args.kwargs["stdin"], m.subprocess.DEVNULL)
            phone = m.Phone(options(rish="/data/data/com.termux/files/usr/bin/rish"))
            phone.run("pm path x")
            self.assertIs(run.call_args.kwargs["stdin"], m.subprocess.DEVNULL)
            self.assertEqual(run.call_args.args[0], ["/data/data/com.termux/files/usr/bin/rish", "-c", "pm path x"])

    def test_adb_phone_uses_shell_without_terminal(self):
        with patch.object(m, "find_adb", return_value="adb"), patch.object(m, "connected", return_value=["abc"]):
            phone = m.Phone(options())
        self.assertEqual(phone.argv("line"), ["adb", "-s", "abc", "shell", "-T", "line"])


if __name__ == "__main__":
    unittest.main()
