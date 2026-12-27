"""Checks the link from both ends without doing anything on this computer (dry) and without a phone.

    "..\\..\\skydive rep\\.venv\\Scripts\\python.exe" test_link.py

Nothing is kept: settings go to a folder of their own that is deleted afterwards."""

import contextlib
import http.client
import io
import json
import os
import re
import socket
import ssl
import struct
import subprocess
import sys
import tempfile
import threading
import time

import link as L

HERE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.join(HERE, "..", "android")
LECTURES = os.path.join(HERE, "..", "android", "ai-training", "lecture-lines.txt")
SRC = os.path.join(APP, "app", "src", "main", "java")
JAVA = os.path.join(os.environ.get("JAVA_HOME") or r"C:\Program Files\Android\Android Studio\jbr", "bin")
right = total = 0


def ok(what, good):
    global right, total
    total += 1
    right += bool(good)
    if not good:
        print("  WRONG ", what)


def call(port, method, path, body=None, raw=None, **headers):
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
    h = {"Content-Type": "application/json", **{k.replace("_", "-"): v for k, v in headers.items()}}
    c.request(method, path, raw if raw is not None else json.dumps(body) if body is not None else None, h)
    r = c.getresponse()
    data = r.read()
    c.close()
    return r.status, json.loads(data or b"{}")


def door(port, link, code):
    """What must not get in."""
    ok("no key", call(port, "GET", "/hello")[0] == 403)
    ok("no key, wants something done", call(port, "POST", "/do", {"text": "open spotify", "id": "1"})[0] == 403)
    six = code.new()
    status, got = call(port, "POST", "/pair", {"code": six, "name": "A"})
    key = {"Authorization": "Bearer " + got.get("key", "")}
    ok("the right code", status == 200 and got["name"] == "Blue PC")
    ok("a code works once", call(port, "POST", "/pair", {"code": six, "name": "B"})[0] == 403)
    ok("with the key", call(port, "GET", "/hello", **key) == (200, {"name": "Blue PC", **link.road()}))
    ok("a stranger isn't told about the Wi-Fi", "pin" not in call(port, "GET", "/hello")[1])
    ok("a web page is turned away", call(port, "GET", "/hello", Origin="https://example.com", **key)[0] == 404)
    ok("also when it hides", call(port, "GET", "/hello", Sec_Fetch_Site="cross-site", **key)[0] == 404)
    ok("another host name is turned away", call(port, "GET", "/hello", Host="evil.example:80", **key)[0] == 404)
    ok("a form is turned away", call(port, "POST", "/do", raw="text=open", **{**key, "Content_Type": "text/plain"})[0] == 400)
    ok("too long", call(port, "POST", "/do", {"text": "x" * 5000, "id": "2"}, **key)[0] == 400)
    ok("not JSON", call(port, "POST", "/do", raw="{oops", **key)[0] == 400)
    ok("not an object", call(port, "POST", "/do", raw="[1]", **key)[0] == 400)
    ok("nothing in it", call(port, "POST", "/do", {"text": "", "id": "3"}, **key)[0] == 400)
    six = code.new()
    wrong = f"{(int(six) + 1) % 10**6:06d}"
    for _ in range(L.CODE_TRIES):
        call(port, "POST", "/pair", {"code": wrong, "name": "C"})
    ok("after five wrong codes the right one is dead too", call(port, "POST", "/pair", {"code": six, "name": "C"})[0] == 403)
    ok("no new code right after five wrong ones", call(port, "POST", "/pair", {"code": "", "name": "D"})[0] == 403)
    code.made -= 60
    asked = call(port, "POST", "/pair", {"code": "", "name": "D"})
    ok("a phone that asks gets the digits shown here, not sent", asked == (200, {"shown": True}) and len(code.value) == 6)
    six = code.value
    call(port, "POST", "/pair", {"code": "", "name": "D"})
    ok("asked again: still the same digits", code.value == six)
    ok("and they work", call(port, "POST", "/pair", {"code": six, "name": "D"})[0] == 200)
    code.new()
    code.until = 0
    ok("an old code is dead", call(port, "POST", "/pair", {"code": code.value, "name": "C"})[0] == 403)
    with open(link.store.path, encoding="utf-8") as f:
        ok("the key itself isn't kept", got["key"] not in f.read())
    # asked twice (a shaky cable), done once
    real, count = link.doer.do, []
    link.doer.do = lambda t, free=False: count.append(t) or (True, t)
    a, b = (call(port, "POST", "/do", {"text": "volume up", "id": "same"}, **key) for _ in range(2))
    call(port, "POST", "/do", {"text": "volume up", "id": "other"}, **key)
    ok("the same request twice is done once", a == b and len(count) == 2)
    link.doer.do = real


