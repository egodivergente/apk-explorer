# APK Explorer for AI agents (MCP)

Claude Code, Codex, Cursor or any [MCP](https://modelcontextprotocol.io) client can use APK Explorer to walk through your apps on the phone, look at every screen with its buttons, texts and sizes, and run a visual audit. [Léelo en español](MCP.md).

The server runs **on the phone, inside the installed app**, with the same engine, safety rules and virtual display as the app. It opens no ports and uses no Internet: it only talks to the process that starts it, through its input and output.

## What you need

- **APK Explorer 1.1.0 or later** installed, on Android 14 or later ([download](https://github.com/egodivergente/apk-explorer/releases/latest)).
- **From a computer:** ADB with USB or wireless debugging authorized. For the launcher, Python 3.8 or later, nothing else. Shizuku is not needed.
- **On the phone itself:** [Termux](https://termux.dev) and Shizuku's `rish`, for agents that run in Termux.

## Install it as a plugin

The plugin brings the server and an audit guide, so that asking "audit the design of my app" is enough. It needs Python 3.8 or later (in Termux, `pkg install python`).

**Claude Code** (2.1.275 or later):

```
/plugin install apk-explorer --marketplace egodivergente/apk-explorer
```

**Codex:**

```
codex plugin marketplace add egodivergente/apk-explorer
codex plugin add apk-explorer@egodivergente
```

**Antigravity CLI**, on the computer or in Termux:

```
agy plugin install https://github.com/egodivergente/apk-explorer/tree/main/plugins/apk-explorer
```

Open a new session of the agent and ask for the audit. The server starts even with no phone: it looks for one when the first tool is used and, if something is missing, the agent tells you what. On the computer it uses ADB; in Termux, `rish` ([how to prepare it](#in-termux)).

### Allow more apps or choose the phone

As installed, the agent can explore only debuggable apps. To add others, create `~/.config/apk-explorer/config.json`, which serves every agent on that computer:

```json
{ "allow": ["com.mycompany.app"], "serial": "SERIAL" }
```

Both are optional; `serial` is only needed with several phones over ADB, and `ANDROID_SERIAL` or `--serial` win over it. It also takes `allow_any`, `lang`, `adb` and `rish`. It is read when connecting to the phone: after changing it, open a new session. In Claude Code you can set it in the plugin's settings, with `/plugin configure apk-explorer@egodivergente`.

## Set up only the server

For other MCP clients, or if you prefer not to use the plugin. Download this repository and use the launcher, `pc/apk_explorer_mcp.py`.

Check the connection before setting up the agent:

```
python pc/apk_explorer_mcp.py --check
```

It answers with the phone, the version, which apps can be explored and the 16 tools.

**Claude Code:**

```
claude mcp add apk-explorer -- python /path/apk-explorer/pc/apk_explorer_mcp.py
```

**Codex** (`~/.codex/config.toml`):

```toml
[mcp_servers.apk-explorer]
command = "python"
args = ["/path/apk-explorer/pc/apk_explorer_mcp.py"]
```

**Cursor, Claude Desktop and others** (`mcpServers` JSON):

```json
{
  "mcpServers": {
    "apk-explorer": {
      "command": "python",
      "args": ["/path/apk-explorer/pc/apk_explorer_mcp.py", "--allow", "com.mycompany.app"]
    }
  }
}
```

With several phones connected, add `--serial SERIAL` (or set `ANDROID_SERIAL`). For answers in a fixed language: `--lang en` or `--lang es`.

**Without Python**, the client can start the server through ADB directly:

```json
"command": "adb",
"args": ["shell", "-T", "CLASSPATH=$(pm path com.egodivergente.apkexplorer | head -n1 | cut -d: -f2) app_process / com.egodivergente.apkexplorer.Mcp --allow com.mycompany.app"]
```

### In Termux

Without a computer, with Shizuku's `rish`. For the plugin, the first two steps are enough:

1. In Shizuku, under "Use Shizuku in terminal apps", export `rish` and `rish_shizuku.dex`. Copy them to `$PREFIX/bin`, replace `PKG` with `com.termux` inside `rish` and make the dex read-only: `chmod 400 $PREFIX/bin/rish_shizuku.dex`.
2. The first time you use `rish`, Shizuku asks on screen whether to let Termux in.
3. Check the connection and set up the agent with the launcher:

```
python apk_explorer_mcp.py --check
```

```json
"command": "python",
"args": ["/path/to/apk_explorer_mcp.py", "--allow", "com.mycompany.app"]
```

The launcher uses `rish` on its own when it finds it in Termux and you have not chosen a phone over ADB; `--rish` forces it.

Always start the server through the launcher, not with plain `rish -c`. Without a terminal, `rish` (seen with Shizuku 13.6 on Android 17) sends part of the replies through its error output and reorders long ones, and if it is killed it leaves the server running on the phone. The launcher runs `rish` in a terminal, where everything arrives in order, and stops the server if the launcher goes away.

## Which apps it can explore

By default, **only debuggable apps**: the ones you are developing. Any other app must be named by you, in the configuration or when starting the server with `--allow com.package.app` (repeat it or separate with commas); `--allow-any` opens them all. No tool of the server changes this: asking for an app that is not allowed returns a refusal telling it to ask you.

The same rule applies to reading: the captures of a session reach the agent only if its app is allowed at that moment.

This stops an agent's mistake or an instruction injected in what it reads. It does not protect against someone who already has a shell on your phone, nor against an agent you let edit your configuration files without asking.

## Tools

| Tool | What for |
|---|---|
| `list_apps` | Apps that can be explored (`all=true`: every app, with its permission). |
| `explore` | Automatic run on a virtual display while you keep using the phone. Returns a `session_id` at once. |
| `status` | Session state; with `wait_seconds` (up to 55) it waits for the end. |
| `stop` | Stops the session and keeps what it captured. |
| `observe` + `capture` | Manual session: you browse on the main screen and the agent captures when asked. |
| `list_screens` | Captures in order: number, title, section and the path that led to each. |
| `get_screen` | One capture as an image (JPEG or PNG, optional maximum size) with its controls and texts, bounds in px and size in dp. |
| `get_overview` | Up to 9 numbered captures on one image. |
| `replay` | Repeats a finished run on the version installed now, to compare before and after: with the reference `session_id` or with the `agent.json` of an exported ZIP. |
| `start_audit`, `get_audit`, `compare_audits` | [Full audit](#full-audit): issues, measures and comparison. |
| `export` | ZIP of the session on the phone, in the same layout as the app's, ready for `adb pull`. |
| `list_sessions`, `delete_session` | Stored sessions and deletion. |

Typical flow: `list_apps`, `explore`, `status` with `wait_seconds=50` until it ends, then `get_overview` and `get_screen` on the screens of interest. To compare after a change: install the new build, `replay` with the reference `session_id`, export both sessions and compare them with [`pc/visual_audit.py`](pc/AGENT_USAGE.md).

## Full audit

A run that also measures and analyses. What it measures and its limits, in [AUDITS.en.md](AUDITS.en.md).

- **`start_audit`**: `mode` `explore` presses by itself, with the same rules as `explore`, and takes `max_captures`; `observe` is for you to navigate, with no maximum; `replay` repeats a session or the `agent.json` of a ZIP, and with `rounds` repeats it several times to see whether memory grows. Follow it with `status`.
- **`get_audit`**: the `summary`, the `issues` (filtered by severity, area or id) or each technical file.
- **`compare_audits`**: what is new, what remains and what was solved. With `issue_id` it answers for just one. `sin_comprobar` ("not checked") means that place was not visited again, not that it is fixed.

The cycle of a fix, when the agent has the code and your permission to change it: `start_audit`; `get_audit` for the issue, with its steps and evidence; find the place in the code; fix it on a separate branch; install the new build; `start_audit` with `replay` on the first session, and `compare_audits` with its `issue_id`. This server does not touch code, install or publish. `pc/audit.py locate` and `prepare` help with the search and the branch.

## Privacy and limits

- A run uses the installed app **with your data and your session**. It avoids buying, sending, deleting, toggles and text fields, but no rule is perfect: use a test account if there is anything important inside.
- Text fields and passwords are painted black before saving. **Everything else visible is not hidden, and every image the agent fetches reaches its AI provider.**
- One session at a time per phone, also against the app: the second one gets a notice and touches nothing.
- `explore` and `replay` work with the phone screen off, because the run happens on a virtual display. If the audited app is open on the main screen, they do not start. `observe` needs the screen on and the person in front of it.
- Agent sessions live in `/data/local/tmp/apk-explorer-agent/`, apart from the app's and from `explorer.py`'s. The 10 newest are kept; `delete_session` removes one.
- Start the server the same way every time (ADB, or `rish` without root): as root, its folders may end up out of ADB's reach.
- `max_screens` takes any whole number from 1 up: the run stops exactly there, when there is nothing left to explore, or after 8 minutes or 160 actions in a row without a new screen. A manual session (`observe`) has no maximum. Coverage is always partial.

## Without MCP

The same engine, in one go and as JSON, for scripts or agents without MCP:

```
python pc/explorer.py --inspect com.mycompany.app --json
```

Details and repeated runs in [pc/AGENT_USAGE.md](pc/AGENT_USAGE.md) (Spanish).
