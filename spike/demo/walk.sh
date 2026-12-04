#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The demo's walk-through, headless: three Chromes at once (spike/browser-client/tools/Showcase.java,
# on the GPU). The left one is the presenter's Perspective window (Quake2Showcase/overview at half the
# screen, its compact layout), the right one the game: the start page, then the demo match, played.
# A third takes the dashboard at 1920x1080. Each waits until the plant sees the featured player
# (demo/state: the line no longer "Waiting for a player"), then follows one timeline: walk, a chat
# line from Perspective, sustained railgun fire (with notarget: the monsters leave the presenter be) (the Lead Smelter past its limit: the High alarm), acknowledge,
# a death (Man Down and the toast), the manual trip, clear, restart the level. At each step
# both windows are captured and SideBySide.java puts each pair on one 1920x1080 picture.
#
#   bash spike/demo/walk.sh [PORT] [RUN]     (default 18104, runs/walk; a gateway set up with
#                                             scripts/setup-ignition-container.sh NAME --demo)
# DevTools ports 9240 to 9242 (Q2_CDP_BASE to change them).
set -euo pipefail
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")"
PORT="${1:-18104}"
RUN="runs/${2:-walk}"
BASE="http://127.0.0.1:$PORT"
CDP="${Q2_CDP_BASE:-9240}"
CHROME="C:/Program Files/Google/Chrome/Application/chrome.exe"
SHOW="$(cygpath -w "$PWD/../browser-client/tools/Showcase.java")"
mkdir -p "$RUN" runs/profile-right
w() { cygpath -w "$PWD/$1"; }

ID=$(curl -s -m 5 "$BASE/system/quake2/" | python -I -c "import re,sys
h=sys.stdin.read()
m=re.search(r'<tr data-match=\"([a-z0-9]+)\"><td>[a-z0-9]+<br><span class=\"muted\">by Demo</span>', h)
print(m.group(1) if m else '')")
[ -n "$ID" ] || { echo "no demo match on $BASE" >&2; exit 1; }
echo "demo match $ID"

# Waits (in the page) until the plant follows a player: the timelines start together from there
SYNC="js new Promise(r=>{const t=setInterval(()=>fetch('/system/quake2/demo/state',{cache:'no-store'}).then(x=>x.json()).then(j=>{if(j.mirror&&j.mirror.line!=='Waiting for a player'){clearInterval(t);r('synced: '+j.mirror.line)}}).catch(()=>{}),250)})"
# A Perspective button by its text; the plant alarm row by its text, then the table's Acknowledge
CLICK="(t=>{const b=[...document.querySelectorAll('button')].find(x=>x.innerText.trim().startsWith(t));if(b){b.click();return 'clicked '+t}return 'no button '+t})"
ACK="(()=>{const h=[...document.querySelectorAll('*')].filter(e=>e.children.length===0&&e.textContent.includes('Lead Smelter Overheat')&&e.closest('.ia_table__body__row'));if(!h.length)return 'no table row';const r=h[0].closest('.ia_table__body__row');r.querySelector('label.ia_checkbox').click();setTimeout(()=>document.querySelector('button.ackAlarmsButton').click(),700);return 'checked, acknowledging'})()"
STATE="js JSON.stringify({mirror:!!document.querySelector('.demo-mirror'),line:(document.getElementById('demoLineState')||{}).textContent,banner:getComputedStyle(document.querySelector('.demo-banner')).display,pulse:document.querySelector('.demo-pulse').className})"
PLANT="js fetch('/system/quake2/demo/state').then(r=>r.text())"

cat > "$RUN/left.txt" <<EOF
size 960 1080
page $BASE/data/perspective/client/Quake2Showcase/overview
sleep 9000
shot s01.png view
$SYNC
sleep 3000
shot s02.png view
sleep 2500
shot s03.png view
sleep 3000
js ${CLICK}('Send')
sleep 2000
shot s04.png view
sleep 18500
shot s05.png view
$PLANT
sleep 3000
js $ACK
sleep 4000
shot s06.png view
sleep 8000
shot s07.png view
$PLANT
sleep 8000
js ${CLICK}('Trip')
sleep 23000
shot s08.png view
sleep 3000
js ${CLICK}('Clear')
sleep 4000
js ${CLICK}('Restart Level')
sleep 8000
shot s09.png view
$PLANT
EOF

cat > "$RUN/right.txt" <<EOF
size 960 1080
page $BASE/system/quake2/
sleep 9000
shot s01.png view
join $ID Presenter
waitload
cmd notarget
shot s02.png view
sleep 1000
down w
sleep 1500
shot s03.png view
sleep 2000
up w
sleep 3000
shot s04.png view
sleep 1500
cmd give railgun; give slugs; use railgun
sleep 2000
cmd +attack
sleep 12000
cmd -attack
sleep 3000
shot s05.png view
$STATE
sleep 7000
shot s06.png view
sleep 4000
cmd kill
sleep 4000
shot s07.png view
$STATE
sleep 4000
cmd +attack
sleep 300
cmd -attack
sleep 26700
shot s08.png view
$STATE
sleep 15000
shot s09.png view
EOF

cat > "$RUN/wide.txt" <<EOF
size 1920 1080
page $BASE/data/perspective/client/Quake2Showcase/overview
sleep 6000
$SYNC
sleep 5500
shot normal.png view
sleep 23500
shot alarm.png view
sleep 15000
shot down.png view
EOF

Q2_CDP_PORT=$CDP java "$SHOW" "$CHROME" "$(w "$RUN/left.txt")" "$(w "$RUN/left")" > "$RUN/left.log" 2>&1 &
LEFT=$!
Q2_CDP_PORT=$((CDP + 1)) java "$SHOW" "$CHROME" "$(w "$RUN/right.txt")" "$(w "$RUN/right")" "$(w runs/profile-right)" > "$RUN/right.log" 2>&1 &
RIGHT=$!
Q2_CDP_PORT=$((CDP + 2)) java "$SHOW" "$CHROME" "$(w "$RUN/wide.txt")" "$(w "$RUN/wide")" > "$RUN/wide.log" 2>&1 &
WIDE=$!

wait $LEFT $RIGHT $WIDE || true
for n in 01 02 03 04 05 06 07 08 09; do
    if [ -f "$RUN/left/s$n.png" ] && [ -f "$RUN/right/s$n.png" ]; then
        java SideBySide.java "$RUN/left/s$n.png" "$RUN/right/s$n.png" "$RUN/step-$n.png" || echo "step $n not composed"
    fi
done
grep -h "^  \|rror" "$RUN/left.log" "$RUN/right.log" "$RUN/wide.log" | cut -c1-260
ls "$RUN"
