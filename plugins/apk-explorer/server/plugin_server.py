"""MCP server of the APK Explorer plugin: starts with the agent, looks for the phone only when a tool is used.

A plugin starts its server in every agent session, most of them with no phone at hand. This relay answers the opening
handshake and the tool list from `spec.json`, and on the first tool call starts `apk_explorer_mcp.py`, which joins it to
the server on the phone. If there is no phone, the call returns why, and the next one tries again: nothing to restart.
Standard library only. The arguments are those of `apk_explorer_mcp.py`; empty values are ignored.
"""
import collections
import json
import os
from pathlib import Path
import queue
import signal
import subprocess
import sys
import threading
import time

HERE = Path(__file__).resolve().parent
VERSIONS = ("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
#: rish waits up to 60 s for the person to accept Shizuku's question the first time.
CONNECT_TIMEOUT = 100
#: The phone server takes up to 35 s to close a running session and send its last answers.
CLOSE_TIMEOUT = 40
OWN_ID = "apk-explorer-plugin-"


def clean(argv):
    """Drops options without a value: an agent's plugin settings arrive as empty text when they are not filled in."""
    out, i = [], 0
    while i < len(argv):
        if argv[i] in ("--allow", "--serial", "--adb", "--lang") and i + 1 < len(argv):
            if argv[i + 1].strip():
                out += [argv[i], argv[i + 1].strip()]
            i += 2
        else:
            if argv[i].strip():
                out.append(argv[i])
            i += 1
    return out


class Phone:
    """One connection to the server on the phone. `on_line` gets what it says; `on_end`, that it is gone."""

    def __init__(self, command, on_line, on_end, closing):
        self.own, self.ended, self.closing = {}, False, closing
        self.pending, self.pending_lock = {}, threading.Lock()
        self.answered = threading.Condition()
        self.errors = collections.deque(maxlen=20)
        self.on_line, self.on_end = on_line, on_end
        flags = {"creationflags": subprocess.CREATE_NO_WINDOW} if os.name == "nt" else {"start_new_session": True}
        self.process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                        env=dict(os.environ, PYTHONIOENCODING="utf-8"), **flags)
        self.stderr = threading.Thread(target=self.read_errors, daemon=True)
        self.reader = threading.Thread(target=self.read, daemon=True)
        self.stderr.start()
        self.reader.start()

    def alive(self):
        return not self.ended and self.process.poll() is None

    def expect(self, id_):
        with self.pending_lock:
            self.pending[json.dumps(id_)] = id_

    def settle(self, id_):
        """True for the first one that takes this call: only that one may answer it."""
        with self.pending_lock:
            return self.pending.pop(json.dumps(id_), self) is not self

    def waiting(self):
        with self.pending_lock:
            return list(self.pending.values())

    def write(self, message):
        self.process.stdin.write((json.dumps(message) + "\n").encode())
        self.process.stdin.flush()

    def ask(self, number, method, params, timeout):
        """Sends a request of this relay's own and returns its result, or None if the phone does not answer."""
        id_ = OWN_ID + str(number)
        try:
            self.write({"jsonrpc": "2.0", "id": id_, "method": method, "params": params})
        except OSError:
            pass  # it has already left: `ended` says so below, once its errors have been read
        until = time.monotonic() + timeout
        with self.answered:
            while not (id_ in self.own or self.ended or self.closing.is_set() or time.monotonic() > until):
                self.answered.wait(0.5)
        return (self.own.get(id_) or {}).get("result")

    def read(self):
        for line in self.process.stdout:
            try:
                message = json.loads(line)
            except ValueError:
                continue
            if not isinstance(message, dict):
                continue
            if str(message.get("id", "")).startswith(OWN_ID):
                with self.answered:
                    self.own[message["id"]] = message
                    self.answered.notify_all()
            else:
                self.on_line(self, message)
        self.process.wait()
        self.stderr.join(timeout=5)
        with self.answered:
            self.ended = True
            self.answered.notify_all()
        self.on_end(self)

    def read_errors(self):
        for raw in self.process.stderr:
            line = raw.decode("utf-8", "replace")
            self.errors.append(line.strip())
            sys.stderr.write(line)
            sys.stderr.flush()

    def reason(self):
        text = " ".join(line.replace("apk-explorer mcp: ", "", 1) for line in self.errors if line)
        return text[-600:] or "the phone did not answer"

    def close(self, timeout=CLOSE_TIMEOUT):
        try:
            self.process.stdin.close()
        except OSError:
            pass
        try:
            self.process.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            self.kill_tree()
        self.reader.join(timeout=5)

    def kill(self):
        """Leaves nothing behind when the phone does not answer: neither the launcher nor its adb."""
        self.close(timeout=2)

    def kill_tree(self):
        if os.name == "nt":
            subprocess.run(["taskkill", "/F", "/T", "/PID", str(self.process.pid)], stdin=subprocess.DEVNULL,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)
        else:
            try:
                os.killpg(self.process.pid, signal.SIGKILL)
            except OSError:
                pass
        self.process.kill()


