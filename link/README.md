# Link: the phone and the laptop as one

| Say to the phone | Where it happens |
|---|---|
| `Talkpoint, open WhatsApp`, `Talkpoint, call Dad` | on the phone |
| `open WhatsApp`, `volume up`, `laptop, open Spotify` | on the laptop |
| `open WhatsApp on Blue PC`, `Blue PC, open WhatsApp` | on the laptop |
| `open Spotify on my laptop`, `volume up on the computer`, `lock my laptop` | on the laptop |
| `open WhatsApp on my phone` | on the phone |
| `text Dad I'm working on my laptop` | on the phone: these are words of the message |

The phone listens to `Talkpoint` and to `Point Talk`; both are its name.

Each device keeps its own AI. The link only carries the sentence over and says what came of it. If the
laptop isn't there, say `Talkpoint` first and the phone does it.

## The name decides (Talkpoint 0.37)

No modes and no AI: each sentence can be for the other device. What's said without `Talkpoint` goes to the laptop only when it's on a
short list (open, start, go to, switch to, volume, mute, play and pause, next song, scroll, tabs, refresh, minimize, show desktop, lock the
computer). Anything else is talk in the room and is dropped on the phone. The phone marks these as "free", and then the laptop only
opens what it knows by that exact name: `open the door` and `start the game` do nothing. Refused words are neither shown nor kept here.

- After `Talkpoint` alone ("Yes?") the next sentence is for the phone. For 8 seconds after a command, answers (`yes`, `send it`, `5`,
  `no, don't send it`) still need no name.
- During a call, while typing by voice, or with the cursor in a password box, nothing goes to the laptop without `Talkpoint`.
- The phone's microphone is the only one that should be on. If Skydive listens too, everything happens twice: press F9 there.
- What a video or a person says word for word like a command ("open Chrome") can't be told apart from you. Talkpoint's voice lock can.
- The switch on the laptop page of Talkpoint turns all of this off. Then only sentences with the laptop's name in them go there.

## Where it stands

- **Laptop side** (`link.py`): works. It opens apps, folders and websites, changes the volume, controls
  music, scrolls, minimizes and locks, with Skydive's own rules (`quick.py`, `apps.py`).
- **Phone side:** in **Talkpoint** ([`../android`](../android/README.md)) from version 0.37 on.
  `Where.java` decides which device a sentence is for, `Laptop.java` asks the
  laptop, `LaptopActivity.java` is the page for the six digits and the switch, and in `TalkService` `unnamed`, `forUs` and `laptopSaid` tie them together.
- **Connection:** the USB cable, and encrypted Wi-Fi on networks you allowed. `link.py` connects the cable by
  itself (`adb reverse tcp:47800 tcp:47800`), again each time the phone is plugged in.

## What it needs on the laptop

- Windows and Python 3.
- **Skydive**, the program that works the laptop by voice. The link uses two of its files, `quick.py` and `apps.py`, so that both understand the same
  sentences. Skydive isn't in this repository yet. The link looks for it in `../skydive` and in `../../skydive rep/skydive`, or `link.py --skydive FOLDER` says where it is.
- For the cable: `adb`, which comes with Android Studio, and USB debugging on the phone.
- For Wi-Fi: `openssl`, which comes with Git for Windows. It's used once, to make the laptop's certificate.

## Pair the phone

1. Open `link.bat` and connect the USB cable. As soon as the phone's page from step 2 is open, the link's window shows six digits, for five minutes.
2. In Talkpoint, say `pair my laptop` or tap **Laptop** on its first page, and type them.

## Wi-Fi

`link.bat --wifi` allows the network the laptop is on now, and keeps running. Do that once at home. From then on
plain `link.bat` is enough. A phone that was already paired needs the cable once more after that, for any request:
that's how it learns the laptop's certificate. `link.bat --no-wifi` takes it back.

- The phone tries the cable, then the laptop's last address, then calls out for it (UDP) in case the router gave it a new one.
- The door is only open on the laptop's own address on an allowed network, known by the router's MAC. Not on a VPN,
  and it closes when the laptop is somewhere else.
- Everything is TLS. The phone accepts one certificate only, compared by its SHA-256, so another computer at the
  same address gets nothing, not even the key. The private key is in `.talkpoint-link` in the user's folder.
- A new phone can't be paired over Wi-Fi. The call is only answered for a paired phone.
- **On the phone's own hotspot** it works without allowing anything (from Talkpoint 0.37). A hotspot can have a new
  address and MAC each time, so it can't be remembered. Instead the phone's sealed call has to come from the
  router's address: that shows the hotspot is the paired phone. Until then the door is shut, and then it's open for
  that phone only. `--no-wifi` turns this off too.
- If the Windows firewall is on, it has to let in TCP and UDP port 47801. `link.bat` doesn't change it.

## Good to know

A phone that's locked, or whose screen is off, can't use the laptop. After `Talkpoint` it asks first when the laptop's name wasn't
heard clearly; without it nothing happens then.

## Run it

`link.bat` runs it, `link.bat --pair` shows a code for a new phone, `link.bat --name "Blue PC"` names the
computer, `link.bat --forget` forgets every phone, `link.bat --wifi` and `--no-wifi` are explained above. The name and the phones are kept in
`.talkpoint-link` in the user's folder, not here.

## What it never does

It doesn't type, click, close, save or delete anything from the phone. A phone has to be
paired over the cable with a code from the laptop's screen, and web pages are turned away.

`test_link.py` checks all of it without doing anything for real. The phone's half of that needs a file that's only on the laptop where Talkpoint is made; without it only the laptop's half is checked.
