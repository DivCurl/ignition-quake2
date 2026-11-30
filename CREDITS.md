# Credits and Licenses

## Ignition Quake II

Copyright (C) 2026 Mike Dillmann (DivCurl)

This project is licensed under the GNU General Public License v3 or later. See [LICENSE](LICENSE)
for the full text. One part is GPL v2 or later instead: the engine's platform code (`engine/`),
which is compiled into the game engines (`quake2.wasm` and the mission packs' and CTF's
`quake2-GAME.wasm`). Each engine is a GPL v2 work, so the mission packs' game code, whose license
text is GPL v2, can be built into one
([below](#the-reckoning-ground-zero-and-threewave-ctf-game-code)). The module runs the engines as
separate programs.

The module carries this file, LICENSE and the license texts of everything it includes
(`ignition-module/gateway/src/main/resources/licenses/`), and serves them at
`/system/quake2/licenses`, linked from the start page.

This project is not affiliated with or endorsed by Inductive Automation, id Software,
Bethesda Softworks, or the Yamagi Quake II project. "Ignition" is a trademark of Inductive
Automation, Inc. "Quake" and "Quake II" are trademarks of id Software LLC.

---

## Yamagi Quake II

Copyright (C) 1997-2001 id Software, Inc.
Copyright (C) Yamagi Burmeister and the Yamagi Quake II contributors
https://github.com/yquake2/yquake2

Yamagi Quake II is a source port of id Software's Quake II source code (released by id Software
in 2001). Licensed under the GNU General Public License v2 or later.

The engine (client, server, software renderer and the baseq2 game) is compiled from Yamagi
Quake II 8.70, unmodified apart from the small patches in `engine/patches/`. The headless
platform drivers in `engine/` are based on Yamagi's `backends/unix/` (`system.c`, `network.c`,
`shared/hunk.c`), `client/vid/glimp_sdl3.c` and `client/input/sdl3.c`; those five files
(`sys_`, `net_`, `hunk_`, `vid_` and `in_headless.c`) keep id Software's and Yamagi Burmeister's
copyright and their GPL v2 or later notices; the rest of `engine/` (`sv_headless.c`,
`sdl_headless.c` and the SDL stand-in in `engine/shim/`) is this project's own code under GPL v2 or
later too. The rest of this project's source is GPL v3 or later.

Yamagi Quake II includes code under its own permissive licenses, compiled into the engine and the
browser client from Yamagi's source; their full texts are in Yamagi's `LICENSE` file:

| Code | In Yamagi's source | License |
|---|---|---|
| minizip (unzip) | `src/common/unzip/` | Info-ZIP License; zlib License (Gilles Vollant, Jean-loup Gailly and Mark Adler) |
| miniz | `src/common/unzip/miniz/` | MIT License (RAD Game Tools and Valve Software; Rich Geldreich and Tenacious Software) |
| stb_image, stb_image_resize | `src/client/refresh/files/` | MIT License or Public Domain (Sean Barrett) |
| stb_image_write | `src/client/vid/header/` | MIT License or Public Domain (Sean Barrett) |
| stb_vorbis (the music) | `src/client/sound/header/` | MIT License or Public Domain (Sean Barrett) |
| glad (the browser client's OpenGL ES 3 loader) | `src/client/refresh/gl3/glad-gles3/` | MIT License (David Herberth); the Khronos specifications it is generated from, Apache License 2.0 |

The source itself is not included in this repository; `scripts/get-toolchain.sh` fetches it into
`vendor/`.

---

## The Reckoning, Ground Zero and ThreeWave CTF Game Code

Copyright (C) 1997-2001 id Software, Inc.
Copyright (C) Yamagi Burmeister and the Yamagi Quake II contributors
https://github.com/yquake2/xatrix, https://github.com/yquake2/rogue, https://github.com/yquake2/ctf

Yamagi's bug-fixed game code for the mission packs, The Reckoning (`xatrix`, by Xatrix
Entertainment) and Ground Zero (`rogue`, by Rogue Entertainment), and for ThreeWave CTF (`ctf`),
from id Software's releases: tags `XATRIX_2_17`, `ROGUE_2_16` and `CTF_1_13`, compiled unmodified,
each into an engine of its own (`quake2-xatrix.wasm`, `quake2-rogue.wasm`, `quake2-ctf.wasm`).
Licensed under the GNU General Public License v2: each repository's `LICENSE` is the GPL v2 text
and its README says "GPL version 2"; CTF's files, and some of the mission packs', carry "version 2
or (at your option) any later version" notices, and many of the mission packs' files carry none.
As it is unclear whether "version 2" means only version 2, the code built with them (the engine,
GPL v2 or later) allows either reading. The source itself is not included in this repository;
`scripts/get-toolchain.sh` fetches it into `vendor/`. The mission packs' game data (their maps,
models and sounds) is id Software's, not covered by the GPL, and not included.

---

## Qwasm2

Copyright (C) 2024-2026 Gregory Maynard-Hoare
https://github.com/GMH-Code/Qwasm2

Qwasm2 is a WebAssembly port of Yamagi Quake II for the browser. Licensed under the GNU General
Public License v2 or later.

The browser client is built from Yamagi Quake II 8.70 with Qwasm2's browser port changes, moved
from its Yamagi 8.60 base: `client/patches/01`–`03` and `client/backends-wasm/` (its
`src/backends/wasm`, unmodified, with its GPL v2 or later notices). Its page shell was the
starting point for the play page, `client/web/shell.html` and `client/play.js`, now this
project's own; the pointer lock and file export callbacks in `client/play.js` are adapted from it.
Qwasm2's warning-only changes and its dimming of screen flashes are left out.

---

## Emscripten

https://github.com/emscripten-core/emscripten

The browser client is compiled with Emscripten 7.0.1 (MIT License and University of
Illinois/NCSA Open Source License), which also provides its SDL 2 port (SDL 2.32.10, zlib License)
and runtime library.

---

## Quake II Game Data

Copyright (C) 1997 id Software, Inc.

Quake II's game data (`baseq2/pak0.pak` and the other paks, the mission packs) is **not**
covered by the GPL and is **not** included in this repository or in the module. The user
supplies their own copy.

---

## Quake II Emblem (Start Page Header and Play Page Bar)

Copyright (C) id Software LLC. All rights reserved.

`ignition-module/gateway/src/main/resources/static/quake2-emblem.jpg` and `quake2-icon.jpg` are
square crops of the green "Q II" emblem from id Software's Quake II key art, scaled down, used as
the start page logo and the play page's bar icon. They are id Software's artwork, **not covered
by this project's GPLv3 license**, and included without a license from id Software. They will be
removed on request from the rights holder.

---

## Chicory

Copyright (C) Dylibso, Inc. and contributors
https://github.com/dylibso/chicory

Pure-Java WebAssembly runtime: runs the engine inside the JVM. Version 1.7.5.
Licensed under the Apache License 2.0.

Chicory's compiler uses the [ASM](https://asm.ow2.io/) bytecode library, version 9.9.1
(Copyright (C) INRIA, France Telecom; BSD 3-Clause License).

---

## wasi-sdk and wasi-libc

https://github.com/WebAssembly/wasi-sdk
https://github.com/WebAssembly/wasi-libc

The engine is compiled with wasi-sdk 34 (clang/LLVM, Apache License 2.0 with LLVM
Exceptions), and `quake2.wasm` links wasi-libc, which is licensed under the Apache
License 2.0 with LLVM Exceptions, the Apache License 2.0, or the MIT License, and
includes code from musl libc (MIT License).
