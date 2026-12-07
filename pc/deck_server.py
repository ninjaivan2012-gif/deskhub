"""
DeskHub server - runs on your Windows PC.
The old Android phone opens http://localhost:8765 (over USB via adb reverse)
and gets a full-screen control panel.

No extra packages needed: standard-library Python 3.9+ only.

Usage:
    python deck_server.py          # USB mode (phone over cable, safest)
    python deck_server.py --lan    # also allow Wi-Fi access (requires a key)
"""
import argparse
import re
import ctypes
import json
import os
import secrets
import shutil
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import urllib.request
from urllib.parse import parse_qs, urlparse

HERE = Path(__file__).resolve().parent
PORT = 8765
IS_WIN = sys.platform == "win32"

STATE = {"shutdown_at": None, "shutdown_kind": None}
KEY = None  # set in LAN mode


# ---------- Windows actions ----------
def run(cmd):
    if not IS_WIN:
        print("[dry-run]", " ".join(cmd))
        return
    subprocess.Popen(cmd, creationflags=subprocess.CREATE_NO_WINDOW)


def press_key(vk):
    if not IS_WIN:
        print("[dry-run] key", hex(vk))
        return
    u = ctypes.windll.user32
    u.keybd_event(vk, 0, 0, 0)
    u.keybd_event(vk, 0, 2, 0)  # key up


def later(fn, delay=1.0):
    """Run after the HTTP reply has been sent."""
    threading.Timer(delay, fn).start()


def schedule_power(kind, delay):
    # Same as Start > Power > Shut down: apps are asked to close normally
    # (no /f force flag), so unsaved work prompts still appear.
    delay = max(0, min(int(delay), 3600))
    flag = "/s" if kind == "shutdown" else "/r"
    run(["shutdown", flag, "/t", str(delay)])
    STATE["shutdown_at"] = time.time() + delay
    STATE["shutdown_kind"] = kind


def cancel_power():
    run(["shutdown", "/a"])
    STATE["shutdown_at"] = None
    STATE["shutdown_kind"] = None


def sleep_pc():
    if IS_WIN:
        # Note: if hibernation is enabled on your PC, this hibernates instead.
        ctypes.windll.powrprof.SetSuspendState(0, 0, 0)
    else:
        print("[dry-run] sleep")


def lock_pc():
    if IS_WIN:
        ctypes.windll.user32.LockWorkStation()
    else:
        print("[dry-run] lock")


class _LASTINPUTINFO(ctypes.Structure):
    _fields_ = [("cbSize", ctypes.c_uint), ("dwTime", ctypes.c_uint)]


def idle_seconds():
    """Seconds since the last keyboard/mouse input on this PC (None if unknown)."""
    if not IS_WIN:
        return None
    try:
        lii = _LASTINPUTINFO()
        lii.cbSize = ctypes.sizeof(lii)
        if not ctypes.windll.user32.GetLastInputInfo(ctypes.byref(lii)):
            return None
        return max(0, (ctypes.windll.kernel32.GetTickCount() - lii.dwTime) & 0xFFFFFFFF) / 1000.0
    except Exception:
        return None


MEDIA_KEYS = {
    "play_pause": 0xB3, "next": 0xB0, "prev": 0xB1,
    "vol_up": 0xAF, "vol_down": 0xAE, "mute": 0xAD,
}


def do_action(name, args):
    if name in ("shutdown", "restart"):
        schedule_power(name, args.get("delay", 30))
    elif name == "cancel":
        cancel_power()
    elif name == "sleep":
        later(sleep_pc)
    elif name == "lock":
        later(lock_pc, 0.3)
    elif name in MEDIA_KEYS:
        times = max(1, min(int(args.get("times", 1)), 20))
        for _ in range(times):
            press_key(MEDIA_KEYS[name])
    else:
        return False
    return True



# ---------- Music: Pulse (YouTube Music desktop app) ----------
PULSE = "http://127.0.0.1:8766"
PULSE_EXE = Path(os.environ.get("LOCALAPPDATA", "")) / "Programs" / "Pulse" / "Pulse.exe"
PULSE_CMDS = {"playpause": "play_pause", "next": "next", "prev": "prev"}


def pulse(path, data=None, timeout=6):
    body = json.dumps(data if data is not None else {}).encode()
    req = urllib.request.Request(PULSE + path, data=body,
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read() or b"{}")


def pulse_up():
    try:
        pulse("/np", timeout=1)
        return True
    except Exception:
        return False


def pulse_process_running():
    if not IS_WIN:
        return False
    out = subprocess.run(["tasklist", "/FI", "IMAGENAME eq Pulse.exe", "/NH"],
                         capture_output=True, text=True,
                         creationflags=subprocess.CREATE_NO_WINDOW).stdout
    return "Pulse.exe" in out


def ensure_pulse(wait=25):
    """Make sure Pulse is running with its remote on. Returns (ok, message)."""
    if pulse_up():
        return True, ""
    if not PULSE_EXE.exists():
        return False, "Pulse isn't installed"
    if pulse_process_running():
        return False, "Quit and reopen Pulse once to finish its update"
    subprocess.Popen([str(PULSE_EXE)], cwd=str(PULSE_EXE.parent))
    for _ in range(wait * 2):
        time.sleep(0.5)
        if pulse_up():
            time.sleep(2.5)  # let YouTube Music finish loading
            return True, ""
    return False, "Pulse didn't start"


