"""Full audits on the computer: read them, compare two and tell whether a fix worked.

Same rules as the app (AuditCompare.java): what no longer shows up is only called solved when the second audit went through
the same place and could have seen it, and what changed around the app is told apart from what changed in it.
Standard library only.
"""
import json
import math
import os
from pathlib import Path
import re
import unicodedata
import zipfile

import native_engine

SCHEMA = 1
MAX_JSON_BYTES = 8_000_000
UUID = re.compile(r"[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
HEX = re.compile(r"\b[0-9a-f]{12,}\b", re.ASCII)
NUMBER = re.compile(r"\d+([.,:/]\d+)*", re.ASCII)
FILES = {name.removesuffix(".json"): name for name in native_engine.AUDIT_FILES}
STATES = ("nueva", "sigue", "resuelta", "sin_comprobar", "sin_comparar")
SEVERITIES = ("alta", "media", "baja", "info")
#: Metric, file, part, key, unit and the least change worth telling.
FIGURES = (("arranque_frio", None, None, None, "ms", 200), ("respuesta_mediana", "navigation", "transitions", "median_ms", "ms", 100),
           ("respuesta_p95", "navigation", "transitions", "p95_ms", "ms", 200), ("cpu_media", "performance", "cpu", "average_percent", "porcentaje", 5),
           ("memoria_maxima", "performance", "memory", "max_kb", "kb", 10240), ("fotogramas_tarde", "performance", "frames", "janky_percent", "porcentaje", 5),
           ("fotograma_p95", "performance", "frames", "p95_ms", "ms", 4))
AROUND = (("device", "model"), ("device", "release"), ("display", "width"), ("display", "height"), ("display", "density_dpi"), ("display", "virtual"),
          ("settings", "font_scale"), ("settings", "locale"), ("settings", "night"), ("settings", "rtl"), ("settings", "animator_scale"),
          ("settings", "power_save"), ("network", "kind"), ("", "scenario"), ("", "mode"))


class AuditError(ValueError):
    """Something a person can act on: shown as it is, without a trace."""


def spanish():
    chosen = os.environ.get("APK_EXPLORER_LANG") or os.environ.get("LC_ALL") or os.environ.get("LC_MESSAGES") or os.environ.get("LANG") or "es"
    return not chosen.lower().startswith("en")


def say(es, en):
    return es if spanish() else en


def normalize(raw):
    """Same as ScreenSignature.normalize: a name without accents, identifiers or figures."""
    text = "".join(c for c in unicodedata.normalize("NFD", raw or "") if not unicodedata.category(c).startswith("M")).lower()
    text = UUID.sub("uuid", text)
    text = HEX.sub("hex", text)
    text = NUMBER.sub("0", text)
    return re.sub(r"\s+", " ", text.replace("\u2026", " ")).strip()[:60]


# ---------- reading ----------
def read(source):
    """The files of an audit, by short name, from an export or its folder. What does not hold up is left out."""
    source = Path(source)
    if source.is_dir():
        def get(name):
            path = source / name
            return path.read_bytes() if path.is_file() and path.stat().st_size <= MAX_JSON_BYTES else None
        found = {short: get(name) for short, name in FILES.items()}
        agent = get("agent.json")
    else:
        try:
            with zipfile.ZipFile(source) as z:
                sizes = {i.filename: i.file_size for i in z.infolist()}
                found = {short: z.read(name) if 0 < sizes.get(name, 0) <= MAX_JSON_BYTES else None for short, name in FILES.items()}
                agent = z.read("agent.json") if 0 < sizes.get("agent.json", 0) <= MAX_JSON_BYTES else None
        except FileNotFoundError:
            raise AuditError(say(f"No existe {source}", f"{source} does not exist")) from None
        except zipfile.BadZipFile:
            raise AuditError(say(f"{source} no es un ZIP de APK Explorer", f"{source} is not an APK Explorer ZIP")) from None
    package = (parsed(agent) or {}).get("package")
    out = {}
    for short, raw in found.items():
        value = parsed(raw)
        if value and value.get("schema") == SCHEMA and not isinstance(value["schema"], bool) and (not package or value.get("package") == package):
            out[short] = value
    if "issues" not in out or not isinstance(out["issues"].get("issues"), list):
        raise AuditError(say(f"{source} no lleva una auditoría: falta issues.json o es de otra versión.",
                             f"{source} has no audit: issues.json is missing or of another version."))
    return out


def parsed(raw):
    try:
        value = json.loads(raw) if raw else None
    except ValueError:
        return None
    return value if isinstance(value, dict) else None


def items(value):
    return [x for x in value if isinstance(x, dict)] if isinstance(value, list) else []


def part(files, name, key):
    value = (files.get(name) or {}).get(key)
    return value if isinstance(value, dict) else {}


def number(value):
    good = isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)
    return float(value) if good else None


