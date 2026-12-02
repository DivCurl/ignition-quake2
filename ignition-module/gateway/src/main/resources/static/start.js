// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The start page: the Player bar's settings (kept in this browser, read by the play page),
// starting a game or hosting a match (with the play password when the admin requires one),
// joining a match (also from a shared link: ?match=ID), continuing and ending games, and the
// uptime clock. Admin Settings are admin.js's.
(() => {
  const $ = (id) => document.getElementById(id);
  const load = (k, d) => { try { const v = localStorage.getItem(k); return v === null ? d : v; } catch (e) { return d; } };
  const store = (k, v) => { try { localStorage.setItem(k, v); } catch (e) { /* this visit only */ } };

  // The Player bar and skill: the play page reads q2.name and q2.resolution, q2.renderer picks its
  // build (client/renderer.js, which the in-game Video menu also sets), and q2.extras (all, music
  // or none) is what the game data loader downloads besides the game (client/q2data.js); q2.diag
  // (on or off) is the Diagnostics switch (client/q2diag.js); q2.fps ("120", "60" or "display")
  // the frame rate cap (client/q2pace.js)
  // The name in the game (q2.name, for the play page): the signed-in player's, else Name in
  // Matches (q2.matchName), which an anonymous player may leave empty
  const signedAs = ($('acct') && $('acct').dataset.player) || '';
  const syncName = () => store('q2.name', signedAs || $('name').value.trim());
  if (!signedAs) {
    $('name').value = load('q2.matchName', '');
    $('name').addEventListener('input', () => { store('q2.matchName', $('name').value.trim()); syncName(); });
  }
  syncName();
  const fields = { renderer: ['q2.renderer', 'gles3'], resolution: ['q2.resolution', 'native'],
    extras: ['q2.extras', 'music'], fps: ['q2.fps', '120'], diag: ['q2.diag', 'off'], game: ['q2.game', 'baseq2'], skill: ['q2.skill', '1'] };
  for (const [id, [key, def]] of Object.entries(fields)) {
    const el = $(id);
    if (!el) continue;
    el.value = load(key, def);
    if (el.value === '' && el.tagName === 'SELECT') el.value = def;
    el.addEventListener('change', () => store(key, el.value.trim()));
    el.addEventListener('input', () => store(key, el.value.trim()));
  }

  // Level: the chosen game's campaign levels in order, with their titles (the first is the
  // default); Music & Movies: its sizes
  const levels = JSON.parse((document.getElementById('mpMaps') || {}).textContent || '{}');
  const showStart = () => {
    const opt = $('game').selectedOptions[0];
    const list = ((levels[$('game').value] || {}).sp) || [];
    const sel = $('startMap');
    if (list.length) {
      sel.innerHTML = '';
      for (const [name, title] of list) {
        const o = document.createElement('option');
        o.value = name;
        o.textContent = title ? name + ' (' + title + ')' : name;
        sel.appendChild(o);
      }
    }
    if (!opt || !$('extras')) return;
    const music = +opt.dataset.music || 0, movies = +opt.dataset.movies || 0;
    const mb = (n) => n > 0 ? ' (' + n + ' MB)' : '';
    $('extras').options[0].textContent = 'Music and movies' + mb(music + movies);
    $('extras').options[1].textContent = 'Music only' + mb(music);
  };
  $('game').addEventListener('change', showStart);
  showStart();

  // Start with Full Health, Armor and Weapons, on any level: off unless this browser turned it on
  // (a key of its own: the old q2.kit meant on unless turned off)
  const loadout = $('loadout');
  loadout.checked = load('q2.loadout', '0') === '1';
  loadout.addEventListener('change', () => store('q2.loadout', loadout.checked ? '1' : '0'));

  const playPage = (game, gamedir) => '/system/quake2/client/' + ($('renderer').value === 'soft' ? 'soft.html' : 'index.html')
    + '?game=' + encodeURIComponent(game) + (gamedir && gamedir !== 'baseq2' ? '&gamedir=' + encodeURIComponent(gamedir) : '');

  // Games open in a tab of their own, so the start page stays open: one tab, reused by the next
  // game. Browsers allow a new tab only while handling a click, so it is opened at the click,
  // before the gateway is asked, and shows the game once it has started (closed again if it
  // can't). Without a tab (blocked, or no click: a signed-in player's shared link), the game
  // opens here.
  const GAME_TAB = 'quake2-game';
  // This page in the game's own tab (its Back with the start page's tab gone, a quit's countdown,
  // a typed address) would find itself by that name, and the next game would load over it
  if (window.name === GAME_TAB) window.name = '';
  let openedGame = false;
  let heldTab = null;   // opened at the play password's click, for the game it lets start
  const openTab = () => {
    const held = heldTab;
    heldTab = null;
    if (held && !held.closed) return held;
    try {
      return window.open('', GAME_TAB);
    } catch (e) {
      return null;
    }
  };
  // A click (or key) is being handled: a tab may open now
  const clicked = () => !!(navigator.userActivation && navigator.userActivation.isActive);
  const showGame = (tab, url) => {
    if (!tab || tab.closed) {
      location.href = url;
      return;
    }
    tab.location.href = url;
    tab.focus();
    openedGame = true;
    setTimeout(() => location.reload(), 1500);   // the new game in the Games table, Continue
  };
  const dropTab = (tab) => {
    try {
      if (tab && !tab.closed && tab.location.href === 'about:blank') tab.close();
    } catch (e) { /* the game tab's page: leave it */ }
  };
  // Back from the game tab (it closes itself): the games as they are now
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden && openedGame) location.reload();
  });

  const post = async (path, params) => {
    const r = await fetch('/system/quake2/' + path, { method: 'POST', body: new URLSearchParams(params) });
    const j = await r.json().catch(() => ({}));
    if (!r.ok) throw Object.assign(new Error(j.error || ('HTTP ' + r.status)), { needPassword: !!j.needPassword });
    return j;
  };

  const startGame = async () => {
    const btn = $('spStart');
    btn.disabled = true;
    $('spErr').textContent = '';
    const tab = openTab();
    try {
      const j = await post('start', { game: $('game').value, skill: $('skill').value, map: $('startMap').value,
        loadout: loadout.checked ? '1' : '0', name: $('name').value.trim() });
      showGame(tab, playPage(j.game, j.gamedir));
      btn.disabled = false;
    } catch (e) {
      dropTab(tab);
      btn.disabled = false;
      if (e.needPassword) askPlayPassword(startGame, true);
      else $('spErr').textContent = e.message;
    }
  };
  $('spStart').addEventListener('click', startGame);

  // ---- Multiplayer ----

  // The chosen mode's maps for the chosen game (CTF: its own game and maps)
  const maps = JSON.parse(($('mpMaps') || {}).textContent || '{}');
  const showMode = () => {
    const mode = $('mpMode').value, ctf = mode === 'ctf';
    for (const e of document.querySelectorAll('.dm-only')) e.style.display = mode === 'coop' ? 'none' : '';
    for (const e of document.querySelectorAll('.coop-only')) e.style.display = mode === 'coop' ? '' : 'none';
    for (const e of document.querySelectorAll('.not-ctf')) e.style.display = ctf ? 'none' : '';
    const g = maps[ctf ? 'ctf' : $('mpGame').value] || {};
    const list = (mode === 'coop' ? g.coop : g.dm) || [];
    const sel = $('mpMap'), was = sel.value;
    sel.innerHTML = '';
    for (const [name, title] of list) {
      const o = document.createElement('option');
      o.value = name;
      o.textContent = title ? name + ' (' + title + ')' : name;
      sel.appendChild(o);
    }
    if ([...sel.options].some((o) => o.value === was)) sel.value = was;
  };
  $('mpMode').addEventListener('change', showMode);
  $('mpGame').addEventListener('change', showMode);
  showMode();

  // Host and Play, or Start Server Only (the match then shows under Matches, ready to share)
  const host = async (serverOnly) => {
    const btn = $(serverOnly ? 'mpServer' : 'mpHost');
    btn.disabled = true;
    $('mpErr').textContent = '';
    const tab = serverOnly ? null : openTab();
    try {
      const j = await post('start', {
        mode: $('mpMode').value, game: $('mpGame').value, map: $('mpMap').value, maxPlayers: $('mpMax').value,
        fragLimit: $('mpFrag').value, timeLimit: $('mpTime').value, skill: $('mpSkill').value,
        name: $('name').value.trim(), join: serverOnly ? '0' : '1',
        persistent: $('mpPersist') && $('mpPersist').checked ? '1' : '0'
      });
      if (j.match) {
        dropTab(tab);
        location.href = '/system/quake2/?match=' + encodeURIComponent(j.match) + '&hosted=1';
      } else {
        showGame(tab, playPage(j.game, j.gamedir));
        btn.disabled = false;
      }
    } catch (e) {
      dropTab(tab);
      btn.disabled = false;
      if (e.needPassword) askPlayPassword(() => host(serverOnly), !serverOnly);
      else $('mpErr').textContent = e.message;
    }
  };
  // A match needs a name: the signed-in player's, else Name in Matches. An anonymous player is
  // asked for one when it is empty, and always when arriving by a shared link (prefilled with the
  // name used before), before joining. The dialog's button is a click, so the game's tab can open
  // (A typed name the gateway wouldn't take is asked for again.) onCancel: the dialog was closed
  let nameThen = null, nameOnCancel = null;
  const validName = (v) => /^[A-Za-z0-9 _.-]{1,15}$/.test(v);
  const askName = (title, button, then, always, onCancel) => {
    const typed = $('name').value.trim();
    if (signedAs || (validName(typed) && !always)) return then();
    nameThen = then;
    nameOnCancel = onCancel || null;
    $('nameTitle').textContent = title;
    $('nameOk').textContent = button;
    $('nameAsk').value = typed;
    $('nameMsg').textContent = '';
    $('nameDialog').classList.add('visible');
    setTimeout(() => $('nameAsk').focus(), 50);
  };
  const closeName = () => $('nameDialog').classList.remove('visible');
  const cancelName = () => {
    closeName();
    if (nameOnCancel) nameOnCancel();
  };
  const submitName = () => {
    const v = $('nameAsk').value.trim().replace(/\s+/g, ' ');
    if (!validName(v)) {
      $('nameMsg').textContent = 'A name is 1 to 15 letters, digits, spaces, dots, dashes or underscores.';
      return;
    }
    $('name').value = v;
    store('q2.matchName', v);
    syncName();
    closeName();
    if (nameThen) nameThen();
  };
  $('nameOk').addEventListener('click', submitName);
  $('nameAsk').addEventListener('keydown', (e) => {
    if (e.key === 'Enter') submitName();
    if (e.key === 'Escape') cancelName();
  });
  $('nameCancel').addEventListener('click', cancelName);
  // Signing in reloads the page; a shared link's ?match= is kept, so it joins under the sign-in name
  $('nameSignIn').addEventListener('click', () => { closeName(); openSignIn(false); });

  $('mpHost').addEventListener('click', () => askName('Host a Match', 'Host and Play', () => host(false)));
  $('mpServer').addEventListener('click', () => host(true));

  // Join a match, under the sign-in name or Name in Matches
  const join = async (id, btn, here) => {
    if (btn) btn.disabled = true;
    $('joinErr').textContent = '';
    const tab = here ? null : openTab();
    try {
      const j = await post('join', { match: id, name: $('name').value.trim() });
      showGame(tab, playPage(j.game, j.gamedir));
      if (btn) btn.disabled = false;
    } catch (e) {
      dropTab(tab);
      if (btn) btn.disabled = false;
      if (e.needPassword) askPlayPassword(() => join(id, btn), true);
      else $('joinErr').textContent = e.message;
    }
  };
  for (const b of document.querySelectorAll('.join-btn')) {
    b.addEventListener('click', () => askName('Join Match', 'Join', () => join(b.dataset.match, b)));
  }
  for (const b of document.querySelectorAll('.link-btn')) {
    b.addEventListener('click', () => {
      const link = location.origin + '/system/quake2/join?match=' + b.dataset.match;
      const done = () => { b.textContent = 'Copied'; setTimeout(() => { b.textContent = 'Link'; }, 1500); };
      if (navigator.clipboard && window.isSecureContext) navigator.clipboard.writeText(link).then(done, () => prompt('Link to this match:', link));
      else prompt('Link to this match:', link);   // the clipboard API needs HTTPS
    });
  }

  // A shared link (?match=ID): that match in view, joined once a name is chosen (or why not). The
  // link is then taken out of the address, so a reload (the page reloads itself after a game
  // opens, and on returning from the game's tab) or the Back button doesn't join again; signing in
  // from the name dialog keeps it, to join under the new sign-in after the reload
  const linked = new URLSearchParams(location.search).get('match');
  const dropLink = () => { if (location.search) history.replaceState(null, '', location.pathname); };
  if (linked) {
    const row = document.querySelector('tr[data-match="' + CSS.escape(linked) + '"]');
    if (row) {
      row.classList.add('picked');
      row.scrollIntoView({ block: 'center' });
      const b = row.querySelector('.join-btn');
      // Start Server Only brings its host here too (hosted=1): they choose whether to join
      if (b && !b.disabled && !new URLSearchParams(location.search).has('hosted')) {
        // The dialog's Join is a click: the game's tab opens. A signed-in player joins at once,
        // without one, so here
        askName('Join Match', 'Join', () => { dropLink(); join(linked, b, !clicked()); }, true, dropLink);
      } else {
        dropLink();
      }
    } else {
      $('joinErr').textContent = 'That match has ended.';
      dropLink();
    }
  }

  // The play password (when the admin requires one): entering it sets a play pass cookie, then
  // the start goes ahead. game: the start opens a game, so its tab opens at this click, not after
  // the password is checked (a tab opened then may be a blocked pop-up)
  const dialog = $('playDialog'), pw = $('playPw'), msg = $('playMsg');
  let retry = null, retryGame = false;
  const askPlayPassword = (again, game) => {
    retry = again;
    retryGame = !!game;
    msg.textContent = '';
    pw.value = '';
    dialog.classList.add('visible');
    setTimeout(() => pw.focus(), 50);
  };
  const closePlayPassword = () => dialog.classList.remove('visible');
  const submitPlayPassword = async () => {
    msg.textContent = '';
    const tab = retryGame ? openTab() : null;
    try {
      await post('auth', { password: pw.value });
      closePlayPassword();
      heldTab = tab;
      if (retry) retry();
    } catch (e) {
      dropTab(tab);
      msg.textContent = e.message;
      pw.select();
    } finally {
      if (heldTab) dropTab(heldTab);   // not taken: no game started
      heldTab = null;
    }
  };
  $('playOk').addEventListener('click', submitPlayPassword);
  pw.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') submitPlayPassword();
    if (e.key === 'Escape') closePlayPassword();
  });
  $('playCancel').addEventListener('click', closePlayPassword);
  $('playAdmin').addEventListener('click', () => { closePlayPassword(); window.openAdminSettings(); });
  $('adminLink').addEventListener('click', (e) => { e.preventDefault(); window.openAdminSettings(); });

  // ---- Sign In: a name and a password find the player's saves on the gateway, from any browser ----
  // A pair the gateway hasn't seen asks before making a new player (a mistyped password shows
  // there), and offers the anonymous game being played now: its saves become the new player's
  const sd = $('signDialog');
  const signPane = (pane) => {
    $('signForm').style.display = pane === 'form' ? '' : 'none';
    $('signNew').style.display = pane === 'new' ? '' : 'none';
  };
  const say = (el, text, ok) => { el.className = 'd-msg' + (ok ? ' ok' : ''); el.textContent = text; };
  const openSignIn = (keepPassword) => {
    signPane('form');
    say($('signMsg'), '');
    if (!keepPassword) $('signPw').value = '';
    sd.classList.add('visible');
    setTimeout(() => ($('signName').value ? $('signPw') : $('signName')).focus(), 50);
  };
  const closeSignIn = () => sd.classList.remove('visible');
  const plural = (n, what) => n + ' ' + what + (n === 1 ? '' : 's');
  const DAY = 86400000;
  const ago = (ms) => { const d = Math.floor(ms / DAY); return d <= 0 ? 'today' : d === 1 ? 'yesterday' : d + ' days ago'; };
  const ahead = (ms) => { const d = Math.ceil(ms / DAY); return d <= 0 ? 'today' : d === 1 ? 'tomorrow' : d + ' days from now'; };
  const welcome = (j) => {
    if (j.created && j.keepFailed) return 'Welcome, ' + j.name + '. Your saves are kept from now on; the game you were playing had just ended, so its saves could not be kept.';
    if (j.created) return 'Welcome, ' + j.name + '. Your saves are kept from now on.';
    if (!j.saves && j.savesDeleted) {
      return 'Welcome back, ' + j.name + ': your saves were deleted after ' + plural(j.savesDeletedDays, 'day') + ' without play.';
    }
    let s = 'Welcome back, ' + j.name + ': ' + plural(j.saves, 'save') + ', last played ' + ago(j.now - j.lastPlayed);
    if (j.saves && j.keptDays) s += ' (kept until ' + ahead(j.lastPlayed + j.keptDays * DAY - j.now) + ')';
    return s + '.';
  };
  const signIn = async (create) => {
    const msg = create ? $('signNewMsg') : $('signMsg');
    const buttons = [$('signOk'), $('signCreate')];
    say(msg, create ? 'Creating the player...' : 'Checking...', true);
    buttons.forEach((b) => { b.disabled = true; });
    try {
      const keep = $('signKeepRow').style.display !== 'none' && $('signKeep').checked;
      const j = await post('player/signin', { name: $('signName').value.trim(), password: $('signPw').value,
        create: create ? '1' : '0', keep: keep ? '1' : '0' });
      if (j.new) {
        $('signNewName').textContent = j.name;
        $('signNewName2').textContent = j.name;
        $('signCreate').textContent = 'Create Player ' + j.name;
        $('signKeepRow').style.display = j.anonGame ? '' : 'none';
        $('signKeepText').textContent = j.anonSaves > 0
          ? 'Keep the ' + plural(j.anonSaves, 'save') + ' from the game you\'re playing now, as ' + j.name + '\'s'
          : 'Keep the saves you make in the game you\'re playing now, as ' + j.name + '\'s';
        say($('signNewMsg'), '');
        signPane('new');
        return;
      }
      say(msg, welcome(j), true);
      setTimeout(() => location.reload(), 1600);   // the Player bar, signed in
    } catch (e) {
      if (e.needPassword) {
        closeSignIn();
        askPlayPassword(() => { sd.classList.add('visible'); signIn(create); });
      } else {
        say(msg, e.message);
      }
    } finally {
      buttons.forEach((b) => { b.disabled = false; });
    }
  };
  if ($('signIn')) $('signIn').addEventListener('click', () => openSignIn(false));
  if ($('signOut')) {
    $('signOut').addEventListener('click', async () => {
      await post('player/signout', {}).catch(() => {});
      location.reload();
    });
  }
  $('signOk').addEventListener('click', () => signIn(false));
  $('signCreate').addEventListener('click', () => signIn(true));
  $('signBack').addEventListener('click', () => openSignIn(false));
  $('signCancel').addEventListener('click', closeSignIn);
  for (const id of ['signName', 'signPw']) {
    $(id).addEventListener('keydown', (e) => {
      if (e.key === 'Enter') signIn(false);
      if (e.key === 'Escape') closeSignIn();
    });
  }

  // ---- Saves: a signed-in player's, to load (a new game from the save) or delete ----
  const loadSave = async (gamedir, slot, btn, err) => {
    if (btn) btn.disabled = true;
    err.textContent = '';
    const tab = openTab();
    try {
      const j = await post('start', { game: gamedir, load: slot, skill: $('skill').value });
      showGame(tab, playPage(j.game, j.gamedir));
    } catch (e) {
      dropTab(tab);
      if (e.needPassword) askPlayPassword(() => loadSave(gamedir, slot, btn, err), true);
      else err.textContent = e.message;
    } finally {
      if (btn) btn.disabled = false;
    }
  };
  // "12 min ago · Nov 29, 10:52 PM", in this browser's time zone
  const savedWhen = (t) => {
    const s = Math.max(0, (Date.now() - t) / 1000), days = Math.floor(s / 86400);
    const ago = s < 60 ? 'Just now' : s < 3600 ? Math.floor(s / 60) + ' min ago' : s < 86400 ? Math.floor(s / 3600) + ' h ago'
      : days === 1 ? 'Yesterday' : days + ' days ago';
    return ago + ' · ' + new Date(t).toLocaleString(undefined, { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' });
  };
  for (const row of document.querySelectorAll('.save')) {
    const at = row.querySelector('.save-when');
    at.textContent = savedWhen(+at.dataset.time);
    at.title = new Date(+at.dataset.time).toLocaleString();
    const load = row.querySelector('.save-load');
    load.addEventListener('click', () => loadSave(row.dataset.game, row.dataset.save, load, $('savesErr')));
    // Delete: a second click within 4 s
    const del = row.querySelector('.save-delete');
    let undo = null;
    del.addEventListener('click', async () => {
      if (!del.classList.contains('confirm')) {
        del.classList.add('confirm');
        del.textContent = 'Sure?';
        undo = setTimeout(() => { del.classList.remove('confirm'); del.textContent = 'Delete'; }, 4000);
        return;
      }
      clearTimeout(undo);
      del.disabled = true;
      try {
        await post('player/deletesave', { game: row.dataset.game, save: row.dataset.save });
        location.reload();   // the list, Continue and the Player bar's count, all current
      } catch (e) {
        $('savesErr').textContent = e.message;
        del.disabled = false;
        del.classList.remove('confirm');   // a new try starts with the first click again
        del.textContent = 'Delete';
      }
    });
  }
  if ($('savesSignIn')) $('savesSignIn').addEventListener('click', (e) => { e.preventDefault(); openSignIn(false); });

  // Continue My Game: the running game; without one, the signed-in player's newest save
  $('spContinue').addEventListener('click', () => {
    const c = $('spContinue').dataset;
    if (c.game) showGame(openTab(), playPage(c.game, c.gamedir));
    else if (c.load) loadSave(c.loadgame, c.load, $('spContinue'), $('spErr'));
  });

  for (const b of document.querySelectorAll('.end-btn')) {
    b.addEventListener('click', async () => {
      // A match: everyone in it is disconnected. The admin's End on another browser's game: its
      // player is disconnected
      if (b.closest('tr[data-match]')) {
        if (!confirm('End this match? Every player in it is disconnected.')) return;
      } else if (b.dataset.other) {
        if (!confirm(b.dataset.anon ? 'End this game? Its player is disconnected, and as they play anonymously, its saves are deleted.'
          : 'End this game? Its player is disconnected; their saves are kept.')) return;
      } else if (b.dataset.anon && !confirm('End this game? You are playing anonymously: its saves are deleted.')) return;
      b.disabled = true;
      try {
        await post('end', { game: b.dataset.game });
        location.reload();
      } catch (e) {
        ($('endErr') || $('joinErr')).textContent = e.message;
        b.disabled = false;
      }
    });
  }

  // The uptime shown at page load, ticking
  const el = $('uptime');
  if (el) {
    const t0 = Date.now(), s0 = +el.dataset.start;
    const fmt = (s) => { const d = Math.floor(s / 86400), h = Math.floor(s / 3600) % 24, m = Math.floor(s / 60) % 60;
      return (d ? d + 'd ' : '') + (d || h ? h + 'h ' : '') + m + 'm ' + (s % 60) + 's'; };
    setInterval(() => { el.textContent = 'Uptime: ' + fmt(s0 + Math.floor((Date.now() - t0) / 1000)); }, 1000);
  }
})();
