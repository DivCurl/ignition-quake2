// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// Spike: the WebSocket to the gateway bridge (--pre-js). Packets from it are queued for
// net_websocket.c; byte counts are kept for the measurements (Module.q2wsStats).
(function () {
  var url = window.Q2_WS_URL || ('ws://' + (location.hostname || 'localhost') + ':27960/');
  Module.q2wsQueue = [];
  Module.q2wsStats = { up: 0, down: 0, packetsUp: 0, packetsDown: 0, opened: 0 };
  var ws = new WebSocket(url);
  ws.binaryType = 'arraybuffer';
  ws.onopen = function () { Module.q2wsStats.opened = performance.now(); console.log('q2ws: open ' + url); };
  ws.onclose = function (e) { console.log('q2ws: closed ' + e.code); };
  ws.onmessage = function (e) {
    var d = new Uint8Array(e.data);
    Module.q2wsQueue.push(d);
    Module.q2wsStats.down += d.length;
    Module.q2wsStats.packetsDown++;
  };
  Module.q2ws = ws;
})();
