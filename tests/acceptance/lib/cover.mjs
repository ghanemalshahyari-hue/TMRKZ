// COVER=<name>: the pages are the marked copy (coverage/vite.cover.config.mjs) and every control seen and really used is written down, with
// every operation of the server that was called. The application, its server and its data are otherwise the same.
import { appendFileSync, existsSync, mkdirSync, readFileSync } from 'node:fs';
import { extname } from 'node:path';
const DIST = new URL('../../../ops/test-env/.generated/cover-dist/', import.meta.url), OUT = new URL('../../../docs/evidence/full-ui-20270101/coverage/', import.meta.url);
const TYPE = { '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.html': 'text/html; charset=utf-8' };
const known = new Set();
export async function cover(ctx, base) {
  mkdirSync(OUT, { recursive: true }); const file = new URL((process.env.COVER || 'x') + '-' + process.pid + '.txt', OUT);
  const note = (l) => { const fresh = l.filter((x) => !known.has(x)); fresh.forEach((x) => known.add(x)); if (fresh.length) appendFileSync(file, fresh.join('\n') + '\n'); };
  await ctx.route((u) => u.origin === base && (u.pathname === '/' || u.pathname === '/index.html' || u.pathname.startsWith('/assets/')), async (route) => {
    const path = new URL(route.request().url()).pathname, f = new URL('.' + (path === '/' ? '/index.html' : path), DIST);
    return existsSync(f) ? route.fulfill({ body: readFileSync(f), contentType: TYPE[extname(f.pathname)] ?? 'application/octet-stream' }) : route.fallback(); });
  await ctx.exposeBinding('__cover', (_, l) => note(l));
  ctx.on('response', (r) => { const u = new URL(r.url()); if (u.pathname.startsWith('/api/')) note([`API ${r.request().method()} ${r.status()} ${u.pathname.replace(/[0-9a-f]{8}-[0-9a-f-]{27}/g, '{id}').replace(/\/\d+(?=\/|$)/g, '/{n}')}`]); });
  await ctx.addInitScript(() => { const sent = new Set(), say = (k, e) => { const l = []; for (let n = e; n instanceof Element; n = n.parentElement) { const s = n.getAttribute('data-src'); if (s && !sent.has(k + s)) { sent.add(k + s); l.push(k + ' ' + s); } if (s && k === 'USED') break; } if (l.length) window.__cover?.(l); };
    for (const t of ['click', 'change', 'input', 'submit', 'pointerdown', 'keydown', 'drop', 'pointermove']) addEventListener(t, (e) => { if (t === 'keydown' && !['Enter', ' ', 'ArrowDown', 'ArrowUp', 'ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(e.key)) return; if (t === 'pointermove' && !e.buttons) return; say('USED', e.target); }, true);
    setInterval(() => { const l = []; for (const e of document.querySelectorAll('[data-src]')) { const s = e.getAttribute('data-src'); if (sent.has('SEEN' + s) || !e.getClientRects().length) continue; sent.add('SEEN' + s); l.push('SEEN ' + s); } if (l.length) window.__cover?.(l); }, 400); });
}
