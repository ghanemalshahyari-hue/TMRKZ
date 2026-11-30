// «المساعد الذكي» answers only from «دليل تمركز» through the real model (owner, 30 Nov 2026; ADR-130), headless Edge against
// http://localhost:8088 with the model configured in «إعدادات التكامل ← المساعد الذكي». Checks: the suggestions are guide titles,
// every reply is the model's (mode MODEL), cites tmrkz://okf documents, and no reply is a sentence written in the code.
//   node tests/acceptance/assistant-okf.mjs
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = fileURLToPath(new URL('../../', import.meta.url)).split(String.fromCharCode(92)).join('/');
const BASE = process.env.MOVER_URL ?? 'http://localhost:8088';
const OUT = ROOT + 'docs/evidence/assistant-okf-20261130/';
mkdirSync(OUT, { recursive: true });
const PW = readFileSync(ROOT + '.env', 'utf8').match(/^TMRKZ_PLATFORM_ADMIN_PASSWORD=(.*)$/m)[1].trim();
const { chromium } = await import(pathToFileURL(ROOT + 'tests/acceptance/node_modules/playwright-core/index.mjs').href);
// sentences that used to be written in the code (ADR-095/ADR-130): none may come back as a reply
const CANNED = ['لم أجد إجابة موثقة في دليل تمركز', 'لم أجد وثيقة في دليل تمركز تطابق سؤالك', 'كيف أضيف مستخدماً إلى وحدة؟'];
const QUESTIONS = ['كيف أحذف وحدة تجريبية؟', 'كيف أحدّث التطبيق على الخادم؟', 'لماذا تظهر الصفحة فارغة؟', 'كيف أطلب صلاحية؟', 'ما هذا النظام وما أقسامه؟'];

let failures = 0;
const ok = (cond, label, extra = '') => {
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${label}${extra ? '  — ' + extra : ''}`);
  if (!cond) failures++;
};

const browser = await chromium.launch({ channel: 'msedge', headless: true });
const page = await (await browser.newContext({ viewport: { width: 1500, height: 1000 } })).newPage();
await page.goto(BASE + '/');
await page.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').click({ timeout: 60000 });
await page.locator('#tm-username').fill('admin');
await page.locator('#tm-password').fill(PW);
await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
await page.waitForSelector('main#main', { timeout: 30000 });

const status = await page.evaluate(async () => (await fetch('/api/v1/assistant/status', { headers: { 'X-Requested-With': 'mover' } })).json());
ok(status.enabled && status.reachable, 'the model is on and reachable', `${status.model}`);
const guides = await page.evaluate(async () => (await fetch('/api/v1/help/index', { headers: { 'X-Requested-With': 'mover' } })).json());
ok(guides.length >= 30, '«دليل تمركز» holds the current guides', `${guides.length} documents`);
const titles = new Set(guides.map((g) => g.title));

await page.getByRole('button', { name: 'المساعد الذكي' }).first().click();
await page.getByTestId('assistant-dock').waitFor();
await page.getByTestId('assistant-suggestion').first().waitFor({ timeout: 20000 }).catch(() => {});
const chips = await page.getByTestId('assistant-suggestion').allTextContents();
ok(chips.length > 0 && chips.every((c) => titles.has(c.trim())), 'the suggestions are guide titles, not questions written in the code', chips.join(' · '));

const transcript = [];
for (const q of QUESTIONS) {
  const a = await page.evaluate(async (question) => {
    const r = await fetch('/api/v1/assistant/ask', { method: 'POST', headers: { 'X-Requested-With': 'mover', 'Content-Type': 'application/json' },
      body: JSON.stringify({ question, screen: 'home' }) });
    return r.json();
  }, q);
  const sources = (a.sources ?? []).map((s) => s.resource);
  transcript.push({ question: q, mode: a.mode, model: a.model, answer: a.answer, sources });
  ok(a.mode === 'MODEL' && !!a.answer, `«${q}» answered by the model`, (a.answer ?? a.degraded ?? '').replace(/\s+/g, ' ').slice(0, 140));
  ok(sources.length > 0 && sources.every((s) => s.startsWith('tmrkz://okf/')), '  from «دليل تمركز» documents only', sources.join(', '));
  ok(!CANNED.some((c) => (a.answer ?? '').includes(c)), '  not a sentence written in the code');
}
writeFileSync(OUT + 'transcript.json', JSON.stringify(transcript, null, 2), 'utf8');

// the dock itself: one question typed, the reply rendered with its guides
await page.locator('[data-testid=assistant-dock] input[aria-label="سؤالك للمساعد"]').fill('كيف أحذف جميع الطلبات؟');
await page.locator('[data-testid=assistant-dock] button[type=submit]').click();
await page.waitForFunction(() => !document.querySelector('[data-testid=assistant-turns]')?.textContent?.includes('جارٍ البحث في الدليل'), null, { timeout: 180000 });
const dock = await page.getByTestId('assistant-turns').textContent();
ok(!dock.includes('لا إجابة') && dock.includes('من «دليل تمركز»'), 'the dock shows the model\'s reply with its guides', dock.replace(/\s+/g, ' ').slice(0, 160));
await page.getByTestId('assistant-dock').screenshot({ path: OUT + 'dock.png' });
await browser.close();
console.log(failures ? `\nAssistant from OKF FAILED (${failures})` : '\nAssistant from OKF PASSED');
process.exit(failures ? 1 : 0);
