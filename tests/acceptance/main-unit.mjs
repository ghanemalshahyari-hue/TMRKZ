// The main unit on the screens (owner, 16 Dec 2026; ADR-132): «تعيين» of «معتمد السلسلة الهرمية» takes a main unit only with every
// unit below it, and «سياسة التمركز» says that the path ends below the main unit. Headless Edge against http://localhost:8088 as the
// platform administrator. Looks only: every call that could save is stopped in the browser.
//   node tests/acceptance/main-unit.mjs [out-dir]
import { mkdirSync, readFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = fileURLToPath(new URL('../../', import.meta.url)).split(String.fromCharCode(92)).join('/');
const BASE = process.env.MOVER_URL ?? 'http://localhost:8088';
const OUT = process.argv[2] ?? ROOT + 'docs/evidence/main-unit-20261216';
const UNIT = process.env.UNIT ?? 'وحدة إضافية 1';
const MAIN = process.env.MAIN ?? 'القوات البرية';
const PW = readFileSync(ROOT + '.env', 'utf8').match(/^TMRKZ_PLATFORM_ADMIN_PASSWORD=(.*)$/m)[1].trim();
const { chromium } = await import(pathToFileURL(ROOT + 'tests/acceptance/node_modules/playwright-core/index.mjs').href);
mkdirSync(OUT, { recursive: true });

let failed = 0;
const check = (name, ok, got = '') => (console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok ? '' : ' — ' + got)), ok || failed++);
const browser = await chromium.launch({ channel: 'msedge', headless: true });
const errors = [];
const stopped = [];

