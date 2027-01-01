// No unit or site code, and no other English word, on the pages (ADR-169), and the posture list is readable, on the fictional
// environment (:8096). Looks only: it opens pages and picks rows, and saves nothing.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const { audit } = await import('../lib/contrast.mjs');
const OUT = 'docs/evidence/arabic-names-20261231/';
(await import('node:fs')).mkdirSync(OUT, { recursive: true });
const b = await launch(); let failed = 0;
const ok = (c, what, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + what + (c ? '' : ' — ' + got)), c || failed++);
// what stays: the program's name, sign-in names, and what `ALLOW` adds
const latin = (p) => p.evaluate(() => {
  const out = new Map(); const w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  for (let n = w.nextNode(); n; n = w.nextNode()) {
    const e = n.parentElement; if (!e || e.closest('script,style,svg,.maplibregl-ctrl-attrib') || (!e.checkVisibility() && e.tagName !== 'OPTION')) continue;
    const t = n.textContent.trim().replace(/TMRKZ/g, '').replace(/\b[pt]\d*\.[a-z0-9]+\b/g, '')
      // sign-in and employee numbers, licences and credits, file kinds, and the names of the outside systems an administrator matches (ADR-129)
      // a unit's number in the fictional HR data, and the fictional policy's own text
      .replace(/(?<![\w-])N-[A-D]\d*(?![\w-])|TRAINING|FICTIONAL/g, '').replace(/\bT-(P?\d+|0\d+)\b/g, '').replace(/OpenStreetMap( contributors)?|ODbL|Protomaps|milsymbol|MIT\b|\b(PDF|PNG|JPEG|Word|Excel|CSV|JSON|OpenAPI|Oracle|Keycloak|LDAPS?|StartTLS|TLS|https?|PEM|PFX|OKF|SERVICE_NAME|SID)\b|STANAG|MIL-STD-2525|APP-6|[\w.-]+\.(md|json|env)\b/g, '');
    const m = t.match(/[A-Za-z][A-Za-z0-9._-]+/g); if (m) out.set(m.join(' ').slice(0, 60), (typeof e.className === 'string' ? e.tagName + '.' + e.className : e.tagName).slice(0, 40));
  }
  return [...out].map(([t, e]) => t + ' <' + e + '>');
});
const PAGES = (process.env.PAGES ?? 'home posture allRequests stationing restationing org permissions requests review calendar siteSetup stationingPolicy forms workflow accessInbox requestAccess settings requestHealth audit support').split(' ');
const run = async (who, theme, pages) => {
  const p = await (await newContext(b)).newPage(); p.setDefaultTimeout(9000); p.on('pageerror', (e) => ok(false, 'no page error', e.message));
  await signInManual(p, who); await p.evaluate((t) => { localStorage.setItem('tmrkz-theme', t); document.documentElement.dataset.theme = t; }, theme);
  const links = new Set(pages.map((x) => '#' + x));
  if (who !== 'p14.admin') {
  const more = p.getByTestId('more-button').first(); if (await more.isVisible().catch(() => false)) { await more.click(); await p.waitForTimeout(300); }
  for (const h of await p.locator('a[href^="#"]').evaluateAll((l) => l.map((a) => a.getAttribute('href')))) links.add(h);
  }
  await p.keyboard.press('Escape');
  for (const h of links) {
    await p.goto(BASE + '/' + h); await p.waitForTimeout(1800);
    const real = await p.evaluate(() => location.hash); if (real !== h && links.has(real)) continue;
    const found = new Set(await latin(p));
    const row = p.locator('main .rs-item:visible, main [role=treeitem] button:visible, main tbody tr button:visible').first();
    if (await row.count()) { await row.click().catch(() => {}); await p.waitForTimeout(1200); for (const x of await latin(p)) found.add(x); await p.keyboard.press('Escape'); }
    ok(!found.size, `${who} ${h}`, [...found].slice(0, 14).join(' | '));
  }
  if (who === 'p14.admin') return; // this administrator has no posture page
  // the list in the owner's photo: chips, a site, a unit in it, a unit without a place
  await p.goto(BASE + '/#home'); await p.goto(BASE + '/#posture'); await p.getByTestId('posture-units-panel').waitFor(); await p.waitForTimeout(2500);
  const look = async (name) => {
    const r = await p.evaluate(audit); const low = r.low.filter((x) => /posture3/.test(x) || !/\./.test(x.split('»')[1] ?? ''));
    ok(!low.length, `${theme}: ${name} is readable`, low.join(' | ')); const l = await latin(p); ok(!l.length, `${theme}: ${name} is Arabic`, l.join(' | ')); await p.screenshot({ path: `${OUT}${theme}-${name}.png` });
  };
  const site = p.getByTestId('posture-site-group').first();
  if (await site.count()) { await site.locator('.tz-posture3-camp-head').click(); await p.waitForTimeout(900); await look('site'); const u = site.getByTestId('posture-unit').first(); if (await u.count()) { await u.click(); await p.waitForTimeout(1200); await look('unit'); } }
  await p.getByTestId('cohort-no_stationing').first().click(); await p.waitForTimeout(1500);
  const none = p.getByTestId('posture-unit').first(); ok(await none.count(), `${theme}: units without a place are listed`); if (await none.count()) { await none.click(); await p.waitForTimeout(900); await look('no-place'); }
};
const third = Math.ceil(PAGES.length / 2);
await Promise.all([run('p14.admin', 'light', PAGES.slice(0, third)), run('p14.admin', 'dark', PAGES.slice(third)), run('p13.other', 'light', ['home', 'allRequests']), run('p12.view', 'dark', ['home', 'org'])]
  .map((x) => x.catch((e) => ok(false, 'the journey', e.message.split('\n').slice(0, 3).join(' ')))));
await b.close(); console.log(failed ? failed + ' FAILED' : 'ALL PASSED'); process.exit(failed ? 1 : 0);
