"""
Voice Mouse + Keyboard - control the computer with natural speech.

Fully offline once set up.
  * Whisper (faster-whisper) understands everything you say: commands, the
    names of things on screen, and dictation. It runs on the NVIDIA GPU when
    available, otherwise on the CPU.
  * Screen OCR finds things by their text: "select the chat box", "click send",
    "double click Downloads". Uses the OCR engine built into Windows (fast,
    no download); RapidOCR is the fallback.
  * A see-through, click-through overlay shows the mode, matches and the grid.

Run:  python voice_mouse.py
Stop: say "quit", or press Ctrl+C in this window.
"""

import asyncio
import ctypes
import glob
import os
import queue
import re
import sys
import threading
import time
from difflib import SequenceMatcher

# Make this process DPI-aware before anything reads screen sizes, so the
# overlay, the screenshots and PyAutoGUI all agree on pixel coordinates.
if sys.platform == "win32":
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(2)
    except Exception:
        try:
            ctypes.windll.user32.SetProcessDPIAware()
        except Exception:
            pass

import numpy as np
import pyautogui
import sounddevice as sd

# ---------------------------------------------------------------- settings
HERE = os.path.dirname(os.path.abspath(__file__))
WHISPER_DIR = os.path.join(HERE, "whisper-models")
CONFIG_PATH = os.path.join(HERE, "config.ini")

# The settings people are likely to change live in config.ini (created on the
# first run). Edit it, save, and restart run.bat.
DEFAULT_CONFIG = """; Voice Mouse settings. Edit, save, then restart run.bat.

[speech]
; Whisper model. auto = large-v3-turbo on the GPU (best), base.en on the CPU.
; From fastest to most accurate: tiny.en, base.en, small.en, medium.en,
; large-v3-turbo, large-v3
; GPU memory: small.en ~0.6 GB, large-v3-turbo ~1 GB, medium.en ~1.5 GB, large-v3 ~2 GB
model = auto
; auto, cuda (NVIDIA GPU) or cpu
device = auto
; Names and words you say often, comma separated. Helps Whisper spell them.
vocabulary = Voice Mouse, mouse mode, keyboard, Claude, ChatGPT, WhatsApp, Chrome
; Seconds of silence that end a sentence while typing (longer = fewer cut-off sentences)
typing_pause = 0.9
; Seconds of silence that end a command (shorter = snappier)
command_pause = 0.5

[microphone]
; Blank = the Windows default mic. Or part of a name listed at startup, e.g. Headset
device =
; Sounds quieter than this are ignored. Raise it in a noisy room, lower it if
; quiet speech is missed. The console shows your level when you speak.
min_level = 150

[screen]
; Enlarge screenshots before reading them (helps small text)
ocr_scale = 1.5
; How closely spoken names must match screen text, 0 to 1
match_threshold = 0.78
"""


def load_config():
    import configparser
    if not os.path.exists(CONFIG_PATH):
        with open(CONFIG_PATH, "w", encoding="utf-8") as f:
            f.write(DEFAULT_CONFIG)
    c = configparser.ConfigParser(inline_comment_prefixes=(";", "#"))
    c.read_string(DEFAULT_CONFIG)
    c.read(CONFIG_PATH, encoding="utf-8")
    return c


CFG = load_config()
SPEECH_MODEL = CFG.get("speech", "model").strip() or "auto"
SPEECH_DEVICE = CFG.get("speech", "device").strip() or "auto"
VOCABULARY = CFG.get("speech", "vocabulary").strip()
TYPING_PAUSE_MS = int(CFG.getfloat("speech", "typing_pause") * 1000)
COMMAND_PAUSE_MS = int(CFG.getfloat("speech", "command_pause") * 1000)
MIC_DEVICE = CFG.get("microphone", "device").strip()
VAD_MIN_LEVEL = CFG.getfloat("microphone", "min_level")
OCR_SCALE = CFG.getfloat("screen", "ocr_scale")
MATCH_THRESHOLD = CFG.getfloat("screen", "match_threshold")
MAX_CHOICES = 9          # numbered matches shown when a name is ambiguous

SAMPLE_RATE = 16000
FRAME = 480                    # 30 ms audio frames for speech detection
VAD_START_FRAMES = 3           # ~90 ms of voice starts a phrase
VAD_NOISE_FACTOR = 3.0         # voice must be this much louder than background
MAX_PHRASE_S = 20

STEP_SIZES = [20, 50, 100, 200, 400]   # pixels per single "left"/"right"/...
GLIDE_SPEEDS = [3, 6, 10, 16, 24]      # pixels per tick while gliding ("go left")
GLIDE_TICK = 0.015
SCROLL_AMOUNT = 5
SHOW_OVERLAY = True

pyautogui.PAUSE = 0
pyautogui.FAILSAFE = True    # slam the mouse into a screen corner to abort

# Short hint that nudges Whisper towards command words in mouse mode.
COMMAND_PROMPT = ("Commands: click, double click, right click, scroll down, "
                  "go left, stop, grid, keyboard, mouse mode, select the chat box, click send.")

# ---------------------------------------------------------------- vocabulary
DIRECTIONS = {"up": (0, -1), "down": (0, 1), "left": (-1, 0), "right": (1, 0)}
NUMBER_WORDS = {"zero": 0, "one": 1, "two": 2, "three": 3, "four": 4, "five": 5,
                "six": 6, "seven": 7, "eight": 8, "nine": 9, "ten": 10,
                "won": 1, "to": 2, "too": 2, "for": 4, "ate": 8}
DIGITS = {"zero": "0", "one": "1", "two": "2", "three": "3", "four": "4",
          "five": "5", "six": "6", "seven": "7", "eight": "8", "nine": "9",
          **{str(n): str(n) for n in range(10)}}

MODIFIERS = {"control": "ctrl", "alt": "alt", "shift": "shift", "windows": "win"}
LETTERS = {c: c for c in "abcdefghijklmnopqrstuvwxyz"}
NATO = {"alpha": "a", "bravo": "b", "charlie": "c", "delta": "d", "echo": "e",
        "foxtrot": "f", "golf": "g", "hotel": "h", "india": "i", "juliet": "j",
        "kilo": "k", "lima": "l", "mike": "m", "november": "n", "oscar": "o",
        "papa": "p", "quebec": "q", "romeo": "r", "sierra": "s", "tango": "t",
        "uniform": "u", "victor": "v", "whiskey": "w", "xray": "x",
        "yankee": "y", "zulu": "z"}
_F = [("one", 1), ("two", 2), ("three", 3), ("four", 4), ("five", 5), ("six", 6),
      ("seven", 7), ("eight", 8), ("nine", 9), ("ten", 10), ("eleven", 11), ("twelve", 12)]
FKEYS = {f"f {w}": f"f{n}" for w, n in _F}
FKEYS.update({f"f{n}": f"f{n}" for n in range(1, 13)})
FKEYS.update({f"f {n}": f"f{n}" for n in range(1, 13)})

