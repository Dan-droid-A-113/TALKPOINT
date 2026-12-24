# What's in Talkpoint, part by part

Each part can be switched off on the phone (Controls > Switches, or "turn off number mode") and taken out of the code on its own.
In the code, everything that belongs to a part is marked `[feature: name]`. In the history on the laptop, each part is one saved step.
The folders `claude-test` and `ai-training` are only on the laptop, not on GitHub.

To take a part out: ask Claude to "remove number mode", or run `claude-test\take-out.bat "number mode"` and build again. It puts back what was there before
that part and leaves the others alone. `claude-test\parts.txt` then says whether everything still compiles, or which lines need a hand.
`take-out.bat --check` tries that for every part in a copy, without changing the project. The names it knows: number mode, kill button, ultra mode, own microphone,
numbers heard better, Needle, look up, icons by name, text reader, nearly a command, glass island, lock guard, record action, digital assistant.
The small AI and ultra mode lean on each other, so for one of those two a few lines are left to do by hand (6 for each, and 3 for the glass island, tried on 24 December).

| Part | What it does | Switch | Its own files | Needs | Step in the history |
|---|---|---|---|---|---|
| Number mode | Numbers stay on and follow you to every new screen | `numbers` | NumberMode.java | - | `git log --grep="Number mode"` |
| Kill button | One tap at the top left turns Talkpoint off | `kill` | KillButton.java | - | `git log --grep="Kill button"` |
| Ultra mode | One whole task, planned and done step by step | `ultra` | Ultra, Script, Planner, Guard, Agent, AgentPhone, Mind, HttpMind, PhoneMind, Minds, Vault, Json, UltraActivity .java; res/xml/network.xml | - | `git log --grep="Ultra mode"` |
| Own microphone | Quiet speech is turned up, and the first word after a command isn't lost. Android 13 and later | `ownmic` | OwnMic.java, Louder.java | - | `git log --grep="Own microphone"` |
| Numbers heard better | "that one", "tag four", "captain" count as numbers while numbers are on the screen; unsure ones are asked | with `numbers` | NumberSounds.java | - | `git log --grep="Numbers heard better"` |
| Small AI (Needle) | Understands freer sentences and makes the plans for ultra mode. A file of its own (63 MB) that the app fetches once | `ai` | Needle.java, NeedleCalls.java, assets/small-ai.txt, assets/needle-tools.json, assets/golden-needle.txt, jniLibs/arm64-v8a/libcactus.so | Ultra mode, for whole tasks | `git log --grep="Small AI"` |
| Look up | "Look up Virat Kohli", "find me a good biryani place": opens the search, in the open app if it has one | - | rules LOOK_UP, FIND_WEB, FIND_ME, SHOW_ON in OneShot.java | - | `git log --grep="Look up"` |
| Icons by name | "Tap the three dots", "click the gear": finds buttons that have no text by what they look like | - | Icons.java | - | `git log --grep="Icons by name"` |
| Text reader | Reads the screen as a picture (OCR), for buttons Android doesn't list and for "what does this picture say". Only the small AI can call it; it never runs by itself | `eyes` | Eyes.java, SeenText.java, PictureActivity.java (only for tests), play-services-mlkit-text-recognition in build.gradle | Small AI | `git log --grep="Text reader"` |
| Nearly a command | "Crawl down" is taken as "scroll down", "do home" as "go home" | - | Nearly.java | - | `git log --grep="Nearly a command"` |
| Glass island | A small circle of frosted glass under the status bar. It opens into a big panel when something is recognised, and shrinks back after every command. A touch of colour says awake, asleep, listening or thinking. Off: the plain black pill from before | `island`, and `glass` only for the blur | Island.java (window and clock), IslandPlan.java (what it shows and for how long), IslandFace.java (how it looks), Frost.java, FrostMath.java (the blur) | - | `git log --grep="Glass island"` |
| Lock guard | While the phone is locked, only harmless commands work: torch, volume, music, time, timers, answering calls, moving about on the lock screen, emergency numbers. With the voice lock on, the right voice can do everything | `lock` | Locked.java | - | `git log --grep="Lock guard"` |
| Record action | "Record action", do something once, "stop recording", give it a name. "Commit" and that name does it all again, by finding the same buttons and not by tapping the same places. Asks before it orders or pays, counts down before it sends, and keeps out of payment apps and passwords. Also "close WhatsApp" | `record` | RecordMode.java (the part that touches the phone), Catcher.java (the window that sees the touches), Recorder.java (makes steps of them), Scene.java and Spot.java (what's on the screen, and finding a thing again), Replay.java (does it again), Recording.java (the steps as text), RecordSay.java (what's said), RecordingsActivity.java | - | `git log --grep="Record action"` |
| Digital assistant | Puts Talkpoint in Android's list of digital assistants. It's chosen in Android's own settings, so it has no switch here. Holding the power button then calls it, and it listens at once | - | AssistActivity.java | - | `git log --grep="Digital assistant"` |

One thing belongs to no part and always stays: `Private.java` keeps what's said, names and messages out of the phone's own log. Controls > "Detailed log" lets them in again
while a mistake is being looked for. In a test run they're there anyway, because the tests look for them.

Not in the history because they're big or come from somewhere else:

- `app/src/main/jniLibs/arm64-v8a/libcactus.so`: the program that runs the small AI. From the `cactus-compute` package 4.4.0 (Apache License 2.0), `cactus download android-arm64`, file `cactus`, engine 4.2.2.
- `ai-training/talkpoint-ai-N.cact`: the small AI itself, N is the training round. Needle 3 by Cactus Compute (Apache License 2.0), trained further on Talkpoint's actions. It only works with engine 4.2.2. The app looks for the one named in `app/src/main/assets/small-ai.txt`.
- `app/libs/sherpa-onnx.aar`, `app/src/main/assets/speaker.onnx`: the voice lock.

## How the small AI is trained again

1. `python ai-training/make_needle_data.py 20000` writes the examples. New actions go into its `TOOLS` list, and into `NeedleCalls.java`.
2. `ai-training/needle-train.bat` trains it on the laptop's graphics card (about 45 minutes; it can be stopped and started again).
3. `ai-training/needle-build.bat` makes `talkpoint-needle.cact` and scores it. The score is in `ai-training/needle-score.txt`.
4. `python ai-training/pack_ai.py <round>` gives it its number and tells the app about it (`small-ai.txt`, `needle-tools.json`).

Later rounds go on from the one before: `make_needle_more.py 24000 <round>`, then `needle-train<round>.bat`, then `needle_build.sh <round>`.
Round 2 brought many more ways of saying the same things. Round 3 brought the text reader (`look_for`, `read_picture`), so the app needs a round 3 file or later for it.
The same can run on Kaggle: `ai-training/kaggle` has the notebook, and `pack.py` there packs what it needs, with the newest weights.

The tasks in `claude-test/ultra/plan-tasks.txt` and `plan-tasks2.txt` and the sentences in `golden-needle.txt` are for checking only and must stay out of the examples.