# ---------- comparing ----------
def compare(before, after):
    """Two audits of the same app, read with `read`. Same shape and same words as the app."""
    if before["issues"].get("package") != after["issues"].get("package"):
        raise AuditError(say("Las dos auditorías son de apps distintas.", "The two audits are of different apps."))
    a, b = ({x.get("id"): x for x in items(f["issues"]["issues"])} for f in (before, after))
    issues, counts = [], dict.fromkeys(STATES, 0)

    def add(x, state, old=None):
        counts[state] += 1
        row = {k: x.get(k, "") for k in ("id", "rule", "area")} | {"state": state} | {k: x.get(k, "") for k in ("severity", "title", "screen", "observed")}
        if old and old.get("severity") != x.get("severity"):
            row["severity_before"] = old.get("severity", "")
        issues.append(row)

    for key, x in b.items():
        add(x, "sigue" if key in a else "nueva" if checked(x, before) else "sin_comparar", a.get(key))
    for key, x in a.items():
        if key not in b:
            add(x, "resuelta" if checked(x, after) else "sin_comprobar")
    figures = []
    for name, file, group, key, unit, least in FIGURES:
        x, y = (cold_start(f) if file is None else number(part(f, file, group).get(key)) for f in (before, after))
        if x is None and y is None:
            continue
        row = {"metric": name, "unit": unit} | ({"before": x} if x is not None else {}) | ({"after": y} if y is not None else {})
        if x is None or y is None:
            row["verdict"] = "sin_datos"
        else:
            change = y - x
            row["verdict"] = "igual" if abs(change) < least or abs(change) < abs(x) * .2 else "peor" if change > 0 else "mejor"
        figures.append(row)
    around = []
    for group, key in AROUND:
        x, y = (((part(f, "environment", group) if group else f.get("environment") or {}).get(key)) for f in (before, after))
        x, y = ("?" if v is None else str(v).lower() if isinstance(v, bool) else str(v) for v in (x, y))
        if x != y:
            around.append({"field": key, "before": x, "after": y})
    serious = sum(x["state"] == "nueva" and x["severity"] in ("alta", "media") for x in issues)
    return {"schema": 1, "issues": issues, "counts": counts, "figures": figures, "environment": around, "same_conditions": not around,
            "regressions": {"issues": serious, "performance": sum(f["verdict"] == "peor" for f in figures)}}


