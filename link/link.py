"""Talkpoint link: lets a paired phone ask this computer to do something.

    "Talkpoint, open WhatsApp"    stays on the phone
    "open WhatsApp"               the phone sends it here, marked "free": nobody said which device. Only a short list
    "laptop, open WhatsApp"       the phone sends "open WhatsApp" here

Each device keeps its own AI. This only carries the sentence over and says what came of it.

  link.py --name "Blue PC"   what this computer is called (once)
  link.py --pair             show a code for a new phone, then keep running
  link.py                    run
  link.py --dry              say what would be done, do nothing
  link.py --forget           forget every phone
  link.py --wifi             also over Wi-Fi, on the network this computer is on now (once), then keep running
  link.py --no-wifi          never over Wi-Fi again

Two doors:
  the cable   127.0.0.1:47800, through adb reverse. The only one where a new phone can be paired.
  Wi-Fi       port 47801 on this computer's own Wi-Fi address, only on networks allowed with --wifi, and only
              encrypted (TLS). The phone learned this computer's certificate over the cable and takes no other.
              On any other network it opens only when a paired phone proves that the network is its own hotspot,
              and then for that phone alone."""

import argparse
import collections
import ctypes
import hashlib
import hmac
import ipaddress
import json
import os
import re
import secrets
import shutil
import socket
import socketserver
import ssl
import struct
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import sound

HERE = os.path.dirname(os.path.abspath(__file__))
HOME = os.environ.get("TALKPOINT_LINK_HOME") or os.path.join(os.path.expanduser("~"), ".talkpoint-link")
PORT = 47800
WIFI_PORT = 47801                                     # TCP for requests, UDP for being found
MOST_BYTES = 4096
CODE_S, CODE_TRIES = 300, 5
CODE_PAUSE_S = 30
LATE_S = 5                                            # the phone has given up by then


# ------------------------------------------------------------------ what is remembered

class Store:
    """The name of this computer and the phones it knows. Of a phone's key only the fingerprint is kept."""

    def __init__(self, folder=HOME):
        self.path = os.path.join(folder, "settings.json")
        self.lock = threading.Lock()
        try:
            with open(self.path, encoding="utf-8") as f:
                self.data = json.load(f)
        except FileNotFoundError:
            self.data = {}

    def save(self):
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        part = self.path + ".part"
        with open(part, "w", encoding="utf-8") as f:
            json.dump(self.data, f, indent=1)
        os.replace(part, self.path)

    @property
    def name(self):
        return self.data.get("name") or socket.gethostname()

    @name.setter
    def name(self, value):
        self.data["name"] = " ".join(value.split())[:40]
        self.save()

    @staticmethod
    def print_of(key):
        return hashlib.sha256(key.encode()).hexdigest()

    def add_phone(self, name):
        key = secrets.token_urlsafe(32)
        with self.lock:
            self.data.setdefault("phones", []).append({"name": name[:40], "print": self.print_of(key)})
            self.save()
        return key

    def phone(self, key):
        """The name of the phone this key belongs to, or None."""
        mine, found = self.print_of(key), None
        for p in self.data.get("phones", []):
            if hmac.compare_digest(p["print"], mine):
                found = p["name"]
        return found

    def forget(self):
        self.data["phones"] = []
        self.save()

    @property
    def networks(self):
        """Where Wi-Fi may be used, by the router's own address (MAC)."""
        return self.data.get("networks", [])

    @networks.setter
    def networks(self, value):
        self.data["networks"] = value
        self.save()


