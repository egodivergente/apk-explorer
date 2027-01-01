# Full audit

It reproduces a problem in an app, shows where it is and checks whether the fix worked. Start it from the app, from an AI agent or from the computer; the result is the same. [Leer en español](AUDITS.md).

> It needs build 12 or later. The 1.1.0 download does not include it yet; it will ship with the next version.

| From | How | What it adds |
|---|---|---|
| The app | Explore, **Full audit** | Viewer with layers, map, timeline and comparison. |
| An agent (MCP) | `start_audit`, `get_audit`, `compare_audits` | [Tools](MCP.en.md#full-audit). |
| The computer | `python pc/audit.py` | Source code, scenarios and AWS Device Farm. |

## What it measures and what it does not

It measures only while the audit lasts, changes no phone setting and needs no Accessibility service. Before starting it says what can be measured on that phone; what is missing is in the result with the reason.

| Measure | Source | Limit |
|---|---|---|
| Cut text, overlaps, overflow, alignment, margins, touch size, names, contrast, meaning by colour only | Image and tree of each capture | Candidates with their confidence. When data is missing, nothing is reported. |
| Response of each action | Time between looks at the tree | It is not the app's own clock. |
| Start | Android, on a cold start | One per audit or round. |
| CPU and memory (PSS) of the app | `/proc` and `dumpsys meminfo` | Only the processes of the app. |
| Frames | `dumpsys gfxinfo` | Only what Android draws; the pace may vary on the virtual display. |
| Growing memory | Repeating the route several rounds | A sign of a leak, not proof. |
| Crashes, freezes and exceptions | The app's log and Android's exit reasons | The message is kept reduced: no quoted text, numbers, addresses, paths or keys. They are tied to the last action by time: that does not prove it caused them. |
| Battery and background | `dumpsys battery` and `activity` | The battery is of the whole phone. The app's energy only shows when unplugged. |
| Web content | WebView version and its log | Not inspected from inside: that depends on the app allowing it. |
| Overdraw | `audit.py overdraw` | Needs a global setting: only on an emulator or a test phone. |

In automatic runs you type the most captures to keep; when you capture, there is no maximum. Coverage is always partial: "not checked" is not "fixed".

## The cycle from the computer

You need Python 3.10, ADB and, on the phone, an APK Explorer that already has Full audit (build 12 or later). Only debuggable apps are audited, unless you add `--allow PACKAGE`. Messages follow the system language; `APK_EXPLORER_LANG=en` forces English.

```
python pc/audit.py run com.mycompany.app --serial SERIAL --max 40 --out before
python pc/audit.py show before
python pc/audit.py show before --issue I-1a2b3c4d
python pc/audit.py locate before I-1a2b3c4d --project ~/myapp
python pc/audit.py prepare before I-1a2b3c4d --project ~/myapp --allow-changes
```

`locate` only reads: it looks for the lines of the trace, the ids and the texts of the control. `prepare` creates a branch `arreglo/…` ("fix") in a separate working copy, and only with `--allow-changes`; it does not touch your unfinished work, commit, push or publish anything.

With the fix done and the new build installed:

```
python pc/audit.py run --repeat before --serial SERIAL --out after
python pc/audit.py verify before after I-1a2b3c4d
python pc/audit.py compare before after
```

- `verify` says whether the issue is still there, is no longer seen, or could not be checked because that place was not visited again.
- `compare` separates what is new, what remains and what is solved, the figures that changed beyond noise, and the differences around the app. If the phone or the conditions are not the same, it says so.
- `--rounds 5` with `--repeat` repeats the route five times to see whether memory grows.
- `before` and `after` can be folders or ZIPs exported from the app with technical data.
- Every command takes `--json`. They end with 0 when all is well, 1 when something failed and 2 when there are regressions or the issue remains.

Codes in the files are in Spanish in both languages: `alta`, `media`, `baja` (high, medium, low), `nueva`, `sigue`, `resuelta`, `sin_comprobar` (new, still there, solved, not checked).

## Scenarios

They change settings of the device, so **they only work on an emulator, on the farm or on a test phone** you name with `--test-device SERIAL`. A phone with accounts is always refused: it looks personal. Whatever changes is written down first and put back at the end, also when something fails; if the cable is cut, `audit.py restore --serial SERIAL` puts it back later.

```
python pc/audit.py scenarios com.mycompany.app --serial emulator-5554
python pc/audit.py run --repeat before --serial emulator-5554 --scenario letra_maxima --out font
python pc/audit.py events com.mycompany.app --serial emulator-5554 --here
python pc/audit.py overdraw com.mycompany.app --serial emulator-5554 --here
```

- **Conditions** (`--scenario`), kept during the whole audit: `letra_grande` and `letra_maxima` (font 1.3 and 2), `densidad_alta` and `densidad_baja` (everything larger or smaller), `derecha_a_izquierda` (right to left), `animaciones_lentas` (slow animations), `tema_oscuro` and `tema_claro` (dark and light theme), `red_lenta` (slow network, emulator only) and `sin_red` (no network).
- **Events** (`events`), on the main screen: `pausa` (leave and return), `recreacion` (recreate the activity), `muerte_del_proceso` (process death), `rotacion`, `tamano_pantalla` (screen size), `cambio_de_tema` (theme), `cambio_de_letra` (font) and `sin_red_y_vuelta` (offline and back). For each one it says whether the app keeps the screen, what was typed and what was checked. With `--here` it starts from where the app is: take it first to a half-filled form. `pierde` ("loses") is a lead, because some apps do it on purpose.
- **Overdraw** (`overdraw`): how many times each point of the current screen is painted.

The Arabic of `derecha_a_izquierda` applies only to your app and needs Android 13. If the app is not translated it stays in its language, with the layout mirrored if it supports it.

## Physical phones on AWS Device Farm

The same audit on phones you do not have. It uses the AWS credentials of your computer and `boto3`; the Android app carries none and has no Internet permission. **`plan` sends nothing, and `submit` does not start without the code printed by `plan`.**

```
export APK_EXPLORER_FARM_PROFILE=my-profile APK_EXPLORER_FARM_PROJECT=my-project
python pc/audit.py farm devices
python pc/audit.py farm plan com.mycompany.app --app app-debug.apk --engine apk-explorer.apk --device "Google Pixel 9 Pro XL" --minutes 20 --max 15
python pc/audit.py farm submit (the same) --record sent.json --confirm CODE --no-private-data
python pc/audit.py farm status sent.json
python pc/audit.py farm fetch sent.json --out farm --against before
python pc/audit.py farm clean sent.json
```

- What is sent: your APK, the one of APK Explorer, these scripts and the route. Repeating a route sends the names of its controls; no captures or logs are sent. `--no-private-data` is your statement that the app carries nobody's accounts, keys or data.
- `plan` tells you the maximum minutes and cost. The free trial goes first; if it is not enough, `submit` also asks for `--accept-cost`. The price per minute is a guide ($0.17): check it on the [AWS pricing page](https://aws.amazon.com/device-farm/pricing/) and change it with `--price`.
- The slow network is chosen with `--network` and belongs to the farm: it does not touch the phone. `--event` adds events and `--scenario`, a condition.
- `fetch` leaves one folder per phone, in the same layout as a local audit, and compares it. `clean` deletes the files that were sent; the results stay in Device Farm until you delete them there.
- AWS signs the APKs again: whatever depends on your signature (signing in with Google, for example) may fail there and not on your phone.

**Not tried live yet:** no real run has been sent with this tool. The list of phones, the plan, reading an earlier run and the format of the requests are checked against AWS; a whole audit on a farm phone is still to be seen.

## The ZIP for agents

When you export with technical data, besides the images you choose:

| File | What it carries |
|---|---|
| `REPORT.md` | The summary to read. |
| `issues.json` | Issues with a stable id, severity, confidence, steps, what was expected (when there is a rule), what was seen, evidence and limits. |
| `interactions.json`, `navigation.json` | What was tapped, what happened and the map between screens. |
| `performance.json`, `errors.json`, `accessibility.json` | The measures, the app's errors and the notices of each capture. |
| `environment.json` | App, phone, screen, language, font, theme and conditions. |
| `agent.json`, `route.json` | The index and the route to repeat it. |

Each file carries its version (`schema`) and times count from the start of the session. It does not include what you type, the raw log, data of other apps, or anything about the screens you leave out. Earlier ZIPs can still be read.
