#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The Metrics page and the connection log on a test gateway, end to end:
#   1. admin only: every page and route answers 403 without the admin's cookie;
#   2. the admin's login (the setup code from the gateway's log), then the same routes answer; a
#      signed-in player's cookie and requests from another site are still refused;
#   3. X-Forwarded-For from a trusted proxy (the address the gateway sees from here) is believed,
#      every header line read from the right; from an untrusted one ignored; the admin lockout
#      counts by the forwarded address;
#   4. real games in headless Chrome (spike/browser-client/tools/ChromeCheck.java): a signed-in
#      player's single-player game, an anonymous one in The Reckoning, and a deathmatch with a host
#      and a guest who joins from its shared link; the admin ends them all; then the history
#      (players, games by mode, frame rates, maps, sessions) and the log (each page's connection,
#      names, browsers, games, maps), and the CSV;
#   5. screenshots of the pages at 1920 (PageShots.java) to media/mockups/metrics/;
#   6. the log's limits on the gateway (visits from one address a day), retention, Off and
#      Delete All Now.
#
# Usage: spike/metrics/gateway-check.sh [CONTAINER] [PORT]
#   CONTAINER default quake2-test-metrics, PORT 18103. Output in spike/metrics/build/gateway.
# Environment: Q2_CHROME_GPU (default 1). DevTools ports 9231-9234 and 9240.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && (pwd -W 2>/dev/null || pwd))"   # a path Windows programs read too
NAME="${1:-quake2-test-metrics}"
PORT="${2:-18103}"
OUT="$ROOT/spike/metrics/build/gateway"
SHOTS="$ROOT/media/mockups/metrics"
BASE="http://127.0.0.1:$PORT/system/quake2/"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/ChromeCheck.java"
SHOT="$ROOT/spike/metrics/PageShots.java"
export Q2_CHROME_GPU="${Q2_CHROME_GPU:-1}"
PW="metrics-check-pw"
JAR="$OUT/admin.cookies"
LOGDIR=/usr/local/bin/ignition/user-lib/quake2/connections
rm -rf "$OUT"; mkdir -p "$OUT" "$SHOTS"
FAILS=0
ok() { echo "  ok   $*"; }
bad() { echo "  FAIL $*"; FAILS=$((FAILS + 1)); }
expect() { if [ "$1" = "$2" ]; then ok "$3 ($1)"; else bad "$3: $1, expected $2"; fi; }
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
adm() { curl -s -b "$JAR" -c "$JAR" "$@"; }
py() { python -I -c "$1"; }
dexec() { MSYS_NO_PATHCONV=1 docker exec "$NAME" sh -c "$1"; }

echo "1. Admin only (no cookie)"
for p in metrics "metrics/history?range=24h" connections connections/list connections/csv connections/state; do
    expect "$(code "$BASE$p")" 403 "GET $p"
done
for p in connections/settings connections/delete; do
    expect "$(code -X POST -d keepDays=0 "$BASE$p")" 403 "POST $p"
done
curl -s "${BASE}metrics" | grep -q 'id="adminDialog"' && ok "the 403 page offers the admin login" || bad "no login on the 403 page"
curl -s "${BASE}metrics" | grep -q '<title>Ignition Quake II - Metrics</title>' && ok "its title" || bad "the 403 page's title"

echo "2. The admin's login; a player and another site refused"
setup=$(MSYS_NO_PATHCONV=1 docker logs "$NAME" 2>&1 | grep -o 'setup code for the master password[^:]*: [A-Z0-9-]*' | tail -1 | sed 's/.*: //')
adm -o /dev/null "$BASE"   # a browser id
r=$(adm -X POST --data-urlencode "code=$setup" --data-urlencode "password=$PW" "${BASE}admin/setup")
echo "$r" | grep -q '"ok":true' && ok "master password set" || { r=$(adm -X POST --data-urlencode "password=$PW" "${BASE}admin/login"); echo "$r" | grep -q '"ok":true' && ok "logged in" || bad "login: $r"; }
for p in metrics "metrics/history?range=24h" connections connections/list connections/state connections/csv; do
    expect "$(code -b "$JAR" "$BASE$p")" 200 "GET $p as the admin"
