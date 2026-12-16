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
# Only Coach Jim is unlocked at this level, so his meet card is the centre card.
shot("c03_meet")
time.sleep(1.5)
tick()
time.sleep(5)
shot("c04_chat"); dump("c04_chat")
time.sleep(4)
if not tap_text("Message the coach", wait=6):
    tap(480, 2222)  # the chat input, at the bottom like the capture field
if True:
    time.sleep(0.8)
    type_text("I want to run three times a week")
    time.sleep(0.6)
    if not tap_text("Send", wait=3, exact=True):
        key(66)
time.sleep(2); shot("c05_sent")
time.sleep(7); shot("c06_reply"); dump("c06_reply")
time.sleep(3)
rec.stop()
