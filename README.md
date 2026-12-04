# Quake II for Ignition Perspective

Quake II, running inside an Inductive Automation Ignition gateway. The game's server lives in the
gateway's JVM, and each player's browser runs Quake II's own client on their GPU.

The engine is [Yamagi Quake II](https://github.com/yquake2/yquake2) 8.70, a faithful source port of
id Software's original. On the gateway it's compiled to WebAssembly and run by
[Chicory](https://github.com/dylibso/chicory), a pure-Java WebAssembly runtime, so there's no native
code and every game is its own sealed-off engine. In the browser, the same source (with the
[Qwasm2](https://github.com/GMH-Code/Qwasm2) browser port's changes) is built with Emscripten and
draws with WebGL 2. The two talk Quake II's own network protocol over a WebSocket, so the gateway
sends each player a kilobyte or two a second, not video.

After [DOOM](https://github.com/DivCurl/ignition-doom) and
[Quake](https://github.com/DivCurl/ignition-quake), Quake II was the obvious next step, and an
awkward one: it wants a 3D card. The machine under a gateway may well have one, but the gateway
can't really put it to work drawing frames. So the work is split the way id designed it in 1997:
the server keeps the game, and the client (a browser tab, these days) draws it. You get Strogg on
the plant floor at your window's full resolution, and the gateway barely notices: about 2% of a
core per player. Hats off once more to id Software, and to the Yamagi
developers for keeping this code alive for the rest of us.

Provided as-is. Please read the [Disclaimer](#disclaimer) before installing.

---

## Contents

- [Features](#features) · [Roadmap](#roadmap) · [Quick Start](#quick-start) ·
  [Compatibility](#compatibility)
- [Documentation](#documentation): [Install](docs/install.md) · [Building](docs/building.md) ·
  [Deployment](docs/deployment.md) · [Architecture](docs/architecture.md) ·
  [Roadmap](docs/roadmap.md)
- [References](#references) · [Disclaimer](#disclaimer) · [License](#license) · [Credits](#credits)

---

## Features

- **The real Quake II client, in your browser.** OpenGL on WebGL 2 at the window's full
  resolution (widescreen included), or the original software renderer for machines without WebGL 2.
  Anti-aliasing, anisotropic filtering and the "retro" unfiltered look are in the game's own Video
  menu.
- **Light on the gateway.** 1 to 2% of a core and 1 to 3 KB/s per player, even mid-fight. Each game
  is its own WebAssembly instance, so if one falls over, it takes only itself down.
- **Pick up where you left off.** A reload drops you back in the same spot. The game pauses while
  you're away.
- **Any level, fully armed if you like.** Start on any level, and tick Start with Full Health,
  Armor and Weapons for every weapon, full ammo and body armor as it begins.
- **Quick first start.** The first visit downloads the first level's data (about 25 MB) and you're
  playing; the rest arrives in the background and stays in the browser for next time.
- **Browser check.** Before downloading anything, it checks graphics, memory, storage and the
  connection, and suggests the software renderer if your GPU isn't up to it.
- **Keyboard and mouse.** Quake II's controls with WASD and mouse look. Fullscreen keeps Esc in the
  game (Chrome and Edge). There's a Controls Help page for the rest.
- **Sound, music and cinematics.** Effects, the 2023 re-release's soundtrack (from your copy) and
  the end-of-unit movies. A Music & Movies setting spares slow links.
- **The mission packs.** The Reckoning and Ground Zero, if you have them.
- **Multiplayer.** Deathmatch, co-op and ThreeWave CTF. Host from the start page; friends join from
  the list or a shared link.
- **Your saves, kept on the gateway.** Play anonymously, or sign in with a name and password to keep
  your saves and reach them from any browser.
- **Admin controls.** A master password, an optional play password, a cap on games, an idle
  timeout and storage limits. Up to three logos of your own on the start page, if you like.
- **Bring your own data.** You'll need Quake II 3.20's `baseq2` paks (the Steam release ships them
  alongside the re-release). `scripts/import-game-data` puts them where they go. No game data is
  included.

## Roadmap

Everything up to multiplayer is done and came out as 1.0.0. 1.1.0 adds a Metrics page and a
connection log for the admin. Next up, game events as Ignition tags, and a demo build where the
game runs a make-believe plant. Live plant data inside the game is next on my list. Details in
[docs/roadmap.md](docs/roadmap.md).

---

## Quick Start

Installing a release download? Follow [docs/install.md](docs/install.md). To build from source:

1. **Get the toolchain** (about 3 GB in `vendor/`): `scripts/get-toolchain.sh`. See
   [Get the toolchain](docs/building.md#get-the-toolchain).
2. **Install the Ignition SDK jars** into your local Maven repository, once. See
   [Ignition SDK](docs/building.md#ignition-sdk-one-time-setup).
3. **Import your game data**: `scripts\import-game-data.ps1` (or `.sh`) with your Quake II folder.
4. **Build**: `scripts/build-engine.sh`, `scripts/build-client.sh`, `mvn package` in
   `ignition-module/`, then the packaging script. See
   [Build and package the module](docs/building.md#build-and-package-the-module).
5. **Install and play**: install the `.modl` (the `-ign2027` one for Ignition 2027), copy
   `assets/quake2-data/` to `<gateway>/user-lib/quake2/`, and open
   `http://<gateway>:8088/system/quake2`. The first start spends a minute or so preparing the data.
   See [Install on a gateway](docs/deployment.md#install-on-a-gateway).

Rather not touch a real gateway? `scripts/setup-ignition-container.sh` builds a throwaway one in
Docker with the module and your data. See [Testing in Docker](docs/deployment.md#testing-in-docker).

On Windows, the build scripts run in Git Bash (it comes with Git for Windows); the rest have
PowerShell versions.

---

## Compatibility

### Ignition versions

| Gateway | Status | Notes |
|---|---|---|
| Ignition 8.3.0 (Docker, Java 17) | Tested | 1.1.0: smoke test, base1 played |
| Ignition 8.3.1 (Docker, Java 17) | Tested | Also played and load-tested |
| Ignition 8.3.10 (Docker, Java 17) | Tested | Smoke test |
| Ignition 8.3.11-rc1 (Docker, Java 17) | Tested | Smoke test |
| Ignition 2027.2.0-beta2 (Docker, Java 25) | Tested | The `-ign2027` build |

`scripts/test-ignition-versions` runs the smoke test on any version; see
[Testing Ignition versions](docs/deployment.md#testing-ignition-versions).

### Browsers

| Browser | Status | Notes |
|---|---|---|
| Chrome (Windows) | Tested | Both renderers, fullscreen with keyboard lock, multiplayer |
| Edge (Windows) | Tested | |
| Firefox (Windows) | Tested | No keyboard lock, so Esc always leaves fullscreen |
| Safari | Untested | |

The OpenGL renderer needs WebGL 2; without it, you get the software renderer.

**Windows HDR displays:** with HDR on, Windows shows browser content with brighter dark tones, so
the game looks washed out. Turn HDR off while playing (Win+Alt+B), or install a
[profile](https://github.com/ledoge/win11hdr-srgb-to-gamma2.2-icm) that keeps the usual gamma 2.2 for SDR content.

### GPUs

| GPU | Status | Notes |
|---|---|---|
| Intel UHD (integrated) | Tested | Runs at the display's frame rate |
| No GPU (software graphics) | Tested | Playable; the browser check suggests the software renderer |
| NVIDIA, AMD, macOS, mobile | Untested | Probably fine. Famous last words |

### Game data

| Data | Status | Notes |
|---|---|---|
| Quake II 3.20 (`baseq2`) | Tested | The Steam release |
| Music (the 2023 re-release's tracks) | Tested | Shipped alongside the original data on Steam. GOG's should work too (untested) |
| The Reckoning, Ground Zero | Tested | The Steam release |
| ThreeWave CTF | Tested | Multiplayer only |
| 2023 re-release (`rerelease/` folder) | Not supported | A different format. Use the original paks that come with it |

---

## Documentation

| Document | What's in it |
|---|---|
| [Install](docs/install.md) | Installing a release download |
| [Deployment](docs/deployment.md) | Running it on a gateway: settings, URLs, access, resources, testing |
| [Building](docs/building.md) | Building from source, and how the pieces work inside |
| [Architecture](docs/architecture.md) | How the game splits between the gateway and the browser |
| [Roadmap](docs/roadmap.md) | What's done, what's next |

---

## References

- [Yamagi Quake II](https://github.com/yquake2/yquake2): the source port the engine and client are
  built from (GPL)
- [Qwasm2](https://github.com/GMH-Code/Qwasm2): Yamagi Quake II in the browser (GPL)
- Yamagi's [The Reckoning](https://github.com/yquake2/xatrix), [Ground Zero](https://github.com/yquake2/rogue)
  and [ThreeWave CTF](https://github.com/yquake2/ctf): the mission packs' and CTF's game code (GPL)
- [id Software's Quake II source](https://github.com/id-Software/Quake-2): the original release (GPL)
- [Chicory](https://github.com/dylibso/chicory): pure-Java WebAssembly runtime
- [Emscripten](https://emscripten.org): the browser client's compiler
- [wasi-sdk](https://github.com/WebAssembly/wasi-sdk): the clang toolchain for the gateway's engine
- [Ignition SDK documentation](https://www.sdk-docs.inductiveautomation.com/)

---

## Disclaimer

Ignition Quake II is a hobby project, provided "as is", without warranty of any kind, as set out in
sections 15 and 16 of the GNU GPL. Its game servers run inside the gateway's own Java process and
share its CPU and memory with everything else the gateway does. Use it at your own risk, and not on
a gateway that runs production processes or safety systems. The author isn't liable for downtime,
data loss or any other damage arising from its use.

---

## License

GNU General Public License v3 or later; see [LICENSE](LICENSE). The engine's platform code
(`engine/`) is GPL v2 or later, so each game engine built from it is a GPL v2 work, as the mission
packs' game code requires (see [CREDITS.md](CREDITS.md)).

This project builds on [Yamagi Quake II](https://github.com/yquake2/yquake2) and
[Qwasm2](https://github.com/GMH-Code/Qwasm2) (GPL v2 or later), from id Software's Quake II source,
and on Yamagi's game code for the mission packs and ThreeWave CTF (GPL v2). Quake II's game data
isn't covered by the GPL and isn't included: bring your own copy. The Quake II emblem on the pages
(`quake2-emblem.jpg`, `quake2-icon.jpg`) is cropped from id Software's key art and isn't covered by
the GPL either. The module carries the license of every component it includes, shown at
`/system/quake2/licenses`. See [CREDITS.md](CREDITS.md) for full attribution.

This project isn't affiliated with or endorsed by Inductive Automation, id Software or the Yamagi
Quake II project. "Ignition" is a trademark of Inductive Automation, Inc. "Quake" and "Quake II" are
trademarks of id Software LLC.

## Credits

See [CREDITS.md](CREDITS.md) for third-party licenses and attribution.

**Development**: Mike Dillmann ([DivCurl](https://github.com/DivCurl))
