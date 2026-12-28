"""The APK Explorer engine, run from the computer through the app installed on the phone.

Same code as the app: virtual display, the same safety rules and the same masking. Nothing is pushed or
installed: `adb shell` starts the engine from the installed APK with `app_process`, as the app does through
Shizuku. Needs APK Explorer 1.1.0 or later on the phone; older versions keep their sessions in the app's folder.
"""
import json
from pathlib import Path
import re
import shlex
import subprocess
import uuid
import zipfile

PACKAGE = "com.egodivergente.apkexplorer"
MIN_VERSION_CODE = 11
#: The app's minSdk: Android 14.
MIN_SDK = 34
#: The engine ends on its own after 8 minutes without a new screen; this leaves time to write and send the archive.
SESSION_TIMEOUT = 10 * 60
#: A Java int: the engine keeps as many captures as asked, with no ceiling of its own.
MAX_INT = 2 ** 31 - 1
MAX_ROUTE_STEPS = 3000
AUDIT_FILES = ("issues.json", "performance.json", "navigation.json", "errors.json", "accessibility.json", "environment.json")
REPORTS = ("agent.json", "route.json", "interactions.json", *AUDIT_FILES, "AUDIT.md", "REPORT.md", "index.html", "exploration.json")
ENTRY = re.compile(r"screens/[a-z0-9-]{1,60}/[0-9]{3,6}-[a-z0-9-]{1,80}\.(png|xml|mp4)|screen-[0-9]{4,6}\.(png|xml|mp4)")
PACKAGE_NAME = re.compile(r"[A-Za-z]\w*(\.[A-Za-z]\w*)+")
APK_PATH = re.compile(r"/[\w./~=+-]+\.apk")
MAX_ENTRY_BYTES = 48 * 1024 * 1024
MAX_ARCHIVE_BYTES = 2000 * 1024 * 1024


def max_captures(value):
    """The maximum of an automatic run: any whole number from 1 up. Nothing is trimmed in silence."""
    if isinstance(value, bool) or not isinstance(value, int) or not 1 <= value <= MAX_INT:
        raise ValueError("The maximum of captures must be a whole number, 1 or more")
    return value


class NotInstalled(RuntimeError):
    pass


def installed(shell):
    """Where the app is and which version, or None. `shell(line)` runs one command line on the phone and returns stdout."""
    paths = [line[8:].strip() for line in shell("pm path " + PACKAGE).splitlines() if line.startswith("package:")]
    if not paths:
        return None
    apk = next((p for p in paths if p.endswith("/base.apk")), paths[0])
    if not APK_PATH.fullmatch(apk):
        return None
    dump = shell("dumpsys package " + PACKAGE)
    code = re.search(r"versionCode=(\d+)", dump)
    name = re.search(r"versionName=(\S+)", dump)
    return {"apk": apk, "version_code": int(code[1]) if code else 0, "version_name": name[1] if name else ""}


def require(shell):
    """The installed app when it can run the engine for the computer; otherwise a reason a person can act on."""
    app = installed(shell)
    if app is None:
        sdk = re.fullmatch(r"\s*(\d+)\s*", shell("getprop ro.build.version.sdk") or "")
        if sdk and int(sdk[1]) < MIN_SDK:
            release = (shell("getprop ro.build.version.release") or "").strip() or "?"
            raise NotInstalled(f"Este móvil tiene Android {release} (API {sdk[1]}) y APK Explorer necesita Android 14 "
                               "o posterior: no se puede instalar en él.")
        raise NotInstalled("APK Explorer no está instalada en el móvil. Instálala desde "
                           "https://github.com/egodivergente/apk-explorer/releases (1.1.0 o posterior).")
    if app["version_code"] < MIN_VERSION_CODE:
        raise NotInstalled(f"APK Explorer {app['version_name'] or app['version_code']} es anterior a 1.1.0: actualízala "
                           "desde https://github.com/egodivergente/apk-explorer/releases.")
    return app


def command(apk, main, args=()):
    """Shell line that starts `main` (Engine or Mcp) from the installed APK."""
    if not APK_PATH.fullmatch(apk) or main not in ("Engine", "Mcp"):
        raise ValueError("Invalid engine command")
    return " ".join(["CLASSPATH=" + shlex.quote(apk), "app_process", "/", PACKAGE + "." + main]
                    + [shlex.quote(str(a)) for a in args])


