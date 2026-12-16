"""Films a coach chat: the player ticks Coach Jim's meet card and they talk (replies from fake_groq.py)."""
import time
from adbkit import *


accel(0, 9.8, 0)
time.sleep(25)  # let the launcher settle after boot
setup_settings(cloud=True)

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
time.sleep(4)
if tap_text("Message the coach", wait=6) or tap_text("Message", wait=2):
    time.sleep(0.8)
    type_text("I want to run three times a week")
    time.sleep(0.6)
    if not tap_text("Send", wait=3, exact=True):
        key(66)
time.sleep(2); shot("c05_sent")
time.sleep(7); shot("c06_reply"); dump("c06_reply")
time.sleep(3)
rec.stop()