class Identity:
    """This computer's certificate. Its fingerprint (pin) goes to the phone over the cable, the private key stays here."""

    def __init__(self, folder=HOME):
        cert, key = os.path.join(folder, "cert.pem"), os.path.join(folder, "key.pem")
        if not (os.path.isfile(cert) and os.path.isfile(key)):
            self.make(folder, cert, key)
        with open(cert, encoding="ascii") as f:
            self.pin = hashlib.sha256(ssl.PEM_cert_to_DER_cert(f.read())).hexdigest()
        self.tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self.tls.minimum_version = ssl.TLSVersion.TLSv1_2
        self.tls.num_tickets = 0                      # every connection proves itself anew
        self.tls.load_cert_chain(cert, key)

    @staticmethod
    def make(folder, cert, key):
        git = os.path.join(os.environ.get("ProgramFiles", r"C:\Program Files"), "Git")
        tool = next((p for p in (os.path.join(git, "mingw64", "bin", "openssl.exe"), os.path.join(git, "usr", "bin", "openssl.exe"))
                     if os.path.isfile(p)), None) or shutil.which("openssl")
        if not tool:
            raise OSError("openssl isn't here. It comes with Git for Windows")
        os.makedirs(folder, exist_ok=True)
        r = subprocess.run([tool, "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-sha256",
                            "-days", "36500", "-subj", "/CN=link", "-keyout", key + ".part", "-out", cert + ".part"],
                           capture_output=True, text=True, timeout=30, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        if r.returncode:
            raise OSError("the certificate couldn't be made: " + r.stderr.strip()[-200:])
        os.replace(key + ".part", key)
        os.replace(cert + ".part", cert)


class Code:
    """Six digits on this screen, typed on the phone once. Five minutes, five tries."""

    def __init__(self):
        self.value, self.until, self.tries, self.made = "", 0.0, 0, -1e9
        self.lock = threading.Lock()

    def new(self):
        with self.lock:
            self.value, self.until, self.tries = f"{secrets.randbelow(10**6):06d}", time.monotonic() + CODE_S, CODE_TRIES
            self.made = time.monotonic()
            return self.value

    def asked(self):
        """A phone on the cable asks for one. The same as long as it's good, and not a new one every second: that would be more tries."""
        with self.lock:
            now = time.monotonic()
            if self.value and now < self.until and self.tries > 0:
                return self.value
            if now - self.made < CODE_PAUSE_S:
                return None
        return self.new()

    def fits(self, said):
        with self.lock:
            if not self.value or time.monotonic() > self.until or self.tries <= 0:
                return False
            self.tries -= 1
            if not hmac.compare_digest(self.value.encode(), re.sub(r"\D", "", said).encode()):
                return False
            self.value = ""                           # it works once
            return True


# ------------------------------------------------------------------ what may be done

# From across the room nobody sees what is in front, so nothing here types, clicks, closes or deletes.
SAFE = {"volume up", "volume down", "mute", "unmute", "play", "pause", "play pause", "next song", "next track",
        "previous song", "previous track", "show desktop", "show the desktop", "lock the computer", "lock my computer",
        "minimize", "minimize this window", "minimize the window", "maximize", "maximize this window",
        "maximize the window", "new tab", "next tab", "previous tab", "refresh", "reload"}
# The phone sends these without anyone having said a name, so it's done only when it's clear what is meant ("free").
# How a program's name begins only counts with two words or more, or for these: "start the game" isn't Game Bar.
SHORT = {"opera", "epic", "roblox", "jupyter", "arduino", "anaconda", "idle", "revo", "sticky", "python"}
# Programs, folders and sites that are ordinary words. With "the" or "my" in front they are talk in the room: "go to the store".
ROOM = {"home", "user", "store", "family", "news", "music", "videos", "clock", "camera", "drive", "edge", "word", "access", "run", "services",
        "journal", "paint", "weather", "blender", "x", "mail", "maps"}
# What people say -> what it's called in the Start menu
SPOKEN = {"photoshop": "adobe photoshop", "photo shop": "adobe photoshop", "illustrator": "adobe illustrator", "premiere pro": "adobe premiere pro",
          "premier pro": "adobe premiere pro", "after effects": "adobe after effects", "media encoder": "adobe media encoder",
          "acrobat": "adobe acrobat", "creative cloud": "adobe creative cloud", "cinema 4d": "maxon cinema 4d", "postshot": "jawset postshot",
          "clipchamp": "microsoft clipchamp", "powershell": "windows powershell", "pdfelement": "wondershare pdfelement",
          "microsoft word": "word", "ms word": "word", "microsoft excel": "excel", "ms excel": "excel", "microsoft powerpoint": "powerpoint",
          "microsoft outlook": "outlook", "microsoft onenote": "onenote", "ms paint": "paint", "windows terminal": "terminal",
          "chrome browser": "google chrome", "to do": "microsoft to do", "whats app": "whatsapp", "what's app": "whatsapp", "you tube": "youtube"}
OPENING = re.compile(r"(open|launch|start|switch to|go to)( up)?( the| my)? ")
# The program file, where it isn't the name: "switch to Chrome" has to find the window that's open.
PROGRAM = {"google chrome": "chrome", "microsoft edge": "msedge", "word": "winword", "powerpoint": "powerpnt", "visual studio code": "code"}
SCROLL = re.compile(r"(scroll|page) (up|down|left|right)( a (lot|bit|little))?")
JOINED = re.compile(r"\b(and then|and|then)\b")


def skydive_folder(told=None):
    for p in (told, os.path.join(HERE, "..", "skydive"), os.path.join(HERE, "..", "..", "skydive rep", "skydive")):
        if p and os.path.isfile(os.path.join(p, "quick.py")):
            return os.path.abspath(p)
    return None


class Doer:
    """Understands a sentence with Skydive's own rules and does it. No AI and no screen reading."""

    def __init__(self, folder, dry=False, refresh=True):
        if folder not in sys.path:
            sys.path.insert(0, folder)
        import apps
        import quick
        from apps import AppIndex, Opener
        if not hasattr(apps, "found_by_program"):
            found = apps.found_by_program = apps.running_window
            apps.running_window = lambda name: found(PROGRAM.get(apps.norm(name), name))

        class Known(Opener):
            def windows_search(self, spoken):         # would type a name it doesn't know into Start and press Enter
                return None
        self.quick_module = quick
        self.quick = quick.Quick(opener=Known(AppIndex(load_now=refresh)))
        self.dry, self.lock = dry, threading.Lock()

    def spoken(self, t):
        """The same sentence, with the thing called what it's called on this computer."""
        head = OPENING.match(t)
        if not head:
            return t
        name = t[head.end():]
        site = re.sub(r"( dot| \.)? ?\.?com$", "", name)
        if site != name and site in self.quick_module.SITES:
            name = site
        name = SPOKEN.get(name, name)
        from apps import norm
        if self.quick_module.site_url(name) and not head[1].startswith("go"):
            app = self.quick.opener.find(name)           # "open gmail" isn't Mail, "open google" isn't Google Drive
            if not (app and norm(app[0]) == norm(name)):
                return "go to " + name
        return head.group() + name

    def exact(self, target, the):
        """That's its name, or how its name begins. Not something that only sounds like it, and not an ordinary word."""
        from apps import ALIASES, folder_path, norm
        said = re.sub(r"^(the|my) ", "", norm(target))
        if said in ROOM and (the or said in ("home", "user")):
            return False
        if folder_path(said) or re.sub(r" (website|site|page|web)$", "", said) in self.quick_module.SITES:
            return True
        said = norm(ALIASES.get(said, said))
        hit = self.quick.opener.find(said)
        name = norm(hit[0]) if hit else ""
        return bool(name) and (name.replace(" ", "") == said.replace(" ", "")
                               or (" " in said or said in SHORT) and name.startswith(said + " ")
                               or bool(re.fullmatch(re.escape(said) + r"[\d ]*", name)))      # "cinema 4d 2024", "python 3 13"

    def plan(self, text, free=False):
        """-> (what, function), or (None, why not). Does nothing yet."""
        said = self.quick_module.clean(text)
        the = bool(re.match(r"\w+( to)?( up)? (the|my) ", said))
        t = self.spoken(said)
        opens = self.quick_module.OPEN_RE.match(t)
        if not (t in SAFE or SCROLL.fullmatch(t) or opens):
            return None, "I can't do that from the phone yet"
        if opens and JOINED.search(opens.group(4)):
            return None, "One thing at a time, please"
        if opens and t not in SAFE and free and not self.exact(opens.group(4), the):
            return None, f"I didn't find {opens.group(4)}"
        hit = self.quick.match(t)
        if hit:
            return hit
        return None, f"I didn't find {opens.group(4)}" if opens else "I can't do that from the phone yet"

    def do(self, text, free=False):
        """-> (done, words for the phone)"""
        what, go = self.plan(text, free)
        if what is None:
            return False, go
        if self.quick_module.clean(text) in ("mute", "unmute"):       # the key only turns it over, so "unmute" could mute
            now = sound.muted()
            if now is not None and now == (self.quick_module.clean(text) == "mute"):
                return True, "it's muted already" if now else "it isn't muted"
        if not self.dry:
            with self.lock:
                try:
                    go()
                except Exception as e:                # a missing program and the like: say so, keep running
                    print(f"  didn't work: {e!r}")
                    return False, f"That didn't work: {what}"
        return True, re.sub(r" \([a-z+0-9]+\)$", "", what)


# ------------------------------------------------------------------ the door

class Link:
    def __init__(self, store, doer, code, identity=None):
        self.store, self.doer, self.code, self.identity = store, doer, code, identity
        self.wifi = None                              # (address, port) while the Wi-Fi door is open
        self.answers = collections.OrderedDict()      # (phone, id) -> answer: asked twice, done once
        self.lock = threading.Lock()

    def road(self):
        """What the phone needs to get here over Wi-Fi. Only paired phones are told."""
        if not self.identity:
            return {}
        at = self.wifi
        return {"pin": self.identity.pin, **({"host": at[0], "port": at[1]} if at else {})}

    def pair(self, body):
        if body.get("code") == "":                    # its page for pairing was opened: the digits are shown here, never sent
            six = self.code.asked()
            if not six:
                return 403, {"say": "Too many wrong codes. Try again in half a minute"}
            print(f"  a phone on the cable wants to pair. Type this there: {six}  (five minutes)")
            return 200, {"shown": True}
        if not self.code.fits(str(body.get("code", ""))):
            return 403, {"say": "That code isn't right, or it's too old"}
        phone = " ".join(str(body.get("name") or "phone").split())
        print(f"  paired with {phone[:40]}")
        return 200, {"key": self.store.add_phone(phone), "name": self.store.name, **self.road()}

    def run(self, phone, body, way="the cable"):
        came = time.monotonic()
        text, ident = str(body.get("text", "")).strip()[:300], str(body.get("id", ""))[:64]
        if not text or not ident:
            return 400, {"say": "Nothing to do"}
        with self.lock:
            old = self.answers.get((phone, ident))
            if old:
                return old
            if time.monotonic() - came > LATE_S:      # something slow was before it, and the phone has said by now that it failed
                return 200, {"done": False, "say": "That took too long, so I didn't do it", "name": self.store.name}
            free = body.get("free") is True
            done, say = self.doer.do(text, free)
            if done and free and not self.doer.dry and sound.python_listens():
                say += ". Skydive listens too: press F9 there"
            answer = 200, {"done": done, "say": say, "name": self.store.name}
            if done or not free:                      # what's refused may have been talk in the room, so that isn't kept
                self.answers[(phone, ident)] = answer
            while len(self.answers) > 200:
                self.answers.popitem(last=False)
        # What was refused is shown here so it can be added later. Only on this screen, it isn't kept.
        # Without a name it may have been talk in the room, so those words aren't even shown.
        heard = " (said without a name)" if free else "" if done else ' "' + "".join(c if c.isprintable() else " " for c in text) + '"'
        print(f"  {time.strftime('%H:%M:%S')}  over {way}  {'did' if done else 'did not'}{heard}{': ' + say if done or not free else ''}")
        return answer


def handler(link, way="the cable"):
    wifi = way != "the cable"

    class Door(BaseHTTPRequestHandler):
        server_version, sys_version = "link", ""
        timeout = 5

        def log_message(self, *a):
            pass

        def answer(self, code, body):
            b = json.dumps(body).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(b)))
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(b)

        def stranger(self):
            """A web page open on this computer can reach 127.0.0.1 too. Browsers always say who they are."""
            host = (self.headers.get("Host") or "").rsplit(":", 1)[0]
            return host not in ((self.server.server_address[0],) if wifi else ("127.0.0.1", "localhost")) or self.headers.get("Origin") or self.headers.get("Sec-Fetch-Site")

        def phone(self):
            # A phone that isn't paired gets 403, not 401: at 401 Java throws the reason away.
            a = self.headers.get("Authorization") or ""
            return link.store.phone(a[7:]) if a.startswith("Bearer ") else None

        def do_GET(self):
            if self.stranger() or self.path != "/hello":
                return self.answer(404, {})
            if not self.phone():
                return self.answer(403, {"say": "This phone isn't paired"})
            self.answer(200, {"name": link.store.name, **link.road()})

        def do_POST(self):
            if self.stranger() or self.path not in (("/do",) if wifi else ("/pair", "/do")):
                return self.answer(404, {})
            size = self.headers.get("Content-Length") or ""
            if not size.isdigit() or int(size) > MOST_BYTES or "json" not in (self.headers.get("Content-Type") or ""):
                return self.answer(400, {"say": "Not a request I know"})
            try:
                body = json.loads(self.rfile.read(int(size)).decode("utf-8"))
            except ValueError:
                body = None
            if not isinstance(body, dict):
                return self.answer(400, {"say": "Not a request I know"})
            if self.path == "/pair":
                return self.answer(*link.pair(body))
            phone = self.phone()
            if not phone:
                return self.answer(403, {"say": "This phone isn't paired"})
            status, said = link.run(phone, body, way)
            self.answer(status, {**said, **link.road()} if status == 200 else said)
    return Door


