// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
// The pointer lock and file export callbacks (captureMouse, _attemptPointerLock, _lockPointerOnKey,
// exportFile) are adapted from Qwasm2's page shell: Copyright (C) 2024-2026 Gregory Maynard-Hoare,
// GNU General Public License v2 or later.
//
// The play page (client/web/shell.html): sets up the client (Emscripten's Module), sizes the game to
// fill the page, and runs the bar above it, in ignition-quake's play page style.
//
//   ?game=ID       the game on the gateway (started from the start page); without it, the query is
//                  the engine's own arguments (the stand-alone harness: ?+connect&10.0.0.1)
//
// The player's settings come from the start page (kept in this browser): q2.name (the signed-in
// player's name, or Name in Matches: static/start.js), q2.resolution ("native" or WxH) and q2.renderer (which page is loaded: client/renderer.js);
// q2.extras and q2.diag are client/q2data.js's and client/q2diag.js's.
//
// Size: OpenGL at "native" renders at the game area's own pixel size (widescreen included) and
// follows window resizes and fullscreen; the software renderer at "native" renders at half that
// size, each pixel shown 2x2. A set resolution is scaled to fill the area, keeping its shape, with
// crisp pixels.
(function () {
  'use strict';

  var $ = function (id) { return document.getElementById(id); };
  var load = function (k, d) { try { var v = localStorage.getItem(k); return v === null ? d : v; } catch (e) { return d; } };
  var store = function (k, v) { try { localStorage.setItem(k, v); } catch (e) { /* this visit only */ } };

  // The tab keeps the page's own title ("Ignition Quake II"): the engine names its window ("Yamagi
  // Quake II 8.70 - OpenGL ES 3.0"), which Emscripten writes to document.title
  (function () {
    var title = document.title;
    try {
      Object.defineProperty(document, 'title', { configurable: true, get: function () { return title; }, set: function () {} });
    } catch (e) { /* the engine's title shows in the tab */ }
  })();

  // The browser may refuse the mouse (just after Esc, or when not asked from a click or key), and
  // the next click or key asks again. Every request has its refusal caught here, so none lands in
  // the console as an unhandled error
  (function () {
    var c = $('canvas'), lock = c.requestPointerLock;
    if (!lock) return;
    c.requestPointerLock = function () {
      var p = lock.apply(this, arguments);
      if (p && p.catch) p.catch(function () {});
      return p;
    };
  })();

  var renderer = window.Q2_RENDERER === 'soft' ? 'soft' : 'gles3';
  var game = window.Q2_GAME || null;
  var resolution = load('q2.resolution', 'native');
  if (!/^(native|\d{3,4}x\d{3,4})$/.test(resolution)) resolution = 'native';
  var name = (load('q2.name', '') || '').replace(/[^A-Za-z0-9 _.-]/g, '').slice(0, 15).trim();
  var dpr = Math.min(window.devicePixelRatio || 1, 2);

  // Quake II's own defaults (default.cfg) with WASD and mouse buttons on top. Yamagi runs yq2.cfg
  // after default.cfg and before the player's own config.cfg, so their changes still win.
  var DEFAULTS = [
    '// The browser client\'s defaults (client/play.js): WASD and mouse buttons on top of default.cfg',
    'bind w +forward', 'bind s +back', 'bind a +moveleft', 'bind d +moveright',
    'bind c +movedown', 'bind SPACE +moveup', 'bind MOUSE2 +moveup', 'bind DEL +lookdown',
    'bind MWHEELUP weapprev', 'bind MWHEELDOWN weapnext', 'set freelook 1', ''
  ].join('\n');

  // ---- Size ----

  function stageSize() {
    var r = $('stage').getBoundingClientRect();
    return [Math.max(320, Math.floor(r.width)), Math.max(240, Math.floor(r.height))];
  }

  // The size the engine renders at
  function renderSize() {
    if (resolution !== 'native') return resolution.split('x').map(Number);
    var s = stageSize();
    if (renderer === 'soft') return [Math.floor(s[0] / 2 / 8) * 8, Math.floor(s[1] / 2 / 2) * 2];
    return [Math.floor(s[0] * dpr / 2) * 2, Math.floor(s[1] * dpr / 2) * 2];
  }

  // Places the canvas: the largest box of its shape that fits, centered (the whole area at native)
  function fit() {
    var c = $('canvas'), s = stageSize();
    var cw = c.width || 640, ch = c.height || 480;
    var scale = Math.min(s[0] / cw, s[1] / ch);
    var w = Math.round(cw * scale), h = Math.round(ch * scale);
    c.style.setProperty('width', w + 'px', 'important');
    c.style.setProperty('height', h + 'px', 'important');
    c.style.left = Math.floor((s[0] - w) / 2) + 'px';
    c.style.top = Math.floor((s[1] - h) / 2) + 'px';
    // Crisp pixels when scaled up (software, set sizes); smooth at native OpenGL
    c.style.imageRendering = (renderer === 'gles3' && resolution === 'native') ? 'auto' : 'pixelated';
  }

  // At native size, a new window size is a new render size: the engine restarts its video
  var resizeTimer = 0;
  function resized() {
    fit();
    clearTimeout(resizeTimer);
    resizeTimer = setTimeout(function () {
      if (resolution !== 'native' || !Module.q2running || Module.q2ended || !Module._q2_cmd) return;
      var want = renderSize(), c = $('canvas');
      if (Math.abs(want[0] - c.width) > 2 || Math.abs(want[1] - c.height) > 2) {
        Module.q2vidRestartAt = performance.now();   // client/q2diag.js: a stall then is the restart
        Module.ccall('q2_cmd', null, ['string'], ['r_customwidth ' + want[0] + '; r_customheight ' + want[1] + '; vid_restart']);
      }
    }, 400);
  }
  window.addEventListener('resize', resized);
  document.addEventListener('fullscreenchange', function () {
    $('fullscreen').textContent = document.fullscreenElement ? '[Exit Fullscreen]' : '[Fullscreen]';
    if (!document.fullscreenElement && navigator.keyboard && navigator.keyboard.unlock) navigator.keyboard.unlock();
    resized();
  });

  // ---- Back to the start page ----

  // The start page opens games in a tab of their own ("quake2-game") and stays open: from that
  // tab, Back (and Leave, and the links on the end-of-game messages) closes it, back to the start
  // page; the game pauses as the page goes. Opened any other way, Back goes to the start page here.
  var leaving = false;
  function backToStart() {
    // Leaving a match: the game's own disconnect first, so the server frees the player's slot (and
    // their body) at once rather than after its minute's timeout; then the page goes
    if (!leaving && Module.q2mode && Module.q2mode !== 'single' && Module.q2running && !Module.q2ended && Module._q2_cmd) {
      leaving = true;
      try { Module.ccall('q2_cmd', null, ['string'], ['disconnect']); } catch (e) { /* going anyway */ }
      setTimeout(backToStart, 300);
      return;
    }
    if (window.name === 'quake2-game' && window.opener && !window.opener.closed) {
      try { window.opener.focus(); } catch (e) { /* another site's page: leave it */ }
      window.close();
      // Still open (the browser refused): go to the start page here instead
      setTimeout(function () { location.href = '/system/quake2/'; }, 300);
      return;
    }
    location.href = '/system/quake2/';
  }
  // After a quit from the game's menu: back to the start page in a few seconds (the game tab
  // closes), unless the player chooses to stay (to reload, say)
  function closeSoon() {
    var left = 5, timer;
    var note = document.createElement('span'), label = document.createElement('span'), stay = document.createElement('a');
    stay.href = '';
    stay.textContent = 'Stay on this page';
    stay.addEventListener('click', function (e) {
      e.preventDefault();
      clearInterval(timer);
      note.remove();
    });
    note.appendChild(label);
    note.appendChild(document.createTextNode('  '));
    note.appendChild(stay);
    $('ended').appendChild(note);
    var show = function () {
      var closes = window.name === 'quake2-game' && window.opener && !window.opener.closed;
      label.textContent = (closes ? 'Closing this tab in ' : 'Back to the start page in ') + left + ' s.';
    };
    show();
    timer = setInterval(function () {
      if (--left > 0) {
        show();
        return;
      }
      clearInterval(timer);
      backToStart();
    }, 1000);
  }
  document.addEventListener('click', function (e) {
    var a = e.target && e.target.closest ? e.target.closest('a[href="../"]') : null;
    if (!a) return;
    e.preventDefault();
    backToStart();
  });

  // ---- Overlays ----

  function loading(text, done, total) {
    $('loading').style.display = text ? 'flex' : 'none';
    $('loadingText').textContent = text || '';
    var bar = $('loadingBar');
    bar.style.visibility = total ? 'visible' : 'hidden';
    if (total) bar.firstChild.style.width = Math.min(100, 100 * done / total) + '%';
  }

  // The page is done with the game: its connection closes too, so the gateway frees the player's
  // place (a match lists them no longer, and a game with no page ends when idle) rather than keep
  // it while this tab stays open. A reload connects again
  function ended(title, text, reload) {
    Module.q2ended = true;   // before the close: its own notice (q2wsClosed) must not replace this one
    try {
      if (Module.q2ws && Module.q2ws.readyState <= 1) Module.q2ws.close(1000, 'page ended');
    } catch (e) { /* closed already */ }
    // The engine's loop stops too: a page that is done doesn't go on drawing (client/q2pace.js)
    if (Module.q2stopLoop) Module.q2stopLoop();
    $('loading').style.display = 'none';
    $('endedTitle').textContent = title;
    $('endedText').textContent = text || '';
    $('endedReload').style.display = reload ? 'inline' : 'none';
    $('ended').style.display = 'flex';
    if (document.pointerLockElement) document.exitPointerLock();
  }

  // ---- The client ----

  var args = [];
  if (game) {
    args = ['+connect', '10.0.0.1'];
    // A mission pack's game folder (?gamedir=): its data and saves, as the server's
    if (window.Q2_GAMEDIR && window.Q2_GAMEDIR !== 'baseq2') args = ['+set', 'game', window.Q2_GAMEDIR].concat(args);
  } else if (location.search.length > 1) {
    args = location.search.substr(1).split('&').map(decodeURIComponent);
  }
  var size = renderSize();
  args = args.concat(['+set', 'vid_fullscreen', '0', '+set', 'r_mode', '-1',
    '+set', 'r_customwidth', String(size[0]), '+set', 'r_customheight', String(size[1])]);
  if (name) args = args.concat(['+set', 'name', name]);
  args = args.concat(['+set', 'vid_renderer', renderer]);

  var output = [];
  var Module = window.Module = {
    arguments: args,
    canvas: (function () {
      var c = $('canvas');
      c.addEventListener('webglcontextlost', function (e) {
        e.preventDefault();
        Module.q2ended = true;   // the page is done (the mouse hint, the watchdog)
        ended('Graphics reset', 'The browser reset its graphics (WebGL context lost). Reload to carry on where you were.', true);
      }, false);
      return c;
    })(),
    print: function (text) {
      if (arguments.length > 1) text = Array.prototype.slice.call(arguments).join(' ');
      console.log(text);
      output.push(text);
      if (output.length > 400) output.shift();
      Module.q2printCount = (Module.q2printCount || 0) + 1;   // client/q2diag.js: what a long frame printed
      Module.q2lastPrint = text;
    },
    printErr: function (text) { console.warn(text); },
    onRuntimeInitialized: function () { Module.q2running = true; },
    // Emscripten's and the data loader's progress: "text (done/total)"
    setStatus: function (text) {
      if (Module.q2ended) return;
      var m = text && text.match(/([^(]+)\((\d+(\.\d+)?)\/(\d+)\)/);
      if (m) loading(m[1].trim(), parseInt(m[2], 10), parseInt(m[4], 10));
      else loading(text);
    },
    totalDependencies: 0,
    monitorRunDependencies: function (left) {
      Module.totalDependencies = Math.max(Module.totalDependencies, left);
      if (left) loading('Preparing...');
    },
    // The engine is up (hide), or has shut down (show its console: on an error, softExit keeps it)
    hideConsole: function () { fit(); $('canvas').focus(); },
    showConsole: function () {
      $('console').textContent = output.join('\n');
      $('console').style.display = 'block';
      $('console').scrollTop = $('console').scrollHeight;
    },
    winResized: fit,
    // The engine has stopped: 0, quit from its menu (the message, not the console); else an error
    // (its console stays over the message). The session's last report goes now
    softExit: function (status) {
      // The engine has shut down and freed its state: nothing may write its config now (its
      // binds are gone, and the config it saved as it shut down would be overwritten)
      Module.q2running = false;
      if (Module.q2ended) return;   // the page had ended already (a graphics reset, say): its message stays
      if (Module.q2dataStats) Module.q2dataStats.exitCode = status;
      if (Module.q2report) Module.q2report('quit');
      if (!status) $('console').style.display = 'none';
      // An error of the browser's engine (not a quit): the game on the gateway is fine, so a reload
      // carries on, for an anonymous player too. The console stays over the message, saying why
      if (status) {
        ended('Game stopped', 'The game stopped on an error in the browser. Its game on the gateway goes on: reload to go back in.', true);
        return;
      }
      // An anonymous player's game ends with the quit, and its saves with it: they aren't coming back
      if (game && Module.q2keepsSaves === false && Module.q2mode === 'single') {
        Module.q2ended = true;   // this message stays when the gateway closes the connection
        fetch('../end', { method: 'POST', body: new URLSearchParams({ game: game }) }).catch(function () {});
        ended('Game closed', 'The game has quit. You were playing anonymously, so the game has ended, and its saves with it (unless you signed in and chose to keep them). Close this tab, or go back to the start page.', false);
        closeSoon();
        return;
      }
      // The quit disconnected the player: the server keeps the level, not the player's equipment
      // or place in it (a reload starts the level over with the blaster, as a reconnect does)
      if (Module.q2mode && Module.q2mode !== 'single') {
        ended('Left the match', 'You quit the game. Reload to join the match again while it runs, or close this tab.', true);
      } else {
        ended('Game closed', 'The game has quit. Its level stays on the gateway for a while, but a reload starts it over with only the blaster: load a save to carry on from there. Or close this tab.', true);
      }
      closeSoon();
    },
    _canLockPointer: true,
    captureMouse: function () {
      if (Module._canLockPointer && !Module._attemptPointerLock()) {
        // Can't lock the pointer now: do it on the next key
        Module._canLockPointer = false;
        document.addEventListener('keydown', Module._lockPointerOnKey);
      }
    },
    _attemptPointerLock: function () {
      if (document.pointerLockElement === null) $('canvas').requestPointerLock();
      return document.pointerLockElement !== null;
    },
    _lockPointerOnKey: function (event) {
      if (event.key === 'Escape' || Module._attemptPointerLock()) {
        document.removeEventListener('keydown', Module._lockPointerOnKey);
        Module._canLockPointer = true;
      }
    },
    exportFile: function (path) {
      try {
        var blob = new Blob([new Uint8Array(Module.FS.readFile(path))], { type: 'application/octet-stream' });
        var a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = path.split('/').pop();
        a.click();
        URL.revokeObjectURL(a.href);
      } catch (e) {
        console.error('Could not export ' + path + ': ' + e);
      }
    },
    // The WebSocket closed (client/q2ws.js): the gateway says why, or the connection was lost
    q2wsClosed: function (code, reason) {
      if (Module.q2ended) return;
      // 1013: the gateway closed a connection that fell too far behind (the game is still there)
      if (code === 1013) ended('Connection lost', reason || 'The connection fell too far behind. Reload to go back in.', true);
      else if (/in another page/.test(reason || '')) ended('Opened in another page', reason + '. This page is done: close it.', false);
      else if (reason) ended('Game ended', reason, false);
      else ended('Connection lost', 'The connection to the gateway was lost. Reload to go back in.', true);
    },
    // The game data couldn't be downloaded (client/q2data.js): the game can't start
    q2dataFailed: function (why) {
      ended('Could not load the game', 'The game data could not be downloaded (' + String(why).slice(0, 200) + '). Reload to try again.', true);
    },
    // The engine stopped on an error of the browser's (not one of the game's, which softExit shows)
    onAbort: function (what) {
      Module.q2running = false;
      if (Module.q2ended) return;
      ended('Game stopped', 'The game stopped on an error in the browser (' + String(what).slice(0, 200)
        + '). Reload to go back in.', true);
    },
    preRun: [function () {
      Module.FS.mkdirTree('/baseq2');
      Module.FS.writeFile('/baseq2/yq2.cfg', DEFAULTS);
    }]
  };

  // Settings and binds to the browser (client/page.c): every few seconds when they changed, as a
  // sync started while the page closes may not finish; and again when it is hidden or closed
  var savedConfig = null;
  function keepConfig() {
    if (!Module.q2running || !Module._q2_write_config) return;
    var path = Module.UTF8ToString(Module._q2_config_path());
    var read = function () {
      try { return new TextDecoder().decode(Module.FS.readFile(path)); } catch (e) { return ''; }
    };
    if (savedConfig === null) savedConfig = read();   // as the browser kept it
    try {
      Module._q2_write_config();
      var text = read();
      if (text !== savedConfig) {
        savedConfig = text;
        Module.FS.syncfs(false, function (err) { if (err) console.warn('Could not keep the settings: ' + err); });
      }
    } catch (e) {
      // no config yet
    }
  }
  setInterval(keepConfig, 15000);
  function saveConfig() {
    if (Module.q2running && Module._q2_save_config) Module._q2_save_config();
  }
  document.addEventListener('visibilitychange', function () { if (document.hidden) saveConfig(); });
  addEventListener('pagehide', saveConfig);

  // ---- Saves ----

  // The game's saves are on the gateway, in the player's folder. The Load and Save menus read each
  // save's name from save/NAME/server.ssv in the client's own game folder (FS_Gamedir: the folder
  // config.cfg is in, /qwasm2/GAME, which only that lookup searches): the page writes those there
  // (the name only: the file's first 32 bytes). That folder is kept in the browser, so names that
  // aren't this game's (an earlier game's, another player's) are removed. Fetched again after a
  // save or load (client/page.c) and on entering a map (a level change autosaves).
  var savesShown = {};

  function savesDir() {
    var config = Module._q2_config_path ? Module.UTF8ToString(Module._q2_config_path()) : '';
    return (config ? config.replace(/\/[^\/]*$/, '') : '/' + (Module.q2gamedir || 'baseq2')) + '/save';
  }

  async function refreshSaves() {
    if (!window.Q2_SESSION || !Module.q2running || !Module.FS) return;
    try {
      var r = await fetch((window.Q2_DATA_URL || 'data/') + 'saves.json?session=' + encodeURIComponent(window.Q2_SESSION), { cache: 'no-store' });
      var saves = (await r.json()).saves || {};
      var FS = Module.FS, SAVES = savesDir();
      var present = [];
      try { present = FS.readdir(SAVES); } catch (e) { /* none yet */ }
      present.forEach(function (n) {
        // "current" is the client's own (it holds no save of the gateway's)
        if (n === '.' || n === '..' || n === 'current' || Object.prototype.hasOwnProperty.call(saves, n)) return;
        try { FS.unlink(SAVES + '/' + n + '/server.ssv'); } catch (e) { /* not a name of ours */ }
        try { FS.rmdir(SAVES + '/' + n); } catch (e) { /* not empty: leave it */ }
        delete savesShown[n];
      });
      Object.keys(saves).forEach(function (n) {
        if (!/^[A-Za-z0-9_]{1,31}$/.test(n) || savesShown[n] === saves[n]) return;
        var bytes = new Uint8Array(32);
        for (var i = 0; i < Math.min(31, saves[n].length); i++) bytes[i] = saves[n].charCodeAt(i) & 255;
        FS.mkdirTree(SAVES + '/' + n);
        FS.writeFile(SAVES + '/' + n + '/server.ssv', bytes);
        savesShown[n] = saves[n];
      });
    } catch (e) { /* the menus show what they had */ }
  }

  // The server saves on its next frame, so look a moment later, and again in case it was slow
  Module.q2savesChanged = function () {
    setTimeout(refreshSaves, 1000);
    setTimeout(refreshSaves, 4000);
  };

  // ---- The bar ----

  document.addEventListener('DOMContentLoaded', function () {
    fit();
    if (!game) $('end').style.display = 'none';

    $('fullscreen').addEventListener('click', function () {
      if (document.fullscreenElement) {
        document.exitFullscreen();
        return;
      }
      $('stage').requestFullscreen().then(function () {
        // Keeps Esc and Ctrl+W in the game (Chrome and Edge, on HTTPS or localhost)
        if (navigator.keyboard && navigator.keyboard.lock) navigator.keyboard.lock().catch(function () {});
      }).catch(function () {});
    });

    // Sound: the client's audio context (Emscripten's SDL), suspended while off; SDL resumes it on
    // a click or key, so it is suspended again whenever that happens
    // Also silent while the page is hidden: the game runs on slowly then (client/q2pace.js), and
    // its sound would only stutter
    var soundOn = load('q2.sound', 'on') !== 'off';
    var audible = function () { return soundOn && !document.hidden; };
    function applySound() {
      $('sound').textContent = soundOn ? '[Sound: On]' : '[Sound: Off]';
      var ctx = Module.SDL2 && Module.SDL2.audioContext;
      if (!ctx) return;
      if (!ctx.q2watched) {
        ctx.q2watched = true;
        ctx.addEventListener('statechange', function () { if (!audible() && ctx.state === 'running') ctx.suspend(); });
      }
      if (audible() && ctx.state !== 'running') ctx.resume();
      if (!audible() && ctx.state === 'running') ctx.suspend();
    }
    document.addEventListener('visibilitychange', applySound);
    $('sound').addEventListener('click', function () {
      soundOn = !soundOn;
      store('q2.sound', soundOn ? 'on' : 'off');
      applySound();
    });
    applySound();
    setInterval(applySound, 2000);   // the context appears once the client starts its sound
    // Browsers keep audio suspended until the player clicks or presses a key: resume it then,
    // inside that gesture (unless the sound is off)
    ['pointerdown', 'keydown'].forEach(function (type) {
      document.addEventListener(type, applySound, true);
    });

    // End Game; in a match, Leave (the match goes on: its host or the admin ends it)
    var inMatch = function () { return Module.q2mode && Module.q2mode !== 'single'; };
    $('end').addEventListener('click', function () {
      if (inMatch()) {
        saveConfig();
        backToStart();
        return;
      }
      if (!confirm(Module.q2keepsSaves === false
        ? 'End this game? You are playing anonymously: its saves are deleted too (unless you signed in and chose to keep them).'
        : 'End this game? Progress since your last save is lost; your saves are kept.')) return;
      saveConfig();
      fetch('../end', { method: 'POST', body: new URLSearchParams({ game: game }) }).catch(function () {});
    });
    var labeled = setInterval(function () {
      if (!Module.q2mode) return;
      if (inMatch()) {
        $('end').textContent = '[Leave]';
        $('quicksave').style.display = 'none';   // matches have no saves
      }
      clearInterval(labeled);
    }, 500);

    // The mouse: the game always wants it captured (pointer lock), but the browser lets it go when
    // the page loses focus (another window, another tab, Esc). The game then only sees the cursor
    // inside the page, so turning stops at the window's edges. Until the player clicks the game
    // again, a hint says so; that click only captures the mouse (it doesn't reach the game, where
    // it would fire)
    var hint = document.createElement('div');
    hint.id = 'mouseHint';
    hint.textContent = 'Click to capture the mouse';
    hint.style.cssText = 'position:absolute;left:50%;top:50%;transform:translate(-50%,-50%);display:none;'
      + 'background:rgba(0,0,0,.7);border:1px solid #8a9a3a;color:#e6eec4;padding:10px 18px;font-size:13px;'
      + 'letter-spacing:2px;text-transform:uppercase;pointer-events:none;z-index:5';
    $('stage').appendChild(hint);
    var playing = function () {
      return Module.q2running && !Module.q2ended && !!Module.q2dataInMapSince && !document.hidden;
    };
    // In its menu and console (and while a level loads) the game lets the mouse go on purpose
    var wantsMouse = function () {
      return playing() && !!Module._q2_wants_mouse && Module._q2_wants_mouse() !== 0;
    };
    var showHint = function () {
      hint.style.display = wantsMouse() && !document.pointerLockElement ? 'block' : 'none';
    };
    document.addEventListener('pointerlockchange', showHint);
    window.addEventListener('mousedown', function (e) {
      if (e.target !== $('canvas') || document.pointerLockElement || !wantsMouse()) return;
      e.stopImmediatePropagation();
      e.preventDefault();
      try {
        var p = $('canvas').requestPointerLock();
        if (p && p.catch) p.catch(function () {});   // too soon after Esc: the next click
      } catch (x) { /* the next click */ }
    }, true);

    // The gateway stopped sending while the client is in a level (a match dropped this player, the
    // gateway went away without closing the connection): say so, rather than wait on the game's
    // lag icon. Not while hidden, between levels, or before the first level
    var lastDown = -1, quietSince = 0;
    var watchConnection = function () {
      var ws = Module.q2wsStats;
      if (!ws) return;
      var now = performance.now();
      if (ws.packetsDown !== lastDown || !playing()) {
        lastDown = ws.packetsDown;
        quietSince = now;
      } else if (now - quietSince > 20000) {
        ended('Connection lost', 'The gateway stopped sending the game' + (inMatch() ? ': the match may have dropped you.' : '.')
          + ' Reload to go back in.', true);
        return;
      }
      // The client left the gateway's server while its frames run on: the console's disconnect, an
      // error of the game's, or a menu's New Game (the client drops its connection to start one).
      // A connected client sends at least every few seconds; one whose frames run on and that
      // sends nothing for 10 of this page's checks has left (counted in checks, not time, so one
      // long stall of the page isn't taken for it). Its place on the gateway is freed (ended() closes)
      var f = Module._q2_frame_count ? Module._q2_frame_count() : 0;
      var advanced = f !== lastUpFrame;
      lastUpFrame = f;
      var running = Module.q2running && !Module.q2ended && ws.packetsUp > 0
        && (!document.hidden || (Module.q2pace && Module.q2pace.background));
      if (!running || !advanced || ws.packetsUp !== lastUp) {
        quietUpChecks = 0;
        lastUp = ws.packetsUp;
      } else if (++quietUpChecks >= 10) {
        ended('Left the game', 'The game disconnected from the gateway' + (inMatch() ? '’s match' : '')
          + '. Reload to go back in.', true);
      }
    };
    var lastUp = -1, lastUpFrame = -1, quietUpChecks = 0;

    // Quick Save (single player): the game's own quick save on the gateway, as F6
    if (!game) $('quicksave').style.display = 'none';
    $('quicksave').addEventListener('click', function () {
      if (Module.q2running && Module._q2_cmd) Module.ccall('q2_cmd', null, ['string'], ['save quick']);
      $('canvas').focus();
    });

    // Once the game runs, after the player's config (which keeps the setting): sound mixed 60 ms
    // ahead instead of Quake II's 140, as the browser adds about 50 ms of its own
    var tuned = false;
    var tune = function (frames) {
      if (tuned || !frames || !Module.q2running || !Module._q2_cmd) return;
      tuned = true;
      Module.ccall('q2_cmd', null, ['string'], ['s_mixahead 0.06']);
    };

    // The frame rate for the gateway's Metrics page: each second's frames while a level shows (not
    // loading, not hidden), sent over the game's WebSocket five seconds at a time ("fps:N,N,...")
    var fpsSent = [], fpsFrames = -1, fpsAt = 0;
    var sampleFps = function () {
      var now = performance.now();
      var f = Module._q2_frame_count ? Module._q2_frame_count() : -1;
      if (f >= 0 && fpsFrames >= 0 && playing() && now - fpsAt > 500) {
        fpsSent.push(Math.round((f - fpsFrames) * 1000 / (now - fpsAt)));   // per second, if the timer ran late
      }
      fpsFrames = f >= 0 && playing() ? f : -1;
      fpsAt = now;
      var ws = Module.q2ws;
      if (fpsSent.length >= 5) {
        if (ws && ws.readyState === 1) ws.send('fps:' + fpsSent.join(','));
        fpsSent = [];
      }
    };

    // Status: renderer, size, frame rate, round trip; the map in the left part
    var lastFrames = -1;
    setInterval(function () {
      var c = $('canvas'), parts = [renderer === 'soft' ? 'Software' : 'OpenGL'];
      if (c.width) parts.push(c.width + 'x' + c.height);
      $('quicksave').disabled = !Module.q2running;
      showHint();
      watchConnection();
      sampleFps();
      if (Module._q2_frame_count) {
        var f = Module._q2_frame_count();
        tune(f);
        if (lastFrames >= 0 && !document.hidden) parts.push((f - lastFrames) + ' fps');
        lastFrames = f;
      }
      var ws = Module.q2wsStats;
      if (ws && ws.rtt >= 0) parts.push(Math.round(ws.rtt) + ' ms');
      // Diagnostics (client/q2diag.js): the stalls so far, and a mark just made
      var d = Module.q2diag;
      if (d && d.on) {
        parts.push(d.stalls.count + (d.stalls.count === 1 ? ' stall' : ' stalls'));
        parts.push(d.markedAt && performance.now() - d.markedAt < 3000 ? 'Marked (' + d.marks + ')' : 'F8: mark');
      }
      $('status').textContent = parts.join(' · ');
      var maps = Module.q2dataStats && Module.q2dataStats.maps;
      if (maps && maps.length) {
        var shown = maps[maps.length - 1].map;   // the map's file name, or "cinematic" between levels
        $('map').textContent = shown === 'cinematic' ? '· Cinematic' : '· Level: ' + shown;
      }
    }, 1000);
  });
})();
