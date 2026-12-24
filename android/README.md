# Talkpoint (Android)

Use an Android phone by voice alone. Talkpoint listens all the time and taps,
scrolls and types for you. It reads what is on screen, so you can say the name
of a button ("tap Send"), and it shows numbers or a grid for things that have no
name. Built for people who can speak but can't use their hands.

To use it, get the app from the
[update page](https://github.com/Dan-droid-A-113/talkpoint-updates/releases/latest).
From then on Talkpoint says when there's a newer version. `FEATURES.md` lists
every part and its switch.

## Build the APK

Three files are too big for the history or come from somewhere else, so they
have to be put in place first. Where they're from is in `FEATURES.md`.

- `app/libs/sherpa-onnx.aar`:
  [sherpa-onnx 2.0.4](https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar)
- `app/src/main/assets/speaker.onnx`
- `app/src/main/jniLibs/arm64-v8a/libcactus.so`

Then, on Windows:

1. Install Android Studio from developer.android.com/studio and open it once,
   so it downloads the Android SDK. Accept the licences it asks about.
2. Double-click `build-apk.bat` in this folder. The first build takes several
   minutes because it downloads Gradle and the Android build tools.
3. `Talkpoint.apk` appears in this folder.

Alternatively, open this folder in Android Studio and choose
*Build > Build App Bundle(s) / APK(s) > Build APK(s)*.

An app that's built on another computer is signed with another key. Android
doesn't install it over one from the update page.

## Install on the phone

1. Copy `Talkpoint.apk` to the phone and open it. Allow installing from that
   source when asked.
2. Open Talkpoint and follow the five steps on screen. A helper does this once.
   - **Allow restricted settings** matters on Android 13 and later. Apps
     installed from a file can't be turned on in Accessibility until you go to
     *App info > ⋮ > Allow restricted settings*.
3. A small glass circle appears at the top in the middle, just under the status
   bar. Its eye opens wider while you talk: it is hearing you. When it
   recognises something, the circle opens into a big panel with your words and
   the answer, and shrinks again afterwards.

| The circle | Talkpoint is |
|---|---|
| Clear, the eye is open | awake |
| A touch of blue | listening |
| A touch of amber, the eye looks around | thinking |
| Dim, the eye is closed | asleep. Say `wake up` |
| Not there | not listening, the microphone is off |

Swipe the panel up to stop what's happening, tap it to put it away, hold it to
silence everything.

## Things to say

| Say | What happens |
|---|---|
| `tap Send`, `open the chat box`, `long press photo` | Finds it on screen by name and taps it |
| `open WhatsApp`, `open app camera` | Opens an installed app |
| `show numbers`, then `5` or `long press 5` | Numbers everything tappable |
| `show grid`, then `5` (repeat to zoom), then `tap` | For things with no name. `tap 5` taps a cell straight away |
| `show cursor`, `up`, `left a bit`, `down a lot`, `tap` | Aim by hand |
| `scroll down`, `scroll up a lot`, `swipe left` | Scrolls where the cursor is, or the middle |
| `go back`, `go home`, `recent apps`, `notifications`, `quick settings` | System buttons |
| `type see you at five`, `delete last word`, `clear text`, `send` | Typing into the text box |
| `answer call`, `hang up`, `volume up`, `lock phone`, `take screenshot` | Phone |
| `help`, `go to sleep`, `wake up`, `cancel` | Listening |
| `record action`, do it once, `stop recording and call it the usual` | Remembers what you did, step by step |
| `commit the usual` | Does it all again. `stop` ends it at any time |
| `set talkpoint as the digital assistant` | Opens Android's page for it. Then holding the power button calls Talkpoint |
| `show my recordings`, `delete the recording the usual` | What's been recorded |

## How it works

- `TalkService.java`: an accessibility service. That is the only way an
  Android app may read and touch other apps. It reads the screen's element
  tree (names, buttons, text boxes) instead of using OCR like the Windows
  version, which is faster and exact. Taps and swipes are sent as gestures.
- Speech uses the phone's own recognizer (`SpeechRecognizer`). On Android 12
  and later it uses the on-device recognizer when the offline language pack is
  downloaded, so nothing leaves the phone. Otherwise it uses Google's
  recognizer, which may need internet.
- `Overlay.java`: the see-through layer with numbers, grid and cursor. Black and
  white only, low opacity, with a thin dark halo on each white line so it reads
  on light and dark apps.
- `Island.java`: the glass circle at the top and the panel it opens into.
- `Locked.java`: while the phone is locked, only harmless commands work.
- `RecordMode.java`: records what you do and does it again. It remembers what a
  button is called and what's around it, not where it was, so it finds it again
  when the page has changed (`Scene.java`, `Replay.java`).

## Known limits (test these first)

- Listening restarts after each phrase. Some phones beep each time: turn on
  *Silence the listening beep* in the app.
- Talking continuously drains battery faster. Say `go to sleep` when resting.
- After a reboot, Android starts accessibility services only after the phone
  is unlocked once. A PIN or pattern can't be entered by voice; use Smart Lock
  or no lock for now.
- During a call the microphone may belong to the call, so commands might not
  be heard until it ends. `hang up` may not work on every phone.
- Some apps (games, maps, video, banking) draw their own screens and expose
  no names. Use the grid there.