for (const theme of ['light', 'dark']) {
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  await ctx.addInitScript((t) => localStorage.setItem('tmrkz-theme', t), theme);
  const page = await ctx.newPage();
  page.on('pageerror', (e) => errors.push(theme + ': ' + e.message));
  await page.goto(BASE + '/');
  await page.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').click();
  await page.locator('#tm-username').fill('admin');
  await page.locator('#tm-password').fill(PW);
  await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
  await page.waitForSelector('main#main', { timeout: 30000 });
  await page.route('**/api/**', (r) => {
    const q = r.request();
    if (q.method() === 'GET') return r.continue();
    stopped.push(q.method() + ' ' + new URL(q.url()).pathname);
    return r.abort();
  });

  // «إدارة الصلاحيات والوحدات» ← a unit ← «تعيين» of «معتمد السلسلة الهرمية»
  await page.goto(BASE + '/#permissions');
  const tree = page.locator('.aw-tree');
  await tree.getByRole('searchbox').or(tree.locator('input[type=search]')).first().fill(UNIT);
  await page.waitForTimeout(1500);
  await tree.locator('[role=treeitem], button').filter({ hasText: UNIT }).first().click();
  await page.getByRole('tab', { name: 'إدارة الصلاحيات' }).click();
  await page.locator('[data-cell=CHAIN_APPROVER]').first().click();
  const dlg = page.getByTestId('units-dialog');
  await dlg.waitFor();
  await page.waitForTimeout(1200);
  await page.screenshot({ path: `${OUT}/${theme}-1-dialog.png` });
  await dlg.locator('input[type=search]').fill(MAIN);
  await page.waitForTimeout(1500);
  const box = dlg.getByTestId('units-tree').locator(`label.ut-check[title="${MAIN}"]:visible input`).first();
  check(theme + ': a main unit can be ticked', await box.isEnabled());
  await box.check();
  const row = dlg.getByTestId('unit-row').filter({ hasText: MAIN });
  const sel = row.locator('select');
  check(theme + ': it starts with every unit below it', (await sel.inputValue()) === 'BRANCH', await sel.inputValue());
  check(theme + ': «هذا المستوى فقط» cannot be chosen on it', await sel.locator('option[value=ONE]').isDisabled());
  check(theme + ': the dialog says what it covers', await dlg.getByTestId('chain-main-info').isVisible());
  const cut = await dlg.evaluate((d) => {
    const x = d.querySelector('.ud-chosen .icon-button').getBoundingClientRect(), b = d.closest('dialog, [role=dialog]').getBoundingClientRect();
    return x.left >= b.left && x.right <= b.right;
  });
  check(theme + ': «إزالة» is inside the dialog', cut);
  check(theme + ': the tree marks it «رئيسية»', (await dlg.locator('.ut-tag', { hasText: 'رئيسية' }).count()) > 0);
  await page.waitForTimeout(800);
  await page.screenshot({ path: `${OUT}/${theme}-2-main-ticked.png` });
  // a unit below it, found by search: the main unit is drawn above it from its path alone, and is recognised all the same
  await box.uncheck();
  await dlg.locator('input[type=search]').fill(UNIT);
  await page.waitForTimeout(1500);
  const above = dlg.getByTestId('units-tree').locator('label.ut-check[title="القوات الجوية"]:visible input').first();
  if (await above.count()) {
    await above.check();
    await page.waitForTimeout(1200);
    const r2 = dlg.getByTestId('unit-row').filter({ hasText: 'القوات الجوية' }).locator('select');
    check(theme + ': a main unit drawn above a result is recognised', (await r2.inputValue()) === 'BRANCH' && (await r2.locator('option[value=ONE]').isDisabled()));
  }
  page.on('dialog', (d) => d.accept());
  await page.locator('.dialog-actions').getByRole('button', { name: 'إلغاء' }).click();

  // «الوحدات»: the card «الوحدة الرئيسية» of a main unit, of a unit below it, and of the top of the hierarchy
  await page.goto(BASE + '/#org');
  const units = page.getByTestId('org-page-tree');
  const card = page.getByTestId('main-unit-card');
  const pick = async (name) => {
    await units.locator('input[type=search]').fill(name);
    await page.waitForTimeout(1200);
    await units.locator(`button.ut-name[title="${name}"]:visible`).first().click();
    await card.filter({ hasText: 'رقم الوحدة' }).waitFor();
    await page.waitForTimeout(900);
    await page.evaluate(() => scrollTo(0, 0));
  };
  await pick(MAIN);
  check(theme + ': a main unit, its identifier right', (await card.innerText()).includes('هذه وحدة رئيسية — المعرّف صحيح'), await card.innerText());
  await page.screenshot({ path: `${OUT}/${theme}-3-card-main.png` });
  await page.getByTestId('main-unit-below').click();
  await page.waitForTimeout(400);
  const total = Number((await card.locator('dl > div').nth(3).locator('dd').innerText()).trim());
  const byLevel = (await card.locator('.mu-levels b').allInnerTexts()).reduce((n, v) => n + Number(v), 0);
  check(theme + ': its sub-units by level add up to the total', total > 0 && byLevel === total, byLevel + ' / ' + total);
  if (await page.getByTestId('main-unit-all').count()) {
    await page.getByTestId('main-unit-all').click();
    await page.waitForTimeout(900);
  }
  check(theme + ': «عرض الكل» lists every one', (await card.locator('tbody tr').count()) === total, String(await card.locator('tbody tr').count()));
  await page.screenshot({ path: `${OUT}/${theme}-3-card-below.png` });
  await card.locator('tbody .text-link').nth(3).click();
  await page.waitForTimeout(1200);
  check(theme + ': a unit below it names it', (await card.getAttribute('data-kind')) === 'SUB' && (await card.innerText()).includes('وحدتها الرئيسية «' + MAIN + '»'), await card.innerText());
  await page.evaluate(() => scrollTo(0, 0));
  await page.screenshot({ path: `${OUT}/${theme}-3-card-sub.png` });
  await page.getByTestId('main-unit-go').click();
  await page.waitForTimeout(1200);
  check(theme + ': «فتح» goes to the main unit', (await card.getAttribute('data-kind')) === 'MAIN');
  check(theme + ': no sideways scroll', await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
  // «سياسة التمركز»: the approval path says that it ends below the main unit, whatever its level
  await page.goto(BASE + '/#stationingPolicy');
  const ladder = page.getByTestId('policy-routing').first();
  await ladder.waitFor({ timeout: 15000 });
  await ladder.scrollIntoViewIfNeeded();
  await page.waitForTimeout(800);
  const said = await ladder.innerText();
  check(theme + ': the policy says the path ends below the main unit', said.includes('أو تحت الوحدة الرئيسية إن جاءت قبله'), said.slice(0, 300));
  await page.screenshot({ path: `${OUT}/${theme}-4-policy-path.png` });
  await ctx.close();
}
await browser.close();
check('no page errors', errors.length === 0, errors.join(' | '));
check('nothing tried to save', stopped.length === 0, stopped.join(' | '));
console.log(failed ? failed + ' failed' : 'all ok');
process.exit(failed ? 1 : 0);
