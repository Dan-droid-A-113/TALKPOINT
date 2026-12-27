"""Two questions to Windows' sound, asked without changing anything: is it muted, and does Skydive listen?
Uses comtypes, which Skydive has. Without it, or when Windows doesn't answer, the answer is "don't know"."""

import ctypes
import os
import re
from ctypes import POINTER as P, c_int, c_uint, c_void_p


def _parts():
    from ctypes import wintypes as w

    import comtypes as C

    def face(iid, *methods):
        """An interface as far as it's needed. A number stands for that many methods that aren't."""
        out, n = [], 0
        for m in methods:
            if isinstance(m, int):
                out += [C.COMMETHOD([], C.HRESULT, f"skipped{n + i}") for i in range(m)]
                n += m
            else:
                out.append(C.COMMETHOD([], C.HRESULT, *m))
        return type("Face", (C.IUnknown,), {"_iid_": C.GUID(iid), "_methods_": out})

    device = face("{D666063F-1587-4E43-81F1-B948E807363F}",
                  ("Activate", (["in"], P(C.GUID), "iid"), (["in"], w.DWORD, "context"), (["in"], c_void_p, "with"), (["out"], P(P(C.IUnknown)), "it")))
    devices = face("{0BD7A1BE-7A1A-44DB-8397-CC5392387B5E}",
                   ("GetCount", (["out"], P(c_uint), "n")), ("Item", (["in"], c_uint, "i"), (["out"], P(P(device)), "it")))
    everything = face("{A95664D2-9614-4F35-A746-DE8DB63617E6}",
                      ("EnumAudioEndpoints", (["in"], w.DWORD, "flow"), (["in"], w.DWORD, "state"), (["out"], P(P(devices)), "it")),
                      ("GetDefaultAudioEndpoint", (["in"], w.DWORD, "flow"), (["in"], w.DWORD, "role"), (["out"], P(P(device)), "it")))
    C.CoInitialize()
    return C, w, face, C.CoCreateInstance(C.GUID("{BCDE0395-E52F-467C-8E3D-C4579291692E}"), everything)


def muted():
    """True, False, or None when it can't be told."""
    if os.name != "nt":
        return None
    try:
        C, w, face, all_ = _parts()
        volume = face("{5CDF2C82-841E-4546-9722-0CF74078229A}", 12, ("GetMute", (["out"], P(w.BOOL), "it")))
        return bool(all_.GetDefaultAudioEndpoint(0, 1).Activate(ctypes.byref(volume._iid_), 23, None).QueryInterface(volume).GetMute())
    except Exception:
        return None


def python_listens():
    """Is a Python program recording on this computer? Skydive's microphone would do everything a second time."""
    if os.name != "nt":
        return False
    try:
        C, w, face, all_ = _parts()
        session = face("{BFB7FF88-7239-4FC9-8FA2-07C950BE9C6D}", ("GetState", (["out"], P(c_int), "it")), 10, ("GetProcessId", (["out"], P(w.DWORD), "it")))
        sessions = face("{E2F5BB11-0570-40CA-ACDD-3AA01277DEE8}", ("GetCount", (["out"], P(c_int), "n")),
                        ("GetSession", (["in"], c_int, "i"), (["out"], P(P(C.IUnknown)), "it")))
        manager = face("{77AA99A0-1BD6-484F-8BC7-2C654C9A9B6F}", 2, ("GetSessionEnumerator", (["out"], P(P(sessions)), "it")))
        k = ctypes.WinDLL("kernel32")
        k.OpenProcess.restype, k.OpenProcess.argtypes = w.HANDLE, [w.DWORD, w.BOOL, w.DWORD]
        k.QueryFullProcessImageNameW.argtypes, k.CloseHandle.argtypes = [w.HANDLE, w.DWORD, w.LPWSTR, P(w.DWORD)], [w.HANDLE]
        microphones = all_.EnumAudioEndpoints(1, 1)
        for i in range(microphones.GetCount()):
            found = microphones.Item(i).Activate(ctypes.byref(manager._iid_), 23, None).QueryInterface(manager).GetSessionEnumerator()
            for j in range(found.GetCount()):
                s = found.GetSession(j).QueryInterface(session)
                if s.GetState() != 1:                 # 1: it's recording right now
                    continue
                h = k.OpenProcess(0x1000, False, s.GetProcessId())
                if h:
                    name, n = ctypes.create_unicode_buffer(1024), w.DWORD(1024)
                    k.QueryFullProcessImageNameW(h, 0, name, ctypes.byref(n))
                    k.CloseHandle(h)
                    if re.search(r"\\pythonw?\.exe$", name.value, re.I):
                        return True
    except Exception:
        pass
    return False