def music_action(name, args):
    if name == "np":
        try:
            return {"running": True, **pulse("/np", timeout=2)}
        except Exception:
            return {"running": False, "installed": PULSE_EXE.exists()}
    if name == "cmd":
        cmd = args.get("name")
        if pulse_up():
            pulse("/cmd", {"name": cmd, "arg": args.get("arg")})
        elif cmd in PULSE_CMDS:  # no Pulse: fall back to Windows media keys
            press_key(MEDIA_KEYS[PULSE_CMDS[cmd]])
        return {"ok": True}
    if name == "hide":
        if pulse_up():
            pulse("/hide")
        return {"ok": True}

    ok, msg = ensure_pulse()
    if not ok:
        return {"ok": False, "error": msg}
    if name == "open":
        pulse("/show")
        return {"ok": True}
    if name == "search":
        last = None
        for _ in range(4):  # page may still be loading right after launch
            try:
                return {"ok": True, **pulse("/search", {"q": args.get("q", "")}, timeout=15)}
            except Exception as e:
                last = e
                time.sleep(2)
        return {"ok": False, "error": "Search failed: " + str(last)[:80]}
    if name == "play":
        pulse("/play", {"videoId": args.get("videoId", "")})
        if args.get("show"):
            pulse("/show")
        return {"ok": True}
    return None

# ---------- USB link: keep `adb reverse` alive ----------
def find_adb():
    for p in (shutil.which("adb"), HERE / "platform-tools" / "adb.exe"):
        if p and Path(p).exists():
            return str(p)
    return None


def adb_reverse_loop():
    adb = find_adb()
    if not adb:
        print("adb not found - USB mode won't link automatically. See README.")
        return
    print("adb found:", adb, "- keeping USB link alive")
    flags = subprocess.CREATE_NO_WINDOW if IS_WIN else 0

    def adb_run(*args):
        return subprocess.run([adb, *args], capture_output=True, text=True,
                              timeout=15, creationflags=flags).stdout

    known = set()
    while True:
        try:
            out = adb_run("devices")
            devices = {line.split()[0] for line in out.splitlines()[1:]
                       if line.strip().endswith("\tdevice")}
            for d in devices:
                # Phone's localhost:8765 -> this PC's localhost:8765
                adb_run("-s", d, "reverse", f"tcp:{PORT}", f"tcp:{PORT}")
                if d not in known:  # just plugged in (or PC just booted)
                    adb_run("-s", d, "shell", "am", "start", "-n",
                            "com.deskhub.app/.MainActivity")
            known = devices
        except Exception:
            pass
        time.sleep(5)


# ---------- HTTP ----------
class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _authed(self):
        if KEY is None:
            return True
        q = parse_qs(urlparse(self.path).query)
        return self.headers.get("X-Key") == KEY or q.get("key", [""])[0] == KEY

    def _send(self, code, body, ctype="application/json"):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _wled(self, wpath, args, method):
        ip = parse_qs(urlparse(self.path).query).get("ip", [""])[0]
        if not re.fullmatch(r"(10|172|192)\.[0-9.]{3,11}", ip or ""):
            return self._send(400, {"error": "bad ip"})
        body = json.dumps(args).encode() if args is not None else None
        req = urllib.request.Request(f"http://{ip}{wpath}", data=body, method=method,
                                     headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                return self._send(200, r.read())
        except Exception as e:
            return self._send(502, {"error": str(e)[:100]})

    def do_GET(self):
        path = urlparse(self.path).path
        if path in ("/", "/index.html"):
            return self._send(200, (HERE / "index.html").read_bytes(),
                              "text/html; charset=utf-8")
        if not self._authed():
            return self._send(403, {"error": "bad key"})
        if path.startswith("/api/wled/"):
            return self._wled(path[len("/api/wled"):], None, "GET")
        if path == "/api/music/np":
            return self._send(200, music_action("np", {}))
        if path == "/api/state":
            at = STATE["shutdown_at"]
            if at and at < time.time() - 5:
                STATE["shutdown_at"] = None
            return self._send(200, {
                "shutdown_in": max(0, round(at - time.time())) if STATE["shutdown_at"] else None,
                "shutdown_kind": STATE["shutdown_kind"],
                "idle": idle_seconds(),
            })
        self._send(404, {"error": "not found"})

    def do_POST(self):
        if not self._authed():
            return self._send(403, {"error": "bad key"})
        path = urlparse(self.path).path
        if not path.startswith("/api/"):
            return self._send(404, {"error": "not found"})
        length = int(self.headers.get("Content-Length") or 0)
        try:
            args = json.loads(self.rfile.read(length) or b"{}")
        except json.JSONDecodeError:
            args = {}
        if path.startswith("/api/wled/"):
            return self._wled(path[len("/api/wled"):], args, "POST")
        if path.startswith("/api/music/"):
            try:
                out = music_action(path[len("/api/music/"):], args)
            except Exception as e:
                out = {"ok": False, "error": str(e)[:120]}
            return self._send(200 if out is not None else 404, out or {"error": "not found"})
        ok = do_action(path[5:], args)
        self._send(200 if ok else 404, {"ok": ok})


def main():
    global KEY
    ap = argparse.ArgumentParser()
    ap.add_argument("--lan", action="store_true",
                    help="listen on Wi-Fi too (needs key)")
    opts = ap.parse_args()

    host = "127.0.0.1"
    if opts.lan:
        host = "0.0.0.0"
        key_file = HERE / "deskhub_key.txt"
        if not key_file.exists():
            key_file.write_text(secrets.token_urlsafe(12))
        KEY = key_file.read_text().strip()
        print(f"LAN mode: open http://<this-PC-IP>:{PORT}/?key={KEY} on the phone")

    threading.Thread(target=adb_reverse_loop, daemon=True).start()
    print(f"DeskHub running on http://localhost:{PORT}")
    ThreadingHTTPServer((host, PORT), Handler).serve_forever()


if __name__ == "__main__":
    main()