def over_tls(at, method, path, body=None, host=None, version=None, source="127.0.0.1", **headers):
    """-> (status, answer, fingerprint of the certificate), like a phone that trusts anyone."""
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE
    if version:
        ctx.minimum_version = ctx.maximum_version = version
    with socket.create_connection(at, timeout=5, source_address=(source, 0)) as raw, ctx.wrap_socket(raw) as s:
        pin = L.hashlib.sha256(s.getpeercert(True)).hexdigest()
        b = json.dumps(body).encode() if body is not None else b""
        lines = [f"{method} {path} HTTP/1.1", f"Host: {host or at[0]}:{at[1]}", "Content-Type: application/json", f"Content-Length: {len(b)}",
                 *(f"{k.replace('_', '-')}: {v}" for k, v in headers.items()), "", ""]
        s.sendall("\r\n".join(lines).encode() + b)
        got = b""
        with contextlib.suppress(OSError):
            while part := s.recv(4096):
                got += part
    head, _, data = got.partition(b"\r\n\r\n")
    return int(head.split()[1]) if head else 0, json.loads(data or b"{}"), pin


def free_port():
    """One that's free for TCP and UDP. Windows keeps whole ranges for itself, and only for one of the two."""
    for port in range(47810, 47990):
        with socket.socket() as t, socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as u, contextlib.suppress(OSError):
            t.bind(("127.0.0.1", port))
            u.bind(("127.0.0.1", port))
            if port not in (47898, 47899):                    # WhereTest needs nobody there
                return port
    raise OSError("no free port")


def closed(at):
    try:
        socket.create_connection(at, timeout=1).close()
        return False
    except OSError:
        return True


def call_out(at, message, source="127.0.0.1"):
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.bind((source, 0))
        s.settimeout(0.4)
        s.sendto(message, at)
        try:
            return s.recv(100)
        except OSError:
            return None