done
curl -s -b "$JAR" "$BASE" | grep -q '/metrics">\[Metrics\]' && ok "start page: [Metrics] in the stats bar for the admin" || bad "no [Metrics] link"
curl -s "$BASE" | grep -q '\[Metrics\]' && bad "[Metrics] shown to a player" || ok "no [Metrics] link for a player"
curl -s "$BASE" | grep -q 'This gateway records connections (address, time, name) for its admin.' && ok "footer notice while recording" || bad "no footer notice"
PJAR="$OUT/player.cookies"
curl -s -c "$PJAR" -b "$PJAR" -o /dev/null "$BASE"
curl -s -c "$PJAR" -b "$PJAR" -X POST -d name=Bolt -d password=bolt-pass-1 -d create=1 "${BASE}player/signin" > "$OUT/bolt.json"
grep -q q2player "$PJAR" && ok "a player signed in (Bolt)" || bad "player sign-in: $(cat "$OUT/bolt.json")"
for p in metrics "metrics/history?range=24h" connections/list connections/csv; do
    expect "$(code -b "$PJAR" "$BASE$p")" 403 "GET $p as a signed-in player"
done
expect "$(code -b "$PJAR" -X POST -d keepDays=0 "${BASE}connections/settings")" 403 "POST connections/settings as a player"
expect "$(code -b "$JAR" -H 'Origin: http://evil.example' "${BASE}metrics/history?range=24h")" 403 "GET history from another site's page (Origin), with the admin's cookie"
expect "$(code -b "$JAR" -H 'Sec-Fetch-Site: cross-site' "${BASE}connections/csv")" 403 "GET csv with Sec-Fetch-Site: cross-site, with the admin's cookie"
expect "$(code -b "$JAR" -H 'Origin: http://evil.example' -X POST -d keepDays=0 "${BASE}connections/settings")" 403 "POST settings from another site, with the admin's cookie"
expect "$(code -b "$JAR" -H 'Origin: http://evil.example' -X POST "${BASE}connections/delete")" 403 "POST delete from another site, with the admin's cookie"
adm "${BASE}connections/state" > "$OUT/state.json"
YOU=$(py "import json; print(json.load(open(r'$OUT/state.json'))['you'])")
echo "  the gateway sees this machine as $YOU"

echo "3. Trusted proxies"
expect "$(adm -o /dev/null -w '%{http_code}' -X POST -d keepDays=30 --data-urlencode "proxies=$YOU" "${BASE}connections/settings")" 200 "trust $YOU"
curl -s -o /dev/null -H 'X-Forwarded-For: 192.168.40.12' -A 'Mozilla/5.0 (X11; Linux x86_64; rv:145.0) Gecko/20100101 Firefox/145.0' "$BASE"
curl -s -o /dev/null -H 'X-Forwarded-For: 6.6.6.6' -H 'X-Forwarded-For: 192.168.40.14' -A 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/19.0 Safari/605.1.15' "$BASE"
# the admin lockout counts by the forwarded address: five wrong from one, then the right one from another still gets in
for i in 1 2 3 4 5; do curl -s -o /dev/null -H 'X-Forwarded-For: 192.168.40.50' -X POST -d password=wrong "${BASE}admin/login"; done
expect "$(code -H 'X-Forwarded-For: 192.168.40.50' -X POST --data-urlencode "password=$PW" "${BASE}admin/login")" 429 "admin login locked for 192.168.40.50 after five wrong"
expect "$(code -H 'X-Forwarded-For: 192.168.40.51' -X POST --data-urlencode "password=$PW" "${BASE}admin/login")" 200 "but not for 192.168.40.51 behind the same proxy"
expect "$(adm -o /dev/null -w '%{http_code}' -X POST -d keepDays=30 --data-urlencode 'proxies=10.99.99.99' "${BASE}connections/settings")" 200 "trust only 10.99.99.99"
curl -s -o /dev/null -H 'X-Forwarded-For: 192.168.40.13' -A 'curl/8.9.1' "$BASE"
expect "$(adm -o /dev/null -w '%{http_code}' -X POST -d keepDays=30 --data-urlencode 'proxies=proxy.example.com' "${BASE}connections/settings")" 400 "a name refused"
adm -X POST -d keepDays=30 -d proxies= "${BASE}connections/settings" > /dev/null
adm "${BASE}connections/list" > "$OUT/list-proxies.json"
py "
import json
rows = json.load(open(r'$OUT/list-proxies.json'))['rows']
t = [r for r in rows if r['addr'] == '192.168.40.12']
two = [r for r in rows if r['addr'] == '192.168.40.14']
u = [r for r in rows if r['ua'].startswith('Other (curl')]
print('  ok   trusted: 192.168.40.12 via ' + t[0]['via'] + ', ' + t[0]['ua'] if t and t[0]['via'] == '$YOU' else '  FAIL trusted proxy row: ' + str(t))
print('  ok   two header lines: the rightmost, 192.168.40.14 (' + two[0]['ua'] + '), not 6.6.6.6' if two and not any(r['addr'] == '6.6.6.6' for r in rows) else '  FAIL two lines: ' + str(two))
print('  ok   untrusted: the header ignored, ' + u[0]['addr'] + ' (' + u[0]['ua'] + ')' if u and u[0]['addr'] == '$YOU' and not u[0]['via'] and not any(r['addr'] == '192.168.40.13' for r in rows) else '  FAIL untrusted row: ' + str(u))
" | tee -a "$OUT/py.txt"

