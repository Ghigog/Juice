"""First pass: launch Juice, get past onboarding and permissions, open the overlay and save what the screens look like."""
import time
from adbkit import *

sh("am", "start", "-n", "com.juice/.MainActivity")
time.sleep(6)
shot("01_launch"); dump("01_launch")
key(4)  # back out of the overlay-permission settings page if it opened
time.sleep(2)
shot("02_after_back"); dump("02_after_back")
tap_text("Got it")
time.sleep(3)
shot("03_settings"); dump("03_settings")
rec = Recorder("explore")
key(3)  # home: the slice handle should sit over the launcher
time.sleep(4)
shot("04_home"); dump("04_home")
w, h = map(int, re.findall(r"\d+", sh("wm", "size"))[-2:])
hx, hy = w // 2, int(h * 0.075)
gesture([[(hx, hy), (hx, hy + 200), (hx, hy + 420)]])
time.sleep(4)
shot("05_overlay"); dump("05_overlay")
time.sleep(3)
shot("06_overlay_settled")
for i, note in enumerate(["Call mum about Sunday", "Buy oat milk", "Gym at 7am tomorrow"]):
    if tap_text("Enter new note"):
        time.sleep(1)
        type_text(note)
        time.sleep(0.5)
        shot(f"07_typed_{i}")
        key(66)
        time.sleep(3)
        shot(f"08_saved_{i}"); dump(f"08_saved_{i}")
xml = dump("09_cards")
card = find("Draw a check", xml)
print("card hint", card)
x1, y1, x2, y2 = (0, int(h * 0.3), w, int(h * 0.6)) if not card else (card[2][0], card[2][1] - 500, card[2][2], card[2][1])
cw, ch = x2 - x1, y2 - y1
gesture([[(x1 + int(cw * .25), y1 + int(ch * .5)), (x1 + int(cw * .42), y1 + int(ch * .75)), (x1 + int(cw * .78), y1 + int(ch * .25))]])
time.sleep(0.4); shot("10_tick_mid"); time.sleep(3); shot("11_after_tick"); dump("11_after_tick")
gesture([[(x1 + int(cw * .25), y1 + int(ch * .25)), (x1 + int(cw * .75), y1 + int(ch * .8))],
         [(x1 + int(cw * .75), y1 + int(ch * .25)), (x1 + int(cw * .25), y1 + int(ch * .8))]])
time.sleep(0.4); shot("12_cross_mid"); time.sleep(3); shot("13_after_cross"); dump("13_after_cross")
rec.stop()
print("screen", w, h)
