#!/usr/bin/env bash
# Shared by setup-ignition-container.sh, deploy-assets.sh and deploy-module.sh (sourced, not run).

export MSYS_NO_PATHCONV=1   # Git Bash: don't rewrite container paths

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
IGN=/usr/local/bin/ignition

die() { echo "ERROR: $*" >&2; exit 1; }

# Host paths for docker cp: Docker on Windows needs C:\... rather than Git Bash's /c/...
hostpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else echo "$1"; fi; }

require_docker() { docker info >/dev/null 2>&1 || die "Docker is not running."; }

require_container() {
    docker inspect "$1" >/dev/null 2>&1 || die "no container '$1' (run scripts/setup-ignition-container.sh $1 first)"
}

# Host port the container publishes the gateway on (8088 inside), or empty.
container_port() { docker port "$1" 8088/tcp 2>/dev/null | head -1 | sed 's/.*://'; }

# Newest built module, or $1 if given; a -signed.modl when $2 is true.
find_modl() {
    local modl="$1" signed="$2" demo="${3:-false}" pattern f
    if [ -n "$modl" ]; then
        [ -f "$modl" ] || die "not found: $modl"
        echo "$modl"
        return
    fi
    if [ "$demo" = true ]; then   # the showcase build's (-showcase.modl)
        pattern='quake2-perspective-v*-showcase.modl'
        [ "$signed" = true ] && pattern='quake2-perspective-v*-showcase-signed.modl'
        f=$(ls -t "$ROOT"/ignition-module/build/$pattern 2>/dev/null | grep -v -- '-ign2027' | head -1 || true)
        [ -n "$f" ] || die "no showcase module in ignition-module/build/ (mvn -Pdemo clean package, then package-quake2-modl -Demo; see docs/building.md)"
        echo "$f"
        return
    fi
    pattern='quake2-perspective-v*[0-9].modl'
    [ "$signed" = true ] && pattern='quake2-perspective-v*-signed.modl'
    f=$(ls -t "$ROOT"/ignition-module/build/$pattern 2>/dev/null | grep -v -- '-ign2027' | grep -v -E -- '-(demo|showcase)' | head -1 || true)
    [ -n "$f" ] || die "no built module in ignition-module/build/ (see docs/building.md)"
    echo "$f"
}

# Copies the game data folder (standard layout, see import-game-data) to user-lib/quake2/.
copy_data() {
    local name="$1" data="$2"
    [ -f "$data/baseq2/pak0.pak" ] || die "no baseq2/pak0.pak in $data: run scripts/import-game-data.sh <your Quake II folder> first"
    docker exec -u root "$name" mkdir -p "$IGN/user-lib/quake2"
    docker cp "$(hostpath "$data")/." "$name:$IGN/user-lib/quake2/"
    docker exec -u root "$name" chown -R ignition:ignition "$IGN/user-lib/quake2" 2>/dev/null || true
    echo "Game data: $(cd "$data" && find . -name '*.pak' | sed 's#^\./##' | sort | tr '\n' ' ')"
    echo "Music: $(cd "$data" && find . -path '*/music/*' -type f | wc -l | tr -d ' ') tracks"
}

# Waits until the module reports its games ready on http://127.0.0.1:<port>. A first start (or new
# game data) builds the browsers' packs first, a few minutes on a small gateway.
wait_ready() {
    local base="http://127.0.0.1:$1" start=$SECONDS
    until curl -s -m 3 "$base/system/quake2/health" | grep -q '"status":"ready"'; do
        [ $((SECONDS - start)) -gt 900 ] && die "module not ready after 15 minutes (docker logs <container>)"
        sleep 4
    done
    echo "Ready after $((SECONDS - start))s: $base/system/quake2"
}

# Copies optional start page logos (up to 3 .png/.jpg/.jpeg/.svg, shown by name order) to
# user-lib/quake2/branding/, replacing what was there. Nothing happens if the folder has none.
copy_branding() {
    local name="$1" dir="$2" n
    n=$(find "$dir" -maxdepth 1 -type f \( -iname '*.png' -o -iname '*.jpg' -o -iname '*.jpeg' -o -iname '*.svg' \) 2>/dev/null | wc -l | tr -d ' ')
    if [ "${n:-0}" -eq 0 ]; then
        echo "Branding: none (optional; put up to 3 logos in $dir)"
        return
    fi
    docker exec -u root "$name" rm -rf "$IGN/user-lib/quake2/branding"
    docker exec -u root "$name" mkdir -p "$IGN/user-lib/quake2/branding"
    find "$dir" -maxdepth 1 -type f \( -iname '*.png' -o -iname '*.jpg' -o -iname '*.jpeg' -o -iname '*.svg' \) |
        while read -r f; do docker cp "$(hostpath "$f")" "$name:$IGN/user-lib/quake2/branding/"; done
    docker exec -u root "$name" chown -R ignition:ignition "$IGN/user-lib/quake2/branding" 2>/dev/null || true
    echo "Branding: $n file(s)$([ "$n" -gt 3 ] && echo ' (the start page shows the first 3 by name)')"
}
