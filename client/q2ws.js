// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The WebSocket to the gateway (--pre-js). Packets from it are queued for net_websocket.c; byte
// counts are kept in Module.q2wsStats, with the round trip (rtt, ms) from a text ping every 2 s.
// When it closes, Module.q2wsClosed(code, reason) is told: the gateway gives a reason when it ends
// the game or refuses the page. With the Player bar's Diagnostics on (q2.diag), it tells the
// gateway ("diag:on"), which then logs the game's stalls.
(function () {
  var url = window.Q2_WS_URL || ('ws://' + (location.hostname || 'localhost') + ':27960/');
  // The game is this page's (the gateway keeps one per session), and the renderer, for its list
  if (window.Q2_SESSION) url += (url.indexOf('?') < 0 ? '?' : '&') + 'session=' + encodeURIComponent(window.Q2_SESSION);
  if (window.Q2_RENDERER) url += (url.indexOf('?') < 0 ? '?' : '&') + 'renderer=' + encodeURIComponent(window.Q2_RENDERER);
  Module.q2wsQueue = [];
  Module.q2wsStats = { up: 0, down: 0, packetsUp: 0, packetsDown: 0, opened: 0, rtt: -1 };
  var ws = new WebSocket(url);
  var pinger = 0;
  ws.binaryType = 'arraybuffer';
  ws.onopen = function () {
    Module.q2wsStats.opened = performance.now();
    console.log('q2ws: open ' + url);
    try { if (localStorage.getItem('q2.diag') === 'on') ws.send('diag:on'); } catch (e) { /* off */ }
    pinger = setInterval(function () {
      if (ws.readyState === 1) ws.send('ping:' + performance.now().toFixed(1));
    }, 2000);
  };
  ws.onclose = function (e) {
    clearInterval(pinger);
    console.log('q2ws: closed ' + e.code + (e.reason ? ' (' + e.reason + ')' : ''));
    if (Module.q2wsClosed) Module.q2wsClosed(e.code, e.reason);
  };
  ws.onmessage = function (e) {
    if (typeof e.data === 'string') {
      if (e.data.indexOf('pong:') === 0) Module.q2wsStats.rtt = performance.now() - parseFloat(e.data.substring(5));
      return;
    }
    var d = new Uint8Array(e.data);
    Module.q2wsQueue.push(d);
    Module.q2wsStats.down += d.length;
    Module.q2wsStats.packetsDown++;
  };
  Module.q2ws = ws;
})();
