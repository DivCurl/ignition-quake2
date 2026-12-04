#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# TIC-101's walk, headless, in the co-op demo match: the presenter joins (notarget, so the monsters
# leave them be), takes the railgun, looks at the floor and holds the Lead Smelter in its band by
# firing single slugs (loop-walk.js); the setpoint steps on its own, then twice from the dashboard's
# stepper; the railgun runs dry (WINDUP lit while it's empty and while the game changes to the
# shotgun); then, the slugs back, the trigger held down overshoots into the Lead Smelter Overheat
# alarm; rockets at the presenter's own feet heat the Windup Furnace; a death trips the line (Man
# Down and its toast); and Game Link's Restart Level, which must not raise Man Down or its toast.
# The dashboard is captured at 1920x1080 and at 960x1080 at each step, the game with its mirror in
# the band, at the windup and after, and the demo's state 4 times a second (state.jsonl, for
# loop-summary.py).
#
#   bash spike/demo/loop.sh [PORT] [RUN]     (default 18104, runs/loop; a gateway set up with
#                                             scripts/setup-ignition-container.sh NAME --demo)
# DevTools ports 9241 to 9243 (Q2_CDP_BASE to change them).
set -euo pipefail
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")"
PORT="${1:-18104}"
RUN="runs/${2:-loop}"
BASE="http://127.0.0.1:$PORT"
CDP="${Q2_CDP_BASE:-9241}"
CHROME="C:/Program Files/Google/Chrome/Application/chrome.exe"
SHOW="$(cygpath -w "$PWD/../browser-client/tools/Showcase.java")"
export Q2_CHROME_GPU="${Q2_CHROME_GPU:-1}"
mkdir -p "$RUN" runs/profile-loop
w() { cygpath -w "$PWD/$1"; }

