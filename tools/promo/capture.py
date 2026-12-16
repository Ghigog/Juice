"""Films Juice for the promo, each part in its own recording: opening and the juice, notes, ticks and crosses
with the shake spurt, then a coach chat (replies from fake_groq.py)."""
import time
from adbkit import *


def add_note(text):
    if not tap_text("Enter new note", wait=3):
        tap(484, 2222)
    time.sleep(0.8)
    type_text(text)
    time.sleep(0.6)
    if not tap_text("Add", wait=4, exact=True):
        key(66)
    time.sleep(2.2)


accel(0, 9.8, 0)
setup_settings()

rec = Recorder("open")
time.sleep(1.5)
ensure_open()
time.sleep(2)
tilt(3.0, [(0, 9.8), (-7, 7), (6, 7.5), (-4, 8.8), (0, 9.8)])
shot("a02_tilt")
for i, note in enumerate(["Call mum about Sunday", "Book dentist appointment", "Buy oat milk", "Finish the slide deck"]):
    add_note(note)
    shot(f"a03_note{i}")
rec.stop()

rec = Recorder("ticks")
time.sleep(2)
tick(); time.sleep(0.5); shot("a06_tick"); time.sleep(2.5)
tilt(1.5, [(0, 9.8), (5, 8), (0, 9.8)])
tick(); time.sleep(0.5); shot("a07_tick2"); time.sleep(2.5)
cross(); time.sleep(0.5); shot("a08_cross"); time.sleep(2.5)
shake(3.0)
time.sleep(0.3); shot("a10_shake")
time.sleep(3)
tilt(3.0, [(0, 9.8), (-8, 6), (8, 6), (0, 9.8)])
time.sleep(1)
rec.stop()

# Coach: turn off On-device only, off camera.
key(4); time.sleep(1); key(3); time.sleep(1)
sh("am", "start", "-n", "com.juice/.MainActivity")
time.sleep(4)
tap_text("On-device only", wait=6, exact=True)
time.sleep(2)
shot("s04_cloud"); dump("s04_cloud")
key(3)
time.sleep(4)

rec = Recorder("coach")
time.sleep(1)
ensure_open()
time.sleep(1.5)
for i in range(10):
    xml = dump()
    title = centre_title(xml)
    print("centre card:", title, flush=True)
    if "Meet Coach" in title:
        break
    rail = [(x, y) for t, d, x, y, b, n in nodes(xml) if "Meet Coach" in t and b[2] < 380]
    if rail:
        tap(*rail[0])
    else:
        sh("input", "swipe", "190", "1800", "190", "1200", "500")
    time.sleep(1.5)
shot("c03_meet")
time.sleep(1.5)
tick()
time.sleep(5)
shot("c04_chat"); dump("c04_chat")
time.sleep(3)
if tap_text("Message the coach", wait=6):
    time.sleep(0.8)
    type_text("I want to run three times a week")
    time.sleep(0.6)
    if not tap_text("Send", wait=3, exact=True):
        key(66)
time.sleep(2); shot("c05_sent")
time.sleep(8); shot("c06_reply"); dump("c06_reply")
time.sleep(3)
rec.stop()