STANDALONE_KEYS = {
    "enter": "enter", "new line": "enter", "tab": "tab", "escape": "esc",
    "back space": "backspace", "backspace": "backspace", "delete": "delete",
    "arrow up": "up", "arrow down": "down", "arrow left": "left",
    "arrow right": "right", "page up": "pageup", "page down": "pagedown",
}
OTHER_KEYS = {"home": "home", "end": "end", "space": "space",
              "insert": "insert", "caps lock": "capslock",
              "print screen": "printscreen", **FKEYS}
NAMED_KEYS = {**STANDALONE_KEYS, **OTHER_KEYS}

ACTIONS = {
    "copy": ["ctrl", "c"], "paste": ["ctrl", "v"], "cut": ["ctrl", "x"],
    "undo": ["ctrl", "z"], "redo": ["ctrl", "y"], "select all": ["ctrl", "a"],
    "save": ["ctrl", "s"], "delete word": ["ctrl", "backspace"],
    "switch window": ["alt", "tab"], "close window": ["alt", "f4"],
    "new tab": ["ctrl", "t"], "close tab": ["ctrl", "w"], "refresh": ["f5"],
    "go back": ["alt", "left"], "go forward": ["alt", "right"],
    "scroll to top": ["ctrl", "home"], "scroll to bottom": ["ctrl", "end"],
    "show desktop": ["win", "d"],
}

SOUND_ALIKES = {
    "ay": "a", "be": "b", "bee": "b", "see": "c", "sea": "c", "si": "c",
    "dee": "d", "ef": "f", "gee": "g", "eye": "i", "jay": "j", "kay": "k",
    "el": "l", "em": "m", "en": "n", "oh": "o", "pee": "p", "cue": "q",
    "queue": "q", "are": "r", "our": "r", "ess": "s", "tea": "t", "tee": "t",
    "you": "u", "vee": "v", "we": "v", "ex": "x", "why": "y", "zee": "z",
    "zed": "z", "double you": "w", "to": "2", "too": "2", "for": "4",
    "won": "1", "ate": "8",
}
MODIFIER_ALIKES = {"controls": "ctrl", "all": "alt", "old": "alt", "window": "win"}

PUNCTUATION = {"period": ".", "full stop": ".", "comma": ",",
               "question mark": "?", "exclamation mark": "!",
               "exclamation point": "!", "colon": ":", "semicolon": ";"}
FILLERS = r"\b(um+|uh+|erm|er|ah+|hmm+)\b[,.]?\s*"
HALLUCINATIONS = {"thank you", "thanks for watching", "you", "bye",
                  "thank you for watching", "so", "okay", "the", "uh", "um"}

EXIT_KEYBOARD = {"mouse mode", "mouse", "stop keyboard", "exit keyboard",
                 "stop typing", "stop dictation", "command mode", "commands"}
ENTER_KEYBOARD = {"keyboard", "keyboard mode", "typing mode", "start typing",
                  "dictation", "dictation mode", "start dictation"}

# What people call a UI element vs. the text it usually shows.
ALIASES = {
    "chat box": ["type a message", "message", "send a message", "write a message",
                 "ask anything", "message chatgpt", "reply", "how can i help",
                 "chat"],
    "message box": ["type a message", "message", "write a message", "send a message"],
    "search box": ["search", "type here to search", "search or type", "find"],
    "search bar": ["search", "type here to search", "search or type", "find"],
    "address bar": ["search google or type a url", "search or type web address",
                    "search or enter address", "address"],
    "comment box": ["add a comment", "write a comment", "comment"],
    "text box": ["type", "enter", "write"],
}
ALIASES["chat"] = ALIASES["chat box"]
ALIASES["message field"] = ALIASES["message box"]
ALIASES["search"] = ALIASES["search box"]
# Text this program shows itself (console log, banner): never a click target.
OWN_TEXT = ("heard", "not a command", "couldnt find", "matches for", "say a number",
            "reading the screen", "speech whisper", "screen reading")
GENERIC_NOUNS = {"button", "box", "field", "bar", "link", "tab", "icon", "menu",
                 "option", "input", "item", "text", "area", "section", "label"}

TARGET_VERBS = [  # (spoken verb, action)
    ("double click", "double"), ("right click", "right"), ("left click", "click"),
    ("click", "click"), ("select", "click"), ("open", "click"), ("press", "click"),
    ("tap", "click"), ("hit", "click"), ("choose", "click"), ("pick", "click"),
    ("focus", "click"), ("go to", "move"), ("move to", "move"),
    ("point to", "move"), ("point at", "move"), ("hover over", "move"),
    ("hover", "move"), ("find", "move"), ("show me", "move"), ("where is", "move"),
]


def normalize(text):
    """Lower-case, spell out symbols and drop punctuation: 'Ctrl+C.' -> 'control c'."""
    t = text.lower()
    t = re.sub(r"\bctrl\b", "control", t)
    t = re.sub(r"\bwin\b", "windows", t)
    t = t.replace("+", " ").replace("-", " ").replace("'", "")
    t = re.sub(r"[^a-z0-9 ]", " ", t)
    return " ".join(t.split())


def strip_politeness(t):
    t = re.sub(r"^(please|can you|could you|would you|now|okay|ok|and|then|hey)\s+", "", t)
    t = re.sub(r"^(please|can you|could you|would you)\s+", "", t)
    t = re.sub(r"\s+(please|for me|now|thanks|thank you)$", "", t)
    return t


def spoken_number(t):
    """'3', 'three', 'number three', 'option 3' -> 3, else None."""
    t = re.sub(r"^(number|option|choice|pick|select|click|go to)\s+", "", t)
    t = re.sub(r"\s+(please)$", "", t)
    if t.isdigit():
        return int(t)
    return NUMBER_WORDS.get(t)


def key_name(words, loose=False):
    if words in NAMED_KEYS:
        return NAMED_KEYS[words]
    if words in LETTERS:
        return words
    if words.replace(" ", "") in NATO:
        return NATO[words.replace(" ", "")]
    if words in DIGITS:
        return DIGITS[words]
    if loose and words in SOUND_ALIKES:
        return SOUND_ALIKES[words]
    return None


def parse_keys(text, loose=True):
    """Return a list of keys for a spoken shortcut, or None."""
    t = re.sub(r"\s+(that|it|this)$", "", text)
    if t in ACTIONS:
        return ACTIONS[t]
    if text in STANDALONE_KEYS:
        return [STANDALONE_KEYS[text]]
    words = text.split()
    if words and words[0] in ("press", "hit"):
        k = key_name(" ".join(words[1:]), loose)
        if k:
            return [k]
        words = words[1:]
    mods = []
    while words and (words[0] in MODIFIERS or (loose and words[0] in MODIFIER_ALIKES)):
        w = words.pop(0)
        mods.append(MODIFIERS.get(w) or MODIFIER_ALIKES[w])
    if not mods or not words:
        return None
    k = key_name(" ".join(words), loose)
    return mods + [k] if k else None