class Cable(threading.Thread):
    """Lets a phone on the USB cable reach this program (adb reverse), again each time it's plugged in."""

    def __init__(self, port, every=10):
        super().__init__(daemon=True)
        self.port, self.every, self.known = port, every, set()
        sdk = os.environ.get("ANDROID_HOME") or os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk")
        self.adb = os.path.join(sdk, "platform-tools", "adb.exe")

    def ask(self, *args):
        r = subprocess.run([self.adb, *args], capture_output=True, text=True, timeout=15, creationflags=0x08000000)
        return r.stdout if r.returncode == 0 else None

    def look(self):
        """Emulators are left alone: only what's on a cable."""
        here = {l.split()[0] for l in (self.ask("devices") or "").splitlines()[1:] if l.endswith("\tdevice") and not l.startswith("emulator-")}
        for phone in set(here):
            # Every time: a cable that was out for a moment has lost the way, and nothing here would have noticed.
            # adb says nothing when the way was already there, so what it prints doesn't tell whether it worked.
            if self.ask("-s", phone, "reverse", f"tcp:{PORT}", f"tcp:{self.port}") is None:
                here.discard(phone)
            elif phone not in self.known:
                print("  a phone is on the cable")
        self.known = here

    def run(self):
        if not os.path.isfile(self.adb):
            print("  adb isn't here, so a phone on the cable can't reach this")
            return
        while True:
            try:
                self.look()
            except (OSError, subprocess.SubprocessError):
                self.known = set()
            time.sleep(self.every)


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = False                       # on Windows it would let a second program take the port
    MOST, LONGEST_S = 16, 20                          # connections at once, seconds for one of them

    def __init__(self, address, door, tls=None, only_tls=False, guest=None):
        self.guest = guest                            # the only address that may come in, or None for everyone
        self.tls, self.only_tls, self.room = tls, only_tls, threading.BoundedSemaphore(self.MOST)
        super().__init__(address, door)

    def server_bind(self):                            # the original also looks up this computer's name, which can take seconds
        socketserver.TCPServer.server_bind(self)
        self.server_name, self.server_port = self.server_address[:2]

    def verify_request(self, request, client):
        return self.guest is None or client[0] == self.guest

    def process_request(self, request, client):
        if not self.room.acquire(blocking=False):
            return self.shutdown_request(request)
        try:
            super().process_request(request, client)
        except BaseException:
            self.room.release()
            raise

    def process_request_thread(self, request, client):
        try:
            super().process_request_thread(request, client)
        finally:
            self.room.release()

    def finish_request(self, request, client):
        """In the connection's own thread, so a slow stranger holds up nobody. TLS starts with byte 22."""
        request.settimeout(5)
        sock, late = request, None
        try:
            if request.recv(1, socket.MSG_PEEK) == b"\x16" and self.tls:
                sock = self.tls.wrap_socket(request, server_side=True, do_handshake_on_connect=False)
            elif self.only_tls:
                return
            late = threading.Timer(self.LONGEST_S, self.cut, (sock,))
            late.daemon = True
            late.start()
            if sock is not request:
                sock.do_handshake()
            self.RequestHandlerClass(sock, client, self)
        finally:
            if late:
                late.cancel()
            if sock is not request:
                sock.close()

    @staticmethod
    def cut(sock):
        try:
            sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass

    def handle_error(self, request, client):
        if not isinstance(sys.exc_info()[1], OSError):        # those are lost connections and strangers without TLS
            super().handle_error(request, client)


