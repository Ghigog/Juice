"""Temporary: updates main's debug APK to the alpha APK on an emulator and compares juice timings."""
import sys, time
from adbkit import *
NOW = int(sh("date", "+%s")) * 1000
XML = f"""<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="categories">{{&quot;main&quot;:{{&quot;juice&quot;:7000,&quot;meter&quot;:100.0}}}}</string><long name="savedAt" value="{NOW}" /></map>"""
def install(p): print("install", p, adb("install", "-r", p).strip(), flush=True)
def open_overlay(tag):
    sh("am", "start", "-n", "com.juice/.MainActivity"); time.sleep(8)
    if tag == "debug":
        shot("debug_launch"); tap_text("Got it"); time.sleep(2)
    key(3); time.sleep(5)
    w, h = map(int, re.findall(r"\d+", sh("wm", "size"))[-2:])
    hx, hy = w // 2, int(h * 0.075)
    adb("logcat", "-c")
    gesture([[(hx, hy), (hx, hy + 200), (hx, hy + 420)]]); time.sleep(6)
    shot(tag + "_overlay")
    for i in range(12):  # tilt the phone back and forth so the juice keeps moving
        adb("emu", "sensor", "set", "acceleration", "4:8.9:0" if i % 2 else "-4:8.9:0"); time.sleep(1.5)
        if i == 6: shot(tag + "_tilted")
    log = adb("logcat", "-d", "-v", "brief")
    print("==", tag); 
    for l in log.splitlines():
        if "JuiceLiquid" in l or "FATAL" in l or ("AndroidRuntime" in l and " E" in l[:3]) or l.startswith("E/AndroidRuntime"): print(l[:220])
    print("pid", sh("pidof", "com.juice").strip(), flush=True)
adb("root")
time.sleep(3)
install("main-debug.apk")
sh("appops", "set", "com.juice", "SYSTEM_ALERT_WINDOW", "allow"); sh("pm", "grant", "com.juice", "android.permission.POST_NOTIFICATIONS")
sh("settings", "put", "global", "hide_error_dialogs", "1")
open("/tmp/e.xml", "w").write(XML); adb("push", "/tmp/e.xml", "/data/local/tmp/e.xml")
sh("run-as", "com.juice", "mkdir", "-p", "shared_prefs"); sh("run-as", "com.juice", "cp", "/data/local/tmp/e.xml", "shared_prefs/economy.xml")
open_overlay("debug")
install("alpha.apk")
print("flags", [l.strip() for l in sh("dumpsys", "package", "com.juice").splitlines() if "flags=[" in l][:1])
open_overlay("alpha")
