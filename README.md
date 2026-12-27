# Talkpoint

Use a phone or a computer by voice alone.

| Folder | What's in it |
|---|---|
| [`android`](android/README.md) | **Talkpoint, the app for Android** |
| [`link`](link/README.md) | The phone and the laptop as one: "open WhatsApp on my laptop", said to the phone, opens it on the laptop. Works together with Skydive, which isn't in this repository yet |
| [`windows-voice-mouse`](windows-voice-mouse/README.md) | The first program: mouse and keyboard by voice on Windows. `setup.bat` once, then `run.bat` |

To use the app, get it from the [update page](https://github.com/Dan-droid-A-113/talkpoint-updates/releases/latest). From then on it says by itself when there's a newer version.

## What's only on the laptop

This repository is public, so what holds private notes, real names or real phones stays in `C:\Games\sp`:

| | |
|---|---|
| `android/HANDOFF.md` | **Start here to work on it:** where it stands, how to build and test, what's open |
| `android/a-run.bat` | Double-click: builds the app, installs it on the phone on the USB cable and tests it silently. The result is in `android/claude-test/run.txt` |
| `android/install-on-teammate.bat` | Installs it on somebody else's phone |
| `android/docs` | How testing works, the security check, what was measured, the list of 200 features |
| `android/claude-test` | Everything for testing and publishing |
| `android/ai-training` | Everything for training the small AI |
| `archive` | Old scripts, old versions, old test results and the first AI. Nothing uses them. `WHERE-THINGS-WENT.txt` lists what was moved on 24 December 2026 |
| `_to_delete` | Leftovers, about 1.5 GB. The folder can go |
