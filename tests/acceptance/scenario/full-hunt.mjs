// Only what is still not pressed: a screen is brought to its state by STEPS-like lines, then every control of it that the coverage has not seen used is used.
// ONLY="^<name>$" runs one. Fictional environment only.
import { readFileSync, readdirSync } from 'node:fs';
import { ok, open, scene, done, T, pic, flat, tap, put, btn, go, says, reason, D } from './full-scenes.mjs'; import { A, dlg, sql, settings } from './full-rest.mjs'; import { PASSWORD } from './ui.mjs';
export const used = new Set(readdirSync(D + 'coverage').flatMap((f) => readFileSync(D + 'coverage/' + f, 'utf8').split('\n').filter((l) => l.startsWith('USED ')).map((l) => l.slice(5).trim())));
// the skip link is a keyboard's own (scene «keys»)
export const hunt = async (p, { skip = /^$/, max = 40, vals = {}, files = {}, root = null } = {}) => { const tried = {}; let n = 0; const got = [];
  while (n < max) { const c = await p.evaluate(({ used, tried, skip, root }) => { const ds = [...document.querySelectorAll('dialog[open]')], r = root ? document.querySelector(root) : ds.at(-1) ?? document; if (!r) return null; const re = new RegExp(skip); for (const e of r.querySelectorAll('[data-src]')) { const s = e.dataset.src; if (used.includes(s) || (tried[s] ?? 0) > 1 || e.disabled || e.getAttribute('aria-disabled') === 'true') continue; if (!e.getClientRects().length && e.type !== 'file' && e.type !== 'radio' && e.type !== 'checkbox') continue; const t = (e.getAttribute('aria-label') || e.innerText || e.placeholder || e.closest('label')?.innerText || e.title || '').trim().slice(0, 70); if (re.test(t) || re.test(s) || t === 'تخطي إلى المحتوى') continue; document.querySelectorAll('[data-hu]').forEach((x) => x.removeAttribute('data-hu')); e.setAttribute('data-hu', '1'); return { s, t, tag: e.tagName, type: e.type }; } return null; }, { used: [...used], tried, skip: skip.source, root }).catch(() => null);
    if (!c) break; tried[c.s] = (tried[c.s] ?? 0) + 1; const e = p.locator('[data-hu]').first(); n++; const v = Object.entries(vals).find(([k]) => c.t.includes(k) || c.s.includes(k))?.[1]; let did = true;
    try { if (c.type === 'file') { const f = files[Object.keys(files).find((k) => c.s.includes(k)) ?? '*']; if (f) await e.setInputFiles(f); else did = false; }
      else if (c.tag === 'SELECT') { const o = await e.evaluate((x) => [...x.options].filter((q) => !q.disabled && q.value !== x.value).map((q) => q.value)); if (o.length) await e.selectOption(v ?? o[0], { timeout: 2000 }); else await e.click({ timeout: 1500 }); }
      else if (c.tag === 'TEXTAREA' || (c.tag === 'INPUT' && !/checkbox|radio|range|color|button|submit/.test(c.type))) { await e.fill(v ?? ({ date: '2027-02-10', number: '5', time: '10:00', password: PASSWORD, 'datetime-local': '2027-02-10T10:00' })[c.type] ?? 'تجربة شاملة', { timeout: 2000 }); await e.blur().catch(() => 0); }
      else if (c.type === 'range') { await e.focus(); await p.keyboard.press('ArrowRight'); } else if (/radio|checkbox/.test(c.type)) await e.evaluate((x) => x.click()); else if (c.tag === 'SUMMARY' || c.tag === 'DETAILS') await e.evaluate((x) => (x.tagName === 'DETAILS' ? x.querySelector('summary') : x).click()); else await e.click({ timeout: 2000 }); } catch (x) { did = false; console.log('   تعذر', c.s, c.t, x.message.split('\n')[0].slice(0, 80)); }
    if (did) { used.add(c.s); got.push(c.s.replace(/^.*\//, '') + ' ' + c.t.slice(0, 30)); } await p.waitForTimeout(500); }
  console.log('   ضُغط', got.length, got.join(' | ').replace(/\n/g, ' ')); return got.length; };
// one line: who, where, what leads there («sel», «sel:=value», «text:words», «~ms»), then the hunt; after a press that leaves, the line is walked again
export const walk = async (name, who, addr, steps = [], o = {}) => scene(name, async () => { const p = await open(who, o.ctx ?? {}); if (o.before) await o.before(p); const enter = async () => { await go(p, addr, o.wait ?? 2500); for (const s of steps) { if (typeof s === 'function') { await s(p); continue; } if (s[0] === '~') { await p.waitForTimeout(+s.slice(1)); continue; } const [sel, val] = s.split(':='); const e = (sel.startsWith('text:') ? p.locator('dialog[open], main').last().getByRole('button', { name: sel.slice(5) }) : p.locator(sel)).locator('visible=true').first(); try { if (val === undefined) await e.click({ timeout: 5000 }); else if (await e.evaluate((n) => n.tagName === 'SELECT', null, { timeout: 5000 })) await e.selectOption(/^#\d+$/.test(val) ? { index: +val.slice(1) } : val); else await e.fill(val, { timeout: 3000 }); } catch (x) { console.log('   خطوة', s, '—', x.message.split('\n')[0].slice(0, 90)); await pic(p, 'hunt-step-' + name); } await p.waitForTimeout(900); } };
  for (let i = 0; i < (o.times ?? 3); i++) { await enter(); if (!i) await pic(p, 'hunt-' + name); if (!(await hunt(p, o)) && i) break; if (i === 0) await pic(p, 'hunt-' + name + '-after'); } const hard = p.trouble.filter((x) => !/^4(00|04|09|13|15|22|01) /.test(x)); const soft = p.trouble.filter((x) => /^4/.test(x)); if (soft.length) console.log('   ردود:', soft.join(' ; ').slice(0, 500)); ok(!hard.length, name + ': دون أخطاء', hard.join(' ; ')); p.trouble.length = 0; });
const X = /خروج|^حذف نهائي/;
const unit = (u) => ['.aw-find input:=' + u, '~900', '.aw-hits [role=option]', '[data-testid=aw-matrix]', '~500'];
if (process.argv[1].endsWith('full-hunt.mjs')) {
  await walk('home-admin', A, '#home', ['~2500'], { skip: X, max: 15 });
  await walk('home-p05', 'p05.req', '#home', ['~2500'], { skip: X, max: 15 });
  await walk('home-p09', 'p09.fin', '#home', ['~2500'], { skip: X, max: 15 });
  await walk('home-none', 'p13.other', '#home', ['~2500'], { skip: X, max: 15 });
  await walk('requests-p06', 'p06.h1', '#requests', ['~1000'], { skip: X });
  await walk('newreq', 'p05.req', '#newRequest', ['~800'], { skip: X });
  await walk('newreq-none', 'p12.view', '#newRequest', ['~800'], { skip: X });
  await walk('inbox-list', 'p02.access', '#accessRequests', [], { skip: X });
  await walk('org', A, '#org', ['main .browse-panel input:=القيادة', '~1200', 'main [data-src]:has-text("القيادة الرئيسية أ")', '~900'], { skip: X, max: 30, vals: { levelNum: '7' } });
  await walk('org-p05', 'p05.req', '#org', ['~1500'], { skip: X });
  await walk('health', A, '#requestHealth', ['~1000'], { skip: X });
  await walk('sites', A, '#sites', ['~1500'], { skip: X });
  await walk('console', A, '#supportConsole', ['~800'], { skip: X });
  await walk('support', 'p06.h1', '#support', ['~800'], { skip: X });
  await walk('policy-page', A, '#stationingPolicy', ['~1200'], { skip: X });
  await walk('posture', 'p12.view', '#posture', ['~4000'], { skip: X, max: 30, vals: { 'بحث عن وحدة': 'قسم' } });
  await walk('posture-phone', 'p12.view', '#posture', ['~4000'], { skip: X, max: 30, ctx: { viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true } });
  await walk('phone-home', A, '#home', ['~2000'], { skip: X, max: 12, ctx: { viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true } });
  await walk('setup', A, '#siteSetup', ['~3000'], { skip: X, max: 20 });
  await walk('policystudio', A, '#permissions/policy', ['~1500', 'text:مسودة'], { skip: /نشر|إلغاء المسودة|خروج/, max: 20, vals: { 'رمز الدور': 'TRIAL_ROLE' } });
  await walk('authz', A, '#permissions/service', ['~1000'], { skip: X });
  await walk('workspace', A, '#permissions', unit('القيادة الرئيسية أ'), { skip: X, max: 20 });
  await walk('adduser', A, '#permissions', [...unit('قسم الحركة أ'), '[data-testid=add-user]'], { skip: X, max: 20, vals: { رقم: 'p16' } });
  await walk('managers', A, '#permissions', [...unit('القيادة الرئيسية أ'), '[data-testid=add-manager]', '[data-testid=manager-search]:=p05', '~1500'], { skip: X });
  await walk('access-form', 'p12.view', '#requestAccess', ['~1000', '[data-testid=access-elsewhere] summary'], { skip: /إرسال|خروج/, max: 25 });
  await walk('forms', A, '#forms', ['~1000', '.field-table tbody tr:last-child .rule-cell button', '~600'], { skip: X });
  await walk('wizard', 'p05.req', '#requests', ['~800', 'text:طلب جديد', '~1200'], { skip: /إرسال|إغلاق|خروج/, max: 30, times: 2 });
  await walk('areas', 'p05.req', '#restationing/new?purpose=DEPLOYMENT_AREAS', ['~3500'], { skip: /خروج/, max: 30, times: 2 });
  await walk('restation', 'p05.req', '#restationing/new?purpose=RESTATIONING', ['~3500'], { skip: /خروج/, max: 30, times: 2 });
  await walk('watch', 'p08.ops', '#restationing', ['~2500'], { skip: X, max: 20 });
  await walk('watch-all', A, '#restationing?filter=all', ['~2500'], { skip: X, max: 20 });
  await walk('reports', A, '#calendar', ['~1500'], { skip: X });
  for (const g of ['general', 'maps', 'identity', 'admins', 'hr', 'data', 'security', 'maintenance']) await walk('set-' + g, A, '#settings', ['~1200'], { before: (p) => p.evaluate((x) => localStorage.setItem('tmrkz.settings.group', x), g), skip: /حذف|خروج|العودة إلى|إزالة|أزل|dbm-run|deleteLand/, max: 25, times: 2 });
  await done(); }
