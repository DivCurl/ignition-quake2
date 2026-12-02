// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// A small headless Chrome driver over the DevTools protocol (Node 22+, no packages), for the full
// loadout's tests: one browser, one page, evaluate, wait, screenshot, and the page's console.
import { spawn } from 'node:child_process';
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import net from 'node:net';

const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe';
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const free = (port) => new Promise((res) => {
  const s = net.createServer();
  s.once('error', () => res(false));
  s.listen(port, '127.0.0.1', () => s.close(() => res(true)));
});

export async function launch({ ports, gpu = true, window = '1280,800' }) {
  let port = 0;
  for (let p = ports[0]; p <= ports[1] && !port; p++) if (await free(p)) port = p;
  if (!port) throw new Error('no free DevTools port in ' + ports.join('-'));
  const profile = mkdtempSync(join(tmpdir(), 'loadout-'));
  const args = ['--headless=new', '--remote-debugging-port=' + port, '--user-data-dir=' + profile,
    '--window-size=' + window, '--autoplay-policy=no-user-gesture-required', '--no-first-run',
    '--no-default-browser-check', 'about:blank'];
  if (gpu) args.unshift('--enable-gpu', '--use-angle=default');
  const proc = spawn(CHROME, args, { stdio: 'ignore' });
  let target;
  for (let i = 0; i < 100 && !target; i++) {
    await sleep(100);
    try {
      const list = await (await fetch('http://127.0.0.1:' + port + '/json/list')).json();
      target = list.find((t) => t.type === 'page');
    } catch (e) { /* not up yet */ }
  }
  if (!target) throw new Error('Chrome did not come up');
  const ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0;
  const pending = new Map();
  const consoleLines = [];
  ws.onmessage = (m) => {
    const msg = JSON.parse(m.data);
    if (msg.id && pending.has(msg.id)) {
      const { res, rej } = pending.get(msg.id);
      pending.delete(msg.id);
      if (msg.error) rej(new Error(JSON.stringify(msg.error))); else res(msg.result);
    } else if (msg.method === 'Runtime.consoleAPICalled') {
      consoleLines.push(msg.params.args.map((a) => a.value ?? a.description ?? '').join(' '));
    }
  };
  const call = (method, params = {}) => new Promise((res, rej) => {
    const n = ++id;
    pending.set(n, { res, rej });
    ws.send(JSON.stringify({ id: n, method, params }));
  });
  await call('Runtime.enable');
  await call('Page.enable');
  await call('Emulation.setFocusEmulationEnabled', { enabled: true });
  const page = {
    port,
    console: consoleLines,
    call,
    async eval(expression) {
      const r = await call('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
      if (r.exceptionDetails) throw new Error('eval: ' + (r.exceptionDetails.exception?.description || r.exceptionDetails.text));
      return r.result.value;
    },
    async init(source) { await call('Page.addScriptToEvaluateOnNewDocument', { source }); },
    async goto(url) { await call('Page.navigate', { url }); await sleep(500); },
    async waitFor(expression, ms, what) {
      const end = Date.now() + ms;
      for (;;) {
        let v;
        try { v = await page.eval(expression); } catch (e) { v = undefined; }
        if (v) return v;
        if (Date.now() > end) throw new Error('timed out waiting for ' + (what || expression));
        await sleep(250);
      }
    },
    async shot(file) {
      const r = await call('Page.captureScreenshot', { format: 'png' });
      writeFileSync(file, Buffer.from(r.data, 'base64'));
    },
    async close() {
      try { ws.close(); } catch (e) { /* gone */ }
      proc.kill();
      await sleep(500);
      try { rmSync(profile, { recursive: true, force: true }); } catch (e) { /* Chrome may hold it a moment */ }
    },
  };
  return page;
}