def wifi_door(cable, link, code):
    """The encrypted door: when it's open, and what it lets in. Leaves it open."""
    here = [("127.0.0.1", "aa:aa:aa:aa:aa:aa", "10.0.0.1")]
    w = L.Wifi(link, port=free_port(), here=lambda: list(here))
    w.look()
    ok("closed on a network nobody allowed", link.wifi is None and "host" not in link.road())
    link.store.networks = ["aa:aa:aa:aa:aa:aa"]
    w.look()
    ok("open on an allowed one", link.wifi and link.wifi[0] == "127.0.0.1")
    at = link.wifi
    six = code.new()
    key_ = call(cable, "POST", "/pair", {"code": six, "name": "W"})[1]
    ok("pairing tells the way", key_["pin"] == link.identity.pin and (key_["host"], key_["port"]) == at)
    key = {"Authorization": "Bearer " + key_["key"]}
    status, said, pin = over_tls(at, "GET", "/hello", **key)
    ok("in with the key, and it's the right certificate", status == 200 and said["name"] == "Blue PC" and pin == link.identity.pin)
    ok("no key", over_tls(at, "GET", "/hello")[:2] == (403, {"say": "This phone isn't paired"}))
    ok("a wrong key", over_tls(at, "POST", "/do", {"text": "open spotify", "id": "1"}, Authorization="Bearer x")[0] == 403)
    six = code.new()
    ok("nobody can pair over Wi-Fi, even with the right code", over_tls(at, "POST", "/pair", {"code": six, "name": "X"})[0] == 404)
    ok("and that didn't use the code up", code.value == six)
    ok("a web page", over_tls(at, "GET", "/hello", Origin="https://example.com", **key)[0] == 404)
    ok("another host name", over_tls(at, "GET", "/hello", host="evil.example", **key)[0] == 404)
    try:
        plain = call(at[1], "GET", "/hello", **key)
    except (OSError, http.client.HTTPException):
        plain = None
    ok("nothing without encryption", plain is None)
    try:
        old = over_tls(at, "GET", "/hello", version=ssl.TLSVersion.TLSv1_1, **key)
    except (OSError, ValueError):
        old = None
    ok("no outdated encryption", old is None)
    ok("the cable takes encryption too", over_tls(("127.0.0.1", cable), "GET", "/hello", **key)[0] == 200)
    # done once, whichever way it comes
    real, count = link.doer.do, []
    link.doer.do = lambda t, free=False: count.append(t) or (True, t)
    a = call(cable, "POST", "/do", {"text": "volume up", "id": "both"}, **key)[1]
    b = over_tls(at, "POST", "/do", {"text": "volume up", "id": "both"}, **key)[1]
    ok("the same request over the cable and Wi-Fi is done once", a == b and count == ["volume up"])
    link.doer.do = real
    # strangers that connect and say nothing
    idle = [socket.create_connection(at) for _ in range(10)]
    t = time.monotonic()
    ok("ten silent strangers hold up nobody", over_tls(at, "GET", "/hello", **key)[0] == 200 and time.monotonic() - t < 2)
    more = [socket.create_connection(at) for _ in range(30)]
    time.sleep(0.3)
    ok("forty of them don't get at the cable", call(cable, "GET", "/hello", **key)[0] == 200)
    for s in idle + more:
        s.close()
    until = time.monotonic() + 6
    while (back := w.server.room._value) < L.Server.MOST and time.monotonic() < until:
        time.sleep(0.05)
    ok(f"and once they're gone there's room again: {back}", back == L.Server.MOST and over_tls(at, "GET", "/hello", **key)[0] == 200)
    # being found
    print_, nonce = L.Store.print_of(key_["key"]), b"n" * 16
    call_ = b"tpl1" + nonce + L.Finder.seal(print_, b"find", nonce)
    port = struct.pack(">H", at[1])
    ok("a paired phone finds it", call_out(at, call_) == b"tpl1" + port + L.Finder.seal(print_, b"here" + port, nonce))
    for what, m in (("nothing", b""), ("rubbish", b"x" * 36), ("too long", b"x" * 3000), ("a stranger", b"tpl1" + nonce + L.Finder.seal("0" * 64, b"find", nonce)),
                    ("a changed call", b"tpl1" + b"m" * 16 + call_[20:]), ("its own answer", b"tpl1" + port + L.Finder.seal(print_, b"here" + port, nonce))):
        ok(f"no answer to {what}", call_out(at, m) is None)
    ok("and it still answers after that", call_out(at, call_))
    # out of the house, and home again at another address
    here[:] = [("127.0.0.1", "bb:bb:bb:bb:bb:bb", "10.0.0.1")]
    w.look()
    ok("closes on another network, even at the same address", link.wifi is None and closed(at) and call_out(at, call_) is None)
    here[:] = []
    w.look()
    here[:] = [("127.0.0.2", "aa:aa:aa:aa:aa:aa", "10.0.0.1")]
    w.look()
    ok("moves along when the address changes", link.wifi[0] == "127.0.0.2" and over_tls(link.wifi, "GET", "/hello", **key)[0] == 200)
    # the phone's own hotspot: the phone is the router there, here played by 127.0.0.3
    phone, other = "127.0.0.3", "127.0.0.4"
    here[:] = [("127.0.0.1", "cc:cc:cc:cc:cc:cc", phone)]
    w.look()
    at = w.sock.getsockname()
    ok("on a hotspot nothing is open at first", link.wifi is None and closed(at))
    ok("someone else on it calls: nothing", call_out(at, sealed(key_["key"], at), other) is None and closed(at))
    ok("the router calls, but isn't a paired phone: nothing", call_out(at, sealed("wrong", at), phone) is None and closed(at))
    ok("the router is a paired phone: it's let in", call_out(at, sealed(key_["key"], at), phone) and link.wifi == at)
    ok("and can ask", over_tls(at, "GET", "/hello", source=phone, **key)[0] == 200)
    ok("with its key", over_tls(at, "GET", "/hello", source=phone)[0] == 403)
    try:
        guest = over_tls(at, "GET", "/hello", source=other, **key)[0]
    except OSError:
        guest = 0
    ok("nobody else on the hotspot gets in, not even with the key", guest == 0)
    ok("nor finds it", call_out(at, sealed(key_["key"], at), other) is None)
    first = w.server
    w.look()
    ok("it stays as it is while nothing changes", w.server is first)
    link.store.networks = []
    w.look()
    ok("after --no-wifi not even that", link.wifi is None and closed(at) and call_out(at, sealed(key_["key"], at), phone) is None)
    link.store.networks = ["aa:aa:aa:aa:aa:aa"]
    here[:] = [("127.0.0.1", "aa:aa:aa:aa:aa:aa", "10.0.0.1")]
    w.look()
    return w


