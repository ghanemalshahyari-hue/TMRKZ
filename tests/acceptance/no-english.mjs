// English left on the screens (owner, 30 Nov 2026: «remove any explanation in English in the app … apart from the app name»).
// Headless Edge against http://localhost:8088 as the platform administrator: the sign-in page, every view of the top bar and
// «المزيد», every «إعدادات النظام» group, the units page with a unit's details, the request and map pages. Collects each
// visible line (and placeholder / title / aria-label) holding Latin letters, removes what may stay — the app name, the map's
// third-party attribution, product and standard names a person must match, and data values (codes, numbers, names from HR) —
// and prints what is left per page. Changes no data.
//   node tests/acceptance/no-english.mjs [out-file]
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = fileURLToPath(new URL('../../', import.meta.url)).split(String.fromCharCode(92)).join('/');
const BASE = process.env.MOVER_URL ?? 'http://localhost:8088';
const OUT_FILE = process.argv[2];
const PW = readFileSync(ROOT + '.env', 'utf8').match(/^TMRKZ_PLATFORM_ADMIN_PASSWORD=(.*)$/m)[1].trim();
const { chromium } = await import(pathToFileURL(ROOT + 'tests/acceptance/node_modules/playwright-core/index.mjs').href);

// what may stay: the app name, the map attribution (licence), product / standard / protocol names, file and key names
const ALLOWED = [
  /TMRKZ/g, /©?\s*OpenStreetMap( contributors)?/g, /\(?ODbL\)?/g, /Protomaps/g, /Copernicus[\w .-]*/g, /\bGLO-?30\b/g, /\bDEM\b/g, /\bDSM\b/g,
  /\bOracle\b/g, /\bLDAP[S]?\b/g, /\bKeycloak\b/g, /\bOpenFGA\b/g, /\bhttps?\b/g, /\bTLS\b/g, /\bPFX\b/g, /\bCA\b/g, /\bCSV\b/g, /\bPKI\b/g,
  /\bSTANAG\b/g, /\bAPP-?6\s?[A-E]?\b/g, /\bMIL-STD-2525\s?[A-E]?\b/g, /\b2525\s?[A-E]\b/g, /\bAD\b/g, /\bOIDC\b/g, /\bDN\b/g, /\bPAM\b/g, /\bVM\b/g,
  /\bU\b/g, /code,name,parentCode/g, /\b[A-Z][A-Z0-9]*_[A-Z0-9_]+(=[\w.:/-]*)?/g, // .env keys (they hold an underscore)
  /^[TMRKZ]$/g, /\b(PDF|PNG|JPEG|SVG|RSA|ECDSA|ID|UTC|GMT|MIT)\b/g, /\bR\b|\bAT\b/g, /\bLOCAL-ROOT\b/g,
  /\b[\w.-]+\.(env|sh|yml|yaml|json|tsv|txt|tar|pem|crt|key|pfx|p12|csv|html|zip|dump|pmtiles|cmd)\b/gi,
  /\b[A-Z]{1,6}-\d[\w-]*\b/g, /\b[A-Z]{1,4}\d+[\w-]*\b/g, /\bu\d{3,}\b/gi, // unit codes, request numbers, employee numbers
  /\b[\w.+-]+@[\w.-]+\b/g, /\b(?:[a-z0-9-]+\.)+[a-z]{2,}\b/gi, // e-mail, host names
  /\bWebGL2?\b/g, /\bEPSG:\d+\b/g, /\bSHA-?256\b/gi, /\bUUID\b/g, /\bJSON\b/g, /\bGeoJSON\b/g, /\bAPI\b/g, /\bDocker\b/g, /\bPostgreSQL\b/g, /\bPostGIS\b/g,
];
const latin = /[A-Za-z]/;
const residue = (line) => {
  let s = line;
  for (const a of ALLOWED) s = s.replace(a, ' ');
  return latin.test(s) ? s.replace(/\s+/g, ' ').trim() : '';
};

