// The log read as the auditor reads it: every Latin word on it, page by page.
import { film } from './ui.mjs';
const F = await film('audit'); const p = await F.open('t.auditor'); await F.nav(p, 'التقارير'); const seen = {};
for (let i = 0; i < 8; i++) { const t = p.locator('main table').last(); for (const l of (await t.innerText()).split('\n')) for (const w of l.match(/[A-Za-z][A-Za-z_.@-]{2,}/g) ?? []) (seen[w] ??= l.replace(/\s+/g, ' ').slice(0, 170)); const n = p.locator('main').getByRole('button', { name: /التالي|الأقدم/ }).last(); if (!(await n.count()) || await n.isDisabled()) break; await n.click(); await p.waitForTimeout(1200); }
for (const [w, l] of Object.entries(seen)) console.log(w, ' ⟵ ', l); await F.b.close();