echo "4. Real games: two single-player games and a deathmatch"
since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
SIGNIN="(()=>{const x=new XMLHttpRequest();x.open('POST','/system/quake2/player/signin',false);x.setRequestHeader('Content-Type','application/x-www-form-urlencoded');x.send('name=Atlas&password=atlas-pass-1&create=1');return x.status})()"
Q2_CDP_PORT=9231 Q2_WINDOW=1280,800 Q2_JS="$SIGNIN" Q2_CLICK='#spStart' \
    java "$CHECK" "$CHROME" "$BASE" "$OUT/atlas" 45 > "$OUT/atlas.log" 2>&1 &
A=$!
Q2_CDP_PORT=9232 Q2_WINDOW=1280,800 Q2_CLICK='#spStart' \
    Q2_JS_CLICK="(()=>{const g=document.getElementById('game');g.value='xatrix';g.dispatchEvent(new Event('change'));return g.value})()" \
    java "$CHECK" "$CHROME" "$BASE" "$OUT/anon" 45 > "$OUT/anon.log" 2>&1 &
B=$!
Q2_CDP_PORT=9233 Q2_WINDOW=1280,800 Q2_CLICK='#mpHost' \
    Q2_JS_CLICK="(()=>{const n=document.getElementById('name');n.value='Host1';n.dispatchEvent(new Event('input'));const m=document.getElementById('mpMap');m.value='q2dm1';return m.value})()" \
    java "$CHECK" "$CHROME" "$BASE" "$OUT/host" 60 > "$OUT/host.log" 2>&1 &
C=$!
id=""
for i in $(seq 1 60); do
    id=$(curl -s -b "$JAR" "${BASE}health" | py "import json,sys; g=json.load(sys.stdin)['games'] or {}; m=[x['id'] for x in g.get('games',[]) if x['mode']=='deathmatch']; print(m[0] if m else '')" 2>/dev/null)
    [ -n "$id" ] && break
    sleep 2
done
echo "  match: ${id:-none}"
Q2_CDP_PORT=9234 Q2_WINDOW=1280,800 Q2_CLICK='#nameOk' \
    Q2_JS_CLICK="(()=>{document.getElementById('nameAsk').value='Guest2';return 'Guest2'})()" \
    java "$CHECK" "$CHROME" "${BASE}join?match=$id" "$OUT/guest" 40 > "$OUT/guest.log" 2>&1 &
D=$!
sleep 50
curl -s "${BASE}health" > "$OUT/health-playing.json"
py "
import json
g = json.load(open(r'$OUT/health-playing.json'))['games']['games']
print('  playing: ' + ', '.join('%s %s %s (%d)' % (x['mode'], x['game'], x['map'], len(x['clients'])) for x in g))
"
wait $A $B $C $D
grep -h "^fps\|now at" "$OUT"/{atlas,anon,host,guest}.log | sed 's/^/  /'
echo "  the admin ends every game"
for g in $(curl -s "${BASE}health" | py "import json,sys; print(' '.join(x['id'] for x in json.load(sys.stdin)['games']['games']))"); do
    adm -o /dev/null -w "  ended $g: %{http_code}\n" -X POST -d "game=$g" "${BASE}end"
