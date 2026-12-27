import argparse
import contextlib
import io
import json
import os
import shlex
import shutil
import subprocess
import sys
import tempfile
import time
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


TTY_SERVER = r'''
import json, sys
print("apk-explorer mcp ready", file=sys.stderr, flush=True)
for line in sys.stdin:
    msg = json.loads(line)
    data = "x" * 200000 if msg["id"] == 2 else ""
    print(json.dumps({"jsonrpc": "2.0", "id": msg["id"], "result": {"data": data}}), flush=True)
print("bye", flush=True)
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
        rish = m.Phone(options(rish="/data/data/com.termux/files/usr/bin/rish"))
        self.assertEqual(rish.argv("pm path x"), ["/data/data/com.termux/files/usr/bin/rish", "-c", "pm path x"])
        self.assertTrue(rish.tty)

    def test_tty_line_makes_the_terminal_raw_before_anything_else(self):
        line = m.tty_line("CLASSPATH=/a.apk app_process / X", feed=True, watch=4321)
        self.assertTrue(line.startswith("stty raw -echo 2>/dev/null && echo " + m.TTY_READY + " && { exec 3<&0; "))
        self.assertIn('[ "$l" = ' + m.TTY_EOF + " ] && break", line)
        self.assertIn("<&3 | { CLASSPATH=/a.apk app_process / X; } 2>/dev/null & P=$!", line)
        self.assertIn("[ -d /proc/4321 ] || { k $$; break; }", line)
        self.assertTrue(line.endswith("wait $P; }"))
        self.assertEqual(m.tty_line("pm path x"), "stty raw -echo 2>/dev/null && echo " + m.TTY_READY + " && { pm path x; } 2>/dev/null")

    def test_adb_phone_uses_shell_without_terminal(self):
        with patch.object(m, "find_adb", return_value="adb"), patch.object(m, "connected", return_value=["abc"]):
            phone = m.Phone(options())
        self.assertEqual(phone.argv("line"), ["adb", "-s", "abc", "shell", "-T", "line"])


@unittest.skipIf(os.name == "nt", "rish runs in Termux: pseudo-terminals need Linux or macOS")
class TtyTests(unittest.TestCase):
    def session(self, data):
        line = shlex.quote(sys.executable) + " -c " + shlex.quote(TTY_SERVER)
        r, w = os.pipe()
        os.write(w, data)
        os.close(w)
        out, err = io.BytesIO(), io.BytesIO()
        try:
            code = m.tty_session(["sh", "-c", m.tty_line(line, feed=True)], out, err, stdin_fd=r, timeout=60)
        finally:
            os.close(r)
        return code, out.getvalue(), err.getvalue()

    def test_server_through_a_terminal_keeps_order_and_ends_with_its_input(self):
        requests = b"".join(json.dumps({"jsonrpc": "2.0", "id": i, "method": "x"}).encode() + b"\n" for i in (1, 2, 3))
        code, out, err = self.session(requests)
        replies = [json.loads(line) for line in out.splitlines()]
        self.assertEqual([r["id"] for r in replies], [1, 2, 3])
        self.assertEqual(len(replies[1]["result"]["data"]), 200000)
        self.assertNotIn(b"\r", out)
        self.assertNotIn(b"ready", out + err)
        self.assertIn(b"bye", err)
        self.assertEqual(code, 0)

    def test_input_without_a_final_newline_still_ends(self):
        code, out, _ = self.session(b'{"jsonrpc": "2.0", "id": 7, "method": "x"}')
        self.assertEqual([json.loads(line)["id"] for line in out.splitlines()], [7])
        self.assertEqual(code, 0)

    @unittest.skipUnless(shutil.which("pgrep"), "needs pgrep, as on Android")
    def test_server_stops_when_the_launcher_is_killed(self):
        with tempfile.TemporaryDirectory() as folder:
            pid_file = os.path.join(folder, "server.pid")
            server = shlex.quote(sys.executable) + " -c " + shlex.quote(
                "import os, sys, time; open(sys.argv[1], 'w').write(str(os.getpid())); sys.stdin.readline(); time.sleep(120)"
            ) + " " + shlex.quote(pid_file)
            launcher = ("import io, os, sys; sys.path.insert(0, sys.argv[1]); import apk_explorer_mcp as m; "
                        "m.tty_session(['sh', '-c', m.tty_line(sys.argv[2], feed=True, watch=os.getpid())], "
                        "io.BytesIO(), io.BytesIO(), stdin_fd=0)")
            here = os.path.dirname(os.path.abspath(m.__file__))
            p = subprocess.Popen([sys.executable, "-c", launcher, here, server], stdin=subprocess.PIPE)
            def read_pid():
                if not os.path.exists(pid_file):
                    return ""
                with open(pid_file) as f:
                    return f.read()
            for _ in range(100):
                if read_pid():
                    break
                time.sleep(0.1)
            server_pid = int(read_pid())
            p.kill()
            p.wait()
            p.stdin.close()
            for _ in range(100):
                if not os.path.exists(f"/proc/{server_pid}"):
                    break
                time.sleep(0.1)
            alive = os.path.exists(f"/proc/{server_pid}")
            if alive:
                os.kill(server_pid, 9)
            self.assertFalse(alive, "the server outlived the launcher")

    def test_run_returns_the_output_of_one_command(self):
        phone = m.Phone(options(rish="sh"))
        self.assertEqual(phone.run("printf 'package:/x/base.apk\\n'; echo oops >&2"), "package:/x/base.apk\n")
        phone.ready()

    def test_ready_explains_a_blocked_rish(self):
        phone = m.Phone(options(rish="sh"))
        phone.prefix = ["sh", "-c", "echo 'Request timeout. The connection to Shizuku may be blocked'", "rish"]
        with contextlib.redirect_stderr(io.StringIO()) as err, self.assertRaises(SystemExit):
            phone.ready()
        self.assertIn("rish no responde: Request timeout", err.getvalue())
        self.assertIn("permiso en Shizuku", err.getvalue())
        with contextlib.redirect_stderr(io.StringIO()) as err, self.assertRaises(SystemExit):
            m.Phone(options(rish="/no/such/rish")).ready()
        self.assertIn("no se puede ejecutar rish", err.getvalue())


if __name__ == "__main__":
    unittest.main()
