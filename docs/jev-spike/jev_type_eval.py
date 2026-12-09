#!/usr/bin/env python3
"""Spike: how well does jev (TypeSafe's System One model) pick a Juice card type?

Reads the labelled rows of TypeCorpusTest.kt (or a TSV of `text<TAB>Type`), asks jev one
Choice question (the six card types) plus four Noul questions per capture in a single
request, and prints accuracy, the rows it gets wrong, and latency.

    export TYPESAFE_API_KEY=...          # from console.typesafe.ai
    python3 jev_type_eval.py core/src/test/kotlin/com/juice/core/intake/TypeCorpusTest.kt
    python3 jev_type_eval.py my_captures.tsv --threshold 0.67
    python3 jev_type_eval.py <file> --dry-run   # print the first request, call nothing

Standard library only. Request shape follows docs.typesafe.ai/api/system-one (Dec 2026).
"""
import argparse, json, os, re, statistics, sys, time, urllib.request, urllib.error

API = "https://api.typesafe.ai/v1/systemone"
TYPES = {
    "Note": "A plain thought, fact, idea or observation. Nothing to do, or only a wish ('I'd like to... one day'). Prose with commas or a colon is still a Note.",
    "Task": "One actionable thing to do, with no date, time or deadline and no repetition.",
    "Goal": "One thing to do or attend that names a specific date, day, time or deadline. Not repeating, and not a series of steps.",
    "Routine": "A habit that repeats on a cadence: every day, daily, weekly, every Sunday, every other day.",
    "List": "Several separate short items or tasks (a shopping list, a packing list, bullet lines) with no date or deadline.",
    "Project": "Several separate steps or items together with a date, day or deadline.",
}
QUESTIONS = {
    "type": {"type": "choice", "instructions": "Which kind of card is this quick capture from a personal productivity app?", "criteria": TYPES},
    "has_date": {"type": "noul", "instructions": "Does the capture name a date, weekday, clock time or deadline by which or on which something happens?"},
    "repeats": {"type": "noul", "instructions": "Does the capture describe something that repeats on a schedule?"},
    "several_items": {"type": "noul", "instructions": "Does the capture enumerate three or more separate items or steps, or use bullet lines?"},
    "actionable": {"type": "noul", "instructions": "Is the capture something the writer intends to do, rather than a thought, fact or idea?"},
}

def rows_from(path):
    src = open(path, encoding="utf-8").read()
    if path.endswith(".kt"):
        found = re.findall(r'row\("((?:[^"\\]|\\.)*)",\s*ItemType\.(\w+)\)', src)
        return [(json.loads('"' + t.replace("\\'", "'").replace("\\$", "$") + '"'), ty) for t, ty in found]
    return [tuple(l.rsplit("\t", 1)) for l in src.splitlines() if "\t" in l]

def ask(text, key, model):
    body = json.dumps({"model": model, "state": text, "questions": QUESTIONS}).encode()
    req = urllib.request.Request(API, body, {"Authorization": f"Bearer {key}", "Content-Type": "application/json"})
    start = time.perf_counter()
    with urllib.request.urlopen(req, timeout=30) as r:
        out = json.load(r)
    return out, (time.perf_counter() - start) * 1000

def main():
    p = argparse.ArgumentParser()
    p.add_argument("file")
    p.add_argument("--model", default="jev-1.14.0", help="pinned so a moved alias cannot change the numbers")
    p.add_argument("--threshold", type=float, default=0.67, help="top probability under which jev would defer to the rules")
    p.add_argument("--dry-run", action="store_true")
    a = p.parse_args()
    rows = rows_from(a.file)
    if not rows: sys.exit("no rows found")
    if a.dry_run:
        print(f"{len(rows)} rows; first request:")
        print(json.dumps({"model": a.model, "state": rows[0][0], "questions": QUESTIONS}, indent=2)); return
    key = os.environ.get("TYPESAFE_API_KEY") or sys.exit("set TYPESAFE_API_KEY")
    right = sure = sure_right = 0; ms = []; tokens = 0
    for text, expected in rows:
        try:
            out, took = ask(text, key, a.model)
        except urllib.error.HTTPError as e:
            sys.exit(f"HTTP {e.code}: {e.read().decode()[:300]}")
        ans = out["answers"]; t = ans["type"]; ptop = t["probabilities"][t["choice"]]
        ms.append(took); tokens += out["usage"]["input_tokens"]
        ok = t["choice"] == expected; right += ok
        if ptop >= a.threshold: sure += 1; sure_right += ok
        if not ok or ptop < a.threshold:
            nouls = " ".join(f"{k}={ans[k]['noul']:.2f}" for k in QUESTIONS if k != "type")
            print(f"{'MISS' if not ok else 'weak'} p={ptop:.2f} want {expected:<8} got {t['choice']:<8} | {nouls} | {text[:70]!r}")
    n = len(rows); ms.sort()
    print(f"\naccuracy            {right}/{n}")
    print(f"at p>={a.threshold:.2f}          {sure_right}/{sure} answered, {n - sure} deferred to the rules")
    print(f"latency ms          median {statistics.median(ms):.0f}, p90 {ms[int(n * 0.9) - 1]:.0f}, max {ms[-1]:.0f}")
    print(f"input tokens        {tokens} (about ${tokens * 0.042 / 1e6:.6f} at $0.042/Mtok)")

if __name__ == "__main__":
    main()