def extract(archive, folder):
    """Unpacks only what the engine writes (reports and captures), never outside `folder`. Returns the names written."""
    folder = Path(folder)
    written, total = [], 0
    with zipfile.ZipFile(archive) as z:
        for info in z.infolist():
            name = info.filename
            if info.is_dir() or not (name in REPORTS or ENTRY.fullmatch(name)) or ".." in name:
                continue
            total += info.file_size
            if info.file_size > MAX_ENTRY_BYTES or total > MAX_ARCHIVE_BYTES:
                raise ValueError("The archive is larger than expected: " + name)
            target = folder / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(z.read(info))
            written.append(name)
    return written


def bundle(folder):
    """Manifest for an agent from a native session folder: what was captured, where, and what was left."""
    folder = Path(folder).resolve(strict=True)
    report = json.loads((folder / "agent.json").read_text(encoding="utf-8"))
    screens = []
    for state in report.get("states") or []:
        image, xml = state.get("image", ""), state.get("xml", "")
        if not ENTRY.fullmatch(image) or not (folder / image).is_file():
            continue
        screen = {"number": len(screens) + 1, "title": state.get("title", ""), "image": str(folder / image),
                  "ui_tree": str(folder / xml) if ENTRY.fullmatch(xml) and (folder / xml).is_file() else None}
        for key in ("section", "screen_id", "route", "depth", "route_step", "capture_mode", "kind", "duration_ms"):
            if key in state:
                screen[key] = state[key]
        video = state.get("video", "")
        if ENTRY.fullmatch(video) and (folder / video).is_file():
            screen["video"] = str(folder / video)
        screens.append(screen)
    manifest = {
        "schema_version": 1, "engine": "native", "status": report.get("status"), "package": report.get("package"),
        "mode": report.get("mode"), "app_version": report.get("app_version"), "output": str(folder),
        "gallery": str(folder / "index.html"), "report": str(folder / "agent.json"),
        "audit_guide": str(folder / "AUDIT.md"), "manifest": str(folder / "manifest.json"), "screens": screens,
        "coverage": {"complete": False, "captures": len(screens), "actions": report.get("actions"),
                     "pending_actions": report.get("pending_actions"), "stop_reason": report.get("stop_reason")},
        "next_step": "Read AUDIT.md, then open the screenshots. Text fields, passwords and windows of other apps are "
                     "painted black. Screenshots are visual evidence; labels are not visual validation.",
    }
    for key in ("error", "terminal_reason", "environment"):
        if key in report:
            manifest[key] = report[key]
    (folder / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    return manifest


def detect(device):
    """The installed app if it can run the engine (1.1.0 or later), else None. Never raises: the caller falls back."""
    try:
        app = installed(lambda line: device.shell(*shlex.split(line)) or "")
    except (RuntimeError, OSError, ValueError, subprocess.TimeoutExpired):
        return None
    return app if app and app["version_code"] >= MIN_VERSION_CODE else None


def explore(device, app, package, max_screens, output, log=print):
    """Runs one session on the phone and leaves its evidence in `output`. `device` is an explorer.Android."""
    if not PACKAGE_NAME.fullmatch(package or ""):
        raise ValueError("Invalid package")
    remote = "/data/local/tmp/apk-explorer-pc-" + uuid.uuid4().hex + ".zip"
    output = Path(output)
    output.mkdir(parents=True)
    line = command(app["apk"], "Engine", [package, max_captures(max_screens), remote])
    try:
        log(f"Motor de APK Explorer {app['version_name']} en una pantalla virtual: {package}")
        try:
            device.call("shell", line, timeout=SESSION_TIMEOUT + 60 * max_screens)
        except RuntimeError as exc:
            # Exit 1 means the session ended in error; its archive still says why.
            log("El motor terminó con error: " + str(exc)[:300])
        data = device.call("exec-out", "cat " + remote, binary=True, timeout=900)
        if not data.startswith(b"PK"):
            raise RuntimeError("El motor no dejó archivo de la sesión.")
        (output / "session.zip").write_bytes(data)
        extract(output / "session.zip", output)
    finally:
        try:
            device.call("shell", "rm -f " + remote, timeout=30)
        except (RuntimeError, OSError, subprocess.TimeoutExpired):
            pass
    return bundle(output)
