# Roadmap

[← Back to the README](../README.md)

How Quake II ended up running inside an industrial automation server, one milestone at a time,
and what might come next. The README has the short version.

Statuses: **Done**, **In progress**, **Next**, **Planned**, **Idea**, **On hold**.

- [Milestones](#milestones)
- [M0 — Engine in the JVM](#m0--engine-in-the-jvm)
- [M1 — Browser client](#m1--browser-client)
- [M2 — Playable module](#m2--playable-module)
- [M3 — Sound](#m3--sound)
- [M4 — Game data and saves](#m4--game-data-and-saves)
- [M5 — Gateway operation](#m5--gateway-operation)
- [M6 — Multiplayer](#m6--multiplayer)
- [M7 — Release 1.0.0](#m7--release-100)
- [M8 — Release 1.1.0](#m8--release-110)
- [Later](#later)
- [Decisions](#decisions)

---

## Milestones

| Milestone | Goal | Status |
|---|---|---|
| [M0 — Engine in the JVM](#m0--engine-in-the-jvm) | Get Yamagi Quake II running inside the JVM, fast enough to be worth the trouble | Done (2026-11-28) |
| [M1 — Browser client](#m1--browser-client) | Quake II's own client in the browser, talking to a server on the gateway | Done (2026-11-28) |
| [M2 — Playable module](#m2--playable-module) | Install a module, open a page, play | Done (2026-11-28) |
| [M3 — Sound](#m3--sound) | Effects, music and cinematics | Done (2026-11-28) |
| [M4 — Game data and saves](#m4--game-data-and-saves) | Any Quake II install, saves, both mission packs and CTF | Done (2026-11-28) |
| [M5 — Gateway operation](#m5--gateway-operation) | The boring-but-necessary admin bits | Done (2026-11-29) |
| [M6 — Multiplayer](#m6--multiplayer) | Deathmatch, co-op and CTF between browsers | Done (2026-11-29) |
| [M7 — Release 1.0.0](#m7--release-100) | Signed, tested, documented, out the door | Done (2026-11-30) |
| [M8 — Release 1.1.0](#m8--release-110) | Usage numbers and a connection log for the admin, and a full loadout for single player | Done (2026-12-02) |

---

## M0 — Engine in the JVM

Yamagi Quake II 8.70, compiled to a single WebAssembly module and run by Chicory, a pure-Java
WebAssembly runtime. No native code on the gateway, which keeps the IT department calm.

| Deliverable | Status | Notes |
|---|---|---|
| Engine compiled to WebAssembly | Done | Client, server, software renderer and game in one 1.76 MB module, two small patches ([Engine patches](building.md#engine-patches)) |
| Benchmark | Done | About 90 fps for one engine at 640x480, 75 each with eight running. The target was 35, so that went better than expected ([Benchmark](building.md#benchmark)) |
| Runs on Ignition's own Java 17 | Done | Same numbers in Docker ([Java 17 check](building.md#java-17-check-in-docker)) |
| Look | Done | Classic software look by default, colored light as an option. Mostly moot after M1 |

## M1 — Browser client

The big fork in the road. Instead of drawing frames on the gateway and streaming them (how the
Quake port does it), the gateway runs only Quake II's server and the browser runs the real client
on WebGL 2. They talk Quake II's own network protocol over a WebSocket. The gateway never draws a
pixel.

| Deliverable | Status | Notes |
|---|---|---|
| Spike: client in the browser vs. streaming GL | Done | The browser client won easily: about 1 KB/s per player and under 1% of a core. Streaming stays in [Later](#later) as a maybe |
| Production client on our Yamagi 8.70 | Done | Qwasm2's browser port carried over as patches, plus the WebSocket transport |
| Game data on demand | Done | The original paks repacked per map, so the first level needs 24 MB instead of the whole 100. The rest downloads while you play, and the browser keeps it for next time |
| Browser check | Done | Before downloading anything: WebGL 2, the GPU, memory, storage, network. Suggests the software renderer on weak or software graphics ([Browser check](building.md#browser-check)) |
| Software renderer as a fallback | Done | A second client build for machines without WebGL 2, switchable from the game's own video menu |
| Single player on the gateway | Done | A server per player. A reload keeps your place and inventory, and the game pauses while you're away ([Games on the gateway](building.md#games-on-the-gateway)) |
| Metrics | Done | Download and frame timings from the browser, served and sent bytes from the gateway, so tuning works from numbers instead of vibes ([Metrics](building.md#metrics)) |
| Go/no-go | Done | Every criterion met: under 3 KB/s per player in combat, under 2% of a core, first level after a fraction of the data. Go |

## M2 — Playable module

Mostly borrowed from ignition-quake: the module skeleton, packaging, signing, pages and test
scripts.

| Deliverable | Status | Notes |
|---|---|---|
| Module, packaging and signing | Done | 8.3 and 2027 builds ([Build and package the module](building.md#build-and-package-the-module)) |
| Games, WebSockets, game data served | Done | Up to 8 games by default, idle ones ended after 10 minutes. The packs are built on the gateway at first start (about half a minute) |
| Start page, play page, Controls Help | Done | Same look as the other ports, in Quake II olive |
| Visual options | Done | Native resolution, anti-aliasing, anisotropic filtering and the "retro" unfiltered look, all from the game's own Video menu |
| Keyboard, mouse, fullscreen | Done | WASD, weapons on the wheel, pointer lock, and keyboard lock in fullscreen so Esc doesn't kick you out |

## M3 — Sound

| Deliverable | Status | Notes |
|---|---|---|
| Sound effects | Done | The client's own mixer in the browser, with a Sound on/off on the play bar |
| Music | Done | The 2023 re-release's soundtrack, only the tracks the maps actually use. Each one downloads after its map, so you never wait for it |
| Cinematics | Done | The end-of-unit movies, with sound. The 83 MB intro is skipped: you start at base1 like it's 1997 and you've seen it already |

## M4 — Game data and saves

| Deliverable | Status | Notes |
|---|---|---|
| Import script | Done | `import-game-data` copies a Quake II install (Steam, GOG or the CD) to the gateway, mission packs included |
| Saves on the gateway | Done | The game's own menus, F6/F9 and the console all work. Autosave at each level change, as the original |
| Mission packs and CTF | Done | The Reckoning and Ground Zero each run their own engine. A mission pack's first level needs 30 MB, not 76 |
| Windows hosts | Done | Worked around a Chicory gap on Windows that quietly lost saves' level files |

## M5 — Gateway operation

| Deliverable | Status | Notes |
|---|---|---|
| Access control and admin settings | Done | Master password (set with a code from the gateway log), optional play password, game cap, idle timeout, optional logos |
| Games table | Done | Who's playing what, with CPU, memory and traffic per game. The admin can end any of them |
| Version test | Done | Plays a real game in headless Chrome on each Ignition version: 8.3.0, 8.3.1, 8.3.10, 8.3.11-rc1 and 2027.2.0-beta2 |
| Resource numbers | Done | About 1% of a core and 35 MB per game; a 3 GB heap holds around 70 games. GC pauses of a few ms that no player would notice ([Resource Requirements](deployment.md#resource-requirements)) |

## M6 — Multiplayer

| Deliverable | Status | Notes |
|---|---|---|
| Matches | Done | Host from the start page; others join from the Matches list or a shared link. A reload takes your slot back |
| Deathmatch, co-op, CTF | Done | Deathmatch on any game's maps, co-op through the campaign or a mission pack, and ThreeWave CTF |

## M7 — Release 1.0.0

The "make it actually shippable" milestone, which, as usual, took longer than the features did.

| Deliverable | Status | Notes |
|---|---|---|
| Pre-release 0.9.x for play testing | Done | Play testing turned up the usual suspects: lost key bindings, the mouse getting stuck at the window's edge, a hidden tab freezing the game, missing music. All fixed |
| Anonymous and signed-in players | Done | Anonymous by default; sign in with a name and password to keep your saves on the gateway and reach them from any browser. No passwords stored |
| Saves card, Quick Save, frame rate cap | Done | Mostly borrowed from the Half-Life port, which is how a family of ports is supposed to work |
| Audits | Done | Several rounds of independent review: sign-in, memory limits, the many ways a game can end, threads. They found more than I'd like to admit; all fixed |
| Latency test | Done | A steady delay up to 500 ms plays fine. Jitter and packet loss don't: they make monsters stutter well before the ping looks bad ([Resource Requirements](deployment.md#resource-requirements)) |
| Signed modules, release script, install guide | Done | 1.0.0 signed for 8.3 and 2027, version-tested, packaged with a setup zip and the complete source |
| Docs, diagrams, screenshots | Done | Mermaid diagrams in [Architecture](architecture.md), and stills of the start page and a few staged fights |

## M8 — Release 1.1.0

The first update. Mostly for the admin, who can now see whether anyone actually plays. Plus a
full loadout for single player, for those who do.

| Deliverable | Status | Notes |
|---|---|---|
| Metrics page and connection log | Done | Usage over time (counts only, two years in about a megabyte) and who connected when, kept 30 days or Off. See [Deployment](deployment.md#metrics-and-the-connection-log) |
| Build every module at once | Done | `-Target all` builds the 8.3 and 2027 modules in one go, asking for the signing password once ([Build and package the module](building.md#build-and-package-the-module)) |
| Behind a reverse proxy | Done | Pages and games work behind nginx with the usual Host settings when the proxy is trusted; tested behind a real nginx ([Deployment](deployment.md#reverse-proxies)) |
| Full loadout option | Done | "Start with Full Health, Armor and Weapons" on the Single Player card, off by default, for any level: every weapon, full ammo, body armor and 100 health as the level begins, and again after dying there. Replaces the later-level kit that was on by default |
| Version tests | Done | The unsigned 1.1.0 build passes the smoke test on all five Ignition versions, 8.3.0 to 2027.2.0-beta2 |
| Signed modules and the release | Done | Played through, signed and out as `v1.1.0` |

## M9 — Game events and the demo

Ignition and the game, both ways. Not released yet.

| Deliverable | Status | Notes |
|---|---|---|
| Game events as tags | Done | Matches' kills, deaths, levels and frag limits in `[GameQuake2]`, off by default, for a project's own alarms and scripts ([Deployment](deployment.md#game-events-as-tags)) |
| The demo build | Done | A separate module with a plant the game runs, each device named for what it measures (move and the Stride Pump runs, fire the railgun and the Lead Smelter overheats, die and it's Man Down), a Perspective dashboard, and buttons that reach back into the game ([Deployment](deployment.md#the-demo)). No disclaimers on the screens. Kept local |
| A loop the player closes | Done | TIC-101: your rate of fire holds the Lead Smelter in a band around a setpoint the audience can move, and a PID on a copy of the furnace keeps score. Quake II has no reload, so changing weapons is the windup |
| Live screens in base1 | Idea | The spike's in-world dashboards on base1's computer bank, fed from the demo's plant |

---

## Later

| Item | Status | Notes |
|---|---|---|
| **Live plant data in the game** | Idea | The one I actually want to build next. Swap base1's wall monitors for live Perspective charts, tag values and alarm lists, and let a real alarm strobe the base's lights red. Your morning shift will never be the same |
| Spectators and control-room screens | Idea | Quake II's own spectator mode, at a few KB/s per screen |
| Streaming GL to the browser | Idea | The road not taken in M1. The browser would need no game data |
| Post-processing | Idea | Bloom, color grading, gamma and overbright as browser shader passes |
| Upscaled texture packs | Idea | Yamagi already loads them; the browser would just have to download them |
| Perspective embedding | Idea | A Perspective view component, not just a standalone page |
| Software renderer niceties | Idea | True color, and cheap filtered looks |
| Build speed and start-up | Idea | `-O3` and link-time optimization; compiling the engine to bytecode at build time instead of at gateway start; Endive, once it runs on Java 17 |
| A jitter buffer | Idea | Smooth out unsteady links at the cost of a bit more delay |
| The intro movie | Idea | 83 MB of 1997's finest, before a new game, for the purists |
| 2023 re-release data | Idea | A different engine altogether (Yamagi's Remaster), so a different project |

---

## Decisions

The calls that shaped the project, newest last.

| Date | Decision |
|---|---|
| 2026-11-28 | Yamagi Quake II 8.70 on Chicory, in the gateway's JVM. No native code |
| 2026-11-28 | The browser runs Quake II's own client and the gateway only the server ("route C"). Streaming frames or GL commands stays a maybe |
| 2026-11-28 | WebGL 2 by default, with the software renderer as a second build for weaker machines |
| 2026-11-28 | Metrics built in from the start, so tuning has numbers to argue with |
| 2026-11-28 | Same pages, layout and style as the other ports |
| 2026-11-28 | Source GPL v3 or later; files from id's, Yamagi's and Qwasm2's code keep their GPL v2 or later notices. The engine's own platform code is GPL v2 or later too, since the mission packs' code says "version 2" and means it |
| 2026-11-28 | Music & Movies setting on the start page, music only by default, for slow links |
| 2026-11-28 | One engine per game, as the mission packs' code clashes with the base game's |
| 2026-11-29 | The version test plays a real game in headless Chrome; the load test uses headless engines as players, so a hundred players don't need a hundred browsers |
| 2026-11-29 | One dedicated server per match, every player's own browser client joining it |
| 2026-11-29 | Players anonymous by default, or signed in with a name and password. Signed-in saves kept 7 days after the last game by default, or forever |
| 2026-12-02 | A Metrics page for the admin only, on by default, counts only, with fixed retention (48 hours by the minute, 30 days by the quarter hour, 2 years by the day) in a private store, not the Tag Historian. The play page sends its frame rate over the game's WebSocket |
| 2026-12-02 | Game events as tags: matches only, off by default, no names unless the admin says so, in a provider of the module's own |
| 2026-12-02 | A demo build, separate from the release, on its own branch: a simulated plant driven by the game, real alarms, a Perspective dashboard |
| 2026-12-02 | After play-testing the demo: no disclaimers on its screens (the guard keeps it off real gateways), and each plant device named for what it measures (the Blood Bank, the Ammo Vat), no footnotes or helper lines |
| 2026-12-02 | A connection log for the admin only: on by default with a notice on the start page, kept 30 days (7, 30, 90, 365 or Off), with trusted proxies for `X-Forwarded-For`, which the password lockouts then use too |
| 2026-12-02 | A full loadout option for single player in 1.1.0, off by default on every level, given again after dying on that level (its autosave), never on another loaded save |
