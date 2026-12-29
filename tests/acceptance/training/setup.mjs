// Fictional requests for the training deck's pictures. Only against the throw-away training environment (tmrkz-next, :8096).
import { readFileSync } from 'node:fs';
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('training environment only: MOVER_URL=http://localhost:8096');
const { apiSession } = await import('../lib/browser.mjs');
import { createHash } from 'node:crypto';
const id = (s) => { const h = createHash('md5').update(s).digest('hex'); return [h.slice(0, 8), h.slice(8, 12), h.slice(12, 16), h.slice(16, 20), h.slice(20)].join('-'); };
const org = (x) => id('t:org:' + x);
const must = (r, what) => { if (r.status !== 200) throw new Error(what + ' ' + r.status + ': ' + JSON.stringify(r.body).slice(0, 700)); return r.body; };
const admin = await apiSession('p14.admin');
if (!(await admin.get('/stationing/policy')).body?.inForce?.values?.approvalStages) {
  const t = JSON.parse(readFileSync(new URL('../../../ops/test-env/acceptance-v3-policy-template.json', import.meta.url), 'utf8'));
  for (const k of ['_note', 'reason', 'reference']) delete t[k];
  t.terrainSlopeClassification.datasetCode = null; t.terrainSlopeClassification.datasetVersion = null;
  const values = { ...t, maxFootprintAreaM2: 200000, deploymentRequirement: 'REQUIRED',
    primary: { minM: 5000, maxM: 8000, terrainApplies: false }, alternative: { minM: 3000, maxM: 5000, terrainApplies: false },
    routing: { startAt: 'SELF', levels: [
      { level: 9, approves: false, label: 'الشعبة', finalStage: false, dependsOn: [] },
      { level: 8, approves: true, label: 'اعتماد القسم', finalStage: false, dependsOn: ['SCOPE', 'SITE', 'DEPLOYMENT'] },
      { level: 7, approves: true, label: 'اعتماد الإدارة', finalStage: true, dependsOn: [] }] },
    deploymentAreaDefault: { shape: 'SQUARE', areaM2: 90000 },
    approvalStages: { unitOperations: true, finalByPermission: true, fyiBeforeActivation: true } };
  must(await admin.post('/stationing/policy/versions', { values, reason: 'سياسة تدريبية وهمية', reference: 'TRAINING / FICTIONAL' }), 'policy');
}
const sq = (x, y, h = 0.0015) => ({ type: 'Polygon', coordinates: [[[x - h, y - h], [x + h, y - h], [x + h, y + h], [x - h, y + h], [x - h, y - h]]] });
const req = await apiSession('p05.req');
const by = {};
for (const u of ['p06.h1', 'p07.h2', 'p08.ops', 'p09.fin']) by[u] = await apiSession(u);
const make = async (unit, purpose, reason, p, a, site, extra = {}) => must(await req.post('/restationing-requests', { requestingUnitId: org(unit), purpose,
  content: { kind: 'PERMANENT', scope: [org(unit)], occupants: {}, exceptions: {}, reason, site: site ? { geometry: sq(...site), copiedFrom: null, shape: 'DRAWN' } : null, primary: sq(...p), alternative: sq(...a), ...extra } }), 'create ' + unit);
const send = async (r) => must(await req.post(`/restationing-requests/${r.id}/submit`, {}), 'submit ' + r.number);
const decide = async (who, r, decision, reason) => must(await by[who].post(`/restationing-requests/${r.id}/decision`, { decision, reason }), who + ' ' + decision);
const out = {};
const step = async (k, f) => { try { const r = await f(); out[k] = r.id; console.log(k, r.number); } catch (e) { console.log('FAILED', k, e.message); } };
await step('approved', async () => { const r = await make('N-A112', 'RESTATIONING', 'قرب الموقع الجديد من الخدمات', [55.985, 24.994], [56.025, 24.994], [55.985, 24.94]); await send(r); for (const w of Object.keys(by)) await decide(w, r, 'APPROVE', 'موافق'); return r; });
await step('final', async () => { const r = await make('N-A11', 'DEPLOYMENT_AREAS', 'تحديد مناطق انتشار القسم', [56.06, 24.806], [56.02, 24.806]); await send(r); for (const w of ['p06.h1', 'p07.h2', 'p08.ops']) await decide(w, r, 'APPROVE', 'موافق'); return r; });
await step('first', async () => { const r = await make('N-A114', 'DEPLOYMENT_AREAS', 'تحديد مناطق انتشار الشعبة', [56.15, 24.92], [56.15, 24.956]); return send(r); });
await step('returned', async () => { const r = await make('N-A115', 'DEPLOYMENT_AREAS', 'مناطق انتشار جديدة للشعبة', [56.13, 24.786], [56.09, 24.786]); await send(r); await decide('p06.h1', r, 'RETURN', 'نرجو تقريب المنطقة الفرعية من الطريق'); return r; });
await step('draft', async () => make('N-A114', 'RESTATIONING', 'مسودة قيد الإعداد', [56.17, 25.054], [56.21, 25.054], [56.17, 25.0]));
await step('rejected', async () => { const r = await make('N-A115', 'RESTATIONING', 'نقل الشعبة إلى موقع آخر', [56.2, 24.724], [56.24, 24.724], [56.2, 24.67]); await send(r); await decide('p06.h1', r, 'REJECT', 'الموقع الحالي مناسب'); return r; });
console.log(JSON.stringify(out));
