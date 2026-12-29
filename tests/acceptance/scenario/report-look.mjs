// The report looked at on a wide light page and a dark phone.
import { chromium } from 'playwright-core'; import { pathToFileURL } from 'node:url';
const b = await chromium.launch({ channel: 'msedge', headless: true }); const u = pathToFileURL('docs/evidence/scenario-20261228/report/index.html').href;
for (const [n, w, s] of [['wide', 1280, 'light'], ['phone', 390, 'dark']]) { const p = await b.newPage({ viewport: { width: w, height: 800 }, colorScheme: s }); await p.goto(u); await p.waitForTimeout(1500); console.log(n, await p.evaluate(() => document.documentElement.scrollWidth - innerWidth)); await p.screenshot({ path: `docs/evidence/scenario-20261228/peek-${n}.png`, fullPage: true }); } await b.close();
