#!/usr/bin/env bash
# Spike (M1, route C): build the Quake II client for the browser. Qwasm2's Emscripten port of
# Yamagi Quake II, linked statically (client, ref_gles3, baseq2 game) instead of as side modules,
# with its network packets sent over one WebSocket to the gateway (01-websocket-net.patch,
# net_websocket.c, q2ws.js).
#
# Usage: spike/browser-client/build-client.sh        (Git Bash on Windows)
# Needs: vendor/emsdk (installed and activated), vendor/qwasm2-ref (Qwasm2 source),
#        assets/quake2-data/baseq2 (pak files; preloaded into the page's file system)
# Output: spike/browser-client/build/web/ (index.html, .js, .wasm, .data)
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
QW="$ROOT/vendor/qwasm2-ref"
OUT="$HERE/build"
Y="$OUT/src-copy"
OBJ="$OUT/obj"
WEB="$OUT/web"
DATA="${DATA:-$ROOT/assets/quake2-data/baseq2}"
OPT="${OPT:--O2}"

# shellcheck disable=SC1091
source "$ROOT/vendor/emsdk/emsdk_env.sh" > /dev/null 2>&1
command -v emcc > /dev/null || { echo "emcc not found: install vendor/emsdk" >&2; exit 1; }
[ -d "$DATA" ] || { echo "No game data at $DATA" >&2; exit 1; }

mkdir -p "$Y" "$OBJ" "$WEB"
rm -rf "$Y"/* "$OBJ"/* "$WEB"/*
(cd "$QW" && find src -type f \( -name '*.c' -o -name '*.h' \)) | while read -r f; do
  mkdir -p "$Y/$(dirname "$f")"
  tr -d '\r' < "$QW/$f" > "$Y/$f"
done
patch -s -p0 -d "$Y" < "$HERE/01-websocket-net.patch"

# File lists from Qwasm2's Makefile (CLIENT_OBJS_ for Emscripten with SDL 2, REFGL3_OBJS_ +
# glad-gles3, GAME_OBJS_). Code shared by the three modules is compiled once, with the client.
CLIENT="backends/generic/misc client/cl_cin client/cl_image client/cl_console client/cl_download
client/cl_effects client/cl_entities client/cl_input client/cl_inventory client/cl_keyboard
client/cl_lights client/cl_main client/cl_network client/cl_parse client/cl_particles
client/cl_prediction client/cl_screen client/cl_tempentities client/cl_view client/input/gyro
client/menu/menu client/menu/qmenu client/menu/videomenu client/sound/ogg client/sound/sdl
client/sound/sound client/sound/wave client/vid/vid common/argproc common/clientserver
common/collision common/crc common/cmdparser common/cvar common/filesystem common/glob common/md4
common/movemsg common/frame common/netchan common/pmove common/szone common/zone
common/shared/flash common/shared/rand common/shared/shared common/unzip/ioapi common/unzip/unzip
common/unzip/miniz/miniz common/unzip/miniz/miniz_tdef common/unzip/miniz/miniz_tinfl
server/sv_cmd server/sv_conless server/sv_entities server/sv_game server/sv_init server/sv_main
server/sv_save server/sv_send server/sv_user server/sv_world
client/input/sdl2 client/vid/glimp_sdl2
backends/unix/main backends/unix/network backends/unix/signalhandler backends/unix/system
backends/unix/shared/hunk
backends/wasm/capmouse backends/wasm/export backends/wasm/initfs backends/wasm/softexit
backends/wasm/syncfs"

REFGLES3="client/refresh/gl3/gl3_draw client/refresh/gl3/gl3_image client/refresh/gl3/gl3_light
client/refresh/gl3/gl3_lightmap client/refresh/gl3/gl3_main client/refresh/gl3/gl3_mesh
client/refresh/gl3/gl3_misc client/refresh/gl3/gl3_model client/refresh/gl3/gl3_sdl
client/refresh/gl3/gl3_surf client/refresh/gl3/gl3_warp client/refresh/gl3/gl3_shaders
client/refresh/files/common client/refresh/files/surf client/refresh/files/models
client/refresh/files/pcx client/refresh/files/stb client/refresh/files/wal client/refresh/files/pvs
client/refresh/gl3/glad-gles3/src/glad"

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

CFLAGS="$OPT -fno-strict-aliasing -fwrapv -w -sUSE_SDL=2
  -DYQ2OSTYPE=\"Emscripten\" -DYQ2ARCH=\"wasm\" -DNOUNCRYPT -DIOAPI_NO_64 -I$Y/src"
REF_FLAGS="-DYQ2_GL3_GLES3 -DYQ2_GL3_GLES -I$Y/src/client/refresh/gl3/glad-gles3/include
  -DSys_Error=RefGles3_Sys_Error -DCom_Printf=RefGles3_Com_Printf
  -DCom_DPrintf=RefGles3_Com_DPrintf -DCom_Error=RefGles3_Com_Error -DSTB_IMAGE_STATIC
  -Dmodes=RefGles3_modes -Dvid_gamma=RefGles3_vid_gamma -Dvid_fullscreen=RefGles3_vid_fullscreen"
GAME_FLAGS="-DSys_Error=Game_Sys_Error -DCom_Printf=Game_Com_Printf
  -Ddedicated=Game_dedicated -Dmaxclients=Game_maxclients"

objs=()
failed=0
compile() {   # compile <group> <extra flags> <files...>
  local group="$1" extra="$2"
  shift 2
  for f in "$@"; do
    local o="$OBJ/$group/$f.o"
    mkdir -p "$(dirname "$o")"
    emcc $CFLAGS $extra -c "$Y/src/$f.c" -o "$o" || failed=1
    objs+=("$o")
  done
}
compile client "" $CLIENT
compile ref_gles3 "$REF_FLAGS" $REFGLES3
compile baseq2 "$GAME_FLAGS" $GAME
for f in net_websocket static_modules; do
  emcc $CFLAGS -c "$HERE/$f.c" -o "$OBJ/$f.o" || failed=1
  objs+=("$OBJ/$f.o")
done
if [ "$failed" != 0 ]; then echo "Compile errors (above)" >&2; exit 1; fi

emcc $OPT -o "$WEB/index.html" "${objs[@]}" \
  -sUSE_SDL=2 -sFULL_ES3=1 -sMIN_WEBGL_VERSION=2 -sMAX_WEBGL_VERSION=2 \
  -sINITIAL_MEMORY=256MB -sALLOW_MEMORY_GROWTH -sSTACK_SIZE=4MB \
  --shell-file "$QW/wasm/shell.html" --pre-js "$HERE/q2ws.js" \
  --preload-file "$DATA@/baseq2" -lidbfs.js \
  -Wl,--wrap=dlopen -Wl,--wrap=dlsym -Wl,--wrap=dlclose -Wl,--wrap=dlerror -Wl,--wrap=Sys_IsFile

ls -la "$WEB"
