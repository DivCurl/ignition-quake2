# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# TIC-101 from a loop.sh run's state.jsonl: a line whenever something changes (PV by a degree, SP,
# WINDUP, the line's state), then the numbers that tell whether the tuning plays: each WINDUP's dip
# and how long PV took back into the band, the peak after the spray, and the last scores.
#
#   python spike/demo/loop-summary.py spike/demo/runs/loop/state.jsonl
import json
import sys

rows = []
for line in open(sys.argv[1], encoding="utf-8"):
    try:
        r = json.loads(line)
    except ValueError:
        continue
    if r.get("s"):
        rows.append(r)
t0 = rows[0]["t"]
prev = None
for r in rows:
    m, a = r["s"]["mirror"], r["s"].get("alarm", {})
    key = (round(m["pv"]), m["windup"], m["sp"], m["state"], a.get("displayPath"), m["mode"])
    if key != prev:
        print("%6.1f %-11s pv %5.1f sp %4.1f out %3.0f pid %3.0f %s iae %4.0f/%4.0f tol %3.0f/%3.0f %-9s wz3 %5.1f alarm %s"
              % (r["t"] - t0, m["mode"], m["pv"], m["sp"], m["out"], m["pid"], "WU" if m["windup"] else "  ", m["iae"], m["iaePid"],
                 m["inTol"], m["inTolPid"], m["state"], m["windupZ3"], a.get("displayPath", "-")))
        prev = key
# WINDUP: from its start, PV's lowest in the next 8 s against SP, and the time back within the band
print()
for i, r in enumerate(rows):
    m = r["s"]["mirror"]
    if m["windup"] and (i == 0 or not rows[i - 1]["s"]["mirror"]["windup"]):
        start = r["t"]
        after = [x for x in rows[i:] if x["t"] - start <= 15]
        lit = next((x["t"] - start for x in after if not x["s"]["mirror"]["windup"]), None)
        low = min(x["s"]["mirror"]["pv"] - x["s"]["mirror"]["sp"] for x in after if x["t"] - start <= 8)
        back, out = None, False
        for x in after:
            e = abs(x["s"]["mirror"]["pv"] - x["s"]["mirror"]["sp"])
            if e > x["s"]["mirror"]["band"]:
                out = True
            elif out:
                back = x["t"] - start
                break
        print("windup at %6.1f s, lit %s: PV %+.1f from SP at its lowest%s" % (
            start - t0, "%.1f s" % lit if lit is not None else "past 15 s", low,
            "" if not out else (", back in the band %.1f s after it began" % back if back else ", not back within 15 s")))
peak = max(rows, key=lambda x: x["s"]["mirror"]["pv"] - x["s"]["mirror"]["sp"])
print("highest: PV %.1f at SP %.1f, %.1f s in" % (peak["s"]["mirror"]["pv"], peak["s"]["mirror"]["sp"], peak["t"] - t0))
last = [r for r in rows if r["s"]["mirror"]["iae"] >= 0]
if last:
    m = last[-1]["s"]["mirror"]
    print("last scores: IAE %d (PID %d), in tolerance %d %% (PID %d %%)" % (m["iae"], m["iaePid"], m["inTol"], m["inTolPid"]))
downs = [r["t"] - t0 for i, r in enumerate(rows) if r["s"]["mirror"]["manDown"] and (i == 0 or not rows[i - 1]["s"]["mirror"]["manDown"])]
print("Man Down at: %s" % ", ".join("%.1f s" % d for d in downs) if downs else "Man Down: never")