done
echo "  waiting 80 s: the minute's row, the games' ends, the sessions' and connections' minute of grace"
sleep 80
adm "${BASE}metrics/history?range=24h" > "$OUT/history-24h.json"
adm "${BASE}metrics/history?range=7d" > "$OUT/history-7d.json"
adm "${BASE}connections/list" > "$OUT/list-games.json"
adm -o "$OUT/connections.csv" -D "$OUT/csv.headers" "${BASE}connections/csv?tz=America/New_York"
py "
import json, csv, io
def chk(ok, what): print(('  ok   ' if ok else '  FAIL ') + what)
h = json.load(open(r'$OUT/history-24h.json')); s = h['summary']
chk(len(h['t']) == 1440, '24h: %d points' % len(h['t']))
chk(s['peak'] >= 3, 'peak players %s' % s['peak'])
chk(max(v or 0 for v in h['games']) >= 2, 'games at once up to %s' % max(v or 0 for v in h['games']))
chk(s['games'].get('single', 0) >= 2 and s['games'].get('match', 0) >= 1, 'games ended by mode %s' % s['games'])
maps = {m['map']: m for m in h['maps']}
chk('base1' in maps and 'q2dm1' in maps and len(maps) >= 3, 'maps %s' % [(m['map'], m['title'], m['games'], m['minutes']) for m in h['maps']])
chk(maps.get('q2dm1', {}).get('title') == 'The Edge', 'q2dm1 titled %r' % maps.get('q2dm1', {}).get('title'))
chk(s['sessionCount'] >= 4, 'sessions %s, median %s min, longest %s' % (s['sessionCount'], s['sessionMedian'], s['sessionLongest']))
chk(s['fps50'] is not None and s['fps50'] > 10, 'frame rate median %s, slowest 5%% %s' % (s['fps50'], s['fps5']))
chk(s['playMinutes'] >= 1, 'play time %s min' % s['playMinutes'])
chk(max(v or 0 for v in h['servers']) > 0, 'game servers CPU up to %s%%' % max(v or 0 for v in h['servers']))
chk(h['store']['bytes'] > 0, 'store %d bytes' % h['store']['bytes'])
print('  stalls %s, heap %s/%s MB, gc %s%%' % (s['stalls'], s['heapMB'], s['heapMaxMB'], s['gcPercent']))
rows = json.load(open(r'$OUT/list-games.json'))['rows']
games = [r for r in rows if r['game'] != 'start']
by = {r['name']: r for r in games}
chk(sorted(by) == ['Anonymous', 'Atlas', 'Guest2', 'Host1'], 'game connections: %s' % sorted((r['name'], r['game'], r['mode']) for r in games))
want = {'Atlas': ('single', 'baseq2', True), 'Anonymous': ('single', 'xatrix', False), 'Host1': ('match', 'deathmatch', False), 'Guest2': ('match', 'deathmatch', False)}
for n, (g, mode, signed) in want.items():
    r = by.get(n)
    chk(r is not None and r['game'] == g and r['mode'] == mode and r['signed'] == signed and r['t1'] is not None and not r['open']
        and r['ua'].startswith('Chrome') and r['addr'] and r['map'],
        '%s: %s %s, %s s, %s, %s, map %s%s' % (n, r and r['game'], r and r['mode'], r and r['t1'] and (r['t1'] - r['t0']) // 1000, r and r['addr'], r and r['ua'], r and r['map'], r and r['lastMap'] and ' to ' + r['lastMap'] or ''))
chk(by.get('Host1', {}).get('match') == by.get('Guest2', {}).get('match') == '$id', 'host and guest in match $id')
visits = [r for r in rows if r['game'] == 'start']
chk(len(visits) >= 4, 'start page visits: %d' % len(visits))
text = open(r'$OUT/connections.csv', encoding='utf-8-sig').read()
cs = list(csv.reader(io.StringIO(text)))
chk(cs[0][:4] == ['Start', 'End', 'Seconds', 'Name'] and len(cs) - 1 == len(rows), 'CSV: %d rows (the list: %d), columns %s' % (len(cs) - 1, len(rows), cs[0]))
hm = [c for c in cs if len(c) > 9 and c[3] == 'Host1']
chk(hm and hm[0][8] == 'Match' and hm[0][9] == 'Deathmatch' and hm[0][11] == 'q2dm1' and hm[0][13] == 'America/New_York', 'CSV row: %s' % (hm[0] if hm else None))
" | tee -a "$OUT/py.txt"
grep -i "content-disposition" "$OUT/csv.headers" | sed 's/^/  /'
MSYS_NO_PATHCONV=1 docker logs --since "$since" "$NAME" > "$OUT/gateway.log" 2>&1
n=$(grep -c "192\.168\.40\." "$OUT/gateway.log")
expect "$n" 0 "the forwarded addresses in the gateway's log"
grep -i "exception\|error" "$OUT/gateway.log" | grep -i "history\|connection\|metric" | head -5

echo "5. Screenshots (1920)"
login="eval:fetch('/system/quake2/admin/login',{method:'POST',body:new URLSearchParams({password:'$PW'})}).then(r=>r.status)"
grab="eval:fetch('/system/quake2/metrics/history?range=24h').then(r=>r.json()).then(j=>{window.__d=j;return j.t.length})"
hover="eval:(()=>{const s=document.querySelector('#mxPlayers svg');const r=s.querySelector('rect[fill=transparent]');const b=r.getBoundingClientRect();const d=window.__d;let i=0,m=-1;d.players.forEach((v,k)=>{if(v!=null&&v>=m){m=v;i=k}});const x=b.left+b.width*(d.t[i]-d.t[0])/(d.t[d.t.length-1]-d.t[0]);r.dispatchEvent(new MouseEvent('mousemove',{clientX:x,clientY:b.top+20,bubbles:true}));return 'hover '+i})()"
Q2_CDP_PORT=9240 Q2_WINDOW=1920,1080 java "$SHOT" "$CHROME" "$SHOTS" \
    "go:${BASE}metrics" wait:3 shot:1-admin-only \
    "go:$BASE" wait:3 "$login" "go:${BASE}metrics" wait:4 "$grab" "$hover" wait:1 shot:2-metrics-24h-1920 \
    "eval:document.querySelector('[data-range=\"7d\"]').click();1" wait:3 shot:3-metrics-7d-1920 \
    "eval:document.getElementById('mxTable').click();1" wait:2 shot:4-metrics-table-1920 \
    "go:${BASE}connections" wait:4 shot:5-connections-1920 \
    "go:$BASE" wait:4 shot:6-start-1920 \
    "eval:window.openAdminSettings();1" wait:3 "eval:document.getElementById('sConn').scrollIntoView({block:'center'});1" wait:1 shot:7-admin-settings-1920 \
    > "$OUT/shots.log" 2>&1
grep -c "^screenshot" "$OUT/shots.log" | sed 's/^/  screenshots: /'
grep "eval:" "$OUT/shots.log" | sed 's/^/  /'

echo "6. Limits, retention, Off, Delete All Now"
before=$(adm "${BASE}connections/state" | py "import json,sys; j=json.load(sys.stdin); print(j['count'], j['refused'])")
for i in $(seq 1 520); do curl -s -o /dev/null -A 'curl/8.9.1' "$BASE"; done   # a new browser each time: no cookie
after=$(adm "${BASE}connections/state" | py "import json,sys; j=json.load(sys.stdin); print(j['count'], j['refused'])")
py "
b = [int(x) for x in '$before'.split()]; a = [int(x) for x in '$after'.split()]
visits = a[0] - b[0]
print(('  ok   ' if visits < 500 and a[1] - b[1] >= 20 else '  FAIL ') + '520 cookie-less visits from one address: %d more recorded (the address\'s earlier visits today count too), %d refused' % (visits, a[1] - b[1]))
" | tee -a "$OUT/py.txt"
old=$(date -d '-40 days' +%Y-%m-%d)
dexec "echo '{\"id\":\"old\",\"t0\":1}' > $LOGDIR/$old.jsonl"
adm -o /dev/null -X POST -d keepDays=30 -d proxies= "${BASE}connections/settings"
dexec "test -f $LOGDIR/$old.jsonl" && bad "30 days: the 40-day-old file is still there" || ok "30 days: the 40-day-old file deleted"
expect "$(adm -o /dev/null -w '%{http_code}' -X POST -d keepDays=0 -d proxies= "${BASE}connections/settings")" 200 "Off"
dexec "echo '{\"id\":\"old\",\"t0\":1}' > $LOGDIR/$old.jsonl"
before=$(adm "${BASE}connections/state" | py "import json,sys; print(json.load(sys.stdin)['count'])")
curl -s -o /dev/null -H 'X-Forwarded-For: 10.1.2.3' "$BASE"
curl -s "$BASE" | grep -q 'records connections' && bad "Off: the notice is still on the start page" || ok "Off: no notice on the start page"
sleep 20
dexec "test -f $LOGDIR/$old.jsonl" && ok "Off: nothing deleted" || bad "Off: the old file was deleted"
after=$(adm "${BASE}connections/state" | py "import json,sys; print(json.load(sys.stdin)['count'])")
expect "$after" "$before" "Off: a new visit isn't recorded (connections)"
expect "$(adm -o /dev/null -w '%{http_code}' -X POST "${BASE}connections/delete")" 200 "Delete All Now"
n=$(dexec "ls $LOGDIR | wc -l")
expect "$n" 0 "the connections folder is empty"
adm -o /dev/null -X POST -d keepDays=30 -d proxies= "${BASE}connections/settings"
dexec "ls -la /usr/local/bin/ignition/user-lib/quake2/metrics/history/" | sed 's/^/  /'

echo
F=$((FAILS + $(cat "$OUT/py.txt" 2>/dev/null | grep -c FAIL)))
[ -s "$OUT/py.txt" ] || F=$((F + 1))
[ "$F" = 0 ] && echo PASS || echo "FAIL: $F"
