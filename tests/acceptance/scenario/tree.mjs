// The search opens a unit in sight in the tree; the posture fits a phone.
import { film } from './ui.mjs'; const F = await film('ux'); const { ok, open, scene, done } = F;
await scene('tree', async () => { const p = await open('p08.ops'); await p.keyboard.press('Control+k'); await p.waitForTimeout(300); await p.keyboard.type('شعبة أ5'); await p.waitForTimeout(1200); await p.locator('.tz-hit', { hasText: 'وحدة' }).first().click(); await p.waitForTimeout(2500); ok(await p.locator('.org-tree .ut-row.on', { hasText: 'شعبة أ5' }).isVisible(), 'الوحدة ظاهرة ومحددة في الشجرة'); });
await scene('posture', async () => { const p = await open('p12.view', { viewport: { width: 390, height: 844 } }); await p.evaluate(() => { location.hash = 'posture'; }); await p.waitForTimeout(3000); const w = await p.evaluate(() => document.documentElement.scrollWidth); ok(w <= 392, 'هاتف: الموقف العملياتي', w); });
await done();
