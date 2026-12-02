// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The full loadout's headless test on a test gateway: node quake2-test.mjs [base URL] [shots dir]
// Starts games from the start page (its checkbox, Level and Start Game). The loadout is given on
// the gateway, so the page probes for it: "use Railgun" answers "Out of item: Railgun" (the game's
// own message, in the page's console) only without it. Dies (kill, then fire: the game's Load menu),
// loads the level's autosave from that menu (Down and Enter: its autosave slot), and loads a save of its own.
import { launch, sleep } from './cdp.mjs';

const BASE = process.argv[2] || 'http://127.0.0.1:18103';
const SHOTS = process.argv[3] || '.';
const PORTS = [9230, 9239];
let failures = 0;
const check = (ok, what) => { console.log((ok ? 'PASS ' : 'FAIL ') + what); if (!ok) failures++; };

const send = (p, text) => p.eval(`Module.ccall('q2_cmd', null, ['string'], [${JSON.stringify(text)}])`);
const inPlay = 'window.Module && Module._q2_wants_mouse && Module._q2_wants_mouse() === 1';

/** Whether the player has the railgun now (the loadout's weapons) */
async function hasRailgun(p) {
  const from = p.console.length;
  await send(p, 'use Railgun');
  await sleep(1500);
  return !p.console.slice(from).some((l) => l.includes('Out of item: Railgun'));
}

async function key(p, k, vk) {
  await p.call('Input.dispatchKeyEvent', { type: 'keyDown', key: k, code: k, windowsVirtualKeyCode: vk });
  await sleep(100);
  await p.call('Input.dispatchKeyEvent', { type: 'keyUp', key: k, code: k, windowsVirtualKeyCode: vk });
  await sleep(300);
}

/** Ends the page's game (the gateway allows 8 at once), as the bar's End Game does */
async function endGame(p) {
  await p.eval("fetch('../end', { method: 'POST', body: new URLSearchParams({ game: new URLSearchParams(location.search).get('game') }) }).then((r) => r.status)");
}

async function start(map, loadout, name) {
  const p = await launch({ ports: PORTS });
  await p.init('window.open = () => null;');
  await p.goto(BASE + '/system/quake2');
  await p.waitFor("document.getElementById('loadout') && [...document.getElementById('startMap').options].some((o) => o.value === " + JSON.stringify(map) + ")", 15000, 'start page');
  check(await p.eval("document.getElementById('loadout').checked") === false, name + ': the option is off on a new browser');
  if (loadout) await p.eval("document.getElementById('loadout').click()");
  check(await p.eval("localStorage.getItem('q2.loadout')") === (loadout ? '1' : null), name + ': remembered under q2.loadout');
  await p.eval(`(() => { const s = document.getElementById('startMap'); s.value = ${JSON.stringify(map)}; s.dispatchEvent(new Event('change')); })()`);
  await p.eval("document.getElementById('spStart').click()");
  await p.waitFor("location.pathname.includes('/client/')", 15000, 'the play page');
  await p.waitFor(inPlay, 180000, 'in ' + map);
  await sleep(3000);
  return p;
}

/** Dies, fires (the game's Load menu opens), and loads the first slot, the level's autosave */
async function dieAndLoadAutosave(p, name, viaMenu = true) {
  await sleep(4000);   // the game allows kill 5 s after spawning
  await send(p, 'kill');
  await sleep(2500);
  await send(p, '+attack');
  await sleep(200);
  await send(p, '-attack');
  await p.waitFor('!(' + inPlay + ')', 10000, 'the Load menu');
  await sleep(1000);
  await p.shot(SHOTS + '/quake2-' + name + '-load-menu.png');
  if (viaMenu) {
    await key(p, 'ArrowDown', 40);   // past Quick Save to the autosave ("ENTERING ..."), as a player would
    await key(p, 'Enter', 13);
  } else {
    // The menu keeps its cursor where it was last: the command its autosave slot sends, instead
    await key(p, 'Escape', 27);
    await send(p, 'load save0');
  }
  await sleep(4000);
  await p.waitFor(inPlay, 60000, 'back in the level from the autosave');
  await sleep(3000);
}

async function main() {
  let p = await start('base1', false, 'base1/off');
  check(!(await hasRailgun(p)), 'base1/off: blaster alone');
  await p.shot(SHOTS + '/quake2-base1-off.png');
  await endGame(p);
  await p.close();

  p = await start('base1', true, 'base1/on');
  check(await hasRailgun(p), 'base1/on: the loadout given as the first level begins');
  await sleep(1000);
  await p.shot(SHOTS + '/quake2-base1-on.png');
  await endGame(p);
  await p.goto(BASE + '/system/quake2');
  await p.waitFor("document.getElementById('loadout')", 15000, 'start page again');
  check(await p.eval("document.getElementById('loadout').checked") === true, 'base1/on: still ticked on the next visit');
  await p.close();

  p = await start('base3', false, 'base3/off');
  check(!(await hasRailgun(p)), 'base3/off: blaster alone');
  await dieAndLoadAutosave(p, 'base3-off');
  check(!(await hasRailgun(p)), 'base3/off: blaster alone after dying and loading the autosave');
  await endGame(p);
  await p.close();

  p = await start('base3', true, 'base3/on');
  check(await hasRailgun(p), 'base3/on: given as the level begins');
  await sleep(1000);
  await p.shot(SHOTS + '/quake2-base3-on.png');
  await dieAndLoadAutosave(p, 'base3-on');
  check(await hasRailgun(p), 'base3/on: given again after dying (the autosave from the Load menu)');
  // A save without the railgun (dropped), then loaded: what it holds, no loadout
  await send(p, 'use Blaster');
  await sleep(1500);
  await send(p, 'drop Railgun');
  await sleep(1500);
  check(!(await hasRailgun(p)), 'base3/on: railgun dropped for the save test');
  await send(p, 'save save5');
  await sleep(3000);
  await send(p, 'load save5');
  await sleep(4000);
  await p.waitFor(inPlay, 60000, 'back in the level from save5');
  await sleep(3000);
  check(!(await hasRailgun(p)), 'base3/on: not given on loading a save');
  await p.shot(SHOTS + '/quake2-base3-on-loaded-save.png');
  await dieAndLoadAutosave(p, 'base3-on-2', false);
  check(await hasRailgun(p), 'base3/on: given again after dying after the load');
  await endGame(p);
  await p.close();

  console.log(failures ? failures + ' FAILED' : 'all passed');
  process.exit(failures ? 1 : 0);
}
main().catch((e) => { console.error(e); process.exit(2); });