def describe(keys):
    return "+".join(k.upper() if len(k) == 1 else k.capitalize() for k in keys)


# ---------------------------------------------------------------- matching screen text
def query_variants(q):
    """'the send button' -> [('send button',1.0), ('send',0.97)]; aliases for 'chat box'."""
    q = re.sub(r"^(the|a|an|on|at|to|in|into)\s+", "", q)
    q = re.sub(r"^(the|a|an)\s+", "", q)
    out = [(q, 1.0)]
    words = q.split()
    if len(words) > 1 and words[-1] in GENERIC_NOUNS:
        out.append((" ".join(words[:-1]), 0.97))
    for key, texts in ALIASES.items():
        if q == key or q == key + "es" or q == key + "s":
            out += [(t, 0.95) for t in texts]
    return out


def match_targets(query, lines, threshold=MATCH_THRESHOLD):
    """Find screen text that matches the spoken query.

    lines: [[(word, (x, y, w, h)), ...], ...] from OCR, in screen pixels.
    Returns [(score, text, (x, y, w, h))], best first, overlaps removed."""
    found = []
    for variant, weight in query_variants(query):
        qn = variant.split()
        if not qn:
            continue
        qs = " ".join(qn)
        for line in lines:
            norm_words = [normalize(w) for w, _ in line]
            n = len(norm_words)
            for size in range(max(1, len(qn) - 1), len(qn) + 2):
                for i in range(0, n - size + 1):
                    span = " ".join(w for w in norm_words[i:i + size] if w)
                    if not span:
                        continue
                    score = SequenceMatcher(None, qs, span).ratio()
                    if score < threshold:
                        continue
                    rects = [r for _, r in line[i:i + size]]
                    x1 = min(r[0] for r in rects)
                    y1 = min(r[1] for r in rects)
                    x2 = max(r[0] + r[2] for r in rects)
                    y2 = max(r[1] + r[3] for r in rects)
                    text = " ".join(w for w, _ in line[i:i + size])
                    # a label that is the whole line (a button, a menu item) beats the
                    # same word inside a sentence
                    bonus = 0.15 if size == n else 0.0
                    found.append((score * weight + bonus, text, (x1, y1, x2 - x1, y2 - y1)))
    found.sort(key=lambda f: -f[0])
    kept = []
    for f in found:
        if all(_overlap(f[2], k[2]) < 0.3 for k in kept):
            kept.append(f)
    return kept


def _overlap(a, b):
    ax2, ay2, bx2, by2 = a[0] + a[2], a[1] + a[3], b[0] + b[2], b[1] + b[3]
    iw = max(0, min(ax2, bx2) - max(a[0], b[0]))
    ih = max(0, min(ay2, by2) - max(a[1], b[1]))
    inter = iw * ih
    small = min(a[2] * a[3], b[2] * b[3]) or 1
    return inter / small


# ---------------------------------------------------------------- OCR engines
class WindowsOCR:
    """The OCR engine built into Windows 10/11. Fast, and needs no download."""

    name = "Windows OCR"

    def __init__(self):
        from winrt.windows.graphics.imaging import BitmapPixelFormat, SoftwareBitmap
        from winrt.windows.media.ocr import OcrEngine
        from winrt.windows.storage.streams import DataWriter
        self.engine = OcrEngine.try_create_from_user_profile_languages()
        if self.engine is None:
            raise RuntimeError("no OCR language pack installed")
        try:
            self.max_dim = int(OcrEngine.max_image_dimension)
        except Exception:
            self.max_dim = 4000
        self.SoftwareBitmap, self.fmt, self.DataWriter = SoftwareBitmap, BitmapPixelFormat, DataWriter

    async def _recognize(self, bmp):
        return await self.engine.recognize_async(bmp)

    def read(self, img):
        rgba = img.convert("RGBA")
        data = rgba.tobytes()
        try:
            src = data                                  # pywinrt 3+: any bytes buffer
            bmp = self.SoftwareBitmap.create_copy_from_buffer(
                src, self.fmt.RGBA8, rgba.width, rgba.height)
        except TypeError:                               # older pywinrt: via DataWriter
            writer = self.DataWriter()
            writer.write_bytes(data)
            bmp = self.SoftwareBitmap.create_copy_from_buffer(
                writer.detach_buffer(), self.fmt.RGBA8, rgba.width, rgba.height)
        result = asyncio.run(self._recognize(bmp))
        lines = []
        for line in result.lines:
            words = []
            for w in line.words:
                r = w.bounding_rect
                words.append((w.text, (r.x, r.y, r.width, r.height)))
            if words:
                lines.append(words)
        return lines


class RapidOCREngine:
    """Fallback: RapidOCR (ONNX models, CPU)."""

    name = "RapidOCR"
    max_dim = 4000

    def __init__(self):
        from rapidocr_onnxruntime import RapidOCR
        self.engine = RapidOCR()

    def read(self, img):
        result, _ = self.engine(np.array(img.convert("RGB"))[:, :, ::-1])
        lines = []
        for box, text, _score in result or []:
            xs, ys = [p[0] for p in box], [p[1] for p in box]
            x1, y1, x2, y2 = min(xs), min(ys), max(xs), max(ys)
            # RapidOCR gives one box per line: share its width out per word
            words, pos = [], 0
            total = max(1, len(text))
            for m in re.finditer(r"\S+", text):
                wx1 = x1 + (x2 - x1) * m.start() / total
                wx2 = x1 + (x2 - x1) * m.end() / total
                words.append((m.group(), (wx1, y1, wx2 - wx1, y2 - y1)))
            if words:
                lines.append(words)
        return lines


class ScreenReader:
    def __init__(self):
        self.engine = None
        errors = []
        for cls in (WindowsOCR, RapidOCREngine):
            try:
                self.engine = cls()
                break
            except Exception as e:
                errors.append(f"{cls.name}: {e}")
        if self.engine is None:
            raise RuntimeError("; ".join(errors))
        self.name = self.engine.name

    def read_screen(self):
        import mss
        from PIL import Image
        with mss.mss() as s:
            mon = s.monitors[1]                       # primary screen
            shot = s.grab(mon)
        img = Image.frombytes("RGB", shot.size, shot.bgra, "raw", "BGRX")
        scale = min(OCR_SCALE, self.engine.max_dim / max(img.size))
        if abs(scale - 1) > 0.01:
            img = img.resize((int(img.width * scale), int(img.height * scale)),
                             Image.LANCZOS)
        lines = self.engine.read(img)
        ox, oy = mon["left"], mon["top"]
        return [[(w, (ox + r[0] / scale, oy + r[1] / scale, r[2] / scale, r[3] / scale))
                 for w, r in line] for line in lines]

    def find(self, query, exclude=()):
        lines = [l for l in self.read_screen()
                 if not any(m in normalize(" ".join(w for w, _ in l)) for m in OWN_TEXT)]
        out = []
        for m in match_targets(query, lines):
            x, y, w, h = m[2]
            cx, cy = x + w / 2, y + h / 2
            if not any(ex[0] <= cx <= ex[2] and ex[1] <= cy <= ex[3] for ex in exclude):
                out.append(m)
        return out


