// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The start page's Admin Settings, as ignition-quake's: first-visit setup of the master password
// (with the setup code from the gateway log), login, and the settings dialog (play password, game
// limits, the connection log, master password). Talks to /system/quake2/admin/* and
// /system/quake2/connections/*. Ending games is start.js's (the End buttons; the admin's reach every
// game). On the Metrics and Connections pages (window.q2AdminReturn), a login goes back to the page.
(function () {
  'use strict';

  var API = '/system/quake2/admin/';
  var state = null;
  var changed = false;   // reload the page when the dialog closes, so it shows the new settings

  function $(id) { return document.getElementById(id); }

  function post(action, params) {
    return fetch(API + action, { method: 'POST', body: new URLSearchParams(params || {}) })
      .then(function (r) {
        return r.json().catch(function () { return {}; }).then(function (j) {
          if (!r.ok) throw new Error(j.error || ('Request failed (' + r.status + ')'));
          return j;
        });
      });
  }

  function loadState() {
    return fetch(API + 'state').then(function (r) {
      if (!r.ok) throw new Error('Admin state unavailable (' + r.status + ')');
      return r.json();
    }).then(function (s) { state = s; return s; });
  }

  // ── building blocks ──────────────────────────────────────────────────────────
  function el(tag, attrs, children) {
    var e = document.createElement(tag);
    Object.keys(attrs || {}).forEach(function (k) {
      if (k === 'text') e.textContent = attrs[k];
      else if (k === 'onclick') e.addEventListener('click', attrs[k]);
      else e.setAttribute(k, attrs[k]);
    });
    (children || []).forEach(function (c) { if (c) e.appendChild(c); });
    return e;
  }

  function input(id, type, attrs) {
    var a = { id: id, type: type || 'text', autocomplete: 'off', spellcheck: 'false' };
    Object.keys(attrs || {}).forEach(function (k) { a[k] = attrs[k]; });
    return el('input', a);
  }

  function field(label, control, hint) {
    return el('div', { 'class': 'd-field' }, [
      el('label', { text: label }), control,
      hint ? el('div', { 'class': 'd-hint', text: hint }) : null
    ]);
  }

  function msg(id) { return el('div', { id: id, 'class': 'd-msg' }); }

  function say(id, text, ok) {
    var m = $(id);
    if (!m) return;
    m.textContent = text || '';
    m.className = 'd-msg' + (ok ? ' ok' : '');
  }

  function show(content) {
    var box = $('adminBox');
    box.innerHTML = '';
    box.appendChild(content);
    $('adminDialog').classList.add('visible');
    var first = box.querySelector('input:not([type=checkbox])');
    if (first) setTimeout(function () { first.focus(); }, 50);
  }

  function close() {
    $('adminDialog').classList.remove('visible');
    if (changed) location.reload();
  }

  function onEnter(ids, fn) {
    ids.forEach(function (id) {
      var i = $(id);
      if (i) i.addEventListener('keydown', function (e) { if (e.key === 'Enter') fn(); });
    });
  }

  // ── setting the master password (first visit, or forgotten) ─────────────────
  function openSetup(reset) {
    show(el('div', {}, [
      el('div', { 'class': 'd-title', text: reset ? 'Reset Master Password' : 'Welcome to Ignition Quake II' }),
      el('p', { 'class': 'd-text', text: reset
        ? 'Enter the setup code from the gateway log and choose a new master password.'
        : 'Choose a master password to finish setting up. It opens Admin Settings, where you can require a password to play (off by default), set game limits and end running games.' }),
      field('Setup Code', input('aCode', 'text', { placeholder: 'XXXX-XXXX-XXXX' }),
        'Printed in the gateway log at every start: search for "setup code". In Docker: docker logs <container> | grep "setup code"'),
      field('New Master Password', input('aPw', 'password', { placeholder: 'At least 8 characters' })),
      field('Confirm Password', input('aPw2', 'password')),
      msg('aMsg'),
      el('div', { 'class': 'd-actions' }, [
        el('button', { 'class': 'btn', text: 'Set Password', onclick: submitSetup }),
        el('button', { 'class': 'd-link', text: reset ? 'Cancel' : 'Not Now', onclick: function () {
          try { sessionStorage.setItem('q2SetupLater', '1'); } catch (x) { }
          close();
        } })
      ])
    ]));
    onEnter(['aCode', 'aPw', 'aPw2'], submitSetup);
  }

  function submitSetup() {
    if ($('aPw').value !== $('aPw2').value) { say('aMsg', 'The passwords do not match.'); return; }
    say('aMsg', 'Saving...', true);
    post('setup', { code: $('aCode').value, password: $('aPw').value })
      .then(function (j) {
        changed = true;
        if (window.q2AdminReturn) { location.reload(); return; }   // an admin-only page: back to it
        return loadState().then(function () { openSettings(j.warning); });
      })
      .catch(function (e) { say('aMsg', e.message); });
  }

  // ── login ────────────────────────────────────────────────────────────────────
  function openLogin() {
    show(el('div', {}, [
      el('div', { 'class': 'd-title', text: 'Admin Settings' }),
      el('p', { 'class': 'd-text', text: 'Enter the master password.' }),
      input('aLogin', 'password', { placeholder: 'Master password' }),
      msg('aMsg'),
      el('div', { 'class': 'd-actions' }, [
        el('button', { 'class': 'btn', text: 'Log In', onclick: submitLogin }),
        el('button', { 'class': 'd-link', text: 'Cancel', onclick: close })
      ]),
      el('button', { 'class': 'd-link block', text: 'Forgot it? Reset with the setup code', onclick: function () { openSetup(true); } })
    ]));
    onEnter(['aLogin'], submitLogin);
  }

  function submitLogin() {
    say('aMsg', 'Checking...', true);
    post('login', { password: $('aLogin').value })
      .then(function () {
        changed = true;
        if (window.q2AdminReturn) { location.reload(); return; }   // an admin-only page: back to it
        return loadState().then(function () { openSettings(); });
      })
      .catch(function (e) { say('aMsg', e.message); $('aLogin').select(); });
  }

  // ── the settings dialog ──────────────────────────────────────────────────────

  function openSettings(warning) {
    if (!state || state.setupRequired) { openSetup(false); return; }
    if (!state.admin) { openLogin(); return; }
    var s = state;

    var req = el('input', { type: 'checkbox', id: 'sReq' });
    req.checked = !!s.playRequired;
    var pw = input('sPlayPw', 'text', { placeholder: 'No password set' });
    var forever = el('input', { type: 'checkbox', id: 'sForever' });
    forever.checked = s.savesKeptDays === 0;
    pw.value = s.playPassword || '';

    show(el('div', {}, [
      el('div', { 'class': 'd-title', text: 'Admin Settings' }),
      !s.persistent ? el('div', { 'class': 'd-msg', text: 'Settings could not be saved on the gateway; changes last until the next restart.' }) : null,

      el('div', { 'class': 'd-section', text: 'Play Password' }),
      el('label', { 'class': 'check', style: 'margin: 0 0 10px 0' }, [req, document.createTextNode(' Require a password to play')]),
      el('div', { 'class': 'd-row' }, [
        pw,
        el('button', { 'class': 'd-small-btn', text: 'Generate', onclick: function () {
          post('generate').then(function (j) { $('sPlayPw').value = j.password; say('sMsg', 'New password generated. Click Save Changes to use it.', true); })
            .catch(function (e) { say('sMsg', e.message); });
        } }),
        el('button', { 'class': 'd-small-btn', text: 'Copy', onclick: function () { copy($('sPlayPw').value, 'sMsg'); } })
      ]),
      el('div', { 'class': 'd-hint', text: 'Needed to start or open a game (case, spaces and dashes are ignored). A new password asks every browser for it again; games already running keep going.' }),

      el('div', { 'class': 'd-section', text: 'Games' }),
      el('div', { 'class': 'fields' }, [
        field('Max Games', input('sMax', 'number', { min: '1', max: '64', value: String(s.maxGames) }),
          'Running at once, across all players.'),
        field('Idle Timeout (Minutes)', input('sIdle', 'number', { min: '1', max: '240', value: String(s.idleMinutes) }),
          "A game with no browser connected for this long is ended (an anonymous player's saves with it)."),
        field('Player Storage (MB)', input('sStore', 'number', { min: '100', max: '1000000', value: String(s.playerStorageMB) }),
          'Saves and settings of all players: ' + s.playersMB + ' MB used by ' + s.players + (s.players === 1 ? ' player' : ' players')
          + '. When full, new players are refused; delete folders in user-lib/quake2-players/ to make room.'),
        field('Saves Kept (Days)', el('div', { 'class': 'd-row' }, [
          input('sKept', 'number', { min: '1', max: '365', value: String(s.savesKeptDays || 7) }),
          el('label', { 'class': 'check' }, [forever, document.createTextNode(' Forever')])
        ]), "A signed-in player's saves are deleted this long after their last game (their sign-in stays). "
          + "Anonymous players' saves go when their game ends.")
      ]),

      // Metrics, and the connection log (its two settings are saved with the others)
      el('div', { 'class': 'd-section', style: 'display:flex;align-items:baseline' }, [
        document.createTextNode('Metrics'),
        el('a', { href: '/system/quake2/metrics', style: 'margin-left:auto;font-size:11px;font-weight:normal;letter-spacing:1px', text: '[Open Metrics]' })
      ]),
      el('div', { 'class': 'd-hint', text: 'Usage over time: players and games, frame rates, what the games cost the gateway, maps played. Counts only, no names or addresses.' }),
      el('div', { 'class': 'd-section', style: 'display:flex;align-items:baseline' }, [
        document.createTextNode('Connection Log'),
        el('a', { href: '/system/quake2/connections', style: 'margin-left:auto;font-size:11px;font-weight:normal;letter-spacing:1px', text: '[Open Connections]' })
      ]),
      el('div', { id: 'sConn', 'class': 'd-hint', text: 'Loading...' }),

      tagsSection(s.tags),
      s.demo ? demoSection() : null,

      msg('sMsg'),
      el('div', { 'class': 'd-actions' }, [
        el('button', { 'class': 'btn', text: 'Save Changes', onclick: save })
      ]),

      el('div', { 'class': 'd-section', text: 'Master Password' }),
      el('div', { id: 'sMaster' }, [
        el('button', { 'class': 'd-small-btn', text: 'Change Master Password', onclick: showChangeMaster })
      ]),

      el('div', { 'class': 'd-footer' }, [
        el('button', { 'class': 'd-link', text: 'Log Out', onclick: logout }),
        el('button', { 'class': 'd-link', text: 'Close', onclick: close })
      ])
    ]));
    if (warning) say('sMsg', warning);
    loadConnections();
  }

  // Game events as tags: the matches' kills, deaths, levels and frag limits in a tag provider of the
  // module's own, for a project's alarms and scripts. Off by default; saved with Save Changes.
  function tagsSection(t) {
    if (!t) return null;
    var head = el('div', { 'class': 'd-section', text: 'Game Events as Tags' });
    if (!t.available) {
      return el('div', {}, [head, el('div', { 'class': 'd-hint', text: 'Not available on this gateway: see the gateway log.' })]);
    }
    var on = el('input', { type: 'checkbox', id: 'sTagsOn' });
    on.checked = !!t.enabled;
    var names = el('input', { type: 'checkbox', id: 'sTagNames' });
    names.checked = !!t.names;
    return el('div', { id: 'sTags' }, [head,
      el('label', { 'class': 'check', style: 'margin: 0 0 6px 0' }, [on, document.createTextNode(' Publish match events as tags in [' + t.provider + ']')]),
      el('div', { 'class': 'd-hint', text: "Kills, deaths, levels, frag limits and players in co-op and deathmatch matches, written at most once a second, for a project's own alarms, scripts and screens. "
        + 'Game data, not plant data: keep any alarm on them at Diagnostic priority. '
        + (t.exists ? 'Turned off, the tags stay with Bad quality, so what a project put on them is kept.' : 'While off, the gateway has no such tag provider.') }),
      el('label', { 'class': 'check', style: 'margin: 10px 0 6px 0' }, [names, document.createTextNode(" Include signed-in players' names in event texts")]),
      el('div', { 'class': 'd-hint', text: 'Off: events say "a player". On: anyone who can read the gateway\'s tags can see who played, and when. Anonymous players are never named.' })
    ]);
  }

  // A demo build's demo mode (only a demo build has it): Auto, On or Off, saved at once
  function demoSection() {
    var sel = el('select', { id: 'sDemoMode' }, [
      el('option', { value: 'auto', text: 'Auto' }),
      el('option', { value: 'on', text: 'On' }), el('option', { value: 'off', text: 'Off' })]);
    var hint = el('div', { 'class': 'd-hint', id: 'sDemoHint', text: 'Loading...' });
    function show(j) {
      sel.value = j.mode;
      var why = j.reason ? ': ' + j.reason.replace(/\.$/, '') + '.' : '.';
      hint.textContent = 'Demo mode is ' + (j.on ? 'on' : 'off') + why + ' Auto turns it on only on a gateway with nothing but the demo.';
    }
    fetch('/system/quake2/demo/mode', { credentials: 'same-origin', cache: 'no-store' })
      .then(function (r) { return r.json(); }).then(show).catch(function () { hint.textContent = 'Unknown.'; });
    sel.addEventListener('change', function () {
      post('../demo/mode', { mode: sel.value }).then(show).catch(function (e) { hint.textContent = e.message; });
    });
    return el('div', {}, [el('div', { 'class': 'd-section', text: 'Demo Mode' }), field('Demo Mode', sel), hint]);
  }

  // The connection log's settings: how long to keep it (or Off), and the trusted proxies
  var connLoaded = false;
  function loadConnections() {
    connLoaded = false;
    fetch('/system/quake2/connections/state', { cache: 'no-store' }).then(function (r) {
      if (!r.ok) throw new Error('Unavailable (' + r.status + ')');
      return r.json();
    }).then(function (c) {
      var area = $('sConn');
      if (!area) return;
      area.innerHTML = '';
      area.className = '';
      var keep = el('select', { id: 'cKeep' });
      [[7, '7 days'], [30, '30 days'], [90, '90 days'], [365, '365 days'], [0, 'Off']].forEach(function (o) {
        var opt = el('option', { value: String(o[0]), text: o[1] });
        if (o[0] === c.keepDays) opt.selected = true;
        keep.appendChild(opt);
      });
      var kb = c.bytes < 1024 * 1024 ? Math.max(c.bytes ? 1 : 0, Math.round(c.bytes / 1024)) + ' KB' : (c.bytes / 1048576).toFixed(1) + ' MB';
      var b = function (x) { return el('b', { text: x }); };
      var t = function (x) { return document.createTextNode(x); };
      var del = el('button', { 'class': 'd-small-btn', type: 'button', text: 'Delete All Now' });
      var armed = 0;
      del.addEventListener('click', function () {
        if (Date.now() - armed > 4000) { armed = Date.now(); del.textContent = 'Click Again to Delete'; return; }
        armed = 0;
        del.disabled = true;
        post('../connections/delete').then(function () {
          del.textContent = 'Deleted';
          say('sMsg', 'The connection log is empty.', true);
        }).catch(function (e) { del.disabled = false; del.textContent = 'Delete All Now'; say('sMsg', e.message); });
      });
      setTimeout(function tick() {
        if (armed && Date.now() - armed > 4000) { armed = 0; del.textContent = 'Delete All Now'; }
        if (document.body.contains(del)) setTimeout(tick, 500);
      }, 500);
      area.appendChild(el('div', { 'class': 'fields' }, [
        field('Keep Connections', keep),
        el('div', { 'class': 'd-field' }, [el('label', { text: ' ' }), el('div', { 'class': 'd-hint', style: 'margin-top:2px', text: '7, 30, 90 or 365 days, or Off. Older days are deleted.' })])
      ]));
      area.appendChild(el('div', { 'class': 'd-hint', style: 'margin-top:-4px' }, [
        t('Each visit and game: address, time, name, browser. '),
        b(c.count.toLocaleString('en-US') + (c.count === 1 ? ' connection, ' : ' connections, ') + kb),
        t(' in user-lib/quake2/connections/. Off records nothing more (what\'s there stays) and drops the start page\'s notice.'),
        c.refused ? t(' ' + c.refused.toLocaleString('en-US') + ' not recorded since the gateway started: over the limits (10,000 games and 10,000 start page visits a day, 500 visits a day from one address).') : null
      ]));
      area.appendChild(el('div', { style: 'margin:8px 0 14px' }, [del]));
      var px = input('cProxies', 'text', { placeholder: 'None' });
      px.value = c.proxies || '';
      area.appendChild(field('Trusted Proxies', px));
      area.appendChild(el('div', { 'class': 'd-hint', style: 'margin-top:-6px' }, [
        t('The reverse proxies in front of the gateway, by their own addresses (10.20.0.5), never a range that holds players: '
          + 'their X-Forwarded-For is believed, '
          + 'for the log and the password lockouts; anyone else\'s is ignored, as anyone can send it. This browser: '),
        b(c.you || 'unknown'), t(c.via ? ', via proxy ' + c.via + '.' : ', direct.')
      ]));
      connLoaded = true;
    }).catch(function (e) {
      var area = $('sConn');
      if (area) area.textContent = e.message;
    });
  }

  // Saved first (its proxies are the likelier to be refused), then the rest
  function saveConnections() {
    if (!connLoaded || !$('cKeep')) return Promise.resolve({});
    return post('../connections/settings', { keepDays: $('cKeep').value, proxies: $('cProxies').value.trim() });
  }

  function save() {
    var required = $('sReq').checked;
    say('sMsg', 'Saving...', true);
    var connWarning = null;
    saveConnections().then(function (c) {
      connWarning = c.warning || null;
      return post('settings', {
        playRequired: required, playPassword: $('sPlayPw').value.trim(),
        maxGames: $('sMax').value, idleMinutes: $('sIdle').value, playerStorageMB: $('sStore').value,
        savesKeptDays: $('sForever').checked ? '0' : $('sKept').value,
        tagsEnabled: $('sTagsOn') ? $('sTagsOn').checked : undefined,
        tagNames: $('sTagNames') ? $('sTagNames').checked : undefined
      });
    }).then(function (j) {
      changed = true;
      return loadState().then(function () {
        var w = j.warning || connWarning;
        say('sMsg', w || (required ? 'Saved. Players now need the play password.' : 'Saved. No password is needed to play.'), !w);
      });
    }).catch(function (e) { say('sMsg', e.message); });
  }

  function showChangeMaster() {
    var area = $('sMaster');
    area.innerHTML = '';
    area.appendChild(el('div', {}, [
      field('Current Password', input('mCur', 'password')),
      field('New Password', input('mNew', 'password', { placeholder: 'At least 8 characters' })),
      field('Confirm New Password', input('mNew2', 'password')),
      msg('mMsg'),
      el('button', { 'class': 'd-small-btn', text: 'Update Master Password', onclick: function () {
        if ($('mNew').value !== $('mNew2').value) { say('mMsg', 'The passwords do not match.'); return; }
        post('password', { current: $('mCur').value, password: $('mNew').value })
          .then(function (j) { say('mMsg', j.warning || 'Master password changed.', !j.warning); })
          .catch(function (e) { say('mMsg', e.message); });
      } })
    ]));
    $('mCur').focus();
  }

  function logout() {
    post('logout').finally(function () { changed = true; close(); });
  }

  function copy(text, msgId) {
    if (!text) return;
    var done = function () { say(msgId, 'Copied.', true); };
    if (navigator.clipboard && window.isSecureContext) {
      navigator.clipboard.writeText(text).then(done).catch(function () { copyFallback(text); done(); });
    } else { copyFallback(text); done(); }
  }

  function copyFallback(text) {   // the clipboard API needs HTTPS; plain-HTTP gateways land here
    var t = el('textarea', {});
    t.value = text;
    document.body.appendChild(t);
    t.select();
    try { document.execCommand('copy'); } catch (x) { /* nothing more to try */ }
    document.body.removeChild(t);
  }

  window.openAdminSettings = function () {
    loadState().then(function () { openSettings(); }).catch(function () { openLogin(); });
  };

  loadState().then(function (s) {
    var later = false;
    try { later = sessionStorage.getItem('q2SetupLater') === '1'; } catch (x) { }
    if (s.setupRequired && !later) openSetup(false);
    else if (/[?&]settings=1/.test(location.search)) openSettings();
  }).catch(function (e) { console.warn(e.message); });
})();
