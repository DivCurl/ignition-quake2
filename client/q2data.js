// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The game data loader (--pre-js). The gateway's game data is a set of packs (.pk3) and a
// manifest saying which packs each map needs. The client starts as soon as the packs for its first
// map are in, and the rest download during play, in campaign order, each mounted as it arrives. At
// a map change the client waits (client/data_gate.c) only if that map's packs aren't in yet.
//
// Every pack is kept in the browser's IndexedDB, so a returning browser downloads nothing.
// IndexedDB, not the Cache API: it also works on plain HTTP at a LAN address, where the Cache API
// and persistent storage are unavailable (they need HTTPS or localhost).
//
// It also measures the loading and the play that follows (Module.q2dataStats) and reports it to
// the gateway: each pack's size, source and timing, the time to the first frame, each map's load
// time and any wait for its data, and the frame rate.
//
// GET <data url>manifest.json:
//   { "version": "...", "start": "base1",
//     "files": [ { "path": "baseq2/pak0.pk3", "size": N, "version": "...", "role": "core", "game": "baseq2" },
//                { "path": "baseq2/pak1.pk3", ..., "role": "map", "map": "base1" }, ... ],
//       (every game's files: baseq2's, and each mission pack's in its own folder, "xatrix/pak0.pk3")
//     "maps": { "base1": [ "baseq2/pak0.pk3", "baseq2/pak1.pk3" ], ... },
//     "music": { "base1": "baseq2/music/track09.ogg", ... },   (the files, role "music")
//     "cinematics": { "base2": [ "baseq2/video/eou1_.cin" ], ... },   (role "cinematic": the
//       movies a map's level exits play; loose files the client finds when the server starts one)
//     "order": [ "base1", "base2", ... ],
//     "games": { "xatrix": { "start": "xswamp", "maps": {...}, "music": {...}, "cinematics": {...},
//                "order": [...] }, ... } }   (a mission pack's maps list baseq2's packs they use too)
// GET <data url>session.json?session=ID (optional): { "map": "the map this session's game is on",
//   "game": "baseq2" or a mission pack's folder, "mode": "single", "coop" or "deathmatch" }
// POST <data url>metrics: Module.q2dataStats as JSON, with "event": "first-frame" (the client
//   drew its first frame), "data-done" (all packs in), and once at the end, "quit" (the game quit
//   from its menu) or "leave" (the page is closing). With Diagnostics on, client/q2diag.js also
//   posts each stall and mark on its own (Module.q2send): { "event": "stall" or "mark", "session",
//   ... }
(function () {
  var dataUrl = window.Q2_DATA_URL || 'data/';
  var DB_NAME = 'q2data', STORE = 'files';
  var present = {};          // path -> true once in the client's file system and mounted
  var manifest = null;
  var gameDir = 'baseq2';    // the game played: baseq2 or a mission pack ("xatrix")
  var g = null;              // its part of the manifest: start, maps, music, cinematics, order
  var named = {};            // the packs its maps' lists name

  // A file of the game played. A mission pack's packs hold copies of the baseq2 files its maps
  // use, but baseq2's core: of baseq2's, it needs only those its maps' lists name (the core).
  // Music and cinematics go by map
  function ofGame(f) {
    if (!f.game || gameDir === 'baseq2') return !f.game || f.game === 'baseq2';
    return f.game === gameDir || (f.game === 'baseq2' && !!named[f.path]);
  }
  // What to download besides the game: the start page's Music & Movies setting (all, music or
  // none). Music and movies switched off are still used when this browser already has them.
  var extras = 'music';
  try { extras = /^(all|music|none)$/.test(localStorage.getItem('q2.extras')) ? localStorage.getItem('q2.extras') : 'music'; } catch (e) { /* default */ }
  function downloads(f) {
    return f.role === 'cinematic' ? extras === 'all' : f.role === 'music' ? extras !== 'none' : true;
  }
  var stats = {
    session: Math.random().toString(36).slice(2, 10),
    // Loading: the first map's packs, then the rest in the background
    firstMap: null, manifestMs: 0, startFiles: 0, startBytes: 0, startSeconds: 0,
    cached: 0, downloaded: 0, bytesDownloaded: 0, backgroundDone: false, backgroundSeconds: 0,
    packs: [],             // { path, bytes, source: network|store, phase: start|background, ttfbMs, ms, mbps }
    // Play: seconds from opening the page to the first frame; each map entered; the frame rate
    firstFrameSeconds: 0,
    maps: [],              // { map, seconds (leaving the last map to drawing this one), waitSeconds }
    fps: { avg: 0, low: 0, min: 0, max: 0, seconds: 0 },
    client: {
      renderer: window.Q2_RENDERER || 'gles3',
      extras: extras,
      userAgent: navigator.userAgent,
      cores: navigator.hardwareConcurrency || 0,
      memoryGB: navigator.deviceMemory || 0,
      connection: navigator.connection ? { type: navigator.connection.effectiveType,
        downlinkMbps: navigator.connection.downlink, rttMs: navigator.connection.rtt } : null
    }
  };
  Module.q2dataStats = stats;

  function openDb() {
    return new Promise(function (resolve, reject) {
      var req = indexedDB.open(DB_NAME, 1);
      req.onupgradeneeded = function () { req.result.createObjectStore(STORE); };
      req.onsuccess = function () { resolve(req.result); };
      req.onerror = function () { reject(req.error); };
    });
  }

  function dbRequest(db, mode, fn) {
    return new Promise(function (resolve, reject) {
      var tx = db.transaction(STORE, mode), result;
      var req = fn(tx.objectStore(STORE));
      if (req) req.onsuccess = function () { result = req.result; };
      tx.oncomplete = function () { resolve(result); };
      tx.onerror = function () { reject(tx.error); };
    });
  }

  function status(text, done, total) {
    if (!Module.setStatus) return;
    if (total) {
      var mb = function (n) { return (n / 1048576).toFixed(0); };
      Module.setStatus(text + ' ' + mb(done) + ' of ' + mb(total) + ' MB (' + Math.floor(done / 1048576) + '/' + Math.max(1, Math.floor(total / 1048576)) + ')');
    } else {
      Module.setStatus(text);
    }
  }

  function round(n, places) {
    var m = Math.pow(10, places || 0);
    return Math.round(n * m) / m;
  }

  // One pack's arrival, for the metrics. The speed is over the whole request: the time to the
  // first byte isn't a reliable split (a throttled or queued response can hold its headers back)
  function record(f, source, phase, t0, ttfb) {
    var ms = performance.now() - t0;
    stats.packs.push({ path: f.path, bytes: f.size, source: source, phase: phase,
      ttfbMs: round(ttfb || 0), ms: round(ms),
      mbps: source === 'network' && ms > 0 ? round(f.size * 8 / 1000 / ms, 1) : 0 });
  }

  // Downloads one file into a buffer of its known size, reporting progress as it streams.
  // Returns the time to the first byte (the response's headers) as well.
  async function download(file, onBytes, priority) {
    var t0 = performance.now();
    var resp = await fetch(dataUrl + file.path, { cache: 'no-store', priority: priority || 'auto' });
    if (!resp.ok) throw new Error('HTTP ' + resp.status + ' for ' + file.path);
    var ttfb = performance.now() - t0;
    var buf = new Uint8Array(file.size), pos = 0;
    var reader = resp.body.getReader();
    for (;;) {
      var r = await reader.read();
      if (r.done) break;
      if (pos + r.value.length > buf.length) throw new Error(file.path + ' is larger than the manifest says');
      buf.set(r.value, pos);
      pos += r.value.length;
      if (onBytes) onBytes(r.value.length);
    }
    if (pos !== buf.length) throw new Error(file.path + ': got ' + pos + ' of ' + buf.length + ' bytes');
    return { data: buf, ttfb: ttfb };
  }

  // A file from the browser store, or null when it isn't there in this version
  async function stored(db, f) {
    if (!db) return null;
    var rec = await dbRequest(db, 'readonly', function (s) { return s.get(f.path); });
    return rec && rec.version === f.version && rec.data && rec.data.byteLength === f.size ? new Uint8Array(rec.data) : null;
  }

  async function store(db, f, data) {
    if (!db) return;
    try {
      await dbRequest(db, 'readwrite', function (s) { s.put({ version: f.version, data: data.buffer }, f.path); });
    } catch (e) {
      console.warn('q2data: could not store ' + f.path + ' (' + e + '); it will be downloaded again next time');
    }
  }

  // A pack from the browser store, or downloaded and stored; recorded for the metrics
  async function fetchPack(db, f, phase, onBytes) {
    var t0 = performance.now();
    var data = await stored(db, f);
    if (data) {
      record(f, 'store', phase, t0, 0);
      stats.cached++;
      return data;
    }
    var got = await download(f, onBytes, phase === 'start' ? 'high' : 'low');
    record(f, 'network', phase, t0, got.ttfb);
    await store(db, f, got.data);
    stats.downloaded++;
    stats.bytesDownloaded += got.data.length;
    return got.data;
  }

  // Puts a pack into the client's file system; mounts it if the engine's file system is already up
  // (before then, the engine finds it when it scans baseq2/ at start-up)
  //
  // A music track (role "music") is a loose file in /baseq2/music/, where the engine looks for its
  // tracks; it is told one has arrived (client/data_gate.c), so it can play it at once if it is the
  // current map's.
  function install(f, data) {
    var FS = Module.FS, path = '/' + f.path;
    FS.mkdirTree(path.substring(0, path.lastIndexOf('/')));
    FS.writeFile(path, data, { canOwn: true });
    present[f.path] = true;
    Module.q2dataInstalls = (Module.q2dataInstalls || 0) + 1;   // for client/q2diag.js
    if (f.role === 'cinematic') return;
    if (f.role === 'music') {
      var m = f.path.match(/track(\d+)\.ogg$/);
      if (m && Module.q2running && Module._q2_music_arrived) Module._q2_music_arrived(g && g.music && g.music[currentMap] === f.path ? 1 : 0);
      return;
    }
    if (Module._q2_fs_ready && Module._q2_fs_ready()) {
      Module.ccall('q2_mount_pack', 'number', ['string'], [path]);
    }
  }

  // Asked by data_gate.c before the client loads a map
  Module.q2dataMapReady = function (map) {
    if (!manifest || !g) return true;
    var need = Object.prototype.hasOwnProperty.call(g.maps, map) ? g.maps[map] : null;
    if (!need) return everything();     // not in the manifest: wait for all of the game's packs
    for (var i = 0; i < need.length; i++) if (!present[need[i]]) return false;
    return true;
  };

  // All the game's packs (music and cinematics don't hold a map back)
  function everything() {
    for (var i = 0; i < manifest.files.length; i++) {
      var f = manifest.files[i];
      if (ofGame(f) && f.role !== 'music' && f.role !== 'cinematic' && !present[f.path]) return false;
    }
    return true;
  }

  // Metrics of play: waits for a map's data, map loads, and the frame rate
  var waitStart = 0, waited = 0;     // the current wait, and waits since the last map was left
  var leftMap = 0;                   // when the client left its last map (0: the page opening)
  var active = false, currentMap = '';

  Module.q2dataWaiting = function (map, waiting) {
    console.log('q2data: ' + (waiting ? 'waiting for ' : 'ready: ') + map);
    if (waiting) {
      waitStart = performance.now();
    } else if (waitStart) {
      waited += (performance.now() - waitStart) / 1000;
      waitStart = 0;
    }
  };

  // From data_gate.c: the client entered (active) or left a map
  Module.q2dataState = function (isActive, map) {
    var now = performance.now();
    active = isActive;
    Module.q2dataInMapSince = isActive ? now : 0;   // for client/q2diag.js
    if (isActive) currentMap = map || '';
    if (!isActive) {
      leftMap = now;
      waited = 0;
      return;
    }
    var seconds = round((now - leftMap) / 1000, 2);
    if (Module.q2savesChanged) Module.q2savesChanged();   // a level change autosaves (client/play.js)
    map = map || 'cinematic';   // a movie between levels has no map
    // The heap in use on entering it: what the engine holds (a leak shows as steady growth)
    var heapMB = Module._q2_heap_used ? round(Module._q2_heap_used() / 1048576, 1) : -1;
    stats.maps.push({ map: map, seconds: seconds, waitSeconds: round(waited, 2), heapMB: heapMB });
    console.log('q2data: in ' + map + ' after ' + seconds + ' s' + (waited ? ' (' + round(waited, 1) + ' s waiting for data)' : ''));
    if (!stats.firstFrameSeconds) {
      stats.firstFrameSeconds = seconds;
      report('first-frame');
    }
  };

  // The frame rate in play, sampled each second while a map is shown and the page is visible
  var fpsSamples = [], lastFrames = -1;
  setInterval(function () {
    if (!Module._q2_frame_count) return;
    var frames = Module._q2_frame_count();
    var counting = active && !document.hidden && lastFrames >= 0;
    if (counting) fpsSamples.push(frames - lastFrames);
    lastFrames = active && !document.hidden ? frames : -1;
    if (!counting || fpsSamples.length === 0) return;
    var sorted = fpsSamples.slice().sort(function (a, b) { return a - b; });
    var sum = fpsSamples.reduce(function (a, b) { return a + b; }, 0);
    stats.fps = { avg: round(sum / fpsSamples.length, 1),
      low: sorted[Math.floor(sorted.length * 0.05)],     // the 5th percentile second
      min: sorted[0], max: sorted[sorted.length - 1], seconds: fpsSamples.length };
  }, 1000);

  // Sends the metrics to the gateway; nothing is lost if it isn't listening. The last report
  // ("quit" or "leave") goes once, as a beacon, which the browser sends even as the page closes
  var finalSent = false;
  function report(event) {
    var last = event === 'leave' || event === 'quit';
    if (last && finalSent) return;
    if (last) finalSent = true;
    stats.event = event;
    // Diagnostics' stall details went one by one (Module.q2send): the summary and marks are enough,
    // and keep the report small enough to send as the page closes
    var detail = stats.stallList;
    delete stats.stallList;
    try { send(stats, last); } finally { if (detail) stats.stallList = detail; }
  }
  function send(obj, beacon) {
    var body = JSON.stringify(obj);
    if (beacon && navigator.sendBeacon
        && navigator.sendBeacon(dataUrl + 'metrics', new Blob([body], { type: 'application/json' }))) return;
    fetch(dataUrl + 'metrics', { method: 'POST', body: body, keepalive: body.length < 60000,
      headers: { 'Content-Type': 'application/json' } }).catch(function () {});
  }
  Module.q2report = report;       // the play page: "quit"
  Module.q2send = function (obj) { obj.session = stats.session; send(obj, false); };   // client/q2diag.js
  addEventListener('pagehide', function () { report('leave'); });

  // The order the rest downloads in: each map's packs, its music track, then the cinematics its
  // exits play, in campaign order (so the first map's track comes first), then anything left
  function backgroundOrder() {
    var seen = {}, list = [], byPath = {};
    var music = g.music || {}, cinematics = g.cinematics || {};
    var add = function (p) { if (p && byPath[p] && !seen[p]) { seen[p] = true; list.push(byPath[p]); } };
    manifest.files.forEach(function (f) { byPath[f.path] = f; });
    g.order.forEach(function (m) {
      (g.maps[m] || []).forEach(add);
      add(music[m]);
      (cinematics[m] || []).forEach(add);
    });
    manifest.files.forEach(function (f) {
      if (!seen[f.path] && ofGame(f) && f.role !== 'music' && f.role !== 'cinematic') { seen[f.path] = true; list.push(f); }
    });
    return list.filter(function (f) { return !present[f.path]; });
  }

  // The session's game: its map and game folder ({} without one)
  async function sessionInfo() {
    if (window.Q2_MAP) return { map: window.Q2_MAP };
    try {
      var r = await fetch(dataUrl + 'session.json' + (window.Q2_SESSION ? '?session=' + encodeURIComponent(window.Q2_SESSION) : ''), { cache: 'no-store' });
      if (r.ok) return await r.json();
    } catch (e) {
      // no session info: the manifest's start map
    }
    return {};
  }

  // Phase 1: the packs the first map needs, then the client starts
  async function loadStart(db) {
    var t0 = performance.now();
    manifest = await (await fetch(dataUrl + 'manifest.json', { cache: 'no-store' })).json();
    stats.manifestMs = round(performance.now() - t0);
    var info = await sessionInfo();
    gameDir = /^[a-z0-9_]{1,16}$/.test(info.game || '') ? info.game : (window.Q2_GAMEDIR || 'baseq2');
    // The client starts in the page's game folder (?gamedir=); an address without the right one
    // (a bookmark, an old link) is fixed before anything downloads
    if (window.Q2_GAME && gameDir !== (window.Q2_GAMEDIR || 'baseq2')) {
      var u = new URL(location.href);
      if (gameDir === 'baseq2') u.searchParams.delete('gamedir'); else u.searchParams.set('gamedir', gameDir);
      location.replace(u.toString());
      return new Promise(function () {});   // the page is going
    }
    g = gameDir === 'baseq2' ? manifest : (manifest.games || {})[gameDir] || manifest;
    Object.keys(g.maps || {}).forEach(function (m) { g.maps[m].forEach(function (p) { named[p] = true; }); });
    Module.q2gamedir = gameDir;
    Module.q2mode = info.mode || 'single';   // single, coop or deathmatch (client/play.js: Leave in a match)
    Module.q2keepsSaves = info.keepsSaves !== false;   // false: an anonymous player's game (client/play.js)
    stats.game = gameDir;
    var map = info.map || g.start;
    stats.firstMap = map;
    var need = (Object.prototype.hasOwnProperty.call(g.maps, map) && g.maps[map]) || manifest.files.filter(ofGame).map(function (f) { return f.path; });
    var files = manifest.files.filter(function (f) { return need.indexOf(f.path) >= 0; });

    var total = files.reduce(function (n, f) { return n + f.size; }, 0), done = 0;
    for (var i = 0; i < files.length; i++) {
      var f = files[i];
      var data = await fetchPack(db, f, 'start', function (n) { done += n; status('Downloading game data...', done, total); });
      if (done) status('Downloading game data...', done, total);
      install(f, data);
    }
    stats.startFiles = files.length;
    stats.startBytes = total;
    stats.startSeconds = round((performance.now() - t0) / 1000, 2);
    console.log('q2data: ' + map + ' ready: ' + files.length + ' packs, ' + (total / 1048576).toFixed(1)
      + ' MB (' + (stats.bytesDownloaded / 1048576).toFixed(1) + ' MB downloaded) in ' + stats.startSeconds + ' s');
  }

  // Phase 2: everything else, one pack at a time, during play
  async function loadRest(db) {
    var t0 = performance.now();
    var rest = backgroundOrder();
    for (var i = 0; i < rest.length; i++) {
      if (downloads(rest[i])) {
        install(rest[i], await fetchPack(db, rest[i], 'background'));
      } else {
        var have = await stored(db, rest[i]);
        if (have) install(rest[i], have);
      }
    }
    // Drop packs the gateway no longer lists (older data versions)
    if (db) {
      var wanted = {};
      manifest.files.forEach(function (f) { wanted[f.path] = true; });
      var keys = await dbRequest(db, 'readonly', function (s) { return s.getAllKeys(); });
      for (i = 0; i < keys.length; i++) {
        if (!wanted[keys[i]]) await dbRequest(db, 'readwrite', function (s) { s.delete(keys[i]); });
      }
    }
    stats.backgroundDone = true;
    stats.backgroundSeconds = round((performance.now() - t0) / 1000, 2);
    console.log('q2data: all game data in (' + (stats.bytesDownloaded / 1048576).toFixed(1) + ' MB downloaded in all), '
      + stats.backgroundSeconds + ' s after start');
    report('data-done');
  }

  // The browser check's results, for the metrics: each check's status and numbers
  function checkSummary(check) {
    var items = {};
    Object.keys(check.results || {}).forEach(function (k) {
      items[k] = { status: check.results[k].status, data: check.results[k].data || null };
    });
    return { verdict: check.verdict, overridden: !!check.overridden, recommended: check.recommended,
             seconds: check.seconds || 0, times: check.times || {}, items: items };
  }

  Module.preRun = Module.preRun || [];
  if (typeof Module.preRun === 'function') Module.preRun = [Module.preRun];
  Module.preRun.push(function () {
    Module.addRunDependency('q2data');
    var db = null;
    // Nothing downloads before the browser check (client/check.js) lets the game go on
    Promise.resolve(Module.q2check).then(function (check) {
      if (check) stats.check = checkSummary(check);
      return openDb();
    }).catch(function (e) {
      console.warn('q2data: no IndexedDB (' + e + '); the data will be downloaded on every visit');
      return null;
    }).then(function (d) {
      db = d;
      if (navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(function () {});
      return loadStart(db).catch(function (e) {
        // The game can't start: the page ends (and closes its connection, freeing its game)
        console.error('q2data: ' + e);
        if (Module.q2dataFailed) Module.q2dataFailed(e.message);
        else status('Could not load the game data: ' + e.message);
        throw null;
      });
    }).then(function () {
      Module.removeRunDependency('q2data');
      return loadRest(db);
    }).catch(function (e) {
      if (e === null) return;   // the start's failure, handled above
      console.error('q2data: ' + e);
      status('Could not load the game data: ' + e.message);
    });
  });
})();
