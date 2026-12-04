#!/usr/bin/env bash
# Build the Quake II engine: Yamagi Quake II (client, server, software renderer and a game)
# compiled to a WebAssembly (WASI reactor) module, with the headless platform layer from engine/.
# One module per game, as each game's code defines the same names: baseq2, and the mission packs'
# and CTF's game code from Yamagi's repositories (The Reckoning, Ground Zero, ThreeWave CTF).
#
# Usage: scripts/build-engine.sh            (Windows: run from Git Bash)
# Needs: scripts/get-toolchain.sh run once (wasi-sdk and the Yamagi Quake II sources in vendor/).
# Output: engine/build/quake2.wasm (baseq2), quake2-xatrix.wasm, quake2-rogue.wasm,
#         quake2-ctf.wasm (headless-renderer packages them into its jar). A game whose source
#         isn't in vendor/ is skipped.
#
# Environment: WASI_SDK  wasi-sdk folder (default: the one in vendor/)
#              OPT       optimization flags (default -O2)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ENGINE_DIR="$ROOT/engine"
VENDOR_SRC="$ROOT/vendor/yquake2-src/src"
OUT="$ENGINE_DIR/build"
Y="$OUT/yquake2"
OBJ="$OUT/obj"
OPT="${OPT:--O2}"

if [ -z "${WASI_SDK:-}" ]; then
  for d in "$ROOT"/vendor/wasi-sdk-*; do [ -d "$d" ] && WASI_SDK="$d"; done
fi
if [ -z "${WASI_SDK:-}" ] || [ ! -d "$WASI_SDK" ]; then
  echo "wasi-sdk not found in vendor/. Run scripts/get-toolchain.sh first, or set WASI_SDK." >&2
  exit 1
fi
if [ ! -d "$VENDOR_SRC" ]; then
  echo "Yamagi Quake II source not found in vendor/yquake2-src. Run scripts/get-toolchain.sh first." >&2
  exit 1
fi
CC="$WASI_SDK/bin/clang"
[ -x "$CC" ] || CC="$WASI_SDK/bin/clang.exe"