def console_rect():
    """Screen rectangle of this program's own console window (to ignore it)."""
    if sys.platform != "win32":
        return None
    try:
        hwnd = ctypes.windll.kernel32.GetConsoleWindow()
        if not hwnd or ctypes.windll.user32.IsIconic(hwnd):
            return None
        r = (ctypes.c_long * 4)()
        ctypes.windll.user32.GetWindowRect(hwnd, r)
        return tuple(r) if r[2] - r[0] > 50 else None
    except Exception:
        return None


# ---------------------------------------------------------------- Whisper
def _add_nvidia_dlls():
    """Let ctranslate2 find cuBLAS/cuDNN installed by setup.bat (pip 'nvidia-*').

    Returns True when both are present. Without them ctranslate2 would abort
    the whole program on the GPU, so the GPU is only tried when True."""
    if sys.platform != "win32":
        return True
    for base in sys.path:
        for d in glob.glob(os.path.join(base, "nvidia", "*", "bin")):
            try:
                os.add_dll_directory(d)
            except OSError:
                pass
            os.environ["PATH"] = d + os.pathsep + os.environ["PATH"]
    dirs = os.environ["PATH"].split(os.pathsep)
    have = lambda pat: any(glob.glob(os.path.join(d, pat)) for d in dirs if d)
    return have("cublas64_12.dll") and have("cudnn_ops64_9.dll")


class SpeechEngine:
    """Turns one spoken phrase (16 kHz int16 audio) into text with Whisper."""

    def __init__(self):
        gpu_libs = _add_nvidia_dlls()
        from faster_whisper import WhisperModel
        if SPEECH_MODEL == "auto":
            gpu = [("large-v3-turbo", "int8_float16"), ("small.en", "float16")]
            cpu = [("base.en", "int8")]
        else:
            gpu = [(SPEECH_MODEL, "float16"), (SPEECH_MODEL, "int8_float16")]
            cpu = [(SPEECH_MODEL, "int8")]
        try:
            import ctranslate2
            has_gpu = gpu_libs and ctranslate2.get_cuda_device_count() > 0
        except Exception:
            has_gpu = False
        attempts = []
        if has_gpu and SPEECH_DEVICE in ("auto", "cuda"):
            attempts += [("cuda", n, c) for n, c in gpu]
        if SPEECH_DEVICE in ("auto", "cpu") or not attempts:
            attempts += [("cpu", n, c) for n, c in cpu]
        last_err = None
        self.model = None
        for device, name, ctype in attempts:
            try:
                self.model = WhisperModel(name, device=device, compute_type=ctype,
                                          download_root=WHISPER_DIR)
                self.beam = 5 if device == "cuda" else 2
                self._run(np.zeros(SAMPLE_RATE, dtype=np.float32), None)  # warm-up
                self.device = f"{name} on {device.upper()}"
                return
            except Exception as e:     # e.g. not enough GPU memory -> try the next one
                print(f"  ({name} on {device} failed: {str(e)[:120]})")
                self.model = None
                last_err = e
        raise RuntimeError(f"could not load Whisper: {last_err}")

    def _run(self, audio, prompt):
        segments, _ = self.model.transcribe(
            audio, language="en", beam_size=self.beam,
            # Silero voice detection trims silence and noise before decoding,
            # which is where most made-up and repeated words come from
            vad_filter=True,
            vad_parameters={"min_silence_duration_ms": 300, "speech_pad_ms": 200},
            condition_on_previous_text=False, without_timestamps=True,
            no_speech_threshold=0.6, log_prob_threshold=-1.0,
            compression_ratio_threshold=2.2, initial_prompt=prompt)
        return list(segments)

    def transcribe(self, pcm, prompt=None):
        audio = clean_audio(np.frombuffer(pcm, dtype=np.int16))
        pad = np.zeros(int(0.25 * SAMPLE_RATE), dtype=np.float32)
        audio = np.concatenate([pad, audio, pad])
        parts = [s.text for s in self._run(audio, prompt)
                 if s.no_speech_prob < 0.6 and s.avg_logprob > -1.0]
        return collapse_repeats(" ".join(p.strip() for p in parts).strip())


def clean_audio(pcm16):
    """int16 -> float32, remove DC offset, and lift quiet microphones."""
    a = pcm16.astype(np.float32) / 32768.0
    a -= a.mean()
    peak = float(np.percentile(np.abs(a), 99.5)) if a.size else 0.0
    if 1e-4 < peak < 0.3:
        a *= min(8.0, 0.3 / peak)          # boost quiet speech, at most 8x
    return np.clip(a, -1.0, 1.0)


def collapse_repeats(text):
    """Remove Whisper's decoding loops: repeated sentences ('Thank you. Thank
    you.'), a short sentence that just echoes the end of the one before
    ('my wise. Wise.'), and a word repeated 3+ times ('the the the')."""
    out = []
    for sent in re.split(r"(?<=[.!?])\s+", text):
        ns = normalize(sent)
        if not ns:
            continue
        if out:
            prev = normalize(out[-1])
            if ns == prev or (len(ns.split()) <= 3 and prev.endswith(" " + ns)):
                continue
        out.append(sent)
    words, run = [], 0
    for w in " ".join(out).split():
        if words and normalize(w) and normalize(w) == normalize(words[-1]):
            run += 1
            if run >= 2:                       # third copy: a loop, drop the extras
                if run == 2:
                    words.pop()
                continue
        else:
            run = 0
        words.append(w)
    return " ".join(words)


