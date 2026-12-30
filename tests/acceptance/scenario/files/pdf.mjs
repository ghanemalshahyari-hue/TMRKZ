// the PDF is printed by the browser, and the scan and the sketch map drawn by it: real shaped Arabic text
import { launch, newContext } from '../../lib/browser.mjs';
const b = await launch(); const p = await (await newContext(b)).newPage();
await p.setContent(`<html dir="rtl" lang="ar"><body style="font:16px Tahoma"><h1>تقرير الاستطلاع</h1><p>معسكر الهلال هو الموقع الرئيسي عند 24.0125 شمالاً و 55.3040 شرقاً.</p>
<table border="1" cellpadding="8"><tr><th>الموقع التابع</th><th>خط العرض</th><th>خط الطول</th></tr><tr><td>مخزن الهلال</td><td>24.0310</td><td>55.3205</td></tr><tr><td>ورشة الهلال</td><td>23.9987</td><td>55.2891</td></tr></table></body></html>`);
const to = (n) => new URL('./' + n, import.meta.url).pathname.replace(/^\/(\w:)/, '$1');
await p.pdf({ path: to('report.pdf'), format: 'A4' });
await p.setViewportSize({ width: 1240, height: 900 });
await p.setContent(`<html dir="rtl"><body style="margin:0;background:#cfc9ba"><div style="margin:30px 50px;height:820px;background:#f6f2e8;transform:rotate(-1.2deg);filter:blur(.6px);padding:30px;font:38px Tahoma;color:#333"><h3 style="margin:0 0 30px">كشف المواقع المؤقتة</h3>${[['مخيم النخيل', '23.5120, 54.7340'], ['مخيم الريم', '23.5485, 54.7902'], ['مخيم الشروق', '23.5777, 54.8216']].map(([a, c]) => `<div style="display:flex;justify-content:space-between;border:2px solid #666;padding:34px 26px"><span>${a}</span><span dir="ltr" style="font-family:'Segoe Script',cursive;color:#1d2f6f">${c}</span></div>`).join('')}</div></body></html>`);
await p.screenshot({ path: to('scan.jpg'), type: 'jpeg', quality: 70 });
await p.setViewportSize({ width: 1200, height: 800 });
await p.setContent(`<html><body style="margin:0"><svg width="1200" height="800" font-family="Tahoma" font-size="28"><rect width="1200" height="800" fill="#e9dcc0"/><path d="M0 420L1200 300M500 0L560 800" stroke="#a58a5a" stroke-width="9"/><rect x="700" y="420" width="200" height="140" fill="none" stroke="#b3261e" stroke-width="5"/><text x="735" y="500" fill="#b3261e">موقع الهضبة</text><circle cx="240" cy="190" r="10" fill="#1c3f94"/><text x="170" y="240" fill="#1c3f94">نقطة المراقبة</text></svg></body></html>`);
await p.screenshot({ path: to('sketch.png') });
await b.close();
