// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// Stalls and diagnostics (--pre-js, after q2data.js). A stall is a gap of 250 ms or more between
// two of the engine's frames while a map is shown and the page is visible: the picture freezes.
// Each frame is timed with the main loop's own hooks (Emscripten's MainLoop.preMainLoop and
// postMainLoop), two clock reads a frame, so the gap splits into the engine's own frame and the
// time outside it (the browser: drawing, the GPU, other scripts, garbage collection).
//
// Always: the stalls are counted in the session's report (Module.q2dataStats.stalls: count,
// worst, total); nothing is shown or logged.
//
// With the Player bar's Diagnostics on (q2.diag, kept in this browser):
// - each stall is recorded in detail (stats.stallList) and posted to the gateway on its own, as
//   an event in its metrics log (user-lib/quake2/metrics/metrics.jsonl), and printed to the
//   browser's console: its time, length, the engine's part and the rest, the map, what else
//   happened during it (a pack mounted, the engine's memory grew, a video restart, packets from
//   the server, the round trip, the engine's last console line), and in Chrome and Edge the Long
//   Animation Frames that cover it, with the scripts they ran;
// - F8 marks a moment ("this felt wrong"): posted the same way, with the map and the frame rate.
//   A key pressed during a freeze waits in the browser's queue until the page runs again, so the
//   mark takes the key's own time (the event's timeStamp), says how late it was handled, and the
//   stall it fell in says it was marked;
// - the play page's status bar shows the stall count and the marks (client/play.js), and the
//   gateway logs the game's own stalls (client/q2ws.js tells it).
(function () {
  var STALL_MS = 250;
  var stats = Module.q2dataStats;
  if (!stats) return;   // the stand-alone harness build: no data loader, no reports
  var on = false;
  try { on = localStorage.getItem('q2.diag') === 'on'; } catch (e) { /* off */ }

  var summary = stats.stalls = { count: 0, worstMs: 0, totalMs: 0 };
  stats.diagnostics = on;
  var list = on ? (stats.stallList = []) : null;
  var marks = on ? (stats.marks = []) : null;
  var diag = Module.q2diag = { on: on, stalls: summary, marks: 0, markedAt: 0,
    // The wasm memory's size and the heap in use, in MB (for tests and the console)
    memoryMB: function () { return round(heapBytes() / 1048576); },
    heapUsedMB: function () { return Module._q2_heap_used ? round(Module._q2_heap_used() / 1048576) : -1; } };
  var MAX_DETAILS = 100;

  function round(n) { return Math.round(n); }

  // ---- Frames ----

  var lastStart = 0, frameStart = 0, lastFrameMs = 0, hiddenAt = 0, shownAt = 0;
  var framePrints = 0, frameLastPrint = '', printsAtStart = 0;
  var installsAt = 0, packetsAt = 0, heapAt = 0;
  var frames = [];   // recent frame start times, for a mark's frame rate

  function heapBytes() {
    return typeof wasmMemory !== 'undefined' && wasmMemory ? wasmMemory.buffer.byteLength : 0;
  }
  // Hidden, the game runs on slowly (client/q2pace.js); the first frame after it is shown again is
  // measured from its last hidden pass, which isn't a stall
  document.addEventListener('visibilitychange', function () {
    if (document.hidden) hiddenAt = performance.now();
    else shownAt = performance.now();
  });

  function preFrame() {
    var now = performance.now();
    var since = Module.q2dataInMapSince || 0;
    if (lastStart && since && lastStart > since && !document.hidden && hiddenAt < lastStart && shownAt < lastStart) {
      var gap = now - lastStart;
      if (gap >= STALL_MS) stalled(lastStart, now, gap);
    }
    lastStart = frameStart = now;
    printsAtStart = Module.q2printCount || 0;
    installsAt = Module.q2dataInstalls || 0;
    packetsAt = Module.q2wsStats ? Module.q2wsStats.packetsDown : 0;
    heapAt = heapBytes();
    if (on) {
      frames.push(now);
      if (frames.length > 400) frames.splice(0, 200);
    }
  }

  function postFrame() {
    lastFrameMs = performance.now() - frameStart;
    framePrints = (Module.q2printCount || 0) - printsAtStart;
    frameLastPrint = framePrints ? String(Module.q2lastPrint || '') : '';
  }

  // The main loop's hooks exist once Emscripten's library is in (before main runs)
  function hook() {
    if (typeof MainLoop === 'undefined' || !MainLoop.preMainLoop || !MainLoop.postMainLoop) {
      console.warn('q2diag: the main loop has no hooks; stalls are not measured');
      return;
    }
    MainLoop.preMainLoop.push(preFrame);
    MainLoop.postMainLoop.push(postFrame);
  }
  Module.preRun = [].concat(Module.preRun || [], [hook]);

  // ---- Stalls ----

  function stalled(start, end, gap) {
    summary.count++;
    summary.totalMs += round(gap);
    if (gap > summary.worstMs) summary.worstMs = round(gap);
    if (!on || list.length >= MAX_DETAILS) return;
    var maps = stats.maps, ws = Module.q2wsStats;
    var s = {
      t: round(start / 100) / 10,                 // seconds since the page opened
      at: new Date(Date.now() - (performance.now() - start)).toISOString(),
      ms: round(gap),
      engineMs: round(lastFrameMs),               // the last frame's own time, in the engine
      outsideMs: round(Math.max(0, gap - lastFrameMs)),   // the rest: the browser
      map: maps && maps.length ? maps[maps.length - 1].map : '',
      packsMounted: (Module.q2dataInstalls || 0) - installsAt,
      heapGrewMB: round((heapBytes() - heapAt) / 1048576),
      heapUsedMB: Module._q2_heap_used ? round(Module._q2_heap_used() / 1048576) : -1,
      packetsIn: ws ? ws.packetsDown - packetsAt : 0,
      rttMs: ws && ws.rtt >= 0 ? round(ws.rtt) : -1,
      videoRestart: !!(Module.q2vidRestartAt && start - Module.q2vidRestartAt < 3000),
      printed: framePrints ? frameLastPrint.slice(0, 160) : ''
    };
    s.kind = s.engineMs >= s.outsideMs ? 'engine' : 'browser';
    // F8 pressed during this stall (its key handled just before this frame)
    s.marked = pressedAt.some(function (p) { return p >= start && p <= end; });
    list.push(s);
    // The Long Animation Frames arrive just after the frame: wait for them
    setTimeout(function () {
      s.longFrames = longFramesIn(start, end);
      console.warn('q2diag: stall ' + s.ms + ' ms (' + s.kind + ': engine ' + s.engineMs + ' ms, browser '
        + s.outsideMs + ' ms) on ' + s.map, s);
      if (Module.q2send) Module.q2send({ event: 'stall', stall: s, stalls: summary });
    }, 600);
  }

  // Chrome and Edge: Long Animation Frames (50 ms or more), with the scripts each ran
  var longFrames = [];
  if (on && window.PerformanceObserver && PerformanceObserver.supportedEntryTypes
      && PerformanceObserver.supportedEntryTypes.indexOf('long-animation-frame') >= 0) {
    try {
      new PerformanceObserver(function (l) {
        l.getEntries().forEach(function (e) {
          if (e.duration < 150) return;
          longFrames.push(e);
          if (longFrames.length > 30) longFrames.shift();
        });
      }).observe({ type: 'long-animation-frame', buffered: false });
    } catch (e) { /* not available */ }
  }

  function longFramesIn(start, end) {
    var out = [];
    longFrames.forEach(function (e) {
      if (e.startTime > end || e.startTime + e.duration < start) return;
      var scripts = (e.scripts || []).slice().sort(function (a, b) { return b.duration - a.duration; }).slice(0, 3);
      out.push({
        ms: round(e.duration),
        blockingMs: round(e.blockingDuration || 0),
        // Style, layout and paint: after the frame's callbacks (the engine's frame is one)
        layoutMs: e.styleAndLayoutStart ? round(e.startTime + e.duration - e.styleAndLayoutStart) : 0,
        scripts: scripts.map(function (x) {
          return { ms: round(x.duration), invoker: String(x.invoker || '').slice(0, 80),
            fn: x.sourceFunctionName || '', src: String(x.sourceURL || '').split('/').pop() };
        })
      });
    });
    return out;
  }

  // ---- Marks (F8) ----

  var pressedAt = [];   // the marks' key times, for the stalls they fall in
  if (on) {
    // Before the game's own key handling (registered earlier, in the capture phase)
    window.addEventListener('keydown', function (e) {
      if (e.key !== 'F8' && e.code !== 'F8') return;
      e.preventDefault();
      e.stopImmediatePropagation();
      if (e.repeat) return;
      var now = performance.now();
      // When the key was pressed: the event's own time (the same clock), unless it looks wrong
      var pressed = e.timeStamp > 0 && e.timeStamp <= now && now - e.timeStamp < 60000 ? e.timeStamp : now;
      var maps = stats.maps, ws = Module.q2wsStats;
      var recent = frames.filter(function (t) { return t <= pressed && pressed - t < 1000; }).length;
      var m = {
        t: round(pressed / 100) / 10,
        at: new Date(Date.now() - (now - pressed)).toISOString(),
        handledLateMs: round(now - pressed),   // 250 or more: pressed during a freeze
        map: maps && maps.length ? maps[maps.length - 1].map : '',
        fps: recent,                           // frames in the second before the key
        stalls: summary.count,
        rttMs: ws && ws.rtt >= 0 ? round(ws.rtt) : -1
      };
      pressedAt.push(pressed);
      marks.push(m);
      diag.marks = marks.length;
      diag.markedAt = now;
      console.warn('q2diag: mark ' + marks.length, m);
      if (Module.q2send) Module.q2send({ event: 'mark', mark: m, n: marks.length });
    }, true);
    window.addEventListener('keyup', function (e) {
      if (e.key === 'F8' || e.code === 'F8') { e.preventDefault(); e.stopImmediatePropagation(); }
    }, true);
  }
})();
