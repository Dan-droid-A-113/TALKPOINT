# Voice Mouse + Keyboard (offline, Windows)

Control your computer by talking to it normally. Say what you want to click,
like **"select the chat box"** or **"click send"**, and it finds that text on
screen and clicks it. Everything runs on your laptop and needs no internet
after setup.

- **Speech:** Whisper (faster-whisper) understands everything you say. On your
  NVIDIA GPU it uses `large-v3-turbo`, the most accurate model that stays fast
  (about 1 GB of video memory, not RAM). Without the GPU it uses `base.en` on
  the CPU. Silence and background noise are trimmed before recognition, quiet
  microphones are boosted, and repeated phrases are removed.
- **Typing** sends real Unicode characters, so Caps Lock or a stuck Shift key
  can never flip the capitals.
- **Reading the screen:** the OCR engine built into Windows finds the text you
  name. It is fast and needs no download. If it is unavailable, RapidOCR is used
  instead (slower, about 2 seconds per look).
- **Overlay:** a banner at the top shows the mode and what just happened. The
  dot on the left turns red while it hears you and yellow while it thinks.
  When a name matches several places, each one gets a numbered pink box. The
  overlay ignores clicks, never takes focus, and is hidden from screenshots.

## Setup

1. Install **Python 3.11 or newer** from python.org. Tick *Add python.exe to PATH*.
2. Double-click **setup.bat**. It installs the packages, asks about GPU support
   (say **Y**: about 1 GB, faster and more accurate), and downloads Whisper.
3. Double-click **run.bat**, wait for `Listening...`, and speak.

Updating from an earlier version? Just run **setup.bat** again. The old
`vosk-model-small-en-us-0.15` folder is no longer used and can be deleted.

If nothing is heard, check *Settings > Privacy & security > Microphone*.

## Clicking things by name

| Say | What happens |
|---|---|
| `select the chat box`, `click the message box`, `click the search bar` | Finds the input by its placeholder text ("Type a message", "Search"...) and clicks it |
| `click send`, `press the OK button`, `open Downloads` | Clicks that text |
| `double click Recycle Bin`, `right click report.pdf` | Double or right click on it |
| `go to Settings`, `hover over Help` | Moves the pointer there without clicking |
| `type hello there in the chat box` | Clicks the chat box, then types |
| just the name, like `Send` | Clicks it if it is clearly on screen |

If the name appears in several places, each match is numbered on screen. Say
`number 2` (or just `2`), or `cancel`. A short label such as a button beats the
same word inside a sentence.

If something has no text (an icon), use `grid`.

## Mouse

| Say | What happens |
|---|---|
| `up`, `move left`, `right a bit`, `down a lot` | Move a step |
| `go left`, `keep going up` ... `stop` | Glide until stopped |
| `click`, `double click`, `right click`, `middle click` | Click where the pointer is |
| `hold` ... `release` | Drag |
| `scroll down`, `scroll up a lot` | Scroll |
| `grid`, then a number (repeat to zoom) | Jump to that part of the screen |
| `faster` / `slower`, `center` | Step size, jump to the middle |

## Keys (any mode)

`copy`, `paste`, `cut`, `undo`, `redo`, `select all`, `save`, `new tab`,
`close tab`, `refresh`, `go back`, `go forward`, `scroll to top`,
`switch window`, `close window`, `show desktop`, `enter`, `tab`, `escape`,
`backspace`, `delete`, `page down`, `arrow up`, plus any combination such as
`control c`, `control shift t`, `alt tab`, `windows d`, `alt f4`, `press home`.

## Typing

Say `keyboard` (or `start typing`). Everything you say is typed where the
cursor is, with punctuation and capitals. Filler words like "um" are removed.

| Say | What happens |
|---|---|
| any sentence | Typed |
| `send it` | Presses Enter |
| `scratch that` | Removes the last thing typed |
| `type enter` | Types the word itself instead of pressing the key |
| `mouse mode` (or `stop typing`) | Back to commands |

## Other

`pause` / `resume`, and `quit` (or Ctrl+C in the window).

## Settings (config.ini)

`config.ini` is created next to `voice_mouse.py` on the first run. Edit it,
save, and restart `run.bat`.

| Setting | What it does |
|---|---|
| `model` | `auto` (best for your hardware), or pick one: `tiny.en`, `base.en`, `small.en`, `medium.en`, `large-v3-turbo`, `large-v3`. Bigger = more accurate, slower |
| `device` | `auto`, `cuda` (GPU) or `cpu` |
| `vocabulary` | Names and words you say often, comma separated, so Whisper spells them right |
| `typing_pause` | Seconds of silence that end a sentence when typing. Raise it if sentences get cut in half |
| `command_pause` | Same for commands. Lower = snappier |
| `[microphone] device` | Part of a mic's name, e.g. `Headset`. Blank = Windows default. The mic in use is printed at startup |
| `min_level` | Loudness needed to count as speech. Each line in the console shows your level and the background level to help you set it |
| `ocr_scale`, `match_threshold` | Screen reading: enlarge small text / how strict name matching is |

## Tips

- Say one instruction, then pause. It acts when you stop talking.
- Keep the black console window small or minimized. Its log is ignored when
  looking for things, but it can cover what you want to click.
- Speak whole sentences when typing. Whisper is much more accurate with
  context than with two or three words.
- A headset or a mic close to your mouth helps more than any setting.
- If small text isn't found, raise `ocr_scale` to `2`. If wrong things get
  clicked, raise `match_threshold` (for example `0.85`).
- Safety: moving the pointer into a screen corner stops all mouse and key
  actions. Set `SHOW_OVERLAY = False` to hide the overlay.