ID=$(curl -s -m 5 "$BASE/system/quake2/" | python -I -c "import re,sys
h=sys.stdin.read()
m=re.search(r'<tr data-match=\"([a-z0-9]+)\"><td>[a-z0-9]+<br><span class=\"muted\">by Demo</span>', h)
print(m.group(1) if m else '')")
[ -n "$ID" ] || { echo "no demo match on $BASE" >&2; exit 1; }
echo "demo match $ID"

JS="$(tr '\n' ' ' < loop-walk.js)"
# Waits (up to 170 s) until the state route's answer d satisfies the condition (m: d.mirror, a: d.alarm)
waitfor() { echo "js new Promise(r=>{const t0=Date.now();const f=()=>fetch('/system/quake2/demo/state',{cache:'no-store'}).then(x=>x.json()).then(d=>{const m=d.mirror,a=d.alarm;if($1)r('after '+(Date.now()-t0)+' ms: PV '+m.pv+' SP '+m.sp+' OUT '+m.out+' PID '+m.pid+' windup '+m.windup+' IAE '+m.iae+'/'+m.iaePid+' tol '+m.inTol+'/'+m.inTolPid+' line '+m.line+' alarm '+(a.displayPath||'-'));else if(Date.now()-t0>170000)r('timed out');else setTimeout(f,150)}).catch(()=>setTimeout(f,150));f()})"; }
# In the band for 9 s on end (60 answers 150 ms apart)
INBAND="(window.__ib=(m.mode==='MAN: PLAYER'&&Math.abs(m.pv-m.sp)<=1.5&&!m.windup?(window.__ib||0)+1:0))>=60"
# The dashboard's SP stepper: two clicks 2.6 s apart, toward the middle of 64 to 74 (DemoLink takes one command per 2 s)
STEP="js fetch('/system/quake2/demo/state',{cache:'no-store'}).then(x=>x.json()).then(async d=>{const t=d.mirror.sp>=72?'\\u2212':'+';const b=()=>[...document.querySelectorAll('button')].find(x=>x.innerText.trim()===t);if(!b())return 'no '+t+' button';b().click();await new Promise(r=>setTimeout(r,2600));b().click();return 'clicked '+t+' twice from SP '+d.mirror.sp})"
CLICK="(t=>{const b=[...document.querySelectorAll('button')].find(x=>x.innerText.trim().startsWith(t));if(b){b.click();return 'clicked '+t}return 'no button '+t})"
# The toasts seen on the dashboard: "MAN DOWN" counted as it appears
TOASTS="js (()=>{window.__toasts=[];new MutationObserver(()=>{const t=[...document.querySelectorAll('.popup')].map(p=>p.innerText).join(' | ');if(t.includes('MAN DOWN')&&!window.__toastOn){window.__toastOn=true;window.__toasts.push(new Date().toISOString().slice(11,19)+' '+t.replace(/\\n/g,' '))}else if(!t.includes('MAN DOWN')){window.__toastOn=false}}).observe(document.body,{subtree:true,childList:true,characterData:true});return 'watching toasts'})()"
TOASTLOG="js JSON.stringify(window.__toasts)"

cat > "$RUN/game.txt" <<EOF
size 960 1080
page $BASE/system/quake2/
sleep 6000
join $ID Presenter
waitload
cmd notarget; give shotgun; give shells 50; give railgun; give slugs 50; use railgun
sleep 1500
look 0 80
js $JS
js L.start()
$(waitfor "$INBAND")
shot mirror-inband.png view
$(waitfor "m.sp!==72")
sleep 24000
js L.dry(2500)
$(waitfor "m.windup")
sleep 1500
shot mirror-windup.png view
sleep 4000
shot mirror-after.png view
js L.log()
sleep 15000
cmd give slugs 50; use railgun
sleep 2500
js L.spray(6000)
$(waitfor "a.displayPath==='Lead Smelter Overheat'")
sleep 800
shot mirror-overshoot.png view
js L.stop()
sleep 8000
cmd give health 999; give rocket launcher; give rockets 20; use rocket launcher
sleep 1500
look 0 89
cmd +attack
sleep 4000
cmd -attack
$(waitfor "m.windupHeat>=4||a.displayPath==='Integral Windup'")
sleep 1000
shot mirror-damaged.png view
sleep 6000
cmd kill
sleep 3000
shot mirror-mandown.png view
sleep 5000
cmd +attack
sleep 300
cmd -attack
sleep 22000
shot mirror-restarted.png view
js L.log()
EOF

dash() {   # dash FILE CLICKS(1/0)
    cat > "$1" <<EOF
size $2 1080
page $BASE/data/perspective/client/Quake2Showcase/overview
sleep 6000
$TOASTS
$(waitfor "m.line!=='Waiting for a player'")
$(waitfor "$INBAND")
sleep 1000
shot hold.png view
$(waitfor "m.sp!==72")
sleep 8000
shot autostep.png view
$([ "$3" = 1 ] && echo "$STEP" || echo "sleep 2600")
sleep 10000
shot spwrite.png view
$(waitfor "m.windup")
sleep 500
shot windup.png view
$(waitfor "a.displayPath==='Lead Smelter Overheat'")
sleep 2000
shot overshoot.png view
$(waitfor "m.windupHeat>=4||a.displayPath==='Integral Windup'")
sleep 2500
shot damage.png view
$(waitfor "m.manDown")
sleep 1500
shot mandown.png view
$TOASTLOG
$(waitfor "!m.manDown&&m.state==='running'")
sleep 3000
$([ "$3" = 1 ] && echo "js ${CLICK}('Restart Level')" || echo "sleep 100")
sleep 14000
shot restarted.png view
$TOASTLOG
$(waitfor "true")
EOF
}
dash "$RUN/wide.txt" 1920 1
dash "$RUN/compact.txt" 960 0

Q2_CDP_PORT=$CDP java "$SHOW" "$CHROME" "$(w "$RUN/game.txt")" "$(w "$RUN/game")" "$(w runs/profile-loop)" > "$RUN/game.log" 2>&1 &
GAME=$!
sleep 3
Q2_CDP_PORT=$((CDP + 1)) java "$SHOW" "$CHROME" "$(w "$RUN/wide.txt")" "$(w "$RUN/wide")" > "$RUN/wide.log" 2>&1 &
WIDE=$!
sleep 3
Q2_CDP_PORT=$((CDP + 2)) java "$SHOW" "$CHROME" "$(w "$RUN/compact.txt")" "$(w "$RUN/compact")" > "$RUN/compact.log" 2>&1 &
COMPACT=$!

# The demo's state 4 times a second while the presenter plays
: > "$RUN/state.jsonl"
while kill -0 $GAME 2>/dev/null; do
    printf '{"t":%s,"s":' "$(date +%s.%N | cut -c1-14)" >> "$RUN/state.jsonl"
    curl -s -m 2 "$BASE/system/quake2/demo/state" >> "$RUN/state.jsonl" || printf 'null' >> "$RUN/state.jsonl"
    echo "}" >> "$RUN/state.jsonl"
    sleep 0.25
done
wait $GAME $WIDE $COMPACT || true
grep -h "^  \|rror" "$RUN/game.log" "$RUN/wide.log" "$RUN/compact.log" | cut -c1-400 || true
ls "$RUN"/game "$RUN"/wide "$RUN"/compact 2>/dev/null