class Relay:
    def __init__(self, command, spec, out, connect_timeout=CONNECT_TIMEOUT):
        self.command, self.spec, self.out, self.connect_timeout = command, spec, out, connect_timeout
        self.lock = threading.Lock()
        self.closing = threading.Event()
        self.phone = None
        self.client = {"protocolVersion": VERSIONS[0], "capabilities": {}, "clientInfo": {"name": "agent", "version": "0"}}
        self.calls = queue.Queue()

    def send(self, message):
        with self.lock:
            self.out.write((json.dumps(message, ensure_ascii=False) + "\n").encode("utf-8"))
            self.out.flush()

    def result(self, id_, result):
        self.send({"jsonrpc": "2.0", "id": id_, "result": result})

    def failure(self, id_, text):
        self.result(id_, {"content": [{"type": "text", "text": text}], "isError": True})

    def serve(self, lines):
        """Reads the agent until it closes its end. Only tool calls wait for the phone; the rest is answered here."""
        worker = threading.Thread(target=self.work, daemon=True)
        worker.start()
        for line in lines:
            if line.strip():
                self.handle(line)
        self.closing.set()
        self.calls.put(None)
        worker.join()

    def handle(self, line):
        try:
            message = json.loads(line)
        except ValueError:
            self.send({"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "Parse error"}})
            return
        if not isinstance(message, dict):
            self.send({"jsonrpc": "2.0", "id": None, "error": {"code": -32600, "message": "Invalid Request"}})
            return
        method, id_ = message.get("method"), message.get("id")
        if not method or id_ is None:
            return  # notifications and answers: the phone server acts on none of them
        if method == "initialize":
            params = message.get("params") or {}
            self.client = params
            asked = params.get("protocolVersion")
            self.result(id_, {"protocolVersion": asked if asked in VERSIONS else VERSIONS[0],
                              "capabilities": {"tools": {"listChanged": True}},
                              "serverInfo": {"name": "apk-explorer", "title": "APK Explorer", "version": self.spec["version"]},
                              "instructions": self.spec["instructions"]})
        elif method == "ping":
            self.result(id_, {})
        elif method == "tools/list":
            self.result(id_, {"tools": self.spec["tools"]})
        elif method == "tools/call":
            self.calls.put(message)
        else:
            self.send({"jsonrpc": "2.0", "id": id_, "error": {"code": -32601, "message": "Method not found: " + str(method)}})

    def work(self):
        while True:
            message = self.calls.get()
            if message is None:
                break
            if self.closing.is_set():
                continue  # the agent has gone: do not start on the phone what nobody will see
            try:
                self.call(message)
            except Exception as exc:  # this thread answers every call: it cannot end because of one
                self.failure(message["id"], f"The plugin failed: {type(exc).__name__}: {exc}")
        if self.phone:
            self.phone.close()

    def call(self, message):
        reason = self.connect()
        if reason:
            self.failure(message["id"], "The phone is not reachable, nothing was done: " + reason + "\nTell the person what is "
                         "missing. Once it is fixed, call the tool again: there is no need to restart anything.")
            return
        phone = self.phone
        phone.expect(message["id"])
        try:
            phone.write(message)
        except OSError:
            pass  # `lost` answers it once everything the phone said has been read
        if phone.ended:  # it left before the call was noted, so `lost` may have missed it
            self.lost(phone)

    def connect(self):
        """Leaves self.phone ready, or returns why it could not."""
        if self.phone and self.phone.alive():
            return None
        if self.phone:
            self.phone.kill()
            self.lost(self.phone)
            self.phone = None
        try:
            phone = Phone(self.command, self.from_phone, self.lost, self.closing)
        except OSError as exc:
            return str(exc)
        try:
            if phone.ask(1, "initialize", self.client, self.connect_timeout) is None:
                raise OSError("no answer")
            phone.write({"jsonrpc": "2.0", "method": "notifications/initialized"})
            tools = (phone.ask(2, "tools/list", {}, 30) or {}).get("tools")
        except OSError:
            phone.kill()
            return phone.reason()
        self.phone = phone
        if tools and tools != self.spec["tools"]:  # another version of the app: its own list is the good one
            self.spec = dict(self.spec, tools=tools)
            self.send({"jsonrpc": "2.0", "method": "notifications/tools/list_changed"})
        return None

    def from_phone(self, phone, message):
        # An answer goes out once: not if its call was already given up for lost.
        if "id" not in message or phone.settle(message["id"]):
            self.send(message)

    def lost(self, phone):
        """The connection ended: whoever was waiting on it gets an answer instead of silence."""
        for id_ in phone.waiting():
            if phone.settle(id_):
                self.failure(id_, "The connection to the phone was lost: " + phone.reason() + "\nCall list_sessions to see what was kept.")


def main():
    spec = json.loads((HERE / "spec.json").read_text(encoding="utf-8"))
    relay = Relay([sys.executable, str(HERE / "apk_explorer_mcp.py")] + clean(sys.argv[1:]), spec, sys.stdout.buffer)
    try:
        relay.serve(sys.stdin.buffer)
    except (KeyboardInterrupt, BrokenPipeError):
        pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
