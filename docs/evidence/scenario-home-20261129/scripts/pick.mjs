// Picks 8 units at levels 5–12, each under a different main unit that has an access manager and an operations approver
// (mains-plan.json), each with an active directory person to be its requester. Fictional data only.
import { readFileSync, writeFileSync } from 'node:fs';
const S = process.env.SCN_WORK ?? '.'; // the working folder: picks.json, state.json and the exports
const csv = (f) => readFileSync(f, 'utf8').split(/\r?\n/).filter(Boolean).map((l) => {
  const out = []; let cur = '', q = false;
  for (const ch of l) { if (ch === '"') q = !q; else if (ch === ',' && !q) { out.push(cur); cur = ''; } else cur += ch; }
  out.push(cur); return out;
});
const orgs = new Map(csv(S + '/orgs.csv').map(([id, name, depth, ext]) => [id, { id, name, depth: +depth, ext }]));
const parent = new Map(csv(S + '/parents.csv').map(([id, p]) => [id, p || null]));
const plan = JSON.parse(readFileSync('C:/Users/EngCoder/Desktop/TMRKZ/TMRKZ/docs/evidence/scenario-mac-20261129/mains-plan.json', 'utf8')).plan;
const mains = new Map(plan.map((p) => [p.orgId, p]));
const busy = new Set(plan.flatMap((p) => [p.uam, p.ops]).concat(['ali.shehhi68310', 'badr.habsi112', 'eisa.shamsi40024', 'hamdan.ghafli58710', 'ahmed.shamsi81362']));
const mainOf = (id) => { let x = id; while (x) { if (mains.has(x)) return x; x = parent.get(x); } return null; };
const people = new Map();
for (const line of readFileSync(S + '/people-export.psv', 'utf8').split(/\r?\n/)) {
  const c = line.split('|');
  if (c.length !== 15 || c[0] === 'PRS_ID' || !c[1] || c[13].trim() !== '1' || busy.has(c[1])) continue;
  const list = people.get(c[7]) ?? []; list.push({ uid: c[1].trim(), name: c[5].trim(), rank: c[10].trim(), position: c[11].trim() }); people.set(c[7], list);
}
const used = new Set(['287647ba-1c1b-483b-be63-00193c585cb8']); // فصيل المياه: the running RS-2026-0045
const picks = [];
const all = [...orgs.values()].sort((a, b) => a.ext.localeCompare(b.ext));
for (const level of [5, 6, 7, 8, 9, 10, 11, 12]) {
  // spread over the list: start at a different place for each level
  const at = all.filter((o) => o.depth === level);
  for (let i = 0; i < at.length; i++) {
    const o = at[(i * 7919 + level * 131) % at.length];
    const m = mainOf(o.id);
    if (!m || used.has(m) || !(people.get(o.ext)?.length)) continue;
    used.add(m);
    const person = people.get(o.ext)[0];
    picks.push({ level, unitId: o.id, unit: o.name, ext: o.ext, main: mains.get(m).name, mainId: m, ops: mains.get(m).ops, uam: mains.get(m).uam, requester: person });
    break;
  }
}
writeFileSync(S + '/picks.json', JSON.stringify(picks, null, 1));
for (const p of picks) console.log(p.level, '|', p.unit, '|', p.main, '|', p.requester.uid, p.requester.name, '|', p.requester.rank);