# Work on a copy of the source so vendor/ stays pristine: LF line endings, then our patches.
# Empty the folders rather than delete them: on Windows a shell or editor open in one would block it
mkdir -p "$Y" "$OBJ"
rm -rf "$Y"/* "$OBJ"/*
(cd "$VENDOR_SRC/.." && find src -type f \( -name '*.c' -o -name '*.h' \)) | while read -r f; do
  mkdir -p "$Y/$(dirname "$f")"
  tr -d '\r' < "$VENDOR_SRC/../$f" > "$Y/$f"
done
for p in "$ENGINE_DIR"/patches/*.patch; do
  patch -s -p0 -d "$Y" < "$p"
done

# The file lists follow Yamagi's Makefile (CLIENT_OBJS_, REFSOFT_OBJS_, GAME_OBJS_). Left out:
# the SDL video and input backends, OpenAL and curl (compiled out without USE_OPENAL/USE_CURL
# anyway) and backends/unix and backends/generic, all replaced by engine/. Code shared between the three modules
# (shared.c, flash.c, rand.c, md4.c) is compiled once, with the client.
CLIENT="
client/cl_cin client/cl_image client/cl_console client/cl_download client/cl_effects
client/cl_entities client/cl_input client/cl_inventory client/cl_keyboard client/cl_lights
client/cl_main client/cl_network client/cl_parse client/cl_particles client/cl_prediction
client/cl_screen client/cl_tempentities client/cl_view
client/input/gyro client/menu/menu client/menu/qmenu client/menu/videomenu
client/sound/ogg client/sound/sdl client/sound/sound client/sound/wave client/vid/vid
common/argproc common/clientserver common/collision common/crc common/cmdparser common/cvar
common/filesystem common/glob common/md4 common/movemsg common/frame common/netchan
common/pmove common/szone common/zone
common/shared/flash common/shared/rand common/shared/shared
common/unzip/ioapi common/unzip/unzip common/unzip/miniz/miniz common/unzip/miniz/miniz_tdef
common/unzip/miniz/miniz_tinfl
server/sv_cmd server/sv_conless server/sv_entities server/sv_game server/sv_init server/sv_main
server/sv_save server/sv_send server/sv_user server/sv_world"

REFSOFT="client/refresh/soft/sw_aclip client/refresh/soft/sw_alias client/refresh/soft/sw_bsp
client/refresh/soft/sw_draw client/refresh/soft/sw_edge client/refresh/soft/sw_image
client/refresh/soft/sw_light client/refresh/soft/sw_main client/refresh/soft/sw_misc
client/refresh/soft/sw_model client/refresh/soft/sw_part client/refresh/soft/sw_poly
client/refresh/soft/sw_polyset client/refresh/soft/sw_rast client/refresh/soft/sw_scan
client/refresh/soft/sw_sprite client/refresh/soft/sw_surf
client/refresh/files/surf client/refresh/files/common client/refresh/files/models
client/refresh/files/pcx client/refresh/files/stb client/refresh/files/wal
client/refresh/files/pvs"

GAME="game/g_ai game/g_chase game/g_cmds game/g_combat game/g_func game/g_items game/g_main
game/g_misc game/g_monster game/g_phys game/g_spawn game/g_svcmds game/g_target game/g_trigger
game/g_turret game/g_utils game/g_weapon
game/monster/berserker/berserker game/monster/boss2/boss2 game/monster/boss3/boss3
game/monster/boss3/boss31 game/monster/boss3/boss32 game/monster/brain/brain
game/monster/chick/chick game/monster/flipper/flipper game/monster/float/float
game/monster/flyer/flyer game/monster/gladiator/gladiator game/monster/gunner/gunner
game/monster/hover/hover game/monster/infantry/infantry game/monster/insane/insane
game/monster/medic/medic game/monster/misc/move game/monster/mutant/mutant
game/monster/parasite/parasite game/monster/soldier/soldier game/monster/supertank/supertank
game/monster/tank/tank game/player/client game/player/hud game/player/trail game/player/view
game/player/weapon game/savegame/savegame"

# setjmp/longjmp (Com_Error's ERR_DROP, every demo end) uses the Wasm exception-handling proposal
# in its current encoding; Chicory can't parse the legacy one. USE_SDL3 selects the SDL 3 code
# paths, which build against the headless stand-in in engine/shim (no real SDL).
CFLAGS="$OPT -fno-strict-aliasing -fwrapv -w
  -DHEADLESS -DUSE_SDL3 -DYQ2OSTYPE=\"WASI\" -DYQ2ARCH=\"wasm32\" -DNOUNCRYPT -DIOAPI_NO_64
  -I$Y/src -I$ENGINE_DIR/shim
  -mllvm -wasm-enable-sjlj -mllvm -wasm-use-legacy-eh=false"

# The renderer and the game each carry glue that routes Com_Printf, Sys_Error and friends
# through their import tables. Linked into one module those names would clash with the
# engine's, so each module's copies are renamed; their behavior is unchanged.
REF_RENAME="-DSys_Error=RefSoft_Sys_Error -DCom_Printf=RefSoft_Com_Printf
  -DCom_DPrintf=RefSoft_Com_DPrintf -DCom_Error=RefSoft_Com_Error -DSTB_IMAGE_STATIC"
GAME_RENAME="-DSys_Error=Game_Sys_Error -DCom_Printf=Game_Com_Printf
  -Ddedicated=Game_dedicated -Dmaxclients=Game_maxclients"

objs=()
failed=0
compile() {   # compile <group> <extra flags> <files...>
  local group="$1" extra="$2"
  shift 2
  for f in "$@"; do
    local o="$OBJ/$group/$f.o"
    mkdir -p "$(dirname "$o")"
    "$CC" $CFLAGS $extra -c "$Y/src/$f.c" -o "$o" || failed=1
    objs+=("$o")
  done
}
compile client "" $CLIENT
compile ref_soft "$REF_RENAME" $REFSOFT
for f in sys_headless sv_headless vid_headless in_headless net_headless hunk_headless sdl_headless; do
  "$CC" $CFLAGS -c "$ENGINE_DIR/$f.c" -o "$OBJ/$f.o" || failed=1
  objs+=("$OBJ/$f.o")
done
if [ "$failed" != 0 ]; then echo "Compile errors (above)" >&2; exit 1; fi
engine_objs=("${objs[@]}")

# Links the engine with one game: link <game> <output>. The game's objects are in $OBJ/<game>/.
# --wrap=stat: every stat goes through __wrap_stat in sys_headless.c, which works around Chicory's
# WASI stat failing on Windows hosts. --wrap=fopen: every fopen goes through __wrap_fopen there,
# which retries a read with the file name matched in any case.
link() {
  local game="$1" out="$OUT/$2"
  printf 'const char hl_game[] = "%s";\n' "$game" > "$OBJ/$game/hl_game.c"
  "$CC" $CFLAGS -c "$OBJ/$game/hl_game.c" -o "$OBJ/$game/hl_game.o"
  "$CC" $OPT -mexec-model=reactor -o "$out" "${engine_objs[@]}" "${objs[@]}" "$OBJ/$game/hl_game.o" \
    -Wl,-z,stack-size=8388608 -Wl,--wrap=fopen -Wl,--wrap=stat -lsetjmp -lm
  echo "Built $out ($(wc -c < "$out") bytes)"
}

# The game's report for the gateway (engine/g_headless.c), compiled against each game's own headers
game_report() {   # game_report <game> <the game's source folder holding header/>
  local o="$OBJ/$1/g_headless.o"
  mkdir -p "$(dirname "$o")"
  "$CC" $CFLAGS $GAME_RENAME -I"$2" -c "$ENGINE_DIR/g_headless.c" -o "$o" || failed=1
  objs+=("$o")
}

objs=()
compile baseq2 "$GAME_RENAME" $GAME
game_report baseq2 "$Y/src/game"
if [ "$failed" != 0 ]; then echo "Compile errors (above)" >&2; exit 1; fi
link baseq2 quake2.wasm

# The mission packs and CTF: their sources as they are (LF line endings), the files their
# Makefile lists, without their copy of the shared code (shared.c, flash.c, rand.c: the same as the
# engine's, compiled with the client)
for game in xatrix rogue ctf; do
  src="$ROOT/vendor/$game-src"
  if [ ! -f "$src/Makefile" ]; then
    echo "Skipped $game: no source in vendor/$game-src (scripts/get-toolchain.sh)"
    continue
  fi
  G="$Y/../$game"
  rm -rf "$G"
  (cd "$src" && find src -type f \( -name '*.c' -o -name '*.h' \)) | while read -r f; do
    mkdir -p "$G/$(dirname "$f")"
    tr -d '\r' < "$src/$f" > "$G/$f"
  done
  # The game's own patches (engine/patches/<game>/: the report's hooks)
  for p in "$ENGINE_DIR"/patches/"$game"/*.patch; do
    if [ -f "$p" ]; then patch -s -p0 -d "$G" < "$p"; fi
  done
  upper=$(echo "$game" | tr '[:lower:]' '[:upper:]')
  files=$(awk "/^${upper}_OBJS_ = /{f=1;next} f&&/^[[:space:]]*\$/{f=0} f" "$src/Makefile" \
    | tr -d '\\\t\r' | tr -s ' ' '\n' | grep '\.o$' | grep -v '^src/shared/' | sed 's/\.o$//')
  objs=()
  for f in $files; do
    o="$OBJ/$game/$f.o"
    mkdir -p "$(dirname "$o")"
    "$CC" $CFLAGS $GAME_RENAME -c "$G/$f.c" -o "$o" || failed=1
    objs+=("$o")
  done
  game_report "$game" "$G/src"
  if [ "$failed" != 0 ]; then echo "Compile errors in $game (above)" >&2; exit 1; fi
  link "$game" "quake2-$game.wasm"
done
