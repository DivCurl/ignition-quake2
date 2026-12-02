#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Real games through the reverse proxy (the setup in proxytest.py), in headless Chrome on the GPU
# (spike/browser-client/tools/ChromeCheck.java): for each nginx variant, with the proxy trusted and
# not, the start page at http://127.0.0.1:18106 starts a single-player game (base1) and the play
# page plays it; then a deathmatch (q2dm1) with a host and a guest who joins from its shared link,
# in the setups named by DM. A run passes when the play page's socket brings packets in, and is
# expected to where the same-origin check lets the start page's POST through.
#
# Usage: spike/proxy/browser.sh [VARIANT...]   Output in spike/proxy/build/browser.
# Environment: DM="recommended:not host:trusted" (the deathmatch setups), SECONDS_SP (default 25),
#              JUDGE_ONLY=1 to judge the saved logs again without playing.
# DevTools ports 9230-9232.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && (pwd -W 2>/dev/null || pwd))"
OUT="$ROOT/spike/proxy/build/browser"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/ChromeCheck.java"
PT="$ROOT/spike/proxy/proxytest.py"
BASE="http://127.0.0.1:18106/system/quake2/"
export Q2_CHROME_GPU=1
SECONDS_SP="${SECONDS_SP:-25}"
DM="${DM:-recommended:not host:trusted}"
VARIANTS="${*:-default xfh host http_host host_xfh recommended}"
JUDGE_ONLY="${JUDGE_ONLY:-0}"
[ "$JUDGE_ONLY" = 1 ] || { rm -rf "$OUT"; mkdir -p "$OUT"; }
FAILS=0

expected() {   # expected VARIANT TRUST: does the start page's POST pass on port 18106?
    case "$1" in
        http_host|recommended) echo yes ;;
        host|host_xfh|xfh) [ "$2" = trusted ] && echo yes || echo no ;;
        *) echo no ;;
    esac
}

# The play page reached (client/index.html?game=...) and the packets its socket received in the
# 10 s window; on the start page (refused) there's no Module, so no packets
READ_LOG="
import json, re, sys
t = open(sys.argv[1], encoding='utf-8', errors='replace').read()
at = re.findall(r'now at (\S+)', t)
page = at[-1].split('/system/quake2/')[-1] if at else '?'
m = re.search(r'10 s window: (\{.*?\}) -> (\{.*?\}) over', t)
try:
    d = json.loads(m.group(2))['packetsDown'] - json.loads(m.group(1))['packetsDown']
except Exception:
    d = 0
f = re.search(r'fps \(rAF over 3 s\): (\S+)', t)
"
played() {   # played LOG: "yes" when the play page's socket brought packets in
    python -I -c "$READ_LOG
print('yes' if page.startswith('client/index.html?game=') and d > 50 else 'no')" "$1"
}
summary() {   # summary LOG: the page it ended on, packets in 10 s, frame rate
    python -I -c "$READ_LOG
print('at %s, %d packets in 10 s, %s fps' % (page or 'the start page', d, f.group(1)[:5] if f and d else '-'))" "$1"
}

run() { [ "$JUDGE_ONLY" != 1 ]; }   # JUDGE_ONLY=1: judge the logs already in $OUT again

for v in $VARIANTS; do
    for t in not trusted; do
        log="$OUT/sp-$v-$t.log"
        if run; then
            python "$PT" --end-all --set "$v" "--$([ "$t" = trusted ] && echo trust || echo no-trust)" > /dev/null
            Q2_CDP_PORT=9230 Q2_WINDOW=1280,800 Q2_CLICK='#spStart' \
                java "$CHECK" "$CHROME" "$BASE" "$OUT/sp-$v-$t" "$SECONDS_SP" > "$log" 2>&1
        fi
        got=$(played "$log"); want=$(expected "$v" "$t")
        if [ "$got" = "$want" ]; then r=ok; else r=FAIL; FAILS=$((FAILS + 1)); fi
        printf '%-4s single player %-11s %-7s played %-3s (expected %s): %s\n' "$r" "$v" "$t" "$got" "$want" "$(summary "$log")"
    done
done

for s in $DM; do
    v="${s%%:*}"; t="${s##*:}"
    if run; then
        python "$PT" --end-all --set "$v" "--$([ "$t" = trusted ] && echo trust || echo no-trust)" > /dev/null
        Q2_CDP_PORT=9231 Q2_WINDOW=1280,800 Q2_CLICK='#mpHost' \
            Q2_JS_CLICK="(()=>{const n=document.getElementById('name');n.value='Host1';n.dispatchEvent(new Event('input'));const m=document.getElementById('mpMap');m.value='q2dm1';return m.value})()" \
            java "$CHECK" "$CHROME" "$BASE" "$OUT/dm-$v-$t-host" 50 > "$OUT/dm-$v-$t-host.log" 2>&1 &
        H=$!
        id=""
        for i in $(seq 1 45); do
            id=$(curl -s "http://127.0.0.1:18105/system/quake2/health" | python -I -c "import json,sys; g=json.load(sys.stdin)['games'] or {}; m=[x['id'] for x in g.get('games',[]) if x['mode']=='deathmatch']; print(m[0] if m else '')" 2>/dev/null)
            [ -n "$id" ] && break
            sleep 2
        done
        Q2_CDP_PORT=9232 Q2_WINDOW=1280,800 Q2_CLICK='#nameOk' \
            Q2_JS_CLICK="(()=>{document.getElementById('nameAsk').value='Guest2';return 'Guest2'})()" \
            java "$CHECK" "$CHROME" "${BASE}join?match=$id" "$OUT/dm-$v-$t-guest" 30 > "$OUT/dm-$v-$t-guest.log" 2>&1 &
        G=$!
        sleep 40
        players=$(curl -s "http://127.0.0.1:18105/system/quake2/health" | python -I -c "import json,sys; g=json.load(sys.stdin)['games'] or {}; print(' '.join('%s:%s:%d' % (x['mode'], x['map'], len(x['clients'])) for x in g.get('games',[])))")
        echo "match ${id:-none}, the gateway's games while both played: $players" > "$OUT/dm-$v-$t.txt"
        wait $H $G
    fi
    for who in host guest; do
        got=$(played "$OUT/dm-$v-$t-$who.log")
        if [ "$got" = yes ]; then r=ok; else r=FAIL; FAILS=$((FAILS + 1)); fi
        printf '%-4s deathmatch %-4s %-11s %-7s played %-3s: %s\n' "$r" "$who" "$v" "$t" "$got" "$(summary "$OUT/dm-$v-$t-$who.log")"
    done
    echo "     $(cat "$OUT/dm-$v-$t.txt" 2>/dev/null)"
done
run && python "$PT" --end-all --set recommended --no-trust > /dev/null
echo "failed $FAILS"
[ "$FAILS" = 0 ]
