"""From an issue to the code, and an isolated place to fix it.

`locate` only reads the project it is given. `prepare` makes a separate working copy on a new branch, and only when the
person said that changes are allowed; it never commits, pushes or publishes.
Standard library only.
"""
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

from audit_report import AuditError, find, items, say
from source_discovery import SKIP

CODE = {".kt", ".java", ".xml", ".dart", ".ts", ".tsx", ".js", ".jsx", ".html", ".svelte", ".vue"}
MAX_BYTES, MAX_FILES, MAX_FOUND = 1_500_000, 20_000, 12
FRAME = re.compile(r"\(([\w$]+\.(?:kt|java)):(\d+)\)")


def clues(files, x):
    """What to look for, best first: (kind, text)."""
    out, where = [], x.get("where") or {}
    refs = {e.get("ref") for e in items(x.get("evidence")) if e.get("file") == "errors.json"}
    for e in items((files.get("errors") or {}).get("events")):
        if e.get("id") in refs:
            out += [("frame", f"{m[1]}:{m[2]}") for f in e.get("frames") or [] if isinstance(f, str) for m in [FRAME.search(f)] if m]
    if where.get("resource_id"):
        out.append(("id", str(where["resource_id"]).split("/")[-1]))
    if where.get("control"):
        out.append(("text", str(where["control"]).rstrip("….")))
    steps = items((x.get("repro") or {}).get("steps"))
    if x.get("area") not in ("visual", "accesibilidad") and steps:
        if steps[-1].get("resource_id"):
            out.append(("id", str(steps[-1]["resource_id"]).split("/")[-1]))
        if steps[-1].get("control"):
            out.append(("text", str(steps[-1]["control"]).rstrip("….")))
    if x.get("screen"):
        out.append(("screen", str(x["screen"])))
    seen = set()
    return [c for c in out if len(c[1]) > 1 and not (c in seen or seen.add(c))]


def sources(root):
    n = 0
    for folder, dirs, names in os.walk(root, followlinks=False):
        dirs[:] = sorted(d for d in dirs if d not in SKIP and not (Path(folder) / d).is_symlink())
        for name in sorted(names):
            path = Path(folder) / name
            if path.suffix in CODE and not path.is_symlink() and path.stat().st_size <= MAX_BYTES:
                n += 1
                if n > MAX_FILES:
                    return
                try:
                    yield path, path.read_text(encoding="utf-8-sig")
                except (OSError, UnicodeError):
                    continue


def locate(files, issue, project):
    """Places of the code that name what the issue names. They are leads: whoever fixes it has to read them."""
    x, root = find(files, issue), Path(project).resolve()
    if not root.is_dir():
        raise AuditError(say(f"{project} no es una carpeta", f"{project} is not a folder"))
    look = clues(files, x)
    every = list(sources(root))
    names = {}  # text → names of its string resources
    for path, text in every:
        if path.suffix == ".xml" and path.parent.name.startswith("values") and "<string" in text:
            try:
                for s in ET.fromstring(text).iter("string"):
                    names.setdefault("".join(s.itertext()).strip().strip('"').replace("\\'", "'").lower(), set()).add(s.get("name", ""))
            except ET.ParseError:
                continue
    out, seen = [], set()

    def add(path, line, why, confidence, text):
        key = (path, line)
        if key not in seen:
            seen.add(key)
            out.append({"file": path.relative_to(root).as_posix(), "line": line, "why": why, "confidence": confidence, "code": text.splitlines()[line - 1].strip()[:160] if line <= text.count("\n") + 1 and text else ""})
    for kind, wanted in look:
        if kind == "frame":
            file, line = wanted.split(":")
            same = [(p, t) for p, t in every if p.name == file]
            for p, t in same:
                if int(line) <= t.count("\n") + 1:
                    add(p, int(line), say("aparece en la traza del fallo", "it is in the trace of the failure"), "alta" if len(same) == 1 else "media", t)
            continue
        if kind == "id":
            word = re.escape(wanted)
            pattern, why = re.compile(rf"@\+id/{word}\b|\bR\.id\.{word}\b|testTag\(\s*\"{word}\"|[\"'(]{word}[\"')]"), say(f"usa el identificador {wanted}", f"it uses the identifier {wanted}")
        else:
            keys = "|".join(re.escape(k) for k in sorted(names.get(wanted.lower(), ())) if k)
            pattern = re.compile(rf"[\"'>]\s*{re.escape(wanted)}\s*[\"'<]" + (rf"|\bR\.string\.(?:{keys})\b|@string/(?:{keys})\b|\bstrings?\.(?:{keys})\b" if keys else ""), re.I)
            why = say(f"lleva el texto «{wanted}»", f"it has the text “{wanted}”") if kind == "text" else say(f"es de la pantalla «{wanted}»", f"it belongs to the screen “{wanted}”")
        for p, t in every:
            for m in pattern.finditer(t):
                resource = p.parent.name.startswith("values")
                add(p, t.count("\n", 0, m.start()) + 1, why, "baja" if kind == "screen" or resource else "media", t)
    rank = {"alta": 0, "media": 1, "baja": 2}
    out.sort(key=lambda c: rank[c["confidence"]])
    return {"issue": x, "looked_for": [{"kind": k, "value": v} for k, v in look], "candidates": out[:MAX_FOUND], "not_listed": max(0, len(out) - MAX_FOUND),
            "note": say("Son pistas por coincidencia de nombres, no la causa.", "These are leads from matching names, not the cause.")}


def git(root, *args):
    p = subprocess.run(["git", "-C", str(root), "-c", "core.hooksPath=" + os.devnull, *args], capture_output=True, text=True, stdin=subprocess.DEVNULL, timeout=300)
    if p.returncode:
        raise AuditError((p.stderr.strip() or p.stdout.strip())[-400:])
    return p.stdout.strip()


def prepare(project, issue, allowed=False, folder=None):
    """A new branch in a working copy of its own. The project folder, its branch and what is not committed stay as they are."""
    if not allowed:
        raise AuditError(say("No se ha cambiado nada. Preparar un arreglo necesita permiso expreso sobre ese proyecto: --allow-changes",
                             "Nothing was changed. Preparing a fix needs explicit permission for that project: --allow-changes"))
    if not re.fullmatch(r"I-[0-9a-f]{4,32}", issue):
        raise AuditError(say("Esa incidencia no es válida.", "That issue is not valid."))
    root = Path(git(Path(project).resolve(), "rev-parse", "--show-toplevel"))
    branch = "arreglo/" + issue.lower()
    folder = Path(folder).resolve() if folder else root.parent / f"{root.name}-{issue.lower()}"
    if folder.exists() or folder == root or root in folder.parents:
        raise AuditError(say(f"Elige otra carpeta: {folder}", f"Choose another folder: {folder}"))
    dirty = bool(git(root, "status", "--porcelain"))
    base = git(root, "rev-parse", "HEAD")
    git(root, "worktree", "add", "-b", branch, str(folder), base)
    return {"branch": branch, "folder": str(folder), "base": base, "project": str(root)} | (
        {"warning": say("El proyecto tiene cambios sin guardar que no están en la copia.", "The project has uncommitted changes that are not in the copy.")} if dirty else {})