def cold_start(files):
    times = sorted(t for s in items((files.get("performance") or {}).get("startup")) if s.get("kind") == "frio"
                   for t in [number(s.get("total_ms"))] if t is not None)
    return times[len(times) // 2] if times else None


def checked(x, files):
    """Whether an audit went through the place of an issue and had the means to see it. When in doubt, no."""
    if not files.get("issues") or files["issues"].get("not_listed", 0):
        return False
    area, rule, screen = x.get("area", ""), x.get("rule", ""), normalize(x.get("screen"))
    if area in ("visual", "accesibilidad"):
        return bool(screen) and any(s.get("state") == "analizada" and normalize(s.get("title")) == screen
                                    for s in items((files.get("accessibility") or {}).get("screens")))
    if area == "rendimiento":
        if rule == "respuesta_lenta":
            return again(x, files)
        if "performance" not in files:
            return False
        return {"arranque_lento": lambda: bool(files["performance"].get("startup")),
                "tirones": lambda: (number(part(files, "performance", "frames").get("total")) or 0) >= 120,
                "memoria_creciente": lambda: part(files, "performance", "growth").get("verdict") in ("crece", "estable"),
                "trabajo_en_segundo_plano": lambda: part(files, "performance", "background").get("measured") is True,
                "bloqueo_de_reposo": lambda: part(files, "performance", "background").get("measured") is True}.get(rule, lambda: False)()
    if area == "estabilidad" and not any(s.get("available") is True for s in items((files.get("errors") or {}).get("sources"))):
        return False
    return again(x, files)


def again(x, files):
    """The last action that led to it was done again, on a screen with the same name."""
    if "navigation" not in files:
        return False
    screen = normalize(x.get("screen"))
    ids = {s.get("id") for s in items(files["navigation"].get("screens")) if screen and normalize(s.get("title")) == screen}
    if screen and not ids:
        return False
    steps = items((x.get("repro") or {}).get("steps"))
    if not steps:
        return bool(ids)
    last = steps[-1]
    return bool(last.get("control")) and any(
        t.get("action") == last.get("action") and normalize(t.get("control")) == normalize(last["control"]) and t.get("outcome") != "indeterminado"
        and (not ids or t.get("from") in ids or t.get("to") in ids) for t in items(files["navigation"].get("timeline")))


def verify(before, after, issue):
    """Whether one issue is fixed. `fixed` needs the place to have been visited again."""
    result = compare(before, after)
    for x in result["issues"]:
        if x["id"] == issue:
            return {"issue": x, "fixed": x["state"] == "resuelta", "checked": not x["state"].startswith("sin_"),
                    "same_conditions": result["same_conditions"], "environment": result["environment"],
                    "new_serious_issues": result["regressions"]["issues"]}
    raise AuditError(say(f"Ninguna de las dos auditorías tiene la incidencia {issue}", f"Neither of the audits has the issue {issue}"))


def find(files, issue):
    for x in items(files["issues"]["issues"]):
        if x.get("id") == issue:
            return x
    raise AuditError(say(f"La auditoría no tiene la incidencia {issue}", f"The audit has no issue {issue}"))


# ---------- words ----------
WORDS = {"nueva": ("Nuevas", "New"), "sigue": ("Siguen", "Still there"), "resuelta": ("Ya no aparecen", "No longer seen"),
         "sin_comprobar": ("Sin comprobar: no se volvió a pasar por ahí", "Not checked: that place was not visited again"),
         "sin_comparar": ("Sin comparar: antes no se pasó por ahí", "Not compared: that place was not visited before"),
         "arranque_frio": ("Arranque en frío", "Cold start"), "respuesta_mediana": ("Respuesta habitual", "Usual response"),
         "respuesta_p95": ("Respuesta más lenta (95 %)", "Slowest response (95%)"), "cpu_media": ("CPU media", "Average CPU"),
         "memoria_maxima": ("Memoria máxima", "Most memory"), "fotogramas_tarde": ("Fotogramas tarde", "Late frames"),
         "fotograma_p95": ("Fotograma lento (95 %)", "Slow frame (95%)"), "igual": ("sin cambio claro", "no clear change"),
         "peor": ("peor", "worse"), "mejor": ("mejor", "better"), "sin_datos": ("sin datos en una de las dos", "no data in one of them"),
         "alta": ("grave", "serious"), "media": ("media", "medium"), "baja": ("leve", "minor"), "info": ("aviso", "note")}


def word(code):
    return say(*WORDS[code]) if code in WORDS else code


def amount(value, unit):
    if value is None:
        return "–"
    return f"{value / 1024:.1f} MB" if unit == "kb" else f"{value:.0f} ms" if unit == "ms" else f"{value:.1f} %"


def show(files):
    """An audit for a terminal."""
    issues = items(files["issues"]["issues"])
    env = files.get("environment") or {}
    app, device = part(files, "environment", "app"), part(files, "environment", "device")
    lines = [f"{files['issues'].get('package', '')} {app.get('version', '')} · {device.get('model', '?')} · Android {device.get('release', '?')} · "
             + say("escenario ", "scenario ") + str(env.get("scenario", "?")), say(f"Incidencias: {len(issues)}", f"Issues: {len(issues)}")]
    for x in issues:
        lines.append(f"  [{word(x.get('severity', ''))}] {x.get('id')}  {x.get('title')}" + (f" · {x['screen']}" if x.get("screen") else "") + f"\n      {x.get('observed', '')}")
    return "\n".join(lines)


def show_comparison(result):
    lines = []
    if result["environment"]:
        lines.append(say("Las condiciones no son las mismas: parte del cambio puede venir de ahí.", "The conditions are not the same: part of the change may come from there."))
        lines += [f"  {x['field']}: {x['before']} → {x['after']}" for x in result["environment"]]
    for state in STATES:
        group = [x for x in result["issues"] if x["state"] == state]
        if group:
            lines.append(f"{word(state)} ({len(group)})")
            lines += [f"  [{word(x['severity'])}] {x['id']}  {x['title']}" + (f" · {x['screen']}" if x["screen"] else "") for x in group]
    for f in result["figures"]:
        lines.append(f"{word(f['metric'])}: {amount(f.get('before'), f['unit'])} → {amount(f.get('after'), f['unit'])} ({word(f['verdict'])})")
    return "\n".join(lines)
