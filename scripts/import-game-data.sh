#!/usr/bin/env bash
# Copy Quake II game data from an install into the standard layout the module uses.
#
# Usage: scripts/import-game-data.sh <your Quake II folder> [destination]     (Windows: Git Bash)
#
# The destination (default assets/quake2-data, gitignored) gets exactly what belongs in a
# gateway's user-lib/quake2/ folder, with lower-case names:
#
#   baseq2/     pak0.pak, pak1.pak, pak2.pak   (pak0.pak required: the 3.20 data)
#               players/...                     (the player models and skins, kept loose)
#               music/track02.ogg ...           (the music, optional)
#               video/eou1_.cin ...              (the cinematics, optional)
#   xatrix/     pak0.pak, video/*.cin           (The Reckoning, optional)
#   rogue/      pak0.pak, video/*.cin           (Ground Zero, optional)
#   ctf/        pak0.pak                        (ThreeWave CTF, optional)
#
# Folder and file names may be in any case in the source. Only numbered .pak files, the players
# folder, the music's trackNN.ogg files and the cinematics' .cin files are copied. The mission
# packs' music is in the re-release's tracks (12 to 21) with the base game's. The music comes from the 2023 re-release
# (rerelease/baseq2/music/), baseq2/music/, or the GOG release's music/TrackNN.ogg; the base game
# numbers its tracks the same way in all of them. The re-release's own game data (a newer format)
# is not copied. The module repacks this data for browsers at its first start (and whenever it
# changes), and serves only the tracks the maps use.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="${1:-}"
DEST="${2:-$ROOT/assets/quake2-data}"
[ -n "$SRC" ] && [ -d "$SRC" ] || { sed -n '2,23p' "$0"; exit 1; }
SRC="$(cd "$SRC" && pwd)"

lower() { printf '%s' "$1" | tr '[:upper:]' '[:lower:]'; }

# Subfolder of $1 named $2 in any case, or nothing.
subdir() {
    local d
    for d in "$1"/*/; do
        [ -d "$d" ] && [ "$(lower "$(basename "$d")")" = "$2" ] && { echo "${d%/}"; return 0; }
    done
    return 0
}

# Copies a folder tree with lower-case names.
copy_lower() {
    local from="$1" to="$2" f name
    mkdir -p "$to"
    for f in "$from"/*; do
        [ -e "$f" ] || continue
        name=$(lower "$(basename "$f")")
        if [ -d "$f" ]; then copy_lower "$f" "$to/$name"; else cp -f "$f" "$to/$name"; fi
    done
}

md5() { if command -v md5sum >/dev/null; then md5sum "$1" | cut -d' ' -f1; else md5 -q "$1"; fi; }

game=$(subdir "$SRC" baseq2)
[ -n "$game" ] || { echo "ERROR: no baseq2 folder under $SRC" >&2; exit 1; }
paks=0
for f in "$game"/*; do
    case "$(lower "$(basename "$f")")" in
        pak[0-9].pak|pak[0-9][0-9].pak)
            mkdir -p "$DEST/baseq2"
            cp -f "$f" "$DEST/baseq2/$(lower "$(basename "$f")")"
            paks=$((paks + 1)) ;;
    esac
done
players=$(subdir "$game" players)
models=0
if [ -n "$players" ]; then
    rm -rf "$DEST/baseq2/players"
    copy_lower "$players" "$DEST/baseq2/players"
    models=$(find "$DEST/baseq2/players" -mindepth 1 -maxdepth 1 -type d | wc -l | tr -d ' ')
fi
# Music: the re-release's, then baseq2's own, then GOG's (next to baseq2)
tracks=0
for dir in "$(subdir "$(subdir "$(subdir "$SRC" rerelease)" baseq2)" music)" "$(subdir "$game" music)" "$(subdir "$SRC" music)"; do
    [ -n "$dir" ] && [ -d "$dir" ] || continue
    for f in "$dir"/*; do
        n=$(lower "$(basename "$f")")
        case "$n" in
            track[0-9][0-9].ogg)
                mkdir -p "$DEST/baseq2/music"
                cp -f "$f" "$DEST/baseq2/music/$n"
                tracks=$((tracks + 1)) ;;
        esac
    done
    [ $tracks -gt 0 ] && break
done
# Cinematics: baseq2/video/*.cin
movies=0
video=$(subdir "$game" video)
if [ -n "$video" ]; then
    for f in "$video"/*; do
        n=$(lower "$(basename "$f")")
        case "$n" in
            *.cin)
                mkdir -p "$DEST/baseq2/video"
                cp -f "$f" "$DEST/baseq2/video/$n"
                movies=$((movies + 1)) ;;
        esac
    done
fi
echo "baseq2: $paks pak(s), $models player model(s), $tracks music track(s), $movies cinematic(s)"

[ -f "$DEST/baseq2/pak0.pak" ] || { echo "ERROR: no baseq2/pak0.pak found under $SRC" >&2; exit 1; }

# The mission packs and CTF: their numbered paks and cinematics
for mod in xatrix rogue ctf; do
    dir=$(subdir "$SRC" "$mod")
    [ -n "$dir" ] || continue
    mpaks=0
    for f in "$dir"/*; do
        case "$(lower "$(basename "$f")")" in
            pak[0-9].pak|pak[0-9][0-9].pak)
                mkdir -p "$DEST/$mod"
                cp -f "$f" "$DEST/$mod/$(lower "$(basename "$f")")"
                mpaks=$((mpaks + 1)) ;;
        esac
    done
    mmovies=0
    video=$(subdir "$dir" video)
    if [ -n "$video" ]; then
        for f in "$video"/*; do
            n=$(lower "$(basename "$f")")
            case "$n" in
                *.cin)
                    mkdir -p "$DEST/$mod/video"
                    cp -f "$f" "$DEST/$mod/video/$n"
                    mmovies=$((mmovies + 1)) ;;
            esac
        done
    fi
    [ $mpaks -gt 0 ] && echo "$mod: $mpaks pak(s), $mmovies cinematic(s)"
done

# Name the version from pak0's checksum
case "$(md5 "$DEST/baseq2/pak0.pak")" in
    1ec55a724dc3109fd50dde71ab581d70) v="Quake II 3.20 pak0" ;;
    *) v="unrecognized pak0 (not 3.20; may still work)" ;;
esac
for n in 1 2; do
    [ -f "$DEST/baseq2/pak$n.pak" ] || v="$v, no pak$n (the 3.20 point release adds it)"
done
echo "Imported into $DEST: $v"
