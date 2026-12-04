#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Checks the Windup Furnace: damage the featured player takes heats it, and enough of it raises
# "Integral Windup". Two Chromes (spike/browser-client/tools/Showcase.java, on the GPU): the
# presenter, who raises their health (the demo match has cheats on), looks at the floor and fires
# rockets at their own feet, and the dashboard at 1920x1080.
#
#   bash spike/demo/windup.sh [PORT] [RUN]     (default 18104, runs/windup)
# DevTools ports 9243 and 9244 (Q2_CDP_BASE to change them).
set -euo pipefail
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")"
PORT="${1:-18104}"
RUN="runs/${2:-windup}"
BASE="http://127.0.0.1:$PORT"
CDP="${Q2_CDP_BASE:-9243}"
CHROME="C:/Program Files/Google/Chrome/Application/chrome.exe"
SHOW="$(cygpath -w "$PWD/../browser-client/tools/Showcase.java")"
mkdir -p "$RUN" runs/profile-windup
w() { cygpath -w "$PWD/$1"; }

ID=$(curl -s -m 5 "$BASE/system/quake2/" | python -I -c "import re,sys
h=sys.stdin.read()
m=re.search(r'<tr data-match=\"([a-z0-9]+)\"><td>[a-z0-9]+<br><span class=\"muted\">by Demo</span>', h)
print(m.group(1) if m else '')")
[ -n "$ID" ] || { echo "no demo match on $BASE" >&2; exit 1; }
echo "demo match $ID"

SYNC="js new Promise(r=>{const t=setInterval(()=>fetch('/system/quake2/demo/state',{cache:'no-store'}).then(x=>x.json()).then(j=>{if(j.mirror&&j.mirror.line!=='Waiting for a player'){clearInterval(t);r('synced: '+j.mirror.line)}}).catch(()=>{}),250)})"
STATE="js JSON.stringify({banner:getComputedStyle(document.querySelector('.demo-banner')).display,text:(document.querySelector('.demo-banner')||{}).innerText})"
PLANT="js (()=>{const t=document.body.innerText;const g=(k,n)=>{const i=t.indexOf(k);return i<0?'('+k+' not found)':t.slice(i,i+(n||90)).replace(/\\n/g,' | ')};return [g('WINDUP FURNACE',70),g('Integral Windup',120),g('Windup Furnace',40)].join(' // ')})()"

cat > "$RUN/right.txt" <<EOF
size 960 1080
page $BASE/system/quake2/
sleep 6000
join $ID Presenter
waitload
cmd notarget; give health 999; give rocket launcher; give rockets; use rocket launcher
sleep 3000
look 0 85
sleep 1000
shot before.png view
cmd +attack
sleep 5000
cmd -attack
sleep 1500
shot hit.png view
$STATE
sleep 8000
$STATE
EOF

cat > "$RUN/wide.txt" <<EOF
size 1920 1080
page $BASE/data/perspective/client/Quake2Showcase/overview
sleep 6000
$SYNC
sleep 6000
shot before.png view
$PLANT
sleep 8000
shot windup.png view
$PLANT
sleep 8000
shot after.png view
$PLANT
EOF

Q2_CDP_PORT=$CDP java "$SHOW" "$CHROME" "$(w "$RUN/right.txt")" "$(w "$RUN/right")" "$(w runs/profile-windup)" > "$RUN/right.log" 2>&1 &
RIGHT=$!
Q2_CDP_PORT=$((CDP + 1)) java "$SHOW" "$CHROME" "$(w "$RUN/wide.txt")" "$(w "$RUN/wide")" > "$RUN/wide.log" 2>&1 &
WIDE=$!
wait $RIGHT $WIDE || true
grep -h "^  \|rror" "$RUN/right.log" "$RUN/wide.log" | cut -c1-300
ls "$RUN"
