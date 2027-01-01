# APK Explorer

[![Release](https://img.shields.io/github/v/release/egodivergente/apk-explorer)](https://github.com/egodivergente/apk-explorer/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/egodivergente/apk-explorer/total)](https://github.com/egodivergente/apk-explorer/releases)
[![MIT license](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

**Walk through your Android apps, capture their screens and get them back in order, ready to review.** Free, open source, local and without accounts. [Léelo en español](README.md).

<p>
  <img src="android/fastlane/metadata/android/en-US/images/phoneScreenshots/1-resultados.png" width="24%" alt="Results of a run">
  <img src="android/fastlane/metadata/android/en-US/images/phoneScreenshots/2-galeria.png" width="24%" alt="Gallery with the screens of an app">
  <img src="android/fastlane/metadata/android/en-US/images/phoneScreenshots/3-comparar.png" width="24%" alt="The same screen before and after">
  <img src="android/fastlane/metadata/android/en-US/images/phoneScreenshots/4-exportar.png" width="24%" alt="Reviewing captures before exporting">
</p>

I built it to review the design of my own apps: see every screen at a glance, compare them before and after a change and spot what is wrong. It works just as well for testing, documenting an app or preparing store screenshots.

There are three ways to use it:

| | What it does | Where |
|---|---|---|
| **[Android app](android/README.md)** | Captures while you browse, or walks through the app on its own on a virtual screen. It saves every session, compares before and after, and exports a ZIP you review first. **Full audit** looks for problems and measures them. | On the phone, with [Shizuku](https://shizuku.rikka.app/). |
| **[PC tool](pc/README.md)** | Explores an APK over ADB, builds an HTML gallery and a navigation map, and can render Compose and XML screens from source. It also [reproduces a problem and checks its fix](AUDITS.en.md). | Windows or Linux, with Python and ADB. |
| **[AI agents (plugin and MCP)](MCP.en.md)** | Claude Code, Codex, Cursor or another agent walks through your apps with the app's engine, looks at every capture with its buttons and sizes, and runs a visual audit. By default, only apps you are developing. | ADB from a computer, or Termux on the phone. |

The agent plugin installs with one command: `/plugin install apk-explorer --marketplace egodivergente/apk-explorer` in Claude Code. [Codex, Antigravity and others](MCP.en.md#install-it-as-a-plugin).

> **Full audit**, the floating button, long captures, video and unlimited captures are already in the code but not yet in the 1.1.0 download. They will ship with the next version.

## Download

**The APK is in the [latest release](https://github.com/egodivergente/apk-explorer/releases/latest).** Android 14 or later and Shizuku. Google Play: coming soon.

## Better with NoteShot

**[NoteShot](https://github.com/egodivergente/noteshot-app)** marks up images with arrows, frames and notes and exports them as a ZIP ready for an AI agent. Export the screens with APK Explorer, unzip them, share the images with NoteShot and point at what is wrong.

## Privacy

Everything happens on your phone or your computer. The Android app has no Internet permission, and captures leave it only when you export them. Text fields and passwords are blacked out before saving, but **the rest of the visible content is not hidden**: review the images before sharing them.

[Full privacy policy](https://egodivergente.com/apk-explorer/privacidad/#en).

## License

[MIT](LICENSE). Made by [egodivergente](https://github.com/egodivergente) · [egodivergente.com](https://egodivergente.com)