def sealed(key, at, nonce=b"q" * 16):
    return b"tpl1" + nonce + L.Finder.seal(L.Store.print_of(key), b"find", nonce)


def cable():
    """The phone on the cable, with a made-up adb."""
    c, calls, now, out = L.Cable(L.PORT), [], {"list": "", "says": "47800\n"}, io.StringIO()

    def ask(*a):
        calls.append(a)
        return "List of devices attached\n" + now["list"] if a == ("devices",) else now["says"]
    c.ask = ask
    count, printed = lambda: sum("reverse" in a for a in calls), lambda: out.getvalue().count("on the cable")
    with contextlib.redirect_stdout(out):
        c.look()
        a = count() == 0
        now["list"] = "emulator-5580\tdevice\nABC\tdevice\nXYZ\tunauthorized\n"
        c.look(), c.look()
        b = printed() == 1 and c.known == {"ABC"} and {x[1] for x in calls if "reverse" in x} == {"ABC"}
        d = count() == 2                              # out and in again between two looks: only asking every time brings the way back
        now["list"] = ""
        c.look()
        now["list"], now["says"] = "ABC\tdevice\n", ""
        c.look(), c.look()
        e = printed() == 2 and c.known == {"ABC"}
        now["list"], now["says"] = "NEW\tdevice\n", None
        c.look()
        f = c.known == set()
        now["says"] = "47800\n"
        c.look()
        g = printed() == 3 and c.known == {"NEW"}
    ok("nothing plugged in, nothing done", a)
    ok("only the phone on the cable, and said once", b)
    ok("the way is made again at every look", d)
    ok("again after it was unplugged, also when adb says nothing", e)
    ok("tries again when it didn't work", f and g)


class Impostor:
    """Pretends to be the laptop and writes down what it gets."""

    def __init__(self, folder=None):
        self.heard, self.calls = b"", 0
        self.tls = L.Identity(folder).tls if folder else None
        self.sock = socket.create_server(("127.0.0.1", 0))
        self.port = self.sock.getsockname()[1]
        threading.Thread(target=self.run, daemon=True).start()

    def run(self):
        while True:
            try:
                s = self.sock.accept()[0]
            except OSError:
                return
            self.calls += 1
            with contextlib.suppress(OSError):
                s.settimeout(1)
                if self.tls:
                    s = self.tls.wrap_socket(s, server_side=True)
                self.heard += s.recv(4096)
            s.close()


