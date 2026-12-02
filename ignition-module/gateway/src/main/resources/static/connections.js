// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The Connections page (the admin's): the connection log from /system/quake2/connections/list,
// newest first, grouped by day, with filters by name, address and date (the last 7 days at
// first), 50 rows at a time, and [Download CSV] with the same filters. Times are in this
// browser's time zone. Fetches again every minute while it's visible.
(() => {
  'use strict';

  const BASE = '/system/quake2/';
  const PAGE = 50;
  const $ = (id) => document.getElementById(id);
  const DAYS = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];
  const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
  const p2 = (n) => (n < 10 ? '0' : '') + n;
  const hm = (ms) => { const d = new Date(ms); return p2(d.getHours()) + ':' + p2(d.getMinutes()); };
  const md = (d) => MONTHS[d.getMonth()] + ' ' + d.getDate();
  const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const iso = (d) => d.getFullYear() + '-' + p2(d.getMonth() + 1) + '-' + p2(d.getDate());

  let shown = PAGE;
  let last = null;

  function defaults() {
    const today = new Date();
    const from = new Date(today);
    from.setDate(from.getDate() - 6);
    $('cxName').value = '';
    $('cxAddr').value = '';
    $('cxFrom').value = iso(from);
    $('cxTo').value = iso(today);
  }

  /** The filters as query parameters: from and to as this browser's midnights, in ms. */
  function params() {
    const p = new URLSearchParams();
    const from = $('cxFrom').value ? new Date($('cxFrom').value + 'T00:00:00') : null;
    const to = $('cxTo').value ? new Date($('cxTo').value + 'T00:00:00') : null;
    if (from && !isNaN(from)) p.set('from', String(from.getTime()));
    if (to && !isNaN(to)) { to.setDate(to.getDate() + 1); p.set('to', String(to.getTime())); }
    if ($('cxName').value.trim()) p.set('name', $('cxName').value.trim());
    if ($('cxAddr').value.trim()) p.set('address', $('cxAddr').value.trim());
    return p;
  }

  function duration(ms) {
    const s = Math.max(0, Math.round(ms / 1000));
    if (s < 60) return Math.max(1, s) + ' s';
    const m = Math.round(s / 60);
    if (m < 60) return m + ' min';
    return Math.floor(m / 60) + ' h ' + (m % 60) + ' min';
  }

  function size(b) {
    return b >= 1048576 ? (b / 1048576).toFixed(1) + ' MB' : Math.max(b ? 1 : 0, Math.round(b / 1024)) + ' KB';
  }

  const GAMES = { baseq2: '', xatrix: 'The Reckoning', rogue: 'Ground Zero' };
  const MODES = { deathmatch: 'Deathmatch', coop: 'Co-op', ctf: 'ThreeWave CTF' };

  /** "Start page", "Single player" (with a mission pack's name), or the match's mode and its id. */
  function game(r) {
    if (r.game === 'start') return '<td class="dim">Start page</td>';
    if (r.game === 'single') {
      const pack = GAMES[r.mode] != null ? GAMES[r.mode] : r.mode;
      return '<td>Single player' + (pack ? ' <span class="dim">' + esc(pack) + '</span>' : '') + '</td>';
    }
    return '<td>' + esc(MODES[r.mode] || 'Match') + ' <span class="dim">' + esc(r.match) + '</span></td>';
  }

  /** The first map, and the last when the game moved on. */
  function maps(r) {
    return esc(r.map) + (r.lastMap ? ' <span class="dim">to</span> ' + esc(r.lastMap) : '');
  }

  function render(j) {
    const now = j.now;
    // the stats bar
    const bar = $('cxBar');
    const links = bar.querySelector('.stat-links');
    bar.replaceChildren();
    const oldest = j.oldest ? new Date(j.oldest + 'T00:00:00') : null;
    const items = ['Connections',
      j.keepDays > 0 ? 'Kept ' + j.keepDays + ' days' + (oldest ? ' (since ' + md(oldest) + ')' : '') : 'Off: nothing new is recorded',
      j.count.toLocaleString('en-US') + (j.count === 1 ? ' connection' : ' connections') + ' · ' + size(j.bytes) + ' on the gateway']
      .concat(j.refused ? [j.refused.toLocaleString('en-US') + ' not recorded (over the limits)'] : [])
      .concat(['Updated ' + hm(Date.now())]);
    items.forEach((t, i) => {
      if (i) { const sp = document.createElement('span'); sp.className = 'sep'; sp.textContent = '|'; bar.appendChild(sp); }
      const x = document.createElement('span'); x.textContent = t; bar.appendChild(x);
    });
    bar.appendChild(links);
    // the summary
    const from = new Date($('cxFrom').value + 'T00:00:00'), to = new Date($('cxTo').value + 'T00:00:00');
    const span = !isNaN(from) && !isNaN(to) ? ', ' + md(from) + ' to ' + md(to) : '';
    $('cxSummary').innerHTML = '<b>' + j.total.toLocaleString('en-US') + '</b> ' + (j.total === 1 ? 'connection' : 'connections')
      + ' from <b>' + j.addresses + '</b> ' + (j.addresses === 1 ? 'address' : 'addresses') + span
      + (j.connectedNow ? ' &middot; <span class="ok">' + j.connectedNow + ' connected now</span>' : '');
    // the rows, by day
    const out = [];
    let day = '';
    j.rows.forEach((r) => {
      const d = new Date(r.t0);
      const key = d.toDateString();
      if (key !== day) {
        day = key;
        out.push(`<tr class="day"><td colspan="7">${DAYS[d.getDay()]}, ${md(d)}</td></tr>`);
      }
      const end = r.open ? 'now' : r.t1 != null ? hm(r.t1) : '?';
      const dur = r.open ? duration(now - r.t0) : r.t1 != null ? duration(r.t1 - r.t0) : '–';
      const cls = r.signed ? 'signed' : r.game === 'start' && !r.signed ? 'anon' : '';
      out.push(`<tr${r.open ? ' class="now"' : ''}><td>${hm(r.t0)}&ndash;${end}</td><td class="num${r.open ? ' ok' : ''}">${dur}</td>`
        + `<td${cls ? ' class="' + cls + '"' : ''}>${esc(r.name)}</td><td>${esc(r.addr)}${r.via ? '<span class="via">via proxy ' + esc(r.via) + '</span>' : ''}</td>`
        + `<td>${esc(r.ua)}</td>${game(r)}<td>${maps(r)}</td></tr>`);
    });
    $('cxRows').innerHTML = out.length ? out.join('') : '<tr><td colspan="7" class="dim">No connections match.</td></tr>';
    $('cxMore').hidden = j.rows.length >= j.total;
    $('cxShowing').textContent = 'Showing ' + j.rows.length + ' of ' + j.total.toLocaleString('en-US')
      + '. Names in green are signed in; the others were typed to join a match. Times in this browser’s time zone.';
  }

  async function load() {
    const p = params();
    p.set('offset', '0');
    p.set('limit', String(shown));
    try {
      const r = await fetch(BASE + 'connections/list?' + p, { cache: 'no-store' });
      if (r.status === 403) { location.reload(); return; }   // logged out: the page asks for the login
      if (!r.ok) throw new Error('The gateway answered ' + r.status + '.');
      last = await r.json();
      $('cxError').textContent = '';
      render(last);
    } catch (e) {
      $('cxError').textContent = 'Could not load the connection log: ' + e.message;
    }
  }

  let typing = 0;
  const changed = () => { clearTimeout(typing); typing = setTimeout(() => { shown = PAGE; load(); }, 300); };
  ['cxName', 'cxAddr'].forEach((id) => $(id).addEventListener('input', changed));
  ['cxFrom', 'cxTo'].forEach((id) => $(id).addEventListener('change', changed));
  $('cxClear').addEventListener('click', () => { defaults(); shown = PAGE; load(); });
  $('cxMore').addEventListener('click', () => { shown += PAGE; load(); });
  $('cxCsv').addEventListener('click', () => {
    const p = params();
    try { p.set('tz', Intl.DateTimeFormat().resolvedOptions().timeZone || ''); } catch (e) { /* the gateway's zone */ }
    location.href = BASE + 'connections/csv?' + p;
  });
  setInterval(() => { if (document.visibilityState === 'visible') load(); }, 60000);
  defaults();
  load();
})();
