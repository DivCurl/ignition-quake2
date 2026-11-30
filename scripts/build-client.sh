#!/usr/bin/env bash
# Build the browser client: Yamagi Quake II's client compiled with Emscripten, with the browser
# port's changes from Qwasm2 carried as patches in client/patches/, and its network packets sent over
# one WebSocket to the gateway. Two builds, one per renderer (a page's canvas can't change its WebGL
# context): index.html draws with WebGL 2 (ref_gles3), soft.html with the software renderer
# (ref_soft). The client and game code is compiled once for both.
#
# Usage: scripts/build-client.sh            (Windows: run from Git Bash)
# Needs: scripts/get-toolchain.sh run once (Yamagi Quake II source and the Emscripten SDK in
#        vendor/)
# Output: client/build/web/ (index.html/.js/.wasm, soft.html/.js/.wasm, check.js, renderer.js,
#         play.js, build.json; index.data only with PRELOAD)
#
# Environment: EMSDK    Emscripten SDK folder (default: vendor/emsdk)
#              OPT      optimization flags (default -O2)
#              PRELOAD  folder holding baseq2/ to pack into index.data, for a page that runs without
#                       the gateway's data (development only). Default: none, the page loads the game
#                       data from the gateway (client/q2data.js)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CLIENT_DIR="$ROOT/client"
VENDOR_SRC="$ROOT/vendor/yquake2-src/src"
OUT="$CLIENT_DIR/build"
Y="$OUT/yquake2"
OBJ="$OUT/obj"
WEB="$OUT/web"
OPT="${OPT:--O2}"
EMSDK="${EMSDK:-$ROOT/vendor/emsdk}"
PRELOAD="${PRELOAD:-none}"

# shellcheck disable=SC1091
source "$EMSDK/emsdk_env.sh" > /dev/null 2>&1 || true
command -v emcc > /dev/null || { echo "emcc not found: install the Emscripten SDK in vendor/emsdk" >&2; exit 1; }
if [ ! -d "$VENDOR_SRC" ]; then
  echo "Yamagi Quake II source not found in vendor/yquake2-src. Run scripts/get-toolchain.sh first." >&2
  exit 1
fi

