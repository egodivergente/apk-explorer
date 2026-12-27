"""Starts the APK Explorer MCP server for agents (Claude Code, Codex, Cursor or any MCP client).

The server runs on the phone, inside the installed APK Explorer app (1.1.0 or later): this script only finds the
phone and joins the agent's stdin and stdout to it. Standard library only. See MCP.md.

  python apk_explorer_mcp.py [--serial SERIAL] [--allow PACKAGE[,PACKAGE]]... [--allow-any] [--lang es|en]
  python apk_explorer_mcp.py --check        checks the phone and lists the tools, then exits
  python apk_explorer_mcp.py --rish         on the phone itself, from Termux with Shizuku's rish instead of ADB

Without --allow, agents can explore only debuggable apps (the ones being developed).

In Termux, rish is used without asking for it when it is there and no ADB phone was chosen. The same options can be kept
in ~/.config/apk-explorer/config.json (or the file in APK_EXPLORER_CONFIG); the command line wins over it.
"""
import argparse
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import threading
import time

import native_engine


def fail(message):
    print("apk-explorer mcp: " + message, file=sys.stderr)
    raise SystemExit(2)


TERMUX = "/data/data/com.termux/files/usr"
CONFIG_KEYS = {"allow": (str, list), "allow_any": (bool,), "serial": (str,), "adb": (str,), "rish": (bool, str), "lang": (str,)}


def in_termux():
    return "TERMUX_VERSION" in os.environ or os.environ.get("PREFIX", "").startswith(TERMUX)


def find_rish():
    found = shutil.which("rish")
    if found:
        return found
    # An agent in a proot may have another PATH.
    return TERMUX + "/bin/rish" if os.access(TERMUX + "/bin/rish", os.X_OK) else None


def config_path():
    return Path(os.environ.get("APK_EXPLORER_CONFIG") or Path.home() / ".config/apk-explorer/config.json")


def read_config():
    """What the person set for every agent on this computer. A mistake stops the start: it must not go unnoticed."""
    path = config_path()
    try:
        values = json.loads(path.read_text(encoding="utf-8-sig"))
    except FileNotFoundError:
        return {}
    except (OSError, ValueError) as exc:
        fail(f"no se puede leer {path}: {exc}")
    if not isinstance(values, dict):
        fail(f"{path} tiene que ser un objeto JSON, por ejemplo {{\"allow\": [\"com.miempresa.app\"]}}.")
    for key, value in values.items():
        if key not in CONFIG_KEYS:
            fail(f"opción desconocida en {path}: {key}. Valen: {', '.join(CONFIG_KEYS)}.")
        if not isinstance(value, CONFIG_KEYS[key]) or isinstance(value, list) and not all(isinstance(v, str) for v in value):
            fail(f"valor no válido en {path} para {key}.")
    if values.get("lang") not in (None, "es", "en"):
        fail(f"en {path}, lang solo puede ser es o en.")
    return values


def settle(options, config):
    """Completes the command line with the config file and picks rish or ADB when nobody said which."""
    if config.get("allow"):
        allow = config["allow"]
        options.allow = (options.allow or []) + ([allow] if isinstance(allow, str) else allow)
    options.allow_any = options.allow_any or config.get("allow_any", False)
    options.lang = options.lang or config.get("lang")
    if options.rish:
        return options
    by_adb = options.serial or options.adb or os.environ.get("ANDROID_SERIAL")
    options.adb = options.adb or config.get("adb")
    if not by_adb and config.get("rish"):
        options.rish = config["rish"]
    elif config.get("serial"):
        options.serial = options.serial or os.environ.get("ANDROID_SERIAL") or config["serial"]
    elif "rish" not in config and not by_adb and not options.adb and in_termux():
        options.rish = find_rish() or False
    return options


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
    if in_termux():
        fail("en Termux hace falta rish. Expórtalo desde Shizuku (apartado de apps de terminal), cópialo a $PREFIX/bin "
             "y pon com.termux en PKG. Pasos: https://github.com/egodivergente/apk-explorer/blob/main/MCP.md")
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
    fail("hay varios móviles conectados: " + ", ".join(found) + f". Elige uno con --serial o con \"serial\" en {config_path()}.")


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


