# Deploying and Running Ignition Quake II

[← Back to the README](../README.md)

How to install the module, where things go, who can get in, what it costs the gateway, and how to
test it in Docker. Building it yourself is in [Building](building.md).

- [Requirements](#requirements)
- [Install on a gateway](#install-on-a-gateway)
- [Play](#play)
- [Deployment File Locations](#deployment-file-locations)
- [Key URLs](#key-urls)
- [Access](#access)
- [Reverse proxies](#reverse-proxies)
- [Metrics and the connection log](#metrics-and-the-connection-log)
- [Resource Requirements](#resource-requirements)
- [Testing in Docker](#testing-in-docker)

---

## Requirements

- Ignition 8.3 (tested on 8.3.0, 8.3.1, 8.3.10 and 8.3.11-rc1), or 2027.2 with the `-ign2027`
  build (tested on 2027.2.0-beta2). See [Compatibility](../README.md#compatibility).
- The signed `.modl` (**recommended**, see
  [Build and package the module](building.md#build-and-package-the-module)). For development, a
  gateway that allows unsigned modules (`-Dignition.allowunsignedmodules=true`) works too.
- Your own Quake II game data. That's the 3.20 `baseq2` paks (`pak0.pak`, `pak1.pak`, `pak2.pak`),
  the `players` folder, the cinematics (`video/`) and the 2023 re-release's music tracks. The
  mission packs (`xatrix/`, `rogue/`) and ThreeWave CTF (`ctf/`) are optional.
  `scripts/import-game-data` copies all of it.
- A gateway heap of 2 GB or more (see [Resource Requirements](#resource-requirements)).
- Browsers with WebGL 2 for the OpenGL renderer (others get the software renderer), and 150 MB of
  browser storage for the game data (230 MB with the movies).

---

## Install on a gateway

Got a release download? Follow [install.md](install.md) instead, since the setup zip has the
scripts it needs. From the source:

1. Use the `-signed.modl` build (**recommended**). For development only, you can allow unsigned
   modules instead: add `wrapper.java.additional.N=-Dignition.allowunsignedmodules=true` to
   `<ignition-install>/data/ignition.conf`, with `N` the next unused number, and restart the
   gateway.
2. Copy the game data. Run `scripts\import-game-data.ps1` (Windows) or
   `scripts/import-game-data.sh` with your Quake II folder, then copy the contents of
   `assets/quake2-data/` to `<ignition-install>/user-lib/quake2/`.
3. Install the module: **Gateway Config → Modules → Install or Upgrade Module**, pick the `.modl`.
   A self-signed module asks you to review and accept its certificate.
4. Open `http://<gateway>:8088/system/quake2`. The first visit asks for a master password, set with
   a code from the gateway log (see [Access](#access)).

On its first start the module repacks the game data for browsers into `user-lib/quake2/packs/`.
That's about half a minute on a fast gateway, two minutes with the mission packs, and longer on a
small one. The start page says "Getting ready" until it's done. Data copied in while the module is
waiting gets picked up without a restart. Data added after the packs are built, like a mission pack
added later, needs a gateway restart.

---

## Play

Open `http://<gateway>:8088/system/quake2`. The **Player** bar holds who you are (**Anonymous**,
or signed in), the renderer (**OpenGL** or **Software**), the resolution (**Native** or a set size
scaled to fit), **Music & Movies**, **Frame Rate** and **Diagnostics**. The browser remembers them.

### Single player

Pick the game (**The Reckoning** and **Ground Zero** show up when their data is there), the skill
and the level, then **Start Game**. You can start on any level, with the blaster alone as Quake II
itself starts one. **Start with Full Health, Armor and Weapons** (off unless you turn it on; the
browser remembers it) hands you every weapon, full ammo, body armor and 100 health as the level
begins, and again if you die there and load its autosave. No keys or powerups, and nothing when you
load any other save: it has what you had.
**Continue My Game** goes back to this browser's running game, or loads a signed-in player's newest
save.

A game pauses while its player is away, and ends after 10 minutes with no page open (the idle
timeout). Only the browser that started a game can open it. Only that browser or the admin can end
it. Starting a new game ends that browser's other one.

### The play page

Each game opens in its own tab, and the next game reuses it. If the browser blocks the tab, the
game opens in the start page's tab instead. The first visit runs a quick browser check, downloads
about 25 MB (30 MB for a mission pack) and starts. The rest arrives while you play and the browser
keeps it, so later visits start in seconds.

| On the bar | What it does |
|---|---|
| **Controls Help** | Every key: Quake II's own, with WASD and mouse look on top |
| **Sound** | Sound on or off |
| **Fullscreen** | In Chrome and Edge over HTTPS or localhost, Esc and browser shortcuts stay in the game; hold Esc to leave |
| **Quick Save** | Same as F6 (single player only) |
| **End Game** | Ends the game. In a match it's **Leave**, and the match goes on |
| **Back** | Back to the start page, game paused. In the game's own tab, it closes the tab |

A few things worth knowing:

- Click the game to capture the mouse. That click doesn't fire, so you won't waste a rocket on
  the wall.
- In a hidden tab the game keeps running slowly (10 frames a second, sound off), so a match doesn't
  drop you while you answer an email. If the gateway stops sending, the page says "Connection lost".
- Leaving the game from inside (console `disconnect`, or New Game) shows "Left the game" after 10
  seconds.
- Quitting from the game's menu leaves the game on the gateway for a while. The exception is an
  anonymous single-player game, which ends along with its saves. A reload after quitting restarts
  the level with only the blaster (Quake II keeps the level, not the player), so load a save. The
  tab closes after 5 seconds unless you pick **Stay on this page**.
- The renderer, anti-aliasing, anisotropic filtering and the retro "nearest" filter are in the
  game's **Video** menu. Settings and key bindings live in the browser.
- **Frame Rate** caps how often the browser draws: **Up to 120** (default), **Up to 60**, or
  **Display rate**. Frames stay evenly paced, so a 144 Hz monitor gets 144 or 72. It saves the
  player's GPU and doesn't affect the gateway.

### Multiplayer

Pick **Deathmatch**, **Co-op** or **ThreeWave CTF** (when its data is there), the game, the map,
the player slots and the limits. **Host and Play** starts the match and joins it. **Start Server
Only** starts it for others. A browser hosts one match at a time; the admin can host any number.

The **Matches** list has **Join** and **Link**, which copies a shareable link. Players show up
under their sign-in name, or the **Name in Matches** they type. With the play password on, a browser
without it is asked for it first.

**Leave** goes back to the start page and the match goes on. The host or the admin ends it. An
empty match ends after the idle timeout, unless it was started with **Keep Running When Empty**.
Matches have no saves. A reload takes your slot back; a player who leaves frees their slot after a
minute.

### Players and saved games

Save from the game's menus, **Quick Save**, F6 and F9, or `save NAME` / `load NAME` at the console
(slots `save1` to `save15`, or `quick`). Each level change autosaves to `save0`. After dying, any
key opens Load Game in single player, just like 1997.

| Player | Saves are kept | Until |
|---|---|---|
| **Anonymous** (the default) | With the game | The game ends: **End Game**, quitting, a new game, the idle timeout, or a gateway restart |
| **Signed in** | In the player's folder on the gateway, for any browser | **Saves Kept** days after the player's last game (7 by default), or forever. The player can still sign in after |

**Signing in.** **Sign In** takes a name and a password (6 characters or more). The same pair finds
the same player from any browser. A new pair asks before creating a player, so a typo doesn't
quietly start you over. Two players can share a name if their passwords differ. A player created
mid-game can keep that anonymous game's saves. The browser stays signed in for a year, or until
**Sign Out**, which also ends this browser's game. A forgotten password can't be recovered; it
means a new player. A signed-in player runs one game at a time, across browsers.

**Saves card.** A signed-in player's saves, newest first, with level and time. **Load** starts a
game from one (ending the running game), and **Delete** deletes one (click twice to confirm).
Anonymous players get a **Sign In** button there instead.

### Diagnostics

For play testing, or a player reporting stutters. A stall is a freeze of 250 ms or more in the
browser, or a gap of more than 100 ms (one server frame) between passes of a game's loop on the
gateway. Both are always counted quietly, at almost no cost. The gateway's last five show in
`/system/quake2/health`. With **Diagnostics** on, that browser's games record more:

| Where | What |
|---|---|
| Play page status bar | The stall count, and **F8: mark** |
| **F8** in the game | Marks a moment ("that felt wrong") with the time, map and frame rate |
| `user-lib/quake2/metrics/metrics.jsonl` | Each stall (up to 100 a page) and mark, with its timing breakdown and map |
| Gateway log | The game's own stalls: `game ID stall: N ms on MAP (...)`, at most 20 a minute |

With it off, nothing extra is logged.

---

## Deployment File Locations

All under `<ignition-install>/`.

| Path | Contents |
|---|---|
| `user-lib/modules/` | Module files (a Docker gateway installs from here at first start) |
| `user-lib/quake2/baseq2/` | The game data: paks, `players/`, `music/`, `video/`. Only ever read |
| `user-lib/quake2/xatrix/`, `rogue/`, `ctf/` | Optional mission packs and CTF: `pak0.pak` and `video/` |
| `user-lib/quake2/packs/` | Made by the module: the game data repacked for browsers. Rebuilt when the game data changes |
| `user-lib/quake2/metrics/` | `metrics.jsonl` and `metrics.jsonl.1`, 16 MB each; `history/`, the Metrics page's history (4 MB at most) |
| `user-lib/quake2/connections/` | The connection log, a file a day (see [below](#metrics-and-the-connection-log)) |
| `user-lib/quake2/connection-log.properties` | The connection log's settings |
| `user-lib/quake2/games/` | Anonymous games, a folder each, deleted when the game ends (leftovers at module start) |
| `user-lib/quake2/branding/` | Optional: up to three logos (PNG, JPEG or SVG) under the start page header, first three by name. None included; `deploy-assets` copies `assets/branding/` there |
| `user-lib/quake2-players/` | A folder per signed-in player (see below) |
| `user-lib/quake2-settings.properties` | Admin settings and keys (see below). Readable by the gateway's user only |

**Player folders** are named with 32 hex digits, a hash of the player's id, which is itself a hash
of the name and password. So the folder name signs no one in. Each holds `player.properties` (the
name, created and last played), the saves (`baseq2/save/NAME/`, or `xatrix/` and `rogue/` for
the mission packs) and the running unit's levels. Delete a folder to delete that player. Folders
without `player.properties` are leftovers from 0.9.0's named players; delete them.

**The settings file** holds the master password (a salted hash), the play password and the key that
signs play passes, the key player ids are derived with, and the other settings. Don't lose it.
Without it, names and passwords no longer find the players' folders. If it can't be read at start,
or its players' key is damaged, the module keeps a copy (`quake2-settings.properties.bad-TIME`)
before writing a new one.

**In the browser:** the game data and `config.cfg` in IndexedDB, and the Player bar, renderer and
sound settings in local storage. Cookies: `q2browser` (a random id that only tells this browser's
games apart), `q2player` (the signed-in player's id, a year), `q2play` (the play pass when the play
password is on, 30 days) and `q2admin` (the admin login, 12 hours).

---

## Key URLs

| URL | What it is |
|---|---|
| `/system/quake2` | Start page |
| `/system/quake2/client/index.html?game=ID` | Play page (`soft.html` for software), `&gamedir=xatrix` or `rogue` for a mission pack. Only for the browser that started the game |
| `/system/quake2/controls` | Controls Help |
| `/system/quake2/licenses` | Licenses of the module and what it includes |
| `/system/quake2/health` | JSON: module status, games, gateway CPU and memory, transfer metrics |
| `/system/quake2/client/data/` | Game data for browsers, plus `session.json` and `saves.json` for the play page |
| `/system/quake2-ws?session=ID` | The game's WebSocket |
| `/system/quake2/join?match=ID` | Shared match link |
| `/system/quake2/?settings=1` | Start page with Admin Settings open |
| `/system/quake2/admin/state` | JSON: master password set, admin or not, play password on (and the settings, for the admin) |
| `/system/quake2/metrics` | The Metrics page (admin only); its data at `metrics/history?range=24h` (or `7d`, `30d`, `1y`) |
| `/system/quake2/connections` | The connection log (admin only); `connections/csv` for the CSV |

---

## Access

**Master password.** The first visit asks for one. Setting it takes the setup code from the
gateway log, so only someone who can read the log can take charge:

```
docker logs <container> 2>&1 | grep "setup code"
```

On an installed gateway, search the logs (web interface, or `logs/wrapper.log`) for "setup code".
The code changes at every module start and once used. A forgotten master password is reset the
same way. It's stored as a salted PBKDF2 hash. Five wrong passwords or codes from one address lock
it out for 5 minutes, and at most two passwords are checked at once (the rest get "busy, try
again"). Admin logins last 12 hours, and changing the master password ends all the others.

**Admin Settings** (on the start page, with the master password):

| Setting | Default | Notes |
|---|---|---|
| Play Password | Off | A shared password, entered once per browser and kept 30 days (across restarts, until it changes). Needed to start a game; running games keep going. Case, spaces and dashes are ignored; it needs 6 letters or digits. **Generate** makes an easy-to-read one |
| Max Games | 8 | Games at once, all players (1 to 64). Lowering it ends nothing |
| Idle Timeout | 10 minutes | A game with no browser for this long ends (1 to 240). Signed-in saves are kept; anonymous ones go |
| Player Storage | 2048 MB | Room for `user-lib/quake2-players/` (100 MB to 1 TB); Admin Settings shows the space used and the player count. When full, no new players; existing ones carry on, and anonymous games don't count. Delete folders there to make room. A new player is about 50 KB, a few levels in about 1 MB, and each save about the size of the running unit's levels |
| Saves Kept | 7 days | Signed-in saves are deleted this long after the player's last game (1 to 365), or **Forever**. The player stays. Checked hourly and on save |

Changes apply at once. A logged-in admin never needs the play password, and can end any game from
the Games table (but can't open it; only its own browser can).

**Players.** A player's id is a slow salted hash (PBKDF2, with a key of the gateway's own) of their
name and password, so the password is stored nowhere. The folder is named by a hash of that id, so
neither the folder nor the log signs anyone in. Five failed sign-ins from one address lock it out
for 5 minutes, and an address can create at most five players every 5 minutes. Players should still
use a password just for this gateway.

**Who gets in.** The play password decides who can play. Ignition's own network settings, or a
reverse proxy, decide who can reach the gateway at all. With the play password on, the game data
(your copy of Quake II), the metrics reports and the speed test are only served to browsers that
have it.

---

## Reverse proxies

It works behind nginx, IIS or a load balancer, on another host name or over HTTPS:

| The proxy should | Why |
|---|---|
| Pass the WebSocket (`/system/quake2-ws`) with its `Upgrade` and `Connection` headers, and allow a minute or more idle | Each play page holds one. The page pings every 2 s, and the gateway itself closes a socket quiet for 3 minutes |
| Pass the browser's `Host` on, port and all (nginx: `$http_host`, not `$host`) | The module refuses POSTs and the WebSocket when their `Origin` isn't the host and port the browser asked for |
| Send `X-Forwarded-Proto: https` when it ends TLS | The module's cookies are then marked `Secure` |

This nginx setup works, with the proxy listed under Trusted Proxies or not (tested with nginx 1.27
in front of a gateway: a single-player game and a deathmatch played through it):

```nginx
map $http_upgrade $connection_upgrade {
    default upgrade;
    ''      close;
}
server {
    listen 80;
    location / {
        proxy_pass http://gateway-host:8088;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection $connection_upgrade;
        proxy_set_header Host $http_host;
        proxy_set_header X-Forwarded-Host $http_host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_read_timeout 300s;
    }
}
```

| nginx's Host | Same-origin POSTs and the WebSocket |
|---|---|
| `$http_host` (above) | Work, listed or not |
| `$host` | `$host` drops the port: works only when the browser uses the default port (tested on 80). On any other port it's 403, listed or not, since a page on another port of the same name is another site |
| Left alone (nginx rewrites it to the gateway's address) | 403, unless the proxy is listed and sends `X-Forwarded-Host` |

`X-Forwarded-Host` is only believed from a listed proxy. Have the proxy set it itself, as above,
rather than pass on one a client sent.

The lockouts go by address, and behind a proxy everyone has the proxy's address. So one person
guessing locks everyone out for 5 minutes. List the proxy under **Trusted Proxies** (Admin
Settings, Connection Log) and the lockouts go by the address it forwards instead. Play passwords,
admin passwords and sign-ins are counted separately, and an admin who reaches the gateway directly
isn't affected.

---

## Metrics and the connection log

Two admin-only pages. Both need the Admin Settings login; anyone else gets a 403 and the login
dialog, and their data won't load from another site's page. While you're logged in, the start
page's stats bar has a [Metrics] link, and Admin Settings links to both.

**Metrics** (`/system/quake2/metrics`) shows usage over time: players and games at once (single
player and matches), the players' frame rates, stalls on the game servers, what the gateway process
and the game servers cost in CPU, heap and garbage collection, maps played and session lengths, for
the last 24 hours, 7 days, 30 days or year. It's on by default and has no settings.

| What | Details |
|---|---|
| Where | `user-lib/quake2/metrics/history/`: `minutes.jsonl`, `quarters.jsonl`, `days.jsonl` and `today.json` |
| Kept | 48 hours by the minute, 30 days by the quarter hour, 2 years by the day. About 1 MB for two full years (measured on two years of made-up readings, not a real gateway), never more than 4 MB (past it, the oldest rows go first) |
| What's in it | Counts only: how many players and games, frame rate histograms, CPU, heap, stalls, each map's games and minutes, session lengths in buckets. No names, no addresses, no per-player rows |
| Frame rates | Each play page sends its frames per second over the game's WebSocket while it shows a level, five seconds at a time. Only a page linked to a game counts |

A player is a play page linked to a game; a game counts once someone has played in it, when it
ends, once on each map it went through. A session is one page in one game, start to finish (a
reload within a minute is the same session).

**The connection log** (`/system/quake2/connections`) lists each game (a play page's connection to a
single-player game or a match, open to close) and each start page visit without a game, newest
first: the time and duration, the name (the sign-in name, or the one typed to join a match;
"Anonymous" otherwise), the address, the browser and OS (shortened from the User-Agent, "Chrome 142
· Windows"), the game and its first and last map. Filters by name, address and date (the last 7
days at first), and [Download CSV] with the same filters.

| Setting (Admin Settings, Connection Log) | Default | What it does |
|---|---|---|
| Keep Connections | 30 days | 7, 30, 90 or 365 days: older days are deleted (checked every 15 seconds). **Off** records nothing new and keeps what's there; the start page's notice goes away |
| [Delete All Now] | | Deletes every recorded connection at once (a second click within 4 seconds confirms) |
| Trusted Proxies | None | Reverse proxies in front of the gateway, by address or range (`10.20.0.5, 10.30.0.0/16`). Only from these is `X-Forwarded-For` believed (every line of it, read from the right past any other trusted proxy); the row then says "via proxy", and the password lockouts count by the forwarded address. Their `X-Forwarded-Host` also passes the same-origin check, port and all ([Reverse proxies](#reverse-proxies)). Anyone else's headers are ignored, since anyone can send them. Addresses only, never names. List only the proxies: see the warning below |

The files are JSON lines, one a day, in `user-lib/quake2/connections/` (`2026-12-02.jsonl`, the
gateway's days), a line when a connection opens and another when it ends. A start page visit counts
as connected until 5 minutes pass without a request from that browser; a play page that reconnects
within a minute stays one connection. Nothing from the log goes into the metrics or the gateway's
log.

**List only the proxies themselves.** Anyone who reaches the gateway from a listed address or
range can say who they are in `X-Forwarded-For`, and the lockouts and the log believe it. So never
list a range that holds players (an office subnet with the proxy in it), and `0.0.0.0/0` and `::/0`
are refused.

The start page needs no password, so the log has limits a script can't push past: 10,000 game
connections and 10,000 start page visits a day (each their own, so visits can't crowd out games),
500 visits a day from one address (an IPv6 address by its /64), and 256 MB for the folder (the
oldest days go first). What's over isn't recorded; Admin Settings and the Connections page say how
many weren't.

**This is personal data.** Addresses with names and times identify people in many jurisdictions
(the GDPR and similar laws), and a workplace's log of who played when is the admin's to justify,
keep no longer than needed, and disclose. The module says so on the start page's footer while it
records ("This gateway records connections (address, time, name) for its admin."), but whether that
notice is enough where you are is your call. Turn it Off in Admin Settings, or delete the folder,
if you don't need it.

---

## Resource Requirements

Short version: the gateway runs the game's rules, not its graphics, so CPU and bandwidth are tiny
and memory is what runs out. Measured on Ignition 8.3.1 in Docker (Java 17, 3 GB heap) on a
32-thread laptop CPU; the method is in [Metrics](building.md#metrics).

**Per game, on the gateway:**

| | CPU (one core = 100%) | Traffic to / from the browser | Memory |
|---|---|---|---|
| In play, fights included | 1–2% | 0.6–1.2 / 1.2–1.3 KB/s | 35 MB |
| Paused | under 1% | none | 35 MB |
| Three-player co-op, fighting | 4–5.5% for the game | 1.6–2.7 / 1 KB/s each | 34 MB |

**Many games** ([load test](#load-test)):

| Players | All games, CPU | Heap | Garbage collection |
|---|---|---|---|
| 8 | 8% of a core | 605 MB | 2 ms pauses, one per 30 s |
| 16 | 16% | 925 MB | 2 ms, one per 30 s |
| 32 | 41% | 1.5 GB | 2.5 ms, one per 20 s |

No game's loop ever fell a server frame (100 ms) behind. The one exception was a 0.4 s gap while
32 games started within 32 seconds.

What that means for a gateway:

- **Memory sets the limit.** Each game adds about 37 MB of heap, on top of about 300 MB for the
  module and the gateway. That's about 70 games in a 3 GB heap, or 18 in Ignition's default 1 GB.
- **Use a 2 GB heap or more**: `wrapper.java.maxmemory=2048` in `data/ignition.conf`, then restart
  the gateway. Preparing the game data runs an engine per thread for a few minutes, and with the
  mission packs the test gateway hit 2.2 GB of its 3 GB. Smaller heaps are untested.
- **Max Games** is 8 by default. Raise it in Admin Settings to what the heap allows.
- **CPU and bandwidth** are 1 to 2% of a core and a few KB/s per player. For comparison,
  ignition-quake's streamed video needs about a core and 15–33 Mbit/s. 32 players took less than
  half a core in all.
- **One-time costs:** preparing the game data at first start (31 s on 16 threads for the base game;
  100 s and 520 MB in all with the mission packs and CTF), and compiling the engine at each start
  (about 0.6 s; a mission pack's when its first game starts).

**Game data to each browser.** About 25 MB before the first map (10 s at 20 Mbit/s), the rest
during play, and nothing on later visits. How much "the rest" is depends on the start page's
Music & Movies setting:

| Music & Movies | Quake II | The Reckoning | Ground Zero |
|---|---|---|---|
| Music only (the default) | 146 MB | 121 MB | 124 MB |
| Music and movies | 220 MB | 186 MB | 196 MB |
| Neither | 101.5 MB | 72.5 MB | 75 MB |

A mission pack needs only the base game's 21 MB core pack besides its own, and its first map needs
30 MB. Games share what they can, so nothing downloads twice. The browser check warns, and names the
setting, when the download would take over 5 minutes. The network sets the pace, not the gateway.

**In the browser.** The GPU draws the game. An integrated Intel UHD ran it at the display's frame
rate, and the software renderer managed 95–133 fps on software graphics. Storage is 150 MB (230 MB
with the movies, 105 MB with neither).

**Over the internet.** Quake II predicts your own movement in the browser, so walking and turning
feel instant at any delay. Everything else (shots, doors, monsters) comes one round trip later,
plus up to 0.1 s. Tested with a delay proxy ([Network latency](building.md#network-latency)):

- **Up to about 100 ms, steady**: no difference from the local network.
- **100 to 200 ms**: single player and co-op play normally, with weapons a round trip late. In
  deathmatch you lead moving targets by your ping, which puts you behind closer players.
- **200 to 500 ms**: single player still moves smoothly but shooting feels late. Deathmatch is poor
  against closer players.
- **Jitter or packet loss** is worse than distance. 100 ms with ±40 ms of jitter made monsters and
  players stutter, while a steady 500 ms was smooth. The WebSocket is TCP, so one lost packet holds
  up the rest. A wired, steady link beats a nearer flaky one.
- **The first visit** is slower from far away, as the packs come one after another: 20 s to the
  first frame at 500 ms, plus the download itself. Later visits use the browser's copy.
- A player on a slow link doesn't slow anyone else down.

---

## Testing in Docker

A throwaway gateway for development and testing. You need Docker, and for the browser tests, Google
Chrome and a JDK (11 or later) on the PATH.

### Test gateway

Three scripts, each as `.ps1` and `.sh`, taking the container name first:

| Script | What it does |
|---|---|
| `setup-ignition-container` | Creates the gateway, installs the newest built module and your game data, commissions it, and waits until the games are ready |
| `deploy-module` | Installs a new build into a running gateway and restarts it |
| `deploy-assets` | Copies the game data in again (used after the module restarts, or at once if the gateway had none) |

```powershell
powershell -ExecutionPolicy Bypass -File scripts\setup-ignition-container.ps1 quake2-test           # Windows
powershell -ExecutionPolicy Bypass -File scripts\setup-ignition-container.ps1 quake2-test -Signed
powershell -ExecutionPolicy Bypass -File scripts\deploy-module.ps1 quake2-test
powershell -ExecutionPolicy Bypass -File scripts\deploy-assets.ps1 quake2-test
```

```bash
scripts/setup-ignition-container.sh quake2-test            # unsigned build; the gateway allows unsigned modules
scripts/setup-ignition-container.sh quake2-test --signed   # signed build; the gateway keeps its default security
scripts/deploy-module.sh quake2-test                       # install a new build and restart
scripts/deploy-assets.sh quake2-test                       # copy the game data in again
```

> **Warning:** `setup-ignition-container` deletes and recreates an existing container of the same
> name, with all its gateway data. It asks you to type the name to confirm; `-Yes` / `-y` skips the
> prompt.

Defaults: port 18090, Ignition 8.3.1, a 3 GB heap, game data from `assets/quake2-data`. Options
are `-Port`, `-Image`, `-Data`, `-Branding`, `-Modl` (a specific build), `-Signed` and `-Heap` (MB),
or the same in lowercase with `--` in bash. The gateway login is `admin` with the password in
`QUAKE2_TEST_ADMIN_PASSWORD` (default `quake2-test-pw`). `deploy-module` keeps the module file name
the gateway first installed, since under another name the gateway reports the module missing.
`docker rm -f <name>` removes the gateway.

### Browser tests

`spike/browser-client/tools/ChromeCheck.java` drives headless Chrome (or Edge) from the start page
through the browser check and download into play, with screenshots and metrics. Options are in
[Metrics](building.md#metrics). `FirefoxCheck.java` next to it does a simpler run in headless
Firefox.

```bash
Q2_CHROME_GPU=1 Q2_CLICK="#spStart" java spike/browser-client/tools/ChromeCheck.java \
  "C:/Program Files/Google/Chrome/Application/chrome.exe" http://localhost:18090/system/quake2 out 20 out/profile
```

### Testing Ignition versions

`test-ignition-versions` sets up a gateway per version, one after another, and smoke-tests the
module like a player would: the start page, health, licenses, a deathmatch, then a real game in
headless Chrome for 20 seconds. It checks the log for module errors, prints a table for the
README's [Compatibility](../README.md#compatibility) section, and deletes each gateway after. A
2027.x version gets the `-ign2027` package (build it with `-Target 2027` or `--target 2027`).

```powershell
powershell -ExecutionPolicy Bypass -File scripts\test-ignition-versions.ps1 8.3.0 8.3.1 2027.2.0-beta2   # Windows
```

```bash
scripts/test-ignition-versions.sh 8.3.0 8.3.1 2027.2.0-beta2
```

Options: `-Port` / `--port` (default 18100), `-Seconds` / `--seconds` (default 20), `-Keep` /
`--keep` (leave the gateways running, each on the next port), `-Modl` / `--modl`, `-Signed` /
`--signed` and `-Chrome` / `--chrome`. Containers are named `quake2-test-<version>`. New images are
about 1.5 GB each to download, and each version takes 4 to 5 minutes, mostly preparing game data.
Good time for a coffee. The smoke test itself is `scripts/lib/SmokeTest.java`, which runs
`ChromeCheck`.

### Load test

`LoadTest` (in `headless-renderer`) plays games on a gateway without browsers. Each player starts a
game the way a browser would (play password included) and plays it with a headless Quake II client
that walks, turns and fires. It samples `/system/quake2/health` and prints averages over the second
half of the run, which is where the numbers in [Resource Requirements](#resource-requirements) come
from.

```bash
cd headless-renderer
java -cp "target/classes;target/lib/*" com.quake2.headless.LoadTest --gateway http://127.0.0.1:18090 \
  --players 16 --seconds 90 [--stagger 1] [--data ../assets/quake2-data] [--play-password PW]
```

Each client takes about a tenth of a core on the testing machine and reads the original paks
(`--data`). Raise the gateway's Max Games first. The games stay until their idle timeout, or end
them from the start page as the admin.