// kept on purpose (data, names to match, values to type), counted apart: this install's data (site and unit names, HR column
// names, certificate names and fingerprints, a policy version's reference text), the platform account names, the terms an
// administrator matches in Keycloak / LDAP / Oracle, example values, commands, paths and document file names
const KEEP = [
  /\bTMRKZ_[A-Z0-9_]+(=\w+)?/g, /\bPLATFORM-(admin|developer)\b/g, /https?:\/\/\S+/g, /\.env\b/g, /\b(PEM|CER|P7B|HTTPS?|PFX)\b/g,
  /gfhbfgbfg/g, /\bLevel [\d-]+( \(تجريبي\))?/g, /\bAOC\b/g, /copernicus-glo30/g, /FULL26-ACCEPTANCE.*$/g, /\b(CODE|NAME|STATUS|GENDER|MOBILE2?)\b/g,
  /GHQ-CA\d+/g, /TMRKZ Local Directory CA/g, /\b[\w-]+\.pem\b/g, /\b[0-9a-f]{12,}\b/g, /\b(admin|developer)\b/g, /\bPLATFORM-(admin|developer)\b/g,
  /\b(Realm|Client ID|Client Secret|Issuer|Base DN|StartTLS|LDAPS|SELECT|SID|SAN|OKF|EICAR|Word|Excel|OpenAPI|HTTP|localhost|public|certs|milsymbol|IP)\b/g,
  /\buser@domain\b/g, /DC=[\w…,=]*/g, /\bpg_dump\b/g, /\bsh ops\/\S+( \S+)?/g, /\bops\/[\w./-]+/g, /<[\w.-]+>/g, /\/realms\//g, /-----BEGIN CERTIFICATE-----/g,
  /\bqwen[\w.:]+/g, /\b[\w.-]+\.md\b/g, /\bhost(:port)?\b/g, /\(MIT\)/g, /\b\d+(\.\d+)+\b/g,
];
const toFix = (line) => {
  let s = line.replace(/^\s*(text|placeholder|title|aria-label): /, '');
  for (const k of KEEP) s = s.replace(k, ' ');
  return /[A-Za-z]{2,}/.test(residue(s));
};
if (process.argv[2] === '--classify') {
  for (const file of process.argv.slice(3)) {
    const lines = readFileSync(file, 'utf8').split('\n').filter((l) => /^ {3}(text|placeholder|title|aria-label): /.test(l));
    const fix = lines.filter(toFix);
    console.log(`${file}: ${lines.length} line(s) with Latin letters · ${fix.length} still to translate`);
    for (const l of fix) console.log('   ' + l.trim().slice(0, 180));
  }
  process.exit(0);
}

const browser = await chromium.launch(process.env.BROWSER_PATH ? { executablePath: process.env.BROWSER_PATH, headless: true } : { channel: 'msedge', headless: true });
const page = await (await browser.newContext({ viewport: { width: 1920, height: 1080 } })).newPage();
const report = [];
let total = 0;

async function scan(name) {
  await page.waitForTimeout(2500);
  const found = await page.evaluate(() => {
    const lines = new Set();
    for (const l of document.body.innerText.split('\n')) if (l.trim()) lines.add('text: ' + l.trim());
    for (const el of document.querySelectorAll('[placeholder],[title],[aria-label]')) {
      const r = el.getBoundingClientRect();
      if (!r.width && !r.height && el.tagName !== 'INPUT') continue;
      for (const a of ['placeholder', 'title', 'aria-label']) {
        const v = el.getAttribute(a);
        if (v) lines.add(a + ': ' + v.trim());
      }
    }
    return [...lines].filter((l) => /[A-Za-z]/.test(l.replace(/^(text|placeholder|title|aria-label): /, '')));
  });
  const left = [];
  for (const l of found) {
    const body = l.replace(/^(text|placeholder|title|aria-label): /, '');
    const r = residue(body);
    if (r) left.push(l.slice(0, 220));
  }
  total += left.length;
  report.push(`== ${name} (${left.length})`, ...left.map((l) => '   ' + l));
}

// the sign-in page
await page.goto(BASE + '/');
await page.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').waitFor({ timeout: 60000 });
await scan('sign-in');
await page.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').click();
await scan('sign-in (manual form)');
await page.locator('#tm-username').fill('admin');
await page.locator('#tm-password').fill(PW);
await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
await page.waitForSelector('main#main', { timeout: 30000 });
await scan('home');

// every address of the top bar and «المزيد»
const hrefs = new Set();
for (const a of await page.locator('nav#navigation a[href^="#"]').all()) hrefs.add(await a.getAttribute('href'));
await page.getByTestId('more-button').click().catch(() => {});
for (const a of await page.locator('[data-testid=more-menu] a[href^="#"]').all()) hrefs.add(await a.getAttribute('href'));
for (const h of ['#stationing', '#posture', '#requests', '#allRequests', '#review', '#calendar', '#org', '#workflow', '#forms', '#permissions', '#audit',
  '#docs', '#requestAccess', '#support', '#supportConsole', '#requestHealth', '#stationingPolicy', '#newRequest', '#siteSetup']) hrefs.add(h);
hrefs.delete('#home');
hrefs.delete('#settings');
for (const h of hrefs) {
  await page.goto(BASE + '/' + h);
  await page.waitForSelector('main#main', { timeout: 30000 }).catch(() => {});
  await scan(h);
}
// «إعدادات النظام», every group on one page
await page.goto(BASE + '/#settings');
await page.waitForSelector('main#main');
await page.getByTestId('settings-nav-all').click().catch(() => {});
await scan('#settings (all groups)');
// the units page and a unit's details
await page.goto(BASE + '/#org');
await page.waitForTimeout(3000);
const unit = page.locator('main#main button, main#main [role=treeitem]').filter({ hasText: /\S/ }).nth(3);
await unit.click().catch(() => {});
await scan('#org (a unit opened)');
// the operational map's layers / legend
await page.goto(BASE + '/#posture');
await page.waitForTimeout(2000);
await page.locator('main#main button[aria-label*="طبق"], main#main button[title*="طبق"]').first().click().catch(() => {});
await scan('#posture (layers open)');

await browser.close();
report.unshift(`English left on the screens: ${total} line(s) — ${new Date().toISOString()}`);
const text = report.join('\n') + '\n';
if (OUT_FILE) {
  mkdirSync(OUT_FILE.replace(/[\\/][^\\/]+$/, ''), { recursive: true });
  writeFileSync(OUT_FILE, text);
}
console.log(text);