def rules(doer):
    for t in ("open whatsapp", "launch spotify", "switch to chrome", "open the downloads folder", "go to youtube", "mute",
              "scroll down a lot", "lock the computer", "next song", "please open calculator for me"):
        ok(f"may be done: {t}", doer.plan(t)[0])
    for t in ("type hello", "press enter", "press alt f4", "close this window", "close this app", "delete", "paste", "select all",
              "click send", "open notepad and type hello", "shut down", "save it", "undo", "take a screenshot", "", "format c",
              "open the file i got from ravi", "run rm rf"):
        ok(f"may not be done: {t} -> {doer.plan(t)[0]}", doer.plan(t)[0] is None)


def without_a_name(doer, link):
    """The phone says "free" when nobody said a name. Then only the exact name of something counts, and no ordinary word."""
    for t in ("open whatsapp", "open whats app", "open spotify", "open calculator", "open the calculator", "open downloads", "open my downloads", "go to downloads", "open youtube", "open youtube com",
              "open you tube", "open instagram", "open vs code", "open visual studio code", "open chrome", "open settings", "open the terminal", "volume up", "pause", "next song", "scroll down", "show desktop",
              "show the desktop", "new tab", "open photoshop", "open microsoft word", "open word", "switch to word", "open camera", "start blender", "open file explorer", "open the downloads folder"):
        ok(f"done without a name: {t} -> {doer.plan(t, True)}", doer.plan(t, True)[0])
    for t in ("open the door", "open your books", "open the window", "open the windows", "open windows", "open the question", "start the engine", "open the bracket", "go to the board",
              "go to sleep", "start again", "open the tap", "launch the rocket", "open heart surgery", "start the car", "type hello", "close this window", "open spotfy",
              # these opened Game Bar, Office tools, the Store and the like
              "go to office", "go to the office", "start the game", "open the game", "start the event", "start the performance", "start the system", "open the remote", "go to home", "go to my home",
              "go to the store", "start the music", "start the blender", "start the clock", "open the family", "switch to the news", "open squarespace com", "open example dot com", "open the file"):
        ok(f"left alone without a name: {t} -> {doer.plan(t, True)[0]}", doer.plan(t, True)[0] is None)
    for t, want in (("open gmail", "mail.google"), ("open google", "www.google"), ("switch to gmail", "mail.google"), ("open photoshop", "Photoshop"), ("open microsoft word", "Word"), ("open claude", "Claude")):
        for free in (True, False):
            ok(f"the right thing: {t} -> {doer.plan(t, free)[0]}", want in (doer.plan(t, free)[0] or ""))
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code, a = link.run("p", {"text": "open the secret door", "id": "free1", "free": True})
        link.run("p", {"text": "open the secret door", "id": "free2"})
    lines = out.getvalue().strip().split("\n")
    ok("a refusal says so", code == 200 and a["done"] is False)
    ok("what was said without a name isn't shown", "secret" not in lines[0] and "secret" in lines[1])
    ok("nor kept", ("p", "free1") not in link.answers and ("p", "free2") in link.answers)
    ok("only true counts as free", link.doer.plan("open spotfy")[0] and link.run("p", {"text": "open spotfy", "id": "free3", "free": "yes"})[1]["done"])
    # the mute key turns it over. "unmute" may not mute
    real, dry = L.sound.muted, doer.dry
    pressed = []
    doer.dry, plan = False, doer.plan
    doer.plan = lambda t, free=False: (t, lambda: pressed.append(t))
    try:
        for now, said, presses in ((False, "unmute", 0), (True, "mute", 0), (False, "mute", 1), (True, "unmute", 1), (None, "mute", 1)):
            L.sound.muted = lambda: now
            pressed.clear()
            ok(f"{said} while muted is {now}", doer.do(said, True)[0] and len(pressed) == presses)
    finally:
        L.sound.muted, doer.dry = real, dry
        del doer.plan
    ok("Windows says whether it's muted", L.sound.muted() in (True, False))
    ok("and whether a Python program listens", L.sound.python_listens() in (True, False))
    # something slow was first: what waited behind it isn't done any more
    late, L.LATE_S = L.LATE_S, 0.2
    slow, did = doer.do, []
    doer.do = lambda t, free=False: did.append(t) or time.sleep(0.5) or (True, t)
    said = {}
    threads = [threading.Thread(target=lambda i=i: said.update({i: link.run("p", {"text": f"volume up", "id": f"late{i}"})})) for i in range(2)]
    [t.start() for t in threads], [t.join() for t in threads]
    del doer.do
    L.LATE_S = late
    ok("late commands aren't done", len(did) == 1 and sorted(a[1]["done"] for a in said.values()) == [False, True])