# ---------------------------------------------------------------- typing
def type_unicode(text):
    """Type text as Unicode characters (SendInput KEYEVENTF_UNICODE).

    Unlike simulated key presses this never depends on Caps Lock, Shift or the
    keyboard layout, so 'Hello' always arrives as 'Hello'."""
    if sys.platform != "win32":
        pyautogui.write(text)
        return
    from ctypes import wintypes

    class KEYBDINPUT(ctypes.Structure):
        _fields_ = [("wVk", wintypes.WORD), ("wScan", wintypes.WORD),
                    ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD),
                    ("dwExtraInfo", ctypes.c_size_t)]

    class MOUSEINPUT(ctypes.Structure):
        _fields_ = [("dx", wintypes.LONG), ("dy", wintypes.LONG),
                    ("mouseData", wintypes.DWORD), ("dwFlags", wintypes.DWORD),
                    ("time", wintypes.DWORD), ("dwExtraInfo", ctypes.c_size_t)]

    class _U(ctypes.Union):
        _fields_ = [("ki", KEYBDINPUT), ("mi", MOUSEINPUT)]

    class INPUT(ctypes.Structure):
        _fields_ = [("type", wintypes.DWORD), ("u", _U)]

    KEYEVENTF_KEYUP, KEYEVENTF_UNICODE = 0x0002, 0x0004
    units = []
    for ch in text:
        if ch == "\n":
            pyautogui.press("enter")
            continue
        b = ch.encode("utf-16-le")
        units += [int.from_bytes(b[i:i + 2], "little") for i in range(0, len(b), 2)]
    for start in range(0, len(units), 40):        # small batches: some apps drop floods
        chunk = units[start:start + 40]
        arr = (INPUT * (2 * len(chunk)))()
        for i, u in enumerate(chunk):
            for j, flags in enumerate((KEYEVENTF_UNICODE, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP)):
                arr[2 * i + j].type = 1                         # INPUT_KEYBOARD
                arr[2 * i + j].u.ki = KEYBDINPUT(0, u, flags, 0, 0)
        ctypes.windll.user32.SendInput(len(arr), arr, ctypes.sizeof(INPUT))
        time.sleep(0.005)


