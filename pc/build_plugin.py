"""Copies into the plugin the launcher files it shares with this folder: a plugin is installed alone, without the repository.

  python pc/build_plugin.py            after changing apk_explorer_mcp.py or native_engine.py
  python pc/build_plugin.py --spec     also asks the server on the connected phone for its tools and instructions
"""
import argparse
import json
from pathlib import Path
import subprocess
import sys

HERE = Path(__file__).resolve().parent
SERVER = HERE.parent / "plugins/apk-explorer/server"
SHARED = ("apk_explorer_mcp.py", "native_engine.py")


def text(path):
    """Contents without the line endings, which Git may change on each system."""
    return Path(path).read_bytes().replace(b"\r\n", b"\n")


def ask_spec():
    p = subprocess.Popen([sys.executable, str(HERE / "apk_explorer_mcp.py")], stdin=subprocess.PIPE, stdout=subprocess.PIPE)

    def ask(number, method, params):
        p.stdin.write((json.dumps({"jsonrpc": "2.0", "id": number, "method": method, "params": params}) + "\n").encode())
        p.stdin.flush()
        return json.loads(p.stdout.readline())["result"]
    info = ask(1, "initialize", {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "build", "version": "1"}})
    spec = {"version": info["serverInfo"]["version"], "instructions": info["instructions"], "tools": ask(2, "tools/list", {})["tools"]}
    p.stdin.close()
    p.wait(timeout=40)
    return spec


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--spec", action="store_true", help="Update spec.json from the phone")
    options = p.parse_args()
    for name in SHARED:
        (SERVER / name).write_bytes(text(HERE / name))
    if options.spec:
        (SERVER / "spec.json").write_bytes((json.dumps(ask_spec(), ensure_ascii=False, indent=1) + "\n").encode("utf-8"))


if __name__ == "__main__":
    main()
