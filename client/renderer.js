// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The renderer choice. Each client build holds one renderer: index.html draws with GLES3 (WebGL 2),
// soft.html with the software renderer (its frames shown through SDL's own 2D renderer, with no
// need for WebGL 2). The page's build stamps window.Q2_RENDERER.
//
// The choice is kept in the browser (localStorage), set by the video menu (the client calls
// choose() after saving its settings: client/static_modules.c) or by the browser check's button.
// Loaded first in the page: a page of the other build moves to the chosen one at once, keeping the
// game's arguments, so the client reconnects to the same game on the gateway.
(function () {
  'use strict';

  var KEY = 'q2.renderer';
  var PAGES = { gles3: 'index.html', soft: 'soft.html' };
  var current = window.Q2_RENDERER || 'gles3';

  function preferred() {
    try {
      var r = localStorage.getItem(KEY);
      return PAGES[r] ? r : null;
    } catch (e) {
      return null;
    }
  }

  // The chosen renderer's page, with this page's arguments (the query) and options (the hash)
  function pageFor(renderer) {
    var path = location.pathname.replace(/[^/]*$/, '');
    return path + PAGES[renderer] + location.search + location.hash;
  }

  // Keeps the choice and loads that build's page (or stays, if it's this one)
  function choose(renderer) {
    if (!PAGES[renderer]) return;
    try { localStorage.setItem(KEY, renderer); } catch (e) { /* not kept: this visit only */ }
    if (renderer !== current) location.href = pageFor(renderer);
  }

  // Run as the page loads: true when it is moving to the other build
  function redirect() {
    var want = preferred();
    if (want && want !== current) {
      location.replace(pageFor(want));
      return true;
    }
    return false;
  }

  window.Q2Renderer = { current: current, preferred: preferred, choose: choose, redirect: redirect,
                        label: { gles3: 'OpenGL ES 3 (WebGL 2)', soft: 'Software' } };
  window.Q2Renderer.moving = redirect();
})();
