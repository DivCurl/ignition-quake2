// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The browser check: before the client downloads any game data, tests whether this browser can run
// it well, and shows the results. The game's data loader (client/q2data.js) waits for it.
//
// Each check passes, notes (shown, but doesn't stop the game), warns (the player chooses whether to
// go on) or fails (the game won't run). Without warnings or failures the game starts at once.
// Warnings the player has accepted once aren't asked about again in this browser.
//
//   WebGL 2           a context, the GPU's name, and whether it is a software rasterizer
//   Graphics speed    a short fill test at 1024x768: blended layers of two texture reads each,
//                     about the game's own load (a texture and a lightmap, with overdraw)
//   WebAssembly       the client's own index.wasm compiled: every feature it uses, and the time;
//                     the compiled module is handed to the client (Module.instantiateWasm)
//   Memory            the client's starting heap (256 MB) can be allocated; the device's memory
//   Browser storage   IndexedDB, and room for the game data not yet stored
//   Connection        round trip and download speed to the gateway; the wait before play
//   Client version    the page against the gateway's client build (a stale cache shows here)
//   Mouse, keyboard   pointer lock; keyboard lock (needs HTTPS or localhost)
//   Sound             Web Audio
//
// On the software renderer's page (client/renderer.js) the WebGL checks are notes. On the GLES3 page,
// a weak or software GPU offers the software renderer, and no WebGL 2 at all switches to it.
//
// Page hash options, for tests: #check=skip runs no checks; #check=continue goes on past warnings.
//
// Styled as ignition-quake's pages, in Quake II's olive.
(function () {
  'use strict';

  var GPU_WARN_MS = 12;          // fill test: slower than this per frame warns
  var RTT_WARN_MS = 150;         // round trip: higher warns (play feels laggy)
  var START_WARN_S = 60;         // estimated wait before play: longer warns
  var EXTRAS_WARN_S = 300;       // estimated download of the music and movies: longer warns
  var HEAP_BYTES = 256 * 1048576;

  var CHECKS = [
    ['webgl', 'WebGL 2'], ['gpu', 'Graphics speed'], ['wasm', 'WebAssembly'], ['memory', 'Memory'],
    ['storage', 'Browser storage'], ['network', 'Connection'], ['version', 'Client version'],
    ['input', 'Mouse and keyboard'], ['audio', 'Sound']
  ];

  var CSS = ''
    + '#q2check { position: fixed; inset: 0; z-index: 100; display: flex; align-items: center; justify-content: center; overflow-y: auto; padding: 24px 0;'
    + ' background: rgba(0,0,0,.92); color: #c8c8c8; font-family: "Courier New", monospace; --q2-accent: #8a9a3a; }\n'
    + '#q2check * { box-sizing: border-box; margin: 0; padding: 0; }\n'
    + '#q2check .dialog-box { background: #111; border: 1px solid #4a5420; padding: 30px 34px; width: 100%; max-width: 720px; margin: auto; }\n'
    + '#q2check .d-title { color: var(--q2-accent); font-size: 14px; font-weight: bold; text-transform: uppercase; letter-spacing: 4px; text-align: center; margin-bottom: 14px; }\n'
    + '#q2check .d-text { color: #b4b4b4; font-size: 12px; line-height: 1.5; margin-bottom: 16px; text-align: center; }\n'
    + '#q2check table { width: 100%; border-collapse: collapse; font-size: 12px; }\n'
    + '#q2check th, #q2check td { text-align: left; padding: 6px 8px; border-bottom: 1px solid #222; vertical-align: top; }\n'
    + '#q2check th { color: #888; text-transform: uppercase; letter-spacing: 1px; font-weight: normal; }\n'
    + '#q2check td.nowrap { white-space: nowrap; }\n'
    + '#q2check .pass { color: #88cc88; } #q2check .note { color: #8a8a8a; } #q2check .warn { color: #ff8844; } #q2check .fail { color: #ff6b6b; }\n'
    + '#q2check .running { color: #666; }\n'
    + '#q2check .d-actions { display: flex; align-items: center; justify-content: center; gap: 18px; margin-top: 18px; }\n'
    + '#q2check .btn { background: #2c3311; color: #e6eec4; border: 1px solid var(--q2-accent); font-family: inherit; font-size: 12px; font-weight: bold;'
    + ' text-transform: uppercase; letter-spacing: 3px; padding: 10px 22px; cursor: pointer; }\n'
    + '#q2check .btn:hover { background: var(--q2-accent); color: #fff; }\n'
    + '#q2check .btn-alt { background: #1a1a1a; color: #ddd; border-color: #555; }\n'
    + '#q2check .btn-alt:hover { background: #333; border-color: var(--q2-accent); }\n'
    + '#q2check .d-link { background: none; border: none; color: #9a9a9a; font-family: inherit; font-size: 12px; letter-spacing: 1px; text-transform: uppercase; cursor: pointer; padding: 6px 0; }\n'
    + '#q2check .d-link:hover { color: #ddd; text-decoration: underline; }\n'
    + '#q2check .muted { color: #8a8a8a; font-size: 11px; text-align: center; margin-top: 14px; }\n';

  function now() { return performance.now(); }
  function mb(n) { return (n / 1048576).toFixed(n < 10485760 ? 1 : 0) + ' MB'; }
  function esc(s) {
    return String(s).replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; });
  }

  // ---- The checks. Each returns { status, detail, data } ----

  // WebGL 2 and the fill test share one context
  function graphics() {
    var canvas = document.createElement('canvas');
    canvas.width = 1024;
    canvas.height = 768;
    var gl = canvas.getContext('webgl2', { antialias: false, depth: false, powerPreference: 'high-performance' });
    if (!gl) {
      var none = { status: 'fail', detail: 'Not available. The software renderer is needed (it comes with the renderer choice).' };
      return { webgl: none, gpu: { status: 'fail', detail: 'No WebGL 2 to test.' }, renderer: 'soft' };
    }
    var dbg = gl.getExtension('WEBGL_debug_renderer_info');
    var name = String(gl.getParameter(dbg ? dbg.UNMASKED_RENDERER_WEBGL : gl.RENDERER));
    var software = /swiftshader|llvmpipe|softpipe|software|basic render|microsoft basic/i.test(name);
    var webgl = software
      ? { status: 'warn', detail: 'Drawn by the CPU, not a GPU (' + name + '). The software renderer may run better. Is hardware acceleration off?' }
      : { status: 'pass', detail: name };
    webgl.data = { renderer: name, software: software, maxTexture: gl.getParameter(gl.MAX_TEXTURE_SIZE) };

    var ms = fillTest(gl);
    var gpu;
    if (ms === null) {
      gpu = { status: 'warn', detail: 'The test could not run.' };
    } else {
      var text = ms.toFixed(1) + ' ms per test frame (over ' + GPU_WARN_MS + ' warns)';
      gpu = ms > GPU_WARN_MS
        ? { status: 'warn', detail: text + '. The game may run slowly; the software renderer may run better.' }
        : { status: 'pass', detail: text };
      gpu.data = { msPerFrame: Math.round(ms * 100) / 100 };
    }
    var lose = gl.getExtension('WEBGL_lose_context');
    if (lose) lose.loseContext();
    return { webgl: webgl, gpu: gpu, renderer: software || gpu.status !== 'pass' ? 'soft' : 'gles3' };
  }

  // Milliseconds per frame of 4 blended full-screen layers of 2 texture reads each, waiting for
  // the GPU every frame; the median of 15 frames after 3 to warm up
  function fillTest(gl) {
    try {
      var vs = '#version 300 es\nout vec2 uv;\nvoid main(){vec2 p=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));uv=p;gl_Position=vec4(p*2.0-1.0,0.0,1.0);}';
      var fs = '#version 300 es\nprecision mediump float;\nin vec2 uv;\nuniform sampler2D t;\nuniform float k;\nout vec4 o;\n'
        + 'void main(){vec4 c=vec4(0.0);for(int i=0;i<2;i++){c+=texture(t,uv*(1.0+0.13*float(i))+k);}o=c*0.5;}';
      var prog = gl.createProgram();
      [[gl.VERTEX_SHADER, vs], [gl.FRAGMENT_SHADER, fs]].forEach(function (s) {
        var sh = gl.createShader(s[0]);
        gl.shaderSource(sh, s[1]);
        gl.compileShader(sh);
        gl.attachShader(prog, sh);
      });
      gl.linkProgram(prog);
      if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) return null;
      gl.useProgram(prog);
      var size = 256, pixels = new Uint8Array(size * size * 4);
      for (var i = 0; i < pixels.length; i++) pixels[i] = (i * 2654435761) >>> 24;
      gl.bindTexture(gl.TEXTURE_2D, gl.createTexture());
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, size, size, 0, gl.RGBA, gl.UNSIGNED_BYTE, pixels);
      gl.generateMipmap(gl.TEXTURE_2D);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.REPEAT);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.REPEAT);
      gl.enable(gl.BLEND);
      gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
      gl.viewport(0, 0, 1024, 768);
      var k = gl.getUniformLocation(prog, 'k'), px = new Uint8Array(4), times = [];
      for (var f = 0; f < 18; f++) {
        var t0 = now();
        gl.clear(gl.COLOR_BUFFER_BIT);
        for (var layer = 0; layer < 4; layer++) {
          gl.uniform1f(k, f * 0.01 + layer * 0.1);
          gl.drawArrays(gl.TRIANGLES, 0, 3);
        }
        gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px);   // waits for the GPU
        if (f >= 3) times.push(now() - t0);
      }
      times.sort(function (a, b) { return a - b; });
      return times[times.length >> 1];
    } catch (e) {
      return null;
    }
  }

  // Compiles the client's .wasm (this page's build); the module goes to the client (see install)
  var wasmModule = null;
  function wasmUrl() {
    var name = window.Q2_WASM && window.Q2_WASM.charAt(0) !== '@' ? window.Q2_WASM : 'index.wasm';
    return (window.Module && Module.locateFile) ? Module.locateFile(name, '') : name;
  }
  async function wasm() {
    if (typeof WebAssembly !== 'object') {
      return { status: 'fail', detail: 'Not available in this browser.' };
    }
    var t0 = now();
    try {
      var url = wasmUrl();
      var resp = await fetch(url, { cache: 'no-cache' });
      if (!resp.ok) throw new Error('HTTP ' + resp.status);
      var bytes = await resp.arrayBuffer();
      var t1 = now();
      wasmModule = await WebAssembly.compile(bytes);
      var t2 = now();
      // Bytes that came over the network (0 from the browser's cache), and the download's time from
      // Resource Timing (right even while the graphics test holds the page's thread): the speed
      // test uses them
      var entry = performance.getEntriesByName(new URL(url, location.href).href).pop();
      var transferred = entry && entry.transferSize !== undefined ? entry.transferSize : bytes.byteLength;
      var downloadMs = entry && entry.responseEnd > 0 && entry.requestStart > 0 ? entry.responseEnd - entry.requestStart : t1 - t0;
      return { status: 'pass', detail: 'The client compiled in ' + Math.round(t2 - t1) + ' ms (' + mb(bytes.byteLength)
          + (transferred ? ', downloaded in ' + Math.round(downloadMs) + ' ms)' : ', from the browser\'s cache)'),
        data: { bytes: bytes.byteLength, transferred: transferred, downloadMs: Math.round(downloadMs), compileMs: Math.round(t2 - t1) } };
    } catch (e) {
      return { status: 'fail', detail: 'The client could not be compiled here: ' + e.message + '. A newer browser is needed.' };
    }
  }

  function memory() {
    var data = { deviceGB: navigator.deviceMemory || 0 };
    try {
      new WebAssembly.Memory({ initial: HEAP_BYTES / 65536 });
    } catch (e) {
      return { status: 'fail', detail: 'Could not allocate the client\'s ' + mb(HEAP_BYTES) + ' heap. Close other tabs, or use a 64-bit browser.', data: data };
    }
    if (data.deviceGB && data.deviceGB < 4) {
      return { status: 'warn', detail: 'This device reports ' + data.deviceGB + ' GB of memory; 4 GB or more is recommended.', data: data };
    }
    return { status: 'pass', detail: mb(HEAP_BYTES) + ' heap allocated' + (data.deviceGB ? '; the device reports ' + data.deviceGB + ' GB or more' : ''), data: data };
  }

  // Game data: the manifest, the first map, and what this browser already stores
  async function gameData(dataUrl) {
    var manifest = await (await fetch(dataUrl + 'manifest.json', { cache: 'no-store' })).json();
    var map = window.Q2_MAP || null, game = window.Q2_GAMEDIR || 'baseq2';
    if (!map) {
      try {
        var s = await fetch(dataUrl + 'session.json' + (window.Q2_SESSION ? '?session=' + encodeURIComponent(window.Q2_SESSION) : ''), { cache: 'no-store' });
        if (s.ok) {
          var info = await s.json();
          map = info.map || null;
          if (/^[a-z0-9_]{1,16}$/.test(info.game || '')) game = info.game;
        }
      } catch (e) { /* the manifest's start map */ }
    }
    // The game's part of the manifest (as client/q2data.js picks it), and its files with baseq2's
    var g = game === 'baseq2' ? manifest : (manifest.games || {})[game] || manifest;
    var named = {};
    Object.keys(g.maps || {}).forEach(function (m) { g.maps[m].forEach(function (p) { named[p] = true; }); });
    var ofGame = function (f) {
      if (!f.game || game === 'baseq2') return !f.game || f.game === 'baseq2';
      return f.game === game || (f.game === 'baseq2' && !!named[f.path]);
    };
    map = map || g.start;
    var keys = {};
    var db = await new Promise(function (resolve) {
      if (!window.indexedDB) return resolve(null);
      var req = indexedDB.open('q2data', 1);   // as client/q2data.js opens it
      req.onupgradeneeded = function () { req.result.createObjectStore('files'); };
      req.onsuccess = function () { resolve(req.result); };
      req.onerror = function () { resolve(null); };
    });
    if (db) {
      var all = await new Promise(function (resolve) {
        var r = db.transaction('files', 'readonly').objectStore('files').getAllKeys();
        r.onsuccess = function () { resolve(r.result); };
        r.onerror = function () { resolve([]); };
      });
      all.forEach(function (k) { keys[k] = true; });
      db.close();
    }
    var need = g.maps[map] || manifest.files.filter(ofGame).map(function (f) { return f.path; });
    // Music and movies the start page's Music & Movies setting leaves out aren't downloaded
    var extras = 'music';
    try { extras = /^(all|music|none)$/.test(localStorage.getItem('q2.extras')) ? localStorage.getItem('q2.extras') : 'music'; } catch (e) { /* default */ }
    // The game's music and movies: those its maps play (another game's aren't fetched)
    var used = {};
    Object.keys(g.music || {}).forEach(function (m) { used[g.music[m]] = true; });
    Object.keys(g.cinematics || {}).forEach(function (m) { g.cinematics[m].forEach(function (c) { used[c] = true; }); });
    var skipped = function (f) {
      if (f.role === 'music' || f.role === 'cinematic') {
        if (!used[f.path]) return true;
        return f.role === 'cinematic' ? extras !== 'all' : extras === 'none';
      }
      return !ofGame(f);
    };
    var startBytes = 0, startMissing = 0, totalMissing = 0, total = 0, extrasMissing = 0;
    manifest.files.forEach(function (f) {
      if (skipped(f)) return;
      total += f.size;
      if (!keys[f.path]) totalMissing += f.size;
      if (!keys[f.path] && (f.role === 'music' || f.role === 'cinematic')) extrasMissing += f.size;
      if (need.indexOf(f.path) >= 0) {
        startBytes += f.size;
        if (!keys[f.path]) startMissing += f.size;
      }
    });
    return { map: map, db: !!db, total: total, totalMissing: totalMissing, startBytes: startBytes, startMissing: startMissing,
             extras: extras, extrasMissing: extrasMissing };
  }

  async function storage(data) {
    if (!data.db) {
      return { status: 'warn', detail: 'IndexedDB is unavailable (a private window?). The game data (' + mb(data.total) + ') will download on every visit.' };
    }
    if (!data.totalMissing) {
      return { status: 'pass', detail: 'All the game data (' + mb(data.total) + ') is stored in this browser' };
    }
    if (navigator.storage && navigator.storage.estimate) {
      var est = await navigator.storage.estimate();
      var free = (est.quota || 0) - (est.usage || 0);
      var d = { freeBytes: free, missingBytes: data.totalMissing };
      if (free < data.totalMissing) {
        return { status: 'warn', detail: 'Room for ' + mb(free) + ' of the ' + mb(data.totalMissing) + ' still to store; the rest will download again on later visits.', data: d };
      }
      return { status: 'pass', detail: mb(data.totalMissing) + ' to store, ' + mb(free) + ' available', data: d };
    }
    return { status: 'note', detail: mb(data.totalMissing) + ' to store; this browser doesn\'t report its free space.' };
  }

  // Round trip to the gateway, and the download speed when there is game data to download: from
  // the client's own index.wasm when it came over the network, or else a probe download
  async function network(dataUrl, data, wasmData) {
    var rtts = [];
    for (var i = 0; i < 5; i++) {
      var t0 = now();
      var r = await fetch(dataUrl + 'probe?bytes=0', { cache: 'no-store' });
      await r.arrayBuffer();
      rtts.push(now() - t0);
    }
    rtts.sort(function (a, b) { return a - b; });
    var rtt = rtts[2];
    var d = { rttMs: Math.round(rtt), startMissingBytes: data.startMissing };
    if (!data.totalMissing) {
      return rtt > RTT_WARN_MS
        ? { status: 'warn', detail: Math.round(rtt) + ' ms round trip: play may feel laggy.', data: d }
        : { status: 'pass', detail: Math.round(rtt) + ' ms round trip; all the game data is stored.', data: d };
    }
    var mbps = 0, source = 'probe';
    if (wasmData && wasmData.transferred >= 524288 && wasmData.downloadMs > rtt) {
      mbps = wasmData.transferred * 8 / 1000 / (wasmData.downloadMs - rtt);
      source = 'client';
    } else {
      var size = 262144;
      for (var pass = 0; pass < 2; pass++) {
        var t1 = now();
        var resp = await fetch(dataUrl + 'probe?bytes=' + size, { cache: 'no-store' });
        var got = (await resp.arrayBuffer()).byteLength;
        var ms = Math.max(1, now() - t1 - rtt);
        mbps = got * 8 / 1000 / ms;
        if (ms > 250) break;      // long enough to trust
        size = 2097152;
      }
    }
    var startS = data.startMissing ? data.startMissing * 8 / 1e6 / mbps : 0;
    d.mbps = Math.round(mbps * 10) / 10;
    d.speedFrom = source;
    d.startSeconds = Math.round(startS);
    var text = Math.round(rtt) + ' ms round trip, ' + d.mbps + ' Mbit/s. '
      + (data.startMissing ? data.map + ' needs ' + mb(data.startMissing) + ' first: about ' + Math.max(1, Math.round(startS)) + ' s before play.'
                           : data.map + '\'s data is already stored; the rest downloads during play.');
    // On a slow link, the music and movies still to download take long: say how to leave them out
    var extrasS = data.extrasMissing * 8 / 1e6 / mbps;
    d.extrasSeconds = Math.round(extrasS);
    var lighter = extrasS > EXTRAS_WARN_S
      ? ' The ' + (data.extras === 'all' ? 'music and movies' : 'music') + ' (' + mb(data.extrasMissing) + ') take about '
        + Math.round(extrasS / 60) + ' min more; the start page\'s Music & Movies setting can leave '
        + (data.extras === 'all' ? 'them' : 'it') + ' out.'
      : '';
    if (rtt > RTT_WARN_MS) return { status: 'warn', detail: text + ' The round trip is high; play may feel laggy.' + lighter, data: d };
    if (startS > START_WARN_S) return { status: 'warn', detail: text + ' A long wait; later visits start from the stored data.' + lighter, data: d };
    if (lighter) return { status: 'warn', detail: text + lighter, data: d };
    return { status: 'pass', detail: text, data: d };
  }

  async function version() {
    var mine = window.Q2_CLIENT_BUILD;
    if (!mine || mine.charAt(0) === '@') return { status: 'note', detail: 'This page has no build stamp (a development build).' };
    var r = await fetch('build.json', { cache: 'no-store' });
    var builds = r.ok ? await r.json() : {};
    var theirs = builds[window.Q2_RENDERER || 'gles3'] || null;
    if (theirs && theirs !== mine) {
      return { status: 'fail', detail: 'This page (' + mine + ') is older than the gateway\'s client (' + theirs + '). Reload the page.', data: { page: mine, gateway: theirs } };
    }
    return { status: 'pass', detail: 'Build ' + mine, data: { page: mine } };
  }

  function input() {
    var pointer = 'requestPointerLock' in Element.prototype;
    var keyboard = !!(navigator.keyboard && navigator.keyboard.lock) && window.isSecureContext;
    var d = { pointerLock: pointer, keyboardLock: keyboard };
    if (!pointer) return { status: 'warn', detail: 'No pointer lock: mouse look won\'t work.', data: d };
    if (!keyboard) return { status: 'note', detail: 'Pointer lock works. No keyboard lock (it needs HTTPS or localhost, in Chrome or Edge): Esc also leaves fullscreen.', data: d };
    return { status: 'pass', detail: 'Pointer lock and keyboard lock', data: d };
  }

  function audio() {
    var ok = !!(window.AudioContext || window.webkitAudioContext);
    return ok ? { status: 'pass', detail: 'Web Audio (starts at the first click or key)' }
              : { status: 'note', detail: 'No Web Audio: the game will be silent.' };
  }

  // ---- Running and showing the checks ----

  function render(box, results, done) {
    var rows = CHECKS.map(function (c) {
      var r = results[c[0]];
      var status = r ? r.status : 'running';
      return '<tr><td class="nowrap">' + esc(c[1]) + '</td><td class="nowrap ' + status + '">'
        + (r ? status.toUpperCase() : '...') + '</td><td>' + (r ? esc(r.detail) : '') + '</td></tr>';
    }).join('');
    box.querySelector('tbody').innerHTML = rows;
    if (!done) return;
    var verdict = done.verdict, text = box.querySelector('.d-text');
    text.innerHTML = verdict === 'fail' ? '<span class="fail">This browser can\'t run the game as it is.</span>'
      : '<span class="warn">The game may not run well in this browser.</span>';
  }

  function verdictOf(results) {
    var v = 'pass';
    Object.keys(results).forEach(function (k) {
      var s = results[k].status;
      if (s === 'fail') v = 'fail';
      else if (s === 'warn' && v !== 'fail') v = 'warn';
    });
    return v;
  }

  // Runs the checks; resolves with the results when the game may go on
  async function run(opts) {
    var dataUrl = opts.dataUrl || window.Q2_DATA_URL || 'data/';
    var mode = (location.hash.match(/check=(\w+)/) || [])[1];
    if (mode === 'skip') return { verdict: 'skipped', results: {}, recommended: null };

    var style = document.createElement('style');
    style.textContent = CSS;
    document.head.appendChild(style);
    var overlay = document.createElement('div');
    overlay.id = 'q2check';
    overlay.innerHTML = '<div class="dialog-box"><div class="d-title">Browser Check</div>'
      + '<div class="d-text">Checking this browser before the game starts...</div>'
      + '<table><thead><tr><th>Check</th><th>Result</th><th>Detail</th></tr></thead><tbody></tbody></table>'
      + '<div class="d-actions"></div></div>';
    document.body.appendChild(overlay);
    var box = overlay.firstChild, results = {};
    var t0 = now(), times = {};
    function set(id, r) { results[id] = r; render(box, results); }
    // Runs one check, timing it (for the metrics)
    async function guard(id, fn) {
      var t = now();
      try { set(id, await fn()); } catch (e) { set(id, { status: 'warn', detail: 'The check failed: ' + e.message }); }
      times[id] = Math.round(now() - t);
    }

    // The client's download and compile run alongside the other checks; it finishes before the
    // connection check, which uses its download as the speed sample
    var wasmCheck = guard('wasm', wasm);
    var tg = now(), g = graphics();
    times.graphics = Math.round(now() - tg);
    var soft = window.Q2_RENDERER === 'soft';
    if (soft) {
      // The software renderer doesn't need them: notes, and a hint when the GPU would do better
      var good = g.webgl.status === 'pass' && g.gpu.status === 'pass';
      g.webgl = { status: 'note', data: g.webgl.data, detail: g.webgl.status === 'fail' ? 'Not available; the software renderer doesn\'t need it.'
        : g.webgl.detail + (good ? '. The OpenGL renderer would likely run better here (Video menu).' : '') };
      g.gpu = { status: 'note', data: g.gpu.data, detail: g.gpu.detail.replace('. The game may run slowly; the software renderer may run better.', '.') };
    } else if (g.webgl.status === 'fail' && window.Q2Renderer) {
      // Without WebGL 2 only the software renderer can run
      g.webgl.detail = 'Not available: switching to the software renderer...';
      set('webgl', g.webgl);
      window.Q2Renderer.choose('soft');
      return new Promise(function () {});
    }
    set('webgl', g.webgl);
    set('gpu', g.gpu);
    await guard('memory', memory);
    await guard('input', input);
    await guard('audio', audio);
    await guard('version', version);
    await wasmCheck;
    var data = null;
    try {
      data = await gameData(dataUrl);
    } catch (e) {
      set('network', { status: 'fail', detail: 'The gateway\'s game data can\'t be reached: ' + e.message });
      set('storage', { status: 'warn', detail: 'Not checked (no game data).' });
    }
    if (data) {
      await guard('storage', function () { return storage(data); });
      await guard('network', function () { return network(dataUrl, data, results.wasm && results.wasm.data); });
    }

    var verdict = verdictOf(results);
    var out = { verdict: verdict, results: results, recommended: g.renderer, seconds: Math.round((now() - t0) / 10) / 100, times: times };
    var signature = CHECKS.map(function (c) { return c[0] + ':' + results[c[0]].status; }).join(',');
    var accepted = false;
    try { accepted = localStorage.getItem('q2check.accepted') === signature; } catch (e) { /* no storage */ }
    if (verdict === 'pass' || (verdict === 'warn' && (accepted || mode === 'continue'))) {
      overlay.remove();
      return out;
    }

    // Warnings or failures: the player decides
    render(box, results, out);
    var actions = box.querySelector('.d-actions');
    await new Promise(function (resolve) {
      var offerSoft = !soft && g.renderer === 'soft' && window.Q2Renderer;
      if (verdict === 'warn') {
        actions.innerHTML = '<button class="btn">Continue</button>'
          + (offerSoft ? '<button class="btn btn-alt" id="q2soft">Software Renderer</button>' : '');
        if (offerSoft) box.querySelector('#q2soft').onclick = function () { window.Q2Renderer.choose('soft'); };
        box.insertAdjacentHTML('beforeend', '<div class="muted">This browser won\'t be asked again unless the results change.</div>');
        actions.querySelector('.btn').onclick = function () {
          try { localStorage.setItem('q2check.accepted', signature); } catch (e) { /* no storage */ }
          resolve();
        };
      } else {
        actions.innerHTML = '<button class="btn">Reload</button><button class="d-link">Try anyway</button>';
        actions.querySelector('.btn').onclick = function () { location.reload(); };
        actions.querySelector('.d-link').onclick = resolve;
      }
    });
    out.overridden = true;
    overlay.remove();
    return out;
  }

  // Starts the check and hooks it into the client: the data loader waits for Module.q2check, and
  // the client instantiates the module the check compiled. Call before the client's script loads.
  function install(Module, opts) {
    Module.q2check = run(opts || {}).then(function (r) {
      Module.q2checkResult = r;
      return r;
    });
    Module.instantiateWasm = function (imports, done) {
      Module.q2check.then(async function () {
        var mod = wasmModule;
        if (!mod) {
          mod = await WebAssembly.compileStreaming(fetch(wasmUrl()));
        }
        done(await WebAssembly.instantiate(mod, imports));
      }).catch(function (e) {
        console.error('check: could not instantiate the client: ' + e);
      });
      return {};
    };
  }

  window.Q2Check = { run: run, install: install };
})();
