// ADR-152: the directory's data of a person is shown on their own menu, on a request, in the list and on the account card.
// Fictional environment only. The directory's statement is written for the trial and put back as it was at the end.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { execFileSync } from 'node:child_process';
import { mkdirSync } from 'node:fs';
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/ldap-20261230/'; mkdirSync(OUT, { recursive: true });
const sql = (q) => execFileSync('docker', ['exec', '-i', 'tmrkz-film-db-1', 'sh', '-c', 'psql -v ON_ERROR_STOP=1 -At -U "$POSTGRES_USER" "${POSTGRES_DB:-$POSTGRES_USER}"'], { input: q, encoding: 'utf8' }).trim();
let failed = 0;
const ok = (c, w, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + w + (c ? '' : ' — ' + got)), c || failed++);
const b = await launch();
const page = async (who) => { const p = await (await newContext(b, { viewport: { width: 1440, height: 1000 } })).newPage(); p.setDefaultTimeout(12000); await signInManual(p, who); return p; };
const row = "person_id = (select id from person where username = 'p05.req')";
const p = await page('p05.req');
const old = JSON.parse(sql(`select row_to_json(x) from (select rank, position from person_directory_profile where ${row}) x`));
const lit = (v) => (v == null ? 'null' : `'${v.replaceAll("'", "''")}'`);
try {
  sql(`update person_directory_profile set rank = 'رتبة تجريبية', position = 'منصب تجريبي' where ${row}`);
  const id = sql(`select id from restationing_request where requester_id = (select id from person where username = 'p05.req') and state = 'UNDER_REVIEW' order by created_at desc limit 1`);
  await p.goto(BASE + '/#restationing/' + id); await p.reload();
  const bar = p.locator('.identity-name'); ok((await bar.innerText()).startsWith('رتبة تجريبية '), 'the name in the top bar begins with the rank', await bar.innerText());
  ok(await bar.evaluate((e) => e.scrollWidth <= e.clientWidth), 'and is not cut', await bar.innerText()); await p.locator('.tz-top').screenshot({ path: OUT + '7-bar.png' });
  await p.locator('.tz-avatar-btn').click();
  const menu = await p.locator('.tz-identity-pop').innerText();
  ok(/رتبة تجريبية/.test(menu) && /منصب تجريبي/.test(menu), 'his own menu', menu);
  await p.screenshot({ path: OUT + '5-menu.png' });
  await p.keyboard.press('Escape'); await p.locator('body').click({ position: { x: 700, y: 990 } });
  const rail = await p.locator('.rb-row-sub').allInnerTexts();
  ok(rail.some((t) => t.includes('رتبة تجريبية')), 'the list of requests', rail.join(' | '));
  const facts = p.getByTestId('requester-facts');
  if (!(await facts.isVisible().catch(() => false))) for (const d of await p.locator('details:not([open]) > summary').all()) await d.click({ timeout: 1500 }).catch(() => {});
  const t = (await facts.count()) ? await facts.first().textContent() : '(not on the page)';
  ok(/رتبة تجريبية/.test(t) && /منصب تجريبي/.test(t), 'the request itself', t);
  await p.screenshot({ path: OUT + '6-request.png' });
  const a = await page('p02.access');
  const pid = sql(`select id from person where username = 'p05.req'`);
  const card = await a.evaluate(async (x) => (await fetch('/api/v1/access/workspace/people/' + x)).json(), pid);
  ok(card.rank === 'رتبة تجريبية' && card.position === 'منصب تجريبي', 'the account card', JSON.stringify(card).slice(0, 200));
} finally {
  sql(`update person_directory_profile set rank = ${lit(old.rank)}, position = ${lit(old.position)} where ${row}`);
  await b.close();
}
process.exit(failed ? 1 : 0);