TTY_READY = "apk-explorer-tty-ready"
#: A line no JSON-RPC client sends: the launcher writes it when the agent closes its input.
TTY_EOF = "apk-explorer-tty-eof"


def tty_line(line, feed=False, watch=None):
    """What rish runs on the phone: a raw terminal (no echo, no line editing, no CR added), a mark once it is raw, and
    the command with its stderr apart.

    With `feed`, the command reads its input line by line until TTY_EOF. With `watch` (the launcher's PID), it is
    stopped if that process disappears: rish leaves it running on the phone when its own process is killed."""
    start = f"stty raw -echo 2>/dev/null && echo {TTY_READY} && "
    if not feed:
        return start + f"{{ {line}; }} 2>/dev/null"
    loop = f'while IFS= read -r l; do [ "$l" = {TTY_EOF} ] && break; printf "%s\\n" "$l"; done'
    body = f"exec 3<&0; {loop} <&3 | {{ {line}; }} 2>/dev/null & P=$!; "
    if watch:
        body += ("k() { for c in $(pgrep -P $1); do k $c; kill $c 2>/dev/null; done; }; "
                 f"while kill -0 $P 2>/dev/null; do [ -d /proc/{int(watch)} ] || {{ k $$; break; }}; sleep 1; done; ")
    return start + f"{{ {body}wait $P; }}"


def tty_session(argv, out, err, stdin_fd=None, protocol=True, timeout=None):
    """Runs rish under a pseudo-terminal and returns its exit code.

    Without a terminal, rish (seen with Shizuku 13.6 on Android 17) hands part of the phone's stdout to its own stderr
    and can reorder long lines; through a terminal everything arrives as one ordered stream. Lines before the ready mark
    go to `err`; after it, with `protocol`, JSON objects go to `out` and anything else to `err`. Input from `stdin_fd`
    is passed on only after the mark, and its end becomes TTY_EOF."""
    import pty
    import select
    import tty
    master, slave = pty.openpty()
    tty.setraw(slave)
    try:
        p = subprocess.Popen(argv, stdin=slave, stdout=slave, stderr=slave, close_fds=True, start_new_session=True)
    except OSError:
        os.close(master)
        raise
    finally:
        os.close(slave)
    os.set_blocking(master, False)
    ready, ended, pending, partial, newline = False, stdin_fd is None, b"", b"", True
    deadline = None if timeout is None else time.monotonic() + timeout
    try:
        while True:
            if deadline is not None and time.monotonic() > deadline:
                raise subprocess.TimeoutExpired(argv, timeout)
            sources = [master] + ([stdin_fd] if ready and not ended and not pending else [])
            readable, writable, _ = select.select(sources, [master] if ready and pending else [], [], 0.5)
            if stdin_fd is not None and stdin_fd in readable:
                chunk = os.read(stdin_fd, 65536)
                if chunk:
                    pending, newline = pending + chunk, chunk.endswith(b"\n")
                else:
                    ended = True
                    pending += (b"" if newline else b"\n") + TTY_EOF.encode() + b"\n"
            if master in writable:
                try:
                    pending = pending[os.write(master, pending):]
                except BlockingIOError:
                    pass
            if master in readable:
                try:
                    data = os.read(master, 65536)
                except BlockingIOError:
                    continue
                except OSError:  # EIO: rish has ended and everything it wrote has been read
                    break
                if not data:
                    break
                *lines, partial = (partial + data).split(b"\n")
                for line in lines:
                    line += b"\n"
                    if not ready:
                        if line.strip() == TTY_READY.encode():
                            ready = True
                        else:
                            err.write(line)
                    elif not protocol or line.lstrip().startswith(b"{"):
                        out.write(line)
                    else:
                        err.write(line)
                out.flush()
                err.flush()
            elif not readable and p.poll() is not None:
                break
        if partial:
            (out if ready and not protocol else err).write(partial)
    except (BrokenPipeError, KeyboardInterrupt):
        p.kill()
    finally:
        os.close(master)
        try:
            p.wait(timeout=10)
        except subprocess.TimeoutExpired:
            p.kill()
    return p.wait()


