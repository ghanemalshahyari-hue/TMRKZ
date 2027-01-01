// Every control of every page, pressed once as the person sees it (fictional environment). WHO=<user> PAGES=<from-to> ADDR=<#a,#b> PART=<i/n> OPEN=<test id pressed first> SECS=<budget>. Nothing that
// sends, decides, removes or saves is pressed here: those are listed as «left», and have their own scenarios. What may not happen: an error on the
// page, an answer of 400 or more, an empty page, words of a program («undefined»), a window that Escape does not close, a page wider than its screen.
import { appendFileSync, mkdirSync } from 'node:fs';
import { BASE, film } from './ui.mjs';
const D = 'docs/evidence/full-ui-20270101/buttons/'; mkdirSync(D, { recursive: true });
const WHO = process.env.WHO ?? 'p14.admin', SECS = Number(process.env.SECS ?? 60), end = Date.now() + SECS * 1000;
const NO = /حذف|إرسال|اعتماد الطلب|موافق|رفض|إرجاع|إنهاء|إيقاف|إلغاء الطلب|حفظ|نشر|البدء|تحديث|استعادة|نسخة|تصدير|تنزيل|خروج|منح|سحب|تفعيل|مسح|إنشاء|مزامنة|تشغيل|اختبار|توليد|تطبيق|إعادة|إزالة|تأكيد|اعتماد وتفعيل|تراجع عن|استيراد|تثبيت|قراءة الآن|فحص/;
const { ok, open, b, done } = await film('buttons-' + WHO); const PART = process.env.PART?.split('/').map(Number); let pressed = 0, pages = 0; const left = new Set(), unreached = [];
const CONTROLS = 'main button:enabled:visible, main [role=tab]:visible, main summary:visible, main [role=radio]:visible' + (process.env.OPEN ? '' : ', header.tz-top button:enabled:visible');
const key = (e) => e.evaluate((x) => [x.tagName, x.getAttribute('data-testid') ?? '', (x.getAttribute('aria-label') || x.innerText || x.title || '').replace(/[\d٠-٩]+/g, '#').replace(/\s+/g, ' ').trim().slice(0, 50)].join('|')).catch(() => null);
try {
  const p = await open(WHO); p.setDefaultTimeout(2500); await p.waitForTimeout(800);
  const links = new Map(); const grab = async (sel) => { for (const [h, t] of await p.locator(sel).evaluateAll((l) => l.map((a) => [a.getAttribute('href'), a.innerText.trim()]))) if (h?.startsWith('#')) links.set(h, t); };
  await grab('header.tz-top a[href^="#"]'); const more = p.getByTestId('more-button').first(); if (await more.count() && await more.isVisible()) { await more.click(); await p.waitForTimeout(300); await grab('[data-testid=more-menu] a'); await p.keyboard.press('Escape'); }
  let list = [...links]; if (process.env.ADDR) list = process.env.ADDR.split(',').map((h) => [h, h]); else if (process.env.PAGES) { const [a, z] = process.env.PAGES.split('-').map(Number); list = list.slice(a, z); }
  const look = async (where, what) => { const s = await p.evaluate(() => ({ n: document.querySelector('main')?.innerText.trim().length ?? 0, bad: (document.body.innerText.match(/undefined|NaN|\[object|Invalid Date/) ?? [])[0], wide: document.documentElement.scrollWidth - innerWidth })); const t = [...new Set(p.trouble)]; p.trouble.length = 0;
    if (s.n < 20 || s.bad || s.wide > 2 || t.length) { ok(false, `${WHO} ${where} ← «${what}»`, JSON.stringify({ ...s, t })); await p.screenshot({ path: `${D}${WHO}-${where.replace(/\W/g, '-')}-${pressed}.png` }).catch(() => 0); } };
  const enter = async (h) => { await p.goto(BASE + '/' + h); await p.reload(); await p.waitForSelector('main#main', { timeout: 15000 }); await p.waitForTimeout(1100); if (process.env.OPEN) { await p.getByTestId(process.env.OPEN).first().click(); await p.waitForTimeout(900); } };
  const shut = async (where, what) => { for (let i = 0; i < 4 && await p.locator('dialog[open]').count(); i++) { await p.keyboard.press('Escape'); await p.waitForTimeout(200); const sure = p.locator('dialog[open]').getByRole('button', { name: /^إغلاق دون حفظ$|^تجاهل|^نعم/ }); if (await sure.count()) await sure.first().click().catch(() => 0); } if (await p.locator('dialog[open]').count()) { ok(false, `${WHO} ${where}: نافذة لا تُغلق بزر الخروج ← «${what}»`); await enter(where); } };
  for (const [h, title] of list) {
    if (Date.now() > end) { unreached.push(title); continue; } const seen = new Set(); await enter(h); await look(h, 'فتح الصفحة'); pages++; const home = await p.evaluate(() => location.hash);
    for (let turn = 0; turn < 140; turn++) {
      if (Date.now() > end) { unreached.push(title + ' (بقي منها)'); break; }
      let e = null, k = null; for (const c of await p.locator(CONTROLS).all()) { k = await key(c); if (!k || seen.has(k)) continue; seen.add(k); if (process.env.OPEN && /settings-nav-|الصفحة الرئيسية/.test(k)) continue; if (PART && [...k].reduce((a, c) => (a * 31 + c.charCodeAt(0)) >>> 0, 7) % PART[1] !== PART[0]) continue; if (NO.test(k)) { left.add(k.split('|').pop()); continue; } e = c; break; } if (!e) break;
      const what = k.split('|').pop() || k; try { await e.click({ timeout: 1500 }); } catch { await p.keyboard.press('Escape'); continue; } pressed++; await p.waitForTimeout(350); await look(h, what);
      const d = p.locator('dialog[open]'); if (await d.count()) { for (const c of (await d.last().locator('button:enabled:visible, [role=tab]:visible, [role=radio]:visible, summary:visible').all()).slice(0, 14)) { const q = await key(c); if (!q || seen.has('D' + q)) continue; seen.add('D' + q); if (NO.test(q) || /إغلاق|إلغاء|تم$/.test(q)) { if (NO.test(q)) left.add(q.split('|').pop()); continue; } try { await c.click({ timeout: 1200 }); } catch { continue; } pressed++; await p.waitForTimeout(250); await look(h, what + ' ← ' + q.split('|').pop()); if (!(await d.count())) break; } await shut(h, what); }
      else await p.keyboard.press('Escape');
      if (await p.evaluate(() => location.hash) !== home) await enter(h);
    }
  }
} catch (e) { ok(false, WHO + ' توقف', e.message.split('\n').slice(0, 3).join(' | ')); }
ok(pressed > 0, `${WHO}: ${pages} صفحة، ${pressed} زراً`); if (unreached.length) console.log('UNREACHED', WHO, unreached.join(' ، ')); appendFileSync(D + 'left.txt', WHO + ': ' + [...left].join(' ، ') + '\n'); await done();