def serve(link, port=PORT):
    return Server(("127.0.0.1", port), handler(link), link.identity and link.identity.tls)


# ------------------------------------------------------------------ Wi-Fi

def router_mac(gateway):
    """The router's own address, or None. Asks the network itself (ARP)."""
    mac, size = (ctypes.c_ubyte * 6)(), ctypes.c_ulong(6)
    to = struct.unpack("<I", socket.inet_aton(gateway))[0]
    if ctypes.windll.iphlpapi.SendARP(ctypes.c_ulong(to), 0, ctypes.byref(mac), ctypes.byref(size)) or size.value != 6:
        return None
    return ":".join(f"{b:02x}" for b in mac)


ROUTE = re.compile(r"^\s*0\.0\.0\.0\s+0\.0\.0\.0\s+(\d+\.\d+\.\d+\.\d+)\s+(\d+\.\d+\.\d+\.\d+)\s+(\d+)\s*$", re.M)


def networks_here():
    """[(this computer's address there, the router's MAC, the router's address)], the best one first. A VPN has no router, so it's never one of them."""
    tool = os.path.join(os.environ.get("SystemRoot", r"C:\Windows"), "System32", "route.exe")
    out = subprocess.run([tool, "print", "-4", "0.0.0.0"], capture_output=True, text=True, errors="replace", timeout=15,
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).stdout
    found = []
    for gateway, ip, _ in sorted(ROUTE.findall(out), key=lambda m: int(m[2])):
        if ipaddress.ip_address(ip).is_private and not ipaddress.ip_address(ip).is_link_local:
            mac = router_mac(gateway)
            if mac:
                found.append((ip, mac, gateway))
    return found


