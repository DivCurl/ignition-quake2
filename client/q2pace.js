// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The frame rate cap (--pre-js). The browser runs the game's main loop once per display refresh
// (requestAnimationFrame), so a 240 Hz monitor gets 240 frames a second: four times the GPU and
// CPU work of 60, for little to see. The Player bar's Frame Rate (q2.fps: "120", the default,
// "60", or "display" for no cap) runs the loop on every Nth refresh instead, N the whole number
// that brings the display's rate nearest the cap: Emscripten's main loop timing
// (emscripten_set_main_loop_timing(EM_TIMING_RAF, N), reached lexically as this is a --pre-js),
// which skips whole refreshes, so every frame stays on screen equally long. The engine's own
// vid_maxfps would time frames by the clock instead, and judder whenever the cap doesn't divide
// the refresh rate.
//
//   display    60 Hz   120 Hz   144 Hz   165 Hz   240 Hz
//   Up to 120   60      120      144      165      120
//   Up to 60    60       60       72       55       60
//
// The display's rate is measured from the loop's own frame times (60 frames at a time), so a
// window moved to another monitor is followed. The gateway is unaffected: its server runs at 10
// frames a second whatever the browser draws.
//
// A hidden page gets no display frames at all, so the game would stop, and with it its packets to
// the gateway: a match drops a player it hasn't heard from in a minute (and the page then waited
// on the game's lag icon). While the page is hidden, a worker's timer, which browsers don't slow
// as they do the page's own, runs the loop 10 times a second instead (pace.background).
(function () {
  var MAIN_LOOP_RAF = 1, MAIN_LOOP_TIMEOUT = 0;   // EM_TIMING_RAF, EM_TIMING_SETTIMEOUT
  var BACKGROUND_MS = 100;
  var cap = 120;
  try {
    var v = localStorage.getItem('q2.fps');
    cap = v === 'display' ? 0 : v === '60' ? 60 : 120;
  } catch (e) { /* the default */ }
  var pace = Module.q2pace = { cap: cap, refreshHz: 0, every: 1, background: false, backgroundFrames: 0 };

  var last = 0, gaps = [], want = 1;

  function median(a) {
    var b = a.slice().sort(function (x, y) { return x - y; });
    return b[b.length >> 1];
  }

  function preFrame() {
    if (pace.background) {
      pace.backgroundFrames++;
      return;
    }
    if (!cap) return;
    var now = performance.now();
    if (last && !document.hidden) {
      var gap = now - last;
      if (gap > 0 && gap < 200) gaps.push(gap);   // not a stall, nor a hidden page
    }
    last = now;
    var every = MainLoop.timingMode === MAIN_LOOP_RAF ? Math.max(1, MainLoop.timingValue) : 1;
    if (gaps.length >= 60) {
      var hz = 1000 * every / median(gaps);   // each frame is "every" refreshes now
      gaps = [];
      pace.refreshHz = Math.round(hz);
      want = Math.max(1, Math.round(hz / cap));
    }
    // Also after the engine sets its main loop again (which resets the timing to every refresh)
    if (MainLoop.timingMode === MAIN_LOOP_RAF && MainLoop.timingValue !== want) {
      _emscripten_set_main_loop_timing(MAIN_LOOP_RAF, want);
      gaps = [];   // the frame times change with it
      pace.every = want;
    }
  }

  // ---- The hidden page ----
  // The loop schedules its next pass at the end of each (MainLoop.scheduler). Hidden: the worker's
  // tick runs it when one is due. Shown again: the display's frames, by the frame the loop asked
  // for before the page was hidden (browsers hold it until then), or a new one if there is none,
  // so exactly one chain of passes runs either way.
  var worker = null, workerUrl = null, due = false, rafPending = 0;
  var hiddenScheduler = function () { due = true; };

  // The worker's ticks run the loop; also a loop the engine set up anew meanwhile (its start-up
  // loop hands over to its main loop), whose first display frame is held while hidden
  function takeLoop() {
    _emscripten_set_main_loop_timing(MAIN_LOOP_TIMEOUT, BACKGROUND_MS);
    MainLoop.scheduler = hiddenScheduler;
    due = true;   // the frame asked for before is held while hidden: the worker runs the loop now
  }

  function stopWorker() {
    if (worker) worker.terminate();
    worker = null;
    pace.background = false;
    due = false;
  }

  function background(on) {
    if (on === pace.background || stopped) return;
    if (!on) {
      stopWorker();
      // Back to the display's frames: the frame held while hidden runs the loop on, or a new one
      if (MainLoop.func) {
        _emscripten_set_main_loop_timing(MAIN_LOOP_RAF, want);
        if (!rafPending) MainLoop.scheduler();
      }
      return;
    }
    if (!MainLoop.func) return;
    try {
      workerUrl = workerUrl || URL.createObjectURL(new Blob(
        ['setInterval(function () { postMessage(0); }, ' + BACKGROUND_MS + ');'], { type: 'text/javascript' }));
      worker = new Worker(workerUrl);
    } catch (e) {
      return;   // no workers: the game waits until the page is shown
    }
    worker.onerror = function () { stopWorker(); };   // (a policy refusing it, say): as before
    pace.background = true;
    takeLoop();
    worker.onmessage = function () {
      if (!pace.background) return;
      if (!MainLoop.func) {   // the loop has stopped (a quit): nothing to run
        stopWorker();
        return;
      }
      if (MainLoop.scheduler !== hiddenScheduler) takeLoop();
      if (due) {
        due = false;
        MainLoop.runner();
      }
    };
  }
  pace.setBackground = background;   // for tests

  // The page is done (client/play.js ended()): the loop stops for good, shown or hidden
  var stopped = false;
  Module.q2stopLoop = function () {
    stopped = true;
    stopWorker();
    if (typeof MainLoop !== 'undefined' && MainLoop.pause) MainLoop.pause();
  };

  // The main loop's hooks exist once Emscripten's library is in (before main runs)
  function hook() {
    if (typeof MainLoop === 'undefined' || !MainLoop.preMainLoop || typeof _emscripten_set_main_loop_timing !== 'function') {
      console.warn('q2pace: no main loop timing; the frame rate is not capped and a hidden page stops the game');
      return;
    }
    MainLoop.preMainLoop.push(preFrame);
    // The display frames the loop asked for: one held while the page was hidden runs on when it
    // is shown, unless the worker's ticks are still running the loop
    var raf = MainLoop.requestAnimationFrame;
    MainLoop.requestAnimationFrame = function (fn) {
      rafPending++;
      raf.call(MainLoop, function (t) {
        rafPending--;
        if (pace.background) {
          due = true;
          return;
        }
        fn(t);
      });
    };
    document.addEventListener('visibilitychange', function () { background(document.hidden); });
    // A page already hidden when the game's loop started (no change to hear of)
    setInterval(function () { if (document.hidden && !pace.background) background(true); }, 1000);
  }
  Module.preRun = [].concat(Module.preRun || [], [hook]);
})();
