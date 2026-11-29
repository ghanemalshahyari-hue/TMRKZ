// Edge helpers for the scenario: a page signed in as a person, the live MapLibre map found through React's fibre tree (test
// only, the application is not changed), projection of lng/lat to the screen, sources and drawn features.
import { pathToFileURL } from 'node:url';
import { ROOT, BASE, API, DIR_PW, ENV } from './lib.mjs';

const { chromium } = await import(pathToFileURL(`${ROOT}/tests/acceptance/node_modules/playwright-core/index.mjs`).href);
let browser = null;
export async function openAs(user, { width = 1600, height = 950 } = {}) {
  browser ??= await chromium.launch({ channel: 'msedge', headless: true });
  const pw = user === 'admin' ? ENV.TMRKZ_PLATFORM_ADMIN_PASSWORD : DIR_PW;
  const r = await fetch(API + '/auth/directory/login', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: JSON.stringify({ username: user, password: pw }) });
  if (r.status !== 200) throw new Error(`${user} sign-in ${r.status}`);
  const cookies = r.headers.getSetCookie().map((c) => c.split(';')[0]).map((c) => ({ name: c.slice(0, c.indexOf('=')), value: c.slice(c.indexOf('=') + 1), url: BASE }));
  const ctx = await browser.newContext({ locale: 'ar-AE', timezoneId: 'Asia/Dubai', viewport: { width, height } });
  await ctx.addCookies(cookies);
  await ctx.addInitScript(() => {
    try { localStorage.setItem('tmrkz-theme', 'light'); } catch {}
    window.__maps = () => {
      const out = [];
      for (const el of document.querySelectorAll('.maplibregl-map')) {
        const key = Object.keys(el).find((k) => k.startsWith('__reactFiber$'));
        let f = key ? el[key] : null;
        let found = null;
        while (f && !found) {
          let h = f.memoizedState, n = 0;
          while (h && n++ < 80 && !found) {
            const v = h.memoizedState;
            if (v && v.current && typeof v.current.project === 'function' && typeof v.current.getCenter === 'function') found = v.current;
            else if (v && typeof v.project === 'function' && typeof v.getCenter === 'function') found = v;
            h = h.next;
          }
          f = f.return;
        }
        if (found && !out.includes(found)) out.push(found);
      }
      return out;
    };
    window.__toScreen = (lng, lat, i = 0) => {
      const m = window.__maps()[i];
      if (!m) return null;
      const p = m.project([lng, lat]);
      const r = m.getCanvasContainer().getBoundingClientRect();
      const z = r.width / m.getCanvasContainer().offsetWidth || 1;
      return { x: r.left + p.x * z, y: r.top + p.y * z };
    };
    window.__sources = (i = 0) => {
      const m = window.__maps()[i];
      if (!m) return null;
      const out = {};
      for (const [id, s] of Object.entries(m.getStyle().sources)) {
        if (s.type !== 'geojson') continue;
        const d = m.getSource(id)?.serialize?.().data ?? s.data;
        out[id] = d?.features ? d.features.length : d?.type ?? null;
      }
      return out;
    };
  });
  const page = await ctx.newPage();
  page.on('dialog', (d) => d.dismiss().catch(() => {}));
  return { ctx, page };
}
export async function closeBrowser() { await browser?.close(); browser = null; }
