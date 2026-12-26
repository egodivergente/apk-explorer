"""Starts the APK Explorer MCP server for agents (Claude Code, Codex, Cursor or any MCP client).

The server runs on the phone, inside the installed APK Explorer app (1.1.0 or later): this script only finds the
phone and joins the agent's stdin and stdout to it. Standard library only. See MCP.md.

  python apk_explorer_mcp.py [--serial SERIAL] [--allow PACKAGE[,PACKAGE]]... [--allow-any] [--lang es|en]
  python apk_explorer_mcp.py --check        checks the phone and lists the tools, then exits
  python apk_explorer_mcp.py --rish         on the phone itself, from Termux with Shizuku's rish instead of ADB

Without --allow, agents can explore only debuggable apps (the ones being developed).
"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import threading

import native_engine


def fail(message):
    print("apk-explorer mcp: " + message, file=sys.stderr)
    raise SystemExit(2)


def find_adb(explicit=""):
    if explicit:
        return explicit
    found = os.environ.get("ADB") or shutil.which("adb")
    if found:
        return found
    name = "adb.exe" if os.name == "nt" else "adb"
    for root in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"),
                 Path(os.environ.get("LOCALAPPDATA", "")) / "Android/Sdk" if os.environ.get("LOCALAPPDATA") else None,
                 Path.home() / "Library/Android/sdk", Path.home() / "Android/Sdk"):
        if root and (Path(root) / "platform-tools" / name).exists():
            return str(Path(root) / "platform-tools" / name)
    fail("no se encuentra adb. Instala Android platform-tools o indica --adb RUTA.")


def connected(adb):
    out = subprocess.run([adb, "devices"], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30).stdout
    return [parts[0] for parts in (line.split() for line in out.splitlines()[1:]) if len(parts) >= 2 and parts[1] == "device"]


def choose(found, serial=""):
    serial = serial or os.environ.get("ANDROID_SERIAL", "")
    if serial:
        if serial not in found:
            fail(f"el móvil {serial} no está conectado o no ha autorizado la depuración. Conectados: {', '.join(found) or 'ninguno'}.")
        return serial
    if len(found) == 1:
        return found[0]
    if not found:
        fail("no hay ningún móvil conectado por ADB con la depuración autorizada.")
    fail("hay varios móviles conectados; elige uno con --serial: " + ", ".join(found) + ".")


def server_args(options):
    args = []
    packages = []
    for value in options.allow or []:
        for package in value.split(","):
            package = package.strip()
            if not package:
                continue
            if not native_engine.PACKAGE_NAME.fullmatch(package):
                fail("paquete no válido en --allow: " + package)
            packages.append(package)
    if packages:
        args += ["--allow", ",".join(dict.fromkeys(packages))]
    if options.allow_any:
        args.append("--allow-any")
    if options.lang:
        args += ["--lang", options.lang]
    return args


class Phone:
    """Runs command lines on the phone, through ADB from a computer or rish from Termux."""

    def __init__(self, options):
        if options.rish:
            self.prefix = [options.rish if isinstance(options.rish, str) else (shutil.which("rish") or "rish"), "-c"]
            self.label = "este móvil (rish)"
        else:
            adb = find_adb(options.adb)
            serial = choose(connected(adb), options.serial)
            self.prefix = [adb, "-s", serial, "shell", "-T"]
            self.label = serial

    def run(self, line, timeout=30):
        # Never the agent's stdin: these commands must not eat the first protocol messages.
        p = subprocess.run(self.prefix + [line], stdin=subprocess.DEVNULL, capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=timeout)
        return p.stdout

    def argv(self, line):
        return self.prefix + [line]


def check(argv, timeout=90):
    """Starts the server, asks what a client would ask first (and which apps are allowed), and closes it."""
    requests = [
        {"jsonrpc": "2.0", "id": 1, "method": "initialize",
         "params": {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "apk-explorer-check", "version": "1"}}},
        {"jsonrpc": "2.0", "method": "notifications/initialized"},
        {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
        {"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "list_apps", "arguments": {}}},
    ]
    p = subprocess.Popen(argv, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                         text=True, encoding="utf-8", errors="replace")
    replies, errors = {}, []
    reader = threading.Thread(target=lambda: errors.extend(p.stderr), daemon=True)
    reader.start()
    timer = threading.Timer(timeout, p.kill)
    timer.start()
    try:
        p.stdin.write("".join(json.dumps(r) + "\n" for r in requests))
        p.stdin.flush()
        # Keep our end open until the last answer: closing it tells the server the client is gone.
        for line in p.stdout:
            try:
                message = json.loads(line)
            except ValueError:
                continue
            if isinstance(message, dict) and "id" in message:
                replies[message["id"]] = message
            if len(replies) == 3:
                break
        p.stdin.close()
        p.wait(timeout=40)
    except (OSError, ValueError, subprocess.TimeoutExpired):
        p.kill()
        p.wait(timeout=10)
    finally:
        timer.cancel()
    reader.join(timeout=5)
    for stream in (p.stdin, p.stdout, p.stderr):
        try:
            stream.close()
        except (OSError, ValueError):
            pass
    if any(i not in replies or "result" not in replies[i] for i in (1, 2, 3)):
        detail = "".join(errors).strip() or f"salida {p.returncode}"
        raise RuntimeError("el servidor no respondió como se esperaba: " + detail[-600:])
    info = replies[1]["result"]
    apps = {}
    content = replies[3]["result"].get("content") or [{}]
    try:
        apps = json.loads(content[0].get("text", "{}"))
    except ValueError:
        pass
    return {"server": info.get("serverInfo", {}).get("version"), "protocol": info.get("protocolVersion"),
            "tools": [t["name"] for t in replies[2]["result"].get("tools", [])],
            "allowed": apps.get("allowed", ""), "apps": [a.get("package") for a in apps.get("apps", [])]}


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--serial", help="Móvil ADB (si hay varios); también ANDROID_SERIAL")
    p.add_argument("--adb", help="Ruta de adb si no está en el PATH")
    p.add_argument("--allow", action="append", metavar="PACKAGE", help="App no depurable que el agente puede explorar (repetible o con comas)")
    p.add_argument("--allow-any", action="store_true", help="Deja explorar cualquier app instalada")
    p.add_argument("--lang", choices=("es", "en"), help="Idioma de las respuestas (por defecto, el del móvil)")
    p.add_argument("--rish", nargs="?", const=True, default=False, metavar="RUTA", help="En el móvil, desde Termux, con rish de Shizuku")
    p.add_argument("--check", action="store_true", help="Comprueba el móvil y la app, lista las herramientas y sale")
    options = p.parse_args(argv)
    args = server_args(options)
    phone = Phone(options)
    try:
        app = native_engine.require(phone.run)
    except native_engine.NotInstalled as exc:
        fail(str(exc))
    line = native_engine.command(app["apk"], "Mcp", args)
    if options.check:
        try:
            result = check(phone.argv(line))
        except (RuntimeError, subprocess.TimeoutExpired) as exc:
            fail(str(exc))
        print(f"Móvil: {phone.label} · APK Explorer {app['version_name']} · protocolo MCP {result['protocol']}")
        print(f"Puede explorar: {result['allowed']}")
        print("Apps permitidas ahora: " + (", ".join(result["apps"]) or "ninguna (instala una compilación depurable o añade --allow PAQUETE)"))
        print(f"{len(result['tools'])} herramientas: " + ", ".join(result["tools"]))
        return 0
    # The agent talks straight to the phone: stdin, stdout and stderr are inherited, nothing is buffered here.
    return subprocess.call(phone.argv(line))


if __name__ == "__main__":
    raise SystemExit(main())