class Phone:
    """Runs command lines on the phone, through ADB from a computer or rish from Termux."""

    def __init__(self, options):
        if options.rish:
            self.prefix = [options.rish if isinstance(options.rish, str) else (find_rish() or "rish"), "-c"]
            self.label = "este móvil (rish)"
            self.tty = True
        else:
            adb = find_adb(options.adb)
            serial = choose(connected(adb), options.serial)
            self.prefix = [adb, "-s", serial, "shell", "-T"]
            self.label = serial
            self.tty = False

    def run(self, line, timeout=30):
        if self.tty:
            return self.run_tty(line, timeout)[0]
        # Never the agent's stdin: these commands must not eat the first protocol messages.
        p = subprocess.run(self.prefix + [line], stdin=subprocess.DEVNULL, capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=timeout)
        return p.stdout

    def run_tty(self, line, timeout=30):
        """stdout and stderr of one command through rish in a terminal."""
        out, err = io.BytesIO(), io.BytesIO()
        tty_session(self.prefix + [tty_line(line)], out, err, protocol=False, timeout=timeout)
        return out.getvalue().decode("utf-8", "replace"), err.getvalue().decode("utf-8", "replace")

    def ready(self):
        """With rish, checks that Shizuku answers before anything else, so a blocked rish is not read as a missing app."""
        if not self.tty:
            return
        try:
            out, err = self.run_tty("echo apk-explorer-ok", timeout=60)
        except OSError as exc:
            fail(f"no se puede ejecutar rish ({exc}). Expórtalo desde Shizuku (apartado de apps de terminal) "
                 "o indica --rish RUTA.")
        except subprocess.TimeoutExpired:
            out, err = "", "sin respuesta en 60 s"
        if "apk-explorer-ok" not in out:
            fail("rish no responde: " + ((err or out).strip()[-300:] or "sin salida") + ". Comprueba que Shizuku "
                 "está iniciado y que Termux tiene permiso en Shizuku (la primera vez lo pide en pantalla).")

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
    options = settle(p.parse_args(argv), read_config())
    args = server_args(options)
    phone = Phone(options)
    phone.ready()
    try:
        app = native_engine.require(phone.run)
    except native_engine.NotInstalled as exc:
        fail(str(exc))
    line = native_engine.command(app["apk"], "Mcp", args)
    if options.check:
        server = phone.argv(line)
        if phone.tty:
            # The check talks to this same launcher without --check, which is what puts rish in a terminal.
            server = [sys.executable, os.path.abspath(__file__)] + [a for a in (sys.argv[1:] if argv is None else argv)
                                                                   if a != "--check"]
        try:
            result = check(server)
        except (RuntimeError, subprocess.TimeoutExpired) as exc:
            fail(str(exc))
        print(f"Móvil: {phone.label} · APK Explorer {app['version_name']} · protocolo MCP {result['protocol']}")
        print(f"Puede explorar: {result['allowed']}")
        print("Apps permitidas ahora: " + (", ".join(result["apps"]) or "ninguna (instala una compilación depurable o añade --allow PAQUETE)"))
        print(f"{len(result['tools'])} herramientas: " + ", ".join(result["tools"]))
        return 0
    if phone.tty:
        return tty_session(phone.argv(tty_line(line, feed=True, watch=os.getpid())), sys.stdout.buffer, sys.stderr.buffer,
                           stdin_fd=sys.stdin.fileno())
    # The agent talks straight to the phone: stdin, stdout and stderr are inherited, nothing is buffered here.
    return subprocess.call(phone.argv(line))


if __name__ == "__main__":
    raise SystemExit(main())
