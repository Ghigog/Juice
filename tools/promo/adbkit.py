"""Small adb helpers for driving the Juice app on an emulator for promo capture."""
import os, re, subprocess, time, xml.etree.ElementTree as ET

OUT = os.environ.get("PROMO_OUT", "promo-out")
os.makedirs(OUT, exist_ok=True)


def sh(*args, check=False):
    r = subprocess.run(["adb", "shell", *args], capture_output=True, text=True)
    if check and r.returncode:
        raise RuntimeError(r.stderr)
    return r.stdout


def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, text=True).stdout


def shot(name):
    with open(f"{OUT}/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
    print("shot", name, flush=True)


def dump(name=None):
    sh("uiautomator", "dump", "/sdcard/ui.xml")
    xml = sh("cat", "/sdcard/ui.xml")
    if name:
        with open(f"{OUT}/{name}.xml", "w") as f:
            f.write(xml)
    return xml


def nodes(xml):
    try:
        root = ET.fromstring(xml[xml.index("<"):])
    except Exception:
        return []
    out = []
    for n in root.iter("node"):
        b = re.findall(r"\d+", n.get("bounds", ""))
        if len(b) == 4:
            x1, y1, x2, y2 = map(int, b)
            out.append((n.get("text", ""), n.get("content-desc", ""), (x1 + x2) // 2, (y1 + y2) // 2, (x1, y1, x2, y2), n))
    return out


def find(text, xml=None, exact=False):
    xml = xml or dump()
    for t, d, x, y, b, n in nodes(xml):
        for s in (t, d):
            if (s == text) if exact else (text.lower() in s.lower()):
                return x, y, b
    return None


def tap(x, y):
    sh("input", "tap", str(x), str(y))


def tap_text(text, wait=5.0, exact=False):
    end = time.time() + wait
    while time.time() < end:
        xml = dump()
        if "isn't responding" in xml:  # a slow emulator's ANR dialog: let the app keep going
            w = find("Wait", xml, exact=True)
            if w:
                tap(w[0], w[1])
                print("dismissed ANR", flush=True)
                time.sleep(1)
                continue
        f = find(text, xml, exact=exact)
        if f:
            tap(f[0], f[1])
            print("tapped", text, f[:2], flush=True)
            return True
        time.sleep(0.5)
    print("NOT FOUND", text, flush=True)
    return False


def gesture(strokes, step_ms=16, pause_between=0.12):
    """Draws finger strokes: each stroke is a list of (x, y) points, interpolated so it moves like a finger."""
    for pts in strokes:
        cmds = [f"input motionevent DOWN {pts[0][0]} {pts[0][1]}"]
        for (ax, ay), (bx, by) in zip(pts, pts[1:]):
            n = max(4, int(((bx - ax) ** 2 + (by - ay) ** 2) ** 0.5 / 25))
            for i in range(1, n + 1):
                cmds.append(f"input motionevent MOVE {int(ax + (bx - ax) * i / n)} {int(ay + (by - ay) * i / n)}")
        cmds.append(f"input motionevent UP {pts[-1][0]} {pts[-1][1]}")
        sh(" ; ".join(cmds))
        time.sleep(pause_between)


def type_text(s, gap=0.12):
    """Types a word at a time; one long `input text` drops letters in Compose fields."""
    for i, word in enumerate(s.split(" ")):
        if i:
            key(62)
            time.sleep(gap)
        for chunk in [word[j:j + 3] for j in range(0, len(word), 3)]:
            sh("input", "text", chunk)
            time.sleep(gap)


def accel(x, y, z=0.0):
    adb("emu", "sensor", "set", "acceleration", f"{x:.2f}:{y:.2f}:{z:.2f}")


def tilt(seconds, frames):
    """Eases the phone through [(x, y), ...] gravity keyframes over [seconds], so the juice sloshes."""
    import math
    n = int(seconds * 20)
    for i in range(n + 1):
        t = i / n * (len(frames) - 1)
        k = min(int(t), len(frames) - 2)
        f = (1 - math.cos((t - k) * math.pi)) / 2
        (ax, ay), (bx, by) = frames[k], frames[k + 1]
        accel(ax + (bx - ax) * f, ay + (by - ay) * f, 2.0)
        time.sleep(seconds / n)


def shake(seconds, strength=30.0):
    end = time.time() + seconds
    s = 1
    while time.time() < end:
        accel(s * strength, 9.8, 0)
        s = -s
        time.sleep(0.05)
    accel(0, 9.8, 0)


def key(code):
    sh("input", "keyevent", str(code))


class Recorder:
    """screenrecord caps each file at 180 s, so record in short named segments."""

    def __init__(self, name, limit=170):
        self.name = name
        self.p = subprocess.Popen(["adb", "shell", "screenrecord", "--bit-rate", "8000000", "--time-limit", str(limit), f"/sdcard/{name}.mp4"])

    def stop(self):
        sh("pkill", "-INT", "screenrecord")
        self.p.wait(timeout=30)
        time.sleep(1.5)
        adb("pull", f"/sdcard/{self.name}.mp4", f"{OUT}/{self.name}.mp4")
        print("recorded", self.name, flush=True)


W, H = 1080, 2400
HANDLE = (540, 180)
CAPTURE = (484, 2222)


def open_overlay():
    gesture([[HANDLE, (HANDLE[0], HANDLE[1] + 200), (HANDLE[0], HANDLE[1] + 420)]])


def card_box():
    return 420, 1000, 1000, 1640  # the centre card's drawing area, clear of the title and buttons


def tick():
    x1, y1, x2, y2 = card_box(); cw, ch = x2 - x1, y2 - y1
    gesture([[(x1 + int(cw * .22), y1 + int(ch * .50)), (x1 + int(cw * .32), y1 + int(ch * .62)),
              (x1 + int(cw * .42), y1 + int(ch * .74)), (x1 + int(cw * .60), y1 + int(ch * .48)),
              (x1 + int(cw * .80), y1 + int(ch * .22))]])


def cross():
    x1, y1, x2, y2 = card_box(); cw, ch = x2 - x1, y2 - y1
    gesture([[(x1 + int(cw * .25), y1 + int(ch * .25)), (x1 + int(cw * .75), y1 + int(ch * .78))],
             [(x1 + int(cw * .75), y1 + int(ch * .25)), (x1 + int(cw * .25), y1 + int(ch * .78))]], pause_between=0.08)


def centre_title(xml):
    for t, d, x, y, b, n in nodes(xml):
        if b[0] > 380 and 650 < y < 1000 and t:
            return t
    return ""


def ensure_open(tries=4):
    """Swipes the slice handle until the overlay is up (the service can take a moment to place it)."""
    for _ in range(tries):
        open_overlay()
        end = time.time() + 18  # the swap from handle to overlay is slow on a software-rendered emulator
        while time.time() < end:
            time.sleep(1.5)
            if overlay_up():
                return True
        print("overlay not open, retrying", flush=True)
        key(3)
        time.sleep(3)
    return False


def setup_settings(cloud=False):
    sh("am", "start", "-n", "com.juice/.MainActivity")
    tap_text("Got it", wait=25, exact=True)
    time.sleep(2)
    # The key field has no text of its own; it sits to the left of the Paste button.
    paste = None
    end = time.time() + 15
    while not paste and time.time() < end:
        paste = find("Paste", exact=True)
        time.sleep(0.5)
    paste = paste or (755, 1270, None)
    if paste:
        tap(paste[0] - 450, paste[1])
        time.sleep(1.5)
        type_text("gsk_promo_demo")
        time.sleep(0.8)
        tap_text("Save", wait=5, exact=True)
        time.sleep(4)
    shot("s02_key"); dump("s02_key")
    if cloud:
        tap_text("On-device only", wait=5, exact=True)
        time.sleep(2)
        shot("s02b_cloud"); dump("s02b_cloud")
    for _ in range(4):
        if find("Electric Citrus") or not find("Settings"):
            break
        sh("input", "swipe", "540", "1900", "540", "900", "600")
        time.sleep(1)
    tap_text("Electric Citrus", wait=3)
    time.sleep(1.5)
    shot("s03_flavour"); dump("s03_flavour")
    key(3)
    time.sleep(5)


def pixel(x, y):
    import struct
    raw = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True).stdout
    w, h = struct.unpack("<II", raw[:8])
    off = len(raw) - w * h * 4  # header is 12 or 16 bytes depending on the release
    i = off + (y * w + x) * 4
    return raw[i], raw[i + 1], raw[i + 2]


def overlay_up():
    """The overlay's Add button (accent orange) sits bottom right; uiautomator can't read the screen while the juice moves."""
    r, g, b = pixel(969, 2222)
    print("add button pixel", (r, g, b), flush=True)
    # Home shows the white search bar there; the open overlay shows its dark ground or the orange Add button.
    return max(r, g, b) < 70 or (r > 180 and 60 < g < 200 and b < 110)