# Work on a copy of the source so vendor/ stays pristine: LF line endings, the browser port's own
# files (backends/wasm), then the patches: the engine's prototype fix, and the client's.
mkdir -p "$Y" "$OBJ" "$WEB"
rm -rf "$Y"/* "$OBJ"/* "$WEB"/*
(cd "$VENDOR_SRC/.." && find src -type f \( -name '*.c' -o -name '*.h' \)) | while read -r f; do
  mkdir -p "$Y/$(dirname "$f")"
  tr -d '\r' < "$VENDOR_SRC/../$f" > "$Y/$f"
done
mkdir -p "$Y/src/backends/wasm"
cp -r "$CLIENT_DIR/backends-wasm/." "$Y/src/backends/wasm/"
patch -s -p0 -d "$Y" < "$ROOT/engine/patches/02-getplayerspeed-prototype.patch"
for p in "$CLIENT_DIR"/patches/*.patch; do
  patch -s -p0 -d "$Y" < "$p"
done

# The file lists follow Yamagi's Makefile for an SDL 2 client (CLIENT_OBJS_, REFGL3_OBJS_ with
# glad-gles3, GAME_OBJS_), plus the browser port's backends/wasm. Left out: OpenAL and curl
# (compiled out without USE_OPENAL/USE_CURL anyway). Code shared by the three modules is compiled
# once, with the client.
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
backends/wasm/capmouse backends/wasm/export backends/wasm/initfs backends/wasm/softexit
backends/wasm/syncfs"

REFFILES="client/refresh/files/common client/refresh/files/surf client/refresh/files/models
client/refresh/files/pcx client/refresh/files/stb client/refresh/files/wal client/refresh/files/pvs"

REFGLES3="client/refresh/gl3/gl3_draw client/refresh/gl3/gl3_image client/refresh/gl3/gl3_light
client/refresh/gl3/gl3_lightmap client/refresh/gl3/gl3_main client/refresh/gl3/gl3_mesh
client/refresh/gl3/gl3_misc client/refresh/gl3/gl3_model client/refresh/gl3/gl3_sdl
client/refresh/gl3/gl3_surf client/refresh/gl3/gl3_warp client/refresh/gl3/gl3_shaders
client/refresh/gl3/glad-gles3/src/glad $REFFILES"

REFSOFT="client/refresh/soft/sw_aclip client/refresh/soft/sw_alias client/refresh/soft/sw_bsp
client/refresh/soft/sw_draw client/refresh/soft/sw_edge client/refresh/soft/sw_image
client/refresh/soft/sw_light client/refresh/soft/sw_main client/refresh/soft/sw_misc
client/refresh/soft/sw_model client/refresh/soft/sw_part client/refresh/soft/sw_poly
client/refresh/soft/sw_polyset client/refresh/soft/sw_rast client/refresh/soft/sw_scan
client/refresh/soft/sw_sprite client/refresh/soft/sw_surf $REFFILES"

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

# As in build-engine.sh: the renderer's and the game's glue (and a few globals that would clash)
# renamed per module, so all three link into one module without changing behavior.
GLES3_FLAGS="-DYQ2_GL3_GLES3 -DYQ2_GL3_GLES -I$Y/src/client/refresh/gl3/glad-gles3/include
  -DSys_Error=RefGles3_Sys_Error -DCom_Printf=RefGles3_Com_Printf
  -DCom_DPrintf=RefGles3_Com_DPrintf -DCom_Error=RefGles3_Com_Error -DSTB_IMAGE_STATIC
  -Dmodes=RefGles3_modes -Dvid_gamma=RefGles3_vid_gamma -Dvid_fullscreen=RefGles3_vid_fullscreen"
SOFT_FLAGS="-DSys_Error=RefSoft_Sys_Error -DCom_Printf=RefSoft_Com_Printf
  -DCom_DPrintf=RefSoft_Com_DPrintf -DCom_Error=RefSoft_Com_Error -DSTB_IMAGE_STATIC
  -Dmodes=RefSoft_modes -Dvid_gamma=RefSoft_vid_gamma -Dvid_fullscreen=RefSoft_vid_fullscreen"
GAME_FLAGS="-DSys_Error=Game_Sys_Error -DCom_Printf=Game_Com_Printf
  -Ddedicated=Game_dedicated -Dmaxclients=Game_maxclients"

failed=0
compile() {   # compile <group> <extra flags> <files...>: objects listed in the array named <group>
  local group="$1" extra="$2"
  shift 2
  declare -g -a "$group"
  for f in "$@"; do
    local o="$OBJ/$group/$f.o"
    mkdir -p "$(dirname "$o")"
    emcc $CFLAGS $extra -c "$Y/src/$f.c" -o "$o" || failed=1
    eval "$group+=(\"\$o\")"
  done
}
compile client "" $CLIENT
compile baseq2 "$GAME_FLAGS" $GAME
compile ref_gles3 "$GLES3_FLAGS" $REFGLES3
compile ref_soft "$SOFT_FLAGS" $REFSOFT
ours=()
for f in net_websocket data_gate page; do
  emcc $CFLAGS -c "$CLIENT_DIR/$f.c" -o "$OBJ/$f.o" || failed=1
  ours+=("$OBJ/$f.o")
done
# The models' memory (hunks): the server's allocator, malloc and free, in place of Yamagi's
# backends/unix/shared/hunk.c, whose Hunk_Free does nothing in the browser build (patch 01), so
# every map change and video restart (a resize at Native) kept the old models' memory
for f in hunk_headless; do
  emcc $CFLAGS -c "$ROOT/engine/$f.c" -o "$OBJ/$f.o" || failed=1
  ours+=("$OBJ/$f.o")
done
# static_modules.c names the build's renderer, so once per build
for r in gles3 soft; do
  emcc $CFLAGS -DHL_RENDERER=\"$r\" -c "$CLIENT_DIR/static_modules.c" -o "$OBJ/static_modules_$r.o" || failed=1
done
if [ "$failed" != 0 ]; then echo "Compile errors (above)" >&2; exit 1; fi

# Game data: by default the page loads it from the gateway (client/q2data.js: the gateway's manifest,
# kept in the browser's IndexedDB), and client/q2diag.js measures stalls for its reports. PRELOAD
# packs a folder's baseq2/ into index.data instead.
data=()
pre=(--pre-js "$CLIENT_DIR/q2data.js" --pre-js "$CLIENT_DIR/q2diag.js")
if [ "$PRELOAD" != "none" ] && [ -d "$PRELOAD/baseq2" ]; then
  data=(--preload-file "$PRELOAD/baseq2@/baseq2")
  pre=()
  echo "Preloading game data from $PRELOAD/baseq2 (development only)"
fi

# The page scripts: the play page, the browser check and the renderer choice
cp "$CLIENT_DIR/check.js" "$CLIENT_DIR/renderer.js" "$CLIENT_DIR/play.js" "$WEB/"

# One link per renderer. --wrap: the renderer and game "libraries" resolve to the linked-in code
# (client/static_modules.c). Each page is stamped with its renderer, its .wasm and a build id,
# which the browser check compares against the gateway's build.json.
link() {   # link <renderer> <page name> <renderer objects array> <extra link flags...>
  local r="$1" name="$2"
  local -n refobjs="$3"
  shift 3
  emcc $OPT -o "$WEB/$name.html" "${client[@]}" "${baseq2[@]}" "${refobjs[@]}" "${ours[@]}" \
    "$OBJ/static_modules_$r.o" \
    -sUSE_SDL=2 "$@" \
    -sINITIAL_MEMORY=256MB -sALLOW_MEMORY_GROWTH -sSTACK_SIZE=4MB \
    -sFORCE_FILESYSTEM=1 -sEXPORTED_RUNTIME_METHODS=FS,addRunDependency,removeRunDependency,ccall,UTF8ToString \
    --shell-file "$CLIENT_DIR/web/shell.html" --pre-js "$CLIENT_DIR/q2ws.js" --pre-js "$CLIENT_DIR/q2pace.js" "${pre[@]}" "${data[@]}" \
    -lidbfs.js \
    -Wl,--wrap=dlopen -Wl,--wrap=dlsym -Wl,--wrap=dlclose -Wl,--wrap=dlerror -Wl,--wrap=Sys_IsFile
  local id
  id=$(cat "$WEB/$name.wasm" "$WEB/$name.js" "$WEB/check.js" "$WEB/renderer.js" "$WEB/play.js" | sha256sum | cut -c1-12)
  sed -i -e "s/@CLIENT_BUILD@/$id/" -e "s/@CLIENT_RENDERER@/$r/" -e "s/@CLIENT_WASM@/$name.wasm/" "$WEB/$name.html"
  builds+=("\"$r\":\"$id\"")
}
builds=()
link gles3 index ref_gles3 -sFULL_ES3=1 -sMIN_WEBGL_VERSION=2 -sMAX_WEBGL_VERSION=2
# The software renderer shows its frames through SDL's own 2D renderer: no WebGL 2 needed
link soft soft ref_soft
(IFS=,; printf '{%s}\n' "${builds[*]}") > "$WEB/build.json"

echo "Built $WEB:"
ls -la "$WEB"
