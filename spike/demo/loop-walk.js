/* Copyright (C) 2026 Mike Dillmann (DivCurl)
   GNU General Public License v3 or later; see LICENSE.
   The presenter closing TIC-101's loop for spike/demo/loop.sh, run in the play page (joined to one
   line: semicolons, block comments only). It looks at the floor and fires single shots at a rate a
   person would pick: the damage a second that holds SP (32 a second is 72 degC) plus a little for
   the error it sees, read from the demo's own state route 10 times a second, 0.4 s late, as eyes and
   hands are, over the damage of the weapon in hand (the followed game's report). When the weapon
   runs dry the game changes it (WINDUP), and the hold goes on with the next. L.spray() holds the
   trigger (the overshoot); L.stop() lets go. */
window.L = (() => {
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
  const cmd = (c) => Module.ccall('q2_cmd', null, ['string'], [c]);
  /* damage a shot, and the shortest time between shots (s) */
  const GUNS = { 'Blaster': [10, 0.5], 'Shotgun': [48, 1.1], 'Super Shotgun': [120, 1.1], 'Machinegun': [8, 0.1], 'Chaingun': [6, 0.1],
    'Grenade Launcher': [120, 1.0], 'Rocket Launcher': [120, 0.8], 'HyperBlaster': [20, 0.1], 'Railgun': [150, 1.5] };
  const st = { on: false, shots: 0, t0: 0, last: null, seen: [], log: [], me: null };
  const say = (s) => st.log.push(Math.round((performance.now() - st.t0) / 100) / 10 + 's ' + s);
  async function state() {
    try {
      return await fetch('/system/quake2/demo/state', { cache: 'no-store' }).then((r) => r.json());
    } catch (e) {
      return st.last;
    }
  }
  /* The presenter in the followed game's last report: weapon, ammo, alive, health */
  async function me() {
    try {
      const t = await fetch('/system/quake2/demo/report', { cache: 'no-store' }).then((r) => r.text());
      for (const line of t.split('\n')) {
        const f = line.split('\t');
        if (f[0] === 'P') { return { alive: f[3] === '1', health: +f[4], weapon: f[7], ammo: +f[8], ammoName: f[9] }; }
      }
    } catch (e) { /* the next poll */ }
    return st.me;
  }
  async function poll() {
    while (st.on) {
      const s = await state();
      if (s) { st.last = s; st.seen.push(s.mirror); if (st.seen.length > 50) { st.seen.shift(); } }
      const m = await me();
      if (m && st.me && m.weapon !== st.me.weapon) { say('weapon ' + st.me.weapon + ' -> ' + m.weapon + ' (ammo ' + m.ammo + ')'); }
      st.me = m;
      await sleep(100);
    }
  }
  async function tap(ms) {
    cmd('+attack');
    await sleep(ms);
    cmd('-attack');
  }
  async function hold() {
    let acc = 0, lastT = performance.now(), lastShot = 0;
    while (st.on) {
      await sleep(50);
      const now = performance.now();
      const dt = (now - lastT) / 1000;
      lastT = now;
      if (st.spraying || now < (st.pausedUntil || 0) || st.seen.length < 5 || !st.me) { continue; }
      const m = st.seen[st.seen.length - 5];   /* what was on screen 0.4 s ago */
      const gun = GUNS[st.me.weapon] || [20, 0.5];
      const dps = Math.max(0, (m.sp - 60) / 0.6 * 1.6 + 0.6 * 32 * (m.sp - m.pv));
      acc = Math.min(1.5, acc + dps / gun[0] * dt);
      /* (a slow weapon's trigger held a little longer, so the press lands on a frame where it's ready) */
      if (acc >= 1 && now - lastShot >= gun[1] * 1000) { acc -= 1; lastShot = now; st.shots++; tap(gun[1] >= 1 ? 150 : 60); }
    }
  }
  return {
    st,
    log() { return JSON.stringify(st.log.splice(0)); },
    /* Starts holding the band */
    start() {
      st.on = true;
      st.t0 = performance.now();
      poll();
      hold();
      say('holding');
      return 'holding';
    },
    /* The trigger held for ms with the weapon in hand */
    async spray(ms) {
      st.spraying = true;
      cmd('+attack');
      await sleep(ms);
      cmd('-attack');
      st.spraying = false;
      say('sprayed ' + ms + ' ms with ' + (st.me && st.me.weapon));
      return 'sprayed ' + ms + ' ms';
    },
    /* The railgun's slugs gone, and the trigger left alone for ms (the empty click noticed): then the
       next shot makes the game change weapons */
    dry(ms) {
      cmd('give slugs 0');
      st.pausedUntil = performance.now() + ms;
      say('railgun dry');
      return 'railgun dry';
    },
    stop() { st.on = false; say('stopped after ' + st.shots + ' shots'); return 'stopped after ' + st.shots + ' shots'; },
    /* Resolves when the state route says so (cond gets the whole state), or after ms */
    until(cond, ms) {
      const t0 = performance.now();
      return new Promise((r) => {
        const f = async () => {
          const s = await state();
          if (s && cond(s)) {
            const m = s.mirror;
            r('after ' + Math.round(performance.now() - t0) + ' ms: PV ' + m.pv + ' SP ' + m.sp + ' OUT ' + m.out + ' PID ' + m.pid + ' windup ' + m.windup
              + ' IAE ' + m.iae + '/' + m.iaePid + ' tol ' + m.inTol + '/' + m.inTolPid + ' line ' + m.line + ' alarm ' + ((s.alarm || {}).displayPath || '-'));
          } else if (performance.now() - t0 > ms) { r('timed out'); } else { setTimeout(f, 150); }
        };
        f();
      });
    },
  };
})();
'loop ready';