def java(out, *args):
    r = subprocess.run([os.path.join(JAVA, "java"), "-Dfile.encoding=UTF-8", "-cp", out, "com.talkpoint.WhereTest", *args],
                       capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)
    print((r.stdout + r.stderr).rstrip())
    return r.returncode == 0


def main():
    with tempfile.TemporaryDirectory() as tmp:
        store = L.Store(os.path.join(tmp, "home"))
        store.name = "Blue  PC"
        ok("the name is kept", L.Store(os.path.join(tmp, "home")).name == "Blue PC")
        doer = L.Doer(L.skydive_folder(), dry=True, refresh=False)
        code = L.Code()
        link = L.Link(store, doer, code, L.Identity(os.path.join(tmp, "home")))
        ok("the certificate is kept", L.Identity(os.path.join(tmp, "home")).pin == link.identity.pin)
        server = L.serve(link, 0)
        port = server.server_address[1]
        ok("only this computer can reach it", server.server_address[0] == "127.0.0.1")
        threading.Thread(target=server.serve_forever, daemon=True).start()
        with contextlib.redirect_stdout(io.StringIO()) as quiet:
            door(port, link, code)
            rules(doer)
            without_a_name(doer, link)
            cable()
            w = wifi_door(port, link, code)
        print("\n".join(l for l in quiet.getvalue().split("\n") if "WRONG" in l), end="")
        print(f"laptop side: {right} of {total} right")

        if not os.path.isfile(os.path.join(APP, "claude-test", "pc-tests", "WhereTest.java")):
            print("the phone's side isn't checked here: WhereTest.java isn't in the public repository")
            sys.exit(0 if right == total else 1)
        out = os.path.join(tmp, "java")
        os.makedirs(out)
        pkg = os.path.join(SRC, "com", "talkpoint")
        r = subprocess.run([os.path.join(JAVA, "javac"), "-nowarn", "-encoding", "UTF-8", "-d", out,
                            *(os.path.join(pkg, f + ".java") for f in ("Fuzzy", "Json", "Where", "Laptop")),
                            os.path.join(APP, "claude-test", "pc-tests", "WhereTest.java")],
                           capture_output=True, text=True)
        if r.returncode:
            sys.exit(r.stderr)
        print("which device:")
        files = [os.path.join(APP, "app", "src", "main", "assets", "golden.txt"), LECTURES]
        a = java(out, "where", *(f for f in files if os.path.exists(f)))
        print("phone and laptop together:")
        with contextlib.redirect_stdout(io.StringIO()):
            six = code.new()
        fake, recorder = Impostor(os.path.join(tmp, "fake")), Impostor()
        b = java(out, "link", f"http://127.0.0.1:{port}", six, str(fake.port), str(recorder.port))
        before = total - right
        ok("the impostors were really called", fake.calls >= 2 and recorder.calls >= 1)
        for who in (fake, recorder):
            ok("an impostor hears no key and no request", not re.search(rb"Bearer|Authorization|POST|spotify|\"text\"", who.heard))
        print("impostors:", "heard nothing useful" if total - right == before else "HEARD SOMETHING")
        with contextlib.redirect_stdout(io.StringIO()):
            w.close()
        server.shutdown()
        server.server_close()
    sys.exit(0 if a and b and right == total else 1)


if __name__ == "__main__":
    main()