class Finder(threading.Thread):
    """Answers a paired phone that calls out "where are you?" on the Wi-Fi, for when the router gave out a new address.

    Only a phone with a key can ask so that it answers, and the answer can only come from here. Everyone else hears nothing."""

    MARK = b"tpl1"

    def __init__(self, sock, store, port, guest=None, arrived=None):
        super().__init__(daemon=True)
        self.sock, self.store, self.port, self.guest, self.arrived = sock, store, port, guest, arrived

    @staticmethod
    def seal(print_, word, nonce):
        return hmac.new(print_.encode(), word + nonce, hashlib.sha256).digest()[:16]

    def reply(self, asked):
        if len(asked) != 36 or asked[:4] != self.MARK:
            return None
        nonce, seal = asked[4:20], asked[20:]
        for p in self.store.data.get("phones", []):
            if hmac.compare_digest(self.seal(p["print"], b"find", nonce), seal):
                port = struct.pack(">H", self.port)
                return self.MARK + port + self.seal(p["print"], b"here" + port, nonce)
        return None

    def run(self):
        while True:
            try:
                asked, who = self.sock.recvfrom(64)
                back = self.reply(asked) if self.guest in (None, who[0]) else None
                if back and (not self.arrived or self.arrived()):
                    self.sock.sendto(back, who)
            except OSError as e:
                if self.sock.fileno() < 0:
                    return
                if getattr(e, "winerror", 0) not in (10040, 10054):      # too long, or the asker has gone
                    time.sleep(1)


