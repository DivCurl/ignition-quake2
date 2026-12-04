# Architecture

[← Back to the README](../README.md)

How the game is split between the gateway and the browser, what it's built from, why it's built
that way, how fast it is, and where everything lives in the repository.

- [Architecture Overview](#architecture-overview)
- [Technology Stack](#technology-stack)
- [Key Design Decisions](#key-design-decisions)
- [Performance](#performance)
- [Repository Structure](#repository-structure)

---

## Architecture Overview

```mermaid
flowchart LR
    subgraph Browser["Browser: one for each player"]
        direction TB
        Start["Start page<br/>/system/quake2"]
        Scripts["Play page scripts<br/>check.js, q2data.js, q2diag.js, q2pace.js"]
        Client["Quake II client<br/>Yamagi + Qwasm2, by Emscripten<br/>WebGL 2, or the software renderer"]
        Store[("IndexedDB<br/>the game data")]
        Scripts --> Store
        Store --> Client
    end

    subgraph Gateway["Ignition gateway: the Quake II module"]
        direction LR
        subgraph Web["Web side"]
            direction TB
            Servlet["Quake2Servlet, Pages<br/>AccessControl, Players"]
            Socket["Quake2WebSocketServlet"]
            Data[("Data packs<br/>DataBuilder")]
            Servlet --- Data
        end
        subgraph Games["Games"]
            direction TB
            Servers["GameServers<br/>cap, idle timeout"]
            Game["GameServer, one for each game<br/>Quake2Engine on Chicory<br/>quake2.wasm, or quake2-GAME.wasm"]
            Saves[("Saves<br/>a player's, or a game's own")]
            Servers --> Game --- Saves
        end
        Servlet --> Servers
        Socket <==> Game
    end

    Start -- "start, join, end<br/>sign in, admin" --> Servlet
    Scripts -- "client and packs" --> Servlet
    Client <== "WebSocket<br/>Quake II's own packets" ==> Socket
```

| Part | Where | What it does |
|---|---|---|
| Start page | `GET /system/quake2` (`Pages`, `static/start.js`) | The Player bar, Single Player, Saves, Multiplayer, Matches, the games on the gateway |
| Play page | `GET /system/quake2/client/index.html` (`soft.html`: the software renderer build) | Quake II's browser client, under one bar ([Back], [End Game], [Quick Save]...) |
| `check.js` | play page | The browser check, before anything downloads |
| `q2data.js` | play page | The game data: packs from `client/data/`, kept in IndexedDB |
| `q2diag.js` | play page | Stalls, and the Player bar's Diagnostics (F8 marks) |
| `q2pace.js` | play page | The frame rate cap (every Nth display refresh); a hidden page's loop |
| `q2ws.js` + `net_websocket.c` | client | The client's network: Quake II packets over the WebSocket |
| `data_gate.c` | client | The loading screen waits for a map's packs; music as it arrives |
| `page.c` | client | Console commands, config saving, save and load sent to the server |
| WebSocket | `/system/quake2-ws?session=ID` | Binary messages: Quake II's own packets, both ways |
| Requests | `POST /system/quake2/start`, `join`, `end`; `player/signin`, `signout`, `deletesave`; `admin/*`, `auth` | Start a game or host a match, join one, end one; sign in or out, delete a save (`Players`); the master password, Admin Settings, the play password (`AccessControl`) |
| `GatewayHook` | gateway | Registers the servlets, starts `Quake2Module` |
| `Quake2Module` | gateway | Builds the data packs (`DataBuilder`), compiles the engine, opens `GameServers` |
| `Quake2Servlet`, `Pages` | gateway | Pages, the browser client and its data, health JSON |
| `Quake2WebSocketServlet` | gateway | One socket per play page, linked to its game |
| `Players` | gateway | Signed-in players' folders, the Saves card's list, the hourly saves sweep |
| `History`, `UsageSource` | gateway | The Metrics page's history: a reading every 10 seconds (pages linked to games, the games' CPU and stalls, the play pages' frame rates), a row a minute, rolled up into quarter hours and days |
| `ConnectionLog`, `MetricsRoutes` | gateway | The admin's connection log (a file a day), and the Metrics and Connections pages (`static/metrics.js`, `static/connections.js`) |
| `GameServers` | gateway | The games: cap, idle timeout, an engine per game folder compiled once |
| `GameServer` | gateway | One dedicated server engine on its own thread; its players' links |
| `Quake2Engine` | gateway | One Chicory instance of `quake2.wasm` (`quake2-GAME.wasm` for a mission pack), with WASI |
| `quake2.wasm` | gateway | Yamagi Quake II 8.70 compiled to WebAssembly: Yamagi's server, game code (baseq2, or xatrix, rogue, ctf), client and software renderer, with this port's platform layer: |
| `sys_headless.c` | engine | Files, clock, errors, the `q2_*` host interface, directory listing |
| `sv_headless.c` | engine | The server's state for the host; the browser client's save and load |
| `net_headless.c` | engine | Loopback, and every other packet through the host (`q2_net` imports) |
| `vid_`, `in_`, `hunk_`, `sdl_headless.c` | engine | A host-sized "window", input, hunks, the SDL stand-in |

**Starting a game.** What happens between **[New Game]** and the first frame:

```mermaid
sequenceDiagram
    autonumber
    participant S as Start page
    participant P as Play page
    participant G as Gateway
    participant E as Game server (engine)
    S->>G: POST start: the game, level and skill
    G->>E: a new engine on its own thread
    G-->>S: the game's id
    S->>P: open the play page for that game
    P->>G: GET the client, then the level's data packs
    Note over P: the packs are kept in IndexedDB, so later visits skip the download
    P->>G: WebSocket (session = the game's id)
    G->>E: a player slot, with a private address
    loop every frame
        P->>E: Quake II packets: the player's moves
        E->>P: Quake II packets: the world
    end
    Note over P,E: save and load run on the server, and the saves stay on the gateway
```

**The split.** Quake II was designed as a client and a server talking over UDP. Here the server
runs on the gateway and the client runs in the browser. The browser's WebSocket carries Quake II's
own packets, unchanged, so the gateway sends a player one or two kilobytes a second, not video. The
gateway gives each game a private network: the server is 10.0.0.1:27910 and each player has an
address of their own (10.0.1.N:27901), so the server sees ordinary Quake II clients.

**The game data.** The browser needs the game's files to draw anything, and the gateway serves
them. At its first start the module repacks the original paks into compressed packs
(`DataBuilder`): a core pack, then a pack per map in campaign order, from what the engine itself
opens for each map (`DataAnalyzer`). The browser downloads the first map's packs (about 25 MB),
starts, and fetches the rest during play, keeping everything in IndexedDB. The loading screen waits
for a map whose packs haven't arrived (`data_gate.c`). The server engine reads the same packs.

**Games and matches.** A single-player game is one dedicated server with one player slot, paused
while its player is away. A page reload reconnects to the same slot (engine patch 03). A match is
a dedicated server with up to 16 slots. Every player's browser client joins it over its own
WebSocket, and each browser keeps its address for the match's life.

Saves belong to the server. The client forwards `save` and `load` (client patch 09), and the server
writes them to the game's folder on the gateway: the signed-in player's, or an anonymous game's own
(engine patch 04). The page writes the saves' names where the client's menus look.

**Metrics and connections.** For the admin's two pages. `History` keeps usage over time in
`user-lib/quake2/metrics/history/`: counts only, read every 10 seconds from what the module already
knows (`UsageSource`: the pages linked to each game, its map, CPU and stall counter), plus each play
page's frames per second, sent over its WebSocket while it shows a level. Peaks stay peaks and the
frame rate histograms are merged as minutes roll up into quarter hours and days, so a year's median
is a real median. `ConnectionLog` writes a line when a page's WebSocket opens and another when it
closes (or when a start page visit goes quiet), a file a day, with running totals and limits per
day and per address. It shares nothing with the history. The pages draw their charts as plain SVG,
no library.

**Host interface.** The Java side (`Quake2Engine`) drives the engine through exports from
`engine/`. The main ones:

| Export | Purpose |
|---|---|
| `q2_init(width, height)` | `Qcommon_Init` with the WASI arguments as the command line (patch 01 makes it return) |
| `q2_frame()` | One pass of the main loop with real elapsed time |
| `q2_sv_map()`, `q2_sv_client_state()` | The server's map; its first player slot's state (single-player pauses on it) |
| `q2_sv_loads()` | The player's loads so far, and whether the last was the autosave (the full loadout comes again for that one) |
| `q2_cl_state()` | The local client's state (the data analyzer and the load test's headless clients) |
| `q2_cmd(text)` | Console text (`Cbuf_AddText`) |
| `q2_key`, `q2_char`, `q2_mouse` | Input, for the benchmark and analyzer runs |
| `q2_framebuffer`, `q2_width`, `q2_height` | The software renderer's frame (benchmark and analyzer) |

The engine imports `q2_net.send` and `q2_net.recv` (the game's packets) and `q2_fs.list`
(directory listing where WASI's fails).

**Game events and the demo.** A game's report (`q2_sv_report`, `engine/g_headless.c`) is the
level, each player's state and the deaths since the last one, taken from the game's own structures
5 times a second, and only while something needs it: the `[GameQuake2]` tags (matches' events,
off by default) or the demo build's extension (a demo plant run by the featured player).
The report is read on the game's thread and only queued there; tags are written from a timer of
their own. Details in [Building](building.md#the-demo-build).

---

## Technology Stack

| Component | Technology |
|---|---|
| Game engine | Yamagi Quake II 8.70 (C), from id Software's 2001 GPL release; Yamagi's game code for The Reckoning, Ground Zero and ThreeWave CTF |
| Server compiler | wasi-sdk 34 (clang 23), target `wasm32-wasip1`, WASI reactor module, one per game |
| Server runtime | Chicory 1.7.5: pure-Java WebAssembly runtime; its compiler turns each module into JVM bytecode |
| Client compiler | Emscripten 7.0.1 with its SDL 2 port, Qwasm2's browser port of Yamagi Quake II |
| Client rendering | OpenGL ES 3 on WebGL 2 (Yamagi's GL3 renderer), or Yamagi's software renderer in a second build |
| Sound and music | Yamagi's mixer through Emscripten's SDL audio; the 2023 re-release's OGG tracks; the original cinematics |
| Networking | Quake II's own protocol: `net_headless.c` on the server, `net_websocket.c` in the client, one WebSocket per player |
| Game data | The original paks repacked into `.pk3` packs (`DataBuilder`), fetched by the browser as needed and kept in IndexedDB |
| Java | Compiled to Java 11 bytecode; runs on Ignition's Java 17 (8.3) and Java 25 (2027) |
| Platform | Ignition Gateway Module for Ignition 8.3 and 2027.2 (see [Compatibility](../README.md#compatibility)); one shaded `gateway.jar` |

---

## Key Design Decisions

**The client in the browser (route C)** — ignition-quake streams the game's video from the gateway.
For Quake II that would mean software rendering at a far lower quality, or a GPU the gateway
doesn't have. Quake II's own client in the browser draws with the player's GPU at the window's full
resolution, and the gateway only runs the game's rules: about 1 to 2% of a core and a few KB/s per
player. The cost is that the browser needs the game data, which is why the data is repacked and
fetched as needed. Streaming GL commands to the browser (route A) was weighed in a spike and kept as
a later idea.

**WebAssembly instead of a Java port** — as in ignition-quake, compiling the original C source to
WebAssembly keeps the game code exactly as it is, and Chicory runs it with no native code. An
engine error ends one game, on its own thread, never the gateway. Each game is a separate instance
with its own memory, so games share no state and need no class-loader tricks.

**The same source on both sides** — the server engine and the browser client are both compiled from
Yamagi Quake II 8.70 (the client with Qwasm2's browser changes, carried as patches), so they speak
exactly the same protocol and read the same data.

**One engine per game** — the mission packs' and CTF's game code define the same names as baseq2's,
so each is linked into an engine of its own (`quake2-xatrix.wasm` ...), compiled when its first game
starts. Their game code's license says GPL version 2, so the platform code compiled with it is GPL
v2 or later (see [CREDITS](../CREDITS.md)).

**Packs from the engine's own file log** — the game code decides which files a map needs (monsters,
items, sounds), so the data analyzer runs the engine on each map and logs every file it opens.
Packs follow the campaign, so a player's next map has usually arrived before they reach it. A
mission pack's packs carry the base game files its maps use, so its first map needs 30 MB, not 76.

**Saves on the gateway** — the game's state lives in the server, so its saves do too. They go in
the signed-in player's folder (named by a hash of their PBKDF2-derived id, `Players`), or for an
anonymous player in a folder of the game's own, deleted when the game ends. The browser client's
menus are given the saves' names to show. The client's own settings stay in the browser.

**Files on Windows hosts** — Chicory's WASI `stat` and `fd_readdir` read Unix file attributes, which
Windows doesn't have. `__wrap_stat` falls back to opening the file, and directory listing falls
back to a host import, so the module runs on Windows gateways too.

---

## Performance

Measured on one machine (24-core, 32-thread x86-64 laptop CPU), with the module on Ignition 8.3.1
in Docker (Java 17, a 3 GB heap) and the browsers in headless Chrome. Details are in
[Resource Requirements](deployment.md#resource-requirements).

| | Measured |
|---|---|
| Server CPU per game | 1 to 2% of a core in play; 32 games together 41% of a core |
| Memory per game | 35 MB of engine memory, about 37 MB of gateway heap |
| Traffic per player | about 1 KB/s each way; up to 3 KB/s each with three players fighting in co-op |
| Garbage collection | 2 to 3 ms pauses every 20 to 30 s with 32 games; no game loop held back |
| Engine compile | about 0.6 s per game engine, once per gateway start |
| Data preparation | once: 30 s for the base game, 100 s with the mission packs and CTF (16 threads) |
| First visit | 25 MB before the first map (30 MB for a mission pack); about 9 s to the first frame on a fast link |
| Later visits | the first frame in about 2 s, from the browser's store |
| Browser frame rate | the display's rate on an integrated GPU (240 fps, headless Chrome's cap, at 1578 x 766); 45 to 50 fps on software graphics, 95 to 133 fps with the software renderer there |

---

## Repository Structure

```
ignition-quake2/
├── README.md                        Overview, features, quick start, compatibility
├── CREDITS.md                       Third-party licenses and attribution
├── LICENSE                          GNU General Public License v3
├── docs/                            install, building, deployment, architecture (this file), roadmap
├── scripts/                         Setup, build and test scripts (.ps1 + .sh unless noted)
│   ├── get-toolchain.sh             wasi-sdk, Emscripten and the Yamagi sources into vendor/ (bash)
│   ├── build-engine.sh              The server engines: engine/build/quake2.wasm, quake2-GAME.wasm (bash)
│   ├── build-client.sh              The browser client: client/build/web/ (bash)
│   ├── import-game-data             A Quake II install into assets/quake2-data, the gateway's layout
│   ├── setup-ignition-container     Throwaway Docker gateway with the module and game data
│   ├── deploy-module, deploy-assets A new build, or the game data again, into that gateway
│   ├── test-ignition-versions       Smoke test on each Ignition version in Docker
│   ├── package-release              A release's downloads into release/, and a draft GitHub release
│   └── lib/                         Shared script code; SmokeTest.java
├── engine/                          Headless platform layer for the server engine (C, GPL v2 or later)
│   ├── sys_, sv_, net_, vid_, in_, hunk_, sdl_headless.c
│   ├── shim/SDL3/SDL.h              The SDL stand-in the renderer and sound build against
│   ├── patches/                     The server's changes to Yamagi's source (see docs/building.md)
│   └── build/                       Build output (gitignored)
├── client/                          The browser client: page scripts, C additions, patches
│   ├── play.js, q2data.js, q2diag.js, q2pace.js, check.js, q2ws.js, renderer.js
│   ├── data_gate.c, net_websocket.c, page.c, static_modules.c
│   ├── backends-wasm/               Qwasm2's browser backend (from its source)
│   ├── patches/                     Qwasm2's and this port's changes to Yamagi's source
│   ├── web/shell.html               The play page
│   └── build/                       Build output: client/build/web/ (gitignored)
├── headless-renderer/               The engine in Java (JAR, packages the engines)
│   └── src/main/java/com/quake2/headless/
│       ├── Quake2Engine.java        One engine: Chicory instance, frames, commands, network, files
│       ├── GameServers.java, GameServer.java  The games and matches on the gateway
│       ├── DataBuilder.java, DataAnalyzer.java, GameFiles.java, PakFile.java  The game data packs
│       ├── DataMetrics.java         Transfer metrics
│       ├── LoadTest.java            Players without browsers, for resource measurements
│       └── Quake2Benchmark.java     Timedemo benchmark of the engine
├── ignition-module/                 Ignition Gateway Module; its pom.xml builds ../headless-renderer too
│   ├── gateway/                     GatewayHook, Quake2Module, Quake2Servlet, Quake2WebSocketServlet,
│   │                                Pages, AccessControl, Players, Json
│   │   └── src/main/resources/      static/ (start.js, admin.js, emblem), licenses/
│   ├── module.xml                   Module descriptor (one shaded gateway.jar)
│   ├── package-quake2-modl.ps1/.sh  Package the .modl (8.3 or 2027 target; signed if a keystore exists)
│   ├── signing/                     Optional module signing (new-signing-cert / sign-modl)
│   └── build/                       Packaged .modl files (gitignored)
├── spike/browser-client/            The M1 spike: the stand-alone harness (bridge/); tools/: ChromeCheck,
│                                    FirefoxCheck, Showcase (screenshots), LagProxy (a slow link)
├── media/                           README.md; showcase/ (README screenshots) and mockups/, local only (gitignored)
├── vendor/                          The toolchains and sources (gitignored, fetched by get-toolchain)
├── release/                         A release's downloads (gitignored, made by package-release)
└── assets/                          Local game data (gitignored)
    ├── quake2-data/                 baseq2/, music, cinematics, mission packs, in the gateway's layout
    └── branding/                    Optional start page logos for the test gateway
```
