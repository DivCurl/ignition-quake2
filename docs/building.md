# Building Ignition Quake II

[← Back to the README](../README.md)

How to build the engine (the game's server, run in the gateway JVM), the browser client and the
Ignition module, package and sign it, make a release, and test and benchmark it.

- [Prerequisites](#prerequisites)
- [Get the toolchain](#get-the-toolchain)
- [Build the engine](#build-the-engine)
- [Build the browser client](#build-the-browser-client)
- [Ignition SDK (one-time setup)](#ignition-sdk-one-time-setup)
- [Build and package the module](#build-and-package-the-module)
- [The demo build](#the-demo-build)
- [Releases](#releases)
- [Browser check](#browser-check)
- [Games on the gateway](#games-on-the-gateway)
- [Game data packs](#game-data-packs)
- [Music and cinematics](#music-and-cinematics)
- [Metrics](#metrics)
- [Screenshots](#screenshots)
- [Network latency](#network-latency)
- [Benchmark](#benchmark)
- [Engine patches](#engine-patches)
- [Platform layer](#platform-layer)
- [Client patches](#client-patches)

---

## Prerequisites

- Java 11+ and Maven 3.8+ *(the code compiles to Java 11 bytecode; Ignition brings its own
  runtime: Java 17 for 8.3)*
- bash, `curl`, `tar`, `git` and `patch`. On Windows, Git Bash has all of them
- Docker, for the Ignition SDK jars and the test gateway; `zip` to package the module on Linux or
  Mac (Windows packages with PowerShell)
- About 3 GB of disk for the toolchain
- A copy of Quake II's game data: the folder that holds `baseq2/`
- Optional: Google Chrome, for the headless browser tests (`spike/browser-client/tools/ChromeCheck.java`)

---

## Get the toolchain

Run once:

```bash
scripts/get-toolchain.sh
```

Downloads into `vendor/` (gitignored):

| What | Version | Source |
|---|---|---|
| wasi-sdk (clang for WebAssembly/WASI) | 34 (clang 23.1.0-rc3); about 600 MB download | [WebAssembly/wasi-sdk](https://github.com/WebAssembly/wasi-sdk/releases/tag/wasi-sdk-34) |
| Emscripten SDK (the browser client) | 7.0.1; about 700 MB download | [emscripten-core/emsdk](https://github.com/emscripten-core/emsdk) |
| Yamagi Quake II source (GPL) | 8.70, tag `QUAKE2_8_70`, commit `76e81f9f3fc3ed859006d81904bfeb6cb33fb525` | [yquake2/yquake2](https://github.com/yquake2/yquake2) |
| The Reckoning's game code (GPL) | tag `XATRIX_2_17`, commit `d368a5ebd8faf154e2403436ecf3a87c28f7ace3` | [yquake2/xatrix](https://github.com/yquake2/xatrix) |
| Ground Zero's game code (GPL) | tag `ROGUE_2_16`, commit `9ebe99cc16219f7652f98c153c66d0f94d8b1483` | [yquake2/rogue](https://github.com/yquake2/rogue) |
| ThreeWave CTF's game code (GPL) | tag `CTF_1_13`, commit `a0d8b16730769464ec121de628304db0073886c0` | [yquake2/ctf](https://github.com/yquake2/ctf) |

The script picks the wasi-sdk build for the current OS and CPU, and skips anything already
present. Chicory comes from Maven Central during the Maven build.

---

## Build the engine

```bash
scripts/build-engine.sh          # engine/build/quake2.wasm, quake2-xatrix.wasm ... (Git Bash on Windows)
cd headless-renderer
mvn package
```

`build-engine.sh` copies Yamagi's source from `vendor/` to `engine/build/yquake2/` (with LF line
endings), applies [the patches](#engine-patches), and compiles it with the headless platform layer
in `engine/`. The result is `engine/build/quake2.wasm` (about 1.8 MB): the client, the server, the
software renderer (`ref_soft`) and the baseq2 game in one module, from the file lists in Yamagi's
`Makefile`. Set `OPT` to change the optimization flags (default `-O2`).

**One module per game.** The mission packs' and CTF's game code define the same names as baseq2's,
so each gets an engine of its own: `quake2-xatrix.wasm`, `quake2-rogue.wasm` and `quake2-ctf.wasm`
(1.6 to 2.0 MB each). Each is built from its repository in `vendor/` as it is, with the files its
`Makefile` lists, minus its copy of the shared code (the engine's is used). The engine is compiled
once and linked four times. A game whose source isn't there is skipped. An engine runs with its
game as its game folder (`Quake2Engine` passes `+set game xatrix`).

Yamagi builds the renderer and the game as shared libraries. Here they're linked in, and
`Sys_LoadLibrary` and `Sys_GetGameAPI` return their entry points. Each carries its own glue
(`Com_Printf`, `Sys_Error` and friends, routed through its import table). That glue is renamed at
compile time so it doesn't clash with the engine's, and the renderer's copy of `stb_image` is
compiled `static`. Code shared by all three (`shared.c`, `flash.c`, `rand.c`, `md4.c`) is compiled
once.

Maven then builds `headless-renderer` into `target/headless-renderer-1.1.0.jar`, with
`quake2.wasm` and `quake2-GAME.wasm` at the jar root and Chicory in `target/lib/`.

---

## Build the browser client

```bash
scripts/build-client.sh          # client/build/web/ (Git Bash on Windows)
```

The browser runs Quake II's own client: Yamagi's client code compiled with Emscripten, drawing with
the OpenGL ES 3 renderer (`ref_gles3`) on WebGL 2 or with the software renderer (`ref_soft`). The
game's server runs in the gateway (the engine above), and the two talk Quake II's network protocol
over one WebSocket.

`build-client.sh` copies Yamagi's source from `vendor/` to `client/build/yquake2/` (LF line
endings) and adds the browser port's own files (`client/backends-wasm/`, from Qwasm2). It applies
the engine's patch 02 and [the client patches](#client-patches), compiles the client and the baseq2
game once, and links two builds into `client/build/web/`, one per renderer:

| Page | Renderer | Files |
|---|---|---|
| `index.html` | GLES3 on WebGL 2 (the default) | `index.js`, `index.wasm` (1.6 MB) |
| `soft.html` | Software, its frames shown through SDL's own 2D renderer (no WebGL 2 needed) | `soft.js`, `soft.wasm` (1.8 MB) |

Both builds are the play page (`client/web/shell.html` with `client/play.js`): the game under one
bar, in ignition-quake's style. The bar has the game and level, the page's links, and the
renderer, size, frame rate and round trip. Alongside go the [browser check](#browser-check)'s
`check.js`, the renderer choice's `renderer.js`, and `build.json` (each build's id).

The renderer and the game are linked in, with their glue renamed as for the engine, and
`client/static_modules.c` answers the loader's `dlopen` for them. `client/page.c` lets the page run
console commands (`q2_cmd`) and save the player's settings (`q2_save_config`). Set `OPT` to change
the optimization flags (default `-O2`).

**The play page** (`client/play.js`):

- **Its game**: `?game=ID`, started from the start page. Without it, the query is the engine's own
  arguments (the stand-alone harness: `?+connect&10.0.0.1`).
- **Size**: at the Player bar's "Native", OpenGL renders at the game area's own pixel size,
  widescreen included and up to twice the CSS size on high-density screens. It follows window
  resizes and fullscreen (a custom `r_mode`, changed with `vid_restart`). The software renderer
  renders at half that size, each pixel shown 2x2. A set resolution is scaled to fill the area,
  keeping its shape, with crisp pixels. Yamagi scales the HUD and console with the size.
- **Controls**: Quake II's defaults (`default.cfg`), with WASD, jump on the right mouse button and
  weapons on the wheel added from a `yq2.cfg` the page writes. Yamagi runs it after `default.cfg`
  and before the player's `config.cfg`, so the player's own changes still win.
- **Settings kept**: the engine writes `config.cfg` only at shutdown, which a closing tab never
  reaches, and a save started as the page closes may not finish. So every 15 s the page has the
  engine write it (`q2_write_config`) and keeps it in the browser if it changed, and does that once
  more when the page is hidden or closed.
- **Visual options**: Yamagi's own Video menu. Anti-aliasing (MSAA) comes from the WebGL context,
  which is made when the page loads, so a change applies at the next load. Anisotropic filtering
  goes up to 16x. Texture filter "nearest" is the "retro GL" look (unfiltered textures, smooth
  lightmaps). Fullscreen also locks the keyboard (Chrome and Edge, on HTTPS or localhost), so `Esc`
  and `Ctrl+W` stay in the game.
- **Sound** on or off is kept in the browser. The client's audio context is suspended while it's
  off, and while the page is hidden. Once the game runs, the page sets `s_mixahead 0.06` (Quake
  II's is 0.14 s, and the browser adds about 50 ms) after the player's config, which archives it.
- **Quick Save** runs `save quick`, like F6 (single player; hidden in matches).
- **A hidden page** gets no display frames, so `client/q2pace.js` has a Web Worker's timer run the
  main loop 10 times a second (its timing set to `setTimeout`, its scheduler swapped for "a pass is
  due") until the page is shown again. That way a match keeps a player whose tab is in the
  background.
- **The mouse**: SDL keeps asking for pointer lock, but the browser lets it go when the page loses
  focus or on Esc. While the game is in a level without the lock, a "Click to capture the mouse"
  hint shows. A capture-phase `mousedown` listener takes that click and requests the lock; the
  game never sees the click, so it doesn't fire.
- **Overlays**: the download's progress before play. When play can't go on, an overlay says why:
  - the gateway's reason when the WebSocket closes, with a link back;
  - "Connection lost": nothing from the gateway for 20 s in a level, or the gateway closed a
    connection that fell too far behind (1013);
  - "Left the game": the client's frames run on but it has sent nothing for 10 s (the console's
    `disconnect`, a game error, a menu's New Game);
  - "Game stopped": the browser's engine stopped on an error, its console over the message. A
    reload carries on, for an anonymous player too, since the gateway's game is fine;
  - "Game closed": a clean quit from the game's menu. It counts down 5 s and closes the tab (as
    Back does), unless the player stays;
  - "Could not load the game": the first data can't be downloaded;
  - "Opened in another page": another tab took the game over.

  Each of these closes the WebSocket and stops the engine's loop, so the gateway frees the
  player's place even if the tab stays open.

**Renderer choice**: a page's canvas can't change its WebGL context, so each build holds one
renderer and the page switches builds. Choosing the other renderer in the video menu (or
`vid_renderer soft; vid_restart` at the console) saves the settings to the browser, keeps the
choice in localStorage (`client/renderer.js`), and reloads the page as the other build with the
same arguments. The client reconnects to the same game on the gateway (patch 07). A page of the
other build moves to the chosen one as it loads, and each page sets `vid_renderer` to its own
renderer whatever the saved settings say. The browser check offers the software renderer when the
GPU is weak or a software rasterizer, and switches to it when there's no WebGL 2 at all. Both
renderers default to 640x480 (`r_mode 4`). For the software renderer's colored light, type
`sw_colorlight 1` at the console.

**Game data**: the page loads it from the gateway as it plays (`client/q2data.js`). The gateway
serves the game data as `DataBuilder` built it ([Game data packs](#game-data-packs)): compressed
packs and a manifest of which packs each map needs. The client starts once its first map's packs
are in (about 24 MB for base1), then downloads the rest during play in campaign order and mounts
each pack as it arrives. If a level change reaches a map whose packs haven't arrived, the loading
screen waits for them (`client/data_gate.c`, patch 06). The browser keeps every pack in IndexedDB
(not the Cache API, which needs HTTPS or localhost), so a returning browser downloads nothing.
`PRELOAD=/path` packs a folder's `baseq2/` into `index.data` instead, for a page that runs without
the gateway (development only).

**Trying it**: the M1 spike's harness serves the page on localhost and runs the games in the JVM,
no gateway needed (run `mvn install` in `headless-renderer/` first). Each browser tab gets a
single-player game of its own ([Games on the gateway](#games-on-the-gateway)); `--coop` runs one
shared co-op game instead:

```bash
cd spike/browser-client/bridge && mvn -q package
java -cp "target/classes;target/lib/*" com.quake2.spike.SpikeBridge --web ../../../client/build/web
# then open http://127.0.0.1:8099/?+connect&10.0.0.1 (soft.html?+connect&10.0.0.1: software renderer)
```

---

## Ignition SDK (one-time setup)

As in ignition-quake, the module compiles against two Ignition 8.3.1 SDK jars, `ignition-common`
and `gateway-api`, under the Maven coordinates `com.inductiveautomation.ignitionsdk:<name>:8.3.1`.
Inductive Automation's public Maven repository publishes only a POM for those coordinates, so copy
the jars out of an 8.3.1 gateway container once and install them into your local Maven repository.
A machine that has built ignition-quake already has them:

```bash
docker run -d --name ign-sdk inductiveautomation/ignition:8.3.1
mkdir -p sdk
docker cp ign-sdk:/usr/local/bin/ignition/lib/core/common/common.jar sdk/ignition-common.jar
docker cp ign-sdk:/usr/local/bin/ignition/lib/core/gateway/gateway-api-8.3.1.jar sdk/gateway-api.jar
docker rm -f ign-sdk

mvn install:install-file -Dfile=sdk/ignition-common.jar -DgroupId=com.inductiveautomation.ignitionsdk \
    -DartifactId=ignition-common -Dversion=8.3.1 -Dpackaging=jar
mvn install:install-file -Dfile=sdk/gateway-api.jar -DgroupId=com.inductiveautomation.ignitionsdk \
    -DartifactId=gateway-api -Dversion=8.3.1 -Dpackaging=jar
```

On Windows, run these from Git Bash with `MSYS_NO_PATHCONV=1` set, so the container paths aren't
rewritten.

---

## Build and package the module

```bash
scripts/build-engine.sh          # engine/build/quake2.wasm, quake2-GAME.wasm (Git Bash on Windows)
scripts/build-client.sh          # client/build/web/
cd ignition-module
mvn clean package
```

`clean` matters with an IDE open. VS Code's Java extension compiles into the same `target/classes`,
and when it can't resolve `headless-renderer` its classes are broken but newer than the sources. A
plain `mvn package` keeps them, and the module fails at start with "Unresolved compilation
problems". The IDE finds `headless-renderer` in the local Maven repository, so after a version
change, run `mvn install` in `headless-renderer/`, then reload the Java projects (VS Code: **Java:
Reload Projects**).

Maven builds `headless-renderer` and `gateway` into one shaded `gateway/target/gateway.jar` (about 3
MB). It holds the gateway code, the browser client (both builds, from `client/build/web/`), the
engines (`quake2.wasm` and `quake2-GAME.wasm`), Chicory, and ASM relocated to
`com.quake2.shaded.asm`. The relocation matters: Ignition 8.3 has its own, older ASM (9.7.1) on the
gateway classpath, which module code would otherwise pick up, and Chicory's compiler needs 9.9.

Package it:

```powershell
powershell -ExecutionPolicy Bypass -File ignition-module\package-quake2-modl.ps1   # Windows
```
```bash
bash ignition-module/package-quake2-modl.sh                                       # Linux/Mac (needs zip)
```

Output goes to `ignition-module/build/quake2-perspective-vX.Y.Z.BUILD.modl`, plus `-signed.modl`
when a keystore exists. Create one once with `ignition-module/signing/new-signing-cert.ps1` (or
`.sh`). It makes a self-signed RSA code-signing certificate, `quake2-signing.p12` and
`quake2-signing.p7b`, both gitignored. The password comes from `QUAKE2_SIGNING_PASSWORD` or a
prompt. `QUAKE2_SIGNING_KEYSTORE`, `QUAKE2_SIGNING_CHAIN` and `QUAKE2_SIGNING_ALIAS` point at
another certificate.

`-NoSign` / `--no-sign` skips signing. A signed module installs on a gateway with its default
security settings; an unsigned one needs `-Dignition.allowunsignedmodules=true`. `-Target 2027` /
`--target 2027` writes a package for Ignition 2027.x, as in ignition-quake.

`-Target all` / `--target all` writes both packages in one run and asks for the signing password
just once. `-Demo` / `--demo` packages the demo build instead ([The demo build](#the-demo-build)),
and `-All` / `--all` everything: both targets, release and demo. Each jar is checked first
(`scripts/lib/check-jar-demo.py`): a release jar with any of the demo's code fails, as does a demo
jar without it. Each run ends with a short list of the files it wrote.

**In the gateway** (`ignition-module/gateway/`):

| Class | What it does |
|---|---|
| `GatewayHook` | Starts `Quake2Module`; registers `/system/quake2` and the WebSocket `/system/quake2-ws` |
| `Quake2Module` | In the background, once `user-lib/quake2/baseq2/pak0.pak` is there: builds the packs (`DataBuilder`, into `user-lib/quake2/packs/`, only when the original data changed), compiles the engine, and opens `GameServers` (a single-player game per player's session, up to the admin's cap, 8 by default, ended after the admin's idle timeout, 10 minutes by default); keeps the access control (`AccessControl`) and lists the branding logos |
| `AccessControl` | As ignition-quake's: the master password (salted PBKDF2, set with a setup code from the gateway log), the optional play password and its passes, admin sessions, a lockout after 5 failures, and the settings, in `user-lib/quake2-settings.properties` (with the key players' ids are derived with) |
| `Players` | Signed-in players: a name and password give the player's id (PBKDF2 salted with the gateway's key and the name), the name of their folder in `user-lib/quake2-players/`, which holds `player.properties` and the saves; the hourly sweep deletes the saves of players past the admin's Saves kept days; lists a player's saves for the Saves card (each one's map read from its `server.ssv`) and deletes one. Anonymous players' games run in a folder of the game's own (`GameServer`), deleted when the game ends; a player who signs in during one can have its saves copied to their folder when it ends |
| `Quake2Servlet` | The start page and Controls Help page, their images and scripts (`static/`); `auth` (the play password), `player/signin`, `player/signout` and `player/deletesave`, and `admin/*` (setup, login, settings); the branding logos; `start` (a new game, a match, or with `load` a game from a signed-in player's save), `join` (a match; the GET link opens the start page) and `end` for this browser's games (the admin ends any) (a random id in a cookie tells its games from others'); the browser client from the jar (`client/`, each page told the gateway's WebSocket address); the game data, the browser check's probe and the browsers' metrics (`client/data/`); `health` |
| `Quake2WebSocketServlet` | One WebSocket per play page: Quake II packets both ways between the page and its game, for the browser that started it only (Ignition's Jetty 12 WebSockets); closed with the reason when the game ends; a text ping for the page's round trip (one answered every 250 ms at most). Bounded both ways: at most 512 messages (packets and pongs) unsent to a page (Jetty would queue without limit for a page that stops reading; past it the socket closes with 1013 and the page offers a reload); messages of 4 KB at most (Jetty closes with 1009), packets of 1400 bytes or more dropped (Quake II's own limit: the engine stopped reading for the frame at one), and at most 256 packets from a page, 2048 from a game's pages together, waiting for the game's next frame (more are dropped, as on a lossy link). Idle for 3 minutes (the page pings every 2 s), closed |
| `Pages` | The start page (Player bar with Sign In or Sign Out, Single Player, Multiplayer with Name in Matches, the Saves card, Matches, Games, the Sign In and New Player dialog, the Join Match name dialog, the play password prompt and Admin Settings dialog, the branding logos), the Controls Help page and the licenses page, in ignition-quake's layout and style with Quake II's olive accent and emblem; `static/start.js` runs the start page, `static/admin.js` Admin Settings |

**Licenses in the module**: `gateway.jar` carries `LICENSE` and `CREDITS.md` (copied by Maven),
plus the license texts of everything the module includes, in `src/main/resources/licenses/`:
Yamagi Quake II (with the code it bundles), Yamagi's game code for the mission packs and CTF,
Qwasm2, Emscripten with its musl, SDL 2, wasi-libc with its musl, Chicory and ASM. They're served
at `/system/quake2/licenses`. Each text names the version it belongs to. When a pinned version
changes (`get-toolchain.sh`, the poms), replace its text from that release. Yamagi's, Qwasm2's,
Emscripten's and SDL's are in `vendor/` after `get-toolchain.sh`; get wasi-libc's, Chicory's and
ASM's from their repositories at the release tag.

**A test gateway in Docker**, as in ignition-quake (Git Bash or the `.ps1` versions):

```bash
scripts/import-game-data.sh "C:/Program Files (x86)/Steam/steamapps/common/Quake 2"   # into assets/quake2-data/
scripts/setup-ignition-container.sh quake2-test     # Ignition 8.3.1 with the module and the data
scripts/deploy-module.sh quake2-test                # a new build of the module
scripts/deploy-assets.sh quake2-test                # new game data
```

The first start builds the browsers' packs inside the gateway before it opens for games (a few
minutes on a small gateway); later starts find them current. Then open
`http://localhost:18090/system/quake2`.

---

## The demo build

The live-data demo ([Deployment](deployment.md#the-demo)) is a separate build, kept out of the
release jar entirely:

```bash
cd ignition-module
mvn clean package          # the release: gateway/target/gateway.jar
mvn -Pdemo clean package   # the demo: gateway/target-demo/gateway.jar, with src/demo/ on top
powershell -ExecutionPolicy Bypass -File package-quake2-modl.ps1 -Demo   # ...-showcase.modl
python demo/make-project.py   # (from the repository root) the Perspective project, demo/project/Quake2Showcase
```

The Maven profile `demo` adds `gateway/src/demo/java` and `src/demo/resources` and builds into
`target-demo/`, so the two jars never mix. The release finds the demo by class name at start
(`Extension`, `com.quake2.gateway.DemoExtension`) and has none.

| Class | What it does |
|---|---|
| `GameReports` (release) | Takes each game's report 5 times a second while anyone needs it (the game event tags, or the demo): `q2_sv_report`, from `engine/g_headless.c` (the level, each player's state, the monsters near them, the deaths since the last one). Matches' events go to `GameTags` |
| `GameTags` (release) | The `[GameQuake2]` provider: a bounded queue, a flush once a second, the tags only it writes |
| `DemoExtension` | Demo mode and its guard, the co-op demo match, the alarms saved on the plant's tags, the routes under `/system/quake2/demo/` (`play.js`, `state`, `featured`, `mode`) |
| `DemoFeatured` | `Featured/` from the presenter's game, 5 times a second (compass and radar) and once a second (the rest) |
| `DemoDrive` | Every binding from the game to the plant, and the tooltips' words (`DemoPlant/Drivers/`). Change a mapping here and nowhere else. A weapon change (the weapon in hand changing, or empty) is TIC-101's windup; the level's clock going back is a restart, never a death |
| `DemoPlant` | The plant's physics: values easing toward what they're told, the Windup Furnace's heat and cooling, the fans' spin-down, the manual trip, TIC-101's tags and its 2-minute history dataset |
| `DemoLoop` | TIC-101, with the player as the final control element. Each shot's heat (its damage over 32, times 20 %·s: 100 % OUT is 160 damage a second) arrives 0.5 s late at a heater (a first-order lag of 2 s) feeding the zone (8 s), and PV is 60 + 0.6 × the zone's heat in %. The PI is SIMC on the half rule's fit (K 0.6 °C/%, τ 9 s, θ 1.6 s): Kc 4.6 %/°C, Ti 9 s, on a twin of the furnace that fires only while the player can and holds its integral meanwhile. IAE and time in tolerance over 2 minutes, an automatic SP step every 45 s after 2 minutes without a write, AUTO with nobody playing |
| `DemoLink` | `DemoLink/`'s write handlers: the demo-mode check, one command per 2 s, the chat filter |

The engine side is in the release too: `engine/g_headless.c`, compiled against each game's own
headers (`scripts/build-engine.sh`), and a one-line hook in each game's `ClientObituary` and
`Killed` (`engine/patches/05-game-report-hooks.patch`, and `engine/patches/<game>/` for the mission
packs and CTF). `ign_say` (sv_headless.c) puts a chat line in every player's chat area.

`demo/make-project.py` writes the project as Ignition 8.3 file resources: stock Perspective views,
the Man Down toast's gateway tag change script (on `DemoPlant/Line/ManDown`), and a project
stylesheet for the fans' rotors. `spike/demo/walk.sh` runs the demo script in three headless
Chromes and puts each step's two windows side by side; `spike/demo/loop.sh` plays TIC-101's loop
(`loop-walk.js` holds the band) and `loop-summary.py` reads back its state.

---

## Releases

A release's downloads go on a GitHub release of its version tag, never into Git.
`scripts/package-release.ps1` (or `.sh`) gathers them into `release/vX.Y.Z/` (gitignored), using
the version in `module.xml`:

| File | What it is |
|---|---|
| `quake2-perspective-vX.Y.Z.BUILD-signed.modl`, `...-ign2027-signed.modl` | The modules for Ignition 8.3 and 2027.x |
| `ignition-quake2-X.Y.Z-setup.zip` | For gateway admins: `INSTALL.md` (`docs/install.md`, its links pointing at the tag on GitHub), `import-game-data`, `LICENSE`, `CREDITS.md` |
| `ignition-quake2-X.Y.Z-source.zip` | The complete source: the repository at HEAD and, under `upstream/`, the Yamagi trees at the commits `get-toolchain.sh` pins, with `SOURCES.md`. GPL v2 asks for the source to accompany the modules, and GitHub's own archive of the tag lacks the upstream code |
| `SHA256SUMS.txt` | The checksums of the files above |
| `release-notes.md` | The draft notes, not attached: the downloads, the install guide, the modules' certificate and its fingerprint, and a "What's new" to write |

A release, in order:

1. Bump the version: `module.xml` (with the day's build number), `GatewayHook`, the poms.
2. Build, then package and sign both targets (`package-quake2-modl.ps1 -Target all`).
3. Run the version test on every Ignition version with `-Signed`, and update the README's
   compatibility table.
4. Commit, tag (`git tag vX.Y.Z`), and push both (`git push origin main vX.Y.Z`).
5. `scripts\package-release.ps1 -Publish` (`--publish` in bash) creates a draft GitHub release
   with the files. It needs the GitHub CLI (`gh`, signed in with `gh auth login`). Versions below
   1.0.0 are marked pre-releases (`-Prerelease` marks any).
6. On GitHub, review the draft, write "What's new", and press **Publish**.

The script refuses to publish with uncommitted changes, without the tag at HEAD, or with unsigned
modules. Without `-Publish` those are only warnings and unsigned modules stand in, so the files can
be tried at any time. `-Repo OWNER/NAME` names the repository when there's no `origin` remote.
There's no CI: the build needs the signing key and about 3 GB of toolchains.

---

## Browser check

Before the client downloads any game data, `client/check.js` checks the browser and shows the
results in a card styled like ignition-quake's pages. Each check passes, notes (shown, but doesn't
stop the game), warns (the player chooses whether to go on) or fails:

| Check | How | Warns or fails when |
|---|---|---|
| WebGL 2 | A context and the GPU's name | Without WebGL 2, switches to the software renderer; warns on a software rasterizer (SwiftShader, llvmpipe, Microsoft Basic Render) and offers the software renderer. On `soft.html`, a note |
| Graphics speed | 4 blended full-screen layers of 2 texture reads at 1024x768, about the game's own load; the GPU is waited for each frame | Over 12 ms per frame (offers the software renderer). On `soft.html`, a note |
| WebAssembly | The page's own `.wasm`, compiled: every feature it uses | Fails if it doesn't compile |
| Memory | The client's 256 MB starting heap, allocated | Fails if it can't be; warns under 4 GB of device memory (Chrome reports it) |
| Browser storage | IndexedDB, and free space for the game data not yet stored (as the Music & Movies setting has it) | Warns without IndexedDB (a private window) or without room |
| Connection | Round trip to the gateway (5 requests); download speed from the client's own download, or a probe when it came from cache; the wait before play; the music and movies' download | Warns over 150 ms round trip, over 60 s to start, or over 5 minutes for the music and movies the Music & Movies setting leaves in (and names the setting) |
| Client version | The page's build id against the gateway's `build.json` for its renderer | Fails on a stale page (reload) |
| Mouse and keyboard | Pointer lock; keyboard lock (HTTPS or localhost, Chrome or Edge) | Warns without pointer lock; notes without keyboard lock (Esc also leaves fullscreen) |
| Sound | Web Audio | Notes without it |

With no warnings or failures the game starts at once. A player who continues past warnings isn't
asked again in that browser until the results change. The data loader waits for the check, and
the client uses the module the check compiled (Emscripten's `instantiateWasm`), so nothing is
downloaded or compiled twice. The client's download runs alongside the other checks and is timed
with Resource Timing. The results go into the [metrics](#metrics) (`check`: each check's status,
numbers and time). Page hash options for tests: `#check=skip`, `#check=continue` (past warnings).

On the gateway's side there's `build.json` (written by `build-client.sh`, which also stamps the
build id into the page) and `data/probe?bytes=N`, which sends N bytes that don't compress, up to
4 MB, never cached.

---

## Games on the gateway

`GameServers` and `GameServer` (in `headless-renderer`, so the module can use them too) run the
games: one dedicated server engine per game, each on its own thread, with the engine compiled once
for all of them. Each browser page links to its game over its WebSocket. The game's network gives
the server 10.0.0.1:27910 and each player an address of its own (10.0.1.N:27901).

- **The game**: baseq2, or a mission pack (`Options.game`: `xatrix`, `rogue`), run by that game's
  engine. Each engine is compiled once, a mission pack's when its first game starts. The play page
  names the game folder in its address (`&gamedir=xatrix`) so its client starts in it. An address
  without the right one is corrected from `session.json` before anything downloads.
- **Matches**: co-op or deathmatch (`Options.mode`; ThreeWave CTF is deathmatch with the ctf
  engine), up to 16 players (`maxclients`), with frag and time limits or a skill. Anyone allowed to
  play can join (`POST join`, or a `join?match=ID` link, which opens the start page to join). Each
  browser keeps one address for the match's life (`attach` with the browser id), so a reload takes
  its slot back (patch 03). The server's `timeout` is a minute, so a player who leaves frees their
  slot.

  Addresses count up from 10.0.1.2, 8 browsers per slot. Past that, the address of a browser gone
  for 2 minutes (the server has dropped it by then) goes to the next one, and a browser is refused
  only when none is free. A join's name is kept for as many browsers. A match is never paused. It
  ends after the idle timeout with no one in it, unless the admin keeps it running (`persistent`),
  and the host or the admin can end it. The start page's map choices come from `games.properties`
  (each game's maps in campaign order, with their titles from the worldspawn "message"), written by
  `DataBuilder`.
- **Single-player, a game per player**: Yamagi's own single-player rules on a dedicated server
  (`singleplayer 1`, one player slot), at the chosen skill. In the module, the start page starts
  the game (`create`) and the play page names it in its address (`?game=ID`). Only the browser that
  started it may play it, and that browser or the admin can end it. Starting a new game ends that
  browser's other games. The stand-alone harness instead gives each browser tab a game of its own
  (`join`, with a session id kept in `sessionStorage`). Either way the id goes with the page's
  WebSocket and `data/session.json` requests.
- **Coming back**: the player keeps one address for the life of the game. A page reload or a
  renderer switch reconnects to the same slot and keeps the player's body, inventory and place
  (engine patch 03).
- **Paused while away**: the game runs only while its player is in it. The server is paused
  (`paused 1`; Quake II honors it with one player slot) when no page is connected, while the client
  loads, and while it waits for a map's data. After a reconnect, the player counts as back once the
  server has seen it connect again and enter the game.
- **Limits**: a cap on games at once (8 by default). A game with no page connected ends after a
  while (600 s by default). The server's own `timeout` is a minute longer, so it never drops a
  player first.
- **The game's folder**: the engine's home (Yamagi's home dir, `/user`). It holds the level states
  of its unit (`save/current`, which lets a player return to a level as they left it) and its
  saves. In the module it's the signed-in player's folder (`user-lib/quake2-players/ID/`,
  `Players`), which is kept, or for an anonymous player the game's own, deleted with the game. A
  new game ends any other game of the same browser or player, as two games would share
  `save/current`. In the harness it's a folder of the game's own, removed when the game ends (and
  any left by a stopped run, at the next start).
- **Saves**: the browser client has no server, so client patch 09 turns `save` and `load` (which
  the menus and F6/F9 also issue) into forwarders to the gateway's server, and lets the Save menu
  open while connected. Engine patch 04 hands the server each client command that neither it nor
  the game knows. `HL_ClientCommand` (`engine/sv_headless.c`) takes `save` and `load` in a
  single-player game and checks the name: letters, digits and `_` only, since Yamagi's own check
  doesn't stop a bad one. A save goes only to the menu's slots, `save0` to `save15` or `quick`, so
  a player's saves stay a bounded set. The commands run on the next frame from the command buffer,
  since a load restarts the server, which mustn't happen while the client's packet is being read.
  A save's messages go to the player. Patch 04 also turns on the autosave at each level change
  (`save0`), which Yamagi skips on dedicated servers.

  The menus read each save's name from `save/NAME/server.ssv` in the client's own files. So the
  page fetches `saves.json?session=ID` (the game's saves, for its own browser only) and writes
  those 32-byte names into `/GAME/save/` after each save or load and on entering each map
  (`client/play.js`).

The harness prints each game's map, pause state, CPU, memory and traffic every few seconds, and
`/metrics` gives the same as JSON (`games`). Options: `--coop`, `--max-games N`, `--idle SECONDS`,
`--map NAME`, `--game NAME` (a mission pack, its first map by default; open the page with
`?+set&game&NAME&+connect&10.0.0.1`).

---

## Game data packs

The gateway doesn't serve the original paks. `DataBuilder` (in `headless-renderer`) repacks them
once into compressed `.pk3` packs, zip files that Yamagi Quake II reads natively. The gateway's
server engine and the browser client read the same files, so only one copy is kept:

```bash
cd headless-renderer
java -cp "target/classes;target/lib/*" com.quake2.headless.DataBuilder --basedir /path/to/quake2-data --out target/game-data
```

1. **What each map needs** (`DataAnalyzer`): the engine itself loads its menu once and each map
   once (in parallel), logging every file it opens (`fs_debug 1`). The game's own code decides
   what a map precaches, so this works for mission packs and mods with no hand-written lists. The
   engine's silent audio device lets the sound system load sounds, so they're logged too.
2. **Campaign order**: the maps' level exits (`target_changelevel` entities), followed from base1.
3. **Packs**: `pak0.pk3` is the core: start-up, the menus, and every file 5 or more maps use. Then
   comes one pack per map in campaign order, holding the files that map needs that no earlier pack
   holds. A last pack holds every file no map opened, so nothing of the original data is lost.
   `manifest.json` lists the packs and each map's packs.
4. **Fingerprint**: `fingerprint.txt` records the original paks' names, sizes and dates, for every
   game. A later run rebuilds only when they change (`--force` rebuilds anyway).

With the 3.20 data that's 49 packs, 101.5 MB, built in about 30 s (16 threads). Starting on base1
needs the core and base1's pack, 24 MB. A map later in the campaign needs more of the earlier packs
(city3 46 MB, boss2 60 MB), which have usually arrived by then.

**Mission packs and CTF.** Every game whose folder holds a pak (and whose engine is built) is built
along with baseq2, in one go. So one manifest lists every game's files, and a browser that plays
one game never drops another's. Each game is analyzed by its own engine and packed into its own
folder (`xatrix/pak0.pk3` ...), starting from its first map (xswamp, rmine1; CTF's maps by name).

A mission pack's packs also carry copies of the baseq2 files its maps open, except those in
baseq2's core. Without them, The Reckoning's first map needed 26 of baseq2's per-map packs
(76.5 MB); with them, 3 packs (29.5 MB). The manifest's top level is baseq2's. Each other game's
start map, maps, music, cinematics and order are under `games`, and each file names its game. The
browser picks its game's part (from `session.json`) and needs only baseq2's core pack. A mission
pack's maps' packs are mounted under it, and patch 05 puts a baseq2 pack that arrives later below
the mission pack's own.

All four games make 117 packs, 520.5 MB with the music and cinematics. The analysis gives a map
180 s to get into the game, as some of The Reckoning's bigger maps take over a minute on 16
threads. To look into one map, run `DataAnalyzer --basedir PATH --game xatrix --maps xdm1 --echo`;
it prints the engine's console, without the file log.

---

## Music and cinematics

Neither is in the paks. Yamagi plays music from loose `music/trackNN.ogg` files and cinematics from
loose `video/*.cin` files. `import-game-data` copies both: the 2023 re-release's tracks
(`rerelease/baseq2/music/`, or `baseq2/music/`, or GOG's `music/TrackNN.ogg`) and `baseq2/video/`.

- **The gateway serves only what the maps use**, as they are (already compressed): each map's
  music track (its `worldspawn`'s "sounds" key: tracks 2–11, 44.8 MB of the re-release's 230 MB)
  and the cinematics its level exits play (`eou1_` to `eou8_` and `end`, 74 MB). `DataBuilder`
  copies them next to the packs, lists them in the manifest (`music`, `cinematics`, files with the
  roles `music` and `cinematic`), and counts them in the fingerprint.
- **The browser** writes them as loose files (`/baseq2/music/`, `/baseq2/video/`), not mounted,
  fetched after each map's packs in campaign order (the first map's track first), and keeps them
  with the packs. Play never waits for them.
- **What the browser downloads** is set by the start page's Music & Movies setting (`q2.extras` in
  local storage: `all`, `music`, the default, or `none`; the page shows the sizes from the built
  folders). `client/q2data.js` doesn't download what it leaves out, but still installs copies the
  browser already stores. The browser check leaves them out of its storage and time estimates, and
  warns when the music and movies still to download would take over 5 minutes (`EXTRAS_WARN_S`).
- **Music that arrives late**: the engine looks for its tracks only at start-up, and recognizes the
  re-release's layout by track 8. Patch 08 turns music on in the browser and recognizes the layout
  from any track. The page tells the engine when a track arrives (`q2_music_arrived` in
  `client/data_gate.c`); the engine looks again and starts the track if it's the current map's. On
  entering a map, the client also starts the map's track if none is playing (one that arrived while
  the map loaded, after the engine looked for it).
- **Cinematics** play when the server reaches one (a unit's exit sequence: "eou1_.cin+*bunk1"); a
  movie not yet downloaded is skipped by the client, as a missing file always is.

**Mission packs.** Their music is in the re-release's tracks too: Ground Zero's CD tracks are
tracks 12 to 21, and The Reckoning's are a mix of both games'. `DataBuilder` maps each map's CD
track as Yamagi's `ogg.c` does (`mappedTrack`), and the music is shared in `baseq2/music/`, where
Yamagi looks for every game's. When a track arrives, the page tells the client whether it is the
current map's (it knows which file each map plays), so a mission pack's mapped tracks start too.
Their cinematics are their own (`xatrix/video/`, `rogue/video/`). The exits' movies are served like
the base game's; the intros (`xin.cin`, `rintro.cin`) aren't.

---

## Metrics

Loading and play are measured on both sides, so delivery can be tuned from numbers.

**Browser** (`client/q2data.js`, `Module.q2dataStats`) records:

- for each pack: its size, whether it came from the network or the browser's store, the time to
  the first byte, the duration and the speed;
- the seconds from opening the page to the first frame;
- each map entered, with its load time (from leaving the last map to drawing this one) and any wait
  for its data;
- the frame rate, sampled each second while a map is shown (average, 5th percentile second, lowest,
  highest);
- the heap in use on entering each map (`heapMB`, from the client's `q2_heap_used`), where a leak
  would show.

The client tells the page when it enters and leaves a map, and how many frames it has drawn
(`client/data_gate.c`). The page posts the whole set to the gateway's `data/metrics` at the first
frame, when all packs are in, and once at the end: when the game quits from its menu, or else when
the page closes.

**Stalls** (`client/q2diag.js`): Emscripten's main loop hooks (`MainLoop.preMainLoop` and
`postMainLoop`, reached from a `--pre-js`) time each frame with two clock reads. A gap of 250 ms
or more between frames, while a map is shown and the page is visible, is a stall; the count, worst
and total go into the report. With the Player bar's Diagnostics on (`q2.diag`), each stall is
posted at once in detail (`"event":"stall"`): the engine's frame against the time outside it,
packs mounted, the wasm memory's growth, a video restart, packets in, the round trip, the engine's
last console line, and in Chrome and Edge the Long Animation Frames over it with their scripts. F8
posts a mark (`"event":"mark"`). The page tells the gateway Diagnostics is on (`diag:on` on the
WebSocket).

**Gateway** (`DataMetrics` in `headless-renderer`, so the module can use it too): for each pack,
the requests, bytes served, the time spent reading it from disk and the time spent sending it
(mostly the network and the browser's pace), and the downloads running at once; plus the browsers'
reports as sent. `json()` gives a snapshot for the dashboard or a health endpoint. Each pack served
and each report is also appended to a JSON lines log.

In the module, `/system/quake2/health` gives the snapshot with the games, but without the
browsers' reports, which hold their addresses. It adds the gateway's CPU (`processCpuPercent`),
heap and garbage collections (`gcCount`, `gcMs`), and for each game:

- the longest gap in its loop since the last sample (`maxGapMs`);
- the gaps over a server frame so far (`stalls`);
- the last five, with their time, the engine's part, the garbage collection meanwhile and whether
  the map changed (`recentStalls`);
- whether a page with Diagnostics on is linked (`diagnostics`). If so, each stall is also written
  to the gateway log, at most 20 a minute.

The metrics log is `user-lib/quake2/metrics/metrics.jsonl`, kept to two files of 16 MB.

In the spike's harness, `GET /metrics` gives the snapshot with each game's CPU, memory, map and
traffic and the browsers' latest reports, and the log is `target/metrics/metrics.jsonl`
(`--metrics-log` moves it). `--at SECONDS CMD` runs a server command that long after the first
browser connects, for example `--at 15 "gamemap city3"` for a level change during the download.

`tools/ChromeCheck.java` drives headless Chrome against it, with Chrome's network throttling, and
prints both sides. It presses the browser check's button if the card waits:

```bash
java spike/browser-client/tools/ChromeCheck.java "C:/Program Files/Google/Chrome/Application/chrome.exe" \
  "http://localhost:8099/?+connect&10.0.0.1" out 45 out/profile 20 [command]
#                          seconds, profile dir (reuse it for a return visit), Mbit/s (0: none)
```

The last argument is a console command run at the end (for example
`"vid_renderer soft; vid_restart"`), or `combat`: a scripted fight for measuring traffic and load
(god mode, eight tough monsters spawned one at a time around the player, 20 s of blaster fire while
turning). It works in single player, or in co-op with `-- +set cheats 1` on the harness.

Environment variables:

- `Q2_CDP_PORT`: the DevTools port, so several can run at once.
- `Q2_CHROME_GPU=1`: draw with the machine's GPU instead of SwiftShader.
- `Q2_PRE`: a console command before the walk (a save, which needs the player alive).
- `Q2_JS`: JavaScript on the start page before the click (a Player bar setting; the page is
  reloaded after it).
- `Q2_JS_CLICK`: JavaScript just before the click (a choice on the page, such as Name in Matches).
- `Q2_JS_PLAY`: JavaScript in play before the command (a forced freeze, a key). Its value, or a
  promise's, is printed.
- `Q2_EVAL`: an expression whose value is printed at the end.
- `Q2_WINDOW=W,H`: the window size.
- `Q2_GESTURE=1`: click as a person would (the start page then opens the game in a tab of its own).

`FirefoxCheck.java` drives headless Firefox the same way (WebDriver BiDi), with `Q2_CLICK`,
`Q2_JS_CLICK` and `Q2_EVAL`.

---

## Screenshots

`spike/browser-client/tools/Showcase.java` makes the README's screenshots. It drives headless
Chrome on the machine's GPU (JDK only) through a script of steps against a gateway:

```bash
java spike/browser-client/tools/Showcase.java "C:/Program Files/Google/Chrome/Application/chrome.exe"   scenes.txt out [profile dir]      # reuse the profile: the game data stays in it
```

A script is one step a line: `size W H` (the window, before `page`), `page URL`, `start GAME MAP
[SKILL]` (a single-player game on the gateway, as **[Start Game]**), `join MATCH [NAME]`,
`waitload`, `cmd TEXT` (console text), `at X Y Z YAW PITCH` (teleport there and turn the view),
`look YAW PITCH`, `ahead CLASS DIST [SIDE] [UP]` (`spawnentity` ahead of the view, facing it),
`hold KEY MS`, `down`/`up KEY`, `turn DEG MS`, `sleep MS`, `shot FILE [page]` (the canvas, or the
whole page), `rec start`/`rec stop FILE`, `js EXPRESSION`, and `mark` then `count LABEL REGEX`
(the console lines matching since the mark, with the WebSocket's round trip). The class comment has
the details. Tips from making the 1.0.0 stills:

- `size 1920 1115` and `shot FILE page` give the play bar (35 px) over a 1920x1080 game, as a
  player sees it, without the browser's window.
- Use a fresh browser profile and leave gamma, intensity and the screen tint alone. Brightened
  shots look unlike the game in a real browser.
- Good camera spots: each map's `info_player_intermission` (the designers' scenic view) and
  `info_player_start`, from the BSPs' entity lumps.
- For a fight: `god; notarget`, give the weapons, spawn the monsters one at a time ahead of the
  view (`ahead`), then turn `notarget` off so they fight.
- God mode still flashes the screen white at every hit (armor's color), so about half the frames
  come out washed out. Take plenty.
- Before turning the view up or down, run `lookspring 0; cl_centertime 0; force_centerview`.
  `lookspring` levels the view when a look key is let go, and `centerview` eases back over
  `cl_centertime`, undoing the turn. A key typed at the console (`+left`) counts as held from 0.1 s
  before.

The tool can also record the canvas and the page's sound (WebM, VP9 and Opus; Chrome's MP4 recorder
hung headless on the GPU). Scripted play encoded twice at a low bitrate looks poor, though, so a
gameplay clip is best recorded from real play in a real browser (OBS, or Windows' Game Bar:
Win+Alt+R), as MP4 for the README.

---

## Network latency

`spike/browser-client/tools/LagProxy.java` stands in for an internet link. It's a TCP proxy in
front of the test gateway that holds every chunk of data, each way, for half a round trip, with
jitter. Now and then it holds one for a stall, as TCP's resend of a lost packet would, and later
chunks wait behind it. The page, its downloads and its WebSocket all go through it:

```bash
java spike/browser-client/tools/LagProxy.java 18103 127.0.0.1:18090 200            # +200 ms
java spike/browser-client/tools/LagProxy.java 18106 127.0.0.1:18090 100 40 2 250   # lossy Wi-Fi
#                                             port  gateway          round trip, jitter ms,
#                                                                    % of chunks stalled, stall ms
```

Then open the gateway at the proxy's port (`http://localhost:18103/system/quake2`), or script a run
with [Showcase](#screenshots): `start baseq2 base1` (or `join MATCH`), `waitload`,
`cmd cl_showmiss 1; showclamp 1`, `mark`, the same 30 s of play (walk, strafe, turn, jump, fire),
then `count misses prediction miss` and `count clamps clamp`. For a match, one player joins
directly and one through the proxy, at once (`Q2_CDP_PORT` apart).

A prediction miss is the client correcting the player's own predicted movement. A clamp is the
client running out of server frames to draw between (late or bunched packets); a direct link
usually shows 40 to 50 in 30 s. The results are in
[Resource Requirements](deployment.md#resource-requirements).

---

## Benchmark

`Quake2Benchmark` plays a demo from the game's own paks as a `timedemo` (`demo1.dm2`, 689 frames
on base2) in one or more engines, one thread each, and reports milliseconds per frame. The first
pass warms up the JIT; later passes are the steady state. Run it from `headless-renderer/` after
building:

```bash
java -cp "target/classes;target/lib/*" com.quake2.headless.Quake2Benchmark --basedir "/path/to/Quake 2"   # Windows
java -cp "target/classes:target/lib/*" com.quake2.headless.Quake2Benchmark --basedir "/path/to/Quake 2"   # Linux/Mac

... --size 1024x768                       # another resolution
... --instances 8                         # 8 engines in parallel
... --png 50,300,450 --tag mytest         # frames to save as PNG, and a tag for their names
... -- +set sw_colorlight 1               # engine options after --
```

Sample frames are written as PNG to `target/frames/`. Each engine gets a temporary writable
folder (Yamagi's home dir), so the game folder is only read.

Results (2026-11-28, a 24-core, 32-thread x86-64 laptop CPU; steady state, the last warmed-up
pass):

| Runtime | Renderer setting | Size | Engines in parallel | Mean ms/frame | fps per engine | p95 ms |
|---|---|---|---|---|---|---|
| Java 17.0.16 (Ignition 8.3.1 JRE, Linux, Docker) | `sw_colorlight 0` (classic) | 640x480 | 1 | 10.8 | 92 | 18.5 |
| Java 17.0.16 (Ignition 8.3.1 JRE, Linux, Docker) | `sw_colorlight 0` (classic) | 640x480 | 8 | 13.1–13.3 | 75–77 | 21.9–22.9 |
| Java 17.0.16 (Ignition 8.3.1 JRE, Linux, Docker) | `sw_colorlight 0` (classic) | 320x240 | 1 | 6.1 | 163 | 11.0 |
| Java 17.0.16 (Ignition 8.3.1 JRE, Linux, Docker) | `sw_colorlight 0` (classic) | 800x600 | 1 | 15.2 | 66 | 23.8 |
| Java 17.0.16 (Ignition 8.3.1 JRE, Linux, Docker) | `sw_colorlight 0` (classic) | 1024x768 | 1 | 20.1 | 50 | 28.3 |
| Java 17.0.16 (Ignition 8.3.1 JRE, Linux, Docker) | `sw_colorlight 0` (classic) | 1280x960 | 1 | 28.3 | 35 | 38.2 |
| Java 25.0.2 (Windows 11) | `sw_colorlight 0` (classic) | 640x480 | 1 | 11.3 | 88 | 20.0 |
| Java 25.0.2 (Windows 11) | `sw_colorlight 0` (classic) | 640x480 | 8 | 13.7–14.3 | 70–73 | 23.6–24.9 |
| Java 25.0.2 (Windows 11) | `sw_colorlight 1` (colored light) | 640x480 | 1 | 14.0 | 71 | 27.5 |

- **Memory**: 48 MB of WebAssembly memory per engine at 640x480 (45 MB at 320x240, 61 MB at
  1280x960).
- **Size**: render time grows a little slower than the pixel count. 60 fps holds up to 800x600;
  1280x960 just reaches 35 fps.
- **Start-up**: compiling the module takes 1.0–1.5 s, once per JVM. Each new engine takes about
  0.4–0.45 s (0.9–1.2 s with 8 starting together), including loading the paks. With the game data
  on a Docker Desktop bind mount from a Windows drive, an engine takes about 9 s to start. That's
  the mount's slow file reads, not the engine, so copy the data into the container to measure.

### Java 17 check in Docker

Ignition 8.3 runs on its own Java 17. To benchmark on that runtime, run the benchmark with the JRE
inside the Ignition image after the Maven build (Git Bash on Windows needs `MSYS_NO_PATHCONV=1`):

```bash
docker run --rm --entrypoint sh \
  -v "$PWD/target:/bench:ro" -v "/path/to/Quake 2:/quake2data:ro" -w /bench \
  inductiveautomation/ignition:8.3.1 -c 'mkdir -p /tmp/q2 && cp -r /quake2data/baseq2 /tmp/q2/ &&
    /usr/local/bin/ignition/lib/runtime/jre-nix/bin/java -Xmx3g -cp "classes:lib/*" \
    com.quake2.headless.Quake2Benchmark --basedir /tmp/q2 --png ""'
```

The data is copied into the container first because reading it through a bind mount from a
Windows drive is slow (see Start-up above).

---

## Engine patches

`engine/patches/` holds the only changes made to Yamagi's source. They're applied to a copy during
the build, and `vendor/` stays unmodified.

| Patch | Why |
|---|---|
| `01-headless-mainloop.patch` | `Qcommon_Init` runs the main loop and never returns. In a headless build (`-DHEADLESS`) it returns, and `Qcommon_HeadlessFrame` runs one pass of the loop per host call |
| `02-getplayerspeed-prototype.patch` | `cl_screen.c` declares `GetPlayerSpeed` as returning `float`; `pmove.c` defines it as `void`. Native builds don't notice; in WebAssembly the linker replaces the call with a trap, which would end the engine when the speedometer (`cl_showspeed`) is on. The declaration is corrected |
| `03-reconnect-same-address.patch` | Yamagi rejects a reconnect from an address that already has a player slot. id's original rule is back: after 3 s it takes the slot over, keeping the player's body, inventory and place. Safe here, as the gateway gives each player's session its own address; a reconnect is that player's page reloading |
| `04-single-player-saves.patch` | The browser client's `save` and `load`, forwarded to the server, are offered to `HL_ClientCommand` (`sv_headless.c`) before the game sees them; and the autosave at each level change (`save0`) also on the gateway's single-player servers, which are dedicated ([Games on the gateway](#games-on-the-gateway)) |

The engine is also linked with `--wrap=fopen` and `--wrap=stat` (see [Platform layer](#platform-layer)).

---

## Platform layer

`engine/` replaces Yamagi's SDL and Unix backends:

| File | In place of | What it does |
|---|---|---|
| `sys_headless.c` | `backends/unix/main.c`, `system.c`, `generic/misc.c` | Files (with a host directory listing, `q2_fs`, where WASI's fails), clock, errors, the linked-in renderer and game (named by the build's `hl_game.c`), and the `q2_*` host interface |
| `vid_headless.c` | `client/vid/glimp_sdl3.c` | The `GLimp_*` backend: a "window" of the host's size |
| `in_headless.c` | `client/input/sdl3.c` | Keys and mouse from the host; mouse applied as `sdl3.c` does |
| `net_headless.c` | `backends/unix/network.c` | Loopback inside the engine; every other packet goes to and from the host (`q2_net` imports), which carries it over the player's WebSocket |
| `hunk_headless.c` | `backends/unix/shared/hunk.c` | Hunks malloc'd at their maximum and shrunk in place, as WebAssembly can't reserve address space. The browser client is built with it too: Yamagi's `hunk.c` there (patch 01) never freed a hunk, so each map change and video restart kept the old models' memory (15 MB per restart in base1) |
| `sdl_headless.c`, `shim/SDL3/SDL.h` | SDL 3 | The part of SDL the software renderer and the SDL sound backend use: the frame is a buffer the host reads; the audio device is silent (it opens, so sounds load, but nothing plays it) |
| `sv_headless.c` | | The server's current map and its player slot's state for the host interface (`q2_sv_map`, `q2_sv_client_state`), and the browser client's save and load (`HL_ClientCommand`, engine patch 04; its loads counted for the full loadout, `q2_sv_loads`), and `hl_player` (a game command as the single player typed it: the gateway's full loadout, "give health", "give weapons", "give ammo" and "give armor"), and on a dedicated server `menu_loadgame` (the game's single-player respawn asks for the Load Game menu on the server's own command buffer; it is sent on to the player's client as `svc_stufftext`) |

**Files on Windows hosts** — Chicory's WASI `stat`, `fstat` and `fd_readdir` read Unix file
attributes, which Windows doesn't have, and fail with ENOTSUP. Yamagi's `Q_fopen` stats a file
before opening it, so nothing would load. `__wrap_stat` falls back to opening the path (with
`O_DIRECTORY` to tell directories from files) and seeking to the end for the size. Directory
listing fails there too, so `HL_OpenDir` and `HL_ReadDir` (used for saves, clearing a unit's levels
and the any-case name match) fall back to a host import, `q2_fs.list` (`Quake2Engine`). It lists
the directory through the two mounts and refuses any path outside them. Linux hosts list through
WASI. `__wrap_fopen` retries a failed read with the name matched in any case, as in ignition-quake.

**Working directory** — kept by `sys_headless.c` rather than WASI. The server changes to
`save/current` to write and read a level's state, and the game opens its `.sav` files there by
bare name, so `__wrap_fopen` resolves relative names against it.

---

## Client patches

`client/patches/` holds the browser client's changes to Yamagi's source, applied after the
engine's `02-getplayerspeed-prototype.patch`.

| Patch | Why |
|---|---|
| `01-emscripten-main-loop-and-files.patch` | Qwasm2's port: the main loop runs from the browser's animation frames (`emscripten_set_main_loop`); start-up waits for the browser's saved files (IndexedDB) to be restored; errors and quit end softly; the home dir is the IndexedDB mount; the game "library" is found by name |
| `02-emscripten-video-and-input.patch` | Qwasm2's port: GLES3 as the default renderer; renderer switches limited to what a page's WebGL context allows (its version can't change, so some switches ask for a reload); fullscreen and vsync left to the browser; the page told of resizes; screenshots off; browser-specific input and menu entries |
| `03-emscripten-sound-and-downloads.patch` | Qwasm2's port: OGG music off by default (`ogg_enable 0`; music comes in M3); OpenAL and curl code compiled out cleanly |
| `04-websocket-net.patch` | Packets to anything but loopback go to `client/net_websocket.c`, over the WebSocket that `client/q2ws.js` opens to the gateway; no sockets are opened |
| `05-mount-pack-at-runtime.patch` | `FS_AddPackFile`: mounts a pack from any path while the game runs (the packs that arrive after start-up); those mounts are reported to developers only, so nothing appears on screen during play. Playing a mission pack, a baseq2 pack goes below the mission pack's paths, so its own files still win |
| `06-wait-for-map-data.patch` | Before the client loads a map, it waits until that map's packs are in (`client/data_gate.c`), with the loading screen up; each client frame also tells the page when the client enters or leaves a map ([Metrics](#metrics)) |
| `07-renderer-per-build.patch` | The video menu offers GLES3 and software, the two builds; choosing the other build's renderer starts the switch (`client/static_modules.c`). The software renderer defaults to 640x480 like GLES3, as both share `r_mode` |
| `08-music-as-it-arrives.patch` | Music on by default in the browser (Qwasm2 had turned it off), and the re-release's track layout recognized from any track, as the page delivers them one at a time ([Music and cinematics](#music-and-cinematics)) |
| `09-saves-on-the-gateway.patch` | `save` and `load` go to the gateway's server (`HL_ForwardSaveLoad` in `client/page.c`), as the browser has no server of its own; the Save menu opens while connected ([Games on the gateway](#games-on-the-gateway)) |

Patches 01–03 are Qwasm2's changes to Yamagi 8.60 (`__EMSCRIPTEN__` blocks), moved to 8.70 with a
three-way merge. Only `backends/unix/system.c` needed resolving by hand (`Sys_GetHomeDir` changed
between the versions). Qwasm2's warning-only changes (unused variables in the game code) and its
dimming of screen flashes (`cl_entities.c`) are left out. Qwasm2 found the same `GetPlayerSpeed`
mismatch as the engine's patch 02.
