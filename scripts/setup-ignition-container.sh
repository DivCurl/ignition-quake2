#!/usr/bin/env bash
# Create a throwaway Ignition gateway in Docker with the Quake II module and your game data,
# commission it, and wait until its games are ready. Deletes an existing container of that name.
#
# Usage: scripts/setup-ignition-container.sh <container-name> [options]   (Windows: Git Bash,
#        or scripts\setup-ignition-container.ps1)
#
# Options:
#   --port PORT     host port for the gateway (default 18090)
#   --image TAG     Ignition image tag (default 8.3.1)
#   --data DIR      game data in the standard layout (default assets/quake2-data; create it with
#                   scripts/import-game-data.sh)
#   --branding DIR  optional start page logos (default assets/branding; up to 3 images)
#   --modl FILE     module to install (default: newest ignition-module/build/quake2-perspective-v*.modl;
#                   a -signed.modl when --signed is given)
#   --signed        install the signed build; the gateway keeps refusing unsigned modules
#   --heap MB       gateway Java heap (default 3072; a stock Ignition install has 1024)
#   --demo          the newest showcase module (-showcase.modl) and the demo's Perspective project
#                   (demo/project/Quake2Showcase), then waits for the demo match and prints the two pages
#                   to open (docs/deployment.md, "The demo")
#   -y              don't ask before deleting an existing container
#
# The gateway admin login is admin / $QUAKE2_TEST_ADMIN_PASSWORD (default quake2-test-pw).
# Afterwards: scripts/deploy-module.sh <name> for a new build, scripts/deploy-assets.sh <name>
# for new game data, docker rm -f <name> to remove it.
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

[ $# -ge 1 ] && [ "${1#-}" = "$1" ] || { sed -n '2,25p' "$0"; exit 1; }
NAME="$1"; shift
PORT=18090
TAG=8.3.1
DATA="$ROOT/assets/quake2-data"
BRANDING="$ROOT/assets/branding"
MODL=""
SIGNED=false
HEAP=3072
YES=false
DEMO=false
ADMIN_PW="${QUAKE2_TEST_ADMIN_PASSWORD:-quake2-test-pw}"
while [ $# -gt 0 ]; do
    case "$1" in
        --port)   PORT="$2"; shift ;;
        --image)  TAG="$2"; shift ;;
        --data)   DATA="$2"; shift ;;
        --branding) BRANDING="$2"; shift ;;
        --modl)   MODL="$2"; shift ;;
        --signed) SIGNED=true ;;
        --heap)   HEAP="$2"; shift ;;
        --demo)   DEMO=true ;;
        -y)       YES=true ;;
        *) die "unknown option $1" ;;
    esac
    shift
done
BASE="http://127.0.0.1:$PORT"

require_docker
modl=$(find_modl "$MODL" "$SIGNED" "$DEMO")
PROJECT="$ROOT/demo/project/Quake2Showcase"
$DEMO && { [ -f "$PROJECT/project.json" ] || die "no demo project in $PROJECT (python demo/make-project.py)"; }
if docker inspect "$NAME" >/dev/null 2>&1 && ! $YES; then
    echo "Container '$NAME' exists. It will be DELETED and recreated, with all its gateway data."
    read -rp "Type the container name to continue: " confirm
    [ "$confirm" = "$NAME" ] || die "aborted (use -y to skip this prompt)"
fi
docker rm -f "$NAME" >/dev/null 2>&1 || true
jvm=(-- "wrapper.java.maxmemory=$HEAP")
$SIGNED || jvm+=(-Dignition.allowunsignedmodules=true)
docker create --name "$NAME" -p "$PORT:8088" \
    -e ACCEPT_IGNITION_EULA=Y -e GATEWAY_ADMIN_USERNAME=admin -e GATEWAY_ADMIN_PASSWORD="$ADMIN_PW" \
    -e IGNITION_EDITION=standard "inductiveautomation/ignition:$TAG" "${jvm[@]}" >/dev/null
# Modules must be in place before the first start, or the gateway ignores them.
docker cp "$(hostpath "$modl")" "$NAME:$IGN/user-lib/modules/quake2-perspective.modl"
# The demo's project, as files, before the first start: the gateway finds it there (Ignition 8.3
# keeps projects as plain files under data/projects/, a folder that only appears at the first start)
if $DEMO; then
    stage=$(mktemp -d)
    mkdir -p "$stage/projects" && cp -r "$PROJECT" "$stage/projects/"
    # as a tar owned by the gateway's user (2003, the image's ignition): a folder docker cp makes is
    # root's, and the gateway couldn't write its project index next to it
    tar --owner=2003 --group=2003 -cf - -C "$stage" projects | docker cp -a - "$NAME:$IGN/data/" \
        || die "couldn't copy the demo project into the container"
    rm -rf "${stage:?}"
fi
docker start "$NAME" >/dev/null
copy_data "$NAME" "$DATA"
copy_branding "$NAME" "$BRANDING"
echo "Module: $(basename "$modl"); commissioning..."

# Accept the module's certificate, then finish commissioning and start the gateway.
accepted=false; finished=false; empty=0; start=$SECONDS
while [ $((SECONDS - start)) -lt 360 ]; do
    curl -s -o /dev/null -m 3 -w '%{http_code}' "$BASE/system/quake2/health" | grep -q 200 && break
    b=$(curl -s -m 3 "$BASE/bootstrap" || true)
    if echo "$b" | grep -q '"modules"' && ! $accepted; then
        if curl -s -m 5 "$BASE/get-step?step=modules" | grep -q 'com.quake2.perspective'; then
            curl -s -o /dev/null -m 10 -X POST -H 'Content-Type: application/json' \
                -d '{"id":"modules","step":"modules","data":{"acceptedLicenses":[],"acceptedCertificates":["com.quake2.perspective"]}}' \
                "$BASE/post-step" && accepted=true
        fi
    elif echo "$b" | grep -q '"steps":{}' && ! $finished; then
        empty=$((empty + 1))
        if $accepted || [ $empty -ge 3 ]; then
            curl -s -o /dev/null -m 10 -X POST -H 'Content-Type: application/json' \
                -d '{"id":"finished","step":"finished","data":{"startGateway":true}}' "$BASE/post-step" && finished=true
        fi
    fi
    sleep 4
done
wait_ready "$PORT"
echo "Gateway login: admin / $ADMIN_PW"
if $DEMO; then
    start=$SECONDS
    until curl -s -m 3 "$BASE/system/quake2/" | grep -q '>by Demo<'; do
        [ $((SECONDS - start)) -gt 240 ] && die "the demo match didn't start within 4 minutes (docker logs $NAME | grep -i demo)"
        sleep 4
    done
    curl -s -m 5 "$BASE/system/quake2/demo/mode" | grep -q '"on":true' || echo "WARNING: demo mode is off: $(curl -s -m 5 "$BASE/system/quake2/demo/mode")"
    echo "Demo match running after $((SECONDS - start)) s. Open, side by side in two windows:"
    echo "  Perspective: $BASE/data/perspective/client/Quake2Showcase/overview"
    echo "  The game:    $BASE/system/quake2  (Join on the demo match, \"by Demo\")"
    left=$(curl -s -m 5 "$BASE/data/api/v1/trial" | sed -n 's/.*"trialSecondsLeft": *\([0-9]*\).*/\1/p' | head -1)
    [ -n "$left" ] && echo "Ignition trial: $((left / 60)) minutes left (Reset Trial on the gateway's home page gives 2 hours more)."
fi