# ---------------------------------------------------------------- the controller
class VoiceControl:
    def __init__(self, mouse=pyautogui, screen=None, write=type_unicode):
        self.mouse = mouse
        self.write = write             # types text; Unicode so Caps Lock can't flip it
        self.context = ""              # recent typed text, helps Whisper continue sentences
        self.screen = screen           # ScreenReader, or None if OCR unavailable
        self.mode = "mouse"            # "mouse" or "keyboard"
        self.speed = 2
        self.glide = (0, 0)
        self.grid = None               # (x, y, w, h) while in grid mode
        self.grid_path = []
        self.choices = []              # [(score, text, rect)] waiting for "number N"
        self.pending = None            # action to apply to the chosen match
        self.paused = False
        self.running = True
        self.status = "Say a command"
        self.activity = "idle"         # idle / hearing / thinking (for the overlay)
        self.last_typed = ""
        self.banner_rect = None        # set by the overlay, ignored by OCR

    def handle(self, text):
        norm = strip_politeness(normalize(text))
        if not norm or norm in HALLUCINATIONS:
            return None
        if self.paused:
            if norm in ("resume", "wake up", "start listening", "unpause"):
                self.paused = False
                return self._say("Listening again")
            return None
        if norm in ("pause", "stop listening", "go to sleep"):
            self.glide = (0, 0)
            self.paused = True
            return self._say("Paused. Say 'resume'")
        msg = (self._keyboard(text, norm) if self.mode == "keyboard"
               else self._mouse_cmd(norm))
        return self._say(msg) if msg else None

    def _say(self, msg):
        self.status = msg
        return msg

    def _press(self, keys):
        if len(keys) == 1:
            self.mouse.press(keys[0])
        else:
            self.mouse.hotkey(*keys)
        return f"Pressed {describe(keys)}"

    # ----- keyboard mode
    def _keyboard(self, text, norm):
        if norm in EXIT_KEYBOARD or (len(norm.split()) <= 3 and max(
                SequenceMatcher(None, norm, e).ratio() for e in EXIT_KEYBOARD) >= 0.8):
            self.mode = "mouse"         # also catches near misses like "mouse more"
            return "Mouse mode"
        if norm in ("scratch that", "delete that", "undo that"):
            n = len(self.last_typed)
            if n:
                self.mouse.press("backspace", presses=n)
            self.last_typed = ""
            return f"Removed {n} characters"
        if norm in ("send it", "send message", "send that", "submit"):
            self.last_typed = ""
            return self._press(["enter"])
        if norm.startswith("type "):
            return self._type(re.sub(r"(?i)^\W*type\W+", "", text).rstrip("."), literal=True)
        keys = parse_keys(norm)
        if keys:
            self.last_typed = ""
            return self._press(keys)
        return self._type(text)

    def _type(self, text, literal=False):
        if not literal:
            text = re.sub(FILLERS, "", text, flags=re.I)
            for spoken, sym in sorted(PUNCTUATION.items(), key=lambda p: -len(p[0])):
                text = re.sub(rf"[\s,.]*\b{spoken}\b[.,!?]?", sym, text, flags=re.I)
            text = re.sub(r"\bi\b", "I", text)
        out = " ".join(text.split())
        if not out:
            return None
        if out[0] in ".,?!:;" and self.last_typed.endswith(" "):
            self.mouse.press("backspace")
        out += " "
        self.write(out)
        self.last_typed = out
        self.context = (self.context + out)[-200:]
        return f"Typed: {out.strip()}"

    # ----- mouse mode
    def _mouse_cmd(self, t):
        # 1. waiting for a number: a list of matches, or the grid
        if self.choices:
            n = spoken_number(t)
            if n and 1 <= n <= len(self.choices):
                choice = self.choices[n - 1]
                action, self.choices, self.pending = self.pending, [], None
                return self._act_on(choice, action)
            if t in ("cancel", "never mind", "none", "no", "stop", "clear"):
                self.choices, self.pending = [], None
                return "Cancelled"
            self.choices, self.pending = [], None      # anything else: move on
        if self.grid:
            n = spoken_number(t)
            if n and 1 <= n <= 9:
                return self._grid_pick(n)
            if t != "grid":
                self.grid, self.grid_path = None, []

        # 2. fixed commands
        if t in ("quit", "exit", "quit program", "close voice mouse"):
            self.glide = (0, 0)
            self.running = False
            return "Bye"
        if t in ENTER_KEYBOARD:
            self.glide = (0, 0)
            self.mode = "keyboard"
            self.last_typed = ""
            return "Speak to type. Say 'mouse mode' to go back"
        if t in ("stop", "stop moving", "halt", "freeze"):
            self.glide = (0, 0)
            return "Stopped"
        if t in ("grid", "show grid", "show the grid"):
            w, h = self.mouse.size()
            self.glide = (0, 0)
            self.grid, self.grid_path = (0, 0, w, h), []
            return "Say a number"
        if t in ("center", "centre", "go to center", "middle of the screen"):
            w, h = self.mouse.size()
            self.glide = (0, 0)
            self.mouse.moveTo(w // 2, h // 2)
            return "Centered"
        if t in ("faster", "speed up", "bigger steps"):
            self.speed = min(self.speed + 1, len(STEP_SIZES) - 1)
            return f"Speed {self.speed + 1}/{len(STEP_SIZES)}"
        if t in ("slower", "slow down", "smaller steps"):
            self.speed = max(self.speed - 1, 0)
            return f"Speed {self.speed + 1}/{len(STEP_SIZES)}"

        m = re.fullmatch(r"(?:move |go )?(up|down|left|right)(?: a (bit|little|lot))?", t)
        if m and not t.startswith("go ") or (m and m.group(2)):
            d, size = m.group(1), m.group(2)
            step = STEP_SIZES[self.speed]
            step = step // 3 if size in ("bit", "little") else step * 3 if size == "lot" else step
            dx, dy = DIRECTIONS[d]
            self.glide = (0, 0)
            self.mouse.moveRel(dx * step, dy * step)
            return f"Moved {d} {step}px"
        m = re.fullmatch(r"(?:go|keep (?:going|moving)|glide|move) (up|down|left|right)(?: slowly)?", t)
        if m:
            self.glide = DIRECTIONS[m.group(1)]
            return f"Gliding {m.group(1)}. Say 'stop'"
        m = re.fullmatch(r"scroll (up|down|left|right)(?: (a lot|more|a bit|a little))?", t)
        if m:
            d, amt = m.group(1), SCROLL_AMOUNT
            amt = amt * 3 if m.group(2) in ("a lot", "more") else max(1, amt // 2) if m.group(2) else amt
            if d in ("up", "down"):
                self.mouse.scroll(amt if d == "up" else -amt)
            else:
                self.mouse.hscroll(amt if d == "right" else -amt)
            return f"Scrolled {d}"

        clicks = {"click": "click", "left click": "click", "click here": "click",
                  "double click": "double", "right click": "right",
                  "middle click": "middle", "click it": "click"}
        if t in clicks:
            self.glide = (0, 0)
            return self._click_here(clicks[t])
        if t in ("hold", "hold click", "press and hold", "start drag"):
            self.mouse.mouseDown()
            return "Button held. Move, then say 'release'"
        if t in ("release", "let go", "drop", "end drag"):
            self.glide = (0, 0)
            self.mouse.mouseUp()
            return "Released"

        # 3. keyboard shortcuts and keys
        keys = parse_keys(t)
        if keys:
            return self._press(keys)

        # 4. "type hello in the chat box" / "type hello"
        m = re.fullmatch(r"(?:type|write|enter) (.+?) (?:in|into|on) (?:the )?(.+)", t)
        if m:
            msg = self._target(m.group(2), "click")
            if not msg.startswith("Clicked"):
                return msg
            time.sleep(0.15)
            return self._type(m.group(1), literal=True)
        m = re.fullmatch(r"(?:type|write) (.+)", t)
        if m:
            return self._type(m.group(1), literal=True)

        # 5. "click send", "select the chat box", "go to downloads"
        for verb, action in TARGET_VERBS:
            if t.startswith(verb + " "):
                target = re.sub(r"^(on|at|the)\s+", "", t[len(verb) + 1:])
                return self._target(target, action)

        # 6. anything else: if it is clearly the name of something on screen, click it
        if len(t.split()) <= 4:
            return self._target(t, "click", strict=True)
        return f"Not a command: \"{t}\""

    def _click_here(self, action):
        {"click": self.mouse.click, "double": self.mouse.doubleClick,
         "right": self.mouse.rightClick, "middle": self.mouse.middleClick}[action]()
        return {"click": "Click", "double": "Double click", "right": "Right click",
                "middle": "Middle click"}[action]

    def _target(self, target, action, strict=False):
        if not self.screen:
            return "Screen reading is not available. Use 'grid'"
        self.status = "Reading the screen..."
        exclude = [r for r in (self.banner_rect, console_rect()) if r]
        matches = self.screen.find(target, exclude)
        if strict:
            matches = [m for m in matches if m[0] >= 0.9]
            if not matches:
                return f"Not a command: \"{target}\""
        if not matches:
            return f"Couldn't find \"{target}\" on screen. Try 'grid'"
        best = matches[0]
        if len(matches) == 1 or best[0] - matches[1][0] >= 0.1:
            return self._act_on(best, action)
        top = [m for m in matches if m[0] >= best[0] - 0.1][:MAX_CHOICES]
        top.sort(key=lambda m: (round(m[2][1] / 20), m[2][0]))   # reading order
        self.choices, self.pending = top, action
        return f"{len(top)} matches for \"{target}\". Say a number"

    def _act_on(self, match, action):
        _, text, (x, y, w, h) = match
        self.mouse.moveTo(int(x + w / 2), int(y + h / 2))
        if action == "move":
            return f"Pointer on \"{text}\""
        self._click_here(action)
        verb = {"click": "Clicked", "double": "Double clicked", "right": "Right clicked"}
        return f"{verb.get(action, 'Clicked')} \"{text}\""

    def _grid_pick(self, n):
        x, y, w, h = self.grid
        cw, ch = w / 3, h / 3
        row, col = divmod(n - 1, 3)
        self.grid = (x + col * cw, y + row * ch, cw, ch)
        self.grid_path.append(n)
        self.mouse.moveTo(int(x + col * cw + cw / 2), int(y + row * ch + ch / 2))
        return "Another number to zoom in, or 'click'"

    def glide_loop(self):
        while self.running:
            dx, dy = self.glide
            if dx or dy:
                s = GLIDE_SPEEDS[self.speed]
                try:
                    self.mouse.moveRel(dx * s, dy * s)
                except pyautogui.FailSafeException:
                    self.glide = (0, 0)
                    print("Fail-safe: pointer hit a screen corner, glide stopped")
            time.sleep(GLIDE_TICK)


# ---------------------------------------------------------------- overlay
THEME = {
    "ink": "#0b1220", "panel": "#111827", "line": "#7dd3fc", "accent": "#38bdf8",
    "text": "#f8fafc", "muted": "#94a3b8", "mouse": "#3b82f6",
    "keyboard": "#22c55e", "paused": "#f59e0b", "pick": "#f472b6",
    "hearing": "#ef4444", "thinking": "#facc15",
}
FONT = "Segoe UI" if sys.platform == "win32" else "DejaVu Sans"


class Overlay:
    """Full-screen, see-through, click-through window. Never takes keyboard
    focus, and is hidden from screenshots so OCR doesn't read it."""

    KEY = "#ff00fe"     # this colour is rendered fully transparent

    def __init__(self, vc, size=None):
        import tkinter as tk
        self.vc = vc
        self.root = tk.Tk()
        self.root.overrideredirect(True)
        self.w, self.h = size or pyautogui.size()
        self.k = max(1.0, self.h / 1080)
        self.root.geometry(f"{self.w}x{self.h}+0+0")
        self.root.attributes("-topmost", True)
        if sys.platform == "win32":
            self.root.attributes("-transparentcolor", self.KEY)
        self.canvas = tk.Canvas(self.root, bg=self.KEY, highlightthickness=0)
        self.canvas.pack(fill="both", expand=True)
        self.root.update_idletasks()
        self._win32_styles()
        self.drawn = None
        self.ticks = 0

    def _win32_styles(self):
        if sys.platform != "win32":
            return
        u = ctypes.windll.user32
        hwnd = u.GetParent(self.root.winfo_id()) or self.root.winfo_id()
        style = u.GetWindowLongW(hwnd, -20)
        # LAYERED | TRANSPARENT (clicks pass through) | TOOLWINDOW | NOACTIVATE
        u.SetWindowLongW(hwnd, -20, style | 0x80000 | 0x20 | 0x80 | 0x08000000)
        try:
            u.SetWindowDisplayAffinity(hwnd, 0x11)   # WDA_EXCLUDEFROMCAPTURE
        except Exception:
            pass

    def run(self):
        self._tick()
        self.root.mainloop()

    def _tick(self):
        if not self.vc.running:
            self.root.destroy()
            return
        v = self.vc
        state = (v.mode, v.paused, v.grid, tuple(v.grid_path),
                 tuple((c[1], c[2]) for c in v.choices), v.status, v.activity)
        if state != self.drawn:
            self.draw(*state)
            self.drawn = state
        self.ticks += 1
        if self.ticks % 40 == 0:
            self.root.attributes("-topmost", True)
        self.root.after(40, self._tick)

    # Every piece of text sits on a solid shape: text drawn straight onto the
    # transparent colour would get pink edges on Windows.
    def _rrect(self, x1, y1, x2, y2, r, **kw):
        r = min(r, (x2 - x1) / 2, (y2 - y1) / 2)
        pts = [x1 + r, y1, x2 - r, y1, x2, y1, x2, y1 + r, x2, y2 - r, x2, y2,
               x2 - r, y2, x1 + r, y2, x1, y2, x1, y2 - r, x1, y1 + r, x1, y1]
        return self.canvas.create_polygon(pts, smooth=True, **kw)

    def _line(self, x1, y1, x2, y2, colour, width):
        self.canvas.create_line(x1, y1, x2, y2, fill=THEME["ink"], width=width + 3)
        self.canvas.create_line(x1, y1, x2, y2, fill=colour, width=width)

    def _badge(self, cx, cy, r, label, ring):
        c, T = self.canvas, THEME
        c.create_oval(cx - r - 2, cy - r - 2, cx + r + 2, cy + r + 2, fill=T["ink"], outline="")
        c.create_oval(cx - r, cy - r, cx + r, cy + r, fill=T["panel"], outline=ring, width=2)
        c.create_text(cx, cy, text=label, fill=T["text"],
                      font=(FONT, -max(11, int(r * 1.05)), "bold"))

    def draw(self, mode, paused, grid, path, choices, status, activity):
        self.canvas.delete("all")
        if grid:
            self._draw_grid(grid)
        if choices:
            self._draw_choices(choices)
        if paused:
            label, colour = "PAUSED", THEME["paused"]
        elif choices:
            label, colour = "PICK", THEME["pick"]
        elif grid:
            label = "GRID" + ("  " + " › ".join(map(str, path)) if path else "")
            colour = THEME["accent"]
        else:
            label, colour = mode.upper(), THEME[mode]
        self._draw_banner(label, colour, status, activity)

    def _draw_grid(self, grid):
        c, T = self.canvas, THEME
        x, y, w, h = grid
        cw, ch = w / 3, h / 3
        for i in (1, 2):
            self._line(x + i * cw, y, x + i * cw, y + h, T["line"], 1)
            self._line(x, y + i * ch, x + w, y + i * ch, T["line"], 1)
        c.create_rectangle(x + 1, y + 1, x + w - 1, y + h - 1, outline=T["ink"], width=5)
        c.create_rectangle(x + 1, y + 1, x + w - 1, y + h - 1, outline=T["accent"], width=2)
        b = max(10, min(36, min(w, h) / 8))
        for (px, py, sx, sy) in ((x, y, 1, 1), (x + w, y, -1, 1),
                                 (x, y + h, 1, -1), (x + w, y + h, -1, -1)):
            c.create_line(px + sx * 2, py + sy * 2 + sy * b, px + sx * 2, py + sy * 2,
                          px + sx * 2 + sx * b, py + sy * 2,
                          fill=T["accent"], width=5, capstyle="round")
        r = max(11, min(30 * self.k, min(cw, ch) * 0.16))
        for n in range(1, 10):
            row, col = divmod(n - 1, 3)
            self._badge(x + col * cw + cw / 2, y + row * ch + ch / 2, r, str(n), T["accent"])

    def _draw_choices(self, choices):
        c, T = self.canvas, THEME
        r = 14 * self.k
        for i, (_text, (x, y, w, h)) in enumerate(choices, 1):
            p = 4 * self.k
            c.create_rectangle(x - p, y - p, x + w + p, y + h + p, outline=T["ink"], width=5)
            c.create_rectangle(x - p, y - p, x + w + p, y + h + p, outline=T["pick"], width=2)
            # badge sits just above the box's left corner (below it at the top edge)
            by = y - p - r - 3 if y - p - 2 * r - 6 > 0 else y + h + p + r + 3
            self._badge(max(r + 2, x - p + r), by, r, str(i), T["pick"])

    def _draw_banner(self, label, colour, status, activity):
        c, T, k = self.canvas, THEME, self.k
        cy, pad, hh = 28 * k, 14 * k, 17 * k
        f_chip, f_msg = (FONT, -int(13 * k), "bold"), (FONT, -int(15 * k))
        status = status if len(status) < 90 else status[:87] + "..."
        chip = c.create_text(0, 0, text=label, font=f_chip, anchor="w")
        msg = c.create_text(0, 0, text=status, font=f_msg, anchor="w")
        cwid = c.bbox(chip)[2] - c.bbox(chip)[0]
        mwid = c.bbox(msg)[2] - c.bbox(msg)[0]
        c.delete(chip, msg)
        dot, gap, cpad = 10 * k, 8 * k, 10 * k
        total = pad + dot + gap + cwid + 2 * cpad + 12 * k + mwid + pad
        x1 = self.w / 2 - total / 2
        self._rrect(x1 - 2, cy - hh - 2, x1 + total + 2, cy + hh + 2, hh + 2, fill=T["ink"])
        self.vc.banner_rect = (x1 - 4, 0, x1 + total + 4, cy + hh + 4)
        self._rrect(x1, cy - hh, x1 + total, cy + hh, hh, fill=T["panel"],
                    outline=colour, width=2)
        x = x1 + pad
        dot_colour = T.get(activity, colour)          # red = hearing, yellow = thinking
        c.create_oval(x, cy - dot / 2, x + dot, cy + dot / 2, fill=dot_colour, outline="")
        x += dot + gap
        ch = 11 * k
        self._rrect(x, cy - ch, x + cwid + 2 * cpad, cy + ch, ch, fill=colour)
        c.create_text(x + cpad, cy, text=label, fill=T["ink"], font=f_chip, anchor="w")
        x += cwid + 2 * cpad + 12 * k
        c.create_text(x, cy, text=status, fill=T["text"], font=f_msg, anchor="w")


# ---------------------------------------------------------------- listening
def phrases(vc):
    """Yield one phrase of microphone audio at a time (bytes), split on pauses."""
    frames = queue.Queue()

    def on_audio(indata, n, t, status):
        frames.put(bytes(indata))

    max_frames = MAX_PHRASE_S * SAMPLE_RATE // FRAME
    preroll, voiced, silent, phrase, loud_total, peak = [], 0, 0, None, 0, 0.0
    noise = 100.0
    with open_mic(on_audio):
        print("Listening... (Ctrl+C to quit)")
        while vc.running:
            pause_ms = TYPING_PAUSE_MS if vc.mode == "keyboard" else COMMAND_PAUSE_MS
            end_frames = pause_ms * SAMPLE_RATE // 1000 // FRAME
            f = frames.get()
            level = float(np.sqrt(np.mean(np.frombuffer(f, np.int16).astype(np.float32) ** 2)))
            loud = level > max(VAD_MIN_LEVEL, noise * VAD_NOISE_FACTOR)
            if phrase is None:
                noise = 0.95 * noise + 0.05 * min(level, noise * 2 + 50)
                preroll = (preroll + [f])[-10:]                    # keep 300 ms
                voiced = voiced + 1 if loud else 0
                if voiced >= VAD_START_FRAMES:
                    phrase, silent, loud_total, peak = list(preroll), 0, voiced, 0.0
                    vc.activity = "hearing"
            else:
                phrase.append(f)
                silent = 0 if loud else silent + 1
                loud_total += loud
                peak = max(peak, level)
                if silent >= end_frames or len(phrase) >= max_frames:
                    if loud_total >= 8:                           # >= ~240 ms of voice
                        vc.mic_level = (int(peak), int(noise))
                        yield b"".join(phrase)
                    phrase, voiced, preroll = None, 0, []
                    vc.activity = "idle"


def open_mic(on_audio):
    """Open the microphone as 16 kHz mono int16 in 30 ms frames. If the mic
    can't record at 16 kHz directly, record at its own rate and resample."""
    device = None
    if MIC_DEVICE:
        for i, d in enumerate(sd.query_devices()):
            if d["max_input_channels"] > 0 and MIC_DEVICE.lower() in d["name"].lower():
                device = i
                break
        else:
            print(f"  Mic '{MIC_DEVICE}' not found, using the default one.")
    info = sd.query_devices(device, "input")
    print(f"  Microphone: {info['name']}")
    try:
        sd.check_input_settings(device=device, samplerate=SAMPLE_RATE, channels=1, dtype="int16")
        return sd.RawInputStream(samplerate=SAMPLE_RATE, blocksize=FRAME, device=device,
                                 dtype="int16", channels=1, callback=on_audio)
    except Exception:
        rate = int(info["default_samplerate"])
        block = FRAME * rate // SAMPLE_RATE
        src = np.linspace(0, 1, block, endpoint=False)
        dst = np.linspace(0, 1, FRAME, endpoint=False)

        def resampled(indata, n, t, status):
            x = np.frombuffer(bytes(indata), np.int16).astype(np.float32)
            on_audio(np.interp(dst, src, x).astype(np.int16).tobytes(), FRAME, t, status)

        print(f"  (recording at {rate} Hz and converting to {SAMPLE_RATE} Hz)")
        return sd.RawInputStream(samplerate=rate, blocksize=block, device=device,
                                 dtype="int16", channels=1, callback=resampled)


def listen(vc, speech):
    try:
        for pcm in phrases(vc):
            vc.activity = "thinking"
            vocab = f" Words: {VOCABULARY}." if VOCABULARY else ""
            if vc.mode == "mouse":
                prompt = COMMAND_PROMPT + vocab
            else:   # earlier typed text helps Whisper keep sentences and spelling consistent
                prompt = (vocab.strip() + " " + vc.context).strip() or None
            text = speech.transcribe(pcm, prompt)
            msg = None
            if text:
                try:
                    msg = vc.handle(text)
                except pyautogui.FailSafeException:
                    vc.glide = (0, 0)
                    msg = vc._say("Fail-safe triggered (pointer in a screen corner)")
                lvl = getattr(vc, "mic_level", None)
                lvl = f"  (level {lvl[0]}, background {lvl[1]})" if lvl else ""
                print(f"  [{vc.mode:8}] heard: {text:<34} {msg or '(ignored)'}{lvl}")
            vc.activity = "idle"
    except Exception as e:
        print(f"\nStopped: {e}")
        if isinstance(e, sd.PortAudioError):
            print("Check Windows Settings > Privacy & security > Microphone.")
    finally:
        vc.running = False


# ---------------------------------------------------------------- setup + main
def load_speech():
    print("Loading Whisper (the first time downloads the model)...")
    s = SpeechEngine()
    print(f"  Speech: Whisper {s.device}")
    return s


def load_screen():
    try:
        s = ScreenReader()
        print(f"  Screen reading: {s.name}")
        return s
    except Exception as e:
        print(f"  Screen reading not available ({e}). 'grid' still works.")
        return None


def prepare():
    """Used by setup.bat: download the models once and check OCR."""
    load_speech()
    load_screen()


def print_help():
    print("""
Speak naturally, one instruction at a time, then pause.

CLICK THINGS BY NAME (reads the screen)
  click send / select the chat box / open Downloads / double click Recycle Bin
  right click the file name / go to Settings (move only) / type hello in the chat box
  Several matches? They are numbered on screen: say "number 2" (or "cancel")

MOUSE
  up / down / left / right (a bit / a lot)   move a step
  go left / keep going up ... stop            glide
  click / double click / right click, hold ... release, scroll down (a lot)
  grid, then 1-9 (repeat to zoom)             jump to a part of the screen
  faster / slower, center

KEYS (any mode)
  copy, paste, cut, undo, redo, select all, save, new tab, close tab, refresh,
  go back, enter, tab, escape, backspace, control c, alt tab, windows d, press f5

TYPING
  keyboard (or "start typing")   then just talk; "send it" presses Enter
  scratch that                   remove the last thing typed
  mouse mode (or "stop typing")  back to commands

pause / resume, quit
""")


def main():
    speech = load_speech()
    screen = load_screen()
    vc = VoiceControl(screen=screen)
    print_help()

    threading.Thread(target=vc.glide_loop, daemon=True).start()
    threading.Thread(target=listen, args=(vc, speech), daemon=True).start()

    overlay = None
    if SHOW_OVERLAY:
        try:
            overlay = Overlay(vc)
        except Exception as e:
            print(f"(Overlay disabled: {e})")
    try:
        if overlay:
            overlay.run()          # Tk must own the main thread
        else:
            while vc.running:
                time.sleep(0.2)
    except KeyboardInterrupt:
        pass
    vc.running = False
    print("\nBye")


if __name__ == "__main__":
    main()
