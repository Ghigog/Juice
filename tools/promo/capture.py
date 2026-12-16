"""Films Juice for the promo: notes, ticks and crosses, the juice sloshing and the shake spurt, then a coach chat."""
import time
from adbkit import *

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


def add_note(text, first):
    if not tap_text("Enter new note", wait=2):
        tap(*CAPTURE)
    time.sleep(0.8)
    type_text(text)
    time.sleep(0.6)
    if not tap_text("Add", wait=4, exact=True):
        key(66)
    time.sleep(1.8)


# --- setup, off camera ---
accel(0, 9.8, 0)
sh("am", "start", "-n", "com.juice/.MainActivity")
time.sleep(6)
tap_text("Got it")
time.sleep(2)
shot("s01_settings"); dump("s01_settings")
# A Groq key for the stand-in server, so the coach can talk later.
if tap_text("Groq key", wait=3):
    time.sleep(1)
    type_text("gsk_promo_demo")
    time.sleep(0.5)
    key(4)
    tap_text("Save", wait=3, exact=True)
    time.sleep(3)
shot("s02_key"); dump("s02_key")
# Electric Citrus, the orange flavour that matches the logo.
for _ in range(4):
    if find("Electric Citrus"):
        break
    sh("input", "swipe", "540", "1900", "540", "700", "400")
    time.sleep(1)
tap_text("Electric Citrus", wait=3)
time.sleep(1.5)
shot("s02b_flavour"); dump("s02b_flavour")
key(3)
time.sleep(3)

# --- segment 1: open, slosh, notes, ticks, cross, shake ---
rec = Recorder("seg1")
time.sleep(1.5)
open_overlay()
time.sleep(2.5)
shot("a01_open")
tilt(3.0, [(0, 9.8), (-7, 7), (6, 7.5), (-4, 8.8), (0, 9.8)])
shot("a02_tilt")
for i, note in enumerate(["Call mum about Sunday", "Book dentist appointment", "Buy oat milk", "Finish the slide deck"]):
    add_note(note, i == 0)
    shot(f"a03_note{i}")
dump("a04_after_notes")
time.sleep(1.0)
shot("a05_cards"); dump("a05_cards")
time.sleep(1)
tick(); time.sleep(0.5); shot("a06_tick"); time.sleep(2.2)
tilt(1.5, [(0, 9.8), (5, 8), (0, 9.8)])
tick(); time.sleep(0.5); shot("a07_tick2"); time.sleep(2.2)
cross(); time.sleep(0.5); shot("a08_cross"); time.sleep(2.5)
shot("a09_before_shake"); dump("a09_before_shake")
shake(3.0)
time.sleep(0.3); shot("a10_shake")
time.sleep(3)
tilt(3.0, [(0, 9.8), (-8, 6), (8, 6), (0, 9.8)])
shot("a11_end")
rec.stop()

# --- coach: turn off On-device only from Settings, off camera ---
key(4); time.sleep(1); key(3); time.sleep(1)
sh("am", "start", "-n", "com.juice/.MainActivity")
time.sleep(4)
tap_text("On-device only", wait=4)
time.sleep(1.5)
shot("s03_cloud"); dump("s03_cloud")
key(3)
time.sleep(2)

rec = Recorder("seg2")
time.sleep(1)
open_overlay()
time.sleep(2.5)
shot("b01_open"); dump("b01_open")
found = False


def centre_title(xml):
    for t, d, x, y, b, n in nodes(xml):
        if b[0] > 380 and 650 < y < 1000 and t:
            return t
    return ""


for i in range(10):
    xml = dump()
    title = centre_title(xml)
    print("centre card:", title, flush=True)
    if "Meet Coach" in title:
        found = True
        break
    rail = [(x, y) for t, d, x, y, b, n in nodes(xml) if "Meet Coach" in t and b[2] < 380]
    if rail:
        tap(*rail[0])
    else:
        sh("input", "swipe", "190", "1800", "190", "1200", "500")
    time.sleep(1.5)
time.sleep(1)
tick()
time.sleep(4)
shot("b03_chat"); dump("b03_chat")
time.sleep(4)
shot("b03b_chat"); dump("b03b_chat")
if tap_text("Message the coach", wait=3) or tap_text("Message", wait=2):
    time.sleep(0.8)
    type_text("I want to run three times a week")
    time.sleep(0.6)
    tap_text("Send", wait=3, exact=True)
time.sleep(2); shot("b04_sent")
time.sleep(6); shot("b05_reply"); dump("b05_reply")
time.sleep(3)
rec.stop()