class Wifi(threading.Thread):
    """Opens the Wi-Fi door on an allowed network, moves it when the address changes and closes it on any other network.

    A phone's hotspot can have a new address and a new MAC every time, so allowing it once wouldn't last. Instead a paired
    phone proves that it's the router here: its sealed call comes from the router's address. Until then nothing is open."""

    def __init__(self, link, port=WIFI_PORT, every=5, here=networks_here):
        super().__init__(daemon=True)
        self.link, self.port, self.every, self.here = link, port, every, here
        self.server = self.sock = self.at = None      # at: (address, the only one who may come in, or None)
        self.lock = threading.RLock()                 # look() has its own thread, and so has the one who's called

    def look(self):
        allowed = self.link.store.networks
        here = self.here() if allowed else []
        at = next(((ip, None) for ip, mac, _ in here if mac in allowed), None) or next(((ip, router) for ip, _, router in here), None)
        with self.lock:
            if at != self.at:
                self.close()
                if at:
                    self.open(*at)

    def open(self, ip, guest=None):
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            self.sock.bind((ip, self.port))
            self.at = ip, guest
            if not guest:
                self.arrived()
        except OSError:
            self.close()
            raise
        Finder(self.sock, self.link.store, self.sock.getsockname()[1], guest, self.arrived if guest else None).start()
        if guest:
            print("  this network isn't allowed, so only a paired phone's own hotspot can get in")

    def arrived(self):
        """Opens the door itself, if it isn't yet. False when it can't be."""
        with self.lock:
            if self.server:
                return True
            if not self.at:
                return False                          # the network has just changed
            ip, guest = self.at
            try:
                self.server = Server((ip, self.sock.getsockname()[1]), handler(self.link, "the hotspot" if guest else "Wi-Fi"),
                                     self.link.identity.tls, only_tls=True, guest=guest)
            except OSError as e:
                if not guest:
                    raise
                print(f"  your phone's hotspot can't get in: {e}")
                return False
            threading.Thread(target=self.server.serve_forever, daemon=True).start()
            self.link.wifi = self.server.server_address[:2]
            print("  it's your phone's hotspot: open for that phone" if guest else "  the Wi-Fi door is open")
            return True

    def close(self):
        with self.lock:
            self.link.wifi = self.at = None
            if self.sock:
                self.sock.close()
            if self.server:
                self.server.shutdown()
                self.server.server_close()
                print("  the Wi-Fi door is closed")
            self.server = self.sock = None

    def run(self):
        told = ""
        while True:
            try:
                self.look()
                told = ""
            except (OSError, subprocess.SubprocessError) as e:
                if str(e) != told:                    # once, not every five seconds
                    told = str(e)
                    print(f"  Wi-Fi doesn't work right now: {e}")
            time.sleep(self.every)


