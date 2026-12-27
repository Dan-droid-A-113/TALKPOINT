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
3. A small circle of clear glass at the top shows that Talkpoint is there.
   What it heard and did is written on the same glass, in a small capsule.
   With `turn on the dynamic island` it opens into a big panel instead, and
   `go back to the capsule` keeps it small again. `set the glass to 70 percent`
   makes it more see-through.

The circle has an eye. It's open while Talkpoint is awake, opens wider with
your voice, looks around while it's thinking, and is closed when it's asleep
(`wake up`). With the microphone off there's no circle.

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
| `type see you at five`, `delete last word`, `clear text`, `send` | Typing into the text box. After `type…` just talk on, whole paragraphs. One tongue click or `stop typing` ends it |
| `zoom in`, `zoom out a lot`, `zoom in on the top left`, then `more` or `too much` | Photos, maps, web pages |
| `select the last 5 messages`, `select the latest 3 photos`, `select the videos`, `two more`, `forward them to Dad` | Selects them one by one, and asks before anything is sent or deleted |
| `look at the screen` | Says what's there and puts numbers on it, also on what Android doesn't list |
| `pair the TV`, `pair the fan`, then `TV volume up 5`, `channel 205`, `turn off the TV`, `fan speed 3` | On phones with an infrared light: the phone is the remote |
| `pair my laptop` once, then `open WhatsApp on my laptop`, `laptop, open Spotify`, `volume up on my laptop` | The laptop does it. This needs the folder [`link`](../link/README.md) on the laptop |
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
- `Island.java`: the glass circle at the top, and the small capsule or the
  panel it opens into. `Lens.java` bends the page at its edge.
- `BelowPage.java`: buttons further down the page. Android lists them before
  they can be seen, so `tap submit` works without scrolling there first.
- `WebTap.java`: what's in a web page is touched like with a finger. Android's
  own click isn't always noticed there.
- `MediaFilter.java`: while something plays on the phone's own speaker, Talkpoint
  listens like in a phone call, where that sound is taken out of the microphone.
- `Locked.java`: while the phone is locked, only harmless commands work.
- `RecordMode.java`: records what you do and does it again. It remembers what a
  button is called and what's around it, not where it was, so it finds it again
  when the page has changed (`Scene.java`, `Replay.java`).
- `RemoteControl.java`: the infrared light. `assets/remotes.txt` has the codes
  of 65 TVs and 29 fans.
- `Where.java`: which device a sentence is for, this phone or a paired laptop.
  `Laptop.java` asks the laptop, over the cable or encrypted over Wi-Fi.
- `ControlsActivity.java`: the page that opens with the icon, as tiles on the
  grid of a home screen. `Page.java` has the pieces all pages are made of, and
  `Look.java` the colours and what's drawn.
- What comes from others, and under which licence, is in
  `app/src/main/assets/licences.txt`.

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
