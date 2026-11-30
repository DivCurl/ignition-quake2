#!/usr/bin/env bash
# Install the module on one or more Ignition versions in Docker and smoke-test each one: the start
# page, health, licenses and admin state, a deathmatch hosted and ended, then a game started from
# the start page and played in headless Chrome (the browser check, the game data, the client on
# the WebSocket, base1 drawn).
# Prints a summary table for the README's compatibility section.
#
# Usage: scripts/test-ignition-versions.sh <version>... [options]   (Windows: Git Bash, or
#        scripts\test-ignition-versions.ps1)
#
#   e.g.  scripts/test-ignition-versions.sh 8.3.0 8.3.1 2027.2.0-beta2
#
# Options:
#   --port PORT     host port for the test gateways (default 18100)
#   --seconds N     how long to play each game (default 20)
#   --keep          keep each gateway running afterwards (default: delete it)
#   --modl FILE     module to test (default: the newest ignition-module/build/quake2-perspective-v*.modl;
#                   for a 2027.x version, the newest -ign2027.modl)
#   --signed        test the newest -signed.modl (-ign2027-signed.modl for 2027.x)
#   --chrome PATH   Google Chrome (default: its usual place on Windows, macOS, or google-chrome)
#
# Each version runs in its own container, quake2-test-<version>, one after another; an existing
# container of that name is deleted. Images not yet on this machine are downloaded (about 1.5 GB
# each). Needs Java 11 or later on the PATH and Google Chrome (scripts/lib/SmokeTest.java).
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

VERSIONS=()
PORT=18100
SECONDS_PLAY=20
KEEP=false
MODL=""
SIGNED=false
CHROME=""
while [ $# -gt 0 ]; do
    case "$1" in
        --port)    PORT="$2"; shift ;;
        --seconds) SECONDS_PLAY="$2"; shift ;;
        --keep)    KEEP=true ;;
        --modl)    MODL="$2"; shift ;;
        --signed)  SIGNED=true ;;
        --chrome)  CHROME="$2"; shift ;;
        -*) die "unknown option $1" ;;
        *)  VERSIONS+=("$1") ;;
    esac
    shift
done
[ ${#VERSIONS[@]} -gt 0 ] || { sed -n '2,24p' "$0"; exit 1; }

require_docker
command -v java >/dev/null 2>&1 || die "java not found on the PATH (needed for the smoke test)"

# The module for a version: the 2027.x build for 2027.x gateways (which refuse 8.3-declared modules)
modl_for() {
    local v="$1" pattern f
    if [ -n "$MODL" ]; then find_modl "$MODL" "$SIGNED"; return; fi
    case "$v" in
        2027*)
            pattern='quake2-perspective-v*-ign2027.modl'
            $SIGNED && pattern='quake2-perspective-v*-ign2027-signed.modl'
            f=$(ls -t "$ROOT"/ignition-module/build/$pattern 2>/dev/null | head -1 || true)
            [ -n "$f" ] || die "no -ign2027 module for $v (bash ignition-module/package-quake2-modl.sh --target 2027)"
            echo "$f" ;;
        *) find_modl "" "$SIGNED" ;;
    esac
}

smoke_args=()
[ -n "$CHROME" ] && smoke_args=("$CHROME")
rows=()
failed=0
for v in "${VERSIONS[@]}"; do
    name="quake2-test-${v//[^A-Za-z0-9]/-}"
    modl=$(modl_for "$v")
    echo
    echo "=== Ignition $v ($name, port $PORT, $(basename "$modl")) ==="
    # Another container on the port would stop this one starting (its own old container is replaced)
    busy=$(docker ps --filter "publish=$PORT" --format '{{.Names}}' | grep -vx "$name" || true)
    [ -z "$busy" ] || die "port $PORT is in use by container '$busy' (docker rm -f $busy, or use --port)"
    t0=$SECONDS
    setup_opts=(--image "$v" --port "$PORT" --modl "$modl" -y)
    $SIGNED && setup_opts+=(--signed)
    if ! "$ROOT/scripts/setup-ignition-container.sh" "$name" "${setup_opts[@]}"; then
        rows+=("| Ignition $v | Fail | Module did not start (docker logs $name) |")
        failed=$((failed + 1))
        $KEEP || docker rm -f "$name" >/dev/null 2>&1 || true
        continue
    fi
    jre=$(docker exec "$name" sh -c "$IGN/lib/runtime/jre-nix/bin/java -version 2>&1" | head -1 | sed -E 's/.*version "([^"]+)".*/\1/' || true)

    set +e
    out=$(java "$(hostpath "$ROOT/scripts/lib/SmokeTest.java")" "http://127.0.0.1:$PORT" "$SECONDS_PLAY" \
        "$(hostpath "$ROOT/spike/browser-client/tools/ChromeCheck.java")" "${smoke_args[@]}" 2>&1)
    rc=$?
    set -e
    echo "$out" | grep -v '^RESULT'
    result=$(echo "$out" | grep '^RESULT' | tail -1)
    val() { echo "$result" | tr ' ' '\n' | sed -n "s/^$1=//p"; }

    # Errors and exceptions the module logged during the run
    errors=$(docker logs "$name" 2>&1 | grep -E 'Q\.(Module|Servlet|Access|Engine|WebSocket)|Quake ?II' | grep -cE '\| E \[|Exception' || true)
    echo "  module errors in the gateway log: $errors"

    gw="Ignition $(val ignition | tr '_' ' ') gateway (Docker, Linux, Java ${jre:-?})"
    [ -n "$(val ignition)" ] || gw="Ignition $v gateway (Docker, Linux, Java ${jre:-?})"
    if [ "$rc" -eq 0 ] && [ "${errors:-0}" -eq 0 ]; then
        rows+=("| $gw | Tested | Smoke test passed: $(val games | tr ',' ' '), base1 in Chrome after $(val first) s, $(val mb) MB of game data |")
    else
        rows+=("| $gw | Fail | See the output above; $errors module errors logged |")
        failed=$((failed + 1))
    fi
    echo "  took $((SECONDS - t0))s"
    if $KEEP; then
        echo "  kept: http://127.0.0.1:$PORT/system/quake2 (docker rm -f $name to remove)"
        PORT=$((PORT + 1))   # the next one needs its own port
    else
        docker rm -f "$name" >/dev/null
    fi
done

echo
echo "| Gateway | Status | Notes |"
echo "|---|---|---|"
printf '%s\n' "${rows[@]}"
[ "$failed" -eq 0 ] || { echo; echo "$failed version(s) failed."; exit 1; }