def keep_answering():
    """A click into this window would start selecting text, and Windows then holds back this program at its next line. That's switched off."""
    if os.name != "nt":
        return
    k = ctypes.WinDLL("kernel32")
    k.GetStdHandle.restype = ctypes.c_void_p
    h, mode = ctypes.c_void_p(k.GetStdHandle(-10)), ctypes.c_uint32()
    if k.GetConsoleMode(h, ctypes.byref(mode)):
        k.SetConsoleMode(h, (mode.value | 0x80) & ~0x40)


def main():
    keep_answering()
    ap = argparse.ArgumentParser(prog="link.py", description="Talkpoint link")
    ap.add_argument("--name", help="what this computer is called")
    ap.add_argument("--pair", action="store_true", help="show a code for a new phone")
    ap.add_argument("--forget", action="store_true", help="forget every phone")
    ap.add_argument("--wifi", action="store_true", help="also over Wi-Fi, on the network you're on now")
    ap.add_argument("--no-wifi", action="store_true", help="never over Wi-Fi")
    ap.add_argument("--dry", action="store_true", help="say what would be done, do nothing")
    ap.add_argument("--no-cable", action="store_true", help="don't look for a phone on the USB cable")
    ap.add_argument("--port", type=int, default=PORT)
    ap.add_argument("--skydive", help="the folder with Skydive's quick.py")
    a = ap.parse_args()
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace", line_buffering=True)
    store = Store()
    if a.name:
        store.name = a.name
        print(f"This computer is called {store.name}.")
    if a.forget:
        store.forget()
        print("Every phone is forgotten.")
    if a.no_wifi:
        store.networks = []
        print("Wi-Fi is off. No network is allowed any more.")
    if a.wifi:
        now = networks_here()
        if not now:
            sys.exit("This computer isn't on a network with a router right now.")
        if now[0][1] not in store.networks:
            store.networks = store.networks + [now[0][1]]
        print("Paired phones may use the network you're on now.")
    if (a.name or a.forget or a.no_wifi) and not (a.pair or a.wifi):
        return
    folder = skydive_folder(a.skydive)
    if not folder:
        sys.exit("Skydive isn't where I looked for it. Tell me with --skydive FOLDER")
    try:
        identity = Identity()
    except (OSError, ValueError, subprocess.SubprocessError) as e:       # ssl's own errors are OSErrors
        identity = None
        print(f"Only the cable will work: {e}")
    code = Code()
    link = Link(store, Doer(folder, a.dry), code, identity)
    try:
        server = serve(link, a.port)
    except OSError:
        sys.exit(f"Port {a.port} is taken. Is the link already open? Close that one first.")
    print(f"{store.name} is ready{' (dry: nothing is really done)' if a.dry else ''}. Ctrl+C ends it.")
    if a.pair or not store.data.get("phones"):
        print(f"Code for a new phone: {code.new()}  (five minutes)")
    if not a.no_cable:
        Cable(a.port).start()
    if identity and store.networks:
        Wifi(link).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
