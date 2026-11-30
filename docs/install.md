# Installing Ignition Quake II

[← Back to the README](../README.md)

Installing a release download takes about ten minutes, most of it copying game data. Building from
source instead? See [building.md](building.md). Once it's running, [deployment.md](deployment.md)
has the rest.

- [What you need](#what-you-need)
- [1. Choose the module](#1-choose-the-module)
- [2. Copy your game data](#2-copy-your-game-data)
- [3. Install the module](#3-install-the-module)
- [4. Finish setup](#4-finish-setup)
- [More](#more)

---

## What you need

- An Ignition gateway, 8.3.0 or later or 2027.2 or later, and access to its Gateway Config pages
  (the tested versions are under Compatibility in the README)
- **Your own copy of Quake II.** No game data is included. Any 3.20 install works (Steam, GOG or
  CD). The mission packs (The Reckoning, Ground Zero), ThreeWave CTF, the music and the cinematics
  are all optional
- A gateway heap of 2 GB or more: `wrapper.java.maxmemory=2048` in the Ignition install folder's
  `data/ignition.conf`, then restart the gateway (see
  [Resource Requirements](deployment.md#resource-requirements))
- Browsers with WebGL 2 (others get the software renderer) and about 150 MB of room for the game
  data

---

## 1. Choose the module

| Gateway | File |
|---|---|
| Ignition 8.3 | `quake2-perspective-vX.Y.Z.BUILD-signed.modl` |
| Ignition 2027.2 or later | `quake2-perspective-vX.Y.Z.BUILD-ign2027-signed.modl` |

To check a download against the release's `SHA256SUMS.txt`:

```powershell
Get-FileHash quake2-perspective-*.modl -Algorithm SHA256      # Windows
```
```bash
sha256sum -c SHA256SUMS.txt --ignore-missing                   # Linux, macOS (shasum -a 256)
```

---

## 2. Copy your game data

The setup zip's `import-game-data` script copies what the module needs from your Quake II folder
into the gateway's `user-lib/quake2/`. Unzip the setup zip on the gateway machine and run it from
there (on Windows, in a PowerShell run as administrator, since it writes under `C:\Program Files`):

```powershell
powershell -ExecutionPolicy Bypass -File scripts\import-game-data.ps1 "C:\Games\Quake 2" "C:\Program Files\Inductive Automation\Ignition\user-lib\quake2"
```
```bash
bash scripts/import-game-data.sh ~/quake2 /usr/local/bin/ignition/user-lib/quake2
```

Swap in your own Quake II and Ignition folders. Gateway on another machine? Leave out the second
argument; the data lands in `assets/quake2-data/` next to the scripts, and you copy that folder's
contents to the gateway's `user-lib/quake2/`.

Steps 2 and 3 can go in either order: the module waits for its data. Data added after the module
has built its packs (a mission pack you found later, say) is picked up at the next gateway restart.

---

## 3. Install the module

1. **Gateway Config → Modules → Install or Upgrade Module**, and choose the `.modl`.
2. The module is signed with a self-signed certificate (I'm one person, not a certificate
   authority), so the gateway asks you to review and accept it. The release notes have its SHA-256
   fingerprint to compare.

Upgrading is the same: install the newer `.modl`. Settings, signed-in players' saves and the game
data are kept. Running games end with the restart, and an anonymous player's saves go with them.
Coming from 0.9.0? Its named players' saves don't carry over: delete the folders in
`user-lib/quake2-players/` that have no `player.properties`.

---

## 4. Finish setup

1. Open `http://<gateway>:8088/system/quake2`.
2. The first visit asks you to set a master password, using a **setup code** from the gateway log
   (the gateway's web interface, or `logs/wrapper.log` in the Ignition folder; search for "setup
   code"). The master password opens Admin Settings: an optional play password, how many games
   at once, the idle timeout, player storage, and how long signed-in players' saves are kept (7
   days by default).
3. On its first start the module prepares the game data for browsers: about half a minute for the
   base game on a fast gateway, a couple of minutes with the mission packs. The start page says
   "Getting ready" meanwhile. Good time for coffee.
4. Pick a game and press **Start Game**. The first visit downloads about 25 MB, then the rest
   while you play.

---

## More

- [deployment.md](deployment.md): access and passwords, file locations, resource requirements,
  playing, multiplayer
- [Compatibility](../README.md#compatibility): the Ignition versions, browsers and GPUs tested
- `/system/quake2/licenses` on the gateway: the licenses of the module and what it includes
